package com.olgun.ekrankoprusu

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** P-256 ephemeral ECDH, HKDF-SHA256 and AES-256-GCM. No shared long-lived key. */
class FrameCrypto private constructor(val publicKey: ByteArray, val salt: ByteArray, private val key: ByteArray) {
    private val noncePrefix = ByteArray(4).also { SecureRandom().nextBytes(it); it[0]=(it[0].toInt() and 0x7f).toByte() }
    private val counter = AtomicLong(0)
    private val secret = SecretKeySpec(key, "AES")

    fun seal(jpeg: ByteArray): ByteArray {
        val sequence = counter.incrementAndGet()
        check(sequence > 0)
        val nonce = ByteBuffer.allocate(12).put(noncePrefix).putLong(sequence).array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret, GCMParameterSpec(128, nonce))
        return nonce + cipher.doFinal(jpeg)
    }

    fun open(packet:ByteArray):ByteArray {
        require(packet.size in 29..4096 && packet[0].toInt() and 0x80 != 0)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,secret,GCMParameterSpec(128,packet.copyOfRange(0,12)))
        return cipher.doFinal(packet,12,packet.size-12)
    }
    fun code():String {
        val mac=Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key,"HmacSHA256"))
        val digest=mac.doFinal("EkranKoprusu/verify/v1".toByteArray(Charsets.UTF_8))
        val n=ByteBuffer.wrap(digest).int.toLong() and 0xffffffffL
        return String.format(java.util.Locale.US,"%06d",n%1_000_000)
    }

    companion object {
        private val info = "EkranKoprusu/frame/v1".toByteArray(Charsets.UTF_8)
        fun negotiate(remote: ByteArray): FrameCrypto {
            require(remote.size == 65 && remote[0] == 4.toByte())
            val pair = KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp256r1"))
            }.generateKeyPair()
            val pub = pair.public as ECPublicKey
            val x = BigInteger(1, remote.copyOfRange(1, 33))
            val y = BigInteger(1, remote.copyOfRange(33, 65))
            val prime = (pub.params.curve.field as java.security.spec.ECFieldFp).p
            val curve = pub.params.curve
            require(x < prime && y < prime)
            require(y.multiply(y).mod(prime) == x.multiply(x).multiply(x)
                .add(curve.a.multiply(x)).add(curve.b).mod(prime))
            val peer = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), pub.params))
            val shared = KeyAgreement.getInstance("ECDH").run {
                init(pair.private)
                doPhase(peer, true)
                generateSecret()
            }
            val salt = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val key = try { derive(shared, salt) } finally { shared.fill(0) }
            val encoded = byteArrayOf(4) + fixed(pub.w.affineX) + fixed(pub.w.affineY)
            return FrameCrypto(encoded, salt, key)
        }
        private fun fixed(value: BigInteger): ByteArray {
            val raw = value.toByteArray()
            val output = ByteArray(32)
            val n = minOf(raw.size, output.size)
            System.arraycopy(raw, raw.size - n, output, output.size - n, n)
            return output
        }
        internal fun derive(shared: ByteArray, salt: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(salt, "HmacSHA256"))
            val prk = mac.doFinal(shared)
            return try {
                mac.init(SecretKeySpec(prk, "HmacSHA256"))
                mac.update(info)
                mac.doFinal(byteArrayOf(1))
            } finally { prk.fill(0) }
        }
    }
}
