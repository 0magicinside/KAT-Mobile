package app.katmobile

internal enum class SignalMode(val title: String) {
    AUTO("Auto"), STEADY("Continuous"), BURST("Burst")
}

// Sweep down and back up through LNA/VGA pairs. After the first pair, check headroom
// without AMP before trying the same pair with the RF amplifier enabled.
internal class AdaptiveGain(private val includeAmp: Boolean = true, private val plan: SweepPlan? = null) {
    private var pairs = plan?.route() ?: quickPairs
    private var elapsed = 0
    private var maxPeak = 0
    private var tripped = false
    private var passBest: TuneTrial? = null
    private fun canAmplify(pair: LabGain) = includeAmp && plan?.allowsAmp(pair) != false
    private var index = 0
    private var firstPass = plan?.mode != GainMode.Extreme
    private var direction = 1
    private var mode: SignalMode? = null
    private val group = mutableListOf<TuneSample>()
    private val tested = mutableListOf<TuneTrial>()
    val trials get() = tested.toList()
    val best get() = tested.filter { it.valid }.maxByOrNull { it.score }
    var previous: TuneTrial? = null
        private set
    var count = 0
        private set
    var changes = 0
        private set
    var gain = pairs.first().copy(amp = firstPass && canAmplify(pairs.first()))
        private set
    var state = status()
        private set

    private fun status() = "${if (direction > 0) "Down" else "Up"} · ${index + 1}/${pairs.size}"

    private fun reverse() {
        previous = best ?: previous
        if (plan?.refine == true && passBest != null) {
            val anchor = pairs[index]
            pairs = (plan.route(passBest?.gain) + anchor).distinct().sortedWith(byGain)
            index = pairs.indexOf(anchor)
        }
        passBest = null
        direction = -direction
        firstPass = false
        changes++
    }

    private fun advance(peak: Int) {
        group.clear()
        elapsed = 0
        maxPeak = 0
        if (index == 0 && firstPass && gain.amp) {
            gain = pairs.first()
        } else if (canAmplify(gain) && !gain.amp && !(index == 0 && firstPass) && peak <= 20) {
            // Allow roughly 5x amplitude headroom for the nominal 14 dB RF stage.
            gain = gain.copy(amp = true)
        } else {
            if (index + direction !in pairs.indices) reverse()
            if (index + direction in pairs.indices) index += direction
            gain = pairs[index]
        }
        state = status()
    }

    // Count only processed 125 ms windows, excluding USB settling.
    fun tick(peak: Int) {
        val duration = plan?.ticks ?: return
        if (tripped) { tripped = false; return }
        maxPeak = maxOf(maxPeak, peak)
        if (++elapsed >= duration) advance(maxPeak)
    }

    private fun overload() {
        tripped = true
        elapsed = 0
        maxPeak = 0
        group.clear()
        if (index == pairs.lastIndex && !gain.amp) {
            state = "Overload · increase distance"
            return
        }
        // On the upward leg a saturated unamplified pair is the upper limit.
        if (!gain.amp && direction < 0) reverse()
        if (gain.amp && index == pairs.lastIndex) {
            gain = pairs.last()
            if (direction > 0) reverse()
        } else advance(128)
        state = "Overload · reducing gain"
    }

    // 125 ms windows. A silent step expires without contributing a reading.
    fun listen(idle: Int, window: TuneSample) {
        if (!window.safe) return overload()
        if (plan == null && idle % 12 == 0) advance(window.peak)
    }

    fun observe(sample: TuneSample, kind: SignalMode, measuredAt: Long = System.currentTimeMillis()) {
        if (sample.safe && !sample.usable) return
        count++
        if (!sample.safe) return overload()
        if (kind != mode) group.clear()
        mode = kind
        group.add(sample)
        if (group.size < if (kind == SignalMode.BURST) 2 else minOf(6, (plan?.ticks ?: 12) / 2)) return
        val spread = group.maxOf { it.level } - group.minOf { it.level }
        // Only the latest comparison per gain is needed here. TunePage keeps
        // the best timestamped result separately for the entire session.
        tested.removeAll { it.gain == gain }
        tested.add(TuneTrial(gain, tuneSummary(group), spread, measuredAt))
        val trial = tested.last()
        if (trial.valid && trial.score > (passBest?.score ?: Double.NEGATIVE_INFINITY)) passBest = trial
        if (plan == null) advance(group.maxOf { it.peak }) else group.clear()
    }
}
