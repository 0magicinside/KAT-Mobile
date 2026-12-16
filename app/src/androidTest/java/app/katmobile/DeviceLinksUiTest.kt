package app.katmobile

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test

class DeviceLinksUiTest {
    @get:Rule val ui = createComposeRule()

    @Test fun detailsStayLiveAndCanBeClosed() {
        val open = mutableStateOf(false)
        val state = mutableStateOf(LinkBook())
        val device = UsbLink("a", "HackRF One", false, Access.NEEDED)
        ui.setContent {
            InstrumentTheme {
                val book = state.value
                LinkStatus(book.badge(false, false, false, false, false)) { open.value = true }
                if (open.value) ConnectionDetails(book, {
                    state.value = book.scan(listOf(device), 1)
                }, { state.value = state.value.clearHistory() }) { open.value = false }
            }
        }
        ui.onNodeWithText("WAITING").performClick()
        ui.onNodeWithText("Waiting for a supported receiver").assertIsDisplayed()
        ui.onNodeWithText("Refresh USB").performClick()
        ui.onNodeWithText("USB access required").assertIsDisplayed()
        ui.runOnIdle { state.value = state.value.scan(listOf(device), 2, device.key) }
        ui.onNodeWithText("USB access denied").assertIsDisplayed()
        ui.runOnIdle {
            repeat(5) {
                state.value = state.value.scan(emptyList(), 3).scan(listOf(device), 4)
            }
        }
        ui.onNodeWithText("THIS SESSION").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Clear").performScrollTo().performClick()
        ui.onNodeWithText("THIS SESSION").assertDoesNotExist()
        ui.onNodeWithText("USB access required").assertIsDisplayed()
        ui.onNodeWithText("Refresh USB").performClick()
        ui.onNodeWithText("Clear").assertDoesNotExist()
        ui.onNodeWithText("Done").assertIsDisplayed().performClick()
        ui.onNodeWithText("Device connection").assertDoesNotExist()
        ui.onNodeWithText("DETECTED").assertIsDisplayed()
    }
}
