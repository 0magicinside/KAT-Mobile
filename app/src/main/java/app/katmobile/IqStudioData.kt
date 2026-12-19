package app.katmobile

import androidx.core.graphics.createBitmap
import android.content.Context
import android.graphics.*
import android.net.Uri
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.math.*

/** A snapshot trace with non-finite levels (a CF32 file with NaN samples) set to the trace's own
 * floor: the app's Gson refuses NaN, so one such sample made the whole snapshot fail to save. */
internal fun List<Float>.finiteTrace(): List<Float> {
    val floor = filter { it.isFinite() }.minOrNull() ?: 0f
    return map { if (it.isFinite()) it else floor }
}

internal data class StudioShot(
    val id:String = UUID.randomUUID().toString(), val title:String, val type:String,
    val created:Long = System.currentTimeMillis(), val favorite:Boolean = false,
    val source:String? = null, val sample:Long = 0, val rate:Int = 0, val center:Long = 0,
    val trace:List<Float> = emptyList(), val size:Long = 0
) {
    fun compatible(other:StudioShot) = trace.size==256 && other.trace.size==256 &&
        center==other.center && rate==other.rate && rate>0
    fun original(ctx:Context):File? {
        val name=source ?: return null
        if(File(name).name!=name || name==Hub.status.value.recording) return null
        val dir=ctx.getExternalFilesDir(null) ?: return null
        return File(dir,"recordings/$name").takeIf { it.isFile && it.length()==size }
    }
}

internal class ShotStore(val root:File) {
    fun image(s:StudioShot) = File(root,s.id+".png")
    private fun meta(s:StudioShot) = File(root,s.id+".json")
    fun list() = root.listFiles().orEmpty().filter { it.extension=="json" }.mapNotNull { f ->
        runCatching {
            val s=StateFormat.gson.fromJson(f.readText(),StudioShot::class.java)
            s.takeIf { meta(it)==f && image(it).isFile }
        }.getOrNull()
    }.sortedByDescending { it.created }

