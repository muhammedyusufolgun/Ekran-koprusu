package com.olgun.ekrankoprusu

import android.os.SystemClock
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Small, bounded, same-origin HTTP server. No files, upload, proxy or internet endpoints. */
class LanServer(
    private val network: LocalNetwork,
    private val pin: String,
    private val html: ByteArray,
    private val cryptoScript: ByteArray,
    private val direct: DirectFrames,
    private val onOffer: (String) -> JSONObject,
    private val onLeave: (String) -> Unit
) : AutoCloseable {
    private val listener = ServerSocket()
    private val sockets = Collections.synchronizedSet(mutableSetOf<Socket>())
    private val workers = ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(8))
    private val rateLock = Any()
    private var windowStart = SystemClock.elapsedRealtime()
    private var attempts = 0
    @Volatile private var closed = false
    val url: String
    private val authority: String

    init {
        try {
            listener.reuseAddress = true
            listener.bind(InetSocketAddress(network.ip, 8080), 12)
        } catch (_: IOException) {
            try {
                listener.bind(InetSocketAddress(network.ip, 0), 12)
            } catch (error: Exception) {
                listener.close()
                workers.shutdownNow()
                throw error
            }
        }
        authority = "${network.ip.hostAddress}:${listener.localPort}"
        url = "http://$authority"
    }

    fun start() {
        Thread({
            while (!closed) {
                val client = try { listener.accept() } catch (_: IOException) { break }
                if (closed || !network.contains(client.inetAddress)) {
                    runCatching { client.close() }
                    continue
                }
                sockets.add(client)
                if (closed) {
                    sockets.remove(client)
                    runCatching { client.close() }
                    continue
                }
                try {
                    workers.execute {
                        try {
                            client.use { handle(it) }
                        } catch (_: Exception) {
                            // Malformed or disconnected client. Never log PIN/SDP.
                        } finally { sockets.remove(client) }
                    }
                } catch (_: Exception) {
                    sockets.remove(client)
                    runCatching { client.close() }
                }
            }
        }, "ekran-lan").apply { isDaemon = true; start() }
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 3000
        val input = BufferedInputStream(socket.getInputStream())
        val request = readLine(input) ?: return
        val parts = request.split(' ')
        if (parts.size != 3 || parts[2] !in listOf("HTTP/1.1", "HTTP/1.0")) return
        val method = parts[0]
        val path = parts[1]
        val headers = mutableMapOf<String, String>()
        var total = request.length
        while (true) {
            val line = readLine(input) ?: return
            total += line.length
            if (total > 16_384 || headers.size > 64) return
            if (line.isEmpty()) break
            val split = line.indexOf(':')
            if (split <= 0) return
            val key = line.substring(0, split).trim().lowercase(java.util.Locale.ROOT)
            if (key in headers) return
            headers[key] = line.substring(split + 1).trim()
        }
        if (headers["host"] != authority) {
            error(socket, 403, "Geçersiz adres.")
            return
        }
        if (closed) return
        if (method == "GET" && path == "/") {
            reply(socket, 200, "text/html; charset=utf-8", html)
            return
        }
        if (method == "GET" && path == "/bridge-crypto.js") {
            reply(socket, 200, "application/javascript; charset=utf-8", cryptoScript)
            return
        }
        if (method != "POST" || path !in listOf("/offer", "/leave", "/join", "/frame")) {
            error(socket, 404, "Sayfa bulunamadı.")
            return
        }
        val origin = headers["origin"]
        val localRequest = origin == url || ((origin == null || origin == "null") && headers["x-ekran-request"] == "1")
        if (!localRequest ||
            headers["content-type"]?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT) != "application/json" ||
            headers.containsKey("transfer-encoding")) {
            error(socket, 403, "İstek reddedildi.")
            return
        }
        val size = headers["content-length"]?.toIntOrNull()
        if (size == null || size !in 1..65_536) {
            error(socket, 413, "Geçersiz istek boyutu.")
            return
        }
        val data = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val n = input.read(data, offset, size - offset)
            if (n < 0) return
            offset += n
        }
        val body = try { JSONObject(String(data, StandardCharsets.UTF_8)) }
        catch (_: Exception) { error(socket, 400, "Geçersiz JSON."); return }
        if (path == "/leave") {
            val id = body.optString("id")
            if (id.length == 36) { direct.leave(socket.inetAddress, id); onLeave(id) }
            replyJson(socket, 200, JSONObject().put("ok", true))
            return
        }
        if (path == "/frame") {
            try {
                val frame = direct.frame(socket.inetAddress, body.optString("id"), body.optLong("after", 0L))
                if (frame == null) reply(socket, 204, "application/octet-stream", byteArrayOf())
                else reply(socket, 200, "application/octet-stream", frame.bytes, "X-Frame-Sequence: ${frame.sequence}\r\n")
            } catch (e: BridgeException) {
                error(socket, e.code, e.message ?: "Bağlantı sona erdi.")
            } catch (_: Exception) {
                error(socket, 503, "Görüntü alınamadı.")
            }
            return
        }
        // Limit guessing globally so switching client IPs cannot bypass the limit.
        val valid = MessageDigest.isEqual(pin.toByteArray(StandardCharsets.UTF_8),
            body.optString("pin").toByteArray(StandardCharsets.UTF_8))
        synchronized(rateLock) {
            val now = SystemClock.elapsedRealtime()
            if (now - windowStart >= 30_000) { windowStart = now; attempts = 0 }
            if (attempts >= 5) {
                error(socket, 429, "Çok fazla deneme. 30 saniye sonra tekrar deneyin.")
                return
            }
            if (!valid) {
                attempts++
                error(socket, 401, "PIN yanlış.")
                return
            }
        }
        if (path == "/join") {
            try { replyJson(socket, 200, direct.join(socket.inetAddress, body.optString("publicKey"))) }
            catch (e: BridgeException) { error(socket, e.code, e.message ?: "Bağlantı kurulamadı.") }
            return
        }
        val sdp = body.optString("sdp")
        if (sdp.length !in 40..60_000 || !sdp.startsWith("v=0") || body.optString("type") != "offer") {
            error(socket, 400, "Geçersiz bağlantı isteği.")
            return
        }
        try {
            if (closed) return
            replyJson(socket, 200, onOffer(resolveMdns(sdp, socket.inetAddress.hostAddress.orEmpty())))
        } catch (e: BridgeException) {
            error(socket, e.code, e.message ?: "Bağlantı kurulamadı.")
        } catch (_: Exception) {
            error(socket, 503, "Bağlantı kurulamadı. Yeniden deneyin.")
        }
    }

    // Browser ICE host candidates can be hidden behind mDNS. The HTTP peer is the
    // same directly connected browser, so use its actual LAN IPv4 for those UDP candidates.
    private fun resolveMdns(sdp: String, ip: String): String =
        sdp.lineSequence().joinToString("\r\n") { raw ->
            val fields = raw.trimEnd('\r').split(' ').toMutableList()
            if (fields.size >= 8 && fields[0].startsWith("a=candidate:") &&
                fields[2].equals("udp", true) && fields[4].endsWith(".local", true) &&
                fields[6] == "typ" && fields[7] == "host") {
                fields[4] = ip
                fields.joinToString(" ")
            } else raw.trimEnd('\r')
        }

    private fun readLine(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        while (out.size() < 8192) {
            val byte = input.read()
            if (byte == -1) return null
            if (byte == 10) return out.toString("UTF-8").trimEnd('\r')
            if (byte < 32 && byte != 13 && byte != 9) return null
            out.write(byte)
        }
        return null
    }
    private fun error(socket: Socket, code: Int, message: String) =
        replyJson(socket, code, JSONObject().put("error", message))
    private fun replyJson(socket: Socket, code: Int, body: JSONObject) =
        reply(socket, code, "application/json; charset=utf-8", body.toString().toByteArray(StandardCharsets.UTF_8))

    private fun reply(socket: Socket, code: Int, type: String, body: ByteArray, extra: String = "") {
        val reason = when (code) {
            200 -> "OK"; 204 -> "No Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
            404 -> "Not Found"; 409 -> "Conflict"; 413 -> "Payload Too Large"; 429 -> "Too Many Requests"
            else -> "Service Unavailable"
        }
        val head = "HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n$extra" +
            "Cache-Control: no-store\r\nConnection: close\r\nX-Content-Type-Options: nosniff\r\n" +
            "Referrer-Policy: same-origin\r\nX-Frame-Options: DENY\r\n" +
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'self' 'unsafe-inline'; connect-src 'self'; media-src blob:; img-src blob:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n\r\n"
        val output = socket.getOutputStream()
        output.write(head.toByteArray(StandardCharsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    override fun close() {
        closed = true
        runCatching { listener.close() }
        synchronized(sockets) { sockets.forEach { runCatching { it.close() } }; sockets.clear() }
        workers.shutdownNow()
    }
}
class BridgeException(val code: Int, message: String) : Exception(message)
