package com.olgun.ekrankoprusu

import org.json.JSONObject
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/** One PIN-authenticated viewer, ephemeral encrypted media and replay-protected requests. */
class DirectFrames(private val clock: () -> Long = { System.nanoTime()/1_000_000 }) : AutoCloseable {
    private data class Session(val address:InetAddress,val crypto:FrameCrypto,var last:Long,
        var counter:Long=0,var authenticated:Boolean=false,var viewed:Boolean=false)
    private val sessions=linkedMapOf<String,Session>()
    internal val media=MediaBuffer()
    @Volatile private var closed=false
    private var wrong=0
    private var window=clock()
    private var lastViewerActivity=window
    @Synchronized fun challenge(address:InetAddress,encodedPublic:String):JSONObject {
        prune()
        if(closed)throw BridgeException(503,"Paylaşım durduruldu. Telefonda yeniden başlatın.")
        if(sessions.values.any{it.authenticated})throw BridgeException(409,"Bir bilgisayar zaten bağlı.")
        if(sessions.size>=6)throw BridgeException(429,"Çok fazla bağlantı isteği. Biraz bekleyin.")
        if(encodedPublic.length !in 80..100)throw BridgeException(400,"Anahtar geçersiz.")
        val crypto=try{FrameCrypto.negotiate(Base64.getDecoder().decode(encodedPublic))}catch(_:Exception){throw BridgeException(400,"Anahtar geçersiz.")}
        val id=UUID.randomUUID().toString()
        sessions[id]=Session(address,crypto,clock())
        return JSONObject().put("id",id).put("publicKey",Base64.getEncoder().encodeToString(crypto.publicKey))
            .put("salt",Base64.getEncoder().encodeToString(crypto.salt)).put("protocol",2)
    }
    private fun checked(address:InetAddress,id:String,encoded:String,action:String):Pair<Session,JSONObject> {
        prune()
        if(closed)throw BridgeException(503,"Paylaşım durduruldu. Telefonda yeniden başlatın.")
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
        val now=clock()
        if(now-window>=30_000){window=now;wrong=0}
        if(wrong>=5){sessions.remove(id);throw BridgeException(429,"Çok fazla PIN denemesi. 30 saniye bekleyin.")}
        if(!MessageDigest.isEqual(pin.toByteArray(),body.optString("pin").toByteArray())){
            wrong++;sessions.remove(id);throw BridgeException(401,"PIN yanlış.")
        }
        if(sessions.values.any{it.authenticated}){sessions.remove(id);throw BridgeException(409,"Başka bir bilgisayar zaten bağlı.")}
        sessions.entries.removeAll{it.key!=id};s.authenticated=true;s.last=now;lastViewerActivity=now
        media.clearParts()
        // The sharing owner already granted Android screen-capture consent and started this session.
        // A valid encrypted session PIN authorizes this single viewer immediately.
        return JSONObject().put("authenticated",true)
    }
    @Synchronized fun status(address:InetAddress,id:String,encoded:String):ByteArray {
        val(s,_)=checked(address,id,encoded,"status")
        if(!s.authenticated)throw BridgeException(401,"PIN gerekli.")
        s.last=clock();lastViewerActivity=s.last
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
            s.last=clock();lastViewerActivity=s.last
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
    fun batch(address:InetAddress,id:String,encoded:String):ByteArray? {
        val s:Session;val batch:MediaBuffer.Batch
        synchronized(this){
            val (session,body)=checked(address,id,encoded,"batch")
            s=session
            if(!s.authenticated)throw BridgeException(403,"Geçerli PIN ile bağlanın.")
            val epoch=body.optLong("generation",-1)
            val vAfter=body.optLong("videoAfter",-1)
            val aAfter=body.optLong("audioAfter",-1)
            if(epoch<0||vAfter<0||aAfter<0)throw BridgeException(400,"Geçersiz medya sırası.")
            s.last=clock();lastViewerActivity=s.last
            batch=media.batch(epoch,vAfter,aAfter,body.optBoolean("audio"))
        }
        if(!batch.restart&&batch.parts.isEmpty())return null
        val data=ByteBuffer.allocate(10+batch.parts.sumOf{13+it.data.size})
        data.putLong(batch.generation).put(((if(batch.restart)1 else 0) or (if(batch.audio)2 else 0)).toByte())
            .put(batch.parts.size.toByte())
        for(p in batch.parts)data.put((if(p.video)0 else 1).toByte()).putLong(p.seq).putInt(p.data.size).put(p.data)
        val encrypted=s.crypto.seal(data.array())
        synchronized(this){
            if(closed||sessions[id]!==s||!s.authenticated)throw BridgeException(401,"Oturum sona erdi.")
            if(batch.parts.any{it.video})s.viewed=true
        }
        return encrypted
    }
    @Synchronized fun leave(address:InetAddress,id:String,encoded:String) {
        val (s,_)=checked(address,id,encoded,"leave")
        sessions.remove(id)
        if(s.authenticated){lastViewerActivity=clock();media.clearParts()}
    }
    @Synchronized fun prune(){
        if(closed)return
        val instant=clock()
        val removedViewer=sessions.values.any{it.authenticated && instant-it.last>=VIEWER_LEASE_MS}
        sessions.entries.removeAll{instant-it.value.last >= if(it.value.authenticated) VIEWER_LEASE_MS else CHALLENGE_LEASE_MS}
        if(removedViewer)media.clearParts()
        // No challenge/invalid PIN may prolong a screen capture without a viewer.
        if(sessions.values.none{it.authenticated} && instant-lastViewerActivity>=IDLE_LIMIT_MS)disable()
    }
    @Synchronized fun viewerCount()=sessions.values.count{it.authenticated&&it.viewed}
    @Synchronized fun idleExpired():Boolean {prune();return closed}
    @Synchronized fun hasAuthenticatedViewer():Boolean {prune();return sessions.values.any{it.authenticated}}
    fun hasFrame()=media.ready()
    @Synchronized fun disable(){closed=true;sessions.clear();media.disable()}
    override fun close(){disable()}
    companion object{
        internal const val VIEWER_LEASE_MS=15_000L
        private const val CHALLENGE_LEASE_MS=30_000L
        internal const val IDLE_LIMIT_MS=300_000L
    }
}
