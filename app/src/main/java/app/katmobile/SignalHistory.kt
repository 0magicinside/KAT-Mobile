package app.katmobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class Reception(val time:Long,val protocol:String,val source:String,val frequencyHz:Long,
    val modulation:String,val peakDbm:Int?,val pulseCount:Int,val durationUs:Long,val pulses:List<Pulse>,val rxMode:String?=null)

private fun Reception.waveform(preset:String)=Capture(time=time,protocol=protocol,frequency=frequencyHz,
    modulation=modulation,rxMode=rxMode,source=source,pulses=pulses,subPreset=preset)

internal fun Capture.commandKey():String? {
    if(protocol.isBlank() || protocol.equals("Unknown",true))return null
    val command=when {
        serial.isNotBlank() && button.isNotBlank() -> "serial/$serial/$button"
        else -> {
            val data=runCatching { JsonParser.parseString(decode).asJsonObject.get("data")?.asString }.getOrNull()
            if(!data.isNullOrBlank()) "data/$data"
            else {
                val times=edgePreview?.ledUs ?: return null
                if(!protocol.equals("Princeton",true) || times.size!=50)return null
                "pwm/"+(0 until 48 step 2).joinToString(""){if(times[it]>times[it+1])"1" else "0"}
            }
        }
    }
    return "$protocol/$modulation/$command"
}

@Composable internal fun storedName(prefs:SharedPreferences,key:String):String{
    var value by remember(prefs,key){mutableStateOf(prefs.getString(key,"").orEmpty())}
    DisposableEffect(prefs,key){
        val listener=SharedPreferences.OnSharedPreferenceChangeListener { _,changed ->
            if(changed==key)value=prefs.getString(key,"").orEmpty()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose{prefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    return value
}

@Composable internal fun CommandName(c:Capture){
    val key=remember(c){c.commandKey()} ?: return
    val name=storedName(LocalContext.current.getSharedPreferences("command_names",Context.MODE_PRIVATE),key)
    if(name.isNotBlank())Text(name,color=Cyan)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun SignalHistory(c:Capture,onChange:(Capture?)->Unit){
    val key=remember(c){c.commandKey()}
    if(key!=null){
        val prefs=LocalContext.current.getSharedPreferences("command_names",Context.MODE_PRIVATE)
        val name=storedName(prefs,key)
        var editing by remember(key){mutableStateOf(false)}
        var draft by remember(name){mutableStateOf(name)}
        if(editing){
            OutlinedTextField(draft,{draft=it.take(80)},label={Text("Command label")},singleLine=true)
            Row{
                TextButton(onClick={
                    prefs.edit().apply{if(draft.isBlank())remove(key) else putString(key,draft.trim())}.apply()
                    editing=false
                }){Text("Save")}
                TextButton(onClick={editing=false}){Text("Cancel")}
            }
        }else TextButton(onClick={draft=name;editing=true}){Text(name.ifBlank{"Remember label"})}
    }
    var opened by rememberSaveable(c.id){mutableStateOf(false)}
    OutlinedButton(onClick={opened=!opened}){Text(if(opened)"Hide receptions" else "Show receptions · ×${c.repeats}")}
    if(!opened)return
    val db=Hub.library ?: return
    val pages=remember(c.id){mutableStateListOf(Long.MAX_VALUE)}
    val cursor=pages.last()
    var pending by remember(c.id){mutableStateOf<Pair<Long,String>?>(null)}
    var refresh by remember(c.id){mutableIntStateOf(0)}
    Text("Hold a time to delete one reception",color=Dim)
    pending?.let{(seq,stamp)->
        AlertDialog(onDismissRequest={pending=null},title={Text("Delete this reception?")},
            text={Text("${c.protocol} · $stamp\n"+if(c.repeats==1)"This is the last reception. The signal will be removed." else "Only this time entry will be removed permanently. The original signal and exported files stay unchanged.")},
            confirmButton={TextButton(onClick={
                pending=null
                runCatching { Hub.deleteReception(c.id,seq) }.onSuccess { updated->
                    pages.clear();pages.add(Long.MAX_VALUE);refresh++
                    onChange(updated)
                }.onFailure{Hub.notice.value="Reception unavailable. Reopen the signal."}
            }){Text("Delete reception",color=MaterialTheme.colorScheme.error)}},
            dismissButton={TextButton(onClick={pending=null}){Text("Cancel")}})
    }
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var exportSeq by rememberSaveable { mutableLongStateOf(0L) }
    var exportFormat by rememberSaveable { mutableStateOf("json") }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){ uri->
        if(uri!=null)scope.launch{
            runCatching { withContext(Dispatchers.IO){
                val event=requireNotNull(db.receipt(c.id,exportSeq)){"Reception unavailable"}
                val frame=event.waveform(c.subPreset)
                val text=when(exportFormat){
                    "sub"->StateFormat.rawSub(frame)
                    "fob"->StateFormat.fob(frame)
                    else->StateFormat.gson.toJson(event)
                }
                requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use{it.write(text)}
            }}.onSuccess{Hub.notice.value="Reception exported"}.onFailure{Hub.notice.value="Export failed: "+it.message}
        }
    }
    // Refresh the newest page only when this group's count changes.
    val rows by produceState(emptyList<Pair<Long,Reception>>(),db,c.id,cursor,refresh,if(cursor==Long.MAX_VALUE)c.repeats else 0){
        value=withContext(Dispatchers.IO){runCatching{db.receptionPage(c.id,cursor)}.getOrDefault(emptyList())}
    }
    if(rows.isEmpty())Text("No individual receptions saved for this entry.",color=Dim)
    rows.take(10).forEachIndexed{index,(seq,event)->
        var expanded by remember(seq){mutableStateOf(false)}
        val stamp=SimpleDateFormat("HH:mm:ss.SSS",Locale.getDefault()).format(Date(event.time))
        val gap=rows.getOrNull(index+1)?.second?.let{event.time-it.time}
        Text(stamp+(gap?.takeIf{it>=0}?.let{" · +$it ms"} ?: ""),color=MaterialTheme.colorScheme.primary,
            modifier=Modifier.fillMaxWidth().testTag("reception-row").combinedClickable(
                onClick={expanded=!expanded},onLongClickLabel="Delete reception",
                onLongClick={pending=seq to stamp}).padding(14.dp))
        if(expanded){
            Text("${event.protocol} · ${event.source} · ${frequency(event.frequencyHz)}")
            Text(pathLabel(event.rxMode,event.modulation),color=Cyan)
            Text("${event.pulseCount} pulses · ${event.durationUs} µs"+(event.peakDbm?.let{" · $it dBm"} ?: ""))
            val frame=event.waveform(c.subPreset)
            if(event.pulses.isNotEmpty())PulsePlot(frame,Modifier.fillMaxWidth().height(76.dp))
            val file="Reception_${event.time}_$seq"
            Row{
                TextButton(onClick={exportSeq=seq;exportFormat="json";picker.launch("$file.json")}){Text("JSON")}
                if(event.pulses.isNotEmpty()){
                    TextButton(onClick={exportSeq=seq;exportFormat="sub";picker.launch("$file.sub")}){Text("RAW SUB")}
                    TextButton(onClick={exportSeq=seq;exportFormat="fob";picker.launch("$file.fob")}){Text("KAT FOB")}
                }
            }
        }
    }
    Row{
        if(pages.size>1)TextButton(onClick={pages.removeAt(pages.lastIndex)}){Text("Newer")}
        if(rows.size>10)TextButton(onClick={pages.add(rows[9].first)}){Text("Older")}
    }
}
