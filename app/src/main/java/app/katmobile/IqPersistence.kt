package app.katmobile

import androidx.core.graphics.createBitmap
import android.graphics.Bitmap
import android.graphics.Paint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.conflate
import kotlin.math.sqrt

internal fun IqDensity.image(colors: IntArray, peakColor: Int?): Bitmap {
    val pixels = IntArray(hits.size) { i ->
        val count = hits[i]
        when {
            peakColor != null && peak[i % 256] == i / 256 -> peakColor
            count == 0 -> colors.first()
            else -> colors[64 + (191 * sqrt(count.toFloat()/frames)).toInt()]
        }
    }
    return Bitmap.createBitmap(pixels,256,107,Bitmap.Config.ARGB_8888)
}

internal fun densityPng(image: Bitmap, spec: IqSpec, frame: IqDensity, peaks: Boolean): Bitmap {
    val result = createBitmap(1152,600)
    val canvas = android.graphics.Canvas(result)
    canvas.drawColor(android.graphics.Color.rgb(12,18,24))
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize=24f; color=android.graphics.Color.WHITE }
    canvas.drawText("KAT  /  Spectrum persistence     " + iqTime(frame.first,spec.rate) + " – " +
        iqTime(frame.last,spec.rate) + "     " + frame.frames + " FFTs" + if(peaks) "     Peak hold" else "",56f,46f,paint)
    canvas.drawBitmap(image,null,android.graphics.Rect(80,80,1104,508),null)
    for (db in 0 downTo -100 step 20) canvas.drawText(db.toString(),12f,114f-db*4f,paint)
    canvas.drawText("dBFS",10f,78f,paint)
    for (i in 0..2) {
        paint.textAlign = listOf(Paint.Align.LEFT,Paint.Align.CENTER,Paint.Align.RIGHT)[i]
        canvas.drawText(mhzLabel(spec.center+(i-1)*spec.rate/2L)+" MHz",80f+512f*i,554f,paint)
    }
    return result
}

@Composable internal fun PersistencePanel(source: IqPreview, spec: IqSpec, position: Long, options: DensitySettings, change:(DensitySettings)->Unit, report: (String)->Unit) {
    val seconds=options.seconds
    val frozen=options.frozen
    val reset=options.reset
    val peaks=options.peak
    val palette = LocalLook.current.palette
    val colors = remember(palette) { IntArray(256) { waterColor(palette,it/255f).toArgb() } }
    val peakColor = if(peaks) Color.White.toArgb() else null
    LaunchedEffect(position < reset, frozen) { if (position < reset && frozen == null) change(options.copy(reset=0)) }
    val target by rememberUpdatedState(frozen ?: position)
    var plot by remember(source,seconds,reset,colors,peakColor) { mutableStateOf<Pair<IqDensity,Bitmap>?>(null) }
    LaunchedEffect(source,seconds,reset,colors,peakColor) {
        try {
            snapshotFlow { target }.conflate().collect { at ->
                plot = withContext(Dispatchers.IO) {
                    val frame = source.density(at,seconds,reset)
                    frame to frame.image(colors,peakColor)
                }
            }
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) { report(e.message ?: "Could not read IQ data") }
    }
    val resolver = androidx.compose.ui.platform.LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Pair<IqDensity,Bitmap>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val captured = pending
        pending = null
        if (uri != null && captured == null) report("Plot changed. Please save the PNG again.")
        if (uri != null && captured != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val png = densityPng(captured.second,spec,captured.first,peaks)
                    requireNotNull(resolver.openOutputStream(uri,"wt")).use {
                        check(png.compress(Bitmap.CompressFormat.PNG,100,it))
                    }
                }
                report("PNG saved")
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) { report("Could not save PNG") }
        }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        for (s in listOf(1,4,10)) FilterChip(seconds==s,{change(options.copy(seconds=s,reset=0))},{Text("$s s")})
        FilterChip(peaks,{change(options.copy(peak=!peaks))},{Text("Peak hold")})
    }
    val current = plot
    if (current != null) {
        Row(Modifier.height(164.dp)) {
            Column(Modifier.fillMaxHeight().padding(end=6.dp),verticalArrangement=Arrangement.SpaceBetween) {
                for (label in listOf("+6","−21","−47","−74","−100")) Text(label,fontSize=10.sp,color=Dim,fontFamily=MeterFont)
            }
            val bitmap = current.second.asImageBitmap()
            Canvas(Modifier.weight(1f).fillMaxHeight()) {
                drawImage(bitmap,dstSize=IntSize(size.width.toInt(),size.height.toInt()),filterQuality=FilterQuality.None)
                for (i in 1..3) {
                    val x = i*size.width/4
                    val y = i*size.height/4
                    drawLine(Color.White.copy(.14f),androidx.compose.ui.geometry.Offset(x,0f),androidx.compose.ui.geometry.Offset(x,size.height))
                    drawLine(Color.White.copy(.14f),androidx.compose.ui.geometry.Offset(0f,y),androidx.compose.ui.geometry.Offset(size.width,y))
                }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            for (i in -1..1) Text(mhzLabel(spec.center+i*spec.rate/2L)+" MHz",fontSize=11.sp,color=Dim)
        }
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("dBFS  ·  Rare",color=Dim,fontSize=12.sp)
            Box(Modifier.weight(1f).height(6.dp).background(Brush.horizontalGradient(
                listOf(Color(colors[64]),Color(colors[160]),Color(colors[255])))))
            Text("Frequent",color=Dim,fontSize=12.sp)
            Text(if(current.first.frames==1) "1 FFT" else current.first.frames.toString()+" FFTs",fontFamily=MeterFont,color=Cyan,fontSize=12.sp)
        }
        Text(iqTime(current.first.first,spec.rate)+" – "+iqTime(current.first.last,spec.rate) +
            if(frozen!=null) "  ·  Frozen" else "  ·  Sampled",fontSize=12.sp,color=Dim)
    } else Box(Modifier.fillMaxWidth().height(240.dp),contentAlignment=Alignment.Center) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
        TextButton(onClick={change(options.copy(frozen=if(frozen==null) position else null))}) { Text(if(frozen==null) "Freeze" else "Resume") }
        TextButton(onClick={change(options.copy(reset=position.coerceAtMost(source.total-1),frozen=null))}) { Text("Reset") }
        TextButton(enabled=current!=null,onClick={pending=current;picker.launch("KAT-persistence.png")}) { Text("Save PNG") }
    }
}
