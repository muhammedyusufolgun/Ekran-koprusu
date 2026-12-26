package com.olgun.ekrankoprusu

import org.json.JSONObject
import java.net.InetAddress
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** Latest frame in RAM; independent of Android capture, testable with the real LAN server. */
class DirectFrames : AutoCloseable {
    private data class Session(val address: InetAddress, val crypto: FrameCrypto, var last: Long, var viewed: Boolean = false)
    data class Frame(val sequence: Long, val bytes: ByteArray)
    private val serial = AtomicLong(0)
    private val sessions = linkedMapOf<String, Session>()
    @Volatile private var latest: Frame? = null
    @Volatile private var viewers = 0
    @Volatile private var active = false
    @Volatile private var closed = false

    @Synchronized fun join(address: InetAddress, encodedPublic: String): JSONObject {
        if (closed) throw BridgeException(503, "Paylaşım durduruldu.")
        prune()
        if (sessions.size >= 3 && sessions.values.none { it.address == address }) throw BridgeException(409, "En fazla üç cihaz bağlanabilir.")
        val crypto = try {
            require(encodedPublic.length in 80..100)
            FrameCrypto.negotiate(Base64.getDecoder().decode(encodedPublic))
        } catch (_: Exception) {
            throw BridgeException(400, "Şifreli bağlantı anahtarı geçersiz.")
        }
        // A new PIN-authenticated connection from the same computer replaces any orphaned tab.
        sessions.entries.removeAll { it.value.address == address }
        val id = UUID.randomUUID().toString()
        sessions[id] = Session(address, crypto, now())
        updateViewers()
        return JSONObject().put("id", id)
            .put("publicKey", Base64.getEncoder().encodeToString(crypto.publicKey))
            .put("salt", Base64.getEncoder().encodeToString(crypto.salt))
            .put("captureReady", hasFrame()).put("version", "1.3")
    }
    fun frame(address: InetAddress, id: String, after: Long): Frame? {
        val crypto: FrameCrypto
        synchronized(this) {
            if (closed) throw BridgeException(503, "Paylaşım durduruldu.")
            val session = sessions[id]?.takeIf { it.address == address }
                ?: throw BridgeException(401, "Oturum sona erdi. Yeniden bağlanın.")
            session.last = now()
            crypto = session.crypto
        }
        val image = latest?.takeIf { it.sequence > after } ?: return null
        val packet = crypto.seal(image.bytes)
        synchronized(this) {
            if (closed || sessions[id] == null) throw BridgeException(401, "Oturum sona erdi.")
            sessions[id]?.viewed = true
            updateViewers()
        }
        return Frame(image.sequence, packet)
    }
    @Synchronized fun leave(address: InetAddress, id: String) {
        if (sessions[id]?.address == address) sessions.remove(id)
        updateViewers()
    }
    @Synchronized fun prune() {
        val instant = now()
        sessions.entries.removeAll { instant - it.value.last > 30_000 }
        updateViewers()
    }
    private fun updateViewers() {
        viewers = sessions.values.count { it.viewed }
        active = sessions.isNotEmpty() && !closed
        if (closed) latest = null
    }
    fun viewerCount() = viewers
    fun hasSessions() = active
    fun hasFrame() = latest != null
    @Synchronized fun publish(jpeg: ByteArray) {
        if (!closed && jpeg.isNotEmpty()) latest = Frame(serial.incrementAndGet(), jpeg)
    }
    @Synchronized fun disable() {
        closed = true
        sessions.clear()
        updateViewers()
    }
    override fun close() { disable() }

    companion object {
        private fun now() = System.nanoTime() / 1_000_000
    }
}
