package app.katmobile

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import java.io.File
import kotlinx.coroutines.*

import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

internal data class LoopTick(val sample:Long,val repeats:Long)
internal fun loopTick(origin:Long,elapsedSamples:Long,start:Long,end:Long):LoopTick {
    require(start>=0 && end>start && elapsedSamples>=0)
    val length=end-start
    val pos=if(origin in start until end) origin-start else 0
    val offset=pos+elapsedSamples%length
    return LoopTick(start+offset%length,elapsedSamples/length+offset/length)
}

internal fun parseSeconds(text:String,rate:Int,total:Long):Long? = runCatching {
    require(text.length<=24 && text.matches(Regex("[0-9]+([.,][0-9]{1,10})?")))
    val sample=text.replace(',','.').toBigDecimal().multiply(rate.toBigDecimal())
    require(sample<=total.toBigDecimal())
    sample.setScale(0,java.math.RoundingMode.HALF_UP).longValueExact()
}.getOrNull()

@Composable internal fun RangeEditor(start:Long,end:Long,rate:Int,total:Long,close:()->Unit,
    apply:(Long,Long,Boolean)->Unit) {
    fun seconds(n:Long)=n.toBigDecimal().divide(rate.toBigDecimal(),10,java.math.RoundingMode.DOWN)
        .stripTrailingZeros().toPlainString()
    var a by rememberSaveable { mutableStateOf(seconds(start)) }
    var b by rememberSaveable { mutableStateOf(seconds(end)) }
    val first=parseSeconds(a,rate,total)
    val last=parseSeconds(b,rate,total)
    val valid=first!=null && last!=null && first<last
    AlertDialog(onDismissRequest=close,title={ Text("A/B range") },text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Recording length  ·  "+seconds(total)+" s",color=Dim)
            OutlinedTextField(a,{a=it.take(24)},label={Text("A (seconds)")},singleLine=true)
            OutlinedTextField(b,{b=it.take(24)},label={Text("B (seconds)")},singleLine=true)
            if(!valid) Text("Choose A before B within the recording.",color=MaterialTheme.colorScheme.error)
            else Text((last!!-first!!).toString()+" sample pairs",color=Cyan)
        }
    },dismissButton={TextButton(onClick=close){Text("Cancel")}},confirmButton={
        TextButton(enabled=valid,onClick={apply(first!!,last!!,false)}) {Text("Set A/B")}
        Button(enabled=valid,onClick={apply(first!!,last!!,true)}) {Text("Loop")}
    })
}

internal data class DensitySettings(val seconds:Int=4,val reset:Long=0,val frozen:Long?=null,val peak:Boolean=false)

internal suspend fun captureShot(store:ShotStore,file:File,source:IqPreview,spec:IqSpec,
    position:Long,zoom:Int,type:String,colors:IntArray,options:DensitySettings) {
    val sample=if(type=="Persistence") options.frozen ?: position else position
    val frame=if(type=="Persistence") null else source.frame(sample,zoom)
    val shot=StudioShot(title=type+" "+iqTime(sample,spec.rate),type=type,source=file.name,sample=sample,
        rate=spec.rate,center=spec.center,size=file.length(),trace=if(type=="Spectrum") requireNotNull(frame).trace.finiteTrace() else emptyList())
    val bitmap=when(type) {
        "Spectrum" -> spectrumChart(shot)
        "Waterfall" -> waterfallChart(requireNotNull(frame),colors,spec)
        else -> {
            val d=source.density(sample,options.seconds,options.reset)
            densityPng(d.image(colors,if(options.peak) android.graphics.Color.WHITE else null),spec,d,options.peak)
        }
    }
    store.save(shot,bitmap)
}

