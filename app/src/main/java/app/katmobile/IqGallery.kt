package app.katmobile

import android.graphics.Bitmap
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.ui.platform.testTag
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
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

import android.content.Intent
import android.graphics.BitmapFactory
import androidx.core.content.FileProvider
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.text.DateFormat

@Composable internal fun StudioPage(title:String, close:()->Unit, body:@Composable ColumnScope.()->Unit) {
    BackHandler { close() }
    Surface(Modifier.fillMaxSize(),color=Panel,contentColor=MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.safeDrawingPadding().padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(title,Modifier.weight(1f),color=Cyan,fontSize=17.sp,fontFamily=MeterFont)
                TextButton(onClick=close){Text("Back")}
            }
            body()
        }
    }
}

@Composable internal fun StudioOutput(name:String, mime:String, write:(java.io.OutputStream)->Unit) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<((java.io.OutputStream)->Unit)?>(null) }
    fun run(block:suspend ()->Unit) {
        busy=true
        scope.launch {
            try { block(); status="Ready" }
            catch(e:CancellationException) { throw e }
            catch(e:Exception) { status="Output failed. Check space and destination." }
            finally { busy=false }
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        val action=pending
        pending=null
        if(uri!=null && action==null) {
            // The app was recreated while the picker was open (dark mode, a resize, low memory)
            // and the export it was for is gone: remove the empty file the picker made, and say so.
            scope.launch { runCatching { withContext(Dispatchers.IO) { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver,uri) } } }
            status="Export interrupted. Please export again."
        }
        if(uri!=null && action!=null) run {
            withContext(Dispatchers.IO) { requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use(action) }
        }
    }
    @OptIn(ExperimentalLayoutApi::class)
    @Composable fun Actions() {
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp),
            verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Button(enabled=!busy,onClick={pending=write; picker.launch(name)},
                modifier=Modifier.weight(1f).testTag("studio-export"),shape=MaterialTheme.shapes.medium,
                contentPadding=PaddingValues(horizontal=12.dp,vertical=12.dp)) {
                Icon(Icons.Outlined.FileDownload,null,Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Export "+name.substringAfterLast('.').uppercase())
            }
            OutlinedButton(enabled=!busy,modifier=Modifier.weight(1f).testTag("studio-share"),
                shape=MaterialTheme.shapes.medium,contentPadding=PaddingValues(horizontal=12.dp,vertical=12.dp),onClick={
                run {
                    val file=withContext(Dispatchers.IO) {
                        val dir=File(ctx.cacheDir,"iq-share").apply { mkdirs() }
                        dir.listFiles()?.filter { it.name.startsWith("studio-") && System.currentTimeMillis()-it.lastModified()>86400000L }
                            ?.forEach { it.delete() }
                        File.createTempFile("studio-","-"+name,dir).also { it.outputStream().buffered().use(write) }
                    }
                    val uri=FileProvider.getUriForFile(ctx,ctx.packageName+".iqfiles",file)
                    val intent=Intent(Intent.ACTION_SEND).apply {
                        type=mime
                        putExtra(Intent.EXTRA_STREAM,uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    ctx.startActivity(Intent.createChooser(intent,"Share "+name))
                }
            }) {
                Icon(Icons.Outlined.Share,null,Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share")
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Actions()
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if(status.isNotEmpty()) Text(status,color=Dim,fontSize=12.sp)
    }
}

@Composable internal fun ZoomImage(bitmap:Bitmap,modifier:Modifier) {
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var pan by remember(bitmap) { mutableStateOf(Offset.Zero) }
    Box(modifier.clipToBounds().pointerInput(bitmap) {
        detectTapGestures(onDoubleTap={ scale=1f; pan=Offset.Zero })
    }.pointerInput(bitmap) {
        detectTransformGestures { _,move,factor,_ ->
            scale=(scale*factor).coerceIn(1f,8f)
            val bounds=(scale-1)/2
            pan=Offset((pan.x+move.x).coerceIn(-size.width*bounds,size.width*bounds),
                (pan.y+move.y).coerceIn(-size.height*bounds,size.height*bounds))
        }
    }) {
        Image(bitmap.asImageBitmap(),"Snapshot",Modifier.fillMaxSize().graphicsLayer {
            scaleX=scale;scaleY=scale;translationX=pan.x;translationY=pan.y
        })
    }
}

@Composable private fun CompareShots(pair:List<StudioShot>,close:()->Unit) {
    var swap by rememberSaveable { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf("Overlay") }
    var opacity by rememberSaveable { mutableFloatStateOf(.8f) }
    val (a,b)=if(swap) pair.reversed() else pair
    val first=Green.toArgb()
    val second=if(Green==Cyan) LocalLook.current.unknown.let { hex(it).toArgb() } else Cyan.toArgb()
    val chart by produceState<Bitmap?>(null,a,b,mode,opacity,first,second) {
        value=withContext(Dispatchers.Default) { spectrumChart(a,b,mode,opacity,first,second) }
    }
    StudioPage("SPECTRUM COMPARE",close) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                for(m in listOf("Overlay","Split","Difference"))
                    FilterChip(mode==m,{mode=m},{Text(m)})
            }
            fun caption(shot:StudioShot):String {
                val time=iqTime(shot.sample,shot.rate)
                return if(shot.title.endsWith(time)) shot.title else shot.title+"  ·  "+time
            }
            Text("A   "+caption(a),color=Green)
            Text("B   "+caption(b),color=Cyan)
            chart?.let { image ->
                ZoomImage(image,Modifier.fillMaxWidth().aspectRatio(1.875f))
                if(mode=="Overlay") {
                    Text("B opacity  ·  "+(opacity*100).toInt()+"%",color=Dim)
                    Slider(opacity,{opacity=it},valueRange=.1f..1f)
                }
                if(mode=="Difference") Text("A − B per bin in dB. Use matching gain for meaningful comparisons.",color=Dim)
                TextButton(onClick={swap=!swap}) {Text("Swap A/B")}
                StudioOutput("KAT-comparison.png","image/png") { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
            }
        }
    }
}

@Composable internal fun ShotGallery(close:()->Unit,open:(File,Long)->Unit) {
    val ctx=LocalContext.current
    val store=remember { ctx.shotStore() }
    val scope=rememberCoroutineScope()
    var items by remember { mutableStateOf(emptyList<StudioShot>()) }
    var filter by rememberSaveable { mutableStateOf("") }
    var stars by rememberSaveable { mutableStateOf(false) }
    var picked by remember { mutableStateOf(emptyList<String>()) }
    var detail by remember { mutableStateOf<String?>(null) }
    var compare by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(emptyList<StudioShot>()) }
    var status by remember { mutableStateOf("") }
    var size by remember { mutableLongStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    suspend fun reload() {
        val (list,bytes)=withContext(Dispatchers.IO) {
            store.list() to store.root.listFiles().orEmpty().sumOf { it.length() }
        }
        items=list
        size=bytes
    }
    LaunchedEffect(Unit) { reload() }
    fun change(block:()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try { withContext(Dispatchers.IO) { block() };status="" }
            catch(e:CancellationException) { throw e }
            catch(e:Exception) { status=e.message ?: "Gallery operation failed" }
            finally { reload();busy=false }
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) change { store.importPng(ctx,uri) }
    }
    val pair=picked.mapNotNull { key -> items.find { it.id==key } }
    if(compare && pair.size==2) { CompareShots(pair) {compare=false};return }
    if(remove.isNotEmpty()) AlertDialog(onDismissRequest={remove=emptyList()},
        title={Text("Delete "+remove.size+" snapshot(s)?")},
        text={Text("Only gallery copies will be removed. Recordings and exported files stay intact.")},
        dismissButton={TextButton(onClick={remove=emptyList()}){Text("Cancel")}},
        confirmButton={TextButton(enabled=!busy,onClick={
            val batch=remove
            change { batch.forEach(store::delete) }
            detail=null;remove=emptyList();picked=emptyList()
        }) {Text("Delete",color=MaterialTheme.colorScheme.error)}})
    val s=items.find { it.id==detail }
    if(s!=null) {
        val image by produceState<Bitmap?>(null,s.id) {
            value=withContext(Dispatchers.IO) { BitmapFactory.decodeFile(store.image(s).path) }
        }
        var title by remember(s.id) { mutableStateOf(s.title) }
        var full by remember { mutableStateOf(false) }
        val bmp=image
        if(full && bmp!=null) {
            BackHandler {full=false}
            Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
                ZoomImage(bmp,Modifier.fillMaxSize())
                FilledTonalButton(onClick={full=false},modifier=Modifier.align(Alignment.TopEnd)){Text("Close")}
            }
            return
        }
        StudioPage("SNAPSHOT",{detail=null}) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if(bmp!=null) ZoomImage(bmp,Modifier.fillMaxWidth().height(210.dp))
                Row {
                    TextButton(enabled=bmp!=null,onClick={full=true}) {Text("Fullscreen")}
                    val original=s.original(ctx)
                    // The Archive's Player guard: not while receiving or analysing an IQ file.
                    val receiving=Hub.status.collectAsState().value.running
                    val analysing=Hub.offlineBusy.collectAsState().value
                    if(s.source!=null) TextButton(enabled=original!=null && !receiving && !analysing,onClick={original?.let{open(it,s.sample)}}) {
                        Text(if(original!=null) "Open original recording" else "Source unavailable")
                    }
                }
                OutlinedTextField(title,{title=it.take(60)},label={Text("Snapshot name")},singleLine=true)
                Row {
                    TextButton(enabled=!busy && title.isNotBlank() && title.trim()!=s.title,
                        onClick={change { store.update(s.copy(title=title.trim())) }}) {Text("Rename")}
                    TextButton(onClick={remove=listOf(s)}) {Text("Delete snapshot",color=MaterialTheme.colorScheme.error)}
                }
                StudioOutput("KAT-snapshot.png","image/png") { out -> store.image(s).inputStream().use { it.copyTo(out) } }
                Text(status,color=Dim)
            }
        }
        return
    }
    StudioPage("SNAPSHOT GALLERY",close) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("%d images  ·  %.2f MiB".format(java.util.Locale.US,items.size,size/1048576.0),Modifier.weight(1f),color=Dim,fontSize=12.sp)
            TextButton(enabled=!busy,onClick={picker.launch(arrayOf("image/png"))}) { Text("Import PNG") }
        }
        OutlinedTextField(filter,{filter=it},Modifier.fillMaxWidth(),label={Text("Search snapshots")},singleLine=true)
        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
            FilterChip(stars,{stars=!stars},{Text("Favorites")})
            TextButton(enabled=pair.size==2,onClick={
                if(pair[0].compatible(pair[1])) compare=true
                else status="Select two spectra with matching center frequency and sample rate."
            }){Text("Compare")}
            TextButton(enabled=picked.isNotEmpty(),onClick={remove=pair}) { Text("Delete ("+picked.size+")") }
            if(picked.isNotEmpty()) TextButton(onClick={picked=emptyList()}){Text("Clear selection")}
        }
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(status.isNotBlank()) Text(status,color=Dim)
        val visible=items.filter { (!stars || it.favorite) && (it.title+" "+it.type+" "+it.source).contains(filter.trim(),true) }
        if(picked.isNotEmpty() && picked.any { key -> visible.none { it.id==key } })
            Text("Selection includes hidden snapshots.",color=Dim,fontSize=12.sp)
        if(visible.isEmpty()) Text("No matching snapshots. Save a plot in the player or import a PNG.",color=Dim)
        LazyColumn(Modifier.weight(1f)) {
            items(visible,key={it.id}) { shot ->
                val thumb by produceState<Bitmap?>(null,shot.id) {
                    value=withContext(Dispatchers.IO) {
                        BitmapFactory.decodeFile(store.image(shot).path,BitmapFactory.Options().apply { inSampleSize=4 })
                    }
                }
                Row(Modifier.fillMaxWidth().clickable { detail=shot.id }.padding(vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(shot.id in picked,{picked=if(it) picked+shot.id else picked-shot.id},
                        modifier=Modifier.semantics {contentDescription="Select "+shot.title})
                    thumb?.let { Image(it.asImageBitmap(),null,Modifier.width(68.dp).height(48.dp)) }
                    Column(Modifier.weight(1f).padding(start=8.dp)) {
                        Text(shot.title,color=Cyan,maxLines=2)
                        Text(shot.type+if(shot.rate>0) "  ·  "+mhzLabel(shot.center)+" MHz" else "",color=Dim,fontSize=12.sp)
                        Text(DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(java.util.Date(shot.created)),
                            color=Dim,fontSize=11.sp)
                    }
                    IconButton(modifier=Modifier.semantics {contentDescription="Favorite "+shot.title},
                        enabled=!busy,onClick={change {store.update(shot.copy(favorite=!shot.favorite))}}) {
                        Text(if(shot.favorite) "★" else "☆",fontSize=24.sp,color=Green)
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
