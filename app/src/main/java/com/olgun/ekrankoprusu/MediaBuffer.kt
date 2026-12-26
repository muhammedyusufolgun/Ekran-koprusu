package com.olgun.ekrankoprusu

import java.util.ArrayDeque

/** Bounded in-memory media segments. Every video fragment starts with an IDR.
 * A slow viewer restarts at a recent independently decodable fragment. */
internal class MediaBuffer {
    data class Part(val seq:Long,val startUs:Long,val bytes:ByteArray)
    data class Track(val format:FragmentedMp4.Format,val parts:ArrayDeque<Part> = ArrayDeque(),var bytes:Int=0)
    data class Packet(val generation:Long,val sequence:Long,val codec:String,val data:ByteArray)
    private var generation=1L
    private var video:Track?=null
    private var audio:Track?=null
    private var audioExpected=false
    private var closed=false
    private var serial=0L
    @Synchronized fun reset(withAudio:Boolean):Long {
        generation++;video=null;audio=null;audioExpected=withAudio;return generation
    }
    @Synchronized fun configure(epoch:Long,isVideo:Boolean,format:FragmentedMp4.Format) {
        if(closed||generation!=epoch)return
        if(isVideo)video=Track(format) else audio=Track(format)
    }
    @Synchronized fun audioFailed(epoch:Long) {
        if(generation==epoch){audioExpected=false;audio=null}
    }
    @Synchronized fun publish(epoch:Long,isVideo:Boolean,startUs:Long,data:ByteArray) {
        if(closed||generation!=epoch||data.isEmpty()||data.size>5_000_000)return
        val track=(if(isVideo)video else audio)?:return
        track.parts.addLast(Part(++serial,startUs,data));track.bytes+=data.size
        while(track.parts.size>1 && (track.bytes>12_000_000||track.parts.size>48||
                    startUs-track.parts.first.startUs>8_000_000)) {
            track.bytes-=track.parts.removeFirst().bytes.size
        }
    }
    @Synchronized fun ready()=video?.parts?.isNotEmpty()==true && (!audioExpected||audio?.parts?.isNotEmpty()==true)
    @Synchronized fun hasAudio()=audioExpected
    @Synchronized fun state()=generation
    @Synchronized fun next(isVideo:Boolean,epoch:Long,after:Long):Packet? {
        if(closed||!ready())return null
        val track=(if(isVideo)video else audio)?:return null
        if(epoch!=generation||after<0)return Packet(generation,0,track.format.codec,track.format.init)
        val anchor=video!!.parts.first.startUs
        val eligible=if(isVideo)track.parts else track.parts.filter {it.startUs>=anchor-250_000}
        val p=eligible.firstOrNull {it.seq>after}?:return null
        return Packet(generation,p.seq,track.format.codec,p.bytes)
    }
    /** Remove stored fragments when a viewer leaves or a new one joins. Keep init segments/codecs. */
    @Synchronized fun clearParts(){
        for(track in listOfNotNull(video,audio)){track.parts.clear();track.bytes=0}
    }
    @Synchronized fun disable(){closed=true;video=null;audio=null}
}
