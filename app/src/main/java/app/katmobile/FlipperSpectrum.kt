package app.katmobile

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material3.TextButton
import kotlin.math.roundToInt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.min

/** Average the digital envelope into 32 µs bins. No RF power or carrier estimate is implied. */
internal fun pulseSpectrum(pulses: List<Pulse>): List<Float> {
    val first = pulses.indexOfFirst { it.level }
    if (first < 0) return emptyList()
    val binUs = 32
    val samples = IntArray(1024)
    var t = 0
    for (index in first until pulses.size) {
        val pulse = pulses[index]
        val end = t + min(pulse.duration_us, samples.size * binUs - t)
        while (t < end) {
            val bin = t / binUs
            val step = min(end - t, binUs - t % binUs)
            if (pulse.level) samples[bin] += step
            t += step
        }
        if (t == samples.size * binUs) break
    }
    val count = (t + binUs - 1) / binUs
    if (count < 4) return emptyList()
    val mean = samples.sum().toDouble()/count
    val data = ByteArray(2048)
    val start = (samples.size - count)/2
    for (i in 0 until count) data[2*(start+i)] = ((samples[i]-mean)*3).toInt().toByte()
    return Spectrum.fft(data).drop(128)
}

@Composable internal fun FlipperSpectrum(capture: Capture?) {
    val bins by produceState(emptyList<Float>(),capture?.id,capture?.time) {
        value = withContext(Dispatchers.Default) { capture?.let { pulseSpectrum(it.pulses) }.orEmpty() }
    }
    val ink=Green
    val grid=Dim.copy(alpha=.23f)
    val range=LocalLook.current.pulseRangeDb.takeIf{it in listOf(30,60,90)} ?: 60
    val peak=if(capture==null) null else bins.indices.maxByOrNull { bins[it] }
    FlipperPlot("pulse spectrum") { plot ->
        Canvas(plot.padding(vertical=6.dp)) {
            for(i in 0..4) {
                val x=size.width*i/4
                drawLine(grid,Offset(x,0f),Offset(x,size.height))
                val y=size.height*i/4
                drawLine(grid,Offset(0f,y),Offset(size.width,y))
            }
            if(peak==null) drawLine(ink,Offset(0f,size.height-1),Offset(size.width,size.height-1),2.dp.toPx())
            else {
                val path=Path()
                bins.forEachIndexed { i, level ->
                    val x=size.width*i/bins.size
                    val y=size.height*((bins[peak]-level)/range).coerceIn(0f,1f)
                    if(i==0) path.moveTo(x,y) else path.lineTo(x,y)
                }
                drawPath(path,ink,style=Stroke(2.dp.toPx()))
            }
        }
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        Text("0 kHz",fontSize=11.sp,color=Dim)
        if(peak!=null) Text(String.format(Locale.US,"Peak band %.2f–%.2f kHz",peak*15.625/128,(peak+1)*15.625/128),fontSize=11.sp,color=ink)
        Text("15.6 kHz",fontSize=11.sp,color=Dim)
    }
    Text("Pulse envelope · relative level · updates with each capture",fontSize=11.sp,color=Dim)
}

