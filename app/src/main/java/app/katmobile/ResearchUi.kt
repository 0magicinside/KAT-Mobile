package app.katmobile

import android.content.Intent
import android.os.Build
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import java.io.File
import java.text.DateFormat
import kotlinx.coroutines.*

private fun bytes(n: Long) = if (n<1024) "$n B" else if (n<1048576) "${n/1024} KiB" else "%.2f MiB".format(n/1048576.0)

private data class WorkMeter(val operation: String="", val amount: Long=0, val fraction: Float=0f, val ms: Long=0)

@Composable private fun WorkProgress(state: WorkMeter, cancel: ()->Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Frame(state.operation.uppercase()) {
            if (state.amount==0L) {
                Text("Preparing report…")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                val done=(state.amount*state.fraction.toDouble()).toLong()
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("${(state.fraction*100).toInt()}%",Modifier.weight(1f),color=Green,fontFamily=MeterFont,fontSize=25.sp)
                    Text("${bytes(done)} / ${bytes(state.amount)}",color=Cyan,fontSize=13.sp)
                }
                LinearProgressIndicator(progress={state.fraction},modifier=Modifier.fillMaxWidth())
                val remaining=when {
                    state.fraction>=1f -> "Finishing…"
                    state.ms<1200 || done==0L -> "Measuring speed…"
                    else -> {
                        val seconds=kotlin.math.ceil(state.ms/1000.0*(1-state.fraction)/state.fraction).toLong()
                        "${bytes((done*1000.0/state.ms).toLong())}/s · about ${seconds/60}m ${seconds%60}s left"
                    }
                }
                Text(remaining,color=Dim,fontSize=13.sp)
            }
        }
        OutlinedButton(cancel,Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

@Composable private fun ResearchAvatar(icon: ImageVector) {
    val shape = RoundedCornerShape((LocalLook.current.skin?.radius ?: 14).dp)
    Box(Modifier.size(44.dp).background(Green.copy(alpha=.10f),shape)
        .border(1.dp,Green.copy(alpha=.32f),shape),contentAlignment=Alignment.Center) {
        Icon(themedIcon(icon),null,Modifier.size(23.dp),tint=Green)
    }
}

@Composable private fun ResearchHeading(icon: ImageVector, title: String, description: String) {
    Row(Modifier.fillMaxWidth().vaultSurface().padding(14.dp), verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        ResearchAvatar(icon)
        Column(Modifier.weight(1f)) {
            Text(title,fontSize=19.sp,fontWeight=FontWeight.Bold)
            Text(description,color=Dim,fontSize=13.sp)
        }
    }
}

@Composable private fun Trace(report: Inspection) {
    val accent = Green
    val grid = Dim.copy(alpha=.24f)
    val tip = Cyan
    Canvas(Modifier.fillMaxWidth().height(86.dp).background(Bg,RoundedCornerShape(12.dp)).padding(10.dp)) {
        for (row in 0..4) {
            val y = size.height*row/4
            drawLine(grid,Offset(0f,y),Offset(size.width,y))
        }
        val step = size.width/report.profile.size
        report.profile.forEachIndexed { index, level ->
            val x = step*(index+.5f)
            val y = (1-peakHeight(level))*size.height
            drawLine(accent.copy(alpha=.7f),Offset(x,size.height),Offset(x,y),step*.65f)
            drawLine(tip,Offset(x-step*.33f,y),Offset(x+step*.33f,y),2.dp.toPx())
        }
    }
    Text("Peak I or Q per window · −80 to 0 dBFS",color=Dim,fontSize=12.sp)
}

@Composable private fun ReceiverGrid(values: Map<String,String>) {
    values.entries.chunked(2).forEach { entries ->
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            entries.forEach { (key,value) ->
                val hz = if (key.endsWith("(Hz)") && key!="Offset (Hz)") value.toLongOrNull() else null
                val label = if (hz != null) key.replace("(Hz)","(MHz)") else key
                val shown = if (hz != null) java.math.BigDecimal.valueOf(hz,6).stripTrailingZeros().toPlainString() else value
                Column(Modifier.weight(1f).background(Cyan.copy(alpha=.06f),RoundedCornerShape(10.dp)).padding(10.dp)) {
                    Text(label,color=Dim,fontSize=12.sp)
                    Text(shown,color=Green,fontFamily=MeterFont,fontSize=15.sp)
                }
            }
        }
    }
}

