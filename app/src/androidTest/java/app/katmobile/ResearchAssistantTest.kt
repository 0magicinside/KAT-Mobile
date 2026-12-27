package app.katmobile

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ResearchAssistantTest {
    @get:Rule val ui=createComposeRule()
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext.also {
        check(it.packageName.endsWith(".qa"))
    }
    private fun recording()=File.createTempFile("doctor_433920000Hz_2000000sps_rx433920000Hz_",".cs8",ctx.cacheDir)
        .apply { writeBytes(ByteArray(500000){(it%64).toByte()}) }

    @Test fun exportPrivacyAndPdf() {
        val f=recording()
        val root=java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(),"research-test").toFile()
        val side=File(f.path+".json")
        try {
            side.writeText("""{"modulation":"AUTO","secret":"NEVER_EXPORT","annotations":[{"core:sample_start":7,"core:label":"PRIVATE_COMMENT"}]}""")
            val item=ResearchCase(inspectIq(f,true),f)
            for (extra in listOf(false,true)) {
                val d=ResearchDraft(raw=extra,notes=extra,radio=extra,diagnostics=extra,versions=extra,actual="Comment ".repeat(120))
                val out=runBlocking { item.save(root,d){} }
                ZipFile(out).use { zip ->
                    assertEquals(item.included(d).toSet(),zip.entries().asSequence().map { it.name }.toSet())
                    val body=zip.entries().asSequence().filter { it.name.endsWith(".json") }.joinToString { zip.getInputStream(it).reader().readText() }
                    assertFalse(body.contains("NEVER_EXPORT"))
                    assertFalse(body.contains(f.name))
                    assertEquals(extra,body.contains("PRIVATE_COMMENT"))
                    assertEquals(extra,body.contains("AUTO"))
                    if(extra) assertArrayEquals(f.readBytes(),zip.getInputStream(zip.getEntry("recordings/recording.cs8")).readBytes())
                    val pdf=File(root,"check.pdf")
                    pdf.writeBytes(zip.getInputStream(zip.getEntry("report.pdf")).readBytes())
                    PdfRenderer(ParcelFileDescriptor.open(pdf,ParcelFileDescriptor.MODE_READ_ONLY)).use { assertTrue(it.pageCount>=1) }
                }
            }
            f.appendBytes(byteArrayOf(0,0))
            assertTrue(runCatching { runBlocking { item.save(root,ResearchDraft(raw=true)){} } }.isFailure)
            assertFalse(root.listFiles().orEmpty().any { it.extension=="part" })
        } finally { f.delete();side.delete();root.deleteRecursively() }
    }

    private fun waitFor(label: String) =
        ui.waitUntil(10000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }

    private fun click(label: String) {
        waitFor(label)
        ui.onNodeWithText(label).performScrollTo().performClick()
    }

    @Test fun cancelLargeScanAndRestart() {
        val f=recording()
        try {
            java.io.RandomAccessFile(f,"rw").use { it.setLength(512L*1024*1024) }
            ui.setContent { InstrumentTheme { ResearchDialog(file=f,close={}) } }
            click("Deep scan")
            click("Cancel")
            click("Quick scan")
            click("Create research package")
            assertEquals(512L*1024*1024,f.length())
        } finally { f.delete() }
    }

    @Test fun nativeStatisticsMatchReference() {
        assertTrue(RecordingStats.ready)
        for (ext in listOf("cs8","cu8","c16","cf32")) {
            val f=File.createTempFile("compare",".$ext",ctx.cacheDir)
            try {
                f.writeBytes(kotlin.random.Random(34).nextBytes(32768))
                assertEquals(ext,inspectIq(f,true,native=false),inspectIq(f,true))
            } finally { f.delete() }
        }
    }

    @Test fun largeScanBenchmark() {
        val f=recording()
        try {
            val block=f.readBytes()
            f.outputStream().buffered().use { out -> repeat(256) { out.write(block) } }
            var previous=0f
            val start=android.os.SystemClock.elapsedRealtime()
            val report=inspectIq(f,true) { p -> assertTrue(p>=previous && p<=1f); previous=p }
            val elapsed=android.os.SystemClock.elapsedRealtime()-start
            android.util.Log.i("RecordingDoctorTest","128000000 bytes checked in $elapsed ms")
            assertEquals(1f,previous,0f)
            assertTrue(report.summary().contains("64000000 / 64000000"))
            assertEquals(32,report.profile.size)
        } finally { f.delete() }
    }

    @Test fun localManagerAndDraft() {
        val f=recording()
        val root=java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(),"manager-test").toFile()
        try {
            val item=ResearchCase(inspectIq(f,true),f)
            val out=runBlocking { item.save(root,ResearchDraft(actual="PRIVATE_NOTE")){} }
            var attached=""
            ui.setContent { InstrumentTheme { PackageLibrary(root,out) { attached=it } } }
            click("Add checks to draft")
            ui.runOnIdle {
                assertTrue(attached.contains("Deep scan"))
                assertFalse(attached.contains("PRIVATE_NOTE"))
            }
            click("Rename")
            ui.onNode(hasSetTextAction()).performTextReplacement("KAT-rename")
            ui.onNodeWithText("Save").performClick()
            ui.waitForIdle()
            assertTrue(File(root,"KAT-rename.zip").isFile)
            ui.onNodeWithTag("research-library").performScrollToIndex(0)
            click("Clear all packages")
            ui.onNodeWithText("Cancel").performClick()
            assertTrue(File(root,"KAT-rename.zip").isFile)
            ui.onNodeWithTag("research-library").performScrollToIndex(0)
            click("Clear all packages")
            ui.onAllNodesWithText("Delete").onLast().performClick()
            ui.waitForIdle()
            assertTrue(root.listFiles().orEmpty().isEmpty())
            assertTrue(f.exists())
        } finally { f.delete(); root.deleteRecursively() }
    }

    @Test fun allResearchThemes() {
        val prefs=ctx.getSharedPreferences("instrument",0)
        val saved=prefs.getString("appearance",null)
        val f=recording()
        lateinit var applyTheme: (Appearance)->Unit
        try {
            ui.setContent { InstrumentTheme {
                applyTheme=LocalUpdate.current
                ResearchDialog(file=f,close={})
            } }
            click("Quick scan")
            waitFor("Create research package") // comes once the scan, in the background, is done
            for (name in listOf("Original","Classic","Nightveil","Custom")+studioThemes.map { it.name }) {
                ui.runOnIdle { applyTheme(Appearance(theme=name)) }
                ui.onNodeWithText("Create research package").performScrollTo().assertIsDisplayed()
                ui.onNode(hasText("Quick scan") and hasClickAction()).performScrollTo().assertIsDisplayed()
            }
        } finally {
            prefs.edit().putString("appearance",saved).apply()
            f.delete()
        }
    }

    @Test fun cancelPackageLeavesNoPartialFiles() {
        val f=recording()
        val root=java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(),"package-test").toFile()
        try {
            val item=ResearchCase(inspectIq(f,true),f)
            assertThrows(kotlinx.coroutines.CancellationException::class.java) {
                runBlocking { item.save(root,ResearchDraft(raw=true)) { throw kotlinx.coroutines.CancellationException() } }
            }
            assertTrue(root.listFiles().orEmpty().isEmpty())
            assertEquals(500000L,f.length())
        } finally { f.delete(); root.deleteRecursively() }
    }

    @Test fun signalTimingAndExportControls() {
        val c=Capture(modulation="AM",repeats=5,offsetHz=2500.0,
            pulses=listOf(Pulse(true,300),Pulse(false,800),Pulse(true,500)))
        val result=inspectSignal(c)
        assertEquals(.5f,requireNotNull(result.highShare),.001f)
        assertEquals("433922500",result.receiver["Estimated (Hz)"])
        assertTrue(result.summary().contains("1600 µs"))
        assertTrue(result.summary().contains("Receptions · 5"))
        assertNull(inspectSignal(Capture()).highShare)
        for (name in listOf("Nexus / TFA TH","Rubicson / Solight TE44")) {
            assertTrue(inspectSignal(Capture(protocol=name)).summary().contains(name))
        }
        assertEquals("Warning",inspectSignal(Capture(pulses=listOf(Pulse(false,0)))).result)
        ui.setContent { InstrumentTheme { ResearchDialog(capture=c,close={}) } }
        ui.onNodeWithTag("research-back").assertIsDisplayed()
        ui.onNodeWithText("High 50.0%".replace(".",java.text.DecimalFormatSymbols.getInstance().decimalSeparator.toString())).performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag("studio-share").performScrollTo().assertIsDisplayed()
        val share=ui.onNodeWithTag("studio-share").fetchSemanticsNode().boundsInWindow
        val export=ui.onNodeWithTag("studio-export").assertIsDisplayed().fetchSemanticsNode().boundsInWindow
        assertFalse(export.overlaps(share))
        ui.onNodeWithTag("research-back").assertIsDisplayed()
    }

    @Test fun signalPrivacy() {
        val c=Capture(modulation="AM",rxGain=HackRfGainSnapshot(32,24,false),
            serial="PRIVATE",metadata="PRIVATE",location=CaptureLocation(12.231,17.251))
        val result=inspectSignal(c)
        assertEquals("Unknown",result.receiver["RX mode"])
        assertEquals("AM",result.receiver["Modulation"])
        assertFalse(result.toString().contains("PRIVATE"))
        assertFalse(result.toString().contains("12.231"))
        ui.setContent { InstrumentTheme { ResearchDialog(capture=c,close={}) } }
        click("Create research package")
        click("Preview package")
        ui.onNodeWithText("Create ZIP").performScrollTo().assertIsDisplayed()
    }
    @Test fun scanAndPreview() {
        val f=recording()
        try {
            ui.setContent { InstrumentTheme { ResearchDialog(file=f,close={}) } }
            click("Quick scan")
            click("Create research package")
            click("Preview package")
            ui.onNodeWithText("Create ZIP").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Back").performClick()
            ui.onNodeWithText("Back").performClick()
            click("Deep scan")
            click("Create research package")
        } finally { f.delete() }
    }

    // A process that died mid-build leaves a building-*.part nothing lists; the next save removes it.
    @Test fun saveRemovesPartsLeftByADeadProcess() {
        val root=java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(),"stale-test").toFile()
        try {
            val stale=File(root,"building-123.part").apply { writeBytes(ByteArray(4096)) }
            val item=ResearchCase(inspectSignal(Capture(modulation="AM",pulses=listOf(Pulse(true,300),Pulse(false,800)))))
            val out=runBlocking(kotlinx.coroutines.Dispatchers.IO) { item.save(root,ResearchDraft()) {} }
            assertFalse(stale.exists())
            assertEquals(listOf(out.name),root.list().orEmpty().toList())
            ZipFile(out).use { assertNotNull(it.getEntry("report.pdf")) }
        } finally { root.deleteRecursively() }
    }

    // Dark mode, split screen or the process ending behind a file picker recreates the dialog.
    @Test fun draftSurvivesRecreation() {
        val c=Capture(modulation="AM",pulses=listOf(Pulse(true,300),Pulse(false,800)))
        val restore=androidx.compose.ui.test.junit4.StateRestorationTester(ui)
        restore.setContent { InstrumentTheme { ResearchDialog(capture=c,close={}) } }
        click("Create research package")
        ui.onNodeWithText("KAT investigation").performTextReplacement("Gate opener")
        restore.emulateSavedInstanceStateRestore()
        ui.onNodeWithText("Gate opener").assertIsDisplayed()
        ui.onNodeWithText("Preview package").assertIsDisplayed()
    }
}
