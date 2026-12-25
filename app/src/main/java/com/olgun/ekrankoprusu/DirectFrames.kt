package com.olgun.ekrankoprusu

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.SystemClock
import android.util.Base64
import org.json.JSONObject
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Latest-frame-only delivery: at most one JPEG conversion runs, never a backlog. */
class DirectFrames : VideoSink, AutoCloseable {
    private data class Session(val address: InetAddress, val crypto: FrameCrypto, var last: Long, var viewed: Boolean = false)
    data class Frame(val sequence: Long, val bytes: ByteArray)
    private val executor = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private val serial = AtomicLong(0)
    private val sessions = linkedMapOf<String, Session>()
    @Volatile private var latest: Frame? = null
    @Volatile private var viewers = 0
    @Volatile private var active = false
    @Volatile private var closed = false
    @Volatile private var lastCapture = 0L

    @Synchronized fun join(address: InetAddress, encodedPublic: String): JSONObject {
        if (closed) throw BridgeException(503, "Paylaşım durduruldu.")
        prune()
        if (sessions.size >= 3) throw BridgeException(409, "En fazla üç cihaz bağlanabilir.")
        val crypto = try {
            FrameCrypto.negotiate(Base64.decode(encodedPublic, Base64.NO_WRAP))
        } catch (_: Exception) {
            throw BridgeException(400, "Şifreli bağlantı anahtarı geçersiz.")
        }
        val id = UUID.randomUUID().toString()
        sessions[id] = Session(address, crypto, SystemClock.elapsedRealtime())
        active = true
        return JSONObject().put("id", id)
            .put("publicKey", Base64.encodeToString(crypto.publicKey, Base64.NO_WRAP))
            .put("salt", Base64.encodeToString(crypto.salt, Base64.NO_WRAP))
    }

    fun frame(address: InetAddress, id: String, after: Long): Frame? {
        val crypto: FrameCrypto
        synchronized(this) {
            if (closed) throw BridgeException(503, "Paylaşım durduruldu.")
            val session = sessions[id]?.takeIf { it.address == address }
                ?: throw BridgeException(401, "Oturum sona erdi. Yeniden bağlanın.")
            session.last = SystemClock.elapsedRealtime()
            crypto = session.crypto
        }
        val image = latest?.takeIf { it.sequence > after } ?: return null
        val packet = crypto.seal(image.bytes)
        synchronized(this) {
            sessions[id]?.let { it.viewed = true }
            updateViewers()
        }
        return Frame(image.sequence, packet)
    }

    @Synchronized fun leave(address: InetAddress, id: String) {
        if (sessions[id]?.address == address) sessions.remove(id)
        updateViewers()
    }
    @Synchronized fun prune() {
        val now = SystemClock.elapsedRealtime()
        sessions.entries.removeAll { now - it.value.last > 30_000 }
        updateViewers()
    }
    private fun updateViewers() {
        viewers = sessions.values.count { it.viewed }
        active = sessions.isNotEmpty() && !closed
        if (closed) latest = null
    }
    fun viewerCount() = viewers

    override fun onFrame(frame: VideoFrame) {
        if (closed) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastCapture < (if (active) 115 else 700) || !busy.compareAndSet(false, true)) return
        lastCapture = now
        frame.retain()
        try {
            executor.execute {
                try {
                    if (!closed) {
                        val jpeg = encode(frame)
                        if (jpeg != null && !closed) latest = Frame(serial.incrementAndGet(), jpeg)
                    }
                } catch (_: Exception) { /* Skip invalid/transient frames. */ }
                finally { frame.release(); busy.set(false) }
            }
        } catch (_: Exception) {
            frame.release()
            busy.set(false)
        }
    }

    private fun encode(frame: VideoFrame): ByteArray? {
        val i420 = frame.buffer.toI420() ?: return null
        try {
            val width = i420.width
            val height = i420.height
            if (width < 2 || height < 2 || width % 2 != 0 || height % 2 != 0) return null
            val pixels = ByteArray(width * height * 3 / 2)
            val y = i420.dataY.duplicate()
            val u = i420.dataU.duplicate()
            val v = i420.dataV.duplicate()
            val yo = y.position(); val uo = u.position(); val vo = v.position()
            for (row in 0 until height) {
                y.position(yo + row * i420.strideY)
                y.get(pixels, row * width, width)
            }
            val uRow = ByteArray(width / 2); val vRow = ByteArray(width / 2)
            for (row in 0 until height / 2) {
                u.position(uo + row * i420.strideU); u.get(uRow)
                v.position(vo + row * i420.strideV); v.get(vRow)
                val base = width * height + row * width
                for (col in 0 until width / 2) {
                    pixels[base + col * 2] = vRow[col]
                    pixels[base + col * 2 + 1] = uRow[col]
                }
            }
            val out = ByteArrayOutputStream()
            if (!YuvImage(pixels, ImageFormat.NV21, width, height, null)
                    .compressToJpeg(Rect(0, 0, width, height), 72, out)) return null
            val jpeg = out.toByteArray()
            if (frame.rotation == 0) return jpeg
            val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
            var rotated: Bitmap? = null
            return try {
                val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
                    Matrix().apply { postRotate(frame.rotation.toFloat()) }, true)
                rotated = transformed
                val rotatedOut = ByteArrayOutputStream()
                transformed.compress(Bitmap.CompressFormat.JPEG, 72, rotatedOut)
                rotatedOut.toByteArray()
            } finally {
                if (rotated !== bitmap) rotated?.recycle()
                bitmap.recycle()
            }
        } finally { i420.release() }
    }

    @Synchronized fun disable() {
        closed = true
        sessions.clear()
        updateViewers()
    }
    override fun close() {
        disable()
        // Queued frame ownership must be released, so let the one in-flight job exit normally.
        executor.shutdown()
    }
}
