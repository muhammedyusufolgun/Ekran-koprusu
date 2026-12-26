package com.olgun.ekrankoprusu

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URL
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.imageio.ImageIO

class LanServerTest {
    private data class Response(val code: Int, val data: ByteArray, val sequence: String?)
    private fun request(url: String, path: String, body: JSONObject? = null): Response {
        val connection = URL(url + path).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout=3000
            connection.readTimeout=5000
            connection.requestMethod=if(body==null) "GET" else "POST"
            if(body != null){
                val bytes=body.toString().toByteArray(Charsets.UTF_8)
                connection.doOutput=true
                connection.setRequestProperty("Content-Type","application/json")
                connection.setRequestProperty("X-Ekran-Request","1")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use{it.write(bytes)}
            }
            val code=connection.responseCode
            val input=if(code>=400) connection.errorStream else connection.inputStream
            val data=input?.use{it.readBytes()}?:byteArrayOf()
            return Response(code,data,connection.getHeaderField("X-Frame-Sequence"))
        } finally {connection.disconnect()}
    }
    private fun fixed(n: BigInteger) = n.toByteArray().let {
        ByteArray(32).apply { System.arraycopy(it, maxOf(0,it.size-32), this, maxOf(0,32-it.size), minOf(32,it.size)) }
    }
    @Test fun realHttpJoinDecryptViewAndLeave() {
        val frames=DirectFrames()
        val jpeg=ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(8,8,BufferedImage.TYPE_INT_RGB),"jpg",this)
        }.toByteArray()
        val lan=LocalNetwork(InetAddress.getByName("127.0.0.1") as Inet4Address,32)
        LanServer(lan,"01234567","<html>v1.2</html>".toByteArray(),frames).use { server ->
            server.start()
            assertEquals(200,request(server.url,"/?v=1.2").code)
            val pair=KeyPairGenerator.getInstance("EC").apply{
                initialize(ECGenParameterSpec("secp256r1"))
            }.generateKeyPair()
            val pub=pair.public as ECPublicKey
            val encoded=Base64.getEncoder().encodeToString(byteArrayOf(4)+fixed(pub.w.affineX)+fixed(pub.w.affineY))
            fun connect(pin:String)=request(server.url,"/join",JSONObject().put("pin",pin).put("publicKey",encoded))
            assertEquals(401,connect("01234568").code)
            val join=connect("01234567")
            assertEquals(200,join.code)
            val info=JSONObject(String(join.data,Charsets.UTF_8))
            assertEquals("1.2",info.getString("version"))
            val id=info.getString("id")
            val keyBytes=Base64.getDecoder().decode(info.getString("publicKey"))
            val remote=KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(
                ECPoint(BigInteger(1,keyBytes.copyOfRange(1,33)),BigInteger(1,keyBytes.copyOfRange(33,65))),pub.params))
            val shared=KeyAgreement.getInstance("ECDH").run{
                init(pair.private);doPhase(remote,true);generateSecret()
            }
            val key=SecretKeySpec(FrameCrypto.derive(shared,Base64.getDecoder().decode(info.getString("salt"))),"AES")
            fun frame(after:Long)=request(server.url,"/frame",JSONObject().put("id",id).put("after",after))
            assertEquals(204,frame(0).code)
            frames.publish(jpeg)
            val reply=frame(0)
            assertEquals(200,reply.code)
            val packet=reply.data
            val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply{
                init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,packet.copyOfRange(0,12)))
            }
            assertArrayEquals(jpeg,cipher.doFinal(packet.copyOfRange(12,packet.size)))
            assertEquals(1,frames.viewerCount())
            assertTrue(reply.sequence!!.toLong()>0)
            assertEquals(204,frame(reply.sequence.toLong()).code)
            assertEquals(200,request(server.url,"/leave",JSONObject().put("id",id)).code)
            assertEquals(0,frames.viewerCount())
            assertEquals(401,frame(0).code)
        }
        frames.close()
    }
}
