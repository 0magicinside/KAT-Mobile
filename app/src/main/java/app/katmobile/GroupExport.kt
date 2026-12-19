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

// Use an explicit allow list. Capture can include GPS, imported metadata and decoded data.
internal fun writeSignalGroup(protocol:String, rows:List<LibraryRow>, stream:OutputStream,
    get:(String)->Capture?, progress:(Int)->Unit={}):ExportStats {
    require(rows.isNotEmpty()){"No records selected"}
    var hits=0L
    var empty=0
    var withGain=0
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
                .name("frequency").value(c.frequency).name("modulation").value(c.modulation)
                .name("repeats").value(repeats.toLong())
            c.offsetHz?.takeIf{it.isFinite()}?.let{json.name("offsetHz").value(it)}
            c.rxGain?.let { gain ->
                withGain++
                json.name("rxGain").beginObject()
                    .name("lnaDb").value(gain.lnaDb.toLong())
                    .name("vgaDb").value(gain.vgaDb.toLong())
                    .name("amp").value(gain.amp).endObject()
            }
            json.name("pulses").beginArray()
            for(pulse in c.pulses){
                json.beginObject().name("level").value(pulse.level)
                    .name("duration_us").value(pulse.duration_us.toLong()).endObject()
            }
            json.endArray().endObject()
            if(i%10==0 || i==rows.lastIndex)progress(i+1)
        }
        json.endArray().endObject()
        json.flush()
        zip.closeEntry()
        zip.putNextEntry(ZipEntry("manifest.json"))
        zip.write(StateFormat.gson.toJson(mapOf("format" to "kat-signal-group-v1","protocol" to protocol,
            "entries" to rows.size,"receptions" to hits,"withoutPulses" to empty,
            "withRxGain" to withGain,"withoutRxGain" to rows.size-withGain,
            "units" to "Hz, microseconds, Unix milliseconds","dateFilter" to "last heard",
            "notes" to "One record per saved entry. Repeats may share a waveform. rxGain describes the saved HackRF waveform (LNA/VGA in dB, AMP on/off). Absent when unavailable. No IQ, GPS or decoded fields."
        )).toByteArray())
        zip.closeEntry()
    }
    return ExportStats(rows.size,hits,empty,withGain)
}

@Composable internal fun ExportGroupButton(protocol:String){
    var show by remember(protocol){mutableStateOf(false)}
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
    var mode by remember{mutableIntStateOf(0)}
    var start by remember{mutableStateOf(LocalDate.now(zone))}
    var end by remember{mutableStateOf(start)}
    val selected=remember{mutableStateMapOf<String,Boolean>()}
    var guide by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var result by remember{mutableStateOf<ExportStats?>(null)}
    var busy by remember{mutableStateOf(false)}
    var done by remember{mutableIntStateOf(0)}
    LaunchedEffect(protocol){
        try{
            val all=withContext(Dispatchers.IO){db.rows("live","",protocol,false,Int.MAX_VALUE)}
            all.lastOrNull()?.let{start=groupDay(it.heard,zone)}
            all.firstOrNull()?.let{end=groupDay(it.heard,zone)}
            rows=all
        }catch(e:Exception){error=e.message ?: "Cannot read library"}
    }
    val filtered=remember(rows,start,end,mode){
        if(mode!=2)rows.orEmpty() else rows.orEmpty().filter{groupDay(it.heard,zone) in start..end}
    }
    val count=if(mode==1)selected.size else filtered.size
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->
        if(uri==null)return@rememberLauncherForActivityResult
        val chosen=if(mode==1)filtered.filter{selected.containsKey(it.id)} else filtered
        busy=true;done=0;error=""
        scope.launch {
            try{
                result=withContext(Dispatchers.IO){
                    val output=checkNotNull(context.contentResolver.openOutputStream(uri,"wt")){"Cannot open destination"}
                    writeSignalGroup(protocol,chosen,output,{id->ensureActive();db.get(id)}){done=it}
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){error="Export incomplete. Discard this ZIP. "+(e.message ?: "Check storage.")}
            finally{busy=false}
        }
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
                    Text("ZIP saved",color=Green,fontWeight=FontWeight.Bold)
                    Text("${saved.entries} entries · ${saved.hits} receptions")
                    Text("HackRF gain saved for ${saved.withGain} of ${saved.entries} entries",color=Cyan)
                    if(saved.empty>0)Text("${saved.empty} entries had no stored pulses.",color=Dim)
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
                    Text("ZIP · pulses, frequency, timing, repeats and available HackRF gain (LNA, VGA, AMP). No IQ or GPS. Treat waveforms as private.",fontSize=13.sp,color=Dim)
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
            picker.launch("KAT-$safe-$count.zip")
        },enabled=count>0,modifier=Modifier.testTag("save-group")){Text("Export ZIP · $count")}},
        dismissButton={if(!busy)TextButton(close){Text(if(result==null)"Cancel" else "Done")}})
}

@Composable internal fun GroupExportGuide(){
        Text("In Signals, hold a protocol group or open it and tap Export group. This works for Unknown too. If groups are hidden, enable Group by protocol in Display. All reads the entire visible group from the Signals library, including entries beyond Show more and the recent session limit. Select lets you mark individual entries. Dates uses the last reception of each entry, including both local dates.")
        Text("Stop RX first for a stable set. Export ZIP opens the Android file picker. Keep the screen open until ZIP saved. The archive contains captures.json and manifest.json for offline analysis. Each entry has its stored pulse train if available, frequency, modulation, timestamps and repeat count. Merged repeats may share one waveform. No GPS, decoded fields or IQ samples are included. Waveforms and times may still be sensitive. Export recent session remains separate and ignores the protocol filter.")
        Text("New HackRF recordings include rxGain with LNA and VGA in dB and AMP on or off. It describes the saved waveform, even if later repeats used different gains. Older entries and other receivers may lack this field. Check manifest.json for coverage. Missing gain does not mean zero or AMP off.")
        Text("For full IQ samples, use Record IQ and share the recording from Archive. The group ZIP is for analysis, not session restore.")
}
