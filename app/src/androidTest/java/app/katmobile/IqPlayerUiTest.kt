package app.katmobile

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class IqPlayerUiTest {
    @get:Rule val preferences=PlayerOptionsRule()
    @get:Rule val ui=createComposeRule()

    @Test fun clipCarriesOnlyOverlappingNotes() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".qa"))
        val file=File.createTempFile("notes_433920000Hz_250000sps_",".cs8",ctx.cacheDir)
        var clip:File?=null
        try {
            file.writeBytes(ByteArray(500000))
            file.saveNotes(listOf(IqNote(0,50,"Before"), IqNote(80,110,"Overlap"),
                IqNote(120,121,"Point"), IqNote(150,160,"After")))
            clip=kotlinx.coroutines.runBlocking {
                val info=AnalysisResult(file.name,file.length(),250000,433920000L,emptyMap(),samplePairs=250000L)
                saveClip(ctx,android.net.Uri.fromFile(file),info,IqSampleRange(100,150))
            }
            assertEquals(100L,clip.length())
            assertEquals(listOf(IqNote(0,10,"Overlap"),IqNote(20,21,"Point")),
                parseNotes(clip.iqMetadata()["annotations"],50))
        } finally {
            listOfNotNull(file,clip).forEach { it.delete(); File(it.path+".json").delete() }
        }
    }

    @Test fun annotateRangeEditReopenAndDelete() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".qa"))
        val file=File.createTempFile("notes_433920000Hz_250000sps_",".cs8",ctx.cacheDir)
        val visible=mutableStateOf(true)
        try {
            file.writeBytes(ByteArray(500000))
            ui.setContent { InstrumentTheme { if(visible.value) IqPlayer(file) { visible.value=false } } }
            fun tap(label:String) = ui.onNodeWithText(label).performScrollTo().performClick()
            fun waitText(label:String) = ui.waitUntil(10000) {
                ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
            }
            waitText("+ Annotation")
            ui.onNodeWithText("A  Set start").performClick()
            tap("+10 s")
            ui.onNodeWithText("B  Set end").performClick()
            tap("+ Annotation")
            ui.onNodeWithText("Title").performTextInput("Window")
            ui.onNodeWithText("Comment").performTextInput("First pass")
            tap("Review")
            ui.onNodeWithText("Save").performClick()
            waitText("Edit")
            assertEquals(IqNote(0,250000,"Window","First pass","Review"),
                parseNotes(file.iqMetadata()["annotations"],250000).single())
            ui.onNodeWithText("Done").performClick()
            ui.waitForIdle()
            ui.runOnIdle { visible.value=true }
            waitText("Window")
            tap("Window")
            tap("Edit")
            ui.onNodeWithText("Title").performTextReplacement("Updated")
            ui.onNodeWithText("Save").performClick()
            // The editable title can match before the asynchronous save has completed.
            ui.waitUntil(10000) {
                ui.onAllNodesWithText("Save").fetchSemanticsNodes().isEmpty() &&
                    ui.onAllNodes(hasText("Edit") and isEnabled()).fetchSemanticsNodes().size == 1 &&
                    ui.onAllNodesWithText("Updated").fetchSemanticsNodes().size == 1
            }
            assertEquals("Updated",parseNotes(file.iqMetadata()["annotations"],250000).single().title)
            // Wait for the Android IME to finish closing before sending another
            // physical tap. Compose can already be idle while the window resizes.
            val edit=ui.onNodeWithText("Edit")
            val automation=InstrumentationRegistry.getInstrumentation().uiAutomation
            automation.waitForIdle(400,5000)
            edit.performScrollTo()
            automation.waitForIdle(300,5000)
            edit.assertIsDisplayed().assertIsEnabled().performClick()
            waitText("Delete")
            tap("Delete")
            ui.onNodeWithText("Cancel").performClick()
            waitText("Delete")
            tap("Delete")
            ui.onNodeWithText("Confirm delete").performClick()
            ui.waitUntil(10000) { ui.onAllNodesWithText("Updated").fetchSemanticsNodes().isEmpty() }
            assertFalse(file.iqMetadata().has("annotations"))
        } finally {
            file.delete()
            File(file.path+".json").delete()
        }
    }

    @Test fun seekBookmarkReopenClip() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".qa"))
        val file=File.createTempFile("player_433920000Hz_250000sps_",".cs8",ctx.cacheDir)
        val visible=mutableStateOf(true)
        var clip:File?=null
        try {
            file.writeBytes(ByteArray(500000))
            ui.setContent { InstrumentTheme {
                if(visible.value) IqPlayer(file) { visible.value=false }
            } }
            fun tap(label:String) = ui.onNodeWithText(label).performScrollTo().performClick()
            ui.onNodeWithText("A  Set start").assertIsDisplayed().performClick()
            tap("+10 s")
            tap("+ Bookmark")
            assertEquals(listOf(250000L),readMarks(ctx,file.name))
            ui.onNodeWithText("B  Set end").assertIsDisplayed().performClick()
            tap("2×")
            tap("1× zoom")
            ui.onNodeWithText("Save IQ clip").assertIsDisplayed().performClick()
            ui.waitUntil(10000) { ui.onAllNodesWithText("Clip saved to IQ archive").fetchSemanticsNodes().isNotEmpty() }
            clip=File(ctx.getExternalFilesDir(null),"recordings").listFiles().orEmpty().firstOrNull {
                it.name.endsWith("-clip.cs8") && File(it.path+".json").let { meta -> meta.isFile && file.name in meta.readText() }
            }
            assertEquals(500000L,clip?.length())
            ui.onNodeWithText("Export clip").assertIsDisplayed().performClick()
            ui.onNodeWithText("IQ recording").assertExists()
            ui.onNodeWithText("Export").assertExists()
            ui.onAllNodesWithText("Done").onLast().performClick()
            ui.onNodeWithText("Done").performClick()
            ui.waitForIdle()
            ui.runOnIdle { visible.value=true }
            ui.onNode(hasText("00:01.000") and hasClickAction()).performScrollTo().performClick()
            tap("Remove bookmark")
            assertTrue(readMarks(ctx,file.name).isEmpty())
        } finally {
            file.delete()
            iqMarks(ctx).edit().remove(file.name).apply()
            clip?.let { it.delete(); File(it.path+".json").delete() }
        }
    }
}
