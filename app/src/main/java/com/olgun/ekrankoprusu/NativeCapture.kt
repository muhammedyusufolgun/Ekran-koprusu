package com.olgun.ekrankoprusu

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.roundToInt

/** One MediaProjection / VirtualDisplay per consent. Native RGBA images, no WebRTC or codec setup. */
class NativeCapture(
    private val context: Context,
    private val permission: Intent,
    private val quality: Int,
    private val frames: DirectFrames,
    private val onStopped: () -> Unit,
    private val onResize: (Int, Int) -> Unit,
    private val onError: (String) -> Unit
) : AutoCloseable {
    private val thread = HandlerThread("Ekran-Yakalama").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var dimensions: Pair<Int, Int>? = null
    private var bitmap: Bitmap? = null
    private var packed: ByteBuffer? = null
    private var lastFrame = 0L
    private var failures = 0
    @Volatile private var closed = false
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { if (!closed) onStopped() }
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (!closed && width > 0 && height > 0) onResize(width, height)
        }
    }

    fun start(width: Int, height: Int) = synchronized(lock) {
        check(!closed)
        val manager = context.getSystemService(MediaProjectionManager::class.java)
        val session = manager.getMediaProjection(Activity.RESULT_OK, permission)
            ?: error("MediaProjection izni kullanılamadı.")
        projection = session
        session.registerCallback(callback, handler)
        val size = scaledSize(width, height)
        val imageReader = createReader(size.first, size.second)
        reader = imageReader
        val virtualDisplay = session.createVirtualDisplay(
            "EkranKoprusu", size.first, size.second, context.resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.surface, null, handler
        ) ?: error("Sanal ekran oluşturulamadı.")
        display = virtualDisplay
        dimensions = size
    }

    private fun scaledSize(width: Int, height: Int): Pair<Int, Int> {
        val w = width.coerceAtLeast(2)
        val h = height.coerceAtLeast(2)
        val scale = min(1.0, min(quality.toDouble() / min(w,h), 1920.0 / maxOf(w,h)))
        return (w * scale).roundToInt().coerceAtLeast(2) to (h * scale).roundToInt().coerceAtLeast(2)
    }

    private fun createReader(width: Int, height: Int): ImageReader =
        ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3).apply {
            setOnImageAvailableListener({ incoming -> consume(incoming) }, handler)
        }

    // Android 14+ permits only one createVirtualDisplay per permission. Resize its surface instead.
    fun resize(width: Int, height: Int) = synchronized(lock) {
        if (closed || display == null) return@synchronized
        val size = scaledSize(width, height)
        if (size == dimensions) return@synchronized
        val old = reader
        val next = createReader(size.first, size.second)
        try {
            display?.resize(size.first, size.second, context.resources.displayMetrics.densityDpi)
            display?.surface = next.surface
            reader = next
            dimensions = size
            lastFrame = 0
            old?.setOnImageAvailableListener(null, null)
            old?.close()
            bitmap?.recycle(); bitmap = null; packed = null
        } catch (e: Exception) {
            next.close()
            throw e
        }
    }

    private fun consume(incoming: ImageReader) = synchronized(lock) {
        if (closed || incoming !== reader) return@synchronized
        var image: Image? = null
        try {
            image = incoming.acquireLatestImage() ?: return@synchronized
            val now = SystemClock.elapsedRealtime()
            val interval = if (frames.hasSessions()) 90L else 500L
            if (frames.hasFrame() && now - lastFrame < interval) return@synchronized
            lastFrame = now
            val jpeg = encode(image)
            if (jpeg != null && !closed) {
                frames.publish(jpeg)
                failures = 0
            } else if (++failures >= 15) {
                onError("Telefon ekranı okunamadı. Paylaşımı tekrar başlatın.")
                failures = 0
            }
        } catch (e: Exception) {
            if (!closed && ++failures >= 15) {
                Log.w("EkranKoprusu", "Native screenshot conversion failed", e)
                onError("Telefon ekranı işlenemedi. Paylaşımı tekrar başlatın.")
                failures = 0
            }
        } finally {
            image?.close()
        }
    }

    private fun encode(image: Image): ByteArray? {
        val w = image.width
        val h = image.height
        val plane = image.planes.firstOrNull() ?: return null
        if (plane.pixelStride != 4 || w < 2 || h < 2) return null
        val rowBytes = w * 4
        val stride = plane.rowStride
        if (stride < rowBytes) return null
        val source = plane.buffer.duplicate()
        val offset = source.position()
        val lastByte = offset.toLong() + (h - 1L) * stride + rowBytes
        if (lastByte > source.limit()) return null
        var target = bitmap
        if (target == null || target.width != w || target.height != h) {
            target?.recycle()
            target = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bitmap = target
            packed = null
        }
        val pixels = if (stride == rowBytes) {
            source.limit(offset + rowBytes * h)
            source.slice()
        } else {
            val count = rowBytes * h
            val compact = packed?.takeIf { it.capacity() >= count } ?: ByteBuffer.allocateDirect(count).also { packed = it }
            compact.clear()
            for (row in 0 until h) {
                source.limit(source.capacity())
                source.position(offset + row * stride)
                source.limit(offset + row * stride + rowBytes)
                compact.put(source)
            }
            compact.flip()
            compact
        }
        target.copyPixelsFromBuffer(pixels)
        val out = ByteArrayOutputStream()
        return if (target.compress(Bitmap.CompressFormat.JPEG, 74, out)) out.toByteArray() else null
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { reader?.setOnImageAvailableListener(null, null) }
            runCatching { display?.release() }; display = null
            runCatching { reader?.close() }; reader = null
            runCatching { projection?.unregisterCallback(callback) }
            runCatching { projection?.stop() }; projection = null
            bitmap?.recycle(); bitmap = null; packed = null
        }
        thread.quitSafely()
    }
}
