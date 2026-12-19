package app.katmobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal object HopLog {
    val hits=MutableStateFlow<List<Capture>>(emptyList())
    fun clear(){hits.value=emptyList()}
    fun add(c:Capture){hits.update{listOf(c)+it.take(59)}}
}

internal data class MonitorView(val meter:Boolean=true,val trend:Boolean=true,val protocols:Boolean=true,
    val hidden:Set<Long> = emptySet())

@Composable internal fun rememberMonitorView(mode:String):MutableState<MonitorView>{
    val prefs=LocalContext.current.getSharedPreferences("monitor_display",0)
    val state=remember(mode){mutableStateOf(MonitorView(prefs.getBoolean("$mode-meter",true),
        prefs.getBoolean("$mode-trend",true),prefs.getBoolean("$mode-protocols",true),
        prefs.getStringSet("$mode-hidden",emptySet()).orEmpty().mapNotNull{it.toLongOrNull()}.toSet()))}
    val view=state.value
    LaunchedEffect(view){
        prefs.edit().putBoolean("$mode-meter",view.meter).putBoolean("$mode-trend",view.trend)
            .putBoolean("$mode-protocols",view.protocols)
            .putStringSet("$mode-hidden",view.hidden.map{it.toString()}.toSet()).apply()
    }
    return state
}

@Composable internal fun ViewMenu(view:MonitorView,list:List<Long>,change:(MonitorView)->Unit){
    var show by remember{mutableStateOf(false)}
    TextButton({show=true},Modifier.testTag("monitor-view")){Text("View")}
    if(show)AlertDialog(onDismissRequest={show=false},containerColor=Panel.copy(alpha=1f),
        title={Text("Monitor view",color=Green)},text={
            Column(Modifier.verticalScroll(rememberScrollState())){
                Text("Hidden channels keep receiving.",color=Dim,fontSize=12.sp)
                Toggle("Level meter",view.meter,true){change(view.copy(meter=it))}
                Toggle("Signal trend",view.trend,true){change(view.copy(trend=it))}
                Toggle("Protocol labels",view.protocols,true){change(view.copy(protocols=it))}
                HorizontalDivider()
                list.distinct().forEach{hz->
                    val visible=hz !in view.hidden
                    Toggle(mhzLabel(hz)+" MHz",visible,!visible || list.distinct().count{it !in view.hidden}>1){
                        change(view.copy(hidden=if(it)view.hidden-hz else view.hidden+hz))
                    }
                }
            }
        },confirmButton={TextButton({show=false}){Text("Done")}},
        dismissButton={TextButton({change(MonitorView())}){Text("Show all")}})
}

@Composable internal fun HopMeter(trace:HopTrace?,view:MonitorView,live:Boolean){
    val ink=if(live)Green else Cyan
    val grid=Dim.copy(alpha=.18f)
    if(view.meter)Canvas(Modifier.width(80.dp).height(6.dp)){
        val w=size.width/20
        repeat(20){i->drawRect(if(i<((trace?.level ?: -100f)+100)/5)ink else grid,Offset(i*w,0f),Size(w*.76f,size.height))}
    }
    if(view.trend)Canvas(Modifier.width(80.dp).height(27.dp)){
        drawLine(grid,Offset(0f,center.y),Offset(size.width,center.y))
        val data=trace?.levels.orEmpty()
        fun point(i:Int)=Offset(size.width*(32-data.size+i)/31f,size.height*(-data[i]/100f).coerceIn(.03f,.97f))
        for(i in 1 until data.size)drawLine(ink,point(i-1),point(i),1.5.dp.toPx(),StrokeCap.Round)
    }
}

@Composable internal fun HopHits(hits:List<Capture>,open:(Capture)->Unit){
    var frozen by remember{mutableStateOf<List<Capture>?>(null)}
    var selected by remember{mutableStateOf<Long?>(null)}
    var confirm by remember{mutableStateOf(false)}
    TextButton({frozen=hits;selected=null},Modifier.testTag("hop-hits")){Text("Hits  ${hits.size}")}
    frozen?.let{snapshot->
        AlertDialog(onDismissRequest={frozen=null},containerColor=Panel.copy(alpha=1f),title={Text("HOP hits",color=Green)},
            text={Column{
                Text("Latest 60 packets · tap for signal details",color=Dim,fontSize=12.sp)
                if(snapshot.isEmpty())Text("No packets yet",Modifier.padding(vertical=16.dp))
                else{
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                        FilterChip(selected==null,{selected=null},{Text("All")})
                        snapshot.map{it.frequency}.distinct().forEach{hz->
                            FilterChip(selected==hz,{selected=hz},{Text(mhzLabel(hz)+" MHz")})
                        }
                    }
                    LazyColumn(Modifier.heightIn(max=310.dp)){
                        items(snapshot.filter{selected==null || it.frequency==selected}){c->
                            Column(Modifier.fillMaxWidth().clickable{frozen=null;open(c)}.padding(vertical=9.dp)){
                                Text(c.protocol,color=Green,fontWeight=FontWeight.Bold)
                                Text(c.modulation+"   ·   "+mhzLabel(c.frequency)+" MHz   ·   "+java.text.SimpleDateFormat("HH:mm:ss",java.util.Locale.US).format(java.util.Date(c.time)),fontSize=12.sp)
                            }
                            HorizontalDivider(color=Dim.copy(alpha=.25f))
                        }
                    }
                }
                Row{
                    TextButton({frozen=hits;selected=null},enabled=snapshot!=hits){Text("Refresh")}
                    TextButton({confirm=true},enabled=hits.isNotEmpty()){Text("Clear hits")}
                }
            }},confirmButton={TextButton({frozen=null}){Text("Close")}})
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},containerColor=Panel.copy(alpha=1f),
        title={Text("Clear HOP hits?")},text={Text("Only the monitor list is cleared. Signals and Archive are kept.")},
        confirmButton={TextButton({HopLog.clear();frozen=emptyList();confirm=false}){Text("Clear")}},
        dismissButton={TextButton({confirm=false}){Text("Cancel")}})
}

@Composable internal fun ClearLiveDialog(dismiss:()->Unit,clear:()->Unit){
    AlertDialog(onDismissRequest=dismiss,containerColor=Panel.copy(alpha=1f),
        title={Text("Clear live list?",color=Green)},
        text={Text("Clear hits on all channels. RX continues. Frequencies, Signals and Archive stay unchanged.")},
        confirmButton={TextButton(clear,Modifier.testTag("live-clear-confirm")){Text("Clear")}},
        dismissButton={TextButton(dismiss){Text("Cancel")}})
}

@Composable internal fun HopLiveClear(){
    var confirm by remember{mutableStateOf(false)}
    OutlinedButton({confirm=true},Modifier.testTag("live-clear"),contentPadding=PaddingValues(horizontal=10.dp)){
        Text("Clear list",color=Cyan,fontSize=13.sp)
    }
    if(confirm)ClearLiveDialog({confirm=false}){confirm=false;HopLog.clear()}
}
