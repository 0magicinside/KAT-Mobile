package app.katmobile

import android.content.Context
import android.hardware.usb.UsbManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import java.io.File

/** Opt in with -e parallelHardware yes on a QA phone with USB permission. */
class ParallelHardwareTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @Test fun dualTripleAndRegularRx(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("parallelHardware")=="yes")
        val ctx=ui.activity
        check(ctx.packageName.endsWith(".qa"))
        val usb=ctx.getSystemService(UsbManager::class.java)
        check(usb.hasPermission(HackRfUsb.devices(usb).single()))
        ui.waitUntil(10000){!Hub.loading.value}
        check(!Hub.status.value.running)
        val s=Hub.settings.value
        val prefs=ctx.getSharedPreferences("parallel_rx",Context.MODE_PRIVATE)
        val saved=prefs.all
        fun button(label:String)=ui.onNodeWithText(label).performClick()
        fun capture(name:String){
            val shot=InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            File(ctx.cacheDir,"rx-$name.png").outputStream().use {
                shot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
            }
            shot.recycle()
        }
        fun open(){
            ui.onNodeWithTag("receiver-feed").performScrollToNode(hasTestTag("parallel-open"))
            ui.onNodeWithTag("parallel-open").performClick()
        }
        try {
            open()
            button("Triple")
            ui.onNodeWithTag("parallel-clear").performScrollTo().performClick()
            button("Cancel")
            ui.onNodeWithTag("parallel-clear").performClick()
            ui.onNodeWithTag("confirm-parallel-clear").performClick()
            check((0..2).all{prefs.getString("ch$it",null)==""})
            Assert.assertEquals(s,Hub.settings.value)
            listOf("433.92","433.42","434.42").forEachIndexed{i,v->
                ui.onNodeWithTag("parallel-$i").performTextReplacement(v)
            }
            for(mode in listOf("Dual","Triple")){
                ui.onNodeWithText(mode).performScrollTo().performClick()
                ui.onNodeWithText("Start $mode RX").assertIsEnabled()
                ui.waitForIdle()
                for(gain in listOf("LNA","VGA")){
                    val direction=if((if(gain=="LNA")s.lna else s.vga)>0)"down" else "up"
                    ui.onNodeWithTag("$gain-$direction").performScrollTo().performClick()
                }
                button("Use saved gains")
                ui.onNodeWithText("Channel A · MHz").performScrollTo()
                capture(mode+"Setup")
                button("Start $mode RX")
                ui.waitUntil(12000){ui.onAllNodesWithText("00:03",substring=true).fetchSemanticsNodes().isNotEmpty()}
                if(ui.onAllNodesWithText("Show spectrum").fetchSemanticsNodes().isNotEmpty())button("Show spectrum")
                capture(mode)
                ui.onNodeWithTag("band-hold").performClick().assertIsSelected()
                val corner=ui.onNodeWithContentDescription("Resize RX spectrum")
                corner.performScrollTo().assertIsDisplayed()
                val oldHeight=prefs.getInt("band",118)
                val delta=if(oldHeight>240)-120f else 120f
                ui.waitForIdle()
                corner.performTouchInput { swipe(center,center+androidx.compose.ui.geometry.Offset(0f,delta),400) }
                ui.waitUntil(3000){prefs.getInt("band",118)!=oldHeight}
                ui.onNodeWithTag("band-fall").performClick()
                ui.onNodeWithTag("band-fall").performClick()
                button("Hide spectrum")
                capture(mode+"Compact")
                ui.onNodeWithTag("review-hits").performClick()
                ui.onNodeWithText("All channels").assertIsDisplayed()
                button("Back")
                // The recent buffer may evict its oldest entries as live packets
                // arrive. Clear must not remove any of the persisted Signals.
                val library=checkNotNull(Hub.library)
                fun savedIds()=library.rows("live","",null,false,Int.MAX_VALUE).map { it.id }.toSet()
                val beforeClear=savedIds()
                val newest=Hub.captures.value.lastOrNull()?.id
                ui.onNodeWithTag("live-clear").assertIsDisplayed().performClick()
                ui.onNodeWithTag("live-clear-confirm").performClick()
                ui.onNodeWithText("Stop").assertIsDisplayed()
                check(savedIds().containsAll(beforeClear)) { "Clear removed saved Signals" }
                if(newest!=null) check(Hub.captures.value.any{it.id==newest}) { "Recent buffer cleared" }
                ui.onNodeWithTag("focus-1").performClick()
                ui.onNodeWithText("433.42 MHz").assertIsDisplayed()
                ui.onNodeWithText("433.92 MHz").assertDoesNotExist()
                button("All")
                ui.waitUntil(16000){ui.onAllNodesWithText("00:10",substring=true).fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithText("Stop").assertIsDisplayed().performClick()
                ui.waitUntil(6000){ui.onAllNodesWithText("Restart").fetchSemanticsNodes().isNotEmpty()}
                capture(mode+"Stop")
                button("Restart")
                ui.waitUntil(7000){ui.onAllNodesWithText("00:01",substring=true).fetchSemanticsNodes().isNotEmpty()}
                if(mode=="Triple"){
                    button("Show spectrum")
                    fun dragC(){
                        ui.onNodeWithTag("rx-band").performTouchInput {
                            val point=androidx.compose.ui.geometry.Offset(width*.693f,centerY)
                            swipe(point,point+androidx.compose.ui.geometry.Offset(width*.085f,0f),400)
                        }
                    }
                    dragC()
                    ui.onNodeWithTag("apply-band").assertIsEnabled()
                    button("Cancel")
                    dragC()
                    button("+1 kHz")
                    capture("Drag")
                    ui.onNodeWithTag("apply-band").performScrollTo().performClick()
                    ui.waitUntil(7000){prefs.getString("ch2","")!="434.42" && prefs.contains("ch2")}
                    ui.onNodeWithText("434.42 MHz").assertDoesNotExist()
                }
                button("Stop")
                ui.waitUntil(6000){ui.onAllNodesWithText("Restart").fetchSemanticsNodes().isNotEmpty()}
                button("Edit")
            }
            button("Close")
            open()
            ui.onNodeWithText("Start Triple RX").assertIsEnabled()
            button("Close")
            Assert.assertEquals(s,Hub.settings.value)
            if(s.hopFrequencies.isNotBlank()){
                open()
                ui.onNodeWithTag("parallel-clear").performScrollTo().performClick()
                ui.onNodeWithTag("toggle-Also clear HOP list and gains").performClick()
                ui.onNodeWithTag("confirm-parallel-clear").performClick()
                ui.waitUntil(3000){Hub.settings.value.hopFrequencies.isBlank() && !Hub.settings.value.hopping}
                button("Close")
                Hub.configure(s)
                ui.waitForIdle()
            }
            check(!s.amp)
            ui.onNodeWithText(if(s.hopping)"Start HOP" else "Start RX").performScrollTo().performClick()
            ui.waitUntil(8000){Hub.status.value.running && Hub.status.value.bytes>0}
            ui.onNodeWithText("Stop RX").performScrollTo().performClick()
            ui.waitUntil(8000){!Hub.status.value.running}
        }finally{
            if(Hub.status.value.running) RadioService.action(ctx,"STOP")
            ui.waitUntil(8000){!Hub.status.value.running}
            if(Hub.settings.value!=s)Hub.configure(s)
            kotlinx.coroutines.runBlocking{Hub.flush()}
            prefs.edit().clear().apply {
                for((key,v) in saved) when(v){
                    is String->putString(key,v)
                    is Int->putInt(key,v)
                    is Boolean->putBoolean(key,v)
                }
            }.commit()
        }
    }
}
