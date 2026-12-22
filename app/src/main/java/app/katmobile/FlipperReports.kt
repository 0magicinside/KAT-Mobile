package app.katmobile

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.google.gson.Gson
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

internal data class ReceptionReport(val time:Long, val transport:String, val protocol:String,
    val tunedHz:Long, val modulation:String, val pulseCount:Int?, val durationUs:Long?, val peakDbm:Int?, val lampUs:List<Int>?=null, val fileName:String?=null, val createdAt:Long?=null) {
    fun summary() = "$transport · $protocol · " + (pulseCount?.let { "$it pulses · $durationUs µs" } ?: "pulse timings unavailable")
}

/** Some USB bursts contain repeated frames plus receiver noise. Keep only a measured reference frame. */
internal fun Capture.measuredReferenceLampFrame():List<Int>? {
    if(!protocol.startsWith("Princeton")) return null
    if(pulses.isEmpty()) return confirmedLampPulses(edgePreview?.ledUs.orEmpty())?.map{it.duration_us}
    for(end in 49 until pulses.size) {
        if(pulses[end].level || pulses[end].duration_us<3000) continue
        val frame=pulses.subList(end-49,end+1)
        if(!frame.withIndex().all{(i,p)->p.level==(i%2==0)}) continue
        val times=frame.map{it.duration_us}
        if(confirmedLampPulses(times)!=null) return times
    }
    return null
}

internal data class ExportNaming(val prefix:String, val timestamp:Boolean) {
    fun name(transport:String, time:Long, suffix:String, ext:String):String {
        val base=prefix.take(40).map{if(it.isLetterOrDigit() || it in " -_") it else '_'}.joinToString("").trim().ifBlank{"KAT"}
        val date=if(timestamp) java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss",java.util.Locale.US).format(java.util.Date(time))+"-" else ""
        return "$base-$transport-$date$suffix$ext"
    }
}

internal object FlipperReports {
    private val gson = Gson()
    private data class Write(val report:ReceptionReport, val folder:String, val test:Boolean, val naming:ExportNaming)
    private val writes = Channel<Write>(32)
    val status = MutableStateFlow("No receptions exported yet")
    val recent = MutableStateFlow<List<ReceptionReport>>(emptyList())
    val armed = MutableStateFlow(false)
    val lastFile = MutableStateFlow<Uri?>(null)
    private lateinit var app:Context
    private val prefs get() = app.getSharedPreferences("flipper_reports",Context.MODE_PRIVATE)
    var enabled:Boolean
        get() = prefs.getBoolean("enabled",false)
        set(value) { prefs.edit().putBoolean("enabled",value).apply() }
    var folder:String
        get() = prefs.getString("folder","").orEmpty()
        set(value) { prefs.edit().putString("folder",value).apply() }

    var prefix:String
        get() = prefs.getString("prefix","KAT") ?: "KAT"
        set(value) { prefs.edit().putString("prefix",value).apply() }
    var timestamp:Boolean
        get() = prefs.getBoolean("timestamp",true)
        set(value) { prefs.edit().putBoolean("timestamp",value).apply() }

