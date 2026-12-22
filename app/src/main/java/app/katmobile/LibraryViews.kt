package app.katmobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.Date
import java.text.SimpleDateFormat
import java.util.Locale

/** Keep the same composition (including an open export picker) across resizes.
 * Short windows need independent scrolling for filters and results. */
@Composable internal fun SignalBrowser(controls: @Composable () -> Unit, results: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            Column(Modifier.verticalScroll(rememberScrollState())) { controls() }
            Box { results() }
        }
    ) { children, bounds ->
        val width = bounds.maxWidth
        val height = bounds.maxHeight
        val sideBySide = width >= 600.dp.roundToPx() && width > height
        val gap = if (sideBySide) 16.dp.roundToPx() else 0
        val controlWidth = if (sideBySide) minOf(width / 2, 360.dp.roundToPx()) else width
        val limit = if (sideBySide) height else height * 3 / 5
        val panel = children[0].measure(Constraints(controlWidth, controlWidth, 0, limit))
        val x = if (sideBySide) controlWidth + gap else 0
        val y = if (sideBySide) 0 else panel.height
        val list = children[1].measure(Constraints.fixed(width - x, height - y))
        layout(width, height) {
            panel.placeRelative(0, 0)
            list.placeRelative(x, y)
        }
    }
}

@Composable internal fun LibraryList(collection:String,search:String,protocol:String?,group:Boolean,limit:Int,openGroup:(String)->Unit,openRecord:(String)->Unit,kind:String="All",elapsed:Boolean=false){
    key(collection,search,protocol,group,limit,kind){LibraryPage(collection,search,protocol,group,limit,openGroup,openRecord,kind,elapsed)}
}
@OptIn(ExperimentalFoundationApi::class)
@Composable private fun LibraryPage(collection:String,search:String,protocol:String?,group:Boolean,limit:Int,openGroup:(String)->Unit,openRecord:(String)->Unit,kind:String,elapsed:Boolean){
    val db=Hub.library?:return
    var number by remember(collection,search,protocol,group,limit){mutableIntStateOf(limit)}
    val rows=liveLibraryRows(db,collection,search,protocol,group,number+1,kind)
    Column{
        val live = collection == "live"
        var pending by remember { mutableStateOf<LibraryRow?>(null) }
        // Saveable (the protocol, not the row): the dialog must come back if the activity is
        // recreated while the file picker is open, or the picker's result has nowhere to go.
        var exportProtocol by rememberSaveable { mutableStateOf<String?>(null) }
        exportProtocol?.let { p ->
            GroupExportDialog(p,{exportProtocol=null}){exportProtocol=null;pending=rows.firstOrNull{it.protocol==p}}
        }
        pending?.let { row ->
            AlertDialog(
                onDismissRequest = { pending = null },
                title = { Text(if(group) "Delete entire group?" else "Delete this signal?") },
                text = {
                    val whenHeard = SimpleDateFormat("dd MMM · HH:mm:ss", Locale.getDefault()).format(Date(row.heard))
                    if(group) Text("${row.protocol} · ${recordCount(row.count)} · ×${row.hits}\n\nRemove every entry and repeat in this group? You can undo this from the list.")
                    else Text(row.protocol + String.format(Locale.US, " · %.3f MHz", row.frequency / 1e6) +
                        "\n$whenHeard · ×${row.hits}\n\nThis removes the entry and its repeats from Signals. You can undo this from the list.")
                },
                confirmButton = { TextButton(onClick = {
                    pending = null
                    if(group) Hub.deleteGroup(row) else Hub.delete(setOf(row.id))
                }) { Text(if(group) "Delete group" else "Delete signal", color = MaterialTheme.colorScheme.error) } },
                dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } }
            )
        }
        if(collection=="live")Text(if(group) "Newest first · Hold a group to export or delete" else "Newest first · Hold a signal to delete",color=Dim,fontSize=11.sp)
        if(rows.isEmpty())Text("No matching recordings",color=Dim,modifier=Modifier.padding(12.dp))
        val look=LocalLook.current
        val presentation=if(collection=="live")look.signalsLayout else "Follow Receive"
        val layout=when(presentation){"Stacked cards","Compact list"->"One column";"Two columns"->"Two columns";else->look.layout}
        val compact=presentation=="Compact list"
        LazyVerticalGrid(columns=when(layout){"One column"->GridCells.Fixed(1);"Two columns"->GridCells.Fixed(2);else->GridCells.Adaptive(170.dp)},
            horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(if(compact)0.dp else 7.dp),modifier=Modifier.weight(1f,false),contentPadding=PaddingValues(bottom=16.dp)){
            items(rows.take(number),key={if(group)it.protocol else it.id}){r->
                Column(Modifier.fillMaxWidth().testTag(if(group)"protocol-group-"+r.protocol else "capture-row")
                    .then(when {
                        compact -> Modifier
                        LocalStyle.current.classic -> Modifier.background(Panel,androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                        else -> Modifier.vaultSurface()
                    })
                    .combinedClickable(
                        onClick = { if(group) openGroup(r.protocol) else openRecord(r.id) },
                        onLongClickLabel = if(live) (if(group) "Export or delete group" else "Delete signal") else null,
                        onLongClick = if(live) ({ if(group)exportProtocol=r.protocol else pending=r }) else null
                    ).padding(horizontal=12.dp,vertical=if(compact)4.dp else 10.dp)){
                    val details by produceState<Pair<String?,String>?>(null,collection,r.id,r.protocol,r.paths,group){
                        if(!group && (r.paths.isBlank() || (live && !r.protocol.equals("Unknown",true))))
                            value=withContext(Dispatchers.IO){
                                // Every entry saved before schema 4 is read in full here to show its path: an
                                // unreadable one (a damaged payload, the library closing on lock) shows none.
                                runCatching { db.get(r.id,collection) }.getOrNull()
                                    ?.let { (if(live) it.commandKey() else null) to it.rxLabel }
                            }
                    }
                    val commandKey=details?.first
                    val name=commandKey?.let{storedName(LocalContext.current.getSharedPreferences("command_names",android.content.Context.MODE_PRIVATE),it)}
                    Text(if(name.isNullOrBlank())r.protocol else "${r.protocol} · $name",color=signalColor(r.protocol),style=MaterialTheme.typography.titleSmall)
                    Text(if(group)recordCount(r.count)+" · ×"+r.hits else String.format(Locale.US,"%.3f MHz  ·  ×%d",r.frequency/1e6,r.hits),fontFamily=MeterFont,fontSize=12.sp)
                    val paths=r.paths.ifBlank { details?.second.orEmpty() }
                    if(paths.isNotBlank())Text(paths,color=Cyan,fontSize=12.sp)
                    Text(if(elapsed)String.format(Locale.US,"~%.3f s",r.heard/1000.0) else SimpleDateFormat("dd MMM · HH:mm:ss",Locale.getDefault()).format(Date(r.heard)),fontSize=11.sp,color=Dim)
                    if(compact)HorizontalDivider(Modifier.padding(top=3.dp),color=Dim.copy(alpha=.24f))
                }
            }
            if(rows.size>number)item{TextButton(onClick={number+=limit}){Text("Show more")}}
        }
    }
}
@Composable internal fun liveLibraryRows(db:SignalLibrary,collection:String,search:String,protocol:String?,group:Boolean,limit:Int,kind:String="All"):List<LibraryRow>{
    val rows by produceState(emptyList<LibraryRow>(),db,collection,search,protocol,group,limit,kind){
        do{
            val observed=db.revision.value
            // A read that fails keeps the list as it is: the vault closing the library under it crashed the app.
            withContext(Dispatchers.IO){runCatching{db.rows(collection,search,protocol,group,limit,kind)}.getOrNull()}?.let{value=it}
            if(collection!="live")break
            db.revision.first{it!=observed}
            delay(100)
        }while(true)
    }
    return rows
}

