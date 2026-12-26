package com.olgun.ekrankoprusu

import java.util.ArrayDeque

/** Bounded in-memory fragments; all video fragments begin with an independently decodable frame.
 * Batch cursors use a common timeline and force a fresh live-edge start if a viewer falls behind. */
internal class MediaBuffer {
    data class Part(val seq:Long,val startUs:Long,val bytes:ByteArray)
    data class Track(val format:FragmentedMp4.Format,val parts:ArrayDeque<Part> = ArrayDeque(),var bytes:Int=0)
    data class Packet(val generation:Long,val sequence:Long,val codec:String,val data:ByteArray)
    data class BatchPart(val video:Boolean,val seq:Long,val data:ByteArray)
    data class Batch(val generation:Long,val audio:Boolean,val restart:Boolean,val parts:List<BatchPart>)
    private var generation=1L
    private var video:Track?=null
    private var audio:Track?=null
    private var audioExpected=false
    private var audioAvailable=false
    private var closed=false
    private var serial=0L

    @Synchronized fun reset(withAudio:Boolean):Long {
        generation++;video=null;audio=null;audioExpected=withAudio;audioAvailable=withAudio;return generation
    }
    @Synchronized fun configure(epoch:Long,isVideo:Boolean,format:FragmentedMp4.Format) {
        if(closed||generation!=epoch)return
        if(isVideo)video=Track(format) else if(audioExpected)audio=Track(format)
    }
    @Synchronized fun audioFailed(epoch:Long) {
        if(generation==epoch){audioExpected=false;audioAvailable=false;audio=null}
    }
    @Synchronized fun publish(epoch:Long,isVideo:Boolean,startUs:Long,data:ByteArray) {
        if(closed||generation!=epoch||data.isEmpty()||data.size>5_000_000)return
        val track=(if(isVideo)video else audio)?:return
        track.parts.addLast(Part(++serial,startUs,data));track.bytes+=data.size
        while(track.parts.size>1 && (track.bytes>8_000_000||track.parts.size>48||
                    startUs-track.parts.first.startUs>4_000_000)) {
            track.bytes-=track.parts.removeFirst().bytes.size
        }
        updateAudioAvailability()
    }
    // Silence produces AAC frames. If the source actually stalls, don't freeze the video.
    // The audio track can rejoin as soon as fresh synchronized fragments return.
    private fun updateAudioAvailability(){
        if(!audioExpected)return
        val v=video?.parts?.peekLast()?:return
        val a=audio?.parts?.peekLast()
        val lag=v.startUs-(a?.startUs?:video!!.parts.first.startUs)
        if(audioAvailable && lag>2_500_000)audioAvailable=false
        else if(!audioAvailable && a!=null && kotlin.math.abs(v.startUs-a.startUs)<=800_000)audioAvailable=true
    }
    @Synchronized fun ready()=video?.parts?.isNotEmpty()==true && (!audioAvailable||audio?.parts?.isNotEmpty()==true)
    @Synchronized fun hasAudio()=audioAvailable
    @Synchronized fun state()=generation
    @Synchronized fun next(isVideo:Boolean,epoch:Long,after:Long):Packet? {
        if(closed||!ready())return null
        val track=(if(isVideo)video else if(audioAvailable)audio else null)?:return null
        if(epoch!=generation||after<0)return Packet(generation,0,track.format.codec,track.format.init)
        val anchor=video!!.parts.first.startUs
        val eligible=if(isVideo)track.parts else track.parts.filter {it.startUs>=anchor-250_000}
        val p=eligible.firstOrNull {it.seq>after}?:return null
        return Packet(generation,p.seq,track.format.codec,p.bytes)
    }

    @Synchronized fun batch(epoch:Long,videoAfter:Long,audioAfter:Long,withAudio:Boolean):Batch {
        fun result(restart:Boolean,parts:List<BatchPart> = emptyList())=Batch(generation,audioAvailable,restart,parts)
        if(closed||epoch!=generation||withAudio!=audioAvailable)return result(true)
        if(!ready())return result(false)
        val v=video!!.parts
        val a=if(withAudio)audio!!.parts else null
        fun stale(track:ArrayDeque<Part>,cursor:Long):Boolean{
            if(cursor<=0)return false
            val current=track.firstOrNull{it.seq==cursor}?:return true
            return track.last.startUs-current.startUs>2_500_000
        }
        if(stale(v,videoAfter)||(a!=null&&stale(a,audioAfter)))return result(true)
        // Initial playback starts at a recent common A/V point rather than draining old queued frames.
        val anchor=if(videoAfter==0L){
            val commonEnd=minOf(v.last.startUs,a?.last?.startUs?:v.last.startUs)
            val commonStart=maxOf(v.first.startUs,a?.first?.startUs?.minus(250_000)?:v.first.startUs)
            v.firstOrNull{it.startUs>=maxOf(commonStart,commonEnd-900_000)}?.startUs?:return result(false)
        }else v.firstOrNull{it.seq==videoAfter}?.startUs?:v.first.startUs
        val selected=mutableListOf<BatchPart>()
        var bytes=0
        fun add(list:List<Part>,isVideo:Boolean,limit:Int){
            for(part in list.take(limit)){
                if(selected.isNotEmpty()&&bytes+part.bytes.size>5_500_000)break
                selected.add(BatchPart(isVideo,part.seq,part.bytes));bytes+=part.bytes.size
            }
        }
        add(v.filter{it.seq>videoAfter&&it.startUs>=anchor},true,2)
        if(a!=null){
            val audioAnchor=if(audioAfter==0L)anchor-250_000 else Long.MIN_VALUE
            add(a.filter{it.seq>audioAfter&&it.startUs>=audioAnchor},false,8)
        }
        return result(false,selected)
    }
    /** Remove old buffered fragments when a viewer leaves or a new one joins. */
    @Synchronized fun clearParts(){
        for(track in listOfNotNull(video,audio)){track.parts.clear();track.bytes=0}
    }
    @Synchronized fun disable(){closed=true;video=null;audio=null}
}
