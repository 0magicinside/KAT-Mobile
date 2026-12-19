package app.katmobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Keep connected RX running in background" (Settings, FLIPPER ZERO) is on unless the user turns it off. */
class BackgroundRxTest {
    /**
     * Display settings saved before 1.42.3 have no such field. They load with it on, as a new install does:
     * USB Flipper RX went on with the screen locked before the setting existed, and turned off it now stops
     * when the app is left. Gson keeps Appearance's defaults only because every field has one (the no-argument
     * constructor), which this pins.
     */
    @Test fun savedSettingsWithoutItKeepReceiving() {
        val saved = StateFormat.gson.fromJson("""{"theme":"Nightveil","vibration":true,"unique":false}""", Appearance::class.java)
        assertTrue(saved.backgroundRx)
        assertFalse(saved.backgroundNotice)
        assertEquals("Nightveil", saved.theme)
        assertTrue(saved.vibration)
        assertFalse(saved.unique)
        assertTrue(Appearance().backgroundRx)
    }

    @Test fun turnedOffStaysOff() {
        val off = StateFormat.gson.fromJson(StateFormat.gson.toJson(Appearance(backgroundRx = false, backgroundNotice = true)), Appearance::class.java)
        assertFalse(off.backgroundRx)
        assertTrue(off.backgroundNotice)
    }
}
