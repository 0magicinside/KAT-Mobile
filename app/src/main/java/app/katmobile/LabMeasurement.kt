package app.katmobile

import java.util.Locale
import kotlin.math.*

internal fun Double.labDb() = "%.2f".format(Locale.US, this)
internal fun Long.labMHz() = toBigDecimal().movePointLeft(6).stripTrailingZeros().toPlainString()
private val mhzInput = Regex("[0-9]{1,4}([.,][0-9]{0,6})?")
internal fun acceptsMHz(value: String) = value.isEmpty() ||
    (mhzInput.matches(value) && value.replace(',', '.').toBigDecimal() <= 6000.toBigDecimal())

internal fun labBands(text: String): List<Long> {
    val fields = text.split(';', '\n')
    require(fields.size in 1..6)
    return fields.map {
        require(it.trim().matches(Regex("""[0-9]{1,4}([.,][0-9]{1,6})?""")))
        RadioSettings.mhz(it)
    }.also { require(it.distinct().size == it.size) }
}

internal data class LabGain(val lna: Int, val vga: Int, val amp: Boolean = false) {
    override fun toString() = "LNA $lna · VGA $vga" + if (amp) " · AMP ON" else ""
    fun adjust(peak: Int): LabGain {
        val change = if (peak >= 127) -16 else
            (10 * log10(40.0 / peak.coerceAtLeast(1))).roundToInt().coerceIn(-8, 8) * 2
        val total = (lna + vga + change).coerceIn(0, 86)
        val nextLna = min(24, total / 8 * 8)
        return LabGain(nextLna, total - nextLna)
    }
}

internal data class LabReading(
    val hz: Long, val gain: LabGain, val level: Double, val background: Double,
    val seconds: List<Double>, val peak: Int, val clipped: Boolean
) {
    val margin get() = level - background
    val drift get() = seconds.max() - seconds.min()
    val warning get() = when {
        clipped -> "Clipping · reduce gain"
        peak > 115 -> "Low headroom"
        margin < 6 -> "Weak or busy reference"
        drift > 2 -> "Unstable signal"
        else -> null
    }
}

internal data class LabSession(
    val time: Long, val first: String, val second: String,
    val steps: List<List<LabReading>>, val auto: Boolean
) {
    fun label(i: Int) = if (i == 1) second else first
    fun result(i: Int): String {
        val rows = steps.map { it[i] }
        val a = rows.first()
        if (rows.any { it.gain != a.gain || it.hz != a.hz }) return "Incompatible settings"
        if (rows.any { it.clipped }) return "Invalid · repeat both at lower gain"
        if (rows.size == 1) return a.warning ?: "Ready for B"
        val reference = if (rows.size == 3) (a.level + rows.last().level) / 2 else a.level
        val delta = rows[1].level - reference
        val winner = if (delta > 0) "B stronger ($second)" else "A stronger ($first)"
        val diff = "B − A  " + (if (delta > 0) "+" else "") + delta.labDb() + " dB"
        if (rows.any { it.warning != null }) return "$diff · low confidence"
        if (rows.size == 2) return "$diff · verify A"
        val change = abs(rows.last().level - a.level)
        val spread = max(change, rows.maxOf { it.drift })
        return when {
            change > 2 -> "$diff · A changed, repeat"
            abs(delta) <= max(1.0, spread) -> "$diff · too close to call"
            else -> "$diff · $winner · " +
                if (spread <= 1 && rows.minOf { it.margin } >= 10) "high confidence" else "moderate confidence"
        }
    }
}

// Linear channel energy relative to a full-scale complex tone. Offset the LO
// to keep DC outside all three 180 kHz windows.
internal class LabMeter(hz: Long, private val gain: LabGain, liveCenter: Long? = null) {
    private val target = hz
    val center = liveCenter ?: if (hz <= 5_999_350_000L) hz + 650_000 else hz - 650_000
    private val n = 4096
    private val re = DoubleArray(n)
    private val im = DoubleArray(n)
    private val window = DoubleArray(n) { .5 - .5 * cos(2 * PI * it / (n - 1)) }
    private val scale = 128.0 * 128 * n * window.sumOf { it * it }
    private val bins = IntArray(n) {
        val offset = center - hz + (if (it < n / 2) it else it - n) * 8e6 / n
        when {
            abs(offset) < 90_000 -> 1
            abs(abs(offset) - 400_000) < 90_000 -> 2
            else -> 0
        }
    }
    private var peak = 0
    private var clipped = false
    private var channel = 0.0
    private var adjacent = 0.0
    private var count = 0
    private val energy = mutableListOf<Double>()
    private val noise = mutableListOf<Double>()
    private fun db(value: Double) = 10 * log10(value.coerceAtLeast(1e-16))

    // 128 columns of five FFT bins each, centred on the requested frequency.
    // Accumulate a peak trace between UI refreshes, including short transmissions.
    private val trace = DoubleArray(128)
    private val firstBin = ((target - center) * n / 8_000_000L).toInt() - 320
    fun spectrum(): IntArray = IntArray(trace.size) { i ->
        db(trace[i] / scale).roundToInt().coerceIn(-100, 0).also { trace[i] = 0.0 }
    }

    fun frame(bytes: ByteArray, offset: Int = 0, plot: Boolean = false) {
        for (i in 0 until n) {
            val a = bytes[offset + 2*i].toInt()
            val b = bytes[offset + 2*i+1].toInt()
            peak = max(peak, max(abs(a), abs(b)))
            if (a == -128 || b == -128 || a == 127 || b == 127) clipped = true
            re[i] = a * window[i]
            im[i] = b * window[i]
        }
        Spectrum.transform(re, im)
        if (plot) {
            for (i in 0 until 640) {
                val k = (firstBin + i) and (n - 1)
                trace[i / 5] = max(trace[i / 5], re[k]*re[k] + im[k]*im[k])
            }
        }
        for (i in bins.indices) if (bins[i] != 0) {
            val power = re[i]*re[i] + im[i]*im[i]
            if (bins[i] == 1) channel += power else adjacent += power
        }
        count++
    }

    // Independent windows for live tuning. Never accumulate an unbounded history.
    fun sample(): TuneSample {
        check(count > 0)
        val sample = TuneSample(db(channel / scale / count), db(adjacent / scale / count / 2), peak, clipped)
        channel = 0.0
        adjacent = 0.0
        count = 0
        peak = 0
        clipped = false
        return sample
    }

    fun tick(): LabReading {
        check(count > 0) { "No complete samples" }
        energy += channel / scale / count
        noise += adjacent / scale / count / 2
        count = 0
        channel = 0.0
        adjacent = 0.0
        return LabReading(target, gain, db(energy.average()), db(noise.average()), energy.map(::db), peak, clipped)
    }
}
