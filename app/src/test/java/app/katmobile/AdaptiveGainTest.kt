package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class AdaptiveGainTest {
    private val pulse = TuneSample(-20.0, -48.0, 42, false)

    @Test fun overloadBacksOffAndRetriesAmpAtLowerGain() {
        val tuner = AdaptiveGain()
        // Never opens with AMP: the strongest pair is measured without it first.
        assertEquals(LabGain(40, 62), tuner.gain)
        tuner.listen(1, pulse.copy(clipped = true))
        assertEquals(LabGain(40, 50), tuner.gain)
        tuner.observe(pulse.copy(peak = 125), SignalMode.BURST)
        assertEquals(LabGain(40, 38), tuner.gain)
        assertNull(tuner.best)
        // Headroom without AMP: the same pair is tried with it.
        repeat(2) { tuner.observe(pulse.copy(peak = 12), SignalMode.BURST) }
        assertEquals(LabGain(40, 38, true), tuner.gain)
        tuner.listen(1, pulse.copy(peak = 125))
        assertEquals(LabGain(40, 28), tuner.gain)
        assertEquals(LabGain(40, 38), tuner.best!!.gain)
    }

    @Test fun ampIsNeverTriedWithoutHeadroom() {
        val tuner = AdaptiveGain()
        repeat(56) {
            assertFalse("AMP at ${tuner.gain} without headroom", tuner.gain.amp)
            tuner.observe(pulse.copy(peak = 42), SignalMode.BURST)
        }
    }

    @Test fun followsChangesWhileHistoryRemainsBounded() {
        val tuner = AdaptiveGain()
        repeat(1000) { tuner.observe(pulse, SignalMode.STEADY) }
        assertTrue(tuner.changes > 5)
        assertTrue(tuner.trials.size <= 28)
        assertNotNull(tuner.best)
        assertNotNull(tuner.previous)
    }

    @Test fun reversesAtBothEndsAndBacksOffEarlyOnOverload() {
        val tuner = AdaptiveGain(false)
        repeat(28) { tuner.observe(pulse, SignalMode.BURST) }
        assertEquals(LabGain(8, 0), tuner.gain)
        assertTrue(tuner.state.startsWith("Up"))
        repeat(26) { tuner.observe(pulse, SignalMode.BURST) }
        assertEquals(LabGain(40, 50), tuner.gain)
        assertTrue(tuner.state.startsWith("Down"))
        repeat(26) { tuner.observe(pulse, SignalMode.BURST) }
        tuner.listen(1, pulse.copy(clipped = true))
        assertEquals(LabGain(0, 0), tuner.gain)
        assertEquals(4, tuner.changes)
    }

    @Test fun silenceHasNoWinnerAndDisabledAmpStaysOff() {
        val tuner = AdaptiveGain(false)
        repeat(400) {
            tuner.listen(it + 1, pulse.copy(peak = 7, level = -48.0))
            assertFalse(tuner.gain.amp)
        }
        assertNull(tuner.best)
        assertEquals(0, tuner.count)
    }

    @Test fun sweepTestsBothStatesAndAppliesWinningAmp() {
        val tuner = AdaptiveGain()
        repeat(56) {
            val better = tuner.gain == LabGain(24, 16, true)
            tuner.observe(pulse.copy(peak = 14, floor = if (better) -70.0 else -48.0), SignalMode.BURST)
        }
        assertEquals(28, tuner.trials.map { it.gain }.distinct().size)
        assertEquals(LabGain(0, 0, true), tuner.trials.last().gain)
        assertEquals(LabGain(24, 16, true), tuner.best!!.gain)
        assertTrue(tunedSettings(RadioSettings(), 433920000, tuner.best!!.gain).amp)
        assertFalse(StateFormat.gson.fromJson("""{"lna":24,"vga":16}""", LabGain::class.java).amp)
    }

    @Test fun repeatedWeakBurstsCannotStallLowGainSteps() {
        val tiny = pulse.copy(peak = 3, level = -43.0, floor = -65.0)
        assertFalse(tiny.actionable)
        assertTrue(tiny.copy(clipped = true).actionable)
        val tuner = AdaptiveGain()
        repeat(22) { tuner.observe(pulse, SignalMode.BURST) }
        // Eleven pairs down; a peak of 42 leaves no headroom for AMP, so none was tried.
        assertEquals(LabGain(8, 8), tuner.gain)
        val visited = mutableListOf<LabGain>()
        repeat(8) {
            repeat(12) { window -> tuner.listen(window + 1, tiny) }
            visited += tuner.gain
        }
        // Every silent 12-window step moves on (weak bursts never hold one); a tiny peak leaves
        // headroom, so each low pair is also tried with AMP; the search turns at the bottom.
        assertEquals(listOf(LabGain(8, 8, true), LabGain(8, 0), LabGain(8, 0, true), LabGain(0, 0),
            LabGain(0, 0, true), LabGain(8, 0), LabGain(8, 0, true), LabGain(8, 8)), visited)
        assertTrue(tuner.state.startsWith("Up"))
    }

    @Test fun repeatedButtonAndTrace() {
        val gate = BurstGate()
        val quiet = pulse.copy(level = -60.0, floor = -60.0)
        gate.calibrate(listOf(quiet))
        val train = List(8) { quiet } + List(4) { pulse }
        assertEquals(3, (1..9).count { gate.accept(train) != null })
        repeat(40) { assertNull(gate.accept(listOf(quiet))) }
        val data = IntArray(128) { -(it % 101) }
        val point = FinePoint(1, 1, 433920000L, LabGain(24,24), pulse, true, true, trace = data.packTrace())
        val restored = StateFormat.gson.fromJson(StateFormat.gson.toJson(point), FinePoint::class.java)
        assertArrayEquals(data, restored.bins())
    }

    @Test fun signalCentredAndPeakCleared() {
        val hz = 433920000L
        val meter = LabMeter(hz, LabGain(24,24), Wire.liveCenter(hz, 8000000))
        val data = ByteArray(8192) {
            val angle = (it / 2) * 2 * kotlin.math.PI / 8
            (60 * if (it % 2 == 0) kotlin.math.cos(angle) else kotlin.math.sin(angle)).toInt().toByte()
        }
        meter.frame(data, plot = true)
        val bins = meter.spectrum()
        assertEquals(64, bins.indexOf(bins.max()))
        assertTrue(meter.spectrum().all { it == -100 })
    }
    @Test fun bestTimeBelongsToCompletedTrial() {
        val search = AdaptiveGain()
        search.observe(pulse, SignalMode.BURST, 10100)
        search.observe(pulse, SignalMode.BURST, 11250)
        assertEquals(11250L, search.best!!.measuredAt)
        search.observe(pulse.copy(level = -33.0), SignalMode.BURST, 18000)
        assertEquals(11250L, search.best!!.measuredAt)
        val point = FinePoint(11250, 10000, 433920000, LabGain(24,24), pulse, true, true)
        assertEquals("+1.3 s", point.elapsed())
        assertTrue(point.copy(recommended = true).stamp().startsWith("Saved "))
    }
}
