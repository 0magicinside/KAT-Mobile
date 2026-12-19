package app.katmobile

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.kat.pocket.BleLink
import io.kat.pocket.Wire
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream

internal data class SdEntry(val name:String,val directory:Boolean)
internal object BleFiles {
    fun list(link:BleLink,path:String):List<SdEntry> {
        val files=mutableListOf<SdEntry>()
        link.rpc.storage(7,8,path){raw->
            val f=Wire.fields(raw)
            val name=Wire.data(f,2).toString(Charsets.UTF_8)
            val dir=Wire.number(f,1)==1L
            if(name.isNotBlank() && name !in listOf(".","..") && '/' !in name && (dir || name.endsWith(".sub",true)))
                files.add(SdEntry(name,dir))
        }
        return files.sortedWith(compareByDescending<SdEntry>{it.directory}.thenBy{it.name.lowercase()})
    }
    fun read(link:BleLink,path:String):Capture {
        val out=ByteArrayOutputStream()
        link.rpc.storage(9,10,path){out.write(Wire.data(Wire.fields(it),4))}
        return parse(out.toString("UTF-8"))
    }
    fun parse(text:String):Capture {
        val fields=text.lineSequence().filter { ':' in it }.map { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
        val header=fields.filter{it.first!="RAW_Data"}.toMap()
        require(header["Filetype"]=="Flipper SubGhz RAW File" && header["Protocol"]=="RAW"){"Choose a Flipper RAW SUB file"}
        val hz=requireNotNull(header["Frequency"]?.toLongOrNull()?.takeIf{it>0}){"Missing frequency"}
        val pulses=ArrayList<Pulse>()
        val token=Regex("\\S+")
        fields.filter{it.first=="RAW_Data"}.forEach { (_,line)->
            token.findAll(line).forEach {
                val v=it.value.toInt()
                require(v!=0 && v!=Int.MIN_VALUE && pulses.size<200000){"Invalid or oversized pulse list"}
                pulses.add(Pulse(v>0,kotlin.math.abs(v)))
            }
        }
        require(pulses.isNotEmpty()){"No RAW pulses"}
        val preset=header["Preset"].orEmpty()
        val modulation=when {preset.contains("Ook",true)->"AM";preset.contains("2FSK",true)->"FM";else->"Unspecified"}
        val match=ProtocolRecognizer().identifyTiming(pulses,modulation)
        return Capture(frequency=hz,modulation=modulation,protocol=match?.name ?: "Unknown",
            recognition=match?.evidence.orEmpty(),source="Flipper SD",pulses=pulses)
    }
}

@SuppressLint("MissingPermission")
@Composable internal fun SdBrowser(radioBusy:Boolean,close:()->Unit){
    val ctx=LocalContext.current
    var allowed by remember {mutableStateOf(android.os.Build.VERSION.SDK_INT<31 || ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)==android.content.pm.PackageManager.PERMISSION_GRANTED)}
    val permission=androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()){allowed=it}
    val devices=remember(allowed) { runCatching {ctx.getSystemService(BluetoothManager::class.java).adapter.bondedDevices.filter{it.name.orEmpty().contains("Flipper",true)}}.getOrDefault(emptyList()) }
    var chosen by remember{mutableStateOf<BluetoothDevice?>(null)}
    var path by remember{mutableStateOf("/ext")}
    var file by remember{mutableStateOf(false)}
    var entries by remember{mutableStateOf(emptyList<SdEntry>())}
    var capture by remember{mutableStateOf<Capture?>(null)}
    var status by remember{mutableStateOf("Exit Remote on the Flipper, then select a paired device.")}
    var page by remember{mutableIntStateOf(0)}
    var sd by remember { mutableStateOf(false) }
    var localUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val picker=androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ){ uri -> if(uri!=null){sd=false;chosen=null;entries=emptyList();localUri=uri;retry++} }
    val link=remember(chosen,retry,sd){if(sd && chosen!=null) BleLink(ctx.applicationContext) else null}
    DisposableEffect(link){onDispose{link?.close()}}
    var connected by remember(link){mutableStateOf(false)}
    LaunchedEffect(link){
        val target=chosen ?: return@LaunchedEffect
        val connection=link ?: return@LaunchedEffect
        status="Connecting to Flipper SD…"
        try{withContext(Dispatchers.IO){connection.open(target)};connected=true}
        catch(e:CancellationException){throw e}
        catch(e:Exception){status=e.message ?: "Could not connect to Flipper SD"}
    }
    LaunchedEffect(localUri,retry,sd){
        val uri=localUri ?: return@LaunchedEffect
        if(sd)return@LaunchedEffect
        capture=null;page=0;status="Opening file…"
        try{
            capture=withContext(Dispatchers.IO){
                requireNotNull(ctx.contentResolver.openInputStream(uri)).use{input->
                    val output=ByteArrayOutputStream()
                    val chunk=ByteArray(8192)
                    while(true){
                        val n=input.read(chunk)
                        if(n<0)break
                        require(output.size()+n<=4*1024*1024){"File exceeds the 4 MB preview limit"}
                        output.write(chunk,0,n)
                    }
                    BleFiles.parse(output.toString("UTF-8")).copy(source="Phone file")
                }
            }
            status="Phone · RAW waveform"
        }catch(e:CancellationException){throw e}catch(e:Exception){status=e.message ?: "Could not open phone file"}
    }
    var failed by remember(link,path){mutableStateOf(false)}
    LaunchedEffect(connected,link,path){
        val connection=link ?: return@LaunchedEffect
        if(!connected)return@LaunchedEffect
        status="Reading…";entries=emptyList();capture=null;page=0
        try{
            val result=withContext(Dispatchers.IO){
                if(file) emptyList<SdEntry>() to BleFiles.read(connection,path) else BleFiles.list(connection,path) to null
            }
            entries=result.first;capture=result.second;status=path
        }catch(e:CancellationException){throw e}catch(e:Exception){failed=true;status=e.message ?: "Storage unavailable"}
    }
    AlertDialog(onDismissRequest=close,title={Text("RAW files",fontFamily=MeterFont)},text={Column{
        Row{
            TextButton(onClick={picker.launch(arrayOf("*/*"))}){Text("Open from phone")}
            TextButton(enabled=!radioBusy,onClick={sd=true;localUri=null;capture=null;path="/ext";file=false;status="Return the Flipper to its home screen, then select a device."}){Text("Flipper SD")}
        }
        if(radioBusy)Text("To use Flipper SD, disconnect Remote and return the Flipper to its home screen.",color=Dim)
        if(sd || localUri!=null)Text(status)
        if(sd && !allowed)TextButton(onClick={permission.launch(android.Manifest.permission.BLUETOOTH_CONNECT)}){Text("Allow Nearby devices")}
        if(sd && chosen==null){devices.forEach{TextButton(onClick={chosen=it}){Text(it.name)}};if(devices.isEmpty())Text("Pair your Flipper and allow Nearby devices first.")}
        if(sd && chosen!=null && (!connected || failed))TextButton(onClick={retry++}){Text("Retry connection")}
        LazyColumn(Modifier.heightIn(max=300.dp)){items(entries){entry->TextButton(onClick={file=!entry.directory;path+="/"+entry.name}){Text(entry.name+if(entry.directory) "/" else "")}}}
        capture?.let{c->
            val start=page*160
            val span=remember(c){c.pulses.minOf{it.duration_us} to c.pulses.maxOf{it.duration_us}}
            HorizontalDivider()
            Text(c.protocol,color=signalColor(c.protocol),style=MaterialTheme.typography.titleLarge)
            Text("${c.frequency/1e6} MHz  ·  ${c.modulation}  ·  ${c.source}",fontFamily=MeterFont)
            Text("${c.pulses.size} pulses  ·  ${"%.2f".format(c.durationUs/1000.0)} ms")
            Text("Pulse widths ${span.first}–${span.second} µs",color=Dim)
            Text(c.recognition.ifBlank{"No timing match in the file analyzer."},color=Dim)
            PulsePlot(c.copy(pulses=c.pulses.drop(start).take(160)),Modifier.fillMaxWidth().height(94.dp))
            Text("Pulses ${start+1}–${minOf(start+160,c.pulses.size)}")
            Row{TextButton(enabled=page>0,onClick={page--}){Text("Previous")};TextButton(enabled=start+160<c.pulses.size,onClick={page++}){Text("Next")}}
        }
    }},dismissButton={if(sd && path!="/ext")TextButton(onClick={file=false;path=path.substringBeforeLast('/')}){Text("Up")}},confirmButton={TextButton(onClick=close){Text("Close")}})
}
