package app.katmobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun RecordingActions(file: File, receiving: Boolean, analyzing: Boolean, share: Boolean, close: () -> Unit, analyze: (() -> Unit)?) {
    val source = requireNotNull(IqFormat.fromName(file.name))
    val context = LocalContext.current
    var format by rememberSaveable(file.path,share) { mutableStateOf(if(Hub.settings.value.iqZipForTransfer) "SigMF" else source.name) }
    var includeNotes by rememberSaveable(file.path,share,format) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    val exporting by Hub.exportingIq.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) Hub.exportRecording(context, uri, file, if(format=="SigMF") null else IqFormat.valueOf(format), includeNotes)
    }
    val length = file.length()
    val spec = runCatching { StateFormat.iqSpec(file.name, Hub.settings.value) }.getOrNull()
    // An export goes on without this dialog and ends with a notice: only "Preparing…" is the dialog's own work.
    AlertDialog(onDismissRequest = { if (!preparing) close() }, title = { Text(if(share) "Share IQ recording" else "IQ recording") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(file.name)
                val duration = spec?.let { String.format(Locale.US, "%.3f s · ", length.toDouble() / source.bytesPerPair / it.rate) }.orEmpty()
                Text("$duration${source.label} · $length bytes")
                val options = buildMap {
                    put(source.name, "Original (.${file.extension})")
                    if(!share && source != IqFormat.CS16) put(IqFormat.CS16.name, "C16 (.c16)")
                    if(!share && source != IqFormat.CF32) put(IqFormat.CF32.name, "CF32 (.cf32)")
                    put("SigMF", "SigMF pair (.zip)")
                }
                Choice("Format", options.getValue(format), options.values.toList(), !exporting && !preparing) { label ->
                    format = options.entries.first { it.value == label }.key
                }
                if (format == "SigMF") androidx.compose.foundation.layout.Row(
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Checkbox(includeNotes, { includeNotes = it }, enabled = !exporting && !preparing)
                    Text("Include annotations and comments")
                }
                Button(enabled=!exporting && !preparing, onClick={
                    if(share) {
                        preparing=true
                        scope.launch {
                            try { shareIq(context,file,format=="SigMF",includeNotes) }
                            catch(e: CancellationException){ throw e }
                            catch(e: Exception){ Hub.notice.value=e.message ?: "Could not share recording" }
                            finally { preparing=false }
                        }
                    } else {
                        val name = when(format) {
                            "SigMF" -> file.nameWithoutExtension+"-sigmf.zip"
                            source.name -> file.name
                            IqFormat.CS16.name -> file.nameWithoutExtension+".c16"
                            else -> file.nameWithoutExtension+".cf32"
                        }
                        picker.launch(name)
                    }
                }) { Text(when { preparing -> "Preparing…"; exporting -> "Exporting…"; share -> "Choose app"; else -> "Export" }) }
            }
        },
        confirmButton = { if(!share && analyze!=null) TextButton(enabled = !exporting && !analyzing, onClick = analyze) { Text(if (receiving) "Stop RX & analyze" else "Analyze") } },
        dismissButton = { TextButton(enabled = !preparing, onClick = close) { Text("Done") } })
}
