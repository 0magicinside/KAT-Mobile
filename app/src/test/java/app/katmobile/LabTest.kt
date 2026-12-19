package app.katmobile

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class LabTest {
    private val gain = LabGain(24, 24)
    private fun row(db: Double) = LabReading(97500000, gain, db, -65.0, listOf(db,db+.2), 48, false)
    private fun session(vararg rows: LabReading) =
        LabSession(1, "=test", "B", rows.map { listOf(it) }, true)

    @Test fun parsing() {
        assertEquals(listOf(97500000L, 6000000000L), labBands("97,5; 6000"))
        for (bad in listOf("", "97;97.0", "0", "97.5;", "6000.1", "1;2;3;4;5;6;7", "1e6"))
            assertTrue(runCatching { labBands(bad) }.isFailure)
    }

    @Test fun headroomAndBounds() {
        assertTrue(gain.adjust(127).vga < gain.vga)
        assertTrue(gain.adjust(10).vga > gain.vga)
        for (peak in 0..128) for (vga in 0..62 step 2) {
            val g = LabGain(24, vga).adjust(peak)
            assertTrue(g.lna in 0..40 && g.lna % 8 == 0 && g.vga in 0..62 && g.vga % 2 == 0)
        }
    }

    @Test fun knownTonesBothOffsets() {
        for (hz in listOf(1000000L, 97500000L, 6000000000L)) {
            val meter = LabMeter(hz, gain)
            val data = ByteArray(8192) {
                val angle = (it / 2) * 2 * PI * (hz - meter.center) / 8e6
                (64 * if (it % 2 == 0) cos(angle) else sin(angle)).roundToInt().toByte()
            }
            meter.frame(data)
            val first = meter.tick()
            assertEquals(-6.02, first.level, .05)
            assertTrue(first.margin > 40)
            data[0] = -128
            meter.frame(data)
            assertTrue(meter.tick().clipped)
        }
    }

    @Test fun requiresControlAndRejectsDrift() {
        val a = row(-35.0)
        val b = row(-20.0)
        assertTrue(session(a,b).result(0).contains("verify"))
        assertTrue(session(a,b,a).result(0).contains("B stronger"))
        assertTrue(session(b,a,b).result(0).contains("A stronger"))
        assertTrue(session(a,b,row(-31.0)).result(0).contains("repeat"))
        assertTrue(session(a,a,a).result(0).contains("too close"))
        assertTrue(session(a,b.copy(clipped=true),a).result(0).contains("Invalid"))
        assertTrue(session(a,b.copy(gain=LabGain(16,16)),a).result(0).contains("Incompatible"))
        assertTrue(session(a,row(-62.0),a).result(0).contains("low confidence"))
        assertTrue(session(a,b.copy(seconds=listOf(-20.0,-24.0)),a).result(0).contains("low confidence"))
        assertTrue(session(a,b).csv().contains("'=test"))
    }
}
