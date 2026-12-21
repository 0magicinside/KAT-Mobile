package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class FlipperSpectrumTest {
    @Test fun squareWaveShowsItsFundamental() {
        val bins=pulseSpectrum(List(80){Pulse(it%2==0,500)})
        val peak=bins.indices.maxByOrNull{bins[it]}!!
        assertEquals(8,peak)
        assertTrue(pulseSpectrum(emptyList()).isEmpty())
    }
    @Test fun previousAutoSettingIsRestored() {
        assertEquals("AUTO",StateFormat.decode("""{"settings":{"modulation":"AUTO"}}""").settings.modulation)
    }
}
