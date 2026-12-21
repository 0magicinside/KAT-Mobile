package app.katmobile

import android.app.DatePickerDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import java.io.OutputStream
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class ExportStats(val entries:Int, val hits:Long, val empty:Int, val withGain:Int=0)
internal fun groupDay(time:Long,zone:ZoneId)=Instant.ofEpochMilli(time).atZone(zone).toLocalDate()

/** What a signal-group export selected, for its manifest: "all", "selected", or "dates" (records
 * last heard from [from] through [through], local days in [zone]). */
internal data class GroupSelection(val mode:String, val from:LocalDate?=null, val through:LocalDate?=null,
    val zone:ZoneId=ZoneId.systemDefault()) {
    companion object { val All=GroupSelection("all") }
}

// Use an explicit allow list. Capture can include GPS, imported metadata and decoded data.
// kat-signal-group-v1: captures.json holds one record per saved entry, newest last-heard first;
// manifest.json says what was selected and how to read the records (docs/iq-and-signals/signal-group-export.md).
internal fun writeSignalGroup(protocol:String, rows:List<LibraryRow>, stream:OutputStream,
    get:(String)->Capture?, selection:GroupSelection=GroupSelection.All, progress:(Int)->Unit={}):ExportStats {
    require(rows.isNotEmpty()){"No records selected"}
    var hits=0L
    var empty=0
    var withGain=0
    val byPath=mutableMapOf<String,Int>()
    val byMode=mutableMapOf<String,Int>()
    ZipOutputStream(stream.buffered(65536)).use { zip ->
        zip.putNextEntry(ZipEntry("captures.json"))
        val writer=zip.bufferedWriter(Charsets.UTF_8)
        val json=StateFormat.gson.newJsonWriter(writer)
        json.beginObject().name("format").value("kat-signal-group-v1")
        json.name("protocol").value(protocol).name("captures").beginArray()
        for((i,row) in rows.withIndex()){
            val c=get(row.id)
            check(c!=null && c.protocol==protocol && row.protocol==protocol){"Library changed. Reopen the group and retry."}
            val repeats=c.repeats.coerceAtLeast(1)
            hits+=repeats
            if(c.pulses.isEmpty())empty++
            json.beginObject().name("id").value(row.id).name("protocol").value(protocol)
                .name("time").value(c.time).name("lastHeard").value(row.heard)
                // As .sub and .fob: the heard frequency (tuned + measured offset, to the kHz).
                .name("frequency").value(c.heardFrequency).name("tunedFrequency").value(c.frequency)
                .name("source").value(c.source).name("modulation").value(c.modulation)
                .name("repeats").value(repeats.toLong())
            val mode=c.rxMode.savedMode()
            mode?.let { json.name("rxMode").value(it) }
            val path=c.modulation.takeIf { it=="AM" || it=="FM" } ?: "other"
            byPath[path]=(byPath[path] ?: 0)+1
            val key=mode ?: "unspecified"
            byMode[key]=(byMode[key] ?: 0)+1
            c.offsetHz?.takeIf{it.isFinite()}?.let{json.name("offsetHz").value(it)}
            c.rxGain?.let { gain ->
                withGain++
                json.name("rxGain").beginObject()
                    .name("lnaDb").value(gain.lnaDb.toLong())
                    .name("vgaDb").value(gain.vgaDb.toLong())
                    .name("amp").value(gain.amp).endObject()
            }
            // Signed microseconds, as .sub RAW_Data: positive while high, negative while low.
            json.name("pulses").beginArray()
            for(pulse in c.pulses)json.value(if(pulse.level)pulse.duration_us.toLong() else -pulse.duration_us.toLong())
            json.endArray().endObject()
            if(i%10==0 || i==rows.lastIndex)progress(i+1)
        }
        json.endArray().endObject()
        json.flush()
        zip.closeEntry()
        zip.putNextEntry(ZipEntry("manifest.json"))
        val chosen=buildMap<String,Any> {
            put("mode",selection.mode)
            selection.from?.let{put("from",it.toString())}
            selection.through?.let{put("through",it.toString())}
            if(selection.mode=="dates"){put("by","last heard");put("timeZone",selection.zone.id)}
        }
        zip.write(StateFormat.gson.toJson(mapOf("format" to "kat-signal-group-v1","protocol" to protocol,
            "exported" to Instant.now().toString(),"app" to "KAT Mobile ${BuildConfig.VERSION_NAME}",
            "entriesByModulation" to byPath,"entriesByRxMode" to byMode,
            "selection" to chosen,"order" to "last heard, newest first",
            "entries" to rows.size,"receptions" to hits,"withoutPulses" to empty,
            "withRxGain" to withGain,"withoutRxGain" to rows.size-withGain,
            "units" to "Hz, microseconds, Unix milliseconds",
            "frequency" to "Heard frequency (tuned + measured offset, to the kHz), as in .sub and .fob; tunedFrequency is the receiver's.",
            "pulses" to "Signed microseconds, as .sub RAW_Data: positive while high, negative while low.",
            "notes" to "One record per saved entry. Repeats may share a waveform. source is the receiver (HackRF, RTL-SDR, Flipper, an import). rxGain describes the saved HackRF waveform (LNA/VGA in dB, AMP on/off) and is absent when unavailable, e.g. for other receivers. No IQ, GPS or decoded fields."
        )).toByteArray())
        zip.closeEntry()
    }
    return ExportStats(rows.size,hits,empty,withGain)
}