@Composable private fun FindingRow(row: Finding) {
    val tone = when(row.state) {
        "Pass" -> Green
        "Error" -> MaterialTheme.colorScheme.error
        "Warning" -> MaterialTheme.colorScheme.tertiary
        else -> Cyan
    }
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f).padding(vertical=5.dp)) {
            Text(row.label,color=Dim,fontSize=12.sp)
            Text(row.value,fontFamily=MeterFont,fontSize=14.sp)
        }
        if (row.state!="Info") Text(row.state,color=tone,fontSize=12.sp,
            modifier=Modifier.background(tone.copy(alpha=.12f),RoundedCornerShape(8.dp)).padding(8.dp,4.dp))
    }
}

@Composable internal fun ResearchButton(file: File?=null, capture: Capture?=null, enabled: Boolean=true) {
    // Saveable: a recreation (dark mode, split screen, the process ending behind a file picker)
    // must bring the report back, with what was typed and the picker's result.
    var open by rememberSaveable(file?.path,capture?.id) { mutableStateOf(false) }
    val icon = when {
        file!=null -> Icons.Outlined.GraphicEq
        capture!=null -> Icons.Outlined.Sensors
        else -> Icons.Outlined.FolderOpen
    }
    val shape=MaterialTheme.shapes.medium
    Surface(onClick={open=true},enabled=enabled,shape=shape,
        color=Green.copy(alpha=if(enabled) .065f else .02f),
        border=BorderStroke(1.dp,Green.copy(alpha=if(enabled) .36f else .10f)),
        modifier=Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),
            verticalAlignment=Alignment.CenterVertically) {
            ResearchAvatar(icon)
            Column(Modifier.weight(1f)) {
                Text(when { file!=null -> "Inspect recording"; capture!=null -> "Create research report"; else -> "Research packages" },
                    color=if(enabled) Green else Dim,fontWeight=FontWeight.SemiBold)
                Text(when { file!=null -> "Quick or deep IQ scan"; capture!=null -> "Timing · receiver · PDF"; else -> "Review and share saved ZIPs" },
                    color=Dim,fontSize=12.sp)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight,null,tint=if(enabled) Cyan else Dim)
        }
    }
    if (open) ResearchDialog(file,capture,close={open=false})
}

// One in-process inspection across Archive and the player. Never retain the Activity.
private object ActiveDoctor {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    var active by mutableStateOf<DoctorRun?>(null)
}

private class DoctorRun(val input: File, val deep: Boolean, val gallery: ShotStore) {
    private val width=requireNotNull(IqFormat.fromName(input.name)).bytesPerPair
    private val pairs=input.length()/width
    var meter by mutableStateOf(WorkMeter(if (deep) "Deep scan" else "Quick scan",
        (if(deep) pairs else minOf(pairs,131072L))*width))
    var result by mutableStateOf<ResearchCase?>(null)
    var error by mutableStateOf("")
    var running by mutableStateOf(true)
    private val job=ActiveDoctor.scope.launch(start=CoroutineStart.LAZY) {
        val started=SystemClock.elapsedRealtime()
        var last=started
        try {
            result=withContext(Dispatchers.IO) {
                val worker=currentCoroutineContext()
                val report=inspectIq(input,deep) { p ->
                    worker.ensureActive()
                    val now=SystemClock.elapsedRealtime()
                    if (now-last>=150 || p>=1f) {
                        meter=meter.copy(fraction=p,ms=now-started)
                        last=now
                    }
                }
                val images=gallery.list().filter { it.source==input.name && it.size==report.length }
                    .take(12).map { gallery.image(it) }
                ResearchCase(report,input,images)
            }
        } catch (e: CancellationException) {
            error="Cancelled"
            throw e
        } catch (e: Exception) {
            error="Recording unavailable or changed. Check the file and try again."
        } finally { running=false }
    }
    fun start() {
        check(ActiveDoctor.active?.running != true)
        ActiveDoctor.active=this
        job.start()
    }
    fun cancel() { job.cancel() }
}

