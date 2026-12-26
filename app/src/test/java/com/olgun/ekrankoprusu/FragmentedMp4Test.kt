package com.olgun.ekrankoprusu

import org.junit.Test
import org.junit.Assert.*
import java.nio.ByteBuffer

class FragmentedMp4Test {
    @Test fun avcAndAacInitializationAndDataOffsets(){
        val sps=byteArrayOf(0x67,0x42,0xc0.toByte(),0x1f,0x01)
        val pps=byteArrayOf(0x68,0x01)
        val v=FragmentedMp4.avc(1080,1920,listOf(byteArrayOf(0,0,0,1)+sps,byteArrayOf(0,0,1)+pps))
        assertEquals("avc1.42c01f",v.codec)
        assertEquals("ftyp",String(v.init,4,4))
        assertTrue(String(v.init,Charsets.ISO_8859_1).contains("avcC"))
        val a=FragmentedMp4.aac(byteArrayOf(0x11,0x90.toByte()))
        assertTrue(String(a.init,Charsets.ISO_8859_1).contains("esds"))
        val payload=byteArrayOf(1,2,3)
        val frag=FragmentedMp4.fragment(true,1,90000,listOf(FragmentedMp4.Sample(payload,3000)))
        val size=ByteBuffer.wrap(frag).int
        assertEquals("mdat",String(frag,size+4,4))
        assertArrayEquals(payload,frag.copyOfRange(size+8,frag.size))
        val trun=String(frag,Charsets.ISO_8859_1).indexOf("trun")
        assertEquals(size+8,ByteBuffer.wrap(frag,trun+12,4).int)
    }
    @Test fun generationAndBoundedSegments() {
        val b=MediaBuffer();val e=b.reset(false)
        b.configure(e,true,FragmentedMp4.Format("avc1.42c01f",byteArrayOf(1),90000))
        for(i in 0..60)b.publish(e,true,i*1_000_000L,ByteArray(64))
        assertTrue(b.ready());assertEquals(0L,b.next(true,-1,-1)!!.sequence)
        assertTrue(b.next(true,e,0)!!.sequence>40)
        val e2=b.reset(true);assertNotEquals(e,e2);assertFalse(b.ready())
    }
}
