package app.katmobile

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

data class RadioSettings(
    val frequency:Long=433_920_000, val sampleRate:Int=2_000_000,
    val lna:Int=32, val vga:Int=32, val amp:Boolean=false,
    val bandwidth:Int=1_750_000, val modulation:String="AUTO",
    val hopping:Boolean=false, val hopFrequencies:String="315,390,430.50,433.92,434.25,434.42,868.35",
    val hopDwellMs:Int=1000, val thresholdDb:Int=10, val minimumPulseUs:Int=20,
    val burstGapUs:Int=20000, val maxCaptures:Int=500,
    val flipperPeakDbm:Int=-65, val flipperShowUnknown:Boolean=true, val showUnknown:Boolean=true, val ignoreDuplicates:Boolean=true,
    /** PSA's key search on every undecrypted PSA (TEA) frame, in the background: desktop KAT's `autobf` ([KeySearch]). */
    val psaKeySearch:Boolean=true,
    val autosave:Boolean=true, val includeRaw:Boolean=true, val recordingQuotaMb:Int=1024,
    val fontSize:Int=13, val keepScreen:Boolean=true,
    /** TX power, desktop KAT's `tx_vga_gain` / `tx_amp` (its default: full power). */
    val txVga:Int=47, val txAmp:Boolean=true,
    /** RTL-SDR receive-only settings (2.0 MS/s matches desktop KAT; gain in tenths of dB). */
    val rtlSampleRate:Int=2_000_000, val rtlAutoGain:Boolean=true,
    val rtlGainTenthsDb:Int=402, val rtlPpm:Int=0, val rtlBiasTee:Boolean=false,
    /** Desktop KAT's `flipper_radio = external`: ask a Flipper Zero for the CC1101 module on its GPIO header (when fitted), else its built-in radio. */
    val flipperExternal:Boolean=false,
    /** A Flipper Zero's receive presets ([FlipperPresets]): one radio receives with the FM one when [flipperFm], else the AM one; Dual RX uses both. */
    val flipperFm:Boolean=false, val flipperAmPreset:String="AM650", val flipperFmPreset:String="FM238",
    val iqRecordingFormat: RecordingFormat = RecordingFormat.ORIGINAL,
    val iqZipForTransfer:Boolean=false, val iqSaveSigmf:Boolean=false, val iqPreSeconds:Int=0, val iqAuto:Boolean=false, val iqTriggerDb:Int=-24,
    val iqQuietMs:Int=500, val iqPrefix:String="autoiq",
    val hopGains:List<HopGain> = emptyList()
) {
    fun frequencies()=hopFrequencies.split(',').filter{it.isNotBlank()}.map{mhz(it)}.also{require(it.size in 1..32)}
    fun validate(){
        require(frequency in 1_000_000L..6_000_000_000L){"Frequency must be 1–6000 MHz"}
        require(sampleRate in listOf(2_000_000,4_000_000,8_000_000,10_000_000,16_000_000,20_000_000)){"Unsupported sample rate"}
        require(lna in 0..40&&lna%8==0&&vga in 0..62&&vga%2==0){"LNA: 0–40 / 8 dB; VGA: 0–62 / 2 dB"}
        require(bandwidth in Wire.bandwidths&&bandwidth<=sampleRate){"Choose a filter no wider than the sample rate"}
        require(modulation in sdrModes){"Choose AUTO, AM or FM"}
        require(flipperPeakDbm in -100..-30){"Flipper peak threshold must be −100 to −30 dBm"}
        require(iqPreSeconds in 0..5 && iqTriggerDb in -60..0 && iqQuietMs in 100..3000){"Auto IQ: pre-roll 0–5 s, trigger −60 to 0 dBFS, quiet time 100–3000 ms"}
        require(iqPrefix.matches(Regex("[A-Za-z0-9-]{1,24}"))) { "Use 1–24 letters, digits or hyphens for the IQ filename prefix" }
        if(hopping || hopFrequencies.isNotBlank())frequencies()
        require(hopGains.size<=32 && hopGains.distinctBy{it.hz}.size==hopGains.size){"Up to 32 gain overrides, one per frequency"}
        hopGains.forEach{require(it.hz in 1_000_000L..6_000_000_000L){"Frequency must be 1–6000 MHz"};it.gain.validate()}
        require(hopDwellMs in 250..30000){"Time per frequency must be 250–30000 ms"}
        require(thresholdDb in 3..40&&minimumPulseUs in 4..1000&&burstGapUs in 1000..200000){"Detection threshold 3–40 dB, shortest pulse 4–1000 µs, burst gap 1000–200000 µs"}
        require(maxCaptures in 10..2000&&recordingQuotaMb in 100..100000&&fontSize in 10..22){"Recent session limit 10–2000, IQ quota 100–100000 MB, signal text size 10–22"}
        require(txVga in 0..47){"TX gain: 0–47 dB"}
        require(rtlSampleRate in RtlSdrUsb.SAMPLE_RATES){"Unsupported RTL-SDR sample rate"}
        require(rtlGainTenthsDb in RtlSdrUsb.ALL_GAINS_TENTHS_DB){"Unsupported RTL-SDR tuner gain"}
        require(rtlPpm in -100..100){"RTL-SDR PPM correction must be −100 to 100"}
        require(flipperAmPreset in FlipperPresets.AM && flipperFmPreset in FlipperPresets.FM){"Unknown Flipper receive preset"}
    }
    companion object {fun mhz(s:String):Long=s.trim().replace(',','.').toBigDecimal().multiply(1_000_000.toBigDecimal()).longValueExact().also{require(it in 1_000_000L..6_000_000_000L)}}
}
data class Pulse(val level:Boolean=false,val duration_us:Int=0)
data class IqSampleRange(val start:Long,val end:Long)
/** A GPS fix recorded with a capture (mirrors desktop KAT's `GpsFix` / the `.fob` `location`). */
data class CaptureLocation(val latitude:Double,val longitude:Double,val altitudeM:Double?=null,val accuracyM:Float?=null,val fixTime:Long?=null,val source:String="android")

