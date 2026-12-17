package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class FineFilterTest {
    @Test fun protocolWinnersRemainSeparateAtSameGain() {
        val remote = FinePoint(1, 0, 433920000, LabGain(40,38),
            TuneSample(-17.21, -39.04, 44, false), true, true, protocol = "Princeton", spread = 0.1)
        val sensor = remote.copy(protocol = "Nexus / TFA TH", sample = TuneSample(-20.81, -49.73, 14, false))
        val other = remote.copy(protocol = "Princeton / EV1527", gain = LabGain(40,28,true),
            sample = TuneSample(-14.15, -36.26, 60, false))
        val ranked = rankedFinePoints(listOf(other, remote, sensor, sensor.copy(spread = 4.0), remote.copy(spread = 1.0)))
        assertEquals(listOf(sensor, remote, other), ranked)
        assertEquals(remote, ranked.first { it.matchesProtocol("Princeton / EV1527") })
        assertEquals(sensor, ranked.first { it.matchesProtocol(null) })
    }

    @Test fun podiumIsPerProtocolAndNeverRepeatsAGain() {
        val first = FinePoint(1, 0, 433920000, LabGain(24,24), TuneSample(-20.0,-50.0,42,false),
            true, true, protocol = "Princeton", spread = .1)
        val second = first.copy(time = 2, gain = first.gain.copy(amp=true), spread = .2)
        val sensor = first.copy(protocol = "Nexus / TFA TH")
        val rows = podium(listOf(first.copy(protocol = "Princeton / EV1527", spread = .5),
            first.copy(gain = LabGain(8,8), spread = 1.0), first, sensor, second,
            sensor.copy(gain = LabGain(16,16), spread = 4.0), sensor.copy(spread = null)))
        assertEquals(listOf("BEST","SECOND BEST","BEST"), rows.map { it.resultType })
        assertEquals(listOf(first.gain,second.gain,sensor.gain), rows.map { it.gain })
        assertTrue(podium(rows).all { it.recommended })
        assertEquals(1, podium(listOf(first.copy(protocol=null), first.copy(protocol=null))).size)
        assertTrue(podium(listOf(first.copy(sample=first.sample.copy(clipped=true)))).isEmpty())
    }

    @Test fun frequencyEditing() {
        listOf("", "1", "433,92", "97.", "6000.000000").forEach { assertTrue(it, acceptsMHz(it)) }
        listOf("4e2", "8000", "-2", "433/92", "12.34,5", "98MHz", "0.1234567", "6000.1", " 42").forEach {
            assertFalse(it, acceptsMHz(it))
        }
    }

    @Test fun automaticRecognitionSkipsUnknown() {
        assertNull(knownProtocol("Unknown"))
        assertNull(knownProtocol(""))
        assertEquals("Princeton", knownProtocol("Unknown + Princeton"))
        assertEquals("Nexus / TFA TH", knownProtocol("Nexus / TFA TH"))
    }
}
