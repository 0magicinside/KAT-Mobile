package app.katmobile

internal enum class GainMode { Quick, Standard, Precision, Extreme, Custom }
internal enum class ScanSpeed(val ms: Int) { Turbo(500), Fast(1000), Normal(2000), Slow(5000), Custom(0) }

internal val quickPairs = listOf(LabGain(40,62), LabGain(40,50), LabGain(40,38),
    LabGain(40,28), LabGain(32,30), LabGain(40,18), LabGain(32,22), LabGain(24,24),
    LabGain(24,16), LabGain(16,16), LabGain(16,8), LabGain(8,8), LabGain(8,0), LabGain(0,0))
internal val byGain = compareByDescending<LabGain> { it.lna + it.vga }.thenByDescending { it.lna }

private val gainGrid = (0..40 step 8).flatMap { lna ->
    (0..62 step 2).map { vga -> LabGain(lna, vga) }
}
private val extremePairs = gainGrid.sortedWith(byGain)

private fun expand(base: List<LabGain>): List<LabGain> {
    val result = base.toMutableList()
    repeat(base.size) {
        result += gainGrid.maxBy { g -> result.minOf { r ->
            val a = g.lna - r.lna
            val b = g.vga - r.vga
            a*a + b*b + (a+b)*(a+b)
        } }
    }
    return result.sortedWith(byGain)
}
private val standardPairs by lazy { expand(quickPairs) }
private val precisionPairs by lazy { expand(standardPairs) }

internal data class SweepPlan(
    val mode: GainMode = GainMode.Quick,
    val speed: ScanSpeed = ScanSpeed.Normal,
    val customMs: Int = 1500,
    val smart: Boolean = false,
    val custom: List<LabGain> = quickPairs.map { it.copy(amp = true) }
) {
    val refine get() = smart && mode != GainMode.Extreme
    val millis get() = if (speed == ScanSpeed.Custom) customMs else speed.ms
    val ticks get() = (millis + 124) / 125
    fun pairs() = when (mode) {
        GainMode.Quick -> quickPairs
        GainMode.Standard -> standardPairs
        GainMode.Precision -> precisionPairs
        GainMode.Extreme -> extremePairs
        GainMode.Custom -> custom.sortedWith(byGain)
    }
    fun allowsAmp(pair: LabGain) = mode != GainMode.Custom ||
        custom.any { it.amp && it.lna == pair.lna && it.vga == pair.vga }
    fun valid() = customMs in 500..60000 && custom.isNotEmpty() &&
        custom.distinctBy { it.lna to it.vga }.size == custom.size &&
        custom.all { it.lna in 0..40 && it.lna%8 == 0 && it.vga in 0..62 && it.vga%2 == 0 }

    fun route(winner: LabGain? = null): List<LabGain> {
        val base = pairs().map { it.copy(amp = false) }
        if (!refine || winner == null) return base
        val extra = listOf(-4,-2,2,4).map { LabGain(winner.lna, winner.vga + it) } +
            listOf(-8,8).map { LabGain(winner.lna + it, winner.vga) }
        return (base + extra.filter { it.lna in 0..40 && it.vga in 0..62 }).distinct().sortedWith(byGain)
    }
}
