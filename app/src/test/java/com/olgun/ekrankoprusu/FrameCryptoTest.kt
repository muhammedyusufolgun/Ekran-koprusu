package com.olgun.ekrankoprusu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class FrameCryptoTest {
    private fun fixed(n: BigInteger) = n.toByteArray().let {
        ByteArray(32).apply { System.arraycopy(it, maxOf(0,it.size-32), this, maxOf(0,32-it.size), minOf(32,it.size)) }
    }
    @Test fun negotiateAndDecrypt() {
        val peer = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val pub = peer.public as ECPublicKey
        val encoded = byteArrayOf(4) + fixed(pub.w.affineX) + fixed(pub.w.affineY)
        val server = FrameCrypto.negotiate(encoded)
        val point = ECPoint(BigInteger(1, server.publicKey.copyOfRange(1,33)),
            BigInteger(1, server.publicKey.copyOfRange(33,65)))
        val serverPub = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point,pub.params))
        val shared = KeyAgreement.getInstance("ECDH").run { init(peer.private); doPhase(serverPub,true); generateSecret() }
        val key = SecretKeySpec(FrameCrypto.derive(shared,server.salt),"AES")
        val plain = byteArrayOf(1,2,3,4,5)
        val packet = server.seal(plain)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,packet.copyOfRange(0,12)))
        }
        assertArrayEquals(plain, cipher.doFinal(packet.copyOfRange(12,packet.size)))
        assertFalse(packet.copyOfRange(0,12).contentEquals(server.seal(plain).copyOfRange(0,12)))
    }
    @Test(expected=IllegalArgumentException::class) fun rejectsInvalidPublicKey() {
        FrameCrypto.negotiate(ByteArray(65).apply { this[0]=4 })
    }
}
