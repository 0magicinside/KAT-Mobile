package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class IqStudioTest {
    @Test fun preciseLoopAcrossManyWraps() {
        assertEquals(LoopTick(100,1),loopTick(147,3,100,150))
        assertEquals(LoopTick(101,3),loopTick(147,104,100,150))
        assertEquals(LoopTick(2,5000000),loopTick(0,5000000,2,3))
        assertTrue(runCatching {loopTick(0,5,3,3)}.isFailure)
    }

    @Test fun secondsAndBounds() {
        assertEquals(1024L,parseSeconds("0,000512",2000000,1024))
        assertEquals(1L,parseSeconds("0.0000005",2000000,1024))
        for(v in listOf("-1","NaN","1e7","0.0005121","1.2.3",""))
            assertNull(parseSeconds(v,2000000,1024))
    }

    @Test fun matchingAxesAndSignedDifference() {
        val a=StudioShot(title="A",type="Spectrum",center=100000000,rate=2000000,trace=List(256){-30f})
        val b=a.copy(trace=List(256){-60f})
        assertTrue(a.compatible(b))
        assertFalse(a.compatible(b.copy(center=a.center+1)))
        assertFalse(a.compatible(b.copy(rate=250000)))
        assertFalse(a.compatible(b.copy(trace=emptyList())))
        assertEquals(30f,difference(a.trace,b.trace).first())
        assertEquals(-30f,difference(b.trace,a.trace).last())
    }
}
