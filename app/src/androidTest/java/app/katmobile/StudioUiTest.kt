package app.katmobile

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class StudioUiTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    @org.junit.Before fun requireQaPackage(){
        val target=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.packageName
        check(target in setOf("io.karazajac.katmobile.qa","io.karazajac.katmobile.cookie.qa","io.karazajac.katmobile.review.cookie.qa")){"Studio tests require an isolated QA package"}
    }
    @Test fun repeatsKeepTheirOwnMeasurementsAndButtonIdentity(){
        val ctx=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val first=Capture(protocol="Princeton",serial="demo",button="A",recentPeakDbm=-61,pulses=listOf(Pulse(true,480),Pulse(false,1440)))
        val next=first.copy(time=first.time+410,recentPeakDbm=-54,pulses=listOf(Pulse(true,484),Pulse(false,1438)))
        SignalLibrary(ctx).use{db->
            try{
                db.record(first,first)
                db.record(first.copy(repeats=2),next)
                val rows=db.receptionPage(first.id,Long.MAX_VALUE)
                assertEquals(2,rows.size)
                val latest=db.receipt(first.id,rows.first().first)!!
                assertEquals(next.pulses,latest.pulses)
                assertEquals(410L,latest.time-rows.last().second.time)
                assertEquals(-54,latest.peakDbm)
                assertEquals(first.commandKey(),next.commandKey())
                assertNotEquals(first.commandKey(),next.copy(button="B").commandKey())
            }finally{db.writableDatabase.delete("records","collection='live' AND id=?",arrayOf(first.id))}
        }
    }
    @Test fun appearanceSurvivesRecreation(){
        compose.onNodeWithContentDescription("Display and alerts").performClick()
        compose.onNodeWithText("Look & feel").performClick()
        compose.onNodeWithTag("preview-Nightveil").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Cards").performClick()
        compose.onNodeWithText("Signal lists").performScrollTo().performClick()
        compose.onNode(hasText("Receive limit:",substring=true)).performScrollTo().performClick()
        compose.onNodeWithText("10").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10000){!Hub.loading.value}
        compose.onNodeWithContentDescription("Display and alerts").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Nightveil").assertExists()
        compose.onNodeWithText("Cards").performClick()
        compose.onNodeWithText("Signal lists").performScrollTo().performClick()
        compose.onNodeWithText("Receive limit: 10").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Look & feel").performClick()
        compose.onNodeWithTag("preview-Original").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Cards").performClick()
        compose.onNodeWithText("Signal lists").performScrollTo().performClick()
        compose.onNodeWithText("Receive limit: 10").performScrollTo().performClick()
        compose.onNodeWithText("6").performClick()
        compose.onNodeWithText("Done").performClick()
    }

    @Test fun libraryKeepsWaveformAfterEvictionAndReopen(){
        val ctx=compose.activity

        compose.waitUntil(15000){!Hub.loading.value}
        val prior=Hub.settings.value
        val p=Capture(protocol="Princeton",pulses=listOf(Pulse(true,479),Pulse(false,1450)),source="LED fixture")
        try{
            Hub.restore(Saved(prior.copy(maxCaptures=10,ignoreDuplicates=false)))
            Hub.add(p)
            repeat(16){n->Hub.add(Capture(protocol="Unknown",pulses=listOf(Pulse(true,800+n*50))))}
            assertFalse(Hub.captures.value.any{it.id==p.id})
            compose.onNodeWithContentDescription("Signals",useUnmergedTree=true).performClick()
            // The library reads its groups on Dispatchers.IO.
            compose.waitUntil(15000){compose.onAllNodesWithTag("protocol-group-Princeton").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithTag("protocol-group-Princeton").performClick()
            val row=hasTestTag("capture-row") and hasText("Princeton")
            compose.waitUntil(15000){compose.onAllNodes(row).fetchSemanticsNodes().size==1}
            compose.onNode(row).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            val details=hasTestTag("archived-record-${p.id}")
            compose.waitUntil(15000){compose.onAllNodes(details).fetchSemanticsNodes().size==1}
            // Match the exact recording's content, independently of the platform dialog root.
            val export=hasText("Export SUB") and hasClickAction() and hasAnyAncestor(details)
            compose.waitUntil(15000){compose.onAllNodes(export).fetchSemanticsNodes().isNotEmpty()}
            compose.onNode(export).performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithText("Close").performClick()
            SignalLibrary(ctx).use{store->
                val saved=store.get(p.id)!!
                assertEquals(StateFormat.rawSub(p),StateFormat.rawSub(saved))
                assertEquals(StateFormat.captureJson(p,true),StateFormat.captureJson(saved,true))
                assertTrue(store.rows("live","Princeton",null,false,100).any{it.id==p.id})
            }
        }finally{Hub.restore(Saved(prior))}
    }
    @Test fun liveRepeatReturnsToTopWithoutStoppingRx(){
        compose.waitUntil(15000){!Hub.loading.value}
        val prior=Hub.settings.value
        val first=Capture(protocol="Princeton",source="LED fixture",pulses=listOf(Pulse(true,480),Pulse(false,1450)))
        try{
            compose.runOnIdle{
                Hub.restore(Saved(prior));Hub.status.value=RadioStatus(running=true)
                Hub.add(first);Hub.add(Capture(protocol="Other fixture",time=first.time+300,pulses=listOf(Pulse(true,150))))
            }
            compose.onNodeWithTag("receiver-feed").performScrollToNode(hasTestTag("protocol-group-Princeton"))
            compose.runOnIdle{Hub.add(first.copy(id="repeat-fixture",time=first.time+450))}
            compose.waitUntil(5000){compose.onAllNodes(hasText("×2") and hasAnyAncestor(hasTestTag("protocol-group-Princeton")),useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
            assertTrue(Hub.status.value.running)
            assertEquals("Princeton",Hub.library!!.rows("live","",null,true,1).single().protocol)
            compose.onNodeWithContentDescription("Signals",useUnmergedTree=true).performClick()
            compose.waitUntil(15000){compose.onAllNodesWithTag("protocol-group-Princeton").fetchSemanticsNodes().isNotEmpty()}
            compose.waitUntil(15000){compose.onAllNodesWithText("1 capture · ×2",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
        }finally{compose.runOnIdle{Hub.status.value=RadioStatus();Hub.restore(Saved(prior))}}
    }
    @Test fun signalsLayoutIsIndependentAndPersists(){
        compose.onNodeWithContentDescription("Display and alerts").performClick()
        compose.onNodeWithText("Cards").performClick()
        compose.onNodeWithText("Signal lists").performScrollTo().performClick()
        for(layout in listOf("Two columns","Compact list","Stacked cards")){
            compose.onNode(hasText("Signals layout:",substring=true)).performScrollTo().performClick()
            compose.onNode(hasText(layout) and hasAnyAncestor(isPopup())).performClick()
        }
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10000){!Hub.loading.value}
        compose.onNodeWithContentDescription("Display and alerts").performClick()
        compose.onNodeWithText("Cards").performClick()
        compose.onNodeWithText("Signal lists").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Signals layout: Stacked cards").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Receive layout: Auto").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Signals layout: Stacked cards").performScrollTo().performClick()
        compose.onNode(hasText("Follow Receive") and hasAnyAncestor(isPopup())).performClick()
        compose.onNodeWithText("Done").performClick()
    }
    @Test fun landscapeCompareKeepsBothModesReachable() {
        val orientation=compose.activity.requestedOrientation
        try {
            compose.runOnIdle {
                compose.activity.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            compose.waitUntil(15000) {
                compose.activity.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE
            }
            compareKnown(true)
        } finally {
            compose.runOnIdle { compose.activity.requestedOrientation=orientation }
        }
    }

    @Test fun compareSelectedKnownRecordings() = compareKnown(false)

    private fun compareKnown(mixed: Boolean) {
        compose.waitUntil(15000){!Hub.loading.value}
        val prior=Hub.settings.value
        try{
            compose.runOnIdle{
                Hub.restore(Saved(prior.copy(ignoreDuplicates=false)))
                Hub.add(Capture(protocol="Princeton",rxMode=if(mixed) "AUTO" else null,pulses=listOf(Pulse(true,400),Pulse(false,1200))))
                Hub.add(Capture(protocol="Princeton",rxMode=if(mixed) "AM" else null,pulses=listOf(Pulse(true,300),Pulse(false,900))))
                Hub.add(Capture(protocol="Unknown",pulses=listOf(Pulse(true,800))))
            }
            compose.onNodeWithContentDescription("Signals",useUnmergedTree=true).performClick()
            compose.onNodeWithText("Known").performScrollTo().performClick()
            compose.onNodeWithText("Compare").performScrollTo().performClick()
            compose.waitUntil(15000){compose.onAllNodesWithTag("capture-row").fetchSemanticsNodes().size==2}
            compose.onAllNodesWithTag("capture-row")[0].assertIsDisplayed().performClick()
            compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasTestTag("capture-row"))).performScrollToIndex(1)
            compose.onAllNodesWithTag("capture-row").onLast().assertIsDisplayed().performClick()
            compose.onNodeWithText("Compare recordings").assertExists()
            compose.waitUntil(15000){compose.onAllNodesWithText("Shared axis",substring=true).fetchSemanticsNodes().size==1}
            if (mixed) {
                for (mode in listOf("AUTO","AM")) {
                    compose.onNodeWithText("Princeton   /   "+pathLabel(mode,"AM"),substring=true)
                        .performScrollTo().assertIsDisplayed()
                }
                compose.onNodeWithText("Shared axis",substring=true).performScrollTo().assertIsDisplayed()
            }
        }finally{compose.runOnIdle{Hub.restore(Saved(prior))}}
    }
    @Test fun archiveConfirmAndClearLog(){
        val ctx=compose.activity

        val dir=File(ctx.getExternalFilesDir(null),"recordings").apply{mkdirs()}
        val file=File.createTempFile("archive-confirm-", ".cs8",dir)
        val side=File(file.path+".json").apply{writeText("{}")}
        try{
            compose.onNodeWithContentDescription("Archive",useUnmergedTree=true).performClick()
            val archive = compose.onNode(hasScrollToIndexAction())
            val item = hasTestTag("archive-file-"+file.name)
            val delete = hasText("Delete") and hasAnyAncestor(item)
            archive.performScrollToNode(item)
            compose.onNode(delete).performScrollTo().performClick()
            compose.onNodeWithText("No").performClick()
            assertTrue(file.exists()&&side.exists())
            Hub.log("USB test entry")
            archive.performScrollToNode(hasText("Clear log"))
            compose.onNodeWithText("Clear log").performScrollTo().performClick()
            assertTrue(Hub.logs.value.isEmpty()&&file.exists())
            archive.performScrollToNode(item)
            compose.onNode(delete).performScrollTo().performClick()
            compose.onNodeWithText("Yes, delete").performClick()
            assertFalse(file.exists()||side.exists())
        }finally{file.delete();side.delete()}
    }
    @Test fun settingsCatalogAndResetConfirmation(){
        compose.onNodeWithContentDescription("Settings",useUnmergedTree=true).performClick()
        val list=compose.onNodeWithTag("settings-list")
        list.performScrollToNode(hasText("View supported protocols"))
        compose.onNodeWithText("View supported protocols").performClick()
        compose.onNodeWithText("Search protocols").performTextInput("Princeton")
        compose.onNode(hasText("Princeton",ignoreCase=true) and !hasSetTextAction()).assertExists()
        compose.onNodeWithText("Close").performClick()
        list.performScrollToNode(hasText("Restore defaults"))
        compose.onNodeWithText("Restore defaults").performClick()
        compose.onNodeWithText("Restore default settings?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
    }
    @Test fun archiveShowsCompletedAnalysisAfterReopening(){
        val context=compose.activity

        val dir=File(context.getExternalFilesDir(null),"recordings").apply{mkdirs()}
        val file=File(dir,"kat_433920000Hz_2000000sps_studio_test.cs8")
        val uri=Uri.fromFile(file)
        try{
            file.writeBytes(ByteArray(8192))
            compose.onNodeWithContentDescription("Archive",useUnmergedTree=true).performClick()
            compose.onNode(hasText("Analyze") and hasAnyAncestor(hasTestTag("archive-file-"+file.name))).performClick()
            compose.waitUntil(10000){AnalysisHistory.read(context,uri)!=null}
            compose.waitUntil(10000){compose.onAllNodesWithText("View analysis").fetchSemanticsNodes().isNotEmpty()}
            compose.onNode(hasText("View analysis") and hasAnyAncestor(hasTestTag("archive-file-"+file.name))).performClick()
            compose.onNodeWithText("No signals detected in this recording.").assertExists()
            compose.onNodeWithText("Close").performClick()
            compose.waitForIdle()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10000){!Hub.loading.value}
            compose.onNodeWithContentDescription("Archive",useUnmergedTree=true).performClick()
            compose.waitUntil(10000){compose.onAllNodesWithText("View analysis").fetchSemanticsNodes().isNotEmpty()}
            compose.onNode(hasText("View analysis") and hasAnyAncestor(hasTestTag("archive-file-"+file.name))).assertExists()
            assertEquals(8192L,AnalysisHistory.read(context,uri)!!.bytes)
        }finally{file.delete();AnalysisHistory.remove(context,uri)}
    }
}
