package app.katmobile

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test

class RxHealthUiTest {
    @get:Rule val ui=createComposeRule()
    @Test fun liveStallThenExit() {
        val status=RadioStatus(running=true,activeSampleRate=2000000)
        val live=status.copy(rxUpdateMs=2000,bytes=4000000)
        val data=mutableStateOf(RxSession(RxPort.HACKRF,1000).sample(status,1000,1000).sample(live,2000,2000))
        val open=mutableStateOf(true)
        ui.setContent { InstrumentTheme {
            if(open.value) ConnectionDetails(LinkBook(events=data.value.events),{},{},data.value){open.value=false}
        } }
        ui.onNodeWithText("Flowing").assertIsDisplayed()
        ui.onNodeWithText("100.0%").assertIsDisplayed()
        ui.runOnIdle { data.value=data.value.sample(live,5500,5500) }
        ui.onNodeWithText("No update").assertIsDisplayed()
        ui.runOnIdle { data.value=data.value.finish(6800,6800,true) }
        ui.onNodeWithText("Interrupted").assertIsDisplayed()
        ui.onNodeWithText("Done").assertIsDisplayed().performClick()
        ui.onNodeWithText("Last reception").assertDoesNotExist()
    }
}
