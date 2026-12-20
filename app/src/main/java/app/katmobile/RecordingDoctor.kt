package app.katmobile

import com.google.gson.JsonParser
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

// A fixed logarithmic scale makes weak recordings visible without changing comparisons.
internal fun peakHeight(v: Float): Float =
    if (v<=0f) 0f else (1f+kotlin.math.log10(v)/4f).coerceIn(0f,1f)

internal fun decimal(x: Double) = String.format(Locale.US, if (abs(x)>9999) "%.4e" else "%.4f", x)
internal data class Finding(val label: String, val value: String, val state: String = "Info")
internal data class Inspection(
    val checks: List<Finding>, val receiver: Map<String,String>, val profile: List<Float>,
    val length: Long, val modified: Long, val notes: List<IqNote> = emptyList(), val highShare: Float? = null
) {
    val result get() = listOf("Error", "Warning", "Unknown").firstOrNull { s -> checks.any { it.state == s } }
        ?: if (checks.any { it.state == "Pass" }) "Healthy" else "Summary"
    fun summary() = checks.joinToString("\n") { "${it.label} · ${it.value}" }
}

// The capture model before #27 has no saved mode. A real Capture.rxMode
// member takes precedence over this fallback when the two changes are merged.
@Suppress("EXTENSION_SHADOWED_BY_MEMBER")
private val Capture.rxMode: String? get() = null

// Only aggregate statistics leave the signal detail sheet. Never copy a capture,
// free-form source name, device identifiers or the ordered pulse train.
internal fun inspectSignal(c: Capture): Inspection {
    val protocol = c.protocol.takeIf { p -> p in listOf("Nexus","Nexus / TFA TH","Rubicson","Rubicson / Solight TE44","Unknown") ||
        NativeDecoder.protocols.any { it.name == p } } ?: "Other"
    val checks = mutableListOf(
        Finding("Protocol",protocol),
        Finding("Receptions",c.repeats.coerceAtLeast(1).toString()),
        Finding("Saved pulses",c.pulses.size.toString())
    )
    var high = 0L
    var low = 0L
    var shortest = Int.MAX_VALUE
    var longest = 0
    var invalid = 0
    for (pulse in c.pulses) {
        val us = pulse.duration_us
        if (us <= 0) { invalid++; continue }
        if (pulse.level) high += us else low += us
        shortest = minOf(shortest,us)
        longest = maxOf(longest,us)
    }
    val total = high + low
    if (invalid > 0) checks += Finding("Excluded durations","$invalid non-positive","Warning")
    if (total > 0) {
        checks += Finding("Duration","$total µs")
        checks += Finding("Shortest pulse","$shortest µs")
        checks += Finding("Longest pulse","$longest µs")
        checks += Finding("Mean pulse",String.format(Locale.US,"%.1f µs",total.toDouble()/(c.pulses.size-invalid)))
        checks += Finding("High time","$high µs")
        checks += Finding("Low time","$low µs")
    } else checks += Finding("Timing","No valid pulses","Unknown")
    val radio = buildMap {
        val source = c.source.takeIf { it in listOf("HackRF","RTL-SDR","Flipper Zero",
            "HackRF · channel A","HackRF · channel B","HackRF · channel C","IQ file","Pocket Bluetooth") }
        put("Receiver",source ?: if(c.rxGain!=null) "HackRF" else "Unknown")
        put("Tuned (Hz)",c.frequency.toString())
        c.offsetHz?.takeIf { it.isFinite() }?.let { offset ->
            put("Offset (Hz)",String.format(Locale.US,"%+.1f",offset))
            put("Estimated (Hz)",kotlin.math.round(c.frequency+offset).toLong().toString())
        }
        put("RX mode",c.rxMode?.takeIf { it in listOf("AM","FM","AUTO") } ?: "Unknown")
        put("Modulation",c.modulation.takeIf { it in listOf("AM","FM","ASK","FSK","OOK") } ?: "Unknown")
        c.rxGain?.let {
            put("LNA (dB)",it.lnaDb.toString())
            put("VGA (dB)",it.vgaDb.toString())
            put("AMP",if (it.amp) "ON" else "OFF")
        }
    }
    return Inspection(checks,radio,emptyList(),0,0,highShare=if(total>0) high.toFloat()/total else null)
}

