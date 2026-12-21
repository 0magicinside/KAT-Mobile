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
import androidx.core.content.edit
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

@Composable internal fun PreviewGraph(source: IqPreview, position: Long, zoom: Int, notes: List<IqNote>, modifier:Modifier=Modifier, failed: (String) -> Unit) {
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
    val colorsByKind = noteColors()
    val background = Bg
    val grid = MaterialTheme.colorScheme.onBackground.copy(alpha = .12f)
    val accent = Cyan
    Canvas(modifier.background(background, MaterialTheme.shapes.medium)) {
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
        val row = (size.height-h)/f.rows.size
        for (note in notes) {
            val from = (maxOf(note.start, f.firstSample)-f.firstSample)/f.step
            if (note.end <= f.firstSample || from >= f.rows.size) continue
            val to = minOf(f.rows.size.toLong(), (note.end-1-f.firstSample)/f.step+1)
            val tint = note.tint(colorsByKind)
            drawRect(tint.copy(alpha=.20f), Offset(0f,h+row*from.toFloat()), androidx.compose.ui.geometry.Size(w,row*(to-from).toFloat()))
            drawLine(tint,Offset(0f,h+row*from.toFloat()),Offset(5.dp.toPx(),h+row*from.toFloat()),3.dp.toPx())
        }
        val y = h + (size.height-h)*(f.cursor+.5f)/f.rows.size
        drawLine(Color.White.copy(.8f),Offset(0f,y),Offset(w,y),1.dp.toPx())
    }
}

@Composable internal fun IqPlayer(file: File, close: () -> Unit) {
    var path by rememberSaveable(file.path) { mutableStateOf(file.path) }
    var initial by rememberSaveable(file.path) { mutableStateOf<Long?>(null) }
    key(path) {
        PlayerContent(File(path),initial,close) { selected,sample ->
            initial=sample
            path=selected.path
        }
    }
}

