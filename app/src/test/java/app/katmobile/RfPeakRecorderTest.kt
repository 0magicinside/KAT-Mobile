package app.katmobile
import org.junit.Assert.*
import org.junit.Test

class RfPeakRecorderTest {
    @Test fun oneRecordForEachExcursion(){
        val r=RfPeakRecorder(-65)
        val events=listOf(-82,-65,-60,-67,-71,-62,-70,-72,-85,-65,-71,-71)
            .mapIndexedNotNull{i,v->r.read(i*170L,v,false)}
        assertEquals(listOf(-60,-65),events.map{it.peakDbm})
        assertEquals(6*170L,events.first().spanMs)
        assertNull(r.finish())
    }
    @Test fun knownBurstIsNotAlsoUnknown(){
        val r=RfPeakRecorder(-65)
        r.read(0,-47,false);r.read(170,-45,true)
        assertNull(r.finish())
    }
}
