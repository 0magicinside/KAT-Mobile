package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class RxHealthTest {
    private val s = RadioStatus(running=true,radioKind=RadioKind.HACKRF,activeSampleRate=2000000)
    private val start = RxSession(RxPort.HACKRF,1000).sample(s,1000,1000)
    private val active = s.copy(bytes=4000000,rxUpdateMs=2000)

    @Test fun actualIntervalAndRate() {
        val a = start.sample(active,2200,2200)
        assertEquals(RxCondition.FLOW,a.last!!.condition)
        assertEquals(4000000L,a.last!!.speed)
        assertEquals(200L,a.last!!.age)
        assertEquals(1.0,a.last!!.ratio!!,0.0001)
        val reduced = a.sample(active.copy(bytes=6000000,rxUpdateMs=3000),3000,3000)
        assertEquals(RxCondition.LOW,reduced.last!!.condition)
        assertEquals(0,reduced.stalls)
    }

    @Test fun staleStatusWarnsOnlyOnceAndRecovers() {
        var a = start.sample(active,2000,2000)
        for(i in 3..7) a=a.sample(active,i*1000L,i*1000L)
        assertEquals(1,a.stalls)
        assertEquals(RxCondition.STALL,a.last!!.condition)
        a=a.sample(active.copy(bytes=8000000,rxUpdateMs=8000),8000,8000)
        assertEquals("USB updates resumed",a.events.first().message)
        assertEquals(1,a.stalls)
    }

    @Test fun flipperSilenceIsNotAStall() {
        for(p in listOf(RxPort.SERIAL,RxPort.BLE)) {
            val a=RxSession(p,1000).sample(s,70000,70000)
            assertEquals(RxCondition.LINK,a.last!!.condition)
            assertNull(a.last!!.ratio)
            assertEquals(0,a.stalls)
        }
    }

    @Test fun bleGapsAreDeltas() {
        val a=RxSession(RxPort.BLE,0).sample(s,0,0)
        val b=a.sample(s.copy(gaps=2),1000,1000,-68)
        assertEquals(RxCondition.DROP,b.last!!.condition)
        assertEquals(-68,b.last!!.dbm)
        assertEquals(RxCondition.LINK,b.sample(s.copy(gaps=2),2000,2000).last!!.condition)
    }

    @Test fun userStopAndInterruptionAreDistinct() {
        val end=start.finish(125000,125000,false)
        assertEquals(RxCondition.STOP,end.last!!.condition)
        assertEquals("00:02:04",rxClock(end.duration))
        assertEquals(end,end.finish(126000,126000,true))
        val lost=start.finish(5000,5000,true)
        assertEquals(RxCondition.LOST,lost.last!!.condition)
        assertEquals(lost,lost.finish(6000,6000,false))
    }

    @Test fun boundsAndNoIdleSamples() {
        var a=start
        for (i in 2L..125L) a=a.sample(s.copy(rxUpdateMs=i*1000,bytes=(i-1)*4000000),i*1000,i*1000)
        assertEquals(60,a.points.size)
        assertEquals(66000L,a.points.first().time)
        val stopped=a.finish(126000,126000,false)
        assertEquals(stopped,stopped.sample(s,160000,160000))
    }

    @Test fun secondTapResumesEvenAfterTheChartMoves() {
        val a=start.sample(active,2000,2000)
        val pos=58.5f/60
        val cursor=a.inspect(null,pos)
        assertEquals(1000L,cursor)
        val later=a.sample(active,3000,3000)
        assertNull(later.inspect(cursor,pos))
        assertNull(later.inspect(null,0f))
    }

    @Test fun stoppedSummaryUsesMeasuredIntervalAndDecimalUnits() {
        val a=start.sample(active,2000,2000).finish(2200,2200,false)
        assertEquals(4000000L,a.last!!.bytes)
        assertEquals("4.000 MB/s",flowRate(a.meanSpeed))
    }

    @Test fun intentionalPauseDoesNotWarn() {
        assertEquals(RxCondition.PAUSE,start.sample(s.copy(transmitting=true),6000,6000).last!!.condition)
    }
}
