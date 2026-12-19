package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class DualHistoryTest {
    @Test fun holdsPairedPeaksWhileHistoryRolls() {
        val history=DualHistory()
        repeat(20) { history.append(it.toLong(),-90,-95) }
        assertNull(history.trace.value.last)
        history.append(20,-60,-80)
        history.append(21,-50,-55)
        repeat(80) { history.append(22L+it,-90,-95) }
        val event=requireNotNull(history.trace.value.last)
        val peak=event.points[event.marker]
        assertEquals(21L,peak.timeMs)
        assertEquals(-50,peak.am)
        assertEquals(-55,peak.fm)
        assertEquals(64,history.trace.value.live.size)
        history.append(102,-90,-44)
        assertEquals(102L,history.trace.value.last!!.points.last().timeMs)
        history.clear()
        assertEquals(DualTrace(),history.trace.value)
    }

    @Test fun frameUsesRemoteIntervalsAndRetainsContext() {
        val h=DualHistory()
        repeat(12){ h.append(1000L+it,-80,-90,it*200L) }
        h.attach(DualFrame(2010L,listOf(500,1500)))
        repeat(70){ h.append(2000L+it,-81,-92,2400L+it*200L) }
        val w=requireNotNull(h.trace.value.named)
        assertEquals(2200L,w.points[w.marker].radioMs)
        assertEquals(2008.0,w.frame!!.startMs,0.001)
        assertEquals(8,w.points.lastIndex-w.marker)
        h.clear()
        assertNull(h.trace.value.named)
    }
}
