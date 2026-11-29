package app.katmobile

import com.google.gson.Gson
import kotlin.math.abs

private data class NativePulseBurst(val modulation:String="",val pulses:IntArray=intArrayOf())

/**
 * Continuous pulse-stream receive pipeline for Flipper Zero CC1101 streams (`pp_bridge`):
 * feeds raw signed µs pulses directly into KAT's [`StreamLocator`] (`native/src/mobile_pulse_rx.rs`),
 * cuts frames out of CC1101 AGC noise in both AM/OOK and FM/2-FSK, and identifies them with KAT's decoders.
 */
class PulseReceivePipeline(
    private val settings:RadioSettings,
    private val modulation:String,
    private val source:String="Flipper Zero",
    private val capture:(Capture)->Unit
):AutoCloseable {
    private val recognizer=ProtocolRecognizer()
    private val gson=Gson()
    private var handle:Long
    var frequency=settings.frequency
        set(value){if(field!=value){field=value;reset()}}

    init {
        check(NativeDecoder.available){"The KAT receive core is unavailable"}
        handle=NativePulseRx.create(frequency,modulation=="FM")
        NativeDecoder.reset()
    }

    fun feed(pulses:IntArray,overrun:Boolean=false){
        check(handle!=0L)
        accept(NativePulseRx.feed(handle,pulses,pulses.size,overrun,false))
    }

    fun flush(){
        if(handle!=0L)try{
            accept(NativePulseRx.feed(handle,intArrayOf(),0,false,true))
        }finally{
            close()
        }
    }

    fun reset(){
        close()
        handle=NativePulseRx.create(frequency,modulation=="FM")
        NativeDecoder.reset()
    }

    override fun close(){
        if(handle!=0L){
            NativePulseRx.close(handle)
            handle=0L
        }
    }

    private fun accept(json:String){
        val bursts=gson.fromJson(json,Array<NativePulseBurst>::class.java)?:return
        for(b in bursts){
            if(b.pulses.size !in 5..32768||b.pulses.any{it==0||it==Int.MIN_VALUE})continue
            val pulses=b.pulses.map{Pulse(it>0,abs(it))}
            val match=recognizer.identify(pulses,b.modulation,frequency,receiverPath=true)
            if(match!=null){
                val diagnostic="Flipper CC1101 · ${b.modulation}"
                capture(
                    Capture(
                        frequency=frequency,
                        modulation=b.modulation,
                        protocol=match.name,
                        source=source,
                        recognition=listOf(match.evidence,diagnostic).filter{it.isNotBlank()}.joinToString(" · "),
                        pulses=pulses
                    ).withDecode(match.decode)
                )
            }
        }
    }
}

internal object NativePulseRx {
    fun create(frequency:Long,fm:Boolean)=nativeCreate(frequency,fm)
    fun feed(handle:Long,pulses:IntArray,length:Int,overrun:Boolean,flush:Boolean)=
        nativeFeed(handle,pulses,length,overrun,flush)
    fun close(handle:Long)=nativeClose(handle)

    @JvmStatic private external fun nativeCreate(frequency:Long,fm:Boolean):Long
    @JvmStatic private external fun nativeFeed(handle:Long,pulses:IntArray,length:Int,overrun:Boolean,flush:Boolean):String
    @JvmStatic private external fun nativeClose(handle:Long)
}