@Composable internal fun LiveRadioLevel(samples: List<Int>, markerIndex:Int?=null, onPick:((Int)->Unit)?=null) {
    val ink=Green
    val grid=Dim.copy(alpha=.25f)
    val peak=samples.maxOrNull() ?: return
    val markerColor=Cyan
    val pick by rememberUpdatedState(onPick)
    FlipperPlot("RF level") { plot ->
        Canvas(plot.padding(vertical=5.dp).then(if(onPick==null) Modifier else Modifier.pointerInput(samples.size) {
            detectTapGestures { pos ->
                val index=(pos.x/size.width*63).roundToInt()-(64-samples.size)
                if(index in samples.indices) pick?.invoke(index)
            }
        })) {
            fun y(dbm:Int)=size.height*(1f-(dbm+110).coerceIn(0,80)/80f)
            for(level in -110..-30 step 20) drawLine(grid,Offset(0f,y(level)),Offset(size.width,y(level)))
            val path=Path()
            samples.forEachIndexed { index,level ->
                val x=size.width*(64-samples.size+index)/63f
                if(index==0) path.moveTo(x,y(level)) else path.lineTo(x,y(level))
            }
            markerIndex?.takeIf { it in samples.indices }?.let {
                val x=size.width*(64-samples.size+it)/63f
                drawLine(markerColor,Offset(x,0f),Offset(x,size.height),2.dp.toPx())
            }
            val peakIndex=samples.indexOfLast { it==peak }
            val marker=Offset(size.width*(64-samples.size+peakIndex)/63f,y(peak))
            drawLine(markerColor.copy(alpha=.45f),Offset(0f,marker.y),Offset(size.width,marker.y))
            drawCircle(markerColor,4.dp.toPx(),marker)
            drawPath(path,ink,style=Stroke(2.dp.toPx()))
            samples.lastOrNull()?.let{drawCircle(ink,2.dp.toPx(),Offset(size.width,y(it)))}
        }
    }
    Text("RSSI  ${samples.last()} dBm   ·   Peak  ${samples.maxOrNull()} dBm",color=ink,fontSize=13.sp,fontFamily=MeterFont)
    Text("Last 64 readings · −110 to −30 dBm",color=Dim,fontSize=11.sp)
}

@Composable internal fun UsbPulseActivity(samples:List<PulseActivitySample>,now:Long,start:Long){
    val ink=Green
    val marker=Cyan
    val grid=Dim.copy(alpha=.25f)
    val window=10000L
    val visible=samples.filter{it.timeMs in (now-window+1)..now}
    val peak=visible.maxByOrNull{it.count}
    val scale=LocalLook.current.usbPlotCeiling.takeIf{it>0} ?: (peak?.count ?: 0).coerceAtLeast(1)
    FlipperPlot("USB pulse activity"){plot->
        Canvas(plot.padding(vertical=6.dp)){
            val margin=3.dp.toPx()
            val bottom=size.height-margin
            fun x(time:Long)=size.width*((time-start).coerceAtLeast(0)%window)/window
            fun y(count:Int)=bottom-(bottom-margin)*count.coerceIn(0,scale)/scale
            for(i in 0..4){
                val row=bottom*i/4
                drawLine(grid,Offset(0f,row),Offset(size.width,row))
            }
            val path=Path()
            var previousX=-1f
            for(sample in visible){
                val xx=x(sample.timeMs)
                if(previousX<0f || xx<previousX) path.moveTo(xx,y(sample.count))
                else path.lineTo(xx,y(sample.count))
                previousX=xx
            }
            drawPath(path,ink,style=Stroke(2.dp.toPx()))
            if(start>0){
                val head=x(now)
                drawLine(ink.copy(alpha=.45f),Offset(head,0f),Offset(head,bottom))
                drawCircle(ink,margin,Offset(head,y(visible.lastOrNull()?.count ?: 0)))
            }
            if(peak!=null && peak.count>0){
                val pos=Offset(x(peak.timeMs),y(peak.count))
                drawLine(marker.copy(alpha=.35f),Offset(0f,pos.y),Offset(size.width,pos.y))
                drawCircle(marker,margin,pos)
            }
        }
    }
    Text("Live  ${visible.lastOrNull()?.count ?: 0}   ·   Peak  ${peak?.count ?: 0} pulses / update   ·   10 s",color=ink,fontSize=12.sp,fontFamily=MeterFont)
}

@Composable private fun FlipperPlot(label:String, content:@Composable (Modifier)->Unit) {
    val look=LocalLook.current
    val update=LocalUpdate.current
    ResizePlot(label,look.flipperHeight.coerceIn(80,320),80,320,{update(look.copy(flipperHeight=it))},content)
}

