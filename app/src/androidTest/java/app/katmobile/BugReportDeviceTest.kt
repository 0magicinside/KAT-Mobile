package app.katmobile

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BugReportDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun issueAndShareUseExactPreview() {
        val text = "Проба #1 & + ?\nsecond line"
        val issue = issueDraft(text)
        assertEquals("https", issue.scheme)
        assertEquals("github.com", issue.host)
        assertEquals("/KaraZajac/KAT-Mobile/issues/new", issue.path)
        assertEquals(text, issue.getQueryParameter("body"))
        val chooser = shareDraft(text)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals(text, send.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test fun previewOptOutAndActions() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        check(ctx.packageName.endsWith(".qa"))
        compose.waitUntil(15000) { compose.onAllNodesWithContentDescription("About",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("About",useUnmergedTree=true).performClick()
        compose.onNodeWithText("Report a bug").performClick()
        compose.onNodeWithTag("bug-description").performTextInput("UI test #1")
        fun preview() = compose.onNodeWithTag("bug-preview").fetchSemanticsNode()
            .config[SemanticsProperties.Text].single().text
        assertTrue(preview().contains("USB radios:"))
        if (InstrumentationRegistry.getArguments().getString("expectFlipper") == "yes") {
            assertTrue(preview().contains("USB radios: Flipper Zero"))
        }
        val full = preview()
        assertTrue(full.contains(android.os.Build.MODEL))
        assertTrue(full.contains("Android: " + android.os.Build.VERSION.RELEASE))
        val fullFile = File(ctx.cacheDir, "full-bug-report.txt")
        try {
            saveDraft(ctx, Uri.fromFile(fullFile), full)
            assertEquals(full, fullFile.readText())
        } finally { fullFile.delete() }
        compose.onNode(isToggleable() and hasAnySibling(hasText("Include diagnostics"))).performScrollTo().performClick()
        val report = preview()
        assertEquals(reportText("UI test #1",""),report)
        val file = File(ctx.cacheDir,"test-bug-report.txt")
        val documents = IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType("text/plain")
        }
        fun intercept(label: String, filter: IntentFilter, result: Intent? = null) {
            val monitor = inst.addMonitor(filter, Instrumentation.ActivityResult(
                if (result == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, result), true)
            try {
                compose.onNodeWithText(label).performScrollTo().performClick()
                compose.waitUntil(5000) { monitor.hits == 1 }
            } finally { inst.removeMonitor(monitor) }
        }
        intercept("GitHub issue", IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("https") })
        intercept("Share · Discord & more", IntentFilter(Intent.ACTION_CHOOSER))
        try {
            intercept("Save TXT", documents)
            compose.waitForIdle()
            assertEquals(report, preview())
            intercept("Save TXT", documents, Intent().setData(Uri.fromFile(file)))
            compose.waitUntil(5000) { file.exists() && file.readText() == report }
        } finally { file.delete() }
        compose.onNodeWithText("Copy").performScrollTo().performClick()
        compose.runOnIdle {
            val clip = requireNotNull(ctx.getSystemService(ClipboardManager::class.java)).primaryClip
            assertEquals(report, clip?.getItemAt(0)?.text.toString())
        }
        val longText = "Тест ".repeat(150)
        compose.onNodeWithTag("bug-description").performScrollTo().performTextReplacement(longText)
        assertEquals(reportText(longText,""),preview())
        compose.onNodeWithText("GitHub issue").assertDoesNotExist()
        intercept("Open blank issue", IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("https") })
    }
}
