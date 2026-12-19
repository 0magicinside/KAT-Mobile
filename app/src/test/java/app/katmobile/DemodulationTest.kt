package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class DemodulationTest {
    @Test fun modesSurviveProfileAndSessionRestore() {
        assertEquals("AUTO", RadioSettings().modulation)
        for (mode in listOf("AUTO","AM","FM")) {
            val radio = RadioSettings(modulation=mode)
            assertEquals(mode, mergeRadio(portableRadio(radio), RadioSettings()).modulation)
            assertEquals(mode, StateFormat.decode(StateFormat.gson.toJson(Saved(settings=radio))).settings.modulation)
        }
        assertTrue(runCatching { RadioSettings(modulation="invalid").validate() }.isFailure)
    }

    private val am = RxBurst(21,315,"AM",intArrayOf(100,-200))
    private val fm = am.copy(modulation="FM",pulses=intArrayOf(101,-201))

    private fun hits(mode: String, vararg b: RxBurst): List<String> {
        val out = mutableListOf<String>()
        routeBursts(b.toList(),mode,{out.add(it.modulation)}) {
            Capture(modulation=it.modulation)
        }
        return out
    }

    @Test fun filterByPathAndKeepDistinctSignals() {
        assertEquals(listOf("AM","FM"),hits("AUTO",am,fm))
        assertEquals(listOf("FM"),hits("FM",am,fm))
        assertEquals(listOf("AM"),hits("AM",am,fm))
        assertTrue(hits("AUTO",am.copy(modulation="invalid")).isEmpty())
        assertEquals(ModulationCounts(1,2),ModulationCounts().add("FM").add("AM").add("FM"))
    }

    @Test fun onlySameWindowEquivalentTwinsAreCollapsed() {
        val twin = am.copy(modulation="FM")
        assertEquals(listOf("AM"),hits("AUTO",am,twin))
        assertEquals(listOf("AM","FM"),hits("AUTO",am,twin.copy(start_sample=22)))
        assertEquals(listOf("AM","AM"),hits("AUTO",am,am))
    }
}
