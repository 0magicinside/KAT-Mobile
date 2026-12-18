package app.katmobile

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ParallelPlanTest {
    @Test fun validatesHardwareWindowAndKeepsLaneOrder() {
        val p=ParallelPlan.parse(listOf("433,92","433.42","434.42"))
        assertEquals(listOf(433920000L,433420000L,434420000L),p.channels)
        listOf(p,ParallelPlan.parse(listOf("1","1.4")),
            ParallelPlan.parse(listOf("6000","5999.6")),
            ParallelPlan.parse(listOf("868.123456","869.19"))).forEach { plan ->
            assertTrue(plan.center in 1000000L..6000000000L)
            assertTrue(plan.channels.all{abs(it-plan.center) in 175000L..1400000L})
        }
    }
    @Test fun rejectsInvalidAndIncompatibleChannels() {
        for(b in listOf("","0","1.","8000","NaN","433.9200001","433.92","434.319999","868.35")){
            assertTrue(b,runCatching{ParallelPlan.parse(listOf("433.92",b))}.isFailure)
        }
        assertTrue(runCatching{ParallelPlan.parse(listOf("433"))}.isFailure)
        assertTrue(runCatching{ParallelPlan.parse(listOf("433","434.4","435.8"))}.isFailure)
        assertTrue(runCatching{ParallelPlan.parse(listOf("433","434","435","436"))}.isFailure)
    }

    @Test fun hopTracesRejectPreviousFrequencyAndKeepOnlyOwnPeaks(){
        val a=RadioStatus(frequency=101300000L,spectrumCenter=101050000L,rxUpdateMs=500,spectrum=listOf(-10f,-60f))
        val b=a.copy(frequency=433000000L,rxUpdateMs=1000)
        val first=hopTrace(null,a,true)!!
        assertNull(hopTrace(null,b,true))
        val other=hopTrace(null,b.copy(spectrumCenter=432750000L,spectrum=listOf(-80f,-70f)),true)!!
        val next=hopTrace(first,a.copy(rxUpdateMs=2500,spectrum=listOf(-40f,-30f)),true)!!
        assertEquals(listOf(-10f,-30f),next.peak)
        assertEquals(listOf(-80f,-70f),other.peak)
        assertEquals(2,next.rows.size)
        assertEquals(1,other.rows.size)
    }

    @Test fun transferPreservesOrderAndNormalizesDecimalCommas(){
        assertEquals("2412,101.3,433.000001",hopTransfer(listOf("2412","101,30","433.000001")))
        assertEquals("433,433.1",hopTransfer(listOf("433","433.1")))
        for(b in listOf("","433.00","0","6001","NaN","1.0000001"))
            assertTrue(runCatching{hopTransfer(listOf("433",b))}.isFailure)
        assertEquals(1000000L..3800000L,nearbyRange(1000000))
        assertEquals(5997200000L..6000000000L,nearbyRange(6000000000L))
    }

    @Test fun widelySeparatedBandsRequireHopping() {
        for (channels in listOf(listOf("85","433","4500"),listOf("85","433"),
            listOf("433","4500"),listOf("433","435.800001"),
            listOf("101.3","433","2412"),listOf("101.3","433"),
            listOf("101.3","2412"),listOf("433","2412"))) {
            val error=assertThrows(IllegalArgumentException::class.java){ParallelPlan.parse(channels)}
            assertTrue(error.message.orEmpty().contains("Hop"))
        }
        for (low in listOf(85,433,4500)) {
            val pair=listOf("$low","$low.4")
            val triple=pair+"${low+2}.8"
            ParallelPlan.parse(pair)
            assertEquals(ParallelPlan.parse(triple).center,ParallelPlan.parse(triple.reversed()).center)
        }
    }

    @Test fun settingsAndPerLaneRepeats(){
        val base=RadioSettings(lna=24,vga=42,modulation="FM",showUnknown=true,ignoreDuplicates=true,
            keepScreen=false,amp=true,hopping=true,iqAuto=true)
        val config=base.forParallel(ParallelPlan.parse(listOf("433.92","433.42")))
        assertTrue(config.lna==24 && config.vga==42 && config.modulation=="FM" && !config.keepScreen)
        assertTrue(!config.hopping && config.amp && !config.iqAuto && base.hopping && base.amp)
        for(on in listOf(true,false)){
            val rx=base.copy(amp=on).forParallel(ParallelPlan.parse(listOf("433.92","433.42")))
            assertEquals(if(on)1 else 0,Wire.configuration(rx).single{it.request==17}.value)
        }
        val events=HitBuffer(config)
        val c=Capture(time=500,protocol="Unknown",pulses=listOf(Pulse(true,500)))
        assertTrue(events.add(0,0,c))
        events.add(0,900,c.copy(time=1400))
        events.add(1,1000,c)
        assertEquals(listOf(1,2),events.snapshot().map{it.capture.repeats})
        val separate=HitBuffer(config.copy(ignoreDuplicates=false))
        listOf(500L,750L,1500L).forEach{separate.add(0,it,c.copy(time=it))}
        assertEquals(2,separate.snapshot().size)
        assertFalse(HitBuffer(config.copy(showUnknown=false)).add(0,0,c))
        assertFalse(events.add(0,0,c.copy(offsetHz=120000.0)))
        repeat(80){separate.add(0,it*1000L+3000,c.copy(time=it*1000L+3000))}
        assertEquals(60,separate.snapshot().size)
    }

    @Test fun gainProfilesFollowMHzAndRoundTrip(){
        val a=RadioSettings(hopping=true,hopFrequencies="101.3,433,2412",hopGains=listOf(HopGain(433000000,RxGain(16,14,true))))
        val restored=StateFormat.decode(StateFormat.gson.toJson(Saved(settings=a))).settings
        assertEquals(a,restored)
        val b=restored.withHopList("433,101.3")
        assertEquals(RxGain(16,14,true),b.gainFor(433000000))
        assertEquals(a.rxGain(),b.gainFor(101300000))
        assertTrue(b.withHopList("101.3").hopGains.isEmpty())
        val blank=b.withHopList("")
        blank.validate()
        assertFalse(blank.hopping)
        assertThrows(IllegalArgumentException::class.java){blank.copy(hopping=true).validate()}
        assertThrows(IllegalArgumentException::class.java){a.copy(hopGains=listOf(HopGain(433000000,RxGain(50,1,false)))).validate()}
    }
}