@Composable internal fun SavedRfPeak(peak:RfPeak) {
    val ink=Green
    Text("Peak ${peak.peakDbm} dBm · threshold ${peak.threshold} dBm",color=ink,fontFamily=MeterFont)
    Text("Observation ${peak.spanMs} ms · ${peak.samples.size} RSSI samples",color=Dim,fontSize=12.sp)
    Canvas(Modifier.fillMaxWidth().height(96.dp)) {
        val end=peak.samples.lastOrNull()?.ms?.coerceAtLeast(1) ?: return@Canvas
        val path=Path()
        peak.samples.forEachIndexed { i,r ->
            val x=size.width*r.ms/end
            val y=size.height*(1f-(r.dbm+115).coerceIn(0,95)/95f)
            if(i==0) path.moveTo(x,y) else path.lineTo(x,y)
            drawCircle(ink,2.dp.toPx(),Offset(x,y))
        }
        drawPath(path,ink,style=Stroke(2.dp.toPx()))
    }
    if(peak.clipped) Text("Trace shows the first 256 readings. Peak and duration cover the full observation.",color=Dim,fontSize=11.sp)
}

/** Two fixed channels across time; each cell covers the same polling interval. */
@Composable internal fun DualActivityStrip(samples: List<Pair<Int,Int>>, extAm: Boolean) {
    val am=Green
    val fm=Cyan
    Canvas(Modifier.fillMaxWidth().height(28.dp)) {
        val column=size.width/64f
        val height=size.height/2
        samples.forEachIndexed { index, (internal,external) ->
            val x=(64-samples.size+index)*column
            fun intensity(dbm:Int)=((dbm+110)/80f).coerceIn(.08f,1f)
            drawRect(am.copy(alpha=intensity(if(extAm) external else internal)),Offset(x,0f),
                androidx.compose.ui.geometry.Size(column,height-1f))
            drawRect(fm.copy(alpha=intensity(if(extAm) internal else external)),Offset(x,height),
                androidx.compose.ui.geometry.Size(column,height-1f))
        }
    }
}

@Composable internal fun DualReview(trace:DualTrace,extAm:Boolean,hz:Long) {
    var frozen by remember(extAm) { mutableStateOf<DualWindow?>(null) }
    var saving by remember(extAm) { mutableStateOf<DualEvent?>(null) }
    saving?.let { SaveDualEvent(it){ saving=null } }
    val points=frozen?.points ?: trace.live
    val index=frozen?.marker
    val pick:(Int)->Unit={ i -> if(i in points.indices) frozen=(frozen ?: DualWindow(points,i)).copy(marker=i) }
    DualActivityStrip(points.map { it.am to it.fm },false)
    Row {
        TextButton(enabled=trace.last!=null,onClick={ frozen=trace.last }) { Text("Last peak") }
        TextButton(enabled=frozen!=null,onClick={ frozen=null }) { Text("Return to live") }
    }
    Text(if(frozen==null) "Live · tap a trace to inspect" else "Held · reception continues",color=Dim,fontSize=12.sp)
    Row {
        TextButton(enabled=trace.named!=null,onClick={frozen=trace.named}){Text("Princeton frame")}
        TextButton(enabled=points.isNotEmpty(),onClick={
            val w=frozen ?: trace.named ?: trace.last ?: DualWindow(points,points.lastIndex)
            saving=DualEvent(if(w.frame!=null)"Princeton" else "Dual peak",hz,extAm,w)
        }){Text("Save event")}
        TextButton(onClick={PocketBle.swapDual.set(true)}){Text("Swap radios")}
    }
    frozen?.let { DualEventChart(it,pick) }
    points.getOrNull(index ?: -1)?.let { p ->
        val stamp=java.text.SimpleDateFormat("HH:mm:ss.SSS",Locale.getDefault()).format(java.util.Date(p.timeMs))
        fun delta(value:Int,floor:Int?)=floor?.let { " (%+d dB)".format(value-it) } ?: ""
        Text("Phone time  "+stamp,fontFamily=MeterFont,color=Dim)
        Text("AM  ${p.am} dBm${delta(p.am,p.amFloor)}   ·   FM  ${p.fm} dBm${delta(p.fm,p.fmFloor)}",fontFamily=MeterFont,color=Cyan)
        Text("Change from recent median · paired interval peaks",color=Dim,fontSize=11.sp)
    }
    Text(if(extAm) "AM / OOK · EXT" else "AM / OOK · INT",color=Green)
    LiveRadioLevel(points.map { it.am },index,pick)
    Text(if(extAm) "FM / 2-FSK · INT" else "FM / 2-FSK · EXT",color=Cyan)
    LiveRadioLevel(points.map { it.fm },index,pick)
}
