package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class SweepPlanTest {
    private val sample = TuneSample(-22.0,-50.0,40,false)
    @Test fun distinctAndBounded() {
        for ((mode, count) in listOf(GainMode.Quick to 14, GainMode.Standard to 28, GainMode.Precision to 56, GainMode.Extreme to 192)) {
            val route = SweepPlan(mode).route()
            assertEquals(count, route.distinct().size)
            assertEquals(route.sortedWith(byGain), route)
            assertTrue(SweepPlan(custom=route).valid())
            assertTrue(route.containsAll(quickPairs))
        }
    }
    @Test fun extremeCoversEveryPairAndBothAmpStatesWithoutDuplicates() {
        val plan = SweepPlan(GainMode.Extreme, ScanSpeed.Turbo, smart = true)
        val expected = (0..40 step 8).flatMap { lna -> (0..62 step 2).map { LabGain(lna, it) } }.toSet()
        assertEquals(expected, plan.route(LabGain(24,24)).toSet())
        for ((compare, peak) in listOf(true to 12, false to 12, true to 40)) {
            val search = AdaptiveGain(compare, plan)
            val visited = mutableListOf<LabGain>()
            val both = compare && peak <= 20
            repeat(if (both) 384 else 192) {
                visited.add(search.gain)
                repeat(plan.ticks) { search.tick(peak) }
            }
            assertEquals(1, search.changes)
            assertEquals(visited.size, visited.distinct().size)
            assertEquals(expected, visited.filterNot { it.amp }.toSet())
            assertEquals(if (both) expected else emptySet(), visited.filter { it.amp }.map { it.copy(amp=false) }.toSet())
            if (both) visited.chunked(2).forEach { (off, on) ->
                assertFalse(off.amp)
                assertEquals(off.copy(amp = true), on)
            }
        }
    }

    @Test fun clockHonorsAllSpeedsAndOverload() {
        ScanSpeed.entries.forEach { speed ->
            val plan = SweepPlan(speed=speed,customMs=60000)
            val search = AdaptiveGain(false,plan)
            repeat(plan.ticks-1) {
                search.observe(sample,SignalMode.BURST)
                search.tick(40)
                assertEquals(quickPairs.first(),search.gain)
            }
            search.tick(40)
            assertEquals(quickPairs[1],search.gain)
            search.listen(1,sample.copy(clipped=true))
            assertEquals(quickPairs[2],search.gain)
        }
    }
    @Test fun smartExpansionOccursOnNextPass() {
        val plan = SweepPlan(speed=ScanSpeed.Turbo,smart=true)
        val search = AdaptiveGain(false,plan)
        repeat(14) { i ->
            if (i == 7) repeat(2) { search.observe(sample,SignalMode.BURST) }
            repeat(4) { search.tick(40) }
        }
        assertEquals(1, search.changes)
        assertTrue(search.state.startsWith("Up"))
        val next = plan.route(quickPairs[7])
        assertTrue(next.containsAll(listOf(LabGain(24,22),LabGain(24,28),LabGain(16,24),LabGain(32,24))))
        assertEquals(14,plan.route().size)
        val seen = mutableSetOf<LabGain>()
        repeat(next.size) { seen.add(search.gain); repeat(4) { search.tick(40) } }
        assertTrue(seen.contains(LabGain(24,22)))
    }
    @Test fun customPairSurvivesRestoreAndAmpStaysOff() {
        val plan = SweepPlan(GainMode.Custom, ScanSpeed.Custom, 501, true, listOf(LabGain(24,24)))
        val saved = StateFormat.gson.fromJson(StateFormat.gson.toJson(plan),SweepPlan::class.java)
        assertEquals(plan,saved)
        val search = AdaptiveGain(true,saved)
        repeat(300) { search.tick(10); assertFalse(search.gain.amp) }
        assertFalse(plan.copy(custom=emptyList()).valid())
        assertFalse(plan.copy(custom=plan.custom+plan.custom).valid())
        assertFalse(plan.copy(customMs=499).valid())
    }
}