/** The configured HackRF gains for the stored waveform, independent of later repeats. */
data class HackRfGainSnapshot(val lnaDb:Int,val vgaDb:Int,val amp:Boolean)

internal fun RadioSettings.captureGain(source:String):HackRfGainSnapshot? {
    // Parallel lanes share one analogue front end. HOP applies the override
    // for the tuned frequency, before any measured carrier offset.
    val gain=when(source){
        RadioKind.HACKRF.label -> if(hopping) gainFor(frequency) else rxGain()
        "HackRF · channel A", "HackRF · channel B", "HackRF · channel C" -> rxGain()
        else -> return null
    }
    return HackRfGainSnapshot(gain.lna,gain.vga,gain.amp)
}

data class Capture(
    val id:String=UUID.randomUUID().toString(),val time:Long=System.currentTimeMillis(),
    val frequency:Long=433_920_000,val modulation:String="AM",val protocol:String="Unknown",
    val source:String="HackRF",val pulses:List<Pulse> = emptyList(),val repeats:Int=1,
    val serial:String="",val button:String="",val counter:String="",val metadata:String="",val recognition:String="",
    /** KAT's decode of the remote (native/src/mobile_tx.rs `Decode`, JSON): what its encoder sends from. A rolling code's advances with every transmission. */
    val decode:String="",
    /** Where KAT's receiver measured the burst, in Hz from [frequency] (the carrier, or the centre of the two FSK tones); null when nothing measured it (an imported file, a session saved by an earlier version). */
    val offsetHz:Double?=null,
    /** The preset an imported `.sub` / `.fob` was recorded with, as `.sub` header lines (`Preset:`, and for a custom CC1101 preset `Custom_preset_module` / `Custom_preset_data`); empty for the app's own receptions. Transmissions and exports keep it, as desktop KAT keeps a capture's `rf_preset`. */
    val subPreset:String="",
    val recentPeakDbm:Int?=null, val rfPeak:RfPeak?=null, val edgePreview:EdgePreview?=null, val iqSampleRange:IqSampleRange?=null,
    /** Where the signal was heard: the phone's GPS when location tagging is on (Settings), or an imported file's location. Local to the save only — never sent anywhere. */
    val location:CaptureLocation?=null,
    val rxGain:HackRfGainSnapshot?=null,
    /** Receiver choice at capture time, or analysis choice for offline IQ. Null for legacy/external entries. */
    val rxMode:String?=null
){
    val durationUs get()=pulses.sumOf{it.duration_us.toLong()}
    /** The whole pulse train (from the first pulse, without the trailing gap) in 20 µs steps. */
    val fingerprint get()=pulses.dropWhile{!it.level}.dropLastWhile{!it.level&&it.duration_us>=3000}.map{(if(it.level)1 else -1)*(it.duration_us/20)}.hashCode()
    /** What makes two receptions one signal, as desktop KAT's duplicate check: a decode's protocol, data (its first 64 bits), serial, button and counter, so every press, and every send of a press whose sends differ (Ford V1's flags), is its own; for a signal KAT does not decode, the whole pulse train. (It used to be the first 256 pulses for every signal: a Ford V1 press is all preamble there, so every press and button of a remote became one entry.) */
    val identity:String get(){
        if(rfPeak!=null || edgePreview!=null)return "rf-peak|$id"
        if(source=="Pocket Bluetooth")return "pocket|$protocol|$metadata"
        val data=decode.takeIf{it.isNotBlank()}?.let{runCatching{JsonParser.parseString(it).asJsonObject["data"]?.takeIf{d->d.isJsonPrimitive}?.asString}.getOrNull()}
        return if(protocol!="Unknown"&&data!=null)"decode|$protocol|$data|$serial|$button|$counter" else "pulses|$fingerprint"
    }
    /** Where the remote sent, as heard (desktop KAT's `heard_frequency`): [frequency] plus the measured offset, to the nearest kHz. Transmissions and exports use it: a remote heard 330 kHz from the tuned frequency is on a channel of its own, which its car's receiver listens on. */
    val heardFrequency:Long get()=offsetHz?.takeIf{it.isFinite()}?.let{Math.round((frequency+it)/1000.0)*1000L}?:frequency
    /** The burst's raw IQ summary, when an imported desktop .fob embedded it (the app itself records pulses, not IQ): e.g. "180000 samples (cs8 @ 2.000 MS/s)". */
    val iqSummary:String? get()=metadata.takeIf{it.contains("\"iq\"")}?.let{runCatching{
        val iq=JsonParser.parseString(it).asJsonObject.getAsJsonObject("capture").getAsJsonObject("iq")
        val n=iq["sample_count"]?.takeIf{p->p.isJsonPrimitive}?.asLong?:return@runCatching null
        String.format(java.util.Locale.US,"%,d samples (%s @ %.3f MS/s)",n,iq["format"].asString,iq["sample_rate"].asLong/1e6)
    }.getOrNull()}
    /** The raw IQ of an imported .fob is in the signal library only ([withoutIq]). */
    val iqInLibrary:Boolean get()=metadata.contains("\"iq\"")&&runCatching{
        JsonParser.parseString(metadata).asJsonObject.getAsJsonObject("capture").getAsJsonObject("iq").get("data_base64")==null
    }.getOrDefault(false)
    /** For the session: without the samples of an imported .fob's raw IQ, its summary kept. They are megabytes, the
     * session holds 4 MB of metadata, and a few such imports (or one long burst) pushed every other signal out of it. */
    fun withoutIq():Capture{
        if(!metadata.contains("\"data_base64\""))return this
        val root=runCatching{JsonParser.parseString(metadata).asJsonObject}.getOrNull()?:return this
        val iq=root["capture"]?.takeIf{it.isJsonObject}?.asJsonObject?.get("iq")?.takeIf{it.isJsonObject}?.asJsonObject?:return this
        iq.remove("data_base64")
        return copy(metadata=StateFormat.gson.toJson(root))
    }
}

