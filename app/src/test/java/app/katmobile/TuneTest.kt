package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class TuneTest {
    private val quiet = TuneSample(-65.0, -64.0, 12, false)
    private val pulse = TuneSample(-32.0, -60.0, 44, false)

    @Test fun burstGate() {
        val gate = BurstGate()
        val hits = List(4) { pulse }
        assertNull(gate.accept(hits))
        gate.calibrate(List(50) { quiet })
        assertNull(gate.accept(listOf(pulse, quiet)))
        assertNull(gate.accept(List(5) { pulse.copy(floor = -33.0) }))
        assertEquals(pulse, gate.accept(hits))
        assertNull(gate.accept(hits))
        repeat(5) { gate.accept(listOf(quiet)) }
        assertTrue(gate.accept(hits + pulse.copy(clipped = true))!!.clipped)
    }

    @Test fun rejectNoiseOverloadAndInstability() {
        val trial = TuneTrial(LabGain(24,24), pulse, 0.2)
        assertTrue(trial.valid)
        assertFalse(trial.copy(sample = quiet).valid)
        assertFalse(trial.copy(sample = pulse.copy(peak = 120)).valid)
        assertFalse(trial.copy(sample = pulse.copy(clipped = true)).valid)
        assertFalse(trial.copy(range = 5.0).valid)
        assertTrue(trial.score > trial.copy(sample = pulse.copy(floor = -47.0)).score)
    }

    @Test fun preserveUnrelatedSettings() {
        val current = RadioSettings(hopping = true, amp = true, modulation = "FM", txVga = 4)
        val result = tunedSettings(current, 97500000L, LabGain(16, 38))
        result.validate()
        assertEquals(current.copy(frequency = 97500000L, hopping = false, amp = false,
            lna = 16, vga = 38, sampleRate = 8000000, bandwidth = 3500000), result)
    }
}
