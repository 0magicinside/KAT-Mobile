package app.katmobile

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BleSessionUiTest {
    @get:Rule val compose=createComposeRule()
    @Test fun holdOpensOriginalPeakWhileNewReadingsArrive(){
        val received=Capture(protocol="Test lamp",source="Pocket BLE live",frequency=433920000)
        BleHistory.samples.value=emptyList()
        BleHistory.append(-88,433920000,"INT",null)
        BleHistory.append(-41,433919830,"INT",received,433920000)
        var opened:Capture?=null
        var requestedHz=0L
        try{
            compose.setContent{InstrumentTheme{androidx.compose.foundation.layout.Column{SessionReview(tuneTo={requestedHz=it}){opened=it}}}}
            compose.onNodeWithText("Hold last 30 s").performClick()
            compose.runOnIdle{BleHistory.boundary();BleHistory.append(-30,315000000,"EXT",null)}
            compose.onNodeWithText("Tune to 433.920000 MHz").performClick()
            compose.runOnIdle{assertEquals(433920000L,requestedHz)}
            compose.onNodeWithText("Open capture · Test lamp").performClick()
            compose.runOnIdle{assertEquals(received,opened)}
            compose.onNodeWithText("Return to live").performClick()
            compose.onNodeWithText("Open capture · Test lamp").assertDoesNotExist()
        }finally{BleHistory.samples.value=emptyList()}
    }
}
