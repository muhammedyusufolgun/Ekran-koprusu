package com.olgun.ekrankoprusu

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/** ISO BMFF fragmented MP4, one track per SourceBuffer. AVC without B frames; AAC-LC. */
internal object FragmentedMp4 {
    const val VIDEO_SCALE = 90_000
    const val AUDIO_SCALE = 48_000
    data class Sample(val data: ByteArray, val duration: Int, val sync: Boolean = true)
    data class Format(val codec: String, val init: ByteArray, val scale: Int)

    private fun bytes(block: DataOutputStream.()->Unit): ByteArray {
        val b = ByteArrayOutputStream()
        DataOutputStream(b).use { it.block() }
        return b.toByteArray()
    }
    private fun DataOutputStream.ascii(s:String) = write(s.toByteArray(Charsets.US_ASCII))
    private fun box(type:String, vararg contents: ByteArray):ByteArray = bytes {
        writeInt(8+contents.sumOf { it.size }); ascii(type); contents.forEach { write(it) }
    }
    private fun full(type:String, version:Int, flags:Int, body:ByteArray):ByteArray =
        box(type, bytes { writeInt((version shl 24) or flags); write(body) })
    private fun DataOutputStream.zeros(n:Int) = write(ByteArray(n))
    private fun DataOutputStream.matrix() { writeInt(0x10000);writeInt(0);writeInt(0);writeInt(0);writeInt(0x10000);writeInt(0);writeInt(0);writeInt(0);writeInt(0x40000000) }
    private fun descriptor(tag:Int, data:ByteArray):ByteArray {
        require(data.size<128)
        return byteArrayOf(tag.toByte(),data.size.toByte())+data
    }

