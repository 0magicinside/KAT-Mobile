package app.katmobile

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import java.util.Locale

/** Only compact counts are retained. No second copy of the IQ or captured payloads. */
internal data class SignalMeasurement(val frequency:Long,val modulation:String,val pulses:Int,val duration:Long,val rxMode:String?=null)
internal data class AnalysisResult(val name:String,val bytes:Long,val rate:Int,val frequency:Long,val counts:Map<String,Int>,val measurements:Map<String,SignalMeasurement>?=null,val collection:String?=null,val timed:Boolean=false,val samplePairs:Long?=null) {
    val durationSeconds get()=(samplePairs ?: (bytes/2)).toDouble()/rate
}
internal object AnalysisHistory {
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()

    private fun store(context:Context)=context.getSharedPreferences("iq-results",Context.MODE_PRIVATE)
    fun save(context: Context, uri: Uri, result: AnalysisResult) {
        val saved = store(context).edit().putString(uri.toString(), StateFormat.gson.toJson(result)).commit()
        check(saved) { "Could not save analysis index" }
        changes.update { it + 1 }
    }
    fun read(context:Context,uri:Uri):AnalysisResult?=runCatching{StateFormat.gson.fromJson(store(context).getString(uri.toString(),null),AnalysisResult::class.java)}.getOrNull()
    fun remove(context:Context,uri:Uri){read(context,uri)?.collection?.let{Hub.library?.drop(it)};store(context).edit().remove(uri.toString()).apply(); changes.update { it + 1 }}
}
@Composable internal fun AnalysisView(result:AnalysisResult,sourceKey:String,close:()->Unit){
    var expanded by remember(result){mutableStateOf<String?>(null)}
    var record by androidx.compose.runtime.saveable.rememberSaveable(result.collection){mutableStateOf<String?>(null)}
    var browse by androidx.compose.runtime.saveable.rememberSaveable(result.collection){mutableStateOf<String?>(null)}
    val collection=result.collection
    if(record!=null&&collection!=null){ArchivedRecord(collection,record!!,result,Uri.parse(sourceKey)){record=null};return}
    if(browse!=null&&collection!=null){
        AlertDialog(onDismissRequest={browse=null},title={Text(browse!!)},text={Box(Modifier.fillMaxWidth().height(360.dp)){
            LibraryList(collection,"",browse,false,50,{},{record=it},elapsed=result.timed)
        }},confirmButton={TextButton(onClick={browse=null}){Text("Back")}})
        return
    }
    AlertDialog(onDismissRequest=close,title={Text("Recording analysis")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text(result.name,fontFamily=MeterFont,color=Cyan)
            Text(String.format(Locale.US,"%.3f MHz  ·  %.2f MS/s",result.frequency/1e6,result.rate/1e6))
            Text(String.format(Locale.US,"%.2f s  ·  %,d bytes",result.durationSeconds,result.bytes),color=Dim)
            HorizontalDivider()
            val count=result.counts.values.sum()
            Text(if(count==1) "1 detection" else "$count detections",style=MaterialTheme.typography.titleLarge)
            if(result.timed)DetectionTimeline(result){record=it}
            val peak=result.counts.values.maxOrNull()?:1
            if(result.counts.isEmpty())Text("No signals detected in this recording.")
            result.counts.toList().sortedByDescending{it.second}.forEach{(name,count)->
                TextButton(onClick={if(collection!=null)browse=name else expanded=if(expanded==name)null else name}){Text("$name   ×$count",color=signalColor(name))}
                if(expanded==name)result.measurements?.get(name)?.let{m->
                    Text(String.format(Locale.US,"Last detection · %.3f MHz · %s\n%d pulses · %.2f ms",m.frequency/1e6,pathLabel(m.rxMode,m.modulation),m.pulses,m.duration/1000.0),color=Dim,fontSize=12.sp)
                }
                Spacer(Modifier.fillMaxWidth(count.toFloat()/peak).height(4.dp).background(signalColor(name)))
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Close")}})
}
@Composable internal fun KatMark(){
    val ink=Green
    Canvas(Modifier.size(40.dp).padding(4.dp)){
        val u=size.minDimension/32
        val path=Path().apply{moveTo(3*u,4*u);lineTo(11*u,9*u);lineTo(21*u,9*u);lineTo(29*u,4*u);lineTo(28*u,22*u);lineTo(16*u,29*u);lineTo(4*u,22*u);close()}
        drawPath(path,ink,style=Stroke(1.5f*u))
        drawLine(ink,Offset(8*u,15*u),Offset(13*u,17*u),2*u)
        drawLine(ink,Offset(24*u,15*u),Offset(19*u,17*u),2*u)
    }
}
