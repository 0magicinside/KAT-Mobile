package app.katmobile

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

internal data class TuneSample(val level: Double, val floor: Double, val peak: Int, val clipped: Boolean) {
    val margin get() = level - floor
    val safe get() = !clipped && peak <= 110
    val usable get() = safe && margin >= 6 && peak >= 4
    // A tiny but repeatable burst must not reset the quiet-window timeout.
    val actionable get() = usable || !safe
}

internal data class TuneTrial(val gain: LabGain, val sample: TuneSample, val range: Double, val measuredAt: Long = 0L) {
    // Prefer separation from nearby energy, penalizing fluctuation and low headroom.
    val score get() = sample.margin - range - abs(20 * log10(sample.peak.coerceAtLeast(1) / 42.0)) * .18
    val valid get() = sample.usable && range <= 3.0
}

internal fun tunedSettings(base: RadioSettings, hz: Long, gain: LabGain) =
    base.copy(frequency = hz, lna = gain.lna, vga = gain.vga, amp = gain.amp, hopping = false,
        sampleRate = 8_000_000, bandwidth = 3_500_000)

internal fun tuneSummary(samples: List<TuneSample>): TuneSample {
    fun median(values: List<Double>) = values.sorted()[values.size / 2]
    return TuneSample(median(samples.map { it.level }), median(samples.map { it.floor }),
        samples.maxOf { it.peak }, samples.any { it.clipped })
}

// Detect energy above the quiet baseline. A repeating signal may produce multiple observations.
internal class BurstGate {
    private var baseline: Double? = null
    private var gap = 0
    private var ready = true
    private var repeatWindows = 0
    fun calibrate(quiet: List<TuneSample>) { baseline = tuneSummary(quiet).level }
    fun accept(frames: List<TuneSample>): TuneSample? {
        val floor = baseline ?: frames.map { it.level }.sorted()[frames.size / 5].also { baseline = it }
        val hits = frames.filter { it.level >= floor + 9 && (it.margin >= 6 || !it.safe) }
        if (hits.isEmpty()) {
            if (++gap >= 4) ready = true
            val quiet = tuneSummary(frames)
            if (quiet.margin < 6) baseline = floor * .8 + quiet.level * .2
            return null
        }
        gap = 0
        // Permit a fresh measurement every half second during a held transmission.
        // These are RF observations, not a count of physical button presses.
        if (hits.size < 2 || (!ready && ++repeatWindows < 4)) return null
        repeatWindows = 0
        ready = false
        val top = hits.sortedByDescending { it.level }.take(5)
        return tuneSummary(top).copy(peak = frames.maxOf { it.peak }, clipped = frames.any { it.clipped })
    }
}

internal data class TuneProgress(
    val text: String, val gain: LabGain, val sample: TuneSample?, val trials: List<TuneTrial>,
    val count: Int, val changes: Int, val burst: Boolean, val previous: TuneTrial?, val spectrum: IntArray, val automatic: Boolean,
    val measuredAt: Long, val segment: Int, val protocol: String?
)

