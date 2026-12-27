package app.katmobile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Process
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Only emit fixed categories. Log lines can contain serials, filenames and arbitrary remote text.
internal fun reportErrors(lines: List<String>): String {
    val categories = listOf("USB permission was not granted", "Flipper Zero radio check failed",
        "RX stopped:", "TX failed:", "KAT DSP finalization:", "Export failed:", "Import failed:",
        "Signal not saved to library:", "Bluetooth disconnected", "Flipper reception stopped") +
        UpdateTrouble.entries.map { it.event }
    val stamp = Regex("""^\d\d:\d\d:\d\d """)
    return lines.mapNotNull { line ->
        val text = line.replaceFirst(stamp, "")
        categories.firstOrNull { text.startsWith(it) }?.removeSuffix(":")
    }.takeLast(5).joinToString(" → ").ifEmpty { "None recognized" }
}

internal object ReportSnapshot {
    @Volatile var lastRemote: String? = null

    fun diagnostics(context: Context, look: Appearance): String = buildString {
        val state = Hub.status.value
        val usb = runCatching {
            val manager = requireNotNull(context.getSystemService(UsbManager::class.java))
            SdrDevices.devices(manager).mapNotNull { SdrDevices.kindOf(it)?.label }
                .joinToString().ifEmpty { "None detected" }
        }.getOrDefault("Unavailable")
        val bluetooth = when {
            PocketBle.ready.value -> "Ready"
            PocketBle.active.value && state.running && state.radioKind == RadioKind.FLIPPER -> "Active"
            PocketBle.active.value -> "Connecting"
            else -> "Inactive"
        }
        appendLine("Phone: " + Build.MANUFACTURER + " " + Build.MODEL)
        appendLine("Android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT +
            (if (Process.is64Bit()) ")" else ", 32-bit)"))
        appendLine("USB radios: " + usb)
        appendLine("Flipper Bluetooth: " + bluetooth)
        appendLine("Pocket Remote (last check this session): " + (lastRemote ?: "Not checked"))
        appendLine("Receiver: " + if (state.running) state.radioKind?.label ?: "Active" else "Idle")
        appendLine("Background RX: " + look.backgroundRx + " | Group signals: " + look.groups)
        appendLine("Alerts: sound=" + look.sound + ", vibration=" + look.vibration + ", muted=" + look.muted)
        append("Recent events: " + reportErrors(Hub.logs.value + Hub.notice.value))
    }
}

internal fun reportText(description: String, diagnostics: String): String = buildString {
    appendLine(description.trim().ifBlank { "Describe what happened and what you expected." })
    appendLine()
    append("KAT Mobile " + BuildConfig.VERSION_NAME + (if (BuildConfig.DEBUG) " (QA)" else "") +
        " · kat-core " + BuildConfig.KAT_CORE)
    if (diagnostics.isNotEmpty()) append("\n" + diagnostics)
}

internal fun issueDraft(text: String): Uri =
    "https://github.com/KaraZajac/KAT-Mobile/issues/new".toUri().buildUpon()
        .appendQueryParameter("title", "[Bug] KAT Mobile " + BuildConfig.VERSION_NAME + " – ")
        .appendQueryParameter("body", text).build()

internal fun shareDraft(text: String): Intent =
    Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }, "Share report")

internal fun saveDraft(context: Context, uri: Uri, text: String) {
    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(text) }
}

@Composable
internal fun BugReportDialog(close: () -> Unit) {
    val context = LocalContext.current
    val look = LocalLook.current
    val scope = rememberCoroutineScope()
    var description by rememberSaveable { mutableStateOf("") }
    var details by rememberSaveable { mutableStateOf(true) }
    val diagnostics = rememberSaveable { ReportSnapshot.diagnostics(context, look) }
    var picking by remember { mutableStateOf(false) }
    var checks by rememberSaveable { mutableStateOf("") }
    if (picking) ResearchDialog(attach={ checks=it; picking=false },close={picking=false})
    val report = reportText(description, listOf(if (details) diagnostics else "",checks).filter { it.isNotBlank() }.joinToString("\n"))
    var message by remember(report) { mutableStateOf("") }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = pending
        pending = null
        if (uri != null && text != null) scope.launch {
            message = try {
                withContext(Dispatchers.IO) { saveDraft(context, uri, text) }
                "Report saved"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { "Could not save. Try another folder." }
        }
    }
    fun action(block: () -> Unit) {
        message = ""
        try { block() } catch (_: Exception) {
            pending = null
            message = "Action unavailable. Try copying the report."
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text("Report a bug") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(description, { description = it }, minLines = 3, maxLines = 6,
                    modifier = Modifier.fillMaxWidth().testTag("bug-description"),
                    label = { Text("What happened?") },
                    placeholder = { Text("Steps, expected result and what happened instead") })
                Toggle("Include diagnostics", details, true) { details = it }
                OutlinedButton(onClick={ if(checks.isEmpty()) picking=true else checks="" }) {
                    Text(if(checks.isEmpty()) "Attach research checks" else "Remove research checks")
                }
                Text("PREVIEW", color = Green, fontFamily = MeterFont, fontSize = 12.sp)
                SelectionContainer {
                    Text(report, Modifier.testTag("bug-preview"), fontFamily = MeterFont, fontSize = 12.sp)
                }
                Text("Remove private details from your description. GitHub opens a public issue draft in your browser. Review it before posting.", fontSize = 12.sp)
                val issue = issueDraft(report)
                val fits = issue.toString().length <= 1900
                if (!fits) Text("Long report. Copy it first, then paste it into GitHub.", color = Cyan)
                Button(modifier = Modifier.fillMaxWidth(), onClick = {
                    action {
                        val url = if (fits) issue else issue.buildUpon().clearQuery().build()
                        context.startActivity(Intent(Intent.ACTION_VIEW, url))
                    }
                }) { Text(if (fits) "GitHub issue" else "Open blank issue") }
                OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    action { context.startActivity(shareDraft(report)) }
                }) { Text("Share · Discord & more") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(modifier = Modifier.weight(1f), onClick = {
                        action {
                            requireNotNull(context.getSystemService(ClipboardManager::class.java))
                                .setPrimaryClip(ClipData.newPlainText("KAT Mobile report", report))
                            message = "Report copied"
                        }
                    }) { Text("Copy") }
                    OutlinedButton(modifier = Modifier.weight(1f), onClick = {
                        action { pending = report; save.launch("KAT-Mobile-" + BuildConfig.VERSION_NAME + "-bug.txt") }
                    }) { Text("Save TXT") }
                }
                if (message.isNotEmpty()) Text(message, color = Cyan)
            }
        }, confirmButton = { TextButton(onClick = close) { Text("Close") } })
}
