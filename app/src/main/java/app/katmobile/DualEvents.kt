package app.katmobile

import android.content.Context
import android.util.AtomicFile
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal data class DualEvent(val name:String,val hz:Long,val extAm:Boolean,val window:DualWindow)

private class EventFiles(context:Context) {
    private val folder=File(context.filesDir,"dual-events")
    fun save(event:DualEvent) {
        check(folder.isDirectory || folder.mkdirs()) { "Cannot create event folder" }
        val file=AtomicFile(File(folder,"${UUID.randomUUID()}.json"))
        val stream=file.startWrite()
        try {
            stream.write(StateFormat.gson.toJson(event).toByteArray())
            file.finishWrite(stream)
        } catch(e:Exception) { file.failWrite(stream); throw e }
    }
    fun load():List<DualEvent> = folder.listFiles().orEmpty().filter { it.extension=="json" }
        .sortedByDescending { it.lastModified() }.map {
            StateFormat.gson.fromJson(it.readText(),DualEvent::class.java)
        }
}

@Composable internal fun SaveDualEvent(event:DualEvent,close:()->Unit) {
    val files=EventFiles(LocalContext.current)
    val scope=rememberCoroutineScope()
    var name by remember { mutableStateOf(event.name) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest={if(!busy)close()},title={Text("Save event")},text={Column {
        OutlinedTextField(name,{name=it.take(80)},singleLine=true,label={Text("Name")})
        if(error.isNotEmpty()) Text(error)
    }},confirmButton={TextButton(enabled=name.isNotBlank()&&!busy,onClick={
        busy=true
        scope.launch {
            try { withContext(Dispatchers.IO){files.save(event.copy(name=name.trim()))};close() }
            catch(e:Exception){error=e.message ?: "Save failed";busy=false}
        }
    }){Text("Save")}},dismissButton={TextButton(enabled=!busy,onClick=close){Text("Cancel")}})
}

@Composable internal fun SavedDualEvents(close:()->Unit) {
    val context=LocalContext.current
    var rows by remember { mutableStateOf<List<DualEvent>>(emptyList()) }
    var detail by remember { mutableStateOf<DualEvent?>(null) }
    var reference by remember { mutableStateOf<DualEvent?>(null) }
    var message by remember { mutableStateOf("Loading…") }
    LaunchedEffect(Unit) {
        try { rows=withContext(Dispatchers.IO){ EventFiles(context).load() }; message="No saved events yet." }
        catch(e:Exception) {message=e.message ?: "Could not load events"}
    }
    AlertDialog(onDismissRequest=close,title={Text(detail?.name ?: "Saved Dual events")},text={
        val event=detail
        if(event==null) LazyColumn {
            if(rows.isEmpty()) item { Text(message) }
            reference?.let { item { Text("Compare with an event at the same frequency and opposite radio assignment.") } }
            items(rows){ e ->
                val ref=reference
                TextButton(enabled=ref==null || (e.hz==ref.hz && e.extAm!=ref.extAm),onClick={detail=e}){Text(e.name+" · "+frequency(e.hz))}
            }
        } else LazyColumn {
            items(listOfNotNull(reference,event)) { e ->
                var selected by remember(e) { mutableIntStateOf(e.window.marker) }
                Text(e.name,color=Cyan)
                Text(frequency(e.hz)+" · AM "+(if(e.extAm) "EXT / FM INT" else "INT / FM EXT"))
                DualEventChart(e.window.copy(marker=selected),{selected=it})
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Close")}},dismissButton={
        val event=detail
        if(event!=null && reference==null) TextButton(onClick={reference=event;detail=null}){Text("Compare radios")}
        else if(reference!=null || detail!=null) TextButton(onClick={reference=null;detail=null}){Text("All events")}
    })
}

@Composable internal fun DualEventChart(window:DualWindow,pick:(Int)->Unit) {
    val samples=window.points
    val point=samples.getOrNull(window.marker) ?: return
    val clock=samples.all{it.radioMs!=null}
    fun t(p:DualPoint)=(if(clock)p.radioMs!! else p.timeMs).toDouble()
    val start=t(samples.first())
    val span=(t(samples.last())-start).coerceAtLeast(1.0)
    val am=Green
    val fm=Cyan
    val grid=Dim.copy(alpha=.28f)
    val select by rememberUpdatedState(pick)
    val frame=window.frame
    Canvas(Modifier.fillMaxWidth().height(110.dp).pointerInput(samples) {
        detectTapGestures { pos ->
            val target=start+pos.x/size.width*span
            select(samples.indices.minByOrNull { abs(t(samples[it])-target) } ?: 0)
        }
    }) {
        fun x(ms:Double)=((ms-start)/span).toFloat().coerceIn(0f,1f)*size.width
        fun y(db:Int)=size.height*(1-(db+110).coerceIn(0,80)/80f)
        for(db in -110..-30 step 20) drawLine(grid,Offset(0f,y(db)),Offset(size.width,y(db)))
        if(clock && frame!=null) {
            val left=x(frame.startMs)
            drawRect(am.copy(alpha=.22f),Offset(left,0f),Size((x(frame.endMs.toDouble())-left).coerceAtLeast(1f),size.height))
        }
        for(isAm in listOf(true,false)) {
            val path=Path()
            samples.forEachIndexed { i,p -> val xx=x(t(p));val yy=y(if(isAm)p.am else p.fm)
                if(i==0)path.moveTo(xx,yy) else path.lineTo(xx,yy) }
            drawPath(path,if(isAm)am else fm,style=Stroke(2.dp.toPx()))
        }
        val xx=x(t(point));drawLine(fm.copy(alpha=.7f),Offset(xx,0f),Offset(xx,size.height))
    }
    fun delta(level:Int,floor:Int?)=floor?.let{" (%+d dB)".format(level-it)} ?: ""
    Text("AM  ${point.am} dBm${delta(point.am,point.amFloor)}",color=am,fontFamily=MeterFont)
    Text("FM  ${point.fm} dBm${delta(point.fm,point.fmFloor)}",color=fm,fontFamily=MeterFont)
    if(frame!=null) Text("Princeton · ${frame.durations.size} pulses · %.1f ms".format(frame.durations.sum()/1000.0),fontSize=13.sp)
    Text(if(clock) "Remote time · ${point.radioMs} ms from RX start" else "Phone reception time",color=Dim,fontSize=11.sp)
}