/** The capture with KAT's decode [json], and the serial, button and counter desktop KAT lists from it. */
fun Capture.withDecode(json:String):Capture{
    val d=json.takeIf{it.isNotBlank()}?.let{runCatching{JsonParser.parseString(it).asJsonObject}.getOrNull()}?:return this
    fun number(key:String)=d[key]?.takeIf{it.isJsonPrimitive}?.asLong
    return copy(decode=json,serial=number("serial")?.let{"%07X".format(java.util.Locale.US,it)}?:serial,
        button=number("button")?.let{"0x%02X".format(java.util.Locale.US,it)}?:button,
        counter=number("counter")?.let{"%04X".format(java.util.Locale.US,it)}?:counter)
}

/** A `.sub` file's RF preset, as desktop KAT reads and writes it (`radio/preset.rs`). */
object Presets {
    const val OOK650="Preset: FuriHalSubGhzPresetOok650Async"
    const val FM476="Preset: FuriHalSubGhzPreset2FSKDev476Async"
    /** The preset lines of a `.sub` header: `Preset:`, and a custom preset's `Custom_preset_module` / `Custom_preset_data`. */
    fun header(text:String):String=text.lineSequence().map{it.trim()}.takeWhile{!it.startsWith("RAW_Data:")}
        .filter{it.startsWith("Preset:")||it.startsWith("Custom_preset_module:")||it.startsWith("Custom_preset_data:")}.joinToString("\n")
    /**
     * "AM" (OOK) or "FM" (2-FSK) for preset lines; null when unknown. Stock and short names say it; a
     * custom preset's name does not, its MDMCFG2 register does (0x12, MOD_FORMAT in bits 6:4: 3 ASK/OOK;
     * 0 2-FSK, 1 GFSK, 4 4-FSK, 7 MSK). The name alone read every custom 2-FSK file (Honda1, F4, F3, the
     * Audi A4's) as AM: its FM protocols were not decoded and it was written back OOK650.
     */
    fun rf(lines:String):String?{
        val name=Regex("(?m)^Preset:\\s*(.*)$").find(lines)?.groupValues?.get(1)?.trim().orEmpty()
        if(name.contains("Custom",true)){
            val regs=Regex("(?m)^Custom_preset_data:\\s*(.*)$").find(lines)?.groupValues?.get(1)?.trim()
                ?.split(Regex("\\s+"))?.map{it.toIntOrNull(16)?:return null}.orEmpty()
            var i=0
            while(i+1<regs.size&&!(regs[i]==0&&regs[i+1]==0)){
                if(regs[i]==0x12)return when((regs[i+1] shr 4) and 7){3->"AM";0,1,4,7->"FM";else->null}
                i+=2
            }
            return null
        }
        val upper=name.uppercase(java.util.Locale.US)
        return when{upper.contains("FSK")||upper.startsWith("FM")->"FM";upper.contains("OOK")||upper.startsWith("AM")->"AM";else->null}
    }
    /** The preset lines a `.sub` / `.fob` of [c] carries. KAT's core decides as desktop KAT's export does: the capture's own preset, unless an FM-only protocol was received with OOK (a Flipper's `rx_raw`), else its protocol's preset for the path that received it — so a file of an FM protocol is never OOK. Without the core: its own preset, else by its path. */
    fun forFile(c:Capture):String=NativeTx.exportPreset(c)?:c.subPreset.takeIf{it.isNotBlank()}?:if(c.modulation=="FM")FM476 else OOK650
}

