package app.katmobile

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PaletteDeviceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @Before fun dedicatedApp() {
        Assume.assumeTrue(ui.activity.packageName.endsWith(".review.cookie.qa"))
        ui.waitUntil(15000) { !Hub.loading.value }
    }
    private fun press(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()
    private fun tag(label: String) = ui.onNodeWithTag(label).performScrollTo().performClick()
    private fun open() = ui.onNodeWithContentDescription("Display and alerts").performClick()
    private fun back() = ui.onNodeWithContentDescription("Back").performClick()
    private fun close() = ui.onNodeWithContentDescription("Close").performClick()
    private fun phase(name: String) = Assume.assumeTrue(
        InstrumentationRegistry.getArguments().getString("phase") == name
    )

    @Test fun choosePalette() {
        phase("save")
        open()
        press("Look & feel")
        tag("preview-Custom")
        ui.onNodeWithText("Custom colors").assertIsDisplayed()
        tag("color-C4A4FF")
        press("Background")
        tag("color-0F102B")
        press("Surface")
        tag("color-211932")
        back()
        tag("preview-Custom")
        close()
        ui.onNodeWithText("Custom colors").assertDoesNotExist()
        ui.waitForIdle()
        val look = ConnectedRx.appearance(ui.activity)
        Assert.assertEquals("Custom",look.theme)
        Assert.assertEquals("C4A4FF",look.accent)
        Assert.assertEquals("211932",look.surface)
        Assert.assertEquals("0F102B",look.background)
        ui.activity.getSharedPreferences("checks",0).edit().putInt("pid",android.os.Process.myPid()).commit()
    }

    @Test fun reopenPalette() {
        phase("load")
        Assert.assertNotEquals(android.os.Process.myPid(),ui.activity.getSharedPreferences("checks",0).getInt("pid",-1))
        val look = ConnectedRx.appearance(ui.activity)
        Assert.assertEquals("Custom",look.theme)
        Assert.assertEquals("C4A4FF",look.accent)
        Assert.assertEquals("211932",look.surface)
        Assert.assertEquals("0F102B",look.background)
        open()
        ui.onNodeWithText("Custom").assertExists()
        press("Look & feel")
        tag("preview-Custom")
        ui.onNodeWithTag("color-C4A4FF").assertIsSelected()
        press("Hex code")
        ui.onNode(hasSetTextAction()).performScrollTo().performClick()
        close()
        ui.onNodeWithText("Custom colors").assertDoesNotExist()
    }

    @Test fun optionsAndPalettes() {
        open()
        press("Look & feel")
        for (name in studioThemes.map { it.name } + listOf("Classic","Nightveil","Original")) {
            tag("preview-$name")
            ui.onNodeWithText(name).assertExists()
        }
        press("Fine tune")
        press("Signal colors")
        press("Unknown")
        tag("color-FFD16A")
        ui.onNodeWithTag("color-FFD16A").assertIsSelected()
        back()
        back()
        press("Cards")
        press("Visible cards")
        ui.onNodeWithText("Latest signal").assertExists()
        press("Visible cards")
        press("Shortcuts")
        ui.onNode(hasText("Shortcut 1:",substring=true)).performScrollTo().assertIsDisplayed()
        press("Shortcuts")
        press("Signal lists")
        for(name in listOf("Group by protocol","Receive layout:","Receive limit:","Signals layout:","Signals limit:")) {
            val control = ui.onNode(hasText(name,substring=true))
            control.performScrollTo()
            ui.waitUntil(2000) { control.isDisplayed() }
            control.assertIsDisplayed()
        }
        back()
        press("Alerts")
        val sound = ui.onNodeWithTag("toggle-Detection sound")
        if(!ConnectedRx.appearance(ui.activity).sound) sound.performScrollTo().performClick()
        ui.onNodeWithText("Test alert").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        sound.performScrollTo().performClick()
        ui.onNodeWithText("Done").performClick()
    }

    @Test fun optionsByCategory() {
        ui.onNodeWithContentDescription("Settings",useUnmergedTree=true).performClick()
        val list = ui.onNodeWithTag("settings-list")
        for (category in listOf("General","Display","Privacy","Storage","Other","All")) {
            list.performScrollToIndex(0)
            ui.onNodeWithText(category).performScrollTo().performClick()
            ui.waitForIdle()
        }
        for (title in listOf("GENERAL · DETECTION ALERTS","APP UPDATES","PROTOCOLS / KAT RX",
            "IQ RECORDING","RADIO","RTL-SDR (RX ONLY)","FLIPPER ZERO","TRANSMIT","FREQUENCY HOPPING",
            "SIGNAL / DETECTION","LOCATION","SESSION / ARCHIVE","Save settings")) {
            list.performScrollToNode(hasText(title,substring=true,ignoreCase=true))
        }
    }
}
