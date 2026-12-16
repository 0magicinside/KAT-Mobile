package app.katmobile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SpectrumRecognitionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun nextCardStaysPutAcrossRecognitionChanges() {
        val protocol = mutableStateOf<String?>(null)
        ui.setContent {
            InstrumentTheme {
                Column(Modifier.width(220.dp)) {
                    SpectrumRecognition(protocol.value, protocol.value?.let { "Carrier  433.920 MHz" })
                    Text("Waterfall")
                }
            }
        }
        fun top() = ui.onNodeWithText("Waterfall").fetchSemanticsNode().boundsInRoot.top
        val initial = top()
        for (name in listOf("Test", "A very long protocol name that would normally wrap", null)) {
            ui.runOnIdle { protocol.value = name }
            ui.onNodeWithText(name ?: "Waiting for a signal", substring = true).assertIsDisplayed()
            if (name != null) {
                val channel = ui.onNodeWithText("Carrier  433.920 MHz").assertIsDisplayed()
                val label = ui.onNodeWithText("Last recognized", substring = true)
                org.junit.Assert.assertTrue(channel.fetchSemanticsNode().boundsInRoot.top >=
                    label.fetchSemanticsNode().boundsInRoot.bottom)
            }
            assertEquals(initial, top(), 0f)
        }
    }
}
