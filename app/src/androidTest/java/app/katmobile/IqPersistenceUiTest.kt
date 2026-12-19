package app.katmobile

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class IqPersistenceUiTest {
    @get:Rule val preferences=PlayerOptionsRule()
    @get:Rule val ui=createComposeRule()

    @Test fun paletteAndPng() {
        val d = IqDensity(0,249999)
        d.add(List(256) { -50f })
        d.add(List(256) { if(it==10) -5f else -50f })
        val colors=IntArray(256) { android.graphics.Color.rgb(it,0,0) }
        val image=d.image(colors,null)
        assertEquals(colors.last(),image.getPixel(11,56))
        assertNotEquals(colors.last(),image.getPixel(10,56))
        assertEquals(-1,d.image(colors,-1).getPixel(10,11))
        val png=densityPng(image,IqSpec(250000,433920000L,433920000L),d,false)
        val out=ByteArrayOutputStream()
        assertTrue(png.compress(Bitmap.CompressFormat.PNG,100,out))
        val read=android.graphics.BitmapFactory.decodeByteArray(out.toByteArray(),0,out.size())
        assertEquals(1152,read.width)
        assertEquals(600,read.height)
    }

    @Test fun toggleWindowPeakFreezeAndReset() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".qa"))
        val file=File.createTempFile("density_433920000Hz_250000sps_",".cs8",ctx.cacheDir)
        try {
            file.writeBytes(kotlin.random.Random(42).nextBytes(1000000))
            ui.setContent { InstrumentTheme { IqPlayer(file) {} } }
            fun tap(label:String) = ui.onNodeWithText(label).performScrollTo().performClick()
            ui.onNodeWithText("Persistence").performClick()
            tap("+10 s")
            fun waitFor(label:String) = ui.waitUntil(10000) {
                ui.onAllNodesWithText(label,substring=true).fetchSemanticsNodes().isNotEmpty()
            }
            waitFor("64 FFTs")
            tap("1 s")
            tap("10 s")
            tap("4 s")
            tap("Peak hold")
            ui.onNodeWithText("Peak hold").assertIsSelected()
            tap("Freeze")
            tap("−10 s")
            waitFor("Frozen")
            ui.onNodeWithText("64 FFTs").assertExists()
            tap("Resume")
            waitFor("1 FFT")
            tap("Reset")
            ui.onNodeWithText("Waterfall").performClick()
            ui.onNodeWithText("Freeze").assertDoesNotExist()
            tap("+ Annotation")
            ui.onNodeWithText("Title").performTextInput("Start")
            ui.onNodeWithText("Save").performClick()
            ui.waitUntil(10000) { ui.onAllNodesWithText("Start").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(IqNote(0,1,"Start"),parseNotes(file.iqMetadata()["annotations"],500000).single())
            ui.onNodeWithText("Persistence").performClick()
            tap("Start")
            ui.onNodeWithText("Waterfall").performClick()
            ui.onNodeWithText("Start").assertExists()
        } finally { file.delete(); File(file.path+".json").delete() }
    }
}
