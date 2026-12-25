package com.olgun.ekrankoprusu

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.os.SystemClock
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.roundToInt

/** Native WebRTC resources are owned by ShareService's single RTC worker. */
class RtcEngine(
    private val context: Context,
    private val permission: Intent,
    private val quality: Int,
    private val onProjectionStopped: () -> Unit,
    private val onCaptureResize: (Int, Int) -> Unit,
    private val direct: DirectFrames
) : AutoCloseable {
    private var egl: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var helper: SurfaceTextureHelper? = null
    private var source: VideoSource? = null
    private var capturer: ScreenCapturerAndroid? = null
    @Volatile private var track: VideoTrack? = null
    private val peers = linkedMapOf<String, Peer>()
    private var lastSize: Pair<Int, Int>? = null

    fun start(width: Int, height: Int) {
        synchronized(initializationLock) {
            if (!initialized) {
                PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                    .createInitializationOptions())
                initialized = true
            }
        }
        val base = EglBase.create()
        egl = base
        val f = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(base.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(base.eglBaseContext))
            .createPeerConnectionFactory()
        factory = f
        val s = f.createVideoSource(true)
        source = s
        val texture = SurfaceTextureHelper.create("EkranVideo", base.eglBaseContext)
            ?: throw IllegalStateException("Görüntü yüzeyi oluşturulamadı.")
        helper = texture
        val c = ScreenCapturerAndroid(permission, object : MediaProjection.Callback() {
            override fun onStop() { onProjectionStopped() }
            override fun onCapturedContentResize(width: Int, height: Int) {
                if (width > 0 && height > 0) onCaptureResize(width, height)
            }
        })
        capturer = c
        c.initialize(texture, context.applicationContext, s.capturerObserver)
        val size = dimensions(width, height)
        lastSize = size
        s.adaptOutputFormat(size.first, size.second, 24)
        track = f.createVideoTrack("screen", s).apply { setEnabled(true); addSink(direct) }
        c.startCapture(size.first, size.second, 24)
    }

    fun resize(width: Int, height: Int) {
        if (width < 2 || height < 2) return
        val size = dimensions(width, height)
        if (size == lastSize) return
        capturer?.changeCaptureFormat(size.first, size.second, 24)
        source?.adaptOutputFormat(size.first, size.second, 24)
        lastSize = size
    }

    private fun dimensions(width: Int, height: Int): Pair<Int, Int> {
        val short = min(width, height).coerceAtLeast(1)
        val long = maxOf(width, height).coerceAtLeast(1)
        val scale = min(1.0, min(quality.toDouble() / short, 1920.0 / long))
        fun even(n: Int) = ((n * scale).roundToInt() / 2 * 2).coerceAtLeast(2)
        return even(width) to even(height)
    }

    fun offer(sdp: String): JSONObject {
        prune()
        if (peers.size >= 3) throw BridgeException(409, "En fazla üç cihaz bağlanabilir. Bir bağlantıyı kapatın.")
        val lines = sdp.lineSequence().map { it.trim() }.toList()
        if (lines.count { it.startsWith("m=") } != 1 ||
            lines.none { it.startsWith("m=video ") } || "a=recvonly" !in lines) {
            throw BridgeException(400, "Yalnızca ekran görüntüleme bağlantıları desteklenir.")
        }
        val f = factory ?: throw BridgeException(503, "Paylaşım hazır değil.")
        val t = track ?: throw BridgeException(503, "Paylaşım hazır değil.")
        val peer = Peer()
        val config = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            iceTransportsType = PeerConnection.IceTransportsType.ALL
        }
        val pc = f.createPeerConnection(config, peer)
            ?: throw BridgeException(503, "WebRTC bağlantısı oluşturulamadı.")
        peer.pc = pc
        peers[peer.id] = peer
        try {
            val remote = AwaitSdp()
            pc.setRemoteDescription(remote, SessionDescription(SessionDescription.Type.OFFER, sdp))
            remote.awaitDone()
            pc.addTrack(t, listOf("ekran"))
                ?: throw BridgeException(503, "Video akışı hazırlanamadı.")
            val answer = AwaitSdp()
            pc.createAnswer(answer, MediaConstraints())
            val description = answer.awaitDescription()
            val local = AwaitSdp()
            pc.setLocalDescription(local, description)
            local.awaitDone()
            // Non-trickle ICE: complete SDP including local network candidates.
            peer.iceReady.await(8, TimeUnit.SECONDS)
            val result = pc.localDescription ?: throw BridgeException(503, "Bağlantı yanıtı hazırlanamadı.")
            if (!result.description.contains("a=candidate:")) {
                throw BridgeException(503, "Yerel ağ bağlantısı için ICE adayı bulunamadı.")
            }
            return JSONObject().put("type", "answer").put("sdp", result.description).put("id", peer.id)
        } catch (e: Exception) {
            remove(peer.id)
            throw e
        }
    }

    fun viewerCount(): Int = peers.values.count { it.connected }

    fun prune() {
        val now = SystemClock.elapsedRealtime()
        val expired = peers.values.filter {
            it.terminal || (!it.connected && now - it.lastChange > 30_000)
        }.map { it.id }
        expired.forEach(::remove)
    }
    fun remove(id: String) {
        peers.remove(id)?.pc?.let { pc ->
            runCatching { pc.close() }
            runCatching { pc.dispose() }
        }
    }

    @Synchronized fun disableVideo() { direct.disable(); runCatching { track?.setEnabled(false) } }

    @Synchronized override fun close() {
        disableVideo()
        peers.keys.toList().forEach(::remove)
        runCatching { capturer?.stopCapture() }
        runCatching { capturer?.dispose() }
        capturer = null
        runCatching { track?.removeSink(direct) }; direct.close()
        runCatching { track?.dispose() }; track = null
        runCatching { source?.dispose() }; source = null
        runCatching { helper?.dispose() }; helper = null
        runCatching { factory?.dispose() }; factory = null
        runCatching { egl?.release() }; egl = null
    }

    private class AwaitSdp : SdpObserver {
        private val done = CountDownLatch(1)
        @Volatile private var description: SessionDescription? = null
        @Volatile private var failed = false
        override fun onCreateSuccess(value: SessionDescription) { description = value; done.countDown() }
        override fun onSetSuccess() { done.countDown() }
        override fun onCreateFailure(message: String) { failed = true; done.countDown() }
        override fun onSetFailure(message: String) { failed = true; done.countDown() }
        fun awaitDone() {
            if (!done.await(5, TimeUnit.SECONDS) || failed) throw BridgeException(503, "Bağlantı görüşmesi tamamlanamadı.")
        }
        fun awaitDescription(): SessionDescription {
            awaitDone()
            return description ?: throw BridgeException(503, "Bağlantı yanıtı yok.")
        }
    }

    private class Peer : PeerConnection.Observer {
        val id = UUID.randomUUID().toString()
        val iceReady = CountDownLatch(1)
        var pc: PeerConnection? = null
        @Volatile var connected = false
        @Volatile var terminal = false
        @Volatile var lastChange = SystemClock.elapsedRealtime()
        override fun onSignalingChange(state: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            connected = state == PeerConnection.IceConnectionState.CONNECTED || state == PeerConnection.IceConnectionState.COMPLETED
            terminal = state == PeerConnection.IceConnectionState.FAILED || state == PeerConnection.IceConnectionState.CLOSED
            lastChange = SystemClock.elapsedRealtime()
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) iceReady.countDown()
        }
        override fun onIceCandidate(candidate: IceCandidate) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
        override fun onAddStream(stream: MediaStream) {}
        override fun onRemoveStream(stream: MediaStream) {}
        override fun onDataChannel(channel: DataChannel) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {}
    }
    companion object {
        private val initializationLock = Any()
        private var initialized = false
    }
}
