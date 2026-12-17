package app.katmobile

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PlayerOptionsRule : org.junit.rules.ExternalResource() {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var previous:PlayerOptions

    override fun before() {
        check(context.packageName.endsWith(".qa"))
        previous=context.readPlayerOptions()
        context.storePlayerOptions(PlayerOptions())
    }

    override fun after() { context.storePlayerOptions(previous) }
}

class IqStudioUiTest {
    @get:Rule val preferences=PlayerOptionsRule()
    @get:Rule val ui=createComposeRule()
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext.also {
        check(it.packageName.endsWith(".qa"))
    }

    private fun recording()=File.createTempFile("studio_100000000Hz_250000sps_",".cs8",ctx.cacheDir)
        .apply { writeBytes(kotlin.random.Random(71).nextBytes(1000000)) }

    private fun waitFor(label:String) = ui.waitUntil(15000) {
        ui.onAllNodesWithText(label,substring=true).fetchSemanticsNodes().isNotEmpty()
    }
    private fun click(label:String) {
        waitFor(label)
        ui.onNodeWithText(label).performClick()
    }
    private fun menu(label:String) {
        click("Studio ▾")
        click(label)
    }

    @Test fun snapshotsImportCompareAndPdf() {
        val file=recording()
        val dir=java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(),"gallery").toFile()
        val store=ShotStore(dir)
        try {
            val spec=IqSpec(250000,100000000L,100000000L)
            val source=IqPreview(file,IqFormat.CS8,spec.rate)
            val colors=IntArray(256) { android.graphics.Color.rgb(it,it,it) }
            runBlocking {
                for(type in listOf("Spectrum","Waterfall","Persistence","Spectrum"))
                    captureShot(store,file,source,spec,if(store.list().isEmpty()) 0 else 249999,1,type,colors,DensitySettings())
            }
            val spectra=store.list().filter {it.type=="Spectrum"}
            assertEquals(2,spectra.size)
            for(mode in listOf("Overlay","Split","Difference")) {
                assertEquals(1200,spectrumChart(spectra[0],spectra[1],mode).width)
            }
            store.importPng(ctx,Uri.fromFile(store.image(spectra.first())))
            assertTrue(runCatching { store.importPng(ctx,Uri.fromFile(file)) }.isFailure)
            assertEquals(5,store.list().size)
            val imported=store.list().single {it.type=="PNG"}
            assertNull(imported.original(ctx))
            assertFalse(imported.compatible(spectra[0]))
            store.update(imported.copy(favorite=true,title="Updated"))
            assertEquals("Updated",store.list().single {it.favorite}.title)
            val report=File(dir,"report.pdf")
            runBlocking {
                makeReport(ctx,file,source,spec,100,1,colors,List(24) {IqNote(it.toLong(),it+1L,"Label","Test comment")},
                    "Čć Žž",emptyList(),report)
            }
            val count=renderReport(report,0).first
            assertTrue(count>=2)
            assertEquals(1190,renderReport(report,count-1).second.width)
            store.list().forEach { shot ->
                assertNotNull(BitmapFactory.decodeFile(store.image(shot).path))
                store.delete(shot)
            }
            assertTrue(store.list().isEmpty())
            assertTrue(file.exists())
        } finally {file.delete();dir.deleteRecursively()}
    }

    @Test fun galleryComparesOnlySelectedSpectraAndConfirmsDeletion() {
        val store=ctx.shotStore()
        val prefix="qa-"+java.util.UUID.randomUUID().toString().take(10)
        val a=StudioShot(title=prefix+" A",type="Spectrum",rate=250000,center=100000000L,trace=List(256){-50f})
        val b=a.copy(id=java.util.UUID.randomUUID().toString(),title=prefix+" B",trace=List(256){-40f})
        try {
            for(s in listOf(a,b)) store.save(s,spectrumChart(s))
            ui.setContent { InstrumentTheme { ShotGallery({}) { _,_ -> error("No original") } } }
            ui.onNodeWithText("Search snapshots").performTextInput(prefix)
            waitFor(a.title)
            for(s in listOf(a,b)) ui.onNodeWithContentDescription("Select "+s.title).performClick()
            click("Compare")
            click("Split")
            click("Difference")
            click("Swap A/B")
            waitFor("A   "+b.title)
            click("Back")
            click("Delete (2)")
            click("Cancel")
            assertTrue(store.image(a).exists())
            click("Delete (2)")
            click("Delete")
            ui.waitUntil(5000) { !store.image(a).exists() && !store.image(b).exists() }
            ui.waitForIdle()
        } finally { store.delete(a);store.delete(b) }
    }

    @Test fun preferencesHelpAndSafeReset() {
        val f=recording()
        val show=androidx.compose.runtime.mutableStateOf(true)
        val note=IqNote(10,5000,"Preserve me")
        try {
            f.saveNotes(listOf(note))
            writeMarks(ctx,f.name,listOf(10L))
            ui.setContent { InstrumentTheme { if(show.value) IqPlayer(f) { show.value=false } } }
            fun reopen() {
                click("Done")
                ui.waitForIdle()
                ui.runOnIdle {show.value=true}
                waitFor("Studio ▾")
            }
            menu("Quick help")
            waitFor("Inspect a recording")
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Player settings"))
            click("Back")
            fun tap(text:String)=ui.onNodeWithText(text).performScrollTo().performClick()
            tap("2×")
            tap("1× zoom")
            click("Persistence")
            tap("10 s")
            tap("Peak hold")
            tap("Freeze")
            val expected=PlayerOptions(2f,2,10,true)
            assertEquals(expected,ctx.readPlayerOptions())
            reopen()
            ui.onNodeWithText("2× zoom").assertExists()
            click("Persistence")
            ui.onNodeWithText("10 s").assertIsSelected()
            ui.onNodeWithText("Peak hold").assertIsSelected()
            ui.onNodeWithText("Freeze").assertExists()
            menu("Player settings")
            click("Reset player settings")
            click("Cancel")
            assertEquals(expected,ctx.readPlayerOptions())
            click("Reset player settings")
            click("Reset")
            assertEquals(PlayerOptions(),ctx.readPlayerOptions())
            assertEquals(listOf(note),parseNotes(f.iqMetadata()["annotations"],500000))
            assertEquals(listOf(10L),readMarks(ctx,f.name))
            click("Remember player settings")
            click("Back")
            tap("1× zoom")
            tap("4×")
            assertEquals(PlayerOptions(remember=false),ctx.readPlayerOptions())
            reopen()
            ui.onNodeWithText("1× zoom").assertExists()
        } finally {
            f.delete()
            File(f.path+".json").delete()
            iqMarks(ctx).edit().remove(f.name).remove("position:"+f.name).apply()
        }
    }

    @Test fun loopLockAndPreview() {
        val f=recording()
        try {
            ui.setContent { InstrumentTheme { IqPlayer(f) {} } }
            menu("A/B range")
            ui.onNodeWithText("B (seconds)").performTextReplacement("3")
            ui.onNodeWithText("Loop").assertIsNotEnabled()
            ui.onNodeWithText("B (seconds)").performTextReplacement("0,25")
            click("Loop")
            waitFor("Loop · ")
            ui.waitUntil(5000) {ui.onAllNodesWithText("Loop · 0").fetchSemanticsNodes().isEmpty()}
            ui.onNodeWithText("Pause").performScrollTo().performClick()
            click("Clear")
            menu("Fullscreen")
            click("Lock")
            ui.onNodeWithText("Exit full").assertDoesNotExist()
            click("Unlock")
            click("Exit full")
            menu("Create report")
            click("Preview PDF")
            waitFor("Page 1")
            click("Next")
            waitFor("Page 2")
            click("Previous")
            waitFor("Page 1")
            click("Back")
            click("Back")
            ui.onNodeWithText("Studio ▾").assertExists()
        } finally { f.delete();iqMarks(ctx).edit().remove("position:"+f.name).apply() }
    }
}
