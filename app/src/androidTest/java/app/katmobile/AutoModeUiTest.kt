package app.katmobile

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.*

class AutoModeUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun homeAndSettingsShareMode() {
        check(ui.activity.packageName.endsWith(".qa"))
        ui.waitUntil(10000) { !Hub.loading.value }
        val original = Hub.settings.value
        try {
            for (mode in listOf("AM","AUTO","FM")) {
                ui.onNodeWithTag("rx-mode").performClick()
                ui.onNodeWithTag("rx-mode-$mode").performClick()
                ui.waitUntil(3000) { Hub.settings.value.modulation == mode }
                ui.onNodeWithTag("rx-mode").assertTextContains(mode,substring=true)
            }
            ui.onNodeWithText("Settings").performClick()
            ui.onNodeWithText("Search settings").performTextReplacement("demodulation")
            ui.onNodeWithText("Demodulation: FM").performScrollTo().performClick()
            ui.onNodeWithText("AUTO").performClick()
            ui.onNodeWithTag("settings-list").performScrollToNode(hasText("Save settings"))
            ui.onNodeWithText("Save settings").performClick()
            ui.waitUntil(4000) { Hub.settings.value.modulation == "AUTO" }
            ui.onNodeWithText("Settings saved").assertIsDisplayed()
            ui.onNodeWithText("OK").performClick()
            ui.waitUntil(3000) { Hub.notice.value.isBlank() }
            ui.onNodeWithText("HackRF").performClick()
            ui.onNodeWithTag("rx-mode").assertTextContains("AUTO",substring=true)
        } finally {
            Hub.configure(original)
            kotlinx.coroutines.runBlocking { Hub.flush() }
        }
    }
}
