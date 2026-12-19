package app.katmobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A Flipper's receive presets (Settings, FLIPPER ZERO; [FlipperPresets]). */
class FlipperPresetsTest {
    /** Settings saved before the presets existed receive as before: AM650 on one radio, AM650 + FM238 in Dual RX. */
    @Test fun savedSettingsWithoutThemReceiveAsBefore() {
        val saved=StateFormat.gson.fromJson("""{"frequency":433920000,"flipperExternal":true}""",RadioSettings::class.java)
        assertFalse(saved.flipperFm)
        assertEquals("AM650",saved.flipperAmPreset)
        assertEquals("FM238",saved.flipperFmPreset)
        assertEquals("AM650",FlipperPresets.single(saved))
        assertNull("a USB Flipper's rx_raw gets no preset: the firmware's own AM",FlipperPresets.forUsb(saved))
        saved.validate()
    }

    /** A preset this build does not know (a later build's, a hand-edited file) is the default; the session still opens. */
    @Test fun anUnknownSavedPresetIsTheDefault() {
        val saved=StateFormat.decode("""{"settings":{"flipperFm":true,"flipperFmPreset":"FM95","flipperAmPreset":"AM999"},"captures":[]}""")
        assertTrue(saved.settings.flipperFm)
        assertEquals("FM238",saved.settings.flipperFmPreset)
        assertEquals("AM650",saved.settings.flipperAmPreset)
        assertEquals("F4",StateFormat.decode("""{"settings":{"flipperFmPreset":"F4"},"captures":[]}""").settings.flipperFmPreset)
        assertTrue(FlipperPresets.label("F3").endsWith("USB: setting_user"))
        assertFalse(FlipperPresets.label("F4").contains("setting_user"))
    }

    @Test fun oneRadioReceivesWithTheFmPresetWhenFmIsChosen() {
        val jlr=RadioSettings(flipperFm=true,flipperFmPreset="F4")
        assertEquals("F4",FlipperPresets.single(jlr))
        assertEquals("F4",FlipperPresets.forUsb(jlr))
        assertEquals("AM270",FlipperPresets.forUsb(RadioSettings(flipperAmPreset="AM270")))
        assertTrue(FlipperPresets.hint("F4").contains("Jaguar Land Rover"))
        assertTrue(runCatching{RadioSettings(flipperFmPreset="AM650").validate()}.isFailure)
        assertTrue(runCatching{RadioSettings(flipperAmPreset="F4").validate()}.isFailure)
    }

    /** Desktop KAT's `flipper_preset` (doctor-firmware's rx_raw preset) in an imported config.ini. */
    @Test fun desktopsFlipperPresetImports() {
        val fm=StateFormat.ini("[radio]\nflipper_preset = f4\n",RadioSettings())
        assertTrue(fm.flipperFm)
        assertEquals("F4",fm.flipperFmPreset)
        assertEquals("AM650",fm.flipperAmPreset)
        val am=StateFormat.ini("[radio]\nflipper_preset = AM270\n",fm)
        assertFalse(am.flipperFm)
        assertEquals("AM270",am.flipperAmPreset)
        assertEquals("F4",am.flipperFmPreset)
        // doctor-firmware's FM14K has F4's modem settings; a name KAT does not know changes nothing.
        assertEquals("F4",StateFormat.ini("flipper_preset = FM14K",RadioSettings()).flipperFmPreset)
        assertEquals(RadioSettings(),StateFormat.ini("flipper_preset = FM999",RadioSettings()))
        assertEquals(RadioSettings(),StateFormat.ini("; flipper_preset = FM476",RadioSettings()))
    }
}
