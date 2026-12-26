package com.olgun.ekrankoprusu

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URL
import java.nio.ByteBuffer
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

class LanServerTest {
    private data class Response(val code:Int,val data:ByteArray)
    private fun request(url:String,path:String,body:JSONObject?=null):Response {
        val c=URL(url+path).openConnection() as HttpURLConnection
        try{
            c.connectTimeout=3000;c.readTimeout=5000;c.requestMethod=if(body==null)"GET" else "POST"
            if(body!=null){
                val bytes=body.toString().toByteArray()
                c.doOutput=true;c.setRequestProperty("Content-Type","application/json");c.setRequestProperty("X-Ekran-Request","1")
                c.setFixedLengthStreamingMode(bytes.size);c.outputStream.use{it.write(bytes)}
            }
            val code=c.responseCode
            return Response(code,(if(code>=400)c.errorStream else c.inputStream)?.use{it.readBytes()}?:byteArrayOf())
        }finally{c.disconnect()}
    }
    private fun fixed(n:BigInteger)=n.toByteArray().let{ByteArray(32).apply{System.arraycopy(it,maxOf(0,it.size-32),this,maxOf(0,32-it.size),minOf(32,it.size))}}
    @Test fun realHttpEncryptedPinOnlyJoinMediaReplayAndLeave(){
        var now=0L
        val frames=DirectFrames { now }
        val epoch=frames.media.reset(false)
        val init=FragmentedMp4.Format("avc1.42c01f",byteArrayOf(1,2,3),90000)
        frames.media.configure(epoch,true,init)
        frames.media.publish(epoch,true,0,byteArrayOf(4,5,6))
        val lan=LocalNetwork(InetAddress.getByName("127.0.0.1") as Inet4Address,32)
        LanServer(lan,"01234567","<html>Ekran Köprüsü</html>".toByteArray(),frames).use {server->
            server.start()
            assertEquals(200,request(server.url,"/").code)
            val pair=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
            val pub=pair.public as ECPublicKey
            val encoded=Base64.getEncoder().encodeToString(byteArrayOf(4)+fixed(pub.w.affineX)+fixed(pub.w.affineY))
            fun challenge():Pair<String,SecretKeySpec>{
                val ch=request(server.url,"/challenge",JSONObject().put("publicKey",encoded))
                assertEquals(200,ch.code)
                val info=JSONObject(String(ch.data))
                assertEquals(2,info.getInt("protocol"))
                val keyBytes=Base64.getDecoder().decode(info.getString("publicKey"))
                val remote=KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(BigInteger(1,keyBytes.copyOfRange(1,33)),BigInteger(1,keyBytes.copyOfRange(33,65))),pub.params))
                val shared=KeyAgreement.getInstance("ECDH").run{init(pair.private);doPhase(remote,true);generateSecret()}
                return info.getString("id") to SecretKeySpec(FrameCrypto.derive(shared,Base64.getDecoder().decode(info.getString("salt"))),"AES")
            }
            var (id,key)=challenge()
            var count=0L
            fun body(action:String,extras:JSONObject=JSONObject()):JSONObject {
                val plain=extras.put("id",id).put("action",action).toString().toByteArray()
                val nonce=ByteBuffer.allocate(12).putInt(Int.MIN_VALUE).putLong(++count).array()
                val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply{init(Cipher.ENCRYPT_MODE,key,GCMParameterSpec(128,nonce))}
                return JSONObject().put("id",id).put("packet",Base64.getEncoder().encodeToString(nonce+cipher.doFinal(plain)))
            }
            fun decrypt(packet:ByteArray):ByteArray=Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,packet.copyOfRange(0,12)));doFinal(packet.copyOfRange(12,packet.size))
            }
            fun media(after:Long)=body("media",JSONObject().put("track","video").put("generation",epoch).put("after",after))
            fun batch(videoAfter:Long=0,audioAfter:Long=0)=body("batch",JSONObject().put("generation",epoch).put("videoAfter",videoAfter).put("audioAfter",audioAfter).put("audio",false))
            // A challenge key by itself must never authorize media.
            assertEquals(403,request(server.url,"/media",media(-1)).code)
            assertEquals(403,request(server.url,"/batch",batch()).code)
            assertEquals(401,request(server.url,"/status",body("status")).code)
            assertEquals(401,request(server.url,"/join",body("join",JSONObject().put("pin","01234568"))).code)
            assertEquals(401,request(server.url,"/media",media(-1)).code)
            // A fresh challenge with the correct PIN authorizes immediately, without phone callbacks.
            val fresh=challenge();id=fresh.first;key=fresh.second;count=0
            val join=request(server.url,"/join",body("join",JSONObject().put("pin","01234567")))
            assertEquals(200,join.code)
            assertTrue(JSONObject(String(join.data)).getBoolean("authenticated"))
            val r=request(server.url,"/status",body("status"))
            val initialStatus=JSONObject(String(decrypt(r.data)))
            assertTrue(initialStatus.getBoolean("authenticated"))
            assertFalse("Old buffered video is discarded on joining",initialStatus.getBoolean("ready"))
            frames.media.publish(epoch,true,1_000_000,byteArrayOf(7,8,9))
            // A second viewer cannot replace the existing authorized session.
            assertEquals(409,request(server.url,"/challenge",JSONObject().put("publicKey",encoded)).code)
            val first=media(-1)
            val res=request(server.url,"/media",first)
            assertEquals(200,res.code)
            assertEquals(401,request(server.url,"/media",first).code)
            val buf=ByteBuffer.wrap(decrypt(res.data));assertEquals(epoch,buf.long);assertEquals(0L,buf.long)
            val len=buf.short.toInt();val codec=ByteArray(len).also{buf.get(it)};assertEquals(init.codec,String(codec))
            assertArrayEquals(init.init,ByteArray(buf.remaining()).also{buf.get(it)})
            val command=batch()
            val next=request(server.url,"/batch",command)
            assertEquals(200,next.code);assertEquals(1,frames.viewerCount())
            val b=ByteBuffer.wrap(decrypt(next.data))
            assertEquals(epoch,b.long);assertEquals(0,b.get().toInt());assertEquals(1,b.get().toInt())
            assertEquals(0,b.get().toInt());val sequence=b.long
            assertEquals(3,b.int);assertArrayEquals(byteArrayOf(7,8,9),ByteArray(b.remaining()).also{b.get(it)})
            assertEquals(401,request(server.url,"/batch",command).code)
            assertEquals(204,request(server.url,"/batch",batch(sequence)).code)
            assertEquals(200,request(server.url,"/leave",body("leave")).code);assertEquals(0,frames.viewerCount())
            assertEquals(401,request(server.url,"/media",media(0)).code)
            assertEquals(401,request(server.url,"/batch",batch()).code)
            // A browser-only disconnect leaves the capture and server alive, same URL and PIN.
            assertFalse(frames.idleExpired())
            fun rejoin(){
                val fresh=challenge();id=fresh.first;key=fresh.second;count=0
                assertEquals(200,request(server.url,"/join",body("join",JSONObject().put("pin","01234567"))).code)
                assertTrue(JSONObject(String(decrypt(request(server.url,"/status",body("status")).data))).getBoolean("authenticated"))
            }
            rejoin()
            // A heartbeat renews the viewer lease. A lost browser cannot lock out reconnection indefinitely.
            now+=14_000
            assertEquals(200,request(server.url,"/status",body("status")).code)
            now+=14_000
            assertEquals(409,request(server.url,"/challenge",JSONObject().put("publicKey",encoded)).code)
            now+=1_000
            assertEquals(401,request(server.url,"/status",body("status")).code)
            assertFalse(frames.idleExpired())
            rejoin()
            assertEquals(200,request(server.url,"/leave",body("leave")).code)
            now+=DirectFrames.IDLE_LIMIT_MS-1000
            assertFalse(frames.idleExpired())
            val pending=challenge();id=pending.first;key=pending.second;count=0
            assertEquals(401,request(server.url,"/join",body("join",JSONObject().put("pin","11111111"))).code)
            now+=1000
            assertTrue("Unauthenticated requests cannot extend idle timeout",frames.idleExpired())
            assertEquals(503,request(server.url,"/challenge",JSONObject().put("publicKey",encoded)).code)
        }
        frames.close()
    }
}