    fun init(context:Context) {
        if(::app.isInitialized) return
        app=context.applicationContext
        recent.value=runCatching { gson.fromJson(prefs.getString("recent","[]"),Array<ReceptionReport>::class.java).toList() }.getOrDefault(emptyList())
        if(recent.value.isNotEmpty()) status.value="Last export · "+recent.value.first().summary()
        CoroutineScope(SupervisorJob()+Dispatchers.IO).launch {
            for(job in writes) {
                runCatching { writeReport(job) }.onSuccess { (name,uri) ->
                    recent.value=(listOf(job.report.copy(fileName=name,createdAt=System.currentTimeMillis()))+recent.value).take(24)
                    // Not beside the sealed copy of these preferences: the next unlock compares the two.
                    if(!AppLock.locked)prefs.edit().putString("recent",gson.toJson(recent.value)).apply()
                    status.value=(if(job.test) "Test passed" else "Saved")+" · "+name
                    // Publish completion only once the matching status is available.
                    lastFile.value=uri
                }.onFailure { status.value="Export failed: "+it.message }
            }
        }
    }
    fun accept(c:Capture) {
        if(!::app.isInitialized || (!enabled && !armed.value) || c.protocol.isBlank() || c.protocol.equals("Unknown",true)) return
        val transport=when(c.source) { "Pocket BLE live"->"Bluetooth"; RadioKind.FLIPPER.label->"USB"; else->return }
        val preview=c.edgePreview?.ledUs.orEmpty()
        val count=if(c.pulses.isNotEmpty()) c.pulses.size else preview.size
        val duration=if(c.pulses.isNotEmpty()) c.durationUs else preview.sumOf{it.toLong()}
        val lamp=c.measuredReferenceLampFrame()
        val report=ReceptionReport(c.time,transport,c.protocol,c.frequency,c.modulation,count.takeIf{it>0},duration.takeIf{count>0},c.recentPeakDbm?:c.edgePreview?.peak,lamp)
        if(writes.trySend(Write(report,folder,armed.value,ExportNaming(prefix,timestamp))).isSuccess) armed.value=false
        else status.value="Export queue full; this reception was not exported"
    }
    private fun writeReport(job:Write):Pair<String,Uri> {
        val r=app.contentResolver
        val lamp=job.report.lampUs
        val sub=lamp?.let{times->StateFormat.rawSub(Capture(frequency=job.report.tunedHz,modulation=job.report.modulation,pulses=times.mapIndexed{i,t->Pulse(i%2==0,t)}))}
        val ext=if(sub==null) ".json" else ".sub"
        val mime=if(sub==null) "application/json" else "application/octet-stream"
        val name=job.naming.name(job.report.transport,job.report.time,UUID.randomUUID().toString().take(8),ext)
        val downloads=job.folder.isBlank()
        val uri=if(downloads) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) error("Choose a folder first")
            r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply{
                put(MediaStore.MediaColumns.DISPLAY_NAME,name)
                put(MediaStore.MediaColumns.MIME_TYPE,mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH,"Download/KAT-Flipper")
                put(MediaStore.MediaColumns.IS_PENDING,1)
            })
        } else {
            val tree=Uri.parse(job.folder)
            DocumentsContract.createDocument(r,DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree)),mime,name)
        } ?: error("Cannot create output file")
        try {
            (r.openOutputStream(uri)?:error("Cannot open output file")).bufferedWriter().use{it.write(sub ?: gson.toJson(job.report))}
            if(downloads) check(r.update(uri,ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)>0)
        } catch(e:Exception) {
            runCatching{if(downloads) r.delete(uri,null,null) else DocumentsContract.deleteDocument(r,uri)}
            throw e
        }
        val displayName=runCatching{
            r.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())it.getString(0) else null}
        }.getOrNull()
        return (displayName ?: name) to uri
    }
}