/** Desktop KAT's TX power steps (TX gain dB, RF amplifier). */
val TX_POWER_STEPS=listOf(47 to true,40 to true,30 to true,47 to false,40 to false,30 to false,20 to false,10 to false,0 to false)
fun txPowerLabel(gain:Int,amp:Boolean)="$gain dB"+if(amp)" + amp" else ""
data class Saved(val settings:RadioSettings=RadioSettings(),val captures:List<Capture> = emptyList())
data class IqSpec(val rate:Int,val center:Long,val target:Long){val offsetHz get()=(target-center).toDouble()}
data class PulseActivitySample(val timeMs:Long,val count:Int)
data class RadioStatus(val running:Boolean=false,val device:String="No device",val firmware:String="",
    val radioKind:RadioKind?=null,val activeSampleRate:Int=2_000_000,
    val message:String="Connect HackRF or RTL-SDR using USB OTG",val frequency:Long=433_920_000,
    val hopIndex:Int=0,val hopTotal:Int=0,val hopSwitches:Long=0,
    val bytes:Long=0,val bytesPerSecond:Long=0,val gaps:Long=0,val powerDb:Float=-100f,
    val flipperRxRadio:String="",
    /** The preset a Flipper receives with ("AM650", "F4", "AM650 + F4" in Dual RX, "AM": the firmware's own); "" when no Flipper receives. */
    val appliedRxGain:RxGain?=null,val flipperPreset:String="",val usbRxStartedMs:Long=0,val rxUpdateMs:Long=0,val usbPulseActivity:List<PulseActivitySample> = emptyList(),
    val rssiHistory:List<Int> = emptyList(),val spectrum:List<Float> = emptyList(),val spectrumCenter:Long=0L,val iqArmed:Boolean=false,val iqPeakDbfs:Double?=null,val recording:String="",val recordingBytes:Long=0,val transmitting:Boolean=false,
    val modulationCounts:ModulationCounts=ModulationCounts())