internal object TuneEngine {
    suspend fun run(manager: UsbManager, device: UsbDevice, hz: Long, mode: SignalMode,
                    start: LabGain, useProtocols: Boolean, targetProtocol: String?, plan: SweepPlan, includeAmp: Boolean, automatic: AtomicBoolean, segmentId: java.util.concurrent.atomic.AtomicInteger, update: (TuneProgress) -> Unit): Unit = withContext(Dispatchers.IO) {
        check(LabReceiver.active.compareAndSet(false, true)) { "RF Lab is busy" }
        try {
            check(!Hub.status.value.running && !Hub.status.value.transmitting && !Hub.offlineBusy.value) {
                "Stop RX or analysis first"
            }
            val job = coroutineContext.job
            var search = AdaptiveGain(includeAmp, plan)
            var auto = automatic.get()
            var segment = segmentId.get()
            var gain = if (auto) search.gain else start
            val settings = tunedSettings(RadioSettings(), hz, gain)
            val meter = LabMeter(hz, gain, Wire.liveCenter(hz, settings.sampleRate))
            val decoder = if (useProtocols) FineDecoder(hz, meter.center, targetProtocol) else null
            HackRfUsb(manager, device).use { usb ->
                try {
                    usb.configure(settings, meter.center)
                    var received = -4_000_000L
                    var next = 0L
                    var window = 0L
                    val frames = ArrayList<TuneSample>(128)
                    var gate = BurstGate()
                    var settle = 0
                    var consecutive = 0
                    var idle = 0
                    var observations = 0
                    var last: TuneSample? = null
                    var lastBurst = false
                    usb.read(false) { bytes, length, _ ->
                        job.ensureActive()
                        // Drop short tails instead of joining unrelated USB transfers.
                        while (next + 8192 <= received + length) {
                            if (next >= received) {
                                meter.frame(bytes, (next - received).toInt(), plot = true)
                                val reading = meter.sample()
                                frames.add(reading)
                                if (settle == 0) decoder?.frame(next / 2 + 2048, reading)
                            }
                            next += if (mode == SignalMode.STEADY) 131072L else 16384L
                        }
                        if (settle == 0 && received >= 0) decoder?.process(bytes, length, received / 2)
                        received += length
                        if (received < (window + 1) * 2_000_000L) return@read
                        window++
                        check(frames.isNotEmpty()) { "Incomplete USB samples" }
                        if (settle > 0) {
                            meter.spectrum()
                            settle--
                            frames.clear()
                            return@read
                        }
                        val switching = auto != automatic.get() || segment != segmentId.get()
                        if (switching) {
                            segment = segmentId.get()
                            consecutive = 0
                            gate = BurstGate()
                            auto = automatic.get()
                            search = AdaptiveGain(includeAmp, plan)
                            last = null
                            idle = 0
                        }
                        val average = tuneSummary(frames)
                        // A short pulse should not make a whole 125 ms window look continuous.
                        val steady = frames.count { it.margin >= 6 || !it.safe } >= frames.size * .75
                        consecutive = if (steady) (consecutive + 1).coerceAtMost(8) else 0
                        val pulse = if (mode == SignalMode.STEADY) null else gate.accept(frames)?.takeIf { it.actionable }
                        val match = decoder?.take()
                        val sample = if (switching) null else if (decoder != null) match?.sample else when (mode) {
                            SignalMode.STEADY -> average.takeIf { it.actionable }
                            SignalMode.BURST -> pulse
                            SignalMode.AUTO -> when {
                                consecutive >= minOf(6, if (auto) plan.ticks / 2 else 6) -> average.takeIf { it.actionable }
                                !steady -> pulse
                                else -> null
                            }
                        }
                        frames.clear()
                        val measuredAt = System.currentTimeMillis()
                        val burst = sample != null && (match != null || sample === pulse)
                        if (sample != null) {
                            observations++
                            last = sample
                            lastBurst = burst
                            idle = 0
                            if (auto && match != null) {
                                search.observe(match.first, SignalMode.BURST, measuredAt)
                                search.observe(match.second, SignalMode.BURST, measuredAt)
                            } else if (auto) search.observe(sample, if (burst) SignalMode.BURST else SignalMode.STEADY, measuredAt)
                        } else {
                            idle++
                            if (auto && !switching) search.listen(idle, average)
                        }
                        val text = when {
                            decoder != null && idle > 0 && average.safe ->
                                (if (auto) search.state + " · " else "") + ("Listening for " + (targetProtocol ?: "known packets"))
                            auto && idle > 0 ->
                                if (!average.safe) search.state else "${search.state} · listening"
                            idle > 0 -> if (mode == SignalMode.BURST || lastBurst) "Listening · waiting for next burst" else "Waiting for signal"
                            !auto -> if (burst) "Burst received" else "Gain locked"
                            else -> search.state
                        }
                        if (sample != null || idle % 2 == 1) {
                            update(TuneProgress(text, gain, last, search.trials, observations, search.changes, lastBurst, search.previous, meter.spectrum(), auto, measuredAt, segment, match?.protocol))
                        }
                        if (auto && !switching) search.tick(average.peak)
                        if (auto && gain != search.gain) {
                            val old = gain
                            gain = search.gain
                            idle = 0
                            if (old.amp && !gain.amp) usb.control(Control(false, 17, 0))
                            usb.control(Control(true,19,index=gain.lna,data=ByteArray(1)))
                            usb.control(Control(true,20,index=gain.vga,data=ByteArray(1)))
                            if (!old.amp && gain.amp) usb.control(Control(false, 17, 1))
                            // Eight queued 256 KiB requests at 16 MB/s span about 131 ms.
                            decoder?.close()
                            settle = 2
                            consecutive = 0
                            last = null
                            gate = BurstGate()
                        }
                    }
                    error("USB reception interrupted")
                } finally {
                    decoder?.close()
                    runCatching { usb.control(Control(false, 17, 0)) }
                }
            }
        } finally { LabReceiver.active.set(false) }
    }
}
