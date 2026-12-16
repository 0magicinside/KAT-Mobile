package app.katmobile

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.conflate

private fun IqFrame.image(colors: IntArray): ImageBitmap {
    val pixels = IntArray(256 * rows.size) { i ->
        val power = ((rows[i / 256][i % 256] + 85f) / 75f).coerceIn(0f, 1f)
        colors[(power * 255).toInt()]
    }
    return Bitmap.createBitmap(pixels,256,rows.size,Bitmap.Config.ARGB_8888).asImageBitmap()
}

@Composable private fun PreviewGraph(source: IqPreview, position: Long, zoom: Int, failed: (String) -> Unit) {
    val palette = LocalLook.current.palette
    val colors = remember(palette) { IntArray(256) { waterColor(palette, it / 255f).toArgb() } }
    val target by rememberUpdatedState(position to zoom)
    var rendered by remember(source) { mutableStateOf<Pair<IqFrame,ImageBitmap>?>(null) }
    LaunchedEffect(source,colors) {
        try {
            snapshotFlow { target }.conflate().collect { (at, z) ->
                rendered = withContext(Dispatchers.IO) {
                    val f = source.frame(at,z)
                    f to f.image(colors)
                }
            }
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) { failed(e.message ?: "Could not read IQ data") }
    }
    val background = Bg
    val grid = MaterialTheme.colorScheme.onBackground.copy(alpha = .12f)
    val accent = Cyan
    Canvas(Modifier.fillMaxWidth().height(164.dp).background(background, MaterialTheme.shapes.medium)) {
        val (f, image) = rendered ?: return@Canvas
        val h = size.height * .46f
        val w = size.width
        for(i in 1..7) drawLine(grid,Offset(i*w/8,0f),Offset(i*w/8,h))
        for(i in 1..3) drawLine(grid,Offset(0f,i*h/4),Offset(w,i*h/4))
        val path = Path()
        f.trace.forEachIndexed { i, level ->
            val y = h * (1f - ((level+100)/106f).coerceIn(0f,1f))
            if(i==0) path.moveTo(0f,y) else path.lineTo(w*i/255,y)
        }
        drawPath(path,accent,style=Stroke(1.4.dp.toPx()))
        drawImage(image,dstOffset=IntOffset(0,h.toInt()),dstSize=IntSize(w.toInt(),(size.height-h).toInt()))
        val y = h + (size.height-h)*(f.cursor+.5f)/f.rows.size
        drawLine(Color.White.copy(.8f),Offset(0f,y),Offset(w,y),1.dp.toPx())
    }
}