@Composable internal fun DoctorActivity() {
    val run=ActiveDoctor.active ?: return
    // Keyed on the file, not the run: scanning again from the open result replaces the run.
    var open by rememberSaveable(run.input.path) { mutableStateOf(false) }
    Frame("RECORDING DOCTOR") {
        Text(run.input.name,color=Dim,fontSize=12.sp)
        if (run.running) LinearProgressIndicator(progress={run.meter.fraction},modifier=Modifier.fillMaxWidth())
        Row {
            TextButton({open=true},Modifier.weight(1f)) {
                Text(if(run.running) "Review · ${(run.meter.fraction*100).toInt()}%" else "View result")
            }
            TextButton({if(run.running) run.cancel() else ActiveDoctor.active=null},Modifier.weight(1f)) {
                Text(if(run.running) "Cancel" else "Dismiss")
            }
        }
    }
    if (open) ResearchDialog(file=run.input,close={open=false})
}

private val draftSaver = Saver<ResearchDraft,String>({ StateFormat.gson.toJson(it) },
    { StateFormat.gson.fromJson(it,ResearchDraft::class.java) })

@Composable internal fun ResearchDialog(file: File?=null, capture: Capture?=null, attach: ((String)->Unit)?=null, close: ()->Unit) {
    val ctx = LocalContext.current
    val root = File(ctx.filesDir,"research")
    val scope = rememberCoroutineScope()
    var page by rememberSaveable { mutableStateOf(if (file==null && capture==null) "library" else "scan") }
    val active=ActiveDoctor.active
    val run=active?.takeIf { file==it.input }
    val data=remember(capture) { capture?.let { ResearchCase(inspectSignal(it)) } } ?: run?.result
    var job by remember { mutableStateOf<Job?>(null) }
    var meter by remember { mutableStateOf(WorkMeter()) }

    var error by remember { mutableStateOf("") }
    var draft by rememberSaveable(stateSaver=draftSaver) { mutableStateOf(ResearchDraft()) }
    var created by remember { mutableStateOf<File?>(null) }
    val busy = job!=null
    fun task(title: String, amount: Long, block: suspend ((Float)->Unit)->Unit) {
        if (job!=null) return
        error=""
        meter=WorkMeter(title,amount)
        val next=scope.launch(start=CoroutineStart.LAZY) {
            val started=SystemClock.elapsedRealtime()
            var last=started
            val worker=currentCoroutineContext()
            try {
                block { p ->
                    worker.ensureActive()
                    val now=SystemClock.elapsedRealtime()
                    if (now-last>=150 || p>=1f) {
                        meter=WorkMeter(title,amount,p,now-started)
                        last=now
                    }
                }
            }
            catch (e: CancellationException) { error="Cancelled"; throw e }
            catch (e: Exception) { error="Could not complete the operation. Check the recording and free space." }
        }
        job=next
        next.invokeOnCompletion {
            scope.launch { if (job===next) job=null }
        }
        next.start()
    }
    fun back() {
        if (job!=null) { job?.cancel(); return }
        error=""
        when(page) {
            "preview" -> page="edit"
            "edit" -> page="scan"
            else -> {
                if (run!=null && !run.running && ActiveDoctor.active===run) ActiveDoctor.active=null
                close()
            }
        }
    }
    fun scan(deep: Boolean) {
        val input = file ?: return
        if (ActiveDoctor.active?.running==true) return
        draft=draft.copy(raw=false,notes=false,images=false)
        DoctorRun(input,deep,ctx.applicationContext.shotStore()).start()
    }
    Dialog(onDismissRequest=::back,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        // A report may be launched from a second dialog (Signal details). Use the
        // report window's own bounds, independent of its parent's consumed insets.
        val window=(LocalView.current.parent as? DialogWindowProvider)?.window
        if (Build.VERSION.SDK_INT >= 30 && window!=null) {
            DisposableEffect(window) {
                window.attributes=window.attributes.apply {
                    setFitInsetsTypes(0)
                    layoutInDisplayCutoutMode=android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
                onDispose { }
            }
        }
        Surface(Modifier.fillMaxSize(),color=Panel,contentColor=MaterialTheme.colorScheme.onSurface) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal=16.dp).padding(bottom=8.dp),
                verticalArrangement=Arrangement.spacedBy(6.dp)) {
                val heading=when(page) {
                    "library" -> "Research packages"
                    "preview" -> "Privacy check"
                    "edit" -> "New package"
                    else -> "Research Assistant"
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(heading,Modifier.weight(1f),color=Cyan,fontSize=17.sp,fontFamily=MeterFont)
                    OutlinedButton(onClick=::back,shape=MaterialTheme.shapes.medium,
                        border=BorderStroke(1.dp,Green.copy(alpha=.52f)),
                        colors=ButtonDefaults.outlinedButtonColors(containerColor=Green.copy(alpha=.08f)),
                        contentPadding=PaddingValues(horizontal=14.dp,vertical=8.dp),
                        modifier=Modifier.testTag("research-back")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack,null,Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Back",fontWeight=FontWeight.SemiBold)
                    }
                }
                if (error.isNotEmpty()) Text(error,color=MaterialTheme.colorScheme.error)
                if (run?.running==true) {
                    Button(close,Modifier.fillMaxWidth()) { Text("Continue in background") }
                    Text("Return via Archive. Closing the app process stops this scan.",color=Dim,fontSize=12.sp)
                    WorkProgress(run.meter) { run.cancel() }
                } else if (busy) {
                    WorkProgress(meter) { job?.cancel() }
                } else if (page=="library") {
                    PackageLibrary(root,created,attach)
                } else {
                    val selected=data
                    key(page,selected) {
                        Column(Modifier.fillMaxWidth().weight(1f,fill=false).verticalScroll(rememberScrollState()).padding(bottom=24.dp),
                            verticalArrangement=Arrangement.spacedBy(10.dp)) {
                            if (page=="scan") {
                                if (file!=null) {
                                    ResearchHeading(Icons.Outlined.GraphicEq,"Recording Doctor",file.name)
                                    if (run!=null && run.error.isNotEmpty()) Text(run.error,color=Cyan)
                                    if (active?.running==true) Text("Another scan is running. Return to Archive.",color=Cyan)
                                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                        Button({scan(false)},Modifier.weight(1f),enabled=active?.running!=true) { Text("Quick scan") }
                                        OutlinedButton({scan(true)},Modifier.weight(1f),enabled=active?.running!=true) { Text("Deep scan") }
                                    }
                                    Text("Quick checks up to 32 windows. Deep reads every complete pair. Both leave the file untouched.",color=Dim,fontSize=13.sp)
                                } else if (data!=null) {
                                    val report=data.report
                                    val mode=report.receiver["RX mode"]
                                    val path=report.receiver["Modulation"]
                                    val route=if (mode=="Unknown") path else "$mode → $path"
                                    ResearchHeading(Icons.Outlined.Sensors,"Signal report","$route  ·  Saved reception")
                                    report.highShare?.let { fraction ->
                                        Frame("TIME AT EACH LEVEL") {
                                            val highColor=Green
                                            val lowColor=Cyan.copy(alpha=.4f)
                                            Canvas(Modifier.fillMaxWidth().height(12.dp)) {
                                                drawRect(lowColor)
                                                drawRect(highColor,size=size.copy(width=size.width*fraction))
                                            }
                                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                                                Text("High %.1f%%".format(fraction*100),color=Green,fontFamily=MeterFont)
                                                Text("Low %.1f%%".format((1-fraction)*100),color=Cyan,fontFamily=MeterFont)
                                            }
                                            Text("Timing covers one stored waveform. Repeated receptions are counted separately.",color=Dim,fontSize=12.sp)
                                        }
                                    }
                                }
                                selected?.let { item ->
                                    val report=item.report
                                    Frame("RESULT  /  "+report.result.uppercase()) {
                                        if (report.profile.isNotEmpty()) {
                                            Text("100% · ${bytes(requireNotNull(run).meter.amount)} checked in ${run.meter.ms} ms",color=Green,fontSize=13.sp)
                                            Trace(report)
                                        }
                                        if (capture!=null) ReceiverGrid(report.checks.associate { it.label to it.value })
                                        else report.checks.forEach { FindingRow(it) }
                                    }
                                    if (file!=null) Text("Full-scale values can indicate clipping. A clean scan cannot rule out missing radio samples. DC is the mean of the inspected pairs.",color=Dim,fontSize=13.sp)
                                    Frame("RECEIVER") { ReceiverGrid(report.receiver) }
                                    Button({page="edit"},Modifier.fillMaxWidth().testTag("research-compose"),shape=MaterialTheme.shapes.medium) {
                                        Icon(themedIcon(Icons.Outlined.FolderOpen),null,Modifier.size(20.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text("Create research package")
                                    }
                                    Text("PDF includes the displayed checks, receiver details and app versions.",color=Dim,fontSize=12.sp)
                                    StudioOutput(if(capture!=null) "KAT-signal-report.pdf" else "KAT-inspection.pdf","application/pdf") {
                                        item.pdf(ResearchDraft(title=if(capture!=null) "Signal report" else "Inspection"),it,standalone=true)
                                    }
                                }
                            } else if (selected!=null && page=="edit") {
                                ResearchHeading(Icons.Outlined.FolderOpen,"Research package","One local ZIP · nothing uploaded")
                                OutlinedTextField(draft.title,{draft=draft.copy(title=it.take(48))},Modifier.fillMaxWidth(),singleLine=true,label={Text("Project name")})
                                OutlinedTextField(draft.actual,{draft=draft.copy(actual=it.take(1000))},Modifier.fillMaxWidth(),maxLines=5,label={Text("What happened?")})
                                OutlinedTextField(draft.expected,{draft=draft.copy(expected=it.take(1000))},Modifier.fillMaxWidth(),maxLines=5,label={Text("Expected result")})
                                Frame("INCLUDE") {
                                    Toggle("Diagnostics",draft.diagnostics,true){draft=draft.copy(diagnostics=it)}
                                    Toggle("Reporting app and core versions",draft.versions,true){draft=draft.copy(versions=it)}
                                    Toggle("Receiver details",draft.radio,true){draft=draft.copy(radio=it)}
                                    if (file!=null) {
                                        Toggle("Original IQ · "+bytes(selected.report.length),draft.raw,true){draft=draft.copy(raw=it)}
                                        Toggle("Annotations · ${selected.report.notes.size}",draft.notes,selected.report.notes.isNotEmpty()){draft=draft.copy(notes=it)}
                                        Toggle("Latest linked snapshots · ${selected.shots.size}",draft.images,selected.shots.isNotEmpty()){draft=draft.copy(images=it)}
                                    }
                                }
                                Button({page="preview"},Modifier.fillMaxWidth(),enabled=draft.title.isNotBlank()){Text("Preview package")}
                            } else if (selected!=null) {
                                ResearchHeading(Icons.Outlined.Lock,"Review before saving","No GPS fields, device IDs, original paths or complete settings files are copied.")
                                Text("ZIP files are unencrypted. Check the title, comments, images and raw data for private information.",color=Cyan)
                                Frame("CONTENTS") {
                                    Text(selected.description(draft),fontSize=14.sp)
                                    if (draft.notes) selected.report.notes.forEach { Text("${it.title} · ${it.comment}") }
                                    if (draft.images) selected.shots.forEach { ShotPreview(it) }
                                    val payload=selected.files(draft).values.sumOf { it.length() }
                                    Text("Attachments · "+bytes(payload)+" plus report and metadata",color=Green)
                                }
                                Button({
                                    task("Creating ZIP",selected.files(draft).values.sumOf { it.length() }) { update ->
                                        created=withContext(Dispatchers.IO) { selected.save(root,draft,update) }
                                        page="library"
                                    }
                                },Modifier.fillMaxWidth()){Text("Create ZIP")}
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun ShotPreview(file: File) {
    val image by produceState<android.graphics.Bitmap?>(null,file) {
        value=withContext(Dispatchers.IO) {
            android.graphics.BitmapFactory.decodeFile(file.path,android.graphics.BitmapFactory.Options().apply { inSampleSize=2 })
        }
    }
    image?.let { Image(it.asImageBitmap(),"Snapshot included in ZIP",Modifier.fillMaxWidth()) }
}

@Composable internal fun PackageLibrary(root: File, created: File?, attach: ((String)->Unit)?) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(created) }
    var message by remember { mutableStateOf("") }
    var rename by remember { mutableStateOf<File?>(null) }
    var remove by remember { mutableStateOf<List<File>>(emptyList()) }
    val files=remember(revision) { root.listFiles().orEmpty().filter { it.isFile && it.extension=="zip" }.sortedByDescending { it.lastModified() } }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val src=pending?.let(::File)
        pending=null
        if (uri!=null && src!=null) scope.launch {
            message=try {
                withContext(Dispatchers.IO) {
                    requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use { out -> src.inputStream().use { it.copyTo(out) } }
                }
                "Exported"
            } catch (_: Exception) {
                // Leave no empty or partial copy behind.
                withContext(NonCancellable+Dispatchers.IO) {
                    runCatching { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver,uri) }
                }
                "Export failed. Check destination."
            }
        }
    }
    LazyColumn(Modifier.testTag("research-library"),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(bottom=24.dp)) {
        item {
            ResearchHeading(Icons.Outlined.FolderOpen,"${files.size} saved · "+bytes(files.sumOf { it.length() }),
                "Stored inside KAT. Removing a ZIP leaves original recordings and exported copies intact.")
            if (message.isNotEmpty()) Text(message,color=Cyan)
            if (files.isEmpty()) Text("Inspect a recording in Archive or create a report from Signals.",Modifier.padding(12.dp))
            else TextButton({remove=files}) { Text("Clear all packages",color=MaterialTheme.colorScheme.error) }
        }
        items(files,key={it.name}) { f ->
            Frame(f.name) {
                Text(DateFormat.getDateTimeInstance().format(java.util.Date(f.lastModified()))+" · "+bytes(f.length()),color=Dim)
                OutlinedButton({selected=if(selected==f)null else f},Modifier.fillMaxWidth()) { Text(if(selected==f)"Hide contents" else "View contents") }
                if (selected==f) {
                    val contents by produceState("Reading…",f) {
                        value=withContext(Dispatchers.IO) { runCatching { inspectPackage(f) }.getOrDefault("Unreadable package") }
                    }
                    Text(contents,fontSize=13.sp)
                    if (attach!=null) {
                        val summary by produceState("",f) {
                            value=withContext(Dispatchers.IO) { runCatching {
                                java.util.zip.ZipFile(f).use { z ->
                                    val entry=requireNotNull(z.getEntry("diagnostics.json"))
                                    require(entry.size in 1..65536)
                                    val raw=z.getInputStream(entry).bufferedReader().use { it.readText() }
                                    com.google.gson.JsonParser.parseString(raw).asJsonObject.getAsJsonArray("checks").joinToString("\n") {
                                        val obj=it.asJsonObject
                                        obj["label"].asString+" · "+obj["value"].asString
                                    }
                                }
                            }.getOrDefault("") }
                        }
                        if (summary.isNotBlank()) {
                            Text(summary,color=Dim,fontSize=13.sp)
                            Button({attach(summary)},Modifier.fillMaxWidth()){Text("Add checks to draft")}
                        } else Text("No checks available")
                    }
                    Button({pending=f.path; export.launch(f.name)},Modifier.fillMaxWidth()){Text("Export ZIP")}
                    OutlinedButton({
                        runCatching {
                            val uri=FileProvider.getUriForFile(ctx,ctx.packageName+".iqfiles",f)
                            val send=Intent(Intent.ACTION_SEND).apply {
                                type="application/zip"
                                putExtra(Intent.EXTRA_STREAM,uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            ctx.startActivity(Intent.createChooser(send,"Share research package"))
                        }.onFailure { message="Sharing unavailable" }
                    },Modifier.fillMaxWidth()){Text("Share ZIP")}
                    Row {
                        TextButton({rename=f},Modifier.weight(1f)){Text("Rename")}
                        TextButton({remove=listOf(f)},Modifier.weight(1f)){Text("Delete",color=MaterialTheme.colorScheme.error)}
                    }
                }
            }
        }
    }
    rename?.let { f ->
        var name by remember(f) { mutableStateOf(f.nameWithoutExtension) }
        val dest=File(root,name.trim()+".zip")
        AlertDialog(onDismissRequest={rename=null},title={Text("Rename ZIP")},text={
            OutlinedTextField(name,{name=it.take(80)},singleLine=true,label={Text("File name")})
        },confirmButton={TextButton({
            if (!dest.exists() && f.renameTo(dest)) { selected=dest; revision++ } else message="Name unavailable"
            rename=null
        },enabled=name.isNotBlank() && name.matches(Regex("[\\p{L}\\p{N} _-]+")) && !dest.exists()){Text("Save")}},
            dismissButton={TextButton({rename=null}){Text("Cancel")}})
    }
    if (remove.isNotEmpty()) AlertDialog(onDismissRequest={remove=emptyList()},title={Text(if (remove.size==1) "Delete this package?" else "Delete ${remove.size} local packages?")},
        text={Text("Original recordings and exported copies will stay.")},
        confirmButton={TextButton({
            val failed=remove.count { !it.delete() }
            message=if (failed==0) "Removed" else "Could not remove $failed package(s)"
            remove=emptyList(); selected=null; revision++
        }){Text("Delete",color=MaterialTheme.colorScheme.error)}},
        dismissButton={TextButton({remove=emptyList()}){Text("Cancel")}})
}

@Composable internal fun ResearchGuide() {
    Text("Recording Doctor",color=Green,fontWeight=FontWeight.Bold)
    Text("Stop recording. Open Archive → Inspect recording or Player → Studio → Recording Doctor. Quick scans up to 32 windows of 4,096 pairs across the file. Progress counts selected bytes. Remaining time uses the current phone’s average speed and may change. Deep reads all complete pairs. Use Cancel to stop or Continue in background to return to KAT. Archive shows progress and the latest result. Only one inspection runs at a time. Android may end it if the app process is closed. Neither changes the source.")
    Text("Read the findings",color=Green,fontWeight=FontWeight.Bold)
    Text("The chart shows the larger absolute I or Q peak in each window on a fixed −80 to 0 dBFS scale. Full scale counts pairs reaching either numeric limit, or ±1 for CF32. Check gain if repeated. Converted files can hide original ADC limits. DC is the signed average, not signal strength. Constant values may mean an empty stream.")
    Text("Error means a structural or numeric problem. Warning flags a condition to review. Unknown means information is missing. Healthy covers tested samples only. Clean files can still contain gaps. Initial gain applies at recording start, not necessarily throughout.")
    Text("Package a result",color=Green,fontWeight=FontWeight.Bold)
    Text("Export a standalone PDF or choose Create research package. Signals → details → Create research report shows timing for one stored waveform, reception count, selected mode and actual path. The high and low bars show time at each level, not signal strength. No ordered pulses, identifiers or IQ are attached to a signal report. Describe the observed and expected results. Review checks, reporting versions, receiver information and optional attachments before creating the ZIP.")
    Text("Original IQ, annotations and the latest 12 linked Studio snapshots are opt-in. Charts, free text and raw IQ may contain sensitive data. Review them before sharing. ZIPs are unencrypted. No upload is automatic.")
    Text("Archive → Research packages lets you inspect, export, share, rename or delete local packages. Extract the ZIP and open report.pdf first. About → Report a bug → Attach research checks copies only selected diagnostic text into the draft. Review before posting.")
}
