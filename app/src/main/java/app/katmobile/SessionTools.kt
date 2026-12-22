package app.katmobile

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs

/** The sample rate the next recording has: the running radio's, else the setting of the radio used last (an RTL-SDR has its own). */
internal fun RadioStatus.budgetRate(s:RadioSettings)=
    if(running)activeSampleRate else if(radioKind==RadioKind.RTLSDR)s.rtlSampleRate else s.sampleRate

@Composable internal fun RecordingBudget(rate:Int,quota:Int,written:Long,recording:String,format:RecordingFormat){
    val active=recording.isNotBlank()
    val context=LocalContext.current
    val available by produceState<Long?>(null,rate,quota,active){
        do{
            value=withContext(Dispatchers.IO){
                val root=context.getExternalFilesDir(null)?:return@withContext null
                val used=File(root,"recordings").listFiles().orEmpty().sumOf{it.length()}
                minOf(quota*1048576L-used,root.usableSpace-100L*1048576).coerceAtLeast(0L)
            }
            if(active)delay(2500)
        }while(active)
    }
    val speed=rate.toLong()*format.resolve(IqFormat.CS8).bytesPerPair
    if(speed>0)available?.let{bytes->
        val seconds=bytes/speed;val elapsed=written/speed
        Text(String.format(Locale.US,"IQ  %.1f MB/s   ·   ~%d:%02d available",speed/1e6,seconds/60,seconds%60),fontFamily=MeterFont,fontSize=11.sp,color=Dim)
        if(active) {
            val width=IqFormat.fromName(recording)?.bytesPerPair
            var last by remember(recording) { mutableStateOf<Long?>(null) }
            if(width!=null && rate>0) TextButton(onClick={
                val pos=written/width
                val marks=readMarks(context,recording)
                if(pos !in marks && marks.size<64) writeMarks(context,recording,marks+pos)
                if(pos in marks || marks.size<64) last=pos else Hub.notice.value="64 bookmarks per recording"
            }) { Text(last?.let { "+ Bookmark  ·  Saved " + iqTime(it,rate) } ?: "+ Bookmark") }
        }
        if(active)Text(String.format(Locale.US,"REC .%s  %02d:%02d   ·   %.1f MB",recording.substringAfterLast('.'),elapsed/60,elapsed%60,written/1e6),fontFamily=MeterFont,color=Cyan)
    }
}

@Composable internal fun CompareView(first:String,second:String,close:()->Unit){
    val pair by produceState<Pair<Capture,Capture>?>(null,first,second){
        val recordings=withContext(Dispatchers.IO){runCatching{
            val a=Hub.library?.get(first)
            val b=Hub.library?.get(second)
            if(a!=null && b!=null)a to b else null
        }.getOrNull()}
        withContext(Dispatchers.Main.immediate){value=recordings}
    }
    AlertDialog(onDismissRequest=close,title={Text("Compare recordings")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
        val samples=pair
        if(samples==null)Text("Opening recordings…") else {
            val span=maxOf(samples.first.durationUs,samples.second.durationUs,1)
            listOf("A" to samples.first,"B" to samples.second).forEach{(letter,c)->
                val color=if(letter=="A")Green else Cyan
                Text(letter+"   "+c.protocol+"   /   "+c.rxLabel,color=color,fontFamily=MeterFont)
                Text(String.format(Locale.US,"%d pulses  ·  %.3f ms",c.pulses.size,c.durationUs/1000.0))
                Canvas(Modifier.fillMaxWidth().height(64.dp).background(Bg)){
                    val path=Path();var time=0L
                    c.pulses.forEachIndexed{i,p->val y=size.height*if(p.level).22f else .80f;val x=size.width*time/span
                        if(i==0)path.moveTo(x,y)else path.lineTo(x,y)
                        time+=p.duration_us;path.lineTo(size.width*time/span,y)
                    }
                    drawPath(path,color,style=Stroke(1.5f))
                }
            }
            Text(String.format(Locale.US,"Shared axis   0 — %.3f ms",span/1000.0),color=Dim,fontSize=12.sp)
        }
    }},confirmButton={TextButton(onClick=close){Text("Close")}})
}

@Composable internal fun DetectionTimeline(result:AnalysisResult,open:(String)->Unit){
    val collection=result.collection?:return
    var page by rememberSaveable(collection){mutableIntStateOf(0)}
    val marks by produceState(emptyList<LibraryRow>(),collection,page){value=withContext(Dispatchers.IO){runCatching{Hub.library?.timeline(collection,page)}.getOrNull().orEmpty()}}
    if(marks.isEmpty())return
    val shown=marks.take(50)
    val duration=(result.durationSeconds*1000.0).coerceAtLeast(1.0)
    val ink=Cyan
    Text("Detection timeline · approximate times",style=MaterialTheme.typography.titleMedium)
    Canvas(Modifier.fillMaxWidth().height(52.dp).background(Bg).pointerInput(shown,duration){
        detectTapGestures{p->val target=p.x/size.width*duration;shown.minByOrNull{abs(it.heard-target)}?.let{open(it.id)}}
    }){
        drawLine(ink.copy(alpha=.35f),Offset(0f,size.height*.7f),Offset(size.width,size.height*.7f))
        shown.forEach{row->val x=(size.width*row.heard/duration).toFloat();drawLine(ink,Offset(x,size.height*.23f),Offset(x,size.height*.76f),2f)}
    }
    Text("Approximate detection time · tap a mark to open",fontSize=11.sp,color=Dim)
    Row{TextButton(onClick={page--},enabled=page>0){Text("Previous")};TextButton(onClick={page++},enabled=marks.size>50){Text("Next")}}
    shown.forEachIndexed{i,r->TextButton(onClick={open(r.id)}){Text(String.format(Locale.US,"%03d   %.3f s   %s",page*50+i+1,r.heard/1000.0,r.protocol + if(r.paths.isBlank()) "" else "  "+r.paths),fontFamily=MeterFont,fontSize=12.sp)}}
}