@Composable internal fun IqPlayer(file: File, close: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val lightPanel = Panel.luminance() > .45f
    DisposableEffect(view, lightPanel) {
        val controller = (context as? android.app.Activity)?.let { WindowCompat.getInsetsController(it.window, view) }
        val old = controller?.isAppearanceLightStatusBars
        controller?.isAppearanceLightStatusBars = lightPanel
        onDispose { if (old != null) controller.isAppearanceLightStatusBars = old }
    }
    val format = requireNotNull(IqFormat.fromName(file.name))
    val spec = remember(file) { runCatching { StateFormat.iqSpec(file.name,Hub.settings.value) }.getOrNull() }
    val source = remember(file) { runCatching { IqPreview(file,format,requireNotNull(spec).rate) }.getOrNull() }
    if (source == null || spec == null) {
        AlertDialog(onDismissRequest=close,title={Text("Cannot open recording")},
            text={Text("Check the sample rate and file length. IQ pairs must be complete.")},
            confirmButton={TextButton(onClick=close){Text("Close")}})
        return
    }
    val total = source.total
    val rate = source.rate
    var at by rememberSaveable(file.path) { mutableLongStateOf(0) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    var zoom by rememberSaveable { mutableIntStateOf(1) }
    var playing by remember { mutableStateOf(false) }
    var marks by remember(file) { mutableStateOf(readMarks(context,file.name).filter { it in 0..total }) }
    var start by rememberSaveable { mutableStateOf<Long?>(null) }
    var end by rememberSaveable { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf("") }
    var clipPath by rememberSaveable(file.path) { mutableStateOf<String?>(null) }
    var export by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if(event == Lifecycle.Event.ON_PAUSE) playing = false }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(playing,speed) {
        if (!playing) return@LaunchedEffect
        val origin = at
        val then = SystemClock.elapsedRealtime()
        while (at < total) {
            delay(60)
            at = (origin + ((SystemClock.elapsedRealtime()-then)*rate.toDouble()*speed/1000).toLong()).coerceAtMost(total)
        }
        playing = false
    }
    fun seek(p: Long) { playing=false; at=p.coerceIn(0,total) }
    fun updateMarks(values: List<Long>) {
        marks=values.sorted()
        writeMarks(context,file.name,marks)
    }
    var window by remember(file) { mutableStateOf(iqViewport(at,total,zoom)) }
    fun center() { window=iqViewport(at,total,zoom) }
    LaunchedEffect(at,zoom) { if(at !in window || zoom==1) center() }
    BackHandler { if(!busy && !export) close() }
    if (export) clipPath?.let { path ->
        RecordingActions(File(path), false, false, false, { export=false }, null)
    }
    Surface(Modifier.fillMaxSize(),color=Panel,contentColor=MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=18.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("IQ PLAYER",Modifier.weight(1f),fontFamily=MeterFont,color=Cyan,fontSize=18.sp)
                TextButton(enabled=!busy,onClick=close){Text("Done")}
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(5.dp)) {
                Text(file.name,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=13.sp)
                Text("${format.label}  ·  ${rate/1e6} MS/s  ·  ${spec.center/1e6} MHz",color=Dim,fontSize=12.sp)
                PreviewGraph(source,at,zoom) { playing=false;message=it }
                Text("Spectrum  /  Waterfall   ·   sampled preview",color=Dim,fontSize=12.sp)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(iqTime(at,rate),Modifier.weight(1f),fontFamily=MeterFont,color=Green,fontSize=19.sp)
                    Text(iqTime(total,rate),fontFamily=MeterFont,color=Dim)
                    TextButton(onClick={ zoom=if(zoom>=16) 1 else zoom*2;center() }) { Text("${zoom}× zoom") }
                }
                val span = window.last-window.first
                val markColor = Green
                Canvas(Modifier.fillMaxWidth().padding(horizontal=10.dp).height(8.dp)) {
                    for(m in marks) if(m in window) {
                        val x = size.width*((m-window.first).toDouble()/span).toFloat()
                        drawLine(markColor,Offset(x,0f),Offset(x,size.height),3.dp.toPx())
                    }
                }
                Slider(value=((at-window.first).toDouble()/span).toFloat().coerceIn(0f,1f),
                    onValueChange={ seek(window.first+(span.toDouble()*it).toLong()) })
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
                    TextButton(onClick={seek(at-rate*10L)}) { Text("−10 s") }
                    Button(onClick={ if(at==total) at=0; playing=!playing }) { Text(if(playing)"Pause" else "Play") }
                    TextButton(onClick={seek(at+rate*10L)}) { Text("+10 s") }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                    for(v in listOf(.25f,.5f,1f,2f,4f)) {
                        TextButton(onClick={speed=v},contentPadding=PaddingValues(4.dp),modifier=Modifier.weight(1f)) {
                            Text(v.toString().removeSuffix(".0")+"×",color=if(speed==v) Green else Dim)
                        }
                    }
                }
                HorizontalDivider()
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("BOOKMARKS  ·  ${marks.size}",Modifier.weight(1f),color=Cyan,fontFamily=MeterFont,fontSize=13.sp)
                    TextButton(enabled=at !in marks && marks.size<64,onClick={updateMarks(marks+at)}) {Text("+ Bookmark")}
                }
                if(marks.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    marks.forEach { m ->
                        OutlinedButton(onClick={seek(m);center()}) {Text(iqTime(m,rate),color=if(m==at) Green else Cyan)}
                    }
                }
                if(at in marks) TextButton(onClick={updateMarks(marks-at)}) {Text("Remove bookmark")}
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(modifier=Modifier.weight(1f),enabled=!busy,onClick={start=at;clipPath=null;message=""}) {Text("A  "+(start?.let { iqTime(it,rate) } ?: "Set start"))}
                TextButton(modifier=Modifier.weight(1f),enabled=!busy,onClick={end=at;clipPath=null;message=""}) {Text("B  "+(end?.let { iqTime(it,rate) } ?: "Set end"))}
            }
            val a=start
            val b=end
            if(a!=null && b!=null && b<=a) Text("Choose an end after the start.",color=Dim)
            if(message.isBlank() && a!=null && b!=null && b>a) Text("Selection  ·  "+iqTime(b-a,rate)+"  ·  "+((b-a)*format.bytesPerPair)+" bytes",color=Dim,fontSize=12.sp)
            if(message.isNotBlank()) Text(message,color=Cyan,fontSize=13.sp)
            if(clipPath!=null) Button(modifier=Modifier.fillMaxWidth(),onClick={playing=false;export=true}) {
                Text("Export clip")
            } else OutlinedButton(modifier=Modifier.fillMaxWidth(),enabled=!busy && a!=null && b!=null && b>a,onClick={
                val range=IqSampleRange(requireNotNull(a),requireNotNull(b))
                playing=false; busy=true
                scope.launch {
                    try {
                        val info=AnalysisResult(file.name,total*format.bytesPerPair,rate,spec.target,emptyMap(),samplePairs=total)
                        clipPath=saveClip(context,Uri.fromFile(file),info,range).path
                        message="Clip saved to IQ archive"
                    } catch(e:CancellationException){throw e}
                    catch(e:Exception){message=e.message ?: "Could not save clip"}
                    finally {busy=false}
                }
            }) {Text(if(busy)"Saving…" else "Save IQ clip")}
            Spacer(Modifier.height(8.dp))
        }
    }
}