    fun update(s:StudioShot) {
        val tmp=File.createTempFile("note",".part",root)
        try {
            tmp.writeText(StateFormat.gson.toJson(s))
            Files.move(tmp.toPath(),meta(s).toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }

    fun save(s:StudioShot,bitmap:Bitmap) {
        check(root.isDirectory || root.mkdirs())
        val file=image(s)
        check(file.createNewFile())
        try {
            file.outputStream().buffered().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
            update(s)
        } catch(e:Exception) { file.delete(); throw e }
    }

    fun delete(s:StudioShot) {
        check(!image(s).exists() || image(s).delete())
        check(!meta(s).exists() || meta(s).delete())
    }

    fun importPng(ctx:Context,uri:Uri) {
        fun stream()=requireNotNull(ctx.contentResolver.openInputStream(uri))
        val opt=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        stream().use { BitmapFactory.decodeStream(it,null,opt) }
        require(opt.outMimeType=="image/png" && opt.outWidth in 1..16384 && opt.outHeight in 1..16384) {
            "Choose a valid PNG (up to 16384 px per side)"
        }
        opt.inJustDecodeBounds=false
        while(max(opt.outWidth,opt.outHeight)/opt.inSampleSize.coerceAtLeast(1)>2048)
            opt.inSampleSize=opt.inSampleSize.coerceAtLeast(1)*2
        val bitmap=stream().use { requireNotNull(BitmapFactory.decodeStream(it,null,opt)) }
        save(StudioShot(title="Imported PNG",type="PNG"),bitmap)
    }
}

internal fun Context.shotStore()=ShotStore(File(filesDir,"iq-gallery"))

internal fun difference(a:List<Float>,b:List<Float>):List<Float> {
    require(a.size==256 && b.size==256)
    return a.indices.map { a[it]-b[it] }
}

internal fun spectrumChart(a:StudioShot,b:StudioShot?=null,mode:String="Overlay",opacity:Float=.8f,
                           accent:Int=0xff65edbb.toInt(),secondary:Int=0xff84d5ff.toInt()):Bitmap {
    require(b==null || a.compatible(b))
    val out=createBitmap(1200,640)
    val c=Canvas(out)
    c.drawColor(Color.rgb(10,20,28))
    val p=Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize=24f }
    fun label(s:String,x:Float,y:Float,color:Int=Color.WHITE) {
        p.color=color
        p.style=Paint.Style.FILL
        c.drawText(s,x,y,p)
    }
    fun plot(trace:List<Float>,top:Float,bottom:Float,color:Int,grid:Boolean=true,delta:Boolean=false) {
        val high=if(delta) ceil(trace.maxOf { abs(it) }/10f).coerceAtLeast(1f)*10 else 10f
        val low=if(delta) -high else -100f
        if(grid) {
            for(i in 0..4) {
                val y=top+(bottom-top)*i/4
                label("%.1f".format(java.util.Locale.US,high-(high-low)*i/4),4f,y+7)
                p.color=if(delta && i==2) Color.GRAY else 0xff223646.toInt()
                p.strokeWidth=2f
                c.drawLine(90f,y,1170f,y,p)
            }
            for(i in 0..8) c.drawLine(90f+135*i,top,90f+135*i,bottom,p)
        }
        val path=Path()
        trace.forEachIndexed { i,v ->
            val y=top+(bottom-top)*(high-v)/(high-low)
            if(i==0) path.moveTo(90f,y) else path.lineTo(90f+i*1080f/255,y)
        }
        p.color=color
        p.style=Paint.Style.STROKE
        p.strokeWidth=3f
        c.drawPath(path,p)
    }
    val delta=b!=null && mode=="Difference"
    label(if(delta) "A − B  /  dB" else "KAT  /  dBFS",16f,39f)
    label("A   "+a.title.take(22),230f,39f,accent)
    if(b!=null) label("B   "+b.title.take(22),712f,39f,secondary)
    if(b!=null && mode=="Split") {
        plot(a.trace,76f,301f,accent)
        plot(b.trace,347f,572f,secondary)
    } else if(b!=null && delta) plot(difference(a.trace,b.trace),76f,572f,accent,delta=true)
    else {
        plot(a.trace,76f,572f,accent)
        if(b!=null) plot(b.trace,76f,572f,(secondary and 0xffffff) or ((255*opacity).toInt() shl 24),false)
    }
    for(i in 0..2) {
        p.textAlign=listOf(Paint.Align.LEFT,Paint.Align.CENTER,Paint.Align.RIGHT)[i]
        label(mhzLabel(a.center+(i-1)*a.rate/2L)+" MHz",90f+540*i,620f)
    }
    return out
}

internal fun waterfallChart(f:IqFrame,colors:IntArray,spec:IqSpec):Bitmap {
    val result=createBitmap(1152,600)
    val c=Canvas(result)
    c.drawColor(Color.rgb(10,20,28))
    val p=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.WHITE; textSize=24f }
    val pixels=IntArray(256*f.rows.size) { i ->
        colors[(((f.rows[i/256][i%256]+85f)/75f).coerceIn(0f,1f)*255).toInt()]
    }
    val img=Bitmap.createBitmap(pixels,256,f.rows.size,Bitmap.Config.ARGB_8888)
    c.drawText("KAT  /  Waterfall     "+iqTime(f.firstSample,spec.rate)+"     "+f.step+" samples per row",36f,44f,p)
    c.drawBitmap(img,null,Rect(36,72,1116,526),null)
    val y=72f+454*(f.cursor+.5f)/f.rows.size
    c.drawLine(36f,y,1116f,y,p)
    for(i in 0..2) {
        p.textAlign=listOf(Paint.Align.LEFT,Paint.Align.CENTER,Paint.Align.RIGHT)[i]
        c.drawText(mhzLabel(spec.center+(i-1)*spec.rate/2L)+" MHz",36f+540*i,572f,p)
    }
    return result
}