// Inspect bytes only. No demodulation, guessed tuner defaults or writes to the recording.
internal object RecordingStats {
    val ready = try { System.loadLibrary("kat_fir"); true } catch (_: UnsatisfiedLinkError) { false }
    external fun read(bytes: ByteArray, pairs: Int, format: Int, result: DoubleArray): Boolean
}

internal fun inspectIq(file: File, deep: Boolean, native: Boolean = true, progress: (Float) -> Unit = {}): Inspection {
    val format = requireNotNull(IqFormat.fromName(file.name))
    val length = file.length()
    val modified = file.lastModified()
    val width = format.bytesPerPair
    val total = length / width
    val checks = mutableListOf<Finding>()
    val receiver = linkedMapOf<String,String>()
    val side = File(file.path + ".json")
    val meta = runCatching {
        require(side.length() in 1..1048576)
        JsonParser.parseString(side.readText()).asJsonObject
    }.getOrNull()
    fun field(key: String) = meta?.get(key)?.takeIf { it.isJsonPrimitive }?.asString
    fun nameField(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)
        .findAll(file.name).lastOrNull()?.groupValues?.get(1)?.toLongOrNull()
    var conflict = false
    fun number(label: String, key: String, pattern: String, bounds: LongRange): Long? {
        val raw = field(key)
        val fromName = nameField(pattern)
        val value = raw?.toLongOrNull() ?: fromName
        if ((raw != null && raw.toLongOrNull() == null) ||
            (value != null && (value !in bounds || (fromName != null && value != fromName)))) {
            conflict = true
            checks += Finding(label, "Invalid or conflicting values", "Warning")
            return null
        }
        if (value != null) receiver[label] = value.toString()
        else checks += Finding(label, "Unavailable", "Unknown")
        return value
    }
    val rate = number("Sample rate (S/s)", "sample_rate", "_([0-9]+)sps", 250000L..20000000L)
    val center = number("Center (Hz)", "center_frequency", "_([0-9]+)Hz", 0L..6000000000L)
    val target = number("Target (Hz)", "target_frequency", "_rx([0-9]+)Hz", 1000000L..6000000000L)
    if (rate != null && center != null && target != null && abs(target-center)>rate/2) {
        conflict = true
        checks += Finding("Tuning", "Target outside recording bandwidth", "Warning")
    }
    if (field("iq_format")?.let { IqFormat.fromName("a.$it") != format } == true) conflict = true
    val source = field("recording_receiver")?.takeIf { it in listOf("HackRF","RTL-SDR") }
    receiver["Receiver"] = source ?: "Unknown"
    field("modulation")?.takeIf { it in listOf("AM","FM","AUTO") }?.let { receiver["RX mode"] = it }
    if (source == "HackRF") {
        field("initial_lna")?.toIntOrNull()?.let { receiver["Initial LNA (dB)"] = "$it" }
        field("initial_vga")?.toIntOrNull()?.let { receiver["Initial VGA (dB)"] = "$it" }
        field("initial_amp")?.toBooleanStrictOrNull()?.let { receiver["Initial AMP"] = if (it) "ON" else "OFF" }
    }
    checks += when {
        conflict -> Finding("Metadata", "Mismatch · verify format and tuning", "Warning")
        meta == null && side.exists() -> Finding("Metadata", "Unreadable or too large", "Warning")
        meta == null -> Finding("Metadata", "Filename only", "Unknown")
        else -> Finding("Metadata", "No conflict found", "Pass")
    }
    checks += Finding("Format", "${format.label} · $length bytes")
    val tail = length % width
    checks += when {
        total == 0L -> Finding("I/Q pairs", "No complete samples", "Error")
        tail != 0L -> Finding("I/Q pairs", "$tail trailing byte(s)", "Error")
        else -> Finding("I/Q pairs", "$total complete", "Pass")
    }
    if (rate != null) checks += Finding("Duration", decimal(total.toDouble()/rate) + " s")
    val bins = minOf(32L,total).toInt()
    val trace = mutableListOf<Float>()
    var examined = 0L
    var invalid = 0L
    var rails = 0L
    var sumI = 0.0
    var sumQ = 0.0
    var minI = Double.POSITIVE_INFINITY
    var minQ = minI
    var maxI = -minI
    var maxQ = maxI
    val stats = DoubleArray(8)
    val buffer = ByteBuffer.allocate(131072).order(ByteOrder.LITTLE_ENDIAN)
    val limit = when (format) {
        IqFormat.CS8 -> 127.0/128
        IqFormat.CU8 -> 127.5/128
        IqFormat.CS16 -> 32767.0/32768
        IqFormat.CF32 -> 1.0
    }
    fun sample() = when (format) {
        IqFormat.CS8 -> buffer.get()/128.0
        IqFormat.CU8 -> ((buffer.get().toInt() and 255)-127.5)/128
        IqFormat.CS16 -> buffer.short/32768.0
        IqFormat.CF32 -> buffer.float.toDouble()
    }
    val low = if (format == IqFormat.CU8) -limit else -1.0
    RandomAccessFile(file,"r").use { input ->
        for (bin in 0 until bins) {
            val start = total*bin/bins
            val span = total*(bin+1)/bins-start
            val count = if (deep) span else minOf(span,4096L)
            input.seek(width*(start + (span-count)*bin/max(1,bins-1)))
            var left = count
            var peak = 0.0
            while (left>0) {
                progress((bin+(count-left).toFloat()/count)/bins)
                val pairs = minOf(left, (buffer.capacity()/width).toLong()).toInt()
                input.readFully(buffer.array(),0,pairs*width)
                buffer.rewind()
                if (native && RecordingStats.ready && RecordingStats.read(buffer.array(),pairs,format.nativeId,stats)) {
                    sumI += stats[0]
                    sumQ += stats[1]
                    if (stats[7]<pairs) {
                        minI=minOf(minI,stats[2]); maxI=maxOf(maxI,stats[3])
                        minQ=minOf(minQ,stats[4]); maxQ=maxOf(maxQ,stats[5])
                        for (k in 2..5) peak=max(peak,abs(stats[k]))
                    }
                    rails += stats[6].toLong()
                    invalid += stats[7].toLong()
                } else {
                    var blockI=0.0
                    var blockQ=0.0
                    repeat(pairs) {
                        val i = sample()
                        val q = sample()
                        if (!i.isFinite() || !q.isFinite()) invalid++
                        else {
                            if (i<=low || i>=limit || q<=low || q>=limit) rails++
                            blockI += i; blockQ += q
                            minI = minOf(minI,i); maxI = maxOf(maxI,i)
                            minQ = minOf(minQ,q); maxQ = maxOf(maxQ,q)
                            peak = max(peak,max(abs(i),abs(q)))
                        }
                    }
                    sumI += blockI
                    sumQ += blockQ
                }
                examined += pairs
                left -= pairs
            }
            trace += peak.coerceAtMost(1.0).toFloat()
        }
    }
    check(file.isFile && file.length()==length && file.lastModified()==modified)
    progress(1f)
    checks.add(0,Finding(if (deep) "Deep scan" else "Quick scan", "$examined / $total pairs"))
    val valid = examined-invalid
    if (invalid>0) checks += Finding("Non-finite pairs", "$invalid", "Error")
    if (valid>0) {
        checks += Finding("Full scale", "$rails pairs · "+decimal(100.0*rails/valid)+"%", if (rails>0) "Warning" else "Pass")
        checks += Finding("DC mean I / Q", decimal(sumI/valid)+" / "+decimal(sumQ/valid))
        val flat = minI==maxI && minQ==maxQ
        checks += Finding("Variation", if (flat) "Constant samples" else "Values vary", if (flat) "Warning" else "Pass")
    }
    return Inspection(checks,receiver,trace,length,modified,parseNotes(meta?.get("annotations"),total))
}
