package app.katmobile

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** A button a capture can send: a car command (Lock 0x01, Unlock 0x02, Trunk 0x04, Panic 0x08) or a gate remote's own. */
data class TxButton(val code:Int=0,val label:String="")

/** What a capture can send besides Replay, as desktop KAT's signal menu offers it; whether KAT knows the remote's key
 * ("Recover key" has nothing to find); and whether Replay needs no recorded pulses (a remote KAT can only replay, whose
 * encoder rebuilds the captured frame). */
data class TxActions(val encodes:Boolean=false,val gate:Boolean=false,val buttons:List<TxButton> = emptyList(),
    val key_known:Boolean=false,val rebuilds_replay:Boolean=false)

/** One transmission planned by KAT's core: what goes on air, its modulation, and for a rolling code the capture's decode after it (`sent`). */
data class TxPlan(val pulses:IntArray=intArrayOf(),val frequency:Long=0,val modulation:String="",val fsk:Boolean=false,
    val deviation_hz:Double=0.0,val preset:String="",val air_us:Long=0,val button:Int?=null,val button_label:String?=null,
    val sent:JsonObject?=null)

/** KAT's transmit side over JNI (native/src/mobile_tx.rs): what a capture can send, the plan of one transmission (Replay or KAT's encoders) and the HackRF's IQ. */
object NativeTx {
    private val gson=Gson()
    fun actions(decode:String):TxActions=
        if(decode.isBlank()||!NativeDecoder.available)TxActions()
        else runCatching{gson.fromJson(nativeActions(decode),TxActions::class.java)}.getOrDefault(TxActions())
    /** [action]: "replay" (the capture's pulses), "next" (the captured button's next code) or "button" ([button]'s next code). */
    fun plan(c:Capture,action:String,button:Int?=null):TxPlan {
        check(NativeDecoder.available){"The KAT core is unavailable"}
        val request=JsonObject().apply{
            addProperty("action",action)
            button?.let{addProperty("button",it)}
            if(c.decode.isNotBlank())add("decode",JsonParser.parseString(c.decode))
            // Replay sends them; the encoder keeps their bit clock (desktop KAT's `Capture::tx_clock`).
            if(c.pulses.isNotEmpty())add("pulses",gson.toJsonTree(c.pulses.map{if(it.level)it.duration_us else -it.duration_us}))
            addProperty("frequency",c.frequency)
            addProperty("received",c.modulation)
            // An imported file's own preset (its deviation), which desktop KAT sends with too.
            if(c.subPreset.isNotBlank())addProperty("preset",c.subPreset)
        }
        val out=JsonParser.parseString(nativePlan(gson.toJson(request))).asJsonObject
        if(!out["ok"].asBoolean)error(out["error"]?.asString?:"This capture cannot be sent")
        return gson.fromJson(out["plan"],TxPlan::class.java)
    }
    /** The HackRF's 8-bit IQ for [plan]: 2 MS/s, the waveform 500 kHz above the LO. */
    fun iq(plan:TxPlan):ByteArray=nativeIq(plan.pulses,plan.fsk,plan.deviation_hz)
    /** The decode a KAT .fob file holds ("" when it has none). */
    fun fobDecode(text:String):String=if(NativeDecoder.available)runCatching{nativeFobDecode(text)}.getOrDefault("")else ""
    /**
     * The `.sub` preset lines KAT's core writes for [c] (`native/src/mobile_tx.rs` `export_preset`, desktop KAT's
     * `choose_export_preset`): its own preset, unless an FM-only protocol was received with OOK; else its protocol's
     * preset for the path that received it. Null without the core.
     */
    fun exportPreset(c:Capture):String?{
        if(!NativeDecoder.available)return null
        // The decode's protocol (a display name KAT resolves); the listed name can join several ("Kia V5 + Kia V6").
        val protocol=c.decode.takeIf{it.isNotBlank()}?.let{runCatching{JsonParser.parseString(it).asJsonObject["protocol"]?.asString}.getOrNull()}
        val request=JsonObject().apply{
            if(c.subPreset.isNotBlank())addProperty("preset",c.subPreset)
            protocol?.let{addProperty("protocol",it)}
            addProperty("received",c.modulation)
        }
        return runCatching{nativeExportPreset(gson.toJson(request)).takeIf{it.isNotBlank()}
            ?.let{JsonParser.parseString(it).asJsonObject["lines"]?.asString}?.takeIf{it.startsWith("Preset:")}}.getOrNull()
    }
    @JvmStatic private external fun nativeActions(decode:String):String
    @JvmStatic private external fun nativePlan(request:String):String
    @JvmStatic private external fun nativeExportPreset(request:String):String
    @JvmStatic private external fun nativeIq(pulses:IntArray,fsk:Boolean,deviationHz:Double):ByteArray
    @JvmStatic private external fun nativeFobDecode(text:String):String
}