@Composable internal fun ArchivedRecord(collection:String,id:String,analysis:AnalysisResult?=null,sourceUri:android.net.Uri?=null,close:()->Unit){
    val context=LocalContext.current;val scope=rememberCoroutineScope()
    var refresh by remember(id){mutableIntStateOf(0)}
    val c by produceState<Capture?>(null,collection,id,refresh){
        val result=withContext(Dispatchers.IO){runCatching{
            requireNotNull(Hub.library?.get(id,collection)){"Recording unavailable"}
        }}
        withContext(Dispatchers.Main.immediate){
            result.onSuccess{value=it}.onFailure{Hub.notice.value="Could not open recording: "+it.message}
        }
    }
    var clipPath by rememberSaveable(id){mutableStateOf<String?>(null)}
    var reviewClip by rememberSaveable(id){mutableStateOf(false)}
    clipPath?.let { path ->
        val clip=java.io.File(path)
        val uri=android.net.Uri.fromFile(clip)
        val revision by AnalysisHistory.revision.collectAsState()
        val report=remember(uri,revision){AnalysisHistory.read(context,uri)}
        if(reviewClip && report!=null){
            AnalysisView(report,uri.toString()){reviewClip=false;clipPath=null}
        } else {
            val busy by Hub.offlineBusy.collectAsState()
            val radio by Hub.status.collectAsState()
            RecordingActions(clip,false,busy || radio.running,false,{reviewClip=false;clipPath=null}) {
                runCatching { Hub.analyze(context,uri) }.onSuccess { reviewClip=true }
                    .onFailure { Hub.notice.value=it.message ?: "Could not analyze clip" }
            }
        }
        return
    }
    var format by rememberSaveable{mutableStateOf("json")}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        if(uri!=null)scope.launch{runCatching{withContext(Dispatchers.IO){
            val row=requireNotNull(Hub.library?.get(id,collection)){"Recording unavailable"}
            val text=if(format=="sub")StateFormat.rawSub(row)else StateFormat.captureJson(row,true)
            requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use{it.write(text)}
        }}.onFailure{Hub.notice.value="Export failed: "+it.message}}
    }
    AlertDialog(modifier=Modifier.testTag("archived-record-$id"),onDismissRequest=close,title={Text(c?.protocol?:"Recording")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
        c?.let{r->
            if(collection=="live")SignalHistory(r){if(it==null)close() else refresh++}
            Text(captureChannel(r)+"  ·  "+r.rxLabel,color=Cyan)
            Text(captureSource(r),color=Dim,fontFamily=MeterFont,fontSize=12.sp)
            if(r.edgePreview!=null) SavedEdgePreview(r.edgePreview) else if(r.rfPeak!=null) SavedRfPeak(r.rfPeak) else {
            Text("${r.pulses.size} pulses  ·  ${r.durationUs/1000.0} ms")
            PulsePlot(r,Modifier.fillMaxWidth().height(90.dp))
            }
            if(analysis!=null && sourceUri!=null) {
                val bounds=r.iqSampleRange
                if(bounds!=null) ClipSelection(analysis,sourceUri,bounds){clipPath=it.path}
                else Text("Analyze the original IQ recording again to enable clip selection.",color=Dim,fontSize=12.sp)
            }
            if(r.edgePreview==null) Row{listOf("sub","json").forEach{kind->TextButton(onClick={format=kind;picker.launch("KAT_${r.id}.$kind")},enabled=kind!="sub"||r.pulses.isNotEmpty()){Text("Export "+kind.uppercase())}}}
        }
    }},dismissButton={if(collection=="live" && c!=null)TextButton(onClick={Hub.delete(setOf(id));close()}){Text("Delete signal",color=MaterialTheme.colorScheme.error)}},confirmButton={TextButton(onClick=close){Text("Close")}})
}
