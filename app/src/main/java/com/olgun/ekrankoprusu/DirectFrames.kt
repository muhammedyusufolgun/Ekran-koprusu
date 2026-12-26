package com.olgun.ekrankoprusu

import org.json.JSONObject
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/** One PIN-authenticated viewer, ephemeral encrypted media and replay-protected requests. */
class DirectFrames : AutoCloseable {
    private data class Session(val address:InetAddress,val crypto:FrameCrypto,var last:Long,
        var counter:Long=0,var authenticated:Boolean=false,var viewed:Boolean=false)
    private val sessions=linkedMapOf<String,Session>()
    internal val media=MediaBuffer()
    @Volatile private var closed=false
    private var wrong=0
    private var window=now()
    @Synchronized fun challenge(address:InetAddress,encodedPublic:String):JSONObject {
        if(closed)throw BridgeException(503,"Paylaşım durduruldu.")
        prune()
        if(sessions.values.any{it.authenticated})throw BridgeException(409,"Bir bilgisayar zaten bağlı.")
        if(sessions.size>=6)throw BridgeException(429,"Çok fazla bağlantı isteği. Biraz bekleyin.")
        if(encodedPublic.length !in 80..100)throw BridgeException(400,"Anahtar geçersiz.")
        val crypto=try{FrameCrypto.negotiate(Base64.getDecoder().decode(encodedPublic))}catch(_:Exception){throw BridgeException(400,"Anahtar geçersiz.")}
        val id=UUID.randomUUID().toString()
        sessions[id]=Session(address,crypto,now())
        return JSONObject().put("id",id).put("publicKey",Base64.getEncoder().encodeToString(crypto.publicKey))
            .put("salt",Base64.getEncoder().encodeToString(crypto.salt)).put("version","1.6")
    }
    private fun checked(address:InetAddress,id:String,encoded:String,action:String):Pair<Session,JSONObject> {
        if(closed)throw BridgeException(503,"Paylaşım durduruldu.")
        prune()
        val s=sessions[id]?.takeIf{it.address==address}?:throw BridgeException(401,"Oturum sona erdi. Yeniden bağlanın.")
        val plain=try{
            val packet=Base64.getDecoder().decode(encoded)
            val counter=ByteBuffer.wrap(packet,4,8).long
            require(counter>s.counter)
            val body=JSONObject(String(s.crypto.open(packet),Charsets.UTF_8))
            require(body.optString("action")==action && body.optString("id")==id)
            s.counter=counter
            body
        }catch(_:Exception){throw BridgeException(401,"Şifreli istek doğrulanamadı.")}
        return s to plain
    }
    @Synchronized fun authenticate(address:InetAddress,id:String,encoded:String,pin:String):JSONObject {
        val (s,body)=checked(address,id,encoded,"join")
        if(s.authenticated)throw BridgeException(409,"Oturum zaten doğrulandı.")
        val now=now()
        if(now-window>=30_000){window=now;wrong=0}
        if(wrong>=5){sessions.remove(id);throw BridgeException(429,"Çok fazla PIN denemesi. 30 saniye bekleyin.")}
        if(!MessageDigest.isEqual(pin.toByteArray(),body.optString("pin").toByteArray())){
            wrong++;sessions.remove(id);throw BridgeException(401,"PIN yanlış.")
        }
        if(sessions.values.any{it.authenticated}){sessions.remove(id);throw BridgeException(409,"Başka bir bilgisayar zaten bağlı.")}
        sessions.entries.removeAll{it.key!=id};s.authenticated=true;s.last=now
        // The sharing owner already granted Android screen-capture consent and started this session.
        // A valid encrypted session PIN authorizes this single viewer immediately.
        return JSONObject().put("authenticated",true)
    }
    @Synchronized fun status(address:InetAddress,id:String,encoded:String):ByteArray {
        val(s,_)=checked(address,id,encoded,"status")
        if(!s.authenticated)throw BridgeException(401,"PIN gerekli.")
        s.last=now()
        return s.crypto.seal(JSONObject().put("authenticated",true).put("audio",media.hasAudio())
            .put("ready",media.ready()).put("generation",media.state()).toString().toByteArray(Charsets.UTF_8))
    }
    fun packet(address:InetAddress,id:String,encoded:String):ByteArray? {
        val s:Session;val part:MediaBuffer.Packet
        synchronized(this){
            val (session,body)=checked(address,id,encoded,"media")
            s=session
            if(!s.authenticated)throw BridgeException(403,"Geçerli PIN ile bağlanın.")
            val track=body.optString("track")
            if(track !in listOf("video","audio"))throw BridgeException(400,"Geçersiz medya kanalı.")
            s.last=now()
            part=media.next(track=="video",body.optLong("generation",-1),body.optLong("after",-1))?:return null
        }
        val codec=part.codec.toByteArray(Charsets.US_ASCII)
        val data=ByteBuffer.allocate(18+codec.size+part.data.size).putLong(part.generation).putLong(part.sequence)
            .putShort(codec.size.toShort()).put(codec).put(part.data).array()
        val encrypted=s.crypto.seal(data)
        synchronized(this){
            if(closed||sessions[id]!==s||!s.authenticated)throw BridgeException(401,"Oturum sona erdi.")
            if(part.sequence>0)s.viewed=true
        }
        return encrypted
    }
    @Synchronized fun leave(address:InetAddress,id:String,encoded:String) {
        checked(address,id,encoded,"leave");sessions.remove(id)
    }
    @Synchronized fun prune(){
        val instant=now()
        sessions.entries.removeAll{instant-it.value.last > 30_000}
    }
    @Synchronized fun viewerCount()=sessions.values.count{it.authenticated&&it.viewed}
    fun hasFrame()=media.ready()
    @Synchronized fun disable(){closed=true;sessions.clear();media.disable()}
    override fun close(){disable()}
    companion object{private fun now()=System.nanoTime()/1_000_000}
}
