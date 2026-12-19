package app.katmobile

import androidx.core.graphics.createBitmap
import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import java.io.File
import kotlinx.coroutines.*

import android.content.Context
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.text.DateFormat
import java.util.Date

internal suspend fun makeReport(ctx:Context,file:File,source:IqPreview,spec:IqSpec,at:Long,zoom:Int,
    colors:IntArray,notes:List<IqNote>,summary:String,shots:List<StudioShot>,out:File) {
    val frame=source.frame(at,zoom)
    val density=source.density(at,4,0)
    val spectrum=StudioShot(title=iqTime(at,spec.rate),type="Spectrum",trace=frame.trace.finiteTrace(),
        center=spec.center,rate=spec.rate)
    val stamp=DateFormat.getDateTimeInstance().format(Date())
    val store=ctx.shotStore()
    val doc=PdfDocument()
    try {
        val p=Paint(Paint.ANTI_ALIAS_FLAG)
        var page:PdfDocument.Page?=null
        var y=0f
        fun next() {
            page?.let { doc.finishPage(it) }
            val number=doc.pages.size+1
            val sheet=doc.startPage(PdfDocument.PageInfo.Builder(595,842,number).create())
            page=sheet
            val canvas=sheet.canvas
            p.color=0xff10232b.toInt()
            canvas.drawRect(0f,0f,595f,64f,p)
            ctx.getDrawable(R.drawable.ic_radio)?.apply { setBounds(28,12,68,52);draw(canvas) }
            p.textSize=18f;p.color=android.graphics.Color.WHITE
            canvas.drawText("KAT Mobile   /   IQ analysis",82f,39f,p)
            p.textSize=10f
            canvas.drawText("v"+BuildConfig.VERSION_NAME+"    ·    "+number,475f,39f,p)
            p.color=0xff465863.toInt()
            canvas.drawText("Sampled preview   ·   "+stamp,32f,820f,p)
            y=90f
        }
        fun line(text:String,heading:Boolean=false) {
            for(part in text.lines()) {
                var rest=part
                do {
                    if(y>786) next()
                    p.textSize=if(heading) 14f else 11f
                    p.color=if(heading) 0xff006b60.toInt() else 0xff162c36.toInt()
                    val n=p.breakText(rest,true,526f,null).coerceAtLeast(1)
                    page!!.canvas.drawText(rest.take(n),32f,y,p)
                    y+=if(heading) 22 else 16
                    rest=rest.drop(n)
                } while(rest.isNotEmpty())
            }
        }
        fun chart(title:String,image:Bitmap) {
            if(y+310>794) next()
            line(title,true)
            val scale=minOf(530f/image.width,270f/image.height)
            val left=(595f-image.width*scale)/2
            page!!.canvas.drawBitmap(image,null,RectF(left,y,left+image.width*scale,y+image.height*scale),null)
            y+=image.height*scale+18
        }
        try {
            next()
            line(file.name,true)
            val mode = runCatching { file.iqMetadata().recordedMode() }.getOrNull()
            line("Recording mode   /   " + (mode ?: "Not recorded") + "    ·    Raw IQ may contain multiple modulations.")
            line("Center "+mhzLabel(spec.center)+" MHz    ·    Target "+mhzLabel(spec.target)+" MHz    ·    "+spec.rate+" samples/s")
            line("Duration "+iqTime(source.total,spec.rate)+"    ·    Playhead "+iqTime(at,spec.rate)+"    ·    "+file.extension.uppercase())
            line("Recording modified "+DateFormat.getDateTimeInstance().format(Date(file.lastModified())))
            if(summary.isNotBlank()) { line("Notes",true);line(summary) }
            chart("Spectrum",spectrumChart(spectrum))
            chart("Waterfall",waterfallChart(frame,colors,spec))
            chart("Persistence   /   up to 4 seconds",densityPng(density.image(colors,null),spec,density,false))
            if(notes.isNotEmpty()) line("Annotations",true)
            for(note in notes) {
                line(iqTime(note.start,spec.rate)+" – "+iqTime(note.end,spec.rate)+"   /   "+note.kind+"   /   "+note.title,true)
                if(note.comment.isNotBlank()) line(note.comment)
            }
            for(shot in shots) {
                currentCoroutineContext().ensureActive()
                val image=requireNotNull(android.graphics.BitmapFactory.decodeFile(store.image(shot).path))
                chart(if(shot.title.startsWith(shot.type)) shot.title else shot.type+"   /   "+shot.title,image)
            }
        } finally { page?.let { doc.finishPage(it) } }
        out.outputStream().buffered().use(doc::writeTo)
    } finally {doc.close()}
}

