package com.olgun.ekrankoprusu

import org.junit.Assert.*
import org.junit.Test

class MediaBufferTest {
    private val format=FragmentedMp4.Format("avc1.42c01f",byteArrayOf(1,2,3),90000)
    private val audioFormat=FragmentedMp4.Format("mp4a.40.2",byteArrayOf(4,5,6),48000)

    @Test fun recentAlignedBatchAndStaleCursorRecovery(){
        val buffer=MediaBuffer()
        val epoch=buffer.reset(true)
        buffer.configure(epoch,true,format);buffer.configure(epoch,false,audioFormat)
        for(i in 0..12){
            val t=i*500_000L
            buffer.publish(epoch,true,t,byteArrayOf(i.toByte()))
            buffer.publish(epoch,false,t,byteArrayOf(i.toByte()))
            buffer.publish(epoch,false,t+250_000,byteArrayOf(i.toByte()))
        }
        assertTrue(buffer.ready());assertTrue(buffer.hasAudio())
        val initial=buffer.batch(epoch,0,0,true)
        assertFalse(initial.restart)
        val vp=initial.parts.filter{it.video};val ap=initial.parts.filter{!it.video}
        assertTrue(vp.isNotEmpty()&&ap.isNotEmpty())
        assertTrue(vp.first().data[0].toInt()>=10)
        assertTrue(ap.first().data[0].toInt()>=9)
        assertTrue(vp.size<=2&&ap.size<=8)
        val next=buffer.batch(epoch,vp.last().seq,ap.last().seq,true)
        assertFalse(next.restart)
        assertTrue(next.parts.all{if(it.video)it.seq>vp.last().seq else it.seq>ap.last().seq})
        assertTrue(buffer.batch(epoch,1,1,true).restart)
        assertTrue(buffer.batch(epoch+1,0,0,true).restart)
        assertTrue(buffer.batch(epoch,0,0,false).restart)
    }
    @Test fun stalledAudioDoesNotFreezeVideoAndCanRecover(){
        val buffer=MediaBuffer();val epoch=buffer.reset(true)
        buffer.configure(epoch,true,format);buffer.configure(epoch,false,audioFormat)
        buffer.publish(epoch,true,0,byteArrayOf(1))
        buffer.publish(epoch,false,0,byteArrayOf(2))
        assertTrue(buffer.hasAudio())
        for(i in 1..8)buffer.publish(epoch,true,i*500_000L,byteArrayOf(3))
        assertFalse(buffer.hasAudio());assertTrue(buffer.ready())
        assertTrue(buffer.batch(epoch,0,0,true).restart)
        assertTrue(buffer.batch(epoch,0,0,false).parts.all{it.video})
        buffer.publish(epoch,false,4_000_000,byteArrayOf(4))
        assertTrue(buffer.hasAudio())
        assertTrue(buffer.batch(epoch,0,0,false).restart)
        assertTrue(buffer.batch(epoch,0,0,true).parts.any{!it.video})
        buffer.clearParts();assertFalse(buffer.ready())
        buffer.disable();assertTrue(buffer.batch(epoch,0,0,true).restart)
    }
}