@Composable internal fun ExportGroupButton(protocol:String){
    // Saveable: the dialog must come back if the activity is recreated while the picker is open.
    var show by rememberSaveable(protocol){mutableStateOf(false)}
    TextButton({show=true},Modifier.testTag("export-group")){
        Icon(Icons.Outlined.FileDownload,null,Modifier.size(17.dp))
        Spacer(Modifier.width(5.dp))
        Text("Export group",color=Green)
    }
    if(show)GroupExportDialog(protocol,{show=false})
}

@Composable internal fun GroupExportDialog(protocol:String,close:()->Unit,delete:(()->Unit)?=null){
    val db=Hub.library ?: return
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val zone=remember{ZoneId.systemDefault()}
    val fmt=remember{DateTimeFormatter.ofPattern("dd MMM yyyy · HH:mm:ss")}
    var rows by remember{mutableStateOf<List<LibraryRow>?>(null)}
    // The selection is saveable: an export finished after the activity was recreated (dark mode, a
    // resize, low memory) must write what was chosen, not fall back to "All".
    var pdf by rememberSaveable{mutableStateOf(false)}
    var mode by rememberSaveable{mutableIntStateOf(0)}
    var start by rememberSaveable{mutableStateOf(LocalDate.now(zone))}
    var end by rememberSaveable{mutableStateOf(start)}
    var datesFromData by rememberSaveable{mutableStateOf(false)}
    val selected=rememberSaveable(saver=listSaver<SnapshotStateMap<String,Boolean>,String>(
        {it.keys.toList()},{ids->mutableStateMapOf<String,Boolean>().apply{ids.forEach{put(it,true)}}})){mutableStateMapOf()}
    var pendingUri by rememberSaveable{mutableStateOf<String?>(null)}
    var guide by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var result by remember{mutableStateOf<ExportStats?>(null)}
    var busy by remember{mutableStateOf(false)}
    var done by remember{mutableIntStateOf(0)}
    LaunchedEffect(protocol){
        try{
            val all=withContext(Dispatchers.IO){db.rows("live","",protocol,false,Int.MAX_VALUE)}
            if(!datesFromData){
                all.lastOrNull()?.let{start=groupDay(it.heard,zone)}
                all.firstOrNull()?.let{end=groupDay(it.heard,zone)}
                datesFromData=true
            }
            rows=all
        }catch(e:Exception){error=e.message ?: "Cannot read library"}
    }
    val filtered=remember(rows,start,end,mode){
        if(mode!=2)rows.orEmpty() else rows.orEmpty().filter{groupDay(it.heard,zone) in start..end}
    }
    val count=if(mode==1)selected.size else filtered.size
    fun export(uri:android.net.Uri){
        val chosen=if(mode==1)filtered.filter{selected.containsKey(it.id)} else filtered
        val selection=when(mode){1->GroupSelection("selected");2->GroupSelection("dates",start,end,zone);else->GroupSelection.All}
        busy=true;done=0;error=""
        scope.launch {
            var saved=false
            try{
                result=withContext(Dispatchers.IO){
                    checkNotNull(context.contentResolver.openOutputStream(uri,"wt")){"Cannot open destination"}.use{output->
                        val lookup:(String)->Capture?={ id -> ensureActive();db.get(id) }
                        check(chosen.size==count){"Some entries are no longer available. Reopen this group."}
                        if(pdf) writeGroupPdf(protocol,chosen,output,lookup,selection){done=it}
                        else writeSignalGroup(protocol,chosen,output,lookup,selection){done=it}
                    }
                }
                saved=true
            }catch(e:CancellationException){throw e}
            catch(e:Exception){error="Export failed; nothing was saved. "+(e.message ?: "Check storage.")}
            finally{
                busy=false
                // A failed or interrupted export (the vault locking, the dialog closing) leaves a
                // partial document: remove it, even while cancelled.
                if(!saved)withContext(NonCancellable+Dispatchers.IO){
                    runCatching{android.provider.DocumentsContract.deleteDocument(context.contentResolver,uri)}
                }
            }
        }
    }
    // Only store the result in callbacks. A remembered function reference can retain
    // the initial empty selection, even after the library has loaded. Resolve the
    // current selection in composition, also when returning after recreation.
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){
        pendingUri=it?.toString()
    }
    val pdfPicker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")){
        pendingUri=it?.toString()
    }
    LaunchedEffect(rows,pendingUri){
        val uri=pendingUri ?: return@LaunchedEffect
        if(rows==null)return@LaunchedEffect
        pendingUri=null
        export(android.net.Uri.parse(uri))
    }
    fun date(current:LocalDate,update:(LocalDate)->Unit){
        DatePickerDialog(context,{_,y,m,d->update(LocalDate.of(y,m+1,d))},
            current.year,current.monthValue-1,current.dayOfMonth).show()
    }
    AlertDialog(onDismissRequest={if(!busy)close()},containerColor=Panel.copy(alpha=1f),
        title={Text("Export signal group",color=Green,fontWeight=FontWeight.Bold,fontSize=20.sp)},
        text={Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(7.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(protocol.ifBlank{"Unknown"},modifier=Modifier.weight(1f),color=Cyan,fontWeight=FontWeight.Bold)
                if(!busy)TextButton({guide=!guide}){Text(if(guide)"Back" else "Guide")}
            }
            val saved=result
            when{
                guide->GroupExportGuide()
                saved!=null->{
                    Text(if(pdf)"PDF saved" else "ZIP saved",color=Green,fontWeight=FontWeight.Bold)
                    Text("${saved.entries} entries · ${saved.hits} receptions")
                    Text("HackRF gain saved for ${saved.withGain} of ${saved.entries} entries",color=Cyan)
                    if(!pdf && saved.empty>0)Text("${saved.empty} entries had no stored pulses.",color=Dim)
                }
                busy->{
                    LinearProgressIndicator(progress={done.toFloat()/count.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth())
                    Text("Writing $done / $count · Keep this screen open")
                }
                rows!=null->{
                    Text("${rows!!.size} entries · ${rows!!.sumOf{it.hits}} receptions",fontSize=13.sp,color=Dim)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                        listOf("All","Select","Dates").forEachIndexed{i,label->
                            FilterChip(mode==i,{mode=i},label={Text(label,fontSize=12.sp)},modifier=Modifier.testTag("group-mode-$i"))
                        }
                    }
                    if(mode==1){
                        LazyColumn(Modifier.heightIn(max=205.dp)){
                            items(filtered,key={it.id}){r->
                                val checked=selected.containsKey(r.id)
                                Row(Modifier.fillMaxWidth().clickable{
                                    if(checked)selected.remove(r.id) else selected[r.id]=true
                                }.padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                                    Checkbox(checked,null)
                                    Spacer(Modifier.width(8.dp))
                                    Column{
                                        Text(fmt.format(Instant.ofEpochMilli(r.heard).atZone(zone)),fontSize=12.sp)
                                        Text(mhzLabel(r.frequency)+" MHz · ×"+r.hits,color=Cyan,fontSize=12.sp)
                                        if(r.paths.isNotBlank()) Text(r.paths,color=Dim,fontSize=12.sp)
                                    }
                                }
                            }
                        }
                    }
                    if(mode==2){
                        Text("Last heard · local dates, inclusive",fontSize=12.sp,color=Dim)
                        OutlinedButton({date(start){start=it}},Modifier.fillMaxWidth()){Text("From   $start")}
                        OutlinedButton({date(end){end=it}},Modifier.fillMaxWidth()){Text("Through   $end")}
                        if(start>end)Text("Start must be on or before end.",color=MaterialTheme.colorScheme.error)
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        FilterChip(!pdf,{pdf=false},{Text("ZIP")},Modifier.weight(1f))
                        FilterChip(pdf,{pdf=true},{Text("PDF")},Modifier.weight(1f).testTag("group-pdf"))
                    }
                    Text(if(pdf) "PDF · Mode, path, frequency, last heard, repeats and gain. No waveforms."
                         else "ZIP · Pulses, mode, path, frequency, timing, repeats and available gain. No IQ or GPS.",
                         fontSize=13.sp,color=Dim)
                    if(delete!=null)TextButton(delete,Modifier.testTag("group-delete")){
                        Text("Delete group…",color=MaterialTheme.colorScheme.error)
                    }
                }
                error.isEmpty()->CircularProgressIndicator()
            }
            if(error.isNotEmpty())Text(error,color=MaterialTheme.colorScheme.error)
        }},
        confirmButton={if(!busy && !guide && result==null)Button({
            val safe=protocol.replace(Regex("[^a-zA-Z0-9_-]+"),"-").take(48)
            if(pdf) pdfPicker.launch("KAT-$safe-$count.pdf") else picker.launch("KAT-$safe-$count.zip")
        },enabled=count>0,modifier=Modifier.testTag("save-group")){Text(if(pdf)"Export PDF · $count" else "Export ZIP · $count")}},
        dismissButton={if(!busy)TextButton(close){Text(if(result==null)"Cancel" else "Done")}})
}

