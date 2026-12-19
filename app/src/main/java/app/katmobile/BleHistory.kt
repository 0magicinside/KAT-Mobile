package app.katmobile

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Date
import java.text.DateFormat
import kotlin.math.abs

internal data class BlePoint(val stamp:Long,val wall:Long,val dbm:Int,val hz:Long,val radio:String,val segment:Int,val frame:Capture?,val requestedHz:Long)
internal object BleHistory {
    val samples=MutableStateFlow<List<BlePoint>>(emptyList())
    val link=MutableStateFlow("Disconnected")
    val tuning=MutableStateFlow("")
    private var segment=0
    val internal=MutableStateFlow<List<BlePoint>>(emptyList())
    val external=MutableStateFlow<List<BlePoint>>(emptyList())
    @Synchronized fun boundary(){segment++}
    @Synchronized fun append(value:Int,hz:Long,radio:String,frame:Capture?,requestedHz:Long=hz){
        val now=SystemClock.elapsedRealtime()
        val sample=BlePoint(now,System.currentTimeMillis(),value,hz,radio,segment,frame,requestedHz)
        samples.value=samples.value.dropWhile{now-it.stamp>30000}.takeLast(512)+sample
    }
}
private fun mhz(hz:Long)="%.6f MHz".format(java.util.Locale.US,hz/1e6)
private fun baseline(points:List<BlePoint>)=points.map{it.dbm}.sorted()[points.size/2]
@Composable private fun Trace(points:List<BlePoint>,end:Long,span:Long,selected:BlePoint?,modifier:Modifier=Modifier.fillMaxWidth().height(100.dp),tap:(BlePoint?)->Unit){
    val activeTap by rememberUpdatedState(tap)
    val current by rememberUpdatedState(points)
    val currentEnd by rememberUpdatedState(end)
    val grid=Dim.copy(alpha=.25f); val intColor=Green; val extColor=Cyan
    Canvas(modifier.pointerInput(span){
        detectTapGestures{p->
            val target=currentEnd-span+(span*p.x/size.width).toLong()
            activeTap(current.minByOrNull{abs(it.stamp-target)}?.takeIf{abs(it.stamp-target)<650})
        }
    }){
        fun pos(p:BlePoint)=Offset(size.width*(p.stamp-end+span)/span,size.height*((-30-p.dbm)/80f).coerceIn(0f,1f))
        for(i in 0..4)drawLine(grid,Offset(0f,i*size.height/4),Offset(size.width,i*size.height/4))
        for((a,b) in points.zipWithNext())if(a.segment==b.segment && b.stamp-a.stamp<1100 && a.hz==b.hz)drawLine(if(a.radio=="EXT") extColor else intColor,pos(a),pos(b),2.dp.toPx())
        selected?.let{drawCircle(extColor,4.dp.toPx(),pos(it))}
    }
}
@Composable internal fun SessionReview(tuneTo:((Long)->Unit)?=null,open:(Capture)->Unit){
    val live by BleHistory.samples.collectAsState()
    val conn by BleHistory.link.collectAsState()
    val tune by BleHistory.tuning.collectAsState()
    var now by remember{mutableLongStateOf(SystemClock.elapsedRealtime())}
    LaunchedEffect(Unit){while(true){now=SystemClock.elapsedRealtime();delay(300)}}
    var hold by remember{mutableStateOf<List<BlePoint>?>(null)}
    var heldEnd by remember{mutableLongStateOf(0)}
    var selected by remember{mutableStateOf<BlePoint?>(null)}
    val end=if(hold==null) now else heldEnd
    val points=(hold?:live).filter{it.stamp in end-30000..end}
    val age=live.lastOrNull()?.let{((now-it.stamp).coerceAtLeast(0))/1000.0}
    Text(conn,color=if(conn.startsWith("Connected")) Green else Dim,fontFamily=MeterFont)
    age?.let{Text("Last RSSI %.1f s ago".format(it),color=Dim,fontSize=12.sp)}
    Text(if(hold==null)"LIVE   ·   30 s" else "HOLD   ·   30 s",fontFamily=MeterFont,color=Cyan,fontSize=12.sp)
    if(tune.isNotBlank())Text(tune)
    val look=LocalLook.current
    val update=LocalUpdate.current
    ResizePlot("Session Review",look.reviewHeight.coerceIn(72,280),72,280,{update(look.copy(reviewHeight=it))}) { bounds ->
        Trace(points,end,30000,selected,bounds){p->if(p!=null){if(hold==null){heldEnd=end;hold=points};selected=p}}
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("−30 s",fontFamily=MeterFont,color=Dim,fontSize=11.sp);Text(if(hold==null)"Now" else "Held",fontFamily=MeterFont,color=Dim,fontSize=11.sp)}
    Text("−110 to −30 dBm  ·  Tap a reading to inspect",fontFamily=MeterFont,color=Dim,fontSize=12.sp)
    TextButton(enabled=points.isNotEmpty() || hold!=null,onClick={
        if(hold==null){heldEnd=end;hold=points;selected=points.maxByOrNull{it.dbm}}
        else{hold=null;selected=null}
    }){Text(if(hold==null)"Hold last 30 s" else "Return to live")}
    selected?.let{p->
        Text("${DateFormat.getTimeInstance().format(Date(p.wall))} · ${p.dbm} dBm · ${mhz(p.hz)} · ${p.radio}")
        Text("Receiver channel at this reading",color=Dim,fontSize=12.sp)
        if(tuneTo!=null) OutlinedButton(onClick={tuneTo(p.requestedHz)}){Text("Tune to "+mhz(p.requestedHz))}
        p.frame?.let{c->TextButton(onClick={open(c)}){Text("Open capture · ${c.protocol}")}}?:Text("RF reading only")
    }
    HorizontalDivider(color=Dim.copy(alpha=.25f))
    Text("RADIO COMPARISON",fontFamily=MeterFont,fontWeight=FontWeight.Bold,color=Cyan,fontSize=12.sp)
    val a by BleHistory.internal.collectAsState();val b by BleHistory.external.collectAsState()
    val last=points.lastOrNull()
    val window=points.filter {last!=null && it.stamp>=last.stamp-10000 && it.segment==last.segment && it.radio==last.radio && it.hz==last.hz}
    val complete=window.size>1 && window.last().stamp-window.first().stamp>=9000 && window.zipWithNext().all{(a,b)->b.stamp-a.stamp<1100}
    TextButton(enabled=complete && last?.radio in listOf("INT","EXT"),onClick={
        if(last?.radio=="INT")BleHistory.internal.value=window else BleHistory.external.value=window
    }){Text("Keep last 10 s · ${last?.radio ?: "radio"}")}
    if(a.isEmpty() && b.isEmpty()) Text("Keep a 10-second window for each radio at the same frequency.",color=Dim,fontSize=12.sp)
    listOf(a,b).filter{it.isNotEmpty()}.forEach { values->
        val med=baseline(values);val peak=values.maxOf{it.dbm}
        Text("${values.last().radio} · ${mhz(values.last().hz)} · median ${med} dBm · peak +${peak-med} dB")
        Trace(values,values.last().stamp,10000,null){}
    }
    if(a.isNotEmpty() && b.isNotEmpty() && a.last().hz!=b.last().hz)Text("Frequencies differ. Repeat at the same frequency to compare.")
}
