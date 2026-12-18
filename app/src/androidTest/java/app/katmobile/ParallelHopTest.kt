package app.katmobile

import android.hardware.usb.UsbManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import kotlinx.coroutines.runBlocking
import java.io.File

class ParallelHopTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()

    @Test fun transferAndReceive() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("parallelHardware")=="yes")
        val ctx=ui.activity
        check(ctx.packageName.endsWith(".qa"))
        val usb=ctx.getSystemService(UsbManager::class.java)
        check(usb.hasPermission(HackRfUsb.devices(usb).single()))
        ui.waitUntil(10000){!Hub.loading.value}
        check(!Hub.status.value.running)
        val original=Hub.settings.value
        check(!original.amp && !original.iqAuto)
        val log=File(ctx.cacheDir,"parallel-hop-test.txt")
        log.writeText("Dwell ${original.hopDwellMs} ms\n")
        fun shot(name:String){
            val image=InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            File(ctx.cacheDir,"rx-$name.png").outputStream().use {
                image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
            }
            image.recycle()
        }
        fun tag(id:String)=ui.onNodeWithTag(id)
        fun fill(n:Int){
            tag("parallel-open").performClick()
            ui.onNodeWithText(if(n==2)"Dual" else "Triple").performClick()
            val start=ui.onNodeWithText(if(n==2)"Start Dual RX" else "Start Triple RX")
            tag("parallel-0").performTextReplacement("101,3")
            tag("parallel-1").performTextReplacement("101.3000")
            start.assertIsNotEnabled()
            tag("to-hop").assertDoesNotExist()
            tag("parallel-range").assertTextContains("98.5 – 104.1",substring=true)
            tag("parallel-1").performTextReplacement("433")
            if(n==3)tag("parallel-2").performTextReplacement("2412")
            start.assertDoesNotExist()
            ui.onNodeWithText("Cannot receive together",substring=true).performScrollTo()
            tag("to-hop").assertIsDisplayed()
        }
        try{
            tag("gain-open").performScrollTo().performClick()
            ui.onNodeWithText("Nearby",substring=true).performScrollTo().performClick()
            tag("apply-gain").performClick()
            ui.waitUntil(3000){Hub.settings.value.rxGain()==RxGain(24,16,false)}
            for(n in 2..3){
                val before=Hub.settings.value
                tag("receiver-feed").performScrollToNode(hasTestTag("parallel-open"))
                fill(n)
                if(n==3)shot("HopRange")
                tag("to-hop").performClick()
                tag("cancel-hop").performClick()
                Assert.assertEquals(before,Hub.settings.value)
                tag("to-hop").performClick()
                if(n==3){
                    ui.waitForIdle()
                    android.os.SystemClock.sleep(450)
                    tag("hop-interval").performTextReplacement("249")
                    tag("confirm-hop").assertIsNotEnabled()
                    tag("hop-interval").performTextReplacement("30001")
                    tag("confirm-hop").assertIsNotEnabled()
                    tag("hop-interval").performTextReplacement("750")
                    tag("confirm-hop").assertIsEnabled()
                    android.os.SystemClock.sleep(500)
                    shot("HopConfirm")
                    tag("hop-gain-open").performScrollTo().performClick()
                    tag("gain-hz-433000000").performScrollTo().performClick()
                    ui.onAllNodesWithTag("LNA-down").onLast().performScrollTo().performClick()
                    ui.onAllNodesWithTag("VGA-down").onLast().performScrollTo().performClick()
                    ui.onAllNodesWithTag("toggle-RF amplifier (AMP)").onLast().performScrollTo().performClick()
                    ui.waitForIdle()
                    android.os.SystemClock.sleep(350)
                    shot("Gains")
                    tag("apply-gain").performClick()
                }
                tag("confirm-hop").performClick()
                val expected=before.withHopList(if(n==2)"101.3,433" else "101.3,433,2412").copy(hopping=true,
                    hopDwellMs=if(n==2)before.hopDwellMs else 750,hopGains=if(n==2)emptyList() else listOf(HopGain(433000000,RxGain(16,14,true))))
                ui.waitUntil(5000){Hub.settings.value==expected}
                ui.waitUntil(5000){ui.onAllNodesWithTag("hop-strip").fetchSemanticsNodes().isNotEmpty()}
                log.appendText("Applied dwell ${expected.hopDwellMs} ms\n")
                val seen=mutableListOf<Long>()
                var bytes=0L
                var last=-1L
                ui.waitUntil(15000L+expected.hopDwellMs*3L*n){
                    val r=Hub.status.value
                    if(r.running && r.radioKind==RadioKind.HACKRF && r.hopTotal==n && r.hopSwitches.toLong()!=last && r.bytes>bytes){
                        last=r.hopSwitches.toLong()
                        bytes=r.bytes
                        Assert.assertEquals(expected.gainFor(r.frequency),r.appliedRxGain)
                        seen.add(r.frequency)
                        log.appendText("$n  switch=$last  ms=${android.os.SystemClock.elapsedRealtime()}  lane=${r.hopIndex}  Hz=${r.frequency}  bytes=$bytes gain=${r.appliedRxGain}\n")
                    }
                    seen.size>=2*n+1
                }
                Assert.assertEquals(expected.frequencies()+expected.frequencies()+expected.frequencies().first(),seen)
                if(n==3){
                    ui.waitUntil(3000){ui.onAllNodesWithText("● LIVE").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithText("HOP ready · Tap Start RX").assertDoesNotExist()
                    shot("HopStrip")
                    val received=Hub.status.value.bytes
                    tag("live-clear").performScrollTo().performClick()
                    tag("live-clear-confirm").performClick()
                    ui.waitUntil(3500){Hub.status.value.let{it.running && it.bytes>received}}
                    check(Hub.settings.value==expected)
                    log.appendText("Cleared live list without interrupting HOP\n")
                    tag("hop-hits").performScrollTo().performClick()
                    ui.onNodeWithText("HOP hits").assertIsDisplayed()
                    ui.onNodeWithText("Close").performClick()
                    tag("monitor-view").performScrollTo().performClick()
                    ui.onNodeWithText("Monitor view").assertIsDisplayed()
                    tag("toggle-Signal trend").performClick()
                    tag("toggle-Signal trend").performClick()
                    tag("toggle-433 MHz").performScrollTo().performClick()
                    ui.onNodeWithText("Done").performClick()
                    ui.waitUntil(6500){Hub.status.value.let{it.frequency==433000000L && it.hopReady()}}
                    ui.onNode(hasText("433 MHz") and hasAnyAncestor(hasTestTag("hop-strip"))).assertDoesNotExist()
                    log.appendText("Hidden 433 MHz still receiving\n")
                    tag("monitor-view").performScrollTo().performClick()
                    tag("toggle-433 MHz").performScrollTo().performClick()
                    ui.onNodeWithText("Done").performClick()
                    tag("receiver-feed").performScrollToNode(hasTestTag("card-Spectrum"))
                    tag("card-Spectrum").performScrollTo()
                    ui.onNodeWithText("SPECTRUM · ",substring=true,ignoreCase=true).assertExists()
                    ui.waitUntil(3000){Hub.status.value.hopReady()}
                    shot("HopChart")
                    tag("receiver-feed").performScrollToNode(hasTestTag("card-Radio"))
                }
                ui.onNodeWithText("Stop RX").performScrollTo().performClick()
                ui.waitUntil(8000){!Hub.status.value.running}
            }
            HopLog.add(Capture(protocol="Test packet",frequency=433000000))
            tag("hop-hits").performScrollTo().performClick()
            ui.onNodeWithText("Test packet").assertIsDisplayed()
            ui.onNodeWithText("Clear hits").performClick()
            ui.onNodeWithText("Clear").performClick()
            ui.onNodeWithText("No packets yet").assertIsDisplayed()
            check(HopLog.hits.value.isEmpty())
            ui.onNodeWithText("Close").performClick()
            log.appendText("Monitor-only packet fixture cleared\n")
            tag("radio-frequency").performScrollTo().performClick()
            for(value in listOf("","text","0","8000","433.9200001")){
                tag("single-mhz").performTextReplacement(value)
                tag("single-start").assertIsNotEnabled()
            }
            tag("single-mhz").performTextReplacement("433,92")
            tag("single-start").performScrollTo().performClick()
            ui.waitUntil(9000){Hub.status.value.let{it.running && it.bytes>0 && it.hopTotal==0 && it.frequency==433920000L}}
            check(!Hub.settings.value.hopping && Hub.settings.value.hopFrequencies=="101.3,433,2412")
            log.appendText("Single RX OK 433.92 MHz, HOP list preserved\n")
            ui.onNodeWithText("Stop RX").performScrollTo().performClick()
            ui.waitUntil(8000){!Hub.status.value.running}
            ui.onNodeWithText("HOP").performClick()
            ui.waitUntil(3000){Hub.settings.value.hopping}
            shot("Header")
            tag("clear-hop").performScrollTo().performClick()
            ui.onNodeWithText("Cancel").performClick()
            check(Hub.settings.value.hopping)
            tag("clear-hop").performClick()
            tag("confirm-clear-hop").performClick()
            ui.waitUntil(3000){!Hub.settings.value.hopping && Hub.settings.value.hopFrequencies.isEmpty() && Hub.settings.value.hopGains.isEmpty()}
            log.appendText("Clear HOP and cancel verified\n")
            ui.onNodeWithText("Settings").performClick()
            tag("settings-list").performScrollToNode(hasTestTag("parallel-open"))
            fill(2)
            tag("to-hop").performClick()
            tag("confirm-hop").performClick()
            tag("settings-list").performScrollToNode(hasText("101.3,433"))
            ui.onNodeWithText("101.3,433").assertIsDisplayed()
            log.appendText("Settings form OK\n")
        }finally{
            if(Hub.status.value.running) RadioService.action(ctx,"STOP")
            ui.waitUntil(10000){!Hub.status.value.running}
            Hub.configure(original)
            runBlocking{Hub.flush()}
            Assert.assertEquals(original,Hub.settings.value)
            log.appendText("Restored original configuration\n")
        }
    }
}