@Composable internal fun FullPlot(source:IqPreview,spec:IqSpec,zoom:Int,at:Long,notes:List<IqNote>,persistence:Boolean,
    options:DensitySettings,playing:Boolean,seek:(Long)->Unit,toggle:()->Unit,
    freeze:(Boolean)->Unit,snapshot:()->Unit,close:()->Unit,report:(String)->Unit) {
    val view=LocalView.current
    val activity=LocalContext.current as? android.app.Activity
    DisposableEffect(view,activity) {
        val controller=activity?.let { WindowCompat.getInsetsController(it.window,view) }
        val bars=WindowInsetsCompat.Type.systemBars()
        val old=controller?.systemBarsBehavior
        val insets=androidx.core.view.ViewCompat.getRootWindowInsets(view)
        controller?.systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(bars)
        onDispose {
            if(old!=null) controller.systemBarsBehavior=old
            for(type in listOf(WindowInsetsCompat.Type.statusBars(),WindowInsetsCompat.Type.navigationBars()))
                if(insets?.isVisible(type)!=false) controller?.show(type)
        }
    }
    var visible by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var scale by remember { mutableFloatStateOf(1f) }
    var activityCount by remember { mutableIntStateOf(0) }
    val pos by rememberUpdatedState(at)
    val currentSeek by rememberUpdatedState(seek)
    LaunchedEffect(activityCount,visible,locked,playing) {
        if(visible && !locked) { delay(4200);visible=false }
    }
    BackHandler { if(locked) locked=false else close() }
    Box(Modifier.fillMaxSize().background(Bg).clipToBounds()) {
        Box(Modifier.fillMaxSize().pointerInput(locked) {
            detectTapGestures(onTap={ visible=!visible },onDoubleTap={if(!locked) scale=1f})
        }.pointerInput(locked) {
            if(!locked) detectTransformGestures { _,pan,factor,_ ->
                scale=(scale*factor).coerceIn(1f,8f)
                if(factor==1f && pan.x!=0f) currentSeek(pos-(pan.x/size.width*source.total/scale).toLong())
                activityCount++
            }
        }.graphicsLayer { scaleX=scale }) {
            if(!persistence) PreviewGraph(source,at,zoom,notes,Modifier.fillMaxSize(),report)
            else {
                val palette=LocalLook.current.palette
                val colors=remember(palette){IntArray(256){ waterColor(palette,it/255f).toArgb() }}
                val target by rememberUpdatedState(options.frozen ?: at)
                var bitmap by remember { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(source,colors,options) {
                    try {
                        snapshotFlow {target}.collect { point ->
                            bitmap=withContext(Dispatchers.IO) {
                                source.density(point,options.seconds,options.reset).image(colors,if(options.peak) -1 else null)
                            }
                        }
                    } catch(e:CancellationException){throw e}
                    catch(e:Exception){report("Unable to preview recording")}
                }
                bitmap?.let {Image(it.asImageBitmap(),"Persistence plot",Modifier.fillMaxSize(),
                    contentScale=androidx.compose.ui.layout.ContentScale.FillBounds)}
            }
        }
        val span=(spec.rate/(2.0*scale)).toLong()
        val active=notes.firstOrNull { at in it.start until it.end }
        if(visible || locked) Column(Modifier.fillMaxSize().safeDrawingPadding(),
            verticalArrangement=Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth().background(Panel.copy(alpha=.94f)),verticalAlignment=Alignment.CenterVertically) {
                Text(iqTime(at,source.rate)+"  ·  "+("%.1f×".format(java.util.Locale.US,scale)),Modifier.weight(1f).padding(start=12.dp),color=Cyan,fontFamily=MeterFont)
                TextButton(onClick={locked=!locked;visible=true}) {Text(if(locked)"Unlock" else "Lock")}
                if(!locked) TextButton(onClick=close){Text("Exit full")}
            }
            if(!locked) Column(Modifier.background(Panel.copy(alpha=.94f)).padding(horizontal=12.dp)) {
                if(active!=null) Text(active.title,color=Green,maxLines=1)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    for(i in -1..1) Text(mhzLabel(spec.center+i*span)+" MHz",color=Dim,fontSize=11.sp)
                }
                Slider(at.toFloat()/source.total,{seek((it*source.total).toLong());activityCount++})
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                    TextButton(onClick={toggle();activityCount++}){ Text(if(playing)"Pause" else "Play") }
                    if(persistence) TextButton(onClick={freeze(options.frozen==null);activityCount++}) {
                        Text(if(options.frozen!=null)"Resume" else "Freeze")
                    }
                    TextButton(onClick=snapshot){Text("Snapshot")}
                }
            }
        }
    }
}
