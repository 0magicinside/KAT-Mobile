package app.katmobile

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class ParallelUiTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @Test fun shortcutVisibility(){
        val prefs=ui.activity.getSharedPreferences("parallel_rx",0)
        val saved=prefs.all["home"] as? Boolean
        try {
            ui.runOnUiThread {
                ui.activity.setContent {
                    InstrumentTheme {
                        androidx.compose.foundation.layout.Column {
                            ParallelHomeToggle()
                            if(parallelHomeEnabled()) ParallelEntry(true)
                        }
                    }
                }
            }
            val toggle=ui.onNodeWithTag("toggle-Show on HackRF home")
            if(saved==false) toggle.performClick()
            ui.onNodeWithTag("parallel-open").assertExists()
            toggle.performClick()
            ui.onNodeWithTag("parallel-open").assertDoesNotExist()
            check(!prefs.getBoolean("home",true))
            toggle.performClick()
            ui.onNodeWithTag("parallel-open").assertExists()
        } finally {
            if(saved==null)prefs.edit().remove("home").commit() else prefs.edit().putBoolean("home",saved).commit()
        }
    }

    @Test fun settingsAndGuide(){
        ui.waitUntil(10000){ !Hub.loading.value }
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("parallel-open"))
        ui.onNodeWithTag("parallel-open").performClick()
        ui.onNodeWithText("Triple").performClick()
        val amp=ui.onNodeWithTag("toggle-RF amplifier (AMP)")
        amp.performScrollTo()
        ui.onNodeWithText("Nearby",substring=true,ignoreCase=false).performScrollTo().performClick()
        amp.assertIsOff().performClick().assertIsOn()
        ui.onNodeWithText("Use saved gains").performScrollTo().performClick()
        if(Hub.settings.value.amp)amp.assertIsOn() else amp.assertIsOff()
        val start=ui.onNodeWithText("Start Triple RX")
        for((i,value) in listOf("433.92","433.42","434.42").withIndex())
            ui.onNodeWithTag("parallel-$i").performTextReplacement(value)
        start.assertIsEnabled()
        val third=ui.onNodeWithTag("parallel-2")
        listOf("433.92","868","6001","0","433.921").forEach{
            third.performTextReplacement(it)
            if(it=="868" || it=="433.921") start.assertDoesNotExist() else start.assertIsNotEnabled()
        }
        third.performTextReplacement("434,42")
        start.assertIsEnabled()
        ui.onNodeWithText("Guide").performClick()
        ui.onNodeWithText("Limits").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithText("About").performClick()
        ui.onNodeWithTag("about-list").performScrollToNode(hasText("HACKRF / DUAL & TRIPLE RX"))
    }

    @Test fun stableReview(){
        val a=ChannelEvent(0,2000,Capture(protocol="Nexus"))
        val b=ChannelEvent(1,3000,Capture(protocol="Other"))
        fun frame(events:List<ChannelEvent>)=ParallelFrame(listOf(ChannelStats(433920000,-40,events.size,"",0,emptyList())),events,3000,16.0,false)
        val live=mutableStateOf(frame(listOf(a,b)))
        var tapped:ChannelEvent?=null
        var cleared=false
        ui.runOnUiThread {ui.activity.setContent {InstrumentTheme {HitList(live.value,-1,{}, {tapped=it}){cleared=true}}}}
        ui.onNodeWithText("Nexus  ·  1").performClick()
        ui.onNodeWithText("Other").assertDoesNotExist()
        ui.runOnIdle{live.value=frame(listOf(a,b,a))}
        ui.onNodeWithText("Nexus").performClick()
        ui.runOnIdle {check(tapped==a)}
        ui.onNodeWithText("Refresh (+1)").performClick()
        ui.onNodeWithText("Nexus  ·  2").assertExists()
        ui.onNodeWithTag("clear-parallel-hits").performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.runOnIdle{check(!cleared)}
        ui.onNodeWithTag("clear-parallel-hits").performClick()
        ui.onNodeWithText("Clear").performClick()
        ui.runOnIdle{check(cleared)}
    }

    @Test fun reviewRecognizedPacket(){
        var saved=false
        val hit=ChannelEvent(1,1234,Capture(protocol="Nexus",serial="42",pulses=listOf(Pulse(true,500),Pulse(false,1000))))
        ui.runOnUiThread {
            ui.activity.setContent {
                InstrumentTheme { HitPreview(hit,true,{}, {saved=true}) }
            }
        }
        ui.onNodeWithText("B  ·  Nexus").assertIsDisplayed()
        ui.onNodeWithText("Serial  42").assertIsDisplayed()
        ui.onNodeWithText("Open signal").performClick()
        ui.runOnIdle { check(saved) }
    }

    @Test fun themeAndModeChanges(){
        val look=mutableStateOf(Appearance())
        ui.runOnUiThread {
            ui.activity.setContent {
                InstrumentTheme {
                    CompositionLocalProvider(LocalLook provides look.value) { ParallelEntry(true) }
                }
            }
        }
        ui.onNodeWithTag("parallel-open").performClick()
        for(t in studioThemes){
            ui.runOnIdle{look.value=Appearance(theme=t.name)}
            ui.onNodeWithText("Dual").performClick()
            ui.onNodeWithText("Start Dual RX").assertIsDisplayed()
            ui.onNodeWithText("Triple").performClick()
            ui.onNodeWithText("Start Triple RX").assertIsDisplayed()
        }
        ui.onNodeWithText("Close").performClick()
    }
}
