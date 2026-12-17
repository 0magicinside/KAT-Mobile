package app.katmobile

import kotlin.math.roundToInt

// One row per dB, from +6 to -100, using the same 256 bins as Spectrum.fft.
internal class IqDensity(val first: Long, val last: Long) {
    val hits = IntArray(256 * 107)
    val peak = IntArray(256) { 106 }
    var frames = 0
        private set

    fun add(trace: List<Float>) {
        require(trace.size == 256)
        trace.forEachIndexed { bin, level ->
            if (level.isFinite()) {
                val row = 6 - level.coerceIn(-100f, 6f).roundToInt()
                hits[row * 256 + bin]++
                peak[bin] = minOf(peak[bin], row)
            }
        }
        frames++
    }
}
