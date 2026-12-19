package app.katmobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

internal data class HopTrace(val rows:List<List<Float>>, val peak:List<Float>, val level:Float, val time:Long,val levels:List<Float>)

internal fun hopTrace(previous:HopTrace?, status:RadioStatus, hold:Boolean):HopTrace? {
    // The hardware timer can advance before the next IQ block has been processed.
    if(status.spectrumCenter!=Wire.liveCenter(status.frequency,status.activeSampleRate) ||
        status.spectrum.isEmpty() || status.rxUpdateMs<status.usbRxStartedMs)return previous
    val bins=status.spectrum
    val rows=if(previous?.time==status.rxUpdateMs)previous.rows
        else (listOf(bins)+previous?.rows.orEmpty()).take(32)
    val peak=if(hold && previous!=null && previous.peak.size==bins.size)
        bins.mapIndexed{i,v->maxOf(v,previous.peak[i])} else bins
    val levels=if(previous?.time==status.rxUpdateMs)previous.levels else (previous?.levels.orEmpty()+status.powerDb).takeLast(32)
    return HopTrace(rows,peak,status.powerDb,status.rxUpdateMs,levels)
}

@Composable internal fun rememberHopTraces(status:RadioStatus,enabled:Boolean,hold:Boolean):Map<Long,HopTrace>{
    val traces=remember(enabled,status.usbRxStartedMs,status.activeSampleRate){mutableStateMapOf<Long,HopTrace>()}
    LaunchedEffect(hold){if(!hold)traces.keys.toList().forEach{hz->
        traces[hz]?.let{traces[hz]=it.copy(peak=emptyList())}
    }}
    LaunchedEffect(enabled,status.usbRxStartedMs,status.rxUpdateMs,status.frequency,hold){
        if(enabled){
            val hz=status.frequency
            hopTrace(traces[hz],status,hold)?.let{traces[hz]=it}
        }
    }
    return traces
}

internal fun RadioStatus.hopReady()=spectrumCenter==Wire.liveCenter(frequency,activeSampleRate) &&
    spectrum.isNotEmpty() && rxUpdateMs>=usbRxStartedMs

@Composable internal fun HopStrip(settings:RadioSettings,status:RadioStatus,traces:Map<Long,HopTrace>,view:MonitorView,hits:List<Capture>){
    val all=remember(settings.hopFrequencies){settings.frequencies()}
    val list=all.filterNot{it in view.hidden}.ifEmpty{all}
    val state=rememberLazyListState()
    val index=list.indexOf(status.frequency)
    LaunchedEffect(index,list){
        if(index in list.indices && state.layoutInfo.visibleItemsInfo.none{
            it.index==index && it.offset>=0 && it.offset+it.size<=state.layoutInfo.viewportEndOffset
        })state.requestScrollToItem(index)
    }
    LazyRow(Modifier.fillMaxWidth().testTag("hop-strip"),state=state,horizontalArrangement=Arrangement.spacedBy(6.dp)){
        items(list.size){i->
            val hz=list[i]
            val trace=traces[hz]
            val live=i==index
            val color=if(live)Green else Dim
            Column(Modifier.background(color.copy(alpha=if(live).15f else .05f),RoundedCornerShape(10.dp))
                .padding(horizontal=6.dp,vertical=7.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text(hz.toBigDecimal().movePointLeft(6).stripTrailingZeros().toPlainString()+" MHz",color=color,fontFamily=MeterFont,fontWeight=FontWeight.Bold,fontSize=12.sp)
                Text(when{
                    live && !status.hopReady()->"Tuning…"
                    live->"● LIVE"
                    trace==null->"Waiting"
                    else->"%.1f s ago".format(Locale.US,(status.rxUpdateMs-trace.time).coerceAtLeast(0)/1000.0)
                },color=color,fontSize=11.sp)
                if(traces.isNotEmpty()){
                    val sample=trace.takeUnless{live && !status.hopReady()}
                    Text(if(sample==null)"—" else "%.0f dBFS".format(Locale.US,sample.level),
                        color=color,fontFamily=MeterFont,fontSize=11.sp)
                    HopMeter(sample,view,live)
                }
                if(view.protocols){
                    val matching=hits.filter{it.frequency==hz}
                    Text(matching.firstOrNull()?.protocol ?: "No hits",color=color,fontSize=11.sp,
                        modifier=Modifier.width(80.dp),maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text((matching.firstOrNull()?.modulation?.plus(" · ") ?: "") + "${matching.size} / 60",color=Dim,fontSize=10.sp)
                }
            }
        }
    }
}

@Composable internal fun HopMonitor(s:RadioSettings,status:RadioStatus,traces:Map<Long,HopTrace>,open:(Capture)->Unit){
    val hits by HopLog.hits.collectAsState()
    var view by rememberMonitorView("hop")
    if(status.running){
        if(status.radioKind==RadioKind.HACKRF)status.appliedRxGain?.let{
            Text(it.label(),color=Cyan,fontFamily=MeterFont,fontSize=12.sp,modifier=Modifier.testTag("active-gain"))
        }
        HopStrip(s,status,traces,view,hits)
    }
    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
        HopHits(hits,open)
        ViewMenu(view,s.frequencies()){view=it}
        if(status.running)HopLiveClear() else ClearHop(s,true){Hub.configure(it)}
    }
}