@Composable internal fun ReportSettings() {
    val ctx=LocalContext.current
    val reports=FlipperReports
    var enabled by remember { mutableStateOf(reports.enabled) }
    var folder by remember { mutableStateOf(reports.folder) }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null) runCatching {
            val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            ctx.contentResolver.takePersistableUriPermission(uri,flags)
            val old=folder
            reports.folder=uri.toString()
            folder=reports.folder
            if(old.isNotEmpty() && old!=folder) runCatching{ctx.contentResolver.releasePersistableUriPermission(Uri.parse(old),flags)}
        }.onFailure{reports.status.value="Folder unavailable: "+it.message}
    }
    Toggle("Auto-export known Flipper receptions",enabled,true){enabled=it;reports.enabled=it}
    Text("Known receptions: JSON · Matched LED waveform: SUB · "+(if(folder.isBlank()) "Downloads/KAT-Flipper" else Uri.parse(folder).lastPathSegment.orEmpty()))
    var prefix by remember { mutableStateOf(reports.prefix) }
    var timestamp by remember { mutableStateOf(reports.timestamp) }
    OutlinedTextField(value=prefix,onValueChange={prefix=it.take(40);reports.prefix=prefix},
        label={Text("File name prefix")},singleLine=true,modifier=Modifier.fillMaxWidth())
    Toggle("Include date and time in file names",timestamp,true){timestamp=it;reports.timestamp=it}
    val previewTime=remember{System.currentTimeMillis()}
    Text("Example: "+ExportNaming(prefix,timestamp).name("USB",previewTime,"a1b2c3d4",".sub"))
    val armed by reports.armed.collectAsState()
    Row {
        TextButton(onClick={picker.launch(null)}){Text("Choose folder")}
        TextButton(onClick={reports.armed.value=!armed}){Text(if(armed)"Cancel test" else "Test export")}
    }
    val status by reports.status.collectAsState()
    Text(if(armed)"Waiting for the next known Flipper reception" else status)
    val file by reports.lastFile.collectAsState()
    file?.let{uri->TextButton(onClick={
        val view=Intent(Intent.ACTION_VIEW).setDataAndType(uri,ctx.contentResolver.getType(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching{ctx.startActivity(Intent.createChooser(view,"Open exported file"))}.onFailure{reports.status.value="Open failed: "+it.message}
    }){Text("Open exported file")}}
    val rows by reports.recent.collectAsState()
    var showFiles by remember { mutableStateOf(false) }
    if(rows.isNotEmpty()) TextButton(onClick={showFiles=true}){Text("Recent exported files")}
    if(showFiles) AlertDialog(onDismissRequest={showFiles=false},title={Text("Recent exported files")},text={
        androidx.compose.foundation.lazy.LazyColumn { items(rows.size){i->
            val row=rows[i]
            Column {
                Text(row.fileName ?: "Earlier export · name unavailable")
                val instant=row.createdAt ?: row.time
                val caption=if(row.createdAt!=null) "Created" else "Received"
                Text("$caption · "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(instant)),style=MaterialTheme.typography.bodySmall)
                Text(row.summary(),style=MaterialTheme.typography.bodySmall)
            }
        }}
    },confirmButton={TextButton(onClick={showFiles=false}){Text("Close")}})
    var choosing by remember { mutableStateOf(false) }
    var first by remember { mutableStateOf<ReceptionReport?>(null) }
    var second by remember { mutableStateOf<ReceptionReport?>(null) }
    var slot by remember { mutableIntStateOf(0) }
    TextButton(onClick={choosing=true;slot=0},enabled=rows.size>=2){Text("Compare two receptions")}
    if(choosing) AlertDialog(onDismissRequest={choosing=false},title={Text(if(slot==0)"Select first reception" else "Select second reception")},text={
        androidx.compose.foundation.lazy.LazyColumn { items(rows.size){i->
            val r=rows[i]
            TextButton(enabled=slot==0 || r!=first,onClick={
                if(slot==0){first=r;second=null;slot=1}else{second=r;choosing=false}
            }){Text(listOfNotNull(r.fileName,java.text.DateFormat.getTimeInstance().format(java.util.Date(r.time))+" · "+r.summary()).joinToString("\n"))}
        }}
    },confirmButton={TextButton(onClick={choosing=false}){Text("Close")}})
    if(first!=null && second!=null) {
        listOf(first!!,second!!).forEach{Text(it.summary()+" · "+it.tunedHz+" Hz · "+it.modulation+(it.peakDbm?.let{p->" · $p dBm"}?:""))}
        val selected=listOf(first!!,second!!)
        val waves by produceState<List<List<Pulse>>>(emptyList(),first,second) {
            value=withContext(Dispatchers.IO){selected.map{report->
                runCatching{Hub.library?.comparisonPulses(report).orEmpty()}.getOrDefault(emptyList()).ifEmpty {
                    report.lampUs.orEmpty().mapIndexed{i,t->Pulse(i%2==0,t)}
                }
            }}
        }
        if(waves.size==2 && waves.all{it.isNotEmpty()}) {
            Text("Measured pulses · first in cyan, second in green")
            androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(androidx.compose.ui.unit.Dp(88f))){
                val span=waves.maxOf{row->row.sumOf{it.duration_us.toLong()}}.coerceAtLeast(1).toFloat()
                waves.forEachIndexed{row,wave->
                    val ink=if(row==0) androidx.compose.ui.graphics.Color.Cyan else androidx.compose.ui.graphics.Color.Green
                    var x=0f
                    wave.forEachIndexed{i,pulse->
                        val next=x+pulse.duration_us/span*size.width
                        val base=size.height*(0.40f+row*0.5f)
                        val y=if(pulse.level) base-size.height*0.28f else base
                        drawLine(ink,androidx.compose.ui.geometry.Offset(x,y),androidx.compose.ui.geometry.Offset(next,y),2f)
                        if(i>0 && wave[i-1].level!=pulse.level)drawLine(ink,androidx.compose.ui.geometry.Offset(x,base),androidx.compose.ui.geometry.Offset(x,base-size.height*0.28f),2f)
                        x=next
                    }
                }
            }
        } else if(waves.size==2) Text("Saved pulse timings unavailable for one or both receptions.")
        val a=first!!.durationUs;val b=second!!.durationUs
        if(a!=null && b!=null) Text("Duration difference (second − first): "+(b-a)+" µs")
    }
}