    // Accept codec Annex B, length-prefixed AVC, or individual parameter NALs.
    fun nals(data:ByteArray):List<ByteArray> {
        fun start(i:Int):Int = when {
            i+3<data.size && data[i]==0.toByte() && data[i+1]==0.toByte() && data[i+2]==0.toByte() && data[i+3]==1.toByte() -> 4
            i+2<data.size && data[i]==0.toByte() && data[i+1]==0.toByte() && data[i+2]==1.toByte() -> 3
            else -> 0
        }
        if(start(0)>0) {
            val out=mutableListOf<ByteArray>(); var pos=0
            while(pos<data.size) {
                val skip=start(pos); if(skip==0) break
                val begin=pos+skip; pos=begin
                while(pos<data.size && start(pos)==0) pos++
                if(pos>begin) out.add(data.copyOfRange(begin,pos))
            }
            return out
        }
        if(data.size>=5) {
            val out=mutableListOf<ByteArray>(); val b=ByteBuffer.wrap(data)
            while(b.remaining()>=4) {
                val n=b.int
                if(n<=0||n>b.remaining()) {out.clear();break}
                out.add(ByteArray(n).also { b.get(it) })
            }
            if(out.isNotEmpty() && !b.hasRemaining()) return out
        }
        return listOf(data)
    }
    fun avcSample(data:ByteArray):ByteArray = bytes {
        for (n in nals(data)) if(n.isNotEmpty() && (n[0].toInt() and 31) !in 7..9) {writeInt(n.size);write(n)}
    }
    fun avc(width:Int,height:Int,csd:List<ByteArray>):Format {
        val all=csd.flatMap{nals(it)}
        val sps=all.first{it.isNotEmpty() && (it[0].toInt() and 31)==7}
        val pps=all.first{it.isNotEmpty() && (it[0].toInt() and 31)==8}
        require(sps.size>=4 && sps.size<=65535 && pps.size<=65535)
        val avcc=box("avcC",bytes {writeByte(1);write(sps,1,3);writeByte(0xff);writeByte(0xe1);writeShort(sps.size);write(sps);writeByte(1);writeShort(pps.size);write(pps)})
        val entry=box("avc1",bytes {
            zeros(6);writeShort(1);zeros(16);writeShort(width);writeShort(height)
            writeInt(0x480000);writeInt(0x480000);writeInt(0);writeShort(1);zeros(32);writeShort(24);writeShort(-1)
            write(avcc)
        })
        val codec="avc1."+sps.copyOfRange(1,4).joinToString("") { "%02x".format(it.toInt() and 255) }
        return Format(codec, initialization(true,width,height,VIDEO_SCALE,entry), VIDEO_SCALE)
    }
    fun aac(asc:ByteArray,channels:Int=2):Format {
        require(asc.size in 2..16)
        val decoder=descriptor(4,bytes {writeByte(0x40);writeByte(0x15);zeros(3);writeInt(192000);writeInt(160000);write(descriptor(5,asc))})
        val es=descriptor(3,bytes {writeShort(2);writeByte(0);write(decoder);write(descriptor(6,byteArrayOf(2)))})
        val entry=box("mp4a",bytes {zeros(6);writeShort(1);zeros(8);writeShort(channels);writeShort(16);zeros(4);writeInt(AUDIO_SCALE shl 16);write(full("esds",0,0,es))})
        return Format("mp4a.40.2",initialization(false,0,0,AUDIO_SCALE,entry),AUDIO_SCALE)
    }
    private fun initialization(video:Boolean,w:Int,h:Int,scale:Int,entry:ByteArray):ByteArray {
        val id=if(video) 1 else 2
        val ftyp=box("ftyp",bytes {ascii("iso6");writeInt(1);ascii("iso6");ascii("isom");ascii("mp41");if(video)ascii("avc1")})
        val mvhd=full("mvhd",0,0,bytes {zeros(8);writeInt(1000);writeInt(0);writeInt(0x10000);writeShort(0x100);zeros(10);matrix();zeros(24);writeInt(3)})
        val tkhd=full("tkhd",0,7,bytes {zeros(8);writeInt(id);zeros(16);writeShort(0);writeShort(0);writeShort(if(video)0 else 0x100);writeShort(0);matrix();writeInt(w shl 16);writeInt(h shl 16)})
        val mdhd=full("mdhd",0,0,bytes {zeros(8);writeInt(scale);writeInt(0);writeShort(0x55c4);writeShort(0)})
        val hdlr=full("hdlr",0,0,bytes {writeInt(0);ascii(if(video)"vide" else "soun");zeros(12);ascii(if(video)"VideoHandler" else "SoundHandler");writeByte(0)})
        val mediaHeader=if(video)full("vmhd",0,1,ByteArray(8)) else full("smhd",0,0,ByteArray(4))
        val dinf=box("dinf",full("dref",0,0,bytes {writeInt(1);write(full("url ",0,1,byteArrayOf()))}))
        val stbl=box("stbl",full("stsd",0,0,bytes {writeInt(1);write(entry)}),
            full("stts",0,0,ByteArray(4)),full("stsc",0,0,ByteArray(4)),
            full("stsz",0,0,ByteArray(8)),full("stco",0,0,ByteArray(4)))
        val trak=box("trak",tkhd,box("mdia",mdhd,hdlr,box("minf",mediaHeader,dinf,stbl)))
        val trex=full("trex",0,0,bytes {writeInt(id);writeInt(1);zeros(12)})
        return ftyp+box("moov",mvhd,trak,box("mvex",trex))
    }
    fun fragment(video:Boolean,seq:Int,start:Long,samples:List<Sample>):ByteArray {
        require(samples.isNotEmpty() && start>=0)
        val id=if(video)1 else 2
        fun moof(offset:Int)=box("moof",full("mfhd",0,0,bytes {writeInt(seq)}),
            box("traf",full("tfhd",0,0x020000,bytes {writeInt(id)}),
                full("tfdt",1,0,bytes {writeLong(start)}),
                full("trun",0,0x701,bytes {
                    writeInt(samples.size);writeInt(offset)
                    samples.forEach {writeInt(it.duration.coerceAtLeast(1));writeInt(it.data.size);writeInt(if(it.sync)0x02000000 else 0x01010000)}
                })))
        val header=moof(moof(0).size+8)
        return header+box("mdat",bytes {samples.forEach {write(it.data)}})
    }
}