object StateFormat {
    val gson=Gson()
    private fun merge(default:JsonObject,incoming:JsonObject):JsonObject=default.deepCopy().also{out->incoming.entrySet().forEach{(k,v)->if(!v.isJsonNull)out.add(k,if(v.isJsonObject&&out[k]?.isJsonObject==true)merge(out[k].asJsonObject,v.asJsonObject)else v)}}
    fun decode(text:String):Saved {
        require(text.length<32*1024*1024)
        val incoming=JsonParser.parseString(text).asJsonObject
        // Desktop KAT's session has a "captures" list of another form: it replaced the phone's session with empty entries.
        require(incoming["format"]?.takeIf{it.isJsonPrimitive}?.asString!="kat-session"){"This is desktop KAT's session. Export its captures there as .fob files and import those"}
        val root=merge(gson.toJsonTree(Saved()).asJsonObject,incoming)
        root.add("settings",merge(gson.toJsonTree(RadioSettings()).asJsonObject,root["settings"].asJsonObject))
        val settings=root.getAsJsonObject("settings")
        if(incoming.getAsJsonObject("settings")?.has("flipperShowUnknown")!=true)
            settings.addProperty("flipperShowUnknown",settings.get("showUnknown").asBoolean)
        // A receive preset this build does not know (a later build's, a hand-edited file) is
        // the default, not a session set aside for it.
        val defaults=RadioSettings()
        for((key,known,fallback) in listOf(Triple("flipperAmPreset",FlipperPresets.AM,defaults.flipperAmPreset),
                Triple("flipperFmPreset",FlipperPresets.FM,defaults.flipperFmPreset))){
            val name=settings.get(key)?.takeIf{it.isJsonPrimitive}?.asString
            if(name !in known) settings.addProperty(key,fallback)
        }
        val items=com.google.gson.JsonArray()
        root["captures"].asJsonArray.forEach{items.add(merge(gson.toJsonTree(Capture()).asJsonObject,it.asJsonObject))}
        root.add("captures",items)
        val state=gson.fromJson(root,Saved::class.java);state.settings.validate()
        require(state.captures.size<=2000)
        state.captures.forEach{require(it.pulses.size<=32768&&it.pulses.all{p->p.duration_us in 1..60_000_000})}
        return state
    }
    fun importFob(text:String):Capture {
        require(text.length<=32*1024*1024) // a desktop .fob can embed the burst's raw IQ (Base64)
        val root=JsonParser.parseString(text).asJsonObject
        val c=if(root["capture"]?.isJsonObject==true)root["capture"].asJsonObject else root
        val signal=root["signal"]?.takeIf{it.isJsonObject}?.asJsonObject
        fun str(k:String)=(signal?.get(k)?:c[k])?.takeIf{it.isJsonPrimitive}?.asString.orEmpty()
        val pulses=(c["raw_pairs"]?:c["pulses"])?.takeIf{it.isJsonArray}?.asJsonArray?.map{val p=it.asJsonObject;Pulse(p["level"].asBoolean,p["duration_us"].asInt)}.orEmpty()
        require(pulses.size<=32768&&pulses.all{it.duration_us in 1..60_000_000})
        val recordedTime=str("time").toLongOrNull()?:runCatching{java.time.Instant.parse(str("timestamp")).toEpochMilli()}.getOrNull()?:System.currentTimeMillis()
        // The preset it was recorded with: the app's own JSON keeps the lines, a desktop KAT .fob `preset` and a custom preset's registers.
        val preset=c["subPreset"]?.takeIf{it.isJsonPrimitive}?.asString?.takeIf{it.isNotBlank()}
            ?:str("preset").takeIf{it.isNotBlank()}?.let{name->listOfNotNull("Preset: $name",
                str("custom_preset_module").takeIf{it.isNotBlank()}?.let{"Custom_preset_module: $it"},
                str("custom_preset_data").takeIf{it.isNotBlank()}?.let{"Custom_preset_data: $it"}).joinToString("\n")}.orEmpty()
        // The path that received it, else what its preset modulates. (Desktop KAT's `modulation` is the line coding, "PWM" or
        // "Manchester": read as the path, it left a desktop .fob without one, sent with its protocol's first preset.)
        fun path(v:String)=v.uppercase(java.util.Locale.US).takeIf{it=="AM"||it=="FM"}
        val modulation=path(str("received_rf"))?:Presets.rf(preset)?:path(str("modulation"))?:"AM"
        // Where it was heard, if the file carries a location (desktop KAT's GPS / IQ-sidecar, or the app's own).
        val loc=c["location"]?.takeIf{it.isJsonObject}?.asJsonObject?.let{l->
            val lat=l["latitude"]?.takeIf{it.isJsonPrimitive}?.asDouble;val lon=l["longitude"]?.takeIf{it.isJsonPrimitive}?.asDouble
            if(lat!=null&&lon!=null)CaptureLocation(lat,lon,
                l["altitude_m"]?.takeIf{it.isJsonPrimitive}?.asDouble,l["accuracy_m"]?.takeIf{it.isJsonPrimitive}?.asFloat,
                l["fix_time"]?.takeIf{it.isJsonPrimitive}?.asString?.let{s->runCatching{java.time.Instant.parse(s).toEpochMilli()}.getOrNull()},
                l["source"]?.takeIf{it.isJsonPrimitive}?.asString?.ifBlank{"imported"}?:"imported") else null
        }
        // The app's own JSON (flat, desktop's is not) carries the decode and where the burst was measured: without them a
        // remote came back unsendable, or at the tuned frequency instead of its own.
        fun own(k:String)=root[k]?.takeIf{signal==null&&it.isJsonPrimitive}?.asJsonPrimitive
        val saved=own("decode")?.asString?.takeIf{text->runCatching{JsonParser.parseString(text).asJsonObject}.getOrNull()
            ?.let{d->listOf("protocol","data","bits","crc_valid","encoder_capable").all{d[it]?.isJsonPrimitive==true}}==true}
        // A desktop KAT .fob holds its capture's decode (after each transmission's counter too), which the encoders send
        // from. KAT's core reads it without the raw IQ, which it has no use for.
        val decode=saved?:NativeTx.fobDecode(if(c.remove("iq")==null)text else gson.toJson(root))
        return Capture(time=recordedTime,frequency=str("frequency").toLongOrNull()?:433_920_000,protocol=str("protocol").ifBlank{"Imported"},
            modulation=modulation,source="FOB import",pulses=pulses,subPreset=preset,
            serial=str("serial"),button=str("button"),counter=str("counter"),metadata=text,location=loc,
            offsetHz=own("offsetHz")?.takeIf{it.isNumber}?.asDouble?.takeIf{it.isFinite()}).withDecode(decode)
    }
    /** KAT v2 interchange. A waveform export always carries every saved pair. */
    fun fob(c:Capture):String {
        require(c.pulses.isNotEmpty()){"No saved pulses for FOB export"}
        val existing=runCatching{JsonParser.parseString(c.metadata).asJsonObject}.getOrNull()
        val root=if(existing?.get("format")?.asString=="kat-fob"&&existing.get("signal")?.isJsonObject==true)existing.deepCopy()else JsonObject().apply{
            addProperty("version","2.0");addProperty("format","kat-fob")
            add("signal",JsonObject().apply{
                addProperty("protocol",c.protocol);addProperty("frequency",c.heardFrequency)
                addProperty("frequency_mhz",java.lang.String.format(java.util.Locale.US,"%.3f",c.heardFrequency/1e6))
                addProperty("modulation","Unknown");addProperty("received_rf",c.modulation)
                addProperty("encryption","Unknown");addProperty("data_bits",0);addProperty("data_hex","")
                addProperty("serial","-");addProperty("key","");addProperty("button_name","-")
                addProperty("crc_valid",false);addProperty("encoder_capable",false)
                // The preset desktop KAT reads back as the capture's own: FM captures carry theirs too (they had none,
                // and every AM one said OOK650, an FM-only remote's included).
                val preset=Presets.forFile(c)
                fun line(key:String)=Regex("(?m)^$key:\\s*(.*)$").find(preset)?.groupValues?.get(1)?.trim()?.takeIf{it.isNotEmpty()}
                line("Preset")?.let{addProperty("preset",it)}
                line("Custom_preset_module")?.let{addProperty("custom_preset_module",it)}
                line("Custom_preset_data")?.let{addProperty("custom_preset_data",it)}
            })
            add("vehicle",JsonObject().apply{addProperty("make","")})
            add("capture",JsonObject().apply{addProperty("timestamp",java.time.Instant.ofEpochMilli(c.time).toString())})
        }
        root.getAsJsonObject("capture").apply{
            // Raw IQ whose samples stayed in the library is none: desktop KAT refuses the file for it.
            if(get("iq")?.takeIf{it.isJsonObject}?.asJsonObject?.has("data_base64")==false)remove("iq")
            add("raw_pairs",gson.toJsonTree(c.pulses));addProperty("raw_pair_count",c.pulses.size)
            // Where it was heard (the phone's GPS, or an imported file's); the same shape desktop KAT writes.
            c.location?.let{loc->add("location",JsonObject().apply{
                addProperty("latitude",loc.latitude);addProperty("longitude",loc.longitude)
                loc.altitudeM?.let{addProperty("altitude_m",it)};loc.accuracyM?.let{addProperty("accuracy_m",it)}
                loc.fixTime?.let{addProperty("fix_time",java.time.Instant.ofEpochMilli(it).toString())}
                addProperty("source",loc.source)
            })}?:remove("location")
        }
        // KAT's decode, as desktop KAT writes it, so desktop KAT continues from it (a rolling code's last counter sent).
        putDecode(root,c)
        return gson.toJson(root)
    }
    /** [c]'s decode into the KAT .fob [root], when it has one. */
    private fun putDecode(root:JsonObject,c:Capture){
        val d=c.decode.takeIf{it.isNotBlank()}?.let{runCatching{JsonParser.parseString(it).asJsonObject}.getOrNull()}
        if(d!=null)root.getAsJsonObject("signal").apply{
            fun number(key:String)=d[key]?.takeIf{it.isJsonPrimitive}?.asLong
            addProperty("protocol",d["protocol"].asString);addProperty("data_bits",d["bits"].asInt)
            addProperty("data_hex",d["data"].asString);addProperty("key",d["data"].asString)
            // Desktop KAT reads the frame from here first: an imported .fob sent from and exported again gave it the
            // old frame under the new counter.
            root["capture"]?.takeIf{it.isJsonObject}?.asJsonObject?.let{if(it.has("raw_data_hex"))it.addProperty("raw_data_hex",d["data"].asString)}
            addProperty("serial",number("serial")?.let{"%07X".format(java.util.Locale.US,it)}?:"-")
            number("button")?.let{addProperty("button",it)}?:remove("button")
            number("counter")?.let{addProperty("counter",it)}?:remove("counter")
            addProperty("crc_valid",d["crc_valid"].asBoolean);addProperty("encoder_capable",d["encoder_capable"].asBoolean)
            d["extra"]?.takeIf{it.isJsonPrimitive}?.let{addProperty("data_extra",it.asString.padStart(16,'0'))}?:remove("data_extra")
        }
    }
    fun iqSpec(name:String,s:RadioSettings):IqSpec {
        val rate=Regex("_(\\d+)sps",RegexOption.IGNORE_CASE).find(name)?.groupValues?.get(1)?.toIntOrNull()?:s.sampleRate
        val center=Regex("_(\\d+)Hz",RegexOption.IGNORE_CASE).find(name)?.groupValues?.get(1)?.toLongOrNull()?:s.frequency
        val target=Regex("_rx(\\d+)Hz",RegexOption.IGNORE_CASE).find(name)?.groupValues?.get(1)?.toLongOrNull()?:center
        require(rate in 250_000..20_000_000&&center in 0..6_000_000_000L&&target in 1_000_000L..6_000_000_000L)
        require(kotlin.math.abs(target-center)<=rate/2){"Target frequency is outside the IQ recording bandwidth"}
        return IqSpec(rate,center,target)
    }
    fun importRawSub(text:String):Capture {
        require(text.length<=4*1024*1024)
        val frequency=Regex("(?m)^Frequency:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toLong()?:error("Missing frequency")
        require(Regex("(?m)^Protocol:\\s*RAW\\s*$").containsMatchIn(text)){"Analysis supports RAW .sub files"}
        val values=text.lineSequence().filter{it.startsWith("RAW_Data:")}.flatMap{it.substringAfter(':').trim().split(Regex("\\s+")).asSequence()}.map{it.toLong()}.toList()
        // In words: a long recording (192 of the 468 public RAW files) failed with "Failed requirement.".
        require(values.size>=2){"No RAW_Data pulses in the file"}
        require(values.size<=32768){"The recording has ${values.size} pulses; the app imports up to 32 768 per file (desktop KAT reads longer ones)"}
        require(values.all{it in -60_000_000L..60_000_000L&&it!=0L}){"A pulse is 0 µs or longer than 60 s"}
        // The file's preset decides FM or AM (a custom preset by its registers) and stays with the capture.
        val preset=Presets.header(text)
        val modulation=Presets.rf(preset)?:"AM"
        val c=Capture(frequency=frequency,modulation=modulation,source="RAW import",subPreset=preset,pulses=values.map{Pulse(it>0,kotlin.math.abs(it).toInt())})
        val match=ProtocolRecognizer().identify(c.pulses,c.modulation,c.frequency)
        return if(match==null)c else c.copy(protocol=match.name,recognition=match.evidence).withDecode(match.decode)
    }
    /** A Flipper RAW `.sub` of [c]: the preset KAT sends it with ([Presets.forFile]; it always said OOK650, an FM remote's too). */
    fun rawSub(c:Capture):String="Filetype: Flipper SubGhz RAW File\nVersion: 1\nFrequency: ${c.heardFrequency}\n${Presets.forFile(c)}\nProtocol: RAW\n"+
        c.pulses.chunked(512).joinToString("\n"){batch->"RAW_Data: "+batch.joinToString(" "){((if(it.level)1 else -1)*it.duration_us).toString()}}+"\n"
    fun captureJson(c:Capture,includeRaw:Boolean):String {
        val root=if(c.metadata.isNotBlank())JsonParser.parseString(c.metadata).asJsonObject else gson.toJsonTree(c).asJsonObject
        // An imported file with what was sent from it since: its own text held the code before.
        if(c.metadata.isNotBlank()){
            if(root["signal"]?.isJsonObject==true)putDecode(root,c)
            else if(root["decode"]?.isJsonPrimitive==true&&c.decode.isNotBlank())
                for((key,value) in listOf("decode" to c.decode,"serial" to c.serial,"button" to c.button,"counter" to c.counter))root.addProperty(key,value)
        }
        if(!includeRaw){val target=if(root["capture"]?.isJsonObject==true)root["capture"].asJsonObject else root;target.remove("raw_pairs");target.remove("pulses")}
        return gson.toJson(root)
    }
    fun ini(text:String,base:RadioSettings):RadioSettings {
        require(text.length<=128*1024)
        val values=text.lineSequence().map{it.substringBefore(';').substringBefore('#').trim()}.filter{'=' in it}.associate{it.substringBefore('=').trim() to it.substringAfter('=').trim()}
        fun i(k:String,d:Int)=values[k]?.toIntOrNull()?:d
        fun b(k:String,d:Boolean)=values[k]?.lowercase()?.let{it in listOf("true","yes","1","on")}?:d
        // Desktop's `flipper_preset` (doctor-firmware's rx_raw preset): an FM one is the FM preset and
        // receives FM, an AM one the AM preset.
        val preset=values["flipper_preset"]?.let(FlipperPresets::named)
        // Hz as desktop writes it, or MHz below 10 000 as its parser also reads (a hand-edited "433.92" was ignored).
        return base.copy(frequency=values["default_frequency"]?.trim()?.toBigDecimalOrNull()?.let{v->(if(v<10_000.toBigDecimal())v.movePointRight(6) else v).toLong()}?:base.frequency,
            lna=i("default_lna_gain",base.lna),vga=i("default_vga_gain",base.vga),amp=b("default_amp",base.amp),
            // Desktop writes MHz ("433.92"), as its parser reads a value under 10 000 (Hz above): these were
            // divided by a million ("0.00", the import failed), and a list in Hz lost its decimals (BigDecimal `/`).
            hopFrequencies=values["hop_frequencies"]?.split(',')?.filter{it.isNotBlank()}?.joinToString(","){
                val v=it.trim().toBigDecimal();(if(v>=10_000.toBigDecimal())v.movePointLeft(6) else v).stripTrailingZeros().toPlainString()}?:base.hopFrequencies,
            // Desktop's dwell can be as short as 20 ms (its default 100); the app's runs from 250 ms.
            hopDwellMs=i("hop_dwell_ms",base.hopDwellMs).coerceIn(250,30_000),maxCaptures=i("max_captures",base.maxCaptures).let{if(it==0)2000 else it.coerceIn(10,2000)},
            showUnknown=b("show_unknown_signals",base.showUnknown),ignoreDuplicates=b("ignore_duplicates",base.ignoreDuplicates),
            psaKeySearch=b("autobf",base.psaKeySearch),
            autosave=b("session_autosave",base.autosave),includeRaw=b("include_raw_pairs",base.includeRaw),
            txVga=i("tx_vga_gain",base.txVga),txAmp=b("tx_amp",base.txAmp),
            flipperExternal=values["flipper_radio"]?.lowercase()?.let{it=="external"||it=="ext"}?:base.flipperExternal,
            flipperFm=preset?.let{it in FlipperPresets.FM}?:base.flipperFm,
            flipperAmPreset=preset?.takeIf{it in FlipperPresets.AM}?:base.flipperAmPreset,
            flipperFmPreset=preset?.takeIf{it in FlipperPresets.FM}?:base.flipperFmPreset).also{it.validate()}
    }
}

data class Control(val input:Boolean,val request:Int,val value:Int=0,val index:Int=0,val data:ByteArray=byteArrayOf())
object Wire {
    fun liveCenter(frequency:Long,rate:Int)=(frequency-rate/8L).coerceAtLeast(0L)
    val bandwidths=listOf(1_750_000,2_500_000,3_500_000,5_000_000,5_500_000,6_000_000,7_000_000,8_000_000,9_000_000,10_000_000,12_000_000,14_000_000,15_000_000,20_000_000)
    private fun pair(a:Int,b:Int)=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(a).putInt(b).array()
    fun frequency(hz:Long)=Control(false,16,data=pair((hz/1_000_000).toInt(),(hz%1_000_000).toInt()))
    fun configuration(s:RadioSettings):List<Control>{s.validate();return listOf(Control(false,1),Control(false,6,data=pair(s.sampleRate,1)),
        Control(false,7,s.bandwidth and 65535,s.bandwidth ushr 16),frequency(s.frequency),
        Control(true,19,index=s.lna,data=ByteArray(1)),Control(true,20,index=s.vga,data=ByteArray(1)),Control(false,17,if(s.amp)1 else 0))}

