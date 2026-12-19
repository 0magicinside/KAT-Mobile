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
    @get:Rule val ui=createComposeRule()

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
