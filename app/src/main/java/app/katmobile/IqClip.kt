package app.katmobile

import android.content.Context
import android.net.Uri
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import kotlinx.coroutines.*

internal fun IqSampleRange.withContextMs(rate:Int,total:Long,ms:Int): IqSampleRange {
    require(start in 0 until total && end>start && ms in 0..1000)
    val pad=rate.toLong()*ms/1000
    return IqSampleRange((start-pad).coerceAtLeast(0),(minOf(end,total)+pad).coerceAtMost(total))
}

internal fun copyIqRange(input:InputStream,out:OutputStream,range:IqSampleRange,width:Int,checkActive:()->Unit) {
    var skip=Math.multiplyExact(range.start,width.toLong())
    while(skip>0) {
        checkActive()
        val n=input.skip(skip)
        if(n>0) skip-=n else {
            if(input.read()<0) throw EOFException("Recording is shorter than the selection")
            skip--
        }
    }
    var left=Math.multiplyExact(range.end-range.start,width.toLong())
    val buf=ByteArray(65536)
    while(left>0) {
        checkActive()
        val n=input.read(buf,0,minOf(left,buf.size.toLong()).toInt())
        if(n<0) throw EOFException("Recording ended before the end of the selection")
        out.write(buf,0,n)
        left-=n
    }
}

internal suspend fun saveClip(context:Context,uri:Uri,analysis:AnalysisResult,range:IqSampleRange):File = withContext(Dispatchers.IO) {
    val settings=Hub.settings.value
    val format=IqFormat.fromName(analysis.name) ?: IqFormat.CS8
    val spec=StateFormat.iqSpec(analysis.name,settings.copy(sampleRate=analysis.rate,frequency=analysis.frequency))
    val bytes=(range.end-range.start)*format.bytesPerPair
    val dir=File(requireNotNull(context.getExternalFilesDir(null)),"recordings").apply { mkdirs() }
    val used=dir.listFiles().orEmpty().sumOf { it.length() }
    check(bytes<=minOf(dir.usableSpace-100L*1048576,settings.recordingQuotaMb*1048576L-used)){"Not enough IQ recording space"}
    val stem="clip_${spec.center}Hz_${analysis.rate}sps_rx${analysis.frequency}Hz"
    val tmp=File.createTempFile("iq-clip-", ".part",dir)
    val clip=File(dir,stem+"_"+tmp.nameWithoutExtension.removePrefix("iq-clip-")+"-clip."+format.extension)
    val metaFile=File(clip.path+".json")
    try {
        requireNotNull(context.contentResolver.openInputStream(uri)){"Original IQ recording is unavailable"}.use { input ->
            tmp.outputStream().buffered().use { out -> copyIqRange(input,out,range,format.bytesPerPair){ensureActive()} }
        }
        val sourceMeta=if(uri.scheme=="file") uri.path?.let { File(it+".json") } else null
        val props=sourceMeta?.takeIf{it.isFile}?.let { JsonParser.parseString(it.readText()).asJsonObject }
        val time=props?.get("start_ms")?.asLong
            ?: analysis.name.substringBeforeLast('.').substringAfterLast('_').toLongOrNull()
        val meta=JsonObject().apply {
            val notes = parseNotes(props?.get("annotations"), range.end).mapNotNull { it.clipped(range) }
            if (notes.isNotEmpty()) add("annotations", notes.toAnnotations())
            props?.recordedMode()?.let { addProperty("modulation",it) }
            addProperty("source_recording",analysis.name)
            addProperty("source_start_sample",range.start)
            addProperty("source_end_sample_exclusive",range.end)
            time?.let { addProperty("start_ms",it+range.start*1000L/analysis.rate) }
        }
        metaFile.writeText(meta.toString())
        check(tmp.renameTo(clip)){"Could not save IQ clip"}
        clip
    } finally {
        tmp.delete()
        if(!clip.exists()) metaFile.delete()
    }
}

@Composable internal fun ClipSelection(analysis:AnalysisResult,uri:Uri,bounds:IqSampleRange,saved:(File)->Unit){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var margin by rememberSaveable(bounds.start){mutableIntStateOf(25)}
    var busy by remember{mutableStateOf(false)}
    val pairs=analysis.samplePairs ?: return
    if(bounds.start !in 0 until pairs || bounds.end<=bounds.start) return
    val range=bounds.withContextMs(analysis.rate,pairs,margin)
    Choice("Context on each side", "${margin} ms",listOf("0 ms","25 ms","100 ms","250 ms"),!busy){margin=it.substringBefore(' ').toInt()}
    Text(String.format(Locale.US,"IQ selection   %.4f–%.4f s",range.start.toDouble()/analysis.rate,range.end.toDouble()/analysis.rate),fontFamily=MeterFont)
    Button(enabled=!busy,onClick={
        busy=true
        scope.launch {
            try { saved(saveClip(context,uri,analysis,range)) }
            catch(e:CancellationException){throw e}
            catch(e:Exception){Hub.notice.value=e.message ?: "Could not save IQ clip"}
            finally {busy=false}
        }
    }){Text(if(busy)"Saving…" else "Save IQ clip")}
}