@Composable private fun PlayerContent(file: File,initial:Long?,close:()->Unit,open:(File,Long)->Unit) {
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
    val resumeKey="position:"+file.name
    var at by rememberSaveable(file.path) {
        mutableLongStateOf((initial ?: iqMarks(context).getLong(resumeKey,0)).coerceIn(0,total))
    }
    var loop by rememberSaveable { mutableStateOf(false) }
    var repeats by rememberSaveable { mutableLongStateOf(0L) }
    var page by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    val landscape=androidx.compose.ui.platform.LocalConfiguration.current.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE
    var editingNote by rememberSaveable { mutableStateOf<Int?>(null) }
    // Rotating to landscape opens fullscreen — except over an annotation being written, which
    // fullscreen would take out of composition and lose.
    var full by rememberSaveable(landscape) { mutableStateOf(landscape && editingNote == null) }
    var options by remember(file) { mutableStateOf(context.readPlayerOptions()) }
    var density by remember(file) { mutableStateOf(DensitySettings(seconds=options.seconds,peak=options.peak)) }
    val palette=LocalLook.current.palette
    val colors=remember(palette){IntArray(256){waterColor(palette,it/255f).toArgb()}}
    val speed=options.speed
    val zoom=options.zoom
    var persistence by rememberSaveable(file.path) { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var marks by remember(file) { mutableStateOf(readMarks(context,file.name).filter { it in 0..total }) }
    var start by rememberSaveable { mutableStateOf<Long?>(null) }
    var end by rememberSaveable { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf("") }
    var clipPath by rememberSaveable(file.path) { mutableStateOf<String?>(null) }
    var export by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var recordedMode by remember(file) { mutableStateOf<String?>(null) }
    var notes by remember(file) { mutableStateOf<List<IqNote>?>(null) }
    val notePalette = noteColors()
    val scroll = rememberScrollState()
    LaunchedEffect(file) {
        try {
            val (mode, savedNotes) = withContext(Dispatchers.IO) {
                val metadata=file.iqMetadata()
                metadata.recordedMode() to parseNotes(metadata["annotations"],total)
            }
            recordedMode = mode
            notes = savedNotes
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) { message="Cannot read annotations" }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        fun persist() { iqMarks(context).edit { putLong(resumeKey,at) } }
        val observer = LifecycleEventObserver { _, event ->
            if(event == Lifecycle.Event.ON_PAUSE) { playing=false;persist() }
        }
        lifecycle.addObserver(observer)
        onDispose { persist();lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(playing,speed,loop,start,end) {
        if (!playing) return@LaunchedEffect
        val a=start ?: 0L
        val b=end ?: total
        val looping=loop && b>a
        if(looping && at !in a until b) at=a
        val origin=at
        val count=repeats
        val then=SystemClock.elapsedRealtime()
        while (looping || at<total) {
            delay(40)
            val advance=((SystemClock.elapsedRealtime()-then)*rate.toDouble()*speed/1000).toLong()
            if(looping) {
                val tick=loopTick(origin,advance,a,b)
                at=tick.sample
                repeats=count+tick.repeats
            } else at=(origin+advance).coerceAtMost(total)
        }
        playing=false
    }
    fun seek(p: Long) { playing=false; at=p.coerceIn(0,total) }
    fun updateMarks(values: List<Long>) {
        marks=values.sorted()
        writeMarks(context,file.name,marks)
    }
    var window by remember(file) { mutableStateOf(iqViewport(at,total,zoom)) }
    fun center() { window=iqViewport(at,total,zoom) }
    fun setOptions(next:PlayerOptions) {
        if(next.zoom!=options.zoom) window=iqViewport(at,total,next.zoom)
        if(next.seconds!=options.seconds || next.peak!=options.peak)
            density=density.copy(seconds=next.seconds,peak=next.peak,reset=0)
        options=next
        context.storePlayerOptions(next)
    }
    LaunchedEffect(at,zoom) { if(at !in window || zoom==1) center() }
    fun toggle() { if(at==total) at=0;playing=!playing }
    fun range(a:Long,b:Long,play:Boolean) {
        start=a;end=b;clipPath=null;message="";loop=play;repeats=0
        at=a;center();playing=play;page=""
        scope.launch {scroll.scrollTo(0)}
    }
    fun capture(type:String) {
        if(busy) return
        page="";busy=true;playing=false
        val sample=at
        val options=density
        val z=zoom
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    captureShot(context.shotStore(),file,source,spec,sample,z,type,colors,options)
                }
                message=type+" saved to Gallery"
            } catch(e:CancellationException){ throw e }
            catch(e:Exception){message=e.message ?: "Snapshot failed"}
            finally {
                busy=false
                if(full && isActive) android.widget.Toast.makeText(context,message,android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    BackHandler { if(!busy && !export) close() }
    if (page=="doctor") ResearchDialog(file=file,close={page=""})
    when(page) {
        "help" -> { PlayerHelp {page=""};return }
        "settings" -> { PlayerSettings(options,::setOptions) {page=""};return }
        "gallery" -> {
            ShotGallery({page=""}) { selected,sample ->
                page="";loop=false;density=density.copy(frozen=null,reset=0)
                if(selected==file) { seek(sample);center();scope.launch {scroll.scrollTo(0)} }
                else open(selected,sample)
            }
            return
        }
        "report" -> {
            ReportPanel(file,source,spec,at,zoom,notes.orEmpty()){page=""}
            return
        }
        "range" -> RangeEditor(start ?: 0,end ?: total,rate,total,{page=""},::range)
        "snapshot" -> AlertDialog(onDismissRequest={page=""},title={Text("Save snapshot")},
            text={Column {
                Text("Keep a local image linked to this recording.",color=Dim)
                for(type in listOf("Spectrum","Waterfall","Persistence"))
                    OutlinedButton(modifier=Modifier.fillMaxWidth(),onClick={capture(type)}) {Text(type)}
            }},confirmButton={TextButton(onClick={page=""}){Text("Cancel")}})
    }
    if(full) {
        FullPlot(source,spec,zoom,at,notes.orEmpty(),persistence,density,playing,::seek,::toggle,
            {density=density.copy(frozen=if(it) at else null)},
            {playing=false;page="snapshot"},{full=false},{message=it;full=false})
        return
    }
    if (export) clipPath?.let { path ->
        RecordingActions(File(path), false, false, false, { export=false }, null)
    }
    Surface(Modifier.fillMaxSize(),color=Panel,contentColor=MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=18.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TextButton(enabled=!busy,onClick={menu=true}) {
                        Text("Studio ▾",color=Cyan,fontFamily=MeterFont,fontSize=16.sp)
                    }
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                        fun action(block:()->Unit) {menu=false;playing=false;block()}
                        DropdownMenuItem({Text("Recording Doctor")},{action {page="doctor"}})
                        DropdownMenuItem({Text("Snapshot")},{action {page="snapshot"}})
                        DropdownMenuItem({Text("Gallery")},{action {page="gallery"}})
                        DropdownMenuItem({Text("A/B range")},{action {page="range"}})
                        DropdownMenuItem({Text("Fullscreen")},{menu=false;full=true})
                        DropdownMenuItem({Text("Create report")},{action {page="report"}},enabled=notes!=null)
                        HorizontalDivider()
                        DropdownMenuItem({Text("Player settings")},{action {page="settings"}})
                        DropdownMenuItem({Text("Quick help")},{action {page="help"}})
                    }
                }
                OutlinedButton(onClick={persistence=!persistence;scope.launch { scroll.scrollTo(0) }}) {
                    Text(if(persistence) "Waterfall" else "Persistence")
                }
                TextButton(enabled=!busy,onClick=close){Text("Done")}
            }
            Column(Modifier.weight(1f).verticalScroll(scroll), verticalArrangement=Arrangement.spacedBy(5.dp)) {
                Text(file.name,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=13.sp)
                Text("Recording mode · "+(recordedMode ?: "Not recorded"),color=Cyan,fontSize=12.sp)
                Text("${format.label}  ·  ${rate/1e6} MS/s  ·  ${spec.center/1e6} MHz",color=Dim,fontSize=12.sp)
                if (persistence) {
                    PersistencePanel(source,spec,at,density,{next->
                        if(next.seconds!=options.seconds || next.peak!=options.peak)
                            setOptions(options.copy(seconds=next.seconds,peak=next.peak))
                        density=next
                    }) { message=it }
                } else {
                    PreviewGraph(source,at,zoom,notes.orEmpty(),Modifier.fillMaxWidth().height(164.dp)) { playing=false;message=it }
                    Text("Spectrum  /  Waterfall   ·   sampled preview",color=Dim,fontSize=12.sp)
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(iqTime(at,rate),Modifier.weight(1f),fontFamily=MeterFont,color=Green,fontSize=19.sp)
                    Text(iqTime(total,rate),fontFamily=MeterFont,color=Dim)
                    TextButton(onClick={ setOptions(options.copy(zoom=if(zoom>=16) 1 else zoom*2)) }) { Text("${zoom}× zoom") }
                }
                val span = window.last-window.first
                val markColor = Green
                Canvas(Modifier.fillMaxWidth().padding(horizontal=10.dp).height(8.dp)) {
                    for (n in notes.orEmpty()) {
                        val segment = n.clipped(IqSampleRange(window.first,window.last)) ?: continue
                        val x = size.width * (segment.start.toDouble()/span).toFloat()
                        val right = size.width * (segment.end.toDouble()/span).toFloat()
                        drawLine(n.tint(notePalette),Offset(x,2.dp.toPx()),Offset(maxOf(right,x+2.dp.toPx()),2.dp.toPx()),4.dp.toPx())
                    }
                    for(m in marks) if(m in window) {
                        val x = size.width*((m-window.first).toDouble()/span).toFloat()
                        drawLine(markColor,Offset(x,0f),Offset(x,size.height),3.dp.toPx())
                    }
                }
                Slider(value=((at-window.first).toDouble()/span).toFloat().coerceIn(0f,1f),
                    onValueChange={ seek(window.first+(span.toDouble()*it).toLong()) })
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
                    TextButton(modifier=Modifier.weight(1f),onClick={seek(at-1024)},contentPadding=PaddingValues(2.dp)){Text("−FFT")}
                    TextButton(modifier=Modifier.weight(1f),contentPadding=PaddingValues(2.dp),onClick={seek(at-rate*10L)}) { Text("−10 s") }
                    Button(onClick=::toggle) { Text(if(playing)"Pause" else "Play") }
                    TextButton(modifier=Modifier.weight(1f),contentPadding=PaddingValues(2.dp),onClick={seek(at+rate*10L)}) { Text("+10 s") }
                    TextButton(modifier=Modifier.weight(1f),onClick={seek(at+1024)},contentPadding=PaddingValues(2.dp)){Text("+FFT")}
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                    for(v in playerSpeeds) {
                        TextButton(onClick={setOptions(options.copy(speed=v))},contentPadding=PaddingValues(4.dp),modifier=Modifier.weight(1f)) {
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
                notes?.let { items ->
                    NotePanel(items,rate,at,total,start,end,!busy,editingNote,{editingNote=it},{playing=false},{
                        seek(it)
                        center()
                        scope.launch { scroll.animateScrollTo(0) }
                    },{range(it.start,it.end,true)}) { updated ->
                        busy=true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { file.saveNotes(updated) }
                                notes=updated
                                message=""
                            } catch(e: CancellationException) { throw e }
                            catch(e: Exception) { message="Could not save annotations" }
                            finally { busy=false }
                        }
                    }
                }
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(modifier=Modifier.weight(1f),enabled=!busy,onClick={loop=false;repeats=0;start=at;clipPath=null;message=""}) {Text("A  "+(start?.let { iqTime(it,rate) } ?: "Set start"))}
                TextButton(modifier=Modifier.weight(1f),enabled=!busy,onClick={loop=false;repeats=0;end=at;clipPath=null;message=""}) {Text("B  "+(end?.let { iqTime(it,rate) } ?: "Set end"))}
            }
            val a=start
            val b=end
            if(a!=null && b!=null && b>a) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    FilterChip(loop,{loop=!loop;repeats=0;if(loop) {at=a;playing=true}},{Text(if(loop) "Loop · "+repeats else "Loop A/B")})
                    TextButton(onClick={playing=false;page="range"}) { Text("Edit range") }
                    TextButton(onClick={loop=false;start=null;end=null;clipPath=null;message=""}) {Text("Clear")}
                }
            }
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
