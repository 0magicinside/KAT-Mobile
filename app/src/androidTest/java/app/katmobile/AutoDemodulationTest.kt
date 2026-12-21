package app.katmobile

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class AutoDemodulationTest {
    // Offline I/Q only. Two bursts on the same carrier with different modulation.
    private fun mixedIq(): ByteArray {
        val noise = java.util.Random(57)
        val raw = java.io.ByteArrayOutputStream()
        var phase = 0.0
        fun part(us: Int, amplitude: Int = 0, shift: Int = 0) {
            val step = 2 * PI * (250000 + shift) / 2000000
            repeat(us * 2) {
                phase += step
                raw.write((amplitude * cos(phase)).roundToInt() + noise.nextInt(7) - 3)
                raw.write((amplitude * sin(phase)).roundToInt() + noise.nextInt(7) - 3)
            }
        }
        part(40000)
        repeat(42) { part(500,52); part(if(it % 3 == 0) 1000 else 2000) }
        part(100000)
        repeat(100) { part(if(it % 3 == 0) 500 else 250,52,25000); part(250,52,-25000) }
        part(120000)
        return raw.toByteArray()
    }

    @Test fun sameStreamManualFiltersAndAuto() {
        val data = mixedIq()
        for(mode in sdrModes) {
            val seen = mutableListOf<Capture>()
            ReceivePipeline(RadioSettings(modulation=mode,showUnknown=true),250000.0,seen::add).use { rx ->
                for(i in data.indices step 16384) rx.process(data.copyOfRange(i,min(i+16384,data.size)))
                rx.flush()
            }
            seen.forEach { assertEquals(mode,it.rxMode) }
            val paths = seen.map { it.modulation }
            assertEquals(mode, if(mode=="AUTO") setOf("AM","FM") else setOf(mode), paths.toSet())
        }
    }

    @Test fun mixedParallelChannelsHaveIndependentCounts() {
        for (n in 2..3) {
            val plan = ParallelPlan.parse(listOf("433.92","433.42","434.42").take(n))
            val noise = java.util.Random(11)
            val data = ByteArray(4_800_000) { (noise.nextInt(5)-2).toByte() }
            for (lane in 0 until n) {
                val carrier = plan.channels[lane] - plan.center
                var sample = 320000
                var phase = 0.0
                fun part(us: Int, level: Int, shift: Int = 0) {
                    val step = 2 * PI * (carrier + shift) / 8000000
                    repeat(us * 8) {
                        phase += step
                        val k = 2 * sample++
                        data[k] = (data[k] + level * cos(phase)).roundToInt().toByte()
                        data[k+1] = (data[k+1] + level * sin(phase)).roundToInt().toByte()
                    }
                }
                if (lane == 1) repeat(100) {
                    part(if (it % 3 == 0) 500 else 250,26,25000)
                    part(250,26,-25000)
                } else repeat(42) {
                    part(500,if(lane==0) 32 else 12)
                    part(if(it % 3 == 0) 1000 else 2000,0)
                }
            }
            val settings=RadioSettings(modulation="AUTO",showUnknown=true,lna=24,vga=16,amp=false)
            val captures=mutableListOf<Capture>()
            ParallelDecoder(plan,settings) { _,c -> captures.add(c) }.use { rx ->
                rx.accept(data,data.size)
                assertTrue(captures.isNotEmpty())
                captures.forEach {
                    assertEquals("AUTO",it.rxMode)
                    assertEquals(HackRfGainSnapshot(24,16,false),it.rxGain)
                }
                val channels = rx.frame().channels
                channels.forEachIndexed { lane, ch ->
                    assertEquals(ch.count, ch.modes.am + ch.modes.fm)
                    assertTrue("lane $lane ${ch.modes}", if (lane==1) ch.modes.fm>0 else ch.modes.am>0)
                }
                rx.clearHits()
                assertTrue(rx.frame().channels.all { it.modes == ModulationCounts() && it.count == 0 })
            }
        }
    }
}