@Composable internal fun GroupExportGuide(){
        Text("In Signals, hold a protocol group or open it and tap Export group. This works for Unknown too. If groups are hidden, enable Group by protocol in Display. All reads the entire visible group from the Signals library, including entries beyond Show more and the recent session limit. Select lets you mark individual entries. Dates uses the last reception of each entry, including both local dates.")
        Text("Stop RX first for a stable set. Choose PDF for a readable report or ZIP for data. Keep the screen open until the export finishes. The ZIP contains captures.json and manifest.json for offline analysis. Each entry has its stored pulse train if available, frequency, the receiver it came from, modulation, timestamps and repeat count. Merged repeats may share one waveform. No GPS, decoded fields or IQ samples are included. Waveforms and times may still be sensitive. Export recent session remains separate and ignores the protocol filter.")
        Text("Mode → path shows the saved setting and the actual receive path. AUTO → FM means both paths were enabled and FM produced this entry. Manual AM and AUTO stay separate even for the same signal. Legacy entries may lack mode information.")
        Text("IQ reports show the recording setting. A raw IQ file may contain many signals. For offline detections, the mode describes analysis. The group ZIP keeps modulation and adds rxMode when available.")
        Text("New HackRF recordings include rxGain with LNA and VGA in dB and AMP on or off. It describes the saved waveform, even if later repeats used different gains. Older entries and other receivers may lack this field. Check manifest.json for coverage. Missing gain does not mean zero or AMP off.")
        Text("For full IQ samples, use Record IQ and share the recording from Archive. The group ZIP is for analysis, not session restore.")
}