internal fun renderReport(file:File,index:Int):Pair<Int,Bitmap> =
    ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { pdf ->
            pdf.openPage(index).use { page ->
                val image=createBitmap(page.width*2,page.height*2)
                image.eraseColor(android.graphics.Color.WHITE)
                page.render(image,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                pdf.pageCount to image
            }
        }
    }

@Composable internal fun ReportPanel(file:File,source:IqPreview,spec:IqSpec,at:Long,zoom:Int,
    notes:List<IqNote>,close:()->Unit) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val palette=LocalLook.current.palette
    val colors=remember(palette) { IntArray(256) { waterColor(palette,it/255f).toArgb() } }
    var text by rememberSaveable { mutableStateOf("") }
    var include by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var report by remember { mutableStateOf<File?>(null) }
    val shots by produceState(emptyList<StudioShot>()) { value=withContext(Dispatchers.IO) {ctx.shotStore().list()} }
    val output=report
    if(output!=null) {
        var index by remember { mutableIntStateOf(0) }
        val rendered by produceState<Pair<Int,Bitmap>?>(null,index) {
            value=null
            try { value=withContext(Dispatchers.IO) { renderReport(output,index) } }
            catch(e:Exception) { if(e is CancellationException) throw e;error="Cannot preview PDF" }
        }
        StudioPage("PDF PREVIEW",{report=null}) {
            rendered?.let { (count,image) ->
                ZoomImage(image,Modifier.weight(1f).fillMaxWidth())
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    TextButton(enabled=index>0,onClick={index--}) {Text("Previous")}
                    Text("Page "+(index+1)+" / "+count)
                    TextButton(enabled=index+1<count,onClick={index++}) {Text("Next")}
                }
                StudioOutput("KAT-report.pdf","application/pdf") { out -> output.inputStream().use {it.copyTo(out)} }
            } ?: Text(error.ifEmpty { "Rendering…" })
        }
        return
    }
    StudioPage("ANALYSIS REPORT", {if(!busy) close()}) {
        LazyColumn(Modifier.weight(1f)) {
            item {
                Text(file.name,color=Cyan)
                Text("Spectrum, waterfall and persistence at "+iqTime(at,spec.rate)+". Includes the filename and recording details.",color=Dim)
                OutlinedTextField(text,{text=it.take(2000)},Modifier.fillMaxWidth(),label={Text("Report notes")},maxLines=6)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(include,{include=it})
                    Text("Include annotations ("+notes.size+")")
                }
                Text("ATTACH SNAPSHOTS  ·  "+selected.size+" / 12",color=Cyan,fontFamily=MeterFont)
            }
            items(shots,key={it.id}) { shot ->
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(shot.id in selected,{selected=if(it) selected+shot.id else selected-shot.id},
                        enabled=selected.size<12 || shot.id in selected)
                    Text(shot.title+"  ·  "+shot.type)
                }
            }
        }
        if(error.isNotEmpty()) Text(error,color=Dim)
        Button(modifier=Modifier.fillMaxWidth(),enabled=!busy,onClick={
            busy=true
            val attachments=shots.filter { it.id in selected }
            val comments=if(include) notes else emptyList()
            val summary=text
            scope.launch {
                try {
                    report=withContext(Dispatchers.IO) {
                        val dir=File(ctx.cacheDir,"iq-reports").apply {mkdirs()}
                        dir.listFiles()?.filter { System.currentTimeMillis()-it.lastModified()>3600000 }?.forEach {it.delete()}
                        File.createTempFile("report-", ".pdf",dir).also {
                            makeReport(ctx,file,source,spec,at,zoom,colors,comments,summary,attachments,it)
                        }
                    }
                } catch(e:CancellationException) { throw e }
                catch(e:Exception) { error=e.message ?: "Cannot create report" }
                finally { busy=false }
            }
        }) { Text(if(busy) "Preparing…" else "Preview PDF") }
    }
}