    const val MODE_OFF=0
    const val MODE_RX=1
    const val MODE_TX=2
    /** Desktop KAT's TX: 2 MS/s, the LO 500 kHz below the carrier, a 1.75 MHz baseband filter. */
    const val TX_SAMPLE_RATE=2_000_000
    const val TX_LO_OFFSET_HZ=500_000L
    const val TX_FILTER_HZ=1_750_000
    /** SET_TRANSCEIVER_MODE: off, receive or transmit. */
    fun transceiver(mode:Int)=Control(false,1,mode)
    /** Everything before a transmission keys the HackRF (desktop KAT's `transmit_signal_hackrf`): transceiver off, sample rate, baseband filter, LO, TX gain (SET_TXVGA_GAIN, 0–47 dB), RF amplifier. */
    fun txConfiguration(carrierHz:Long,vgaGain:Int,amp:Boolean):List<Control>{
        require(carrierHz-TX_LO_OFFSET_HZ in 1_000_000L..6_000_000_000L){"Frequency outside the HackRF's range"}
        require(vgaGain in 0..47){"TX gain: 0–47 dB"}
        return listOf(transceiver(MODE_OFF),Control(false,6,data=pair(TX_SAMPLE_RATE,1)),Control(false,7,TX_FILTER_HZ and 65535,TX_FILTER_HZ ushr 16),
            frequency(carrierHz-TX_LO_OFFSET_HZ),Control(true,21,index=vgaGain,data=ByteArray(1)),Control(false,17,if(amp)1 else 0))
    }
}
