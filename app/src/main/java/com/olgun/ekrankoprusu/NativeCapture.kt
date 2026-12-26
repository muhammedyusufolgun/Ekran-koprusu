package com.olgun.ekrankoprusu

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import kotlin.math.roundToInt

/** Hardware surface AVC + Android-authorized playback-only AAC. No microphone source, no file writes. */
class NativeCapture(
    private val context: Context,
    private val permission: Intent,
    private val frames: DirectFrames,
    private val onStopped: () -> Unit,
    private val onResize: (Int, Int) -> Unit,
    private val onError: (String) -> Unit
) : AutoCloseable {
    private val callbacks=HandlerThread("Ekran-Capture-Callbacks").apply {start()}
    private val handler=Handler(callbacks.looper)
    private var projection:MediaProjection?=null
    private var display:VirtualDisplay?=null
    private var video:VideoEncoder?=null
    private var audio:PlaybackEncoder?=null
    private var requestedSize:Pair<Int,Int>?=null
    private var closed=false
    private val callback=object:MediaProjection.Callback(){
        override fun onStop(){onStopped()}
        override fun onCapturedContentResize(width:Int,height:Int){if(width>0&&height>0)onResize(width,height)}
    }
    private val media get()=frames.media
    private fun clockUs()=System.nanoTime()/1000L
    private fun size(w:Int,h:Int):Pair<Int,Int> = CaptureSizing.size(w,h).let { (it.first and -2).coerceAtLeast(2) to (it.second and -2).coerceAtLeast(2) }

    fun start(width:Int,height:Int) {
        val manager=context.getSystemService(MediaProjectionManager::class.java)
        val p=manager.getMediaProjection(Activity.RESULT_OK,permission)?:error("MediaProjection izni yok")
        projection=p;p.registerCallback(callback,handler)
        configure(width,height)
    }
    fun resize(width:Int,height:Int) {
        if(!closed && size(width,height)!=requestedSize)configure(width,height)
    }
    private fun configure(width:Int,height:Int) {
        val p=projection?:error("Paylaşım sona erdi")
        val wanted=size(width,height)
        val wantAudio=Build.VERSION.SDK_INT>=29 && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED
        display?.surface=null
        video?.close();video=null;audio?.close();audio=null
        val epoch=media.reset(wantAudio)
        val origin=clockUs()
        // Keep native aspect ratio. If an encoder cannot handle the requested size, lower its resolution explicitly.
        val choices=listOf(1.0,.85,.67,.5).map { ratio ->
            ((wanted.first*ratio).roundToInt() and -2).coerceAtLeast(2) to ((wanted.second*ratio).roundToInt() and -2).coerceAtLeast(2)
        }.distinct()
        var encoder:VideoEncoder?=null
        for((w,h) in choices) {
            // Prefer short GOPs/low latency, but preserve resolution on encoders that reject these optional settings.
            encoder=runCatching {VideoEncoder(w,h,epoch,origin,true)}.getOrNull()
                ?:runCatching {VideoEncoder(w,h,epoch,origin,false)}.getOrNull()
            if(encoder!=null)break
        }
        val v=encoder?:error("H.264 encoder unavailable")
        video=v
        try {
            if(display==null) display=p.createVirtualDisplay("EkranKoprusu",v.width,v.height,context.resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,v.surface,null,handler)?:error("Sanal ekran oluşturulamadı")
            else {display?.resize(v.width,v.height,context.resources.displayMetrics.densityDpi);display?.surface=v.surface}
            requestedSize=wanted
            v.start()
            if(wantAudio && Build.VERSION.SDK_INT>=29) {
                try {audio=PlaybackEncoder(p,epoch,origin).also { it.start() }}
                catch(e:Exception){media.audioFailed(epoch);Log.w("EkranKoprusu","Playback capture unavailable",e)}
            }
        }catch(e:Exception){v.close();video=null;throw e}
    }

    private inner class VideoEncoder(val width:Int,val height:Int,private val epoch:Long,private val origin:Long,private val lowLatency:Boolean):AutoCloseable {
        private val codec=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val surface:Surface
        @Volatile private var running=true
        private var worker:Thread?=null
        init {
            var s:Surface?=null
            try {
                val format=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,width,height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE,((width.toLong()*height*3).coerceIn(2_000_000,9_000_000)).toInt())
                    setInteger(MediaFormat.KEY_FRAME_RATE,30)
                    if(lowLatency){setFloat(MediaFormat.KEY_I_FRAME_INTERVAL,.5f);setInteger(MediaFormat.KEY_LATENCY,1)}
                    else setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
                    setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                    setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER,33_333)
                    if(Build.VERSION.SDK_INT>=29){setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER,30f)}
                }
                codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
                s=codec.createInputSurface()
                codec.start()
                surface=checkNotNull(s)
            }catch(e:Exception){runCatching{s?.release()};runCatching{codec.release()};throw e}
        }
        fun start(){worker=Thread({drain()},"Ekran-AVC").also{it.start()}}
        private fun drain() {
            var configured=false
            var seq=0
            var firstPts=Long.MIN_VALUE
            var offset=0L
            var previous:Pair<ByteArray,Boolean>?=null
            var previousTime=0L
            var segmentStart=0L
            var samples=mutableListOf<FragmentedMp4.Sample>()
            val info=MediaCodec.BufferInfo()
            fun ticks(us:Long)=us*FragmentedMp4.VIDEO_SCALE/1_000_000
            fun emit(){
                if(samples.isNotEmpty()){
                    media.publish(epoch,true,segmentStart,FragmentedMp4.fragment(true,++seq,ticks(segmentStart),samples))
                    samples=mutableListOf()
                }
            }
            try {
                while(running){
                    val index=codec.dequeueOutputBuffer(info,20_000)
                    if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                        val f=codec.outputFormat
                        val csd=listOfNotNull(f.getByteBuffer("csd-0")?.copy(),f.getByteBuffer("csd-1")?.copy())
                        media.configure(epoch,true,FragmentedMp4.avc(width,height,csd));configured=true
                    }else if(index>=0){
                        val buffer=codec.getOutputBuffer(index)
                        val data=if(buffer!=null&&info.size>0){buffer.position(info.offset);buffer.limit(info.offset+info.size);buffer.copy()}else byteArrayOf()
                        codec.releaseOutputBuffer(index,false)
                        if(!configured||data.isEmpty()||info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG!=0)continue
                        val key=info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME!=0 || FragmentedMp4.nals(data).any{it.isNotEmpty()&&(it[0].toInt() and 31)==5}
                        if(firstPts==Long.MIN_VALUE){firstPts=info.presentationTimeUs;offset=(clockUs()-origin).coerceAtLeast(0)}
                        val time=(offset+info.presentationTimeUs-firstPts).coerceAtLeast(previousTime+1)
                        val current=FragmentedMp4.avcSample(data)
                        if(current.isEmpty())continue
                        previous?.let{(payload,sync)->
                            if(samples.isEmpty()&&sync)segmentStart=previousTime
                            if(samples.isNotEmpty()||sync) samples.add(FragmentedMp4.Sample(payload,(ticks(time)-ticks(previousTime)).coerceIn(1,180_000).toInt(),sync))
                        }
                        if(key&&samples.isNotEmpty())emit()
                        if(samples.size>180){samples.clear();codec.setParameters(android.os.Bundle().apply{putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0)})}
                        previous=current to key;previousTime=time
                    }
                }
            }catch(e:Exception){if(running){Log.e("EkranKoprusu","Video encoding stopped",e);onError("Video kodlayıcı durdu. Paylaşımı tekrar başlatın.")}}
        }
        override fun close(){running=false;runCatching{worker?.join(1500)};runCatching{codec.stop()};runCatching{codec.release()};runCatching{surface.release()}}
    }
    @android.annotation.TargetApi(29)
    @android.annotation.SuppressLint("MissingPermission")
    private inner class PlaybackEncoder(p:MediaProjection,private val epoch:Long,private val origin:Long):AutoCloseable {
        private val record:AudioRecord
        private val codec:MediaCodec
        @Volatile private var running=true
        private var worker:Thread?=null
        init {
            val format=AudioFormat.Builder().setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val config=AudioPlaybackCaptureConfiguration.Builder(p)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).build()
            val min=AudioRecord.getMinBufferSize(48_000,AudioFormat.CHANNEL_IN_STEREO,AudioFormat.ENCODING_PCM_16BIT)
            require(min>0)
            val rec=AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(maxOf(min*2,16384))
                .setAudioPlaybackCaptureConfig(config).build()
            var c:MediaCodec?=null
            try {
                check(rec.state==AudioRecord.STATE_INITIALIZED)
                c=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                val aac=MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,48_000,2).apply{
                    setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE,160_000);setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,4096)
                }
                c.configure(aac,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);c.start()
                rec.startRecording()
                record=rec;codec=c
            }catch(e:Exception){runCatching{rec.release()};runCatching{c?.release()};throw e}
        }
        fun start(){worker=Thread({loop()},"Ekran-AAC").also{it.start()}}
        private fun loop(){
            val info=MediaCodec.BufferInfo()
            var sampleCount=0L;var seq=0;var base=(clockUs()-origin).coerceAtLeast(0)
            var segmentStart=0L;var samples=mutableListOf<FragmentedMp4.Sample>()
            var configured=false
            try {
                while(running){
                    val input=codec.dequeueInputBuffer(10_000)
                    if(input>=0) {
                        val b=codec.getInputBuffer(input)!!;b.clear()
                        val count=record.read(b,minOf(b.capacity(),4096),AudioRecord.READ_BLOCKING)
                        if(count<0)error("Audio playback interrupted")
                        val n=count-count%4
                        codec.queueInputBuffer(input,0,n,base+sampleCount*1_000_000/48_000,0);sampleCount+=n/4
                    }
                    while(running){
                        val out=codec.dequeueOutputBuffer(info,0)
                        if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                            val csd=codec.outputFormat.getByteBuffer("csd-0")?.copy()?:byteArrayOf(0x11,0x90.toByte())
                            media.configure(epoch,false,FragmentedMp4.aac(csd));configured=true
                        }else if(out>=0){
                            val b=codec.getOutputBuffer(out)
                            val payload=if(b!=null&&info.size>0){b.position(info.offset);b.limit(info.offset+info.size);b.copy()}else byteArrayOf()
                            codec.releaseOutputBuffer(out,false)
                            if(!configured||payload.isEmpty()||info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG!=0)continue
                            if(samples.isEmpty())segmentStart=info.presentationTimeUs.coerceAtLeast(0)
                            samples.add(FragmentedMp4.Sample(payload,1024))
                            if(samples.size>=8){
                                media.publish(epoch,false,segmentStart,FragmentedMp4.fragment(false,++seq,segmentStart*48_000/1_000_000,samples))
                                samples=mutableListOf()
                            }
                        }else break
                    }
                }
            }catch(e:Exception){if(running){Log.w("EkranKoprusu","Playback capture stopped",e);media.audioFailed(epoch)}}
        }
        override fun close(){running=false;runCatching{record.stop()};runCatching{worker?.join(1500)};runCatching{record.release()};runCatching{codec.stop()};runCatching{codec.release()}}
    }
    private fun java.nio.ByteBuffer.copy()=ByteArray(remaining()).also {get(it)}
    override fun close(){
        if(closed)return;closed=true
        runCatching{display?.release()};display=null
        video?.close();video=null;audio?.close();audio=null
        runCatching{projection?.unregisterCallback(callback)};runCatching{projection?.stop()};projection=null
        callbacks.quitSafely()
    }
}
