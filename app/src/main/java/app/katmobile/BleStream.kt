package app.katmobile

import com.google.gson.Gson
import io.kat.pocket.BleLink
import kotlinx.coroutines.delay

/**
 * JNI bindings to native/src/mobile_ble.rs: one KAT Pocket Remote receiver's Bluetooth pulse
 * stream, read by the stream decoders a USB Flipper's `rx_raw` goes through, so every protocol
 * KAT reads arrives over Bluetooth (Remote 0.13 and later; earlier Remotes send only 24-bit LED
 * frames).
 */
internal object NativeBleStream {
    private val gson=Gson()
    /** What one pulse reply gave: the bursts it completed, its words, the Remote's squelch, a gap before it, or why it was not read. */
    data class Output(val bursts:List<NativeFlipper.Burst> = emptyList(),val words:Int=0,val open:Boolean=false,val gap:Boolean=false,val error:String?=null)

    class Stream internal constructor(private val handle:Long):AutoCloseable {
        fun reply(bytes:ByteArray):Output=gson.fromJson(nativeReply(handle,bytes),Output::class.java).also{o->o.error?.let{error(it)}}
        fun flush():List<NativeFlipper.Burst> =gson.fromJson(nativeFlush(handle),Output::class.java).bursts
        override fun close()=nativeClose(handle)
    }

    /** The stream of [receiver] (0 the AM radio or the only one, 1 the FM radio) at [frequency]. */
    fun open(frequency:Long,fm:Boolean,receiver:Int):Stream {
        check(NativeDecoder.available){"The KAT core is unavailable"}
        val handle=nativeOpen(frequency,fm,receiver)
        check(handle!=0L){"The KAT core could not open a Bluetooth stream"}
        return Stream(handle)
    }

    /** A transmission as KAT Pocket Remote takes it: the 100-byte upload chunks in order, the play request, and its time on air. */
    class Packets(val uploads:List<ByteArray>,val play:ByteArray,val airUs:Long)
    private data class PacketsJson(val uploads:List<String> = emptyList(),val play:String="",val air_us:Long=0,val error:String?=null)

    /** [plan] at [carrier] for the Remote (native `ble_transmission`): the error says why it cannot go out over Bluetooth. */
    fun transmission(plan:TxPlan,carrier:Long):Packets {
        check(NativeDecoder.available){"The KAT core is unavailable"}
        val out=gson.fromJson(nativeTransmission(plan.pulses,carrier,plan.fsk,plan.deviation_hz),PacketsJson::class.java)
        out.error?.let{error(it)}
        fun bytes(hex:String)=ByteArray(hex.length/2){i->hex.substring(2*i,2*i+2).toInt(16).toByte()}
        return Packets(out.uploads.map(::bytes),bytes(out.play),out.air_us)
    }

    /** Receiver [role]'s `C` request (Remote 0.14+: 0 the only receiver or Dual RX's AM one, 1 Dual RX's FM one) for the preset [name], and whether that preset is 2-FSK. */
    class RxPreset(val packet:ByteArray,val fm:Boolean)
    private data class RxPresetJson(val packet:String="",val fm:Boolean=false,val error:String?=null)
    fun rxPreset(role:Int,name:String):RxPreset {
        check(NativeDecoder.available){"The KAT core is unavailable"}
        val out=gson.fromJson(nativeRxPreset(role,name),RxPresetJson::class.java)
        out.error?.let{error(it)}
        return RxPreset(ByteArray(out.packet.length/2){i->out.packet.substring(2*i,2*i+2).toInt(16).toByte()},out.fm)
    }

    @JvmStatic private external fun nativeOpen(frequency:Long,fm:Boolean,receiver:Int):Long
    @JvmStatic private external fun nativeReply(handle:Long,reply:ByteArray):String
    @JvmStatic private external fun nativeFlush(handle:Long):String
    @JvmStatic private external fun nativeClose(handle:Long)
    @JvmStatic private external fun nativeTransmission(pulses:IntArray,frequency:Long,fsk:Boolean,deviationHz:Double):String
    @JvmStatic private external fun nativeRxPreset(role:Int,name:String):String
}

/** A Remote's hello says it plays uploaded transmissions ('Y', 'Z'): byte 16, bit 0, after the stream mark. */
internal fun playsTransmissions(hello:ByteArray)=streamsPulses(hello) && hello.size>16 && hello[16].toInt() and 1!=0

/** A Remote's hello says it takes receive presets ('C', 0.14+): byte 16, bit 1. */
internal fun takesPresets(hello:ByteArray)=streamsPulses(hello) && hello.size>16 && hello[16].toInt() and 2!=0

/** "KATS" in a Remote's hello: it streams pulses ('T', 'G'). Older Remotes carry LED frame timings there, and none starts with 16715 µs. */
internal fun streamsPulses(hello:ByteArray)=hello.size>=16 && hello[10]=='K'.code.toByte() && hello[11]=='A'.code.toByte() &&
    hello[12]=='T'.code.toByte() && hello[13]=='S'.code.toByte() && hello[14]>=1

/**
 * The receivers of one KAT Pocket Remote session: each one's stream, drained between the
 * session's level polls, and every burst its decoders cut out handed to [deliver] with the
 * receiver's modulation ("AM" or "FM") and name.
 */
internal class PocketStreams(private val link:BleLink,frequency:Long,private val receivers:List<Pair<Boolean,String>>,
        private val deliver:(NativeFlipper.Burst,String,String)->Unit):AutoCloseable {
    private var streams=open(frequency)
    /** Words received, and bursts delivered, this session. */
    var words=0L; private set
    var bursts=0; private set

    private fun open(frequency:Long)=receivers.mapIndexed{i,(fm,_)->NativeBleStream.open(frequency,fm,i)}

    /** The radios were retuned (or restarted): the Remote's streams start again, and so do ours. */
    fun restart(frequency:Long){
        finish()
        streams=open(frequency)
    }

    /** Read what the Remote queued for about [budgetMs]: quickly while it sends, every 40 ms while it is quiet. */
    suspend fun drain(budgetMs:Long){
        val until=android.os.SystemClock.elapsedRealtime()+budgetMs
        val resting=BooleanArray(streams.size)
        while(android.os.SystemClock.elapsedRealtime()<until){
            var got=0
            for(i in streams.indices){
                if(resting[i]) continue
                val reply=link.remotePulses(i)
                // Declined: the receiver is not streaming just now (restarting after a retune).
                if(reply[4].toInt()!=0){resting[i]=true;continue}
                // A late reply can answer the other receiver's request: the reply says whose it is.
                val receiver=reply[10].toInt()
                val stream=streams.getOrNull(receiver) ?: continue
                val out=stream.reply(reply)
                got+=out.words
                words+=out.words
                out.bursts.forEach{give(it,receiver)}
            }
            if(resting.all{it}) {delay((until-android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0));return}
            if(got==0) delay(40)
        }
    }

    private fun give(burst:NativeFlipper.Burst,receiver:Int){
        val (fm,name)=receivers[receiver]
        bursts++
        deliver(burst,if(fm)"FM" else "AM",name)
    }

    /** The frames still waiting for the pulses after them. */
    private fun finish(){
        streams.forEachIndexed{i,s->runCatching{s.flush().forEach{give(it,i)}};s.close()}
        streams=emptyList()
    }

    override fun close()=finish()
}
