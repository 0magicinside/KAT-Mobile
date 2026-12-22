package app.katmobile

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class ResearchDraft(
    val title: String = "KAT investigation", val actual: String = "", val expected: String = "",
    val versions: Boolean = true, val radio: Boolean = true, val diagnostics: Boolean = true,
    val raw: Boolean = false, val notes: Boolean = false, val images: Boolean = false
)

internal data class ResearchCase(
    val report: Inspection, val file: File? = null, val shots: List<File> = emptyList()
) {
    fun files(d: ResearchDraft) = buildMap {
        if (d.images) shots.forEachIndexed { i, image -> put("screenshots/chart-${i+1}.png", image) }
        if (d.raw && file != null) {
            val extension = requireNotNull(IqFormat.fromName(file.name)).extension
            put("recordings/recording.$extension", file)
        }
    }

    fun included(d: ResearchDraft) = buildList {
        addAll(listOf("README.txt","manifest.json","report.pdf","notes.txt"))
        if (d.diagnostics) add("diagnostics.json")
        if (d.radio) add("receiver.json")
        if (d.notes && report.notes.isNotEmpty()) add("annotations/notes.json")
        addAll(files(d).keys)
    }

    fun description(d: ResearchDraft, standalone: Boolean = false) = buildString {
        appendLine(d.title)
        if (d.versions) appendLine("KAT Mobile ${BuildConfig.VERSION_NAME} · kat-core ${BuildConfig.KAT_CORE} (reporting build)")
        if (!standalone) {
            appendLine("Observed: ${d.actual}")
            appendLine("Expected: ${d.expected}")
        }
        if (d.diagnostics) {
            appendLine("Inspection · ${report.result}")
            appendLine(report.summary())
        }
        if (d.radio) report.receiver.forEach { (label,value) -> appendLine("$label · $value") }
        if (!standalone) {
            appendLine("Attachments")
            append(included(d).joinToString("\n"))
        }
    }
}

// Fixed page geometry, measured lines and continuation headers also handle long unbroken notes.
internal fun ResearchCase.pdf(d: ResearchDraft, stream: OutputStream, standalone: Boolean = false) {
    val pdf = PdfDocument()
    try {
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f }
        val lines = mutableListOf<String>()
        for (line in description(d,standalone).lines()) {
            var rest = line.replace('\t',' ')
            while (rest.isNotEmpty()) {
                val n = ink.breakText(rest,true,500f,null).coerceAtLeast(1)
                lines += rest.take(n)
                rest = rest.drop(n)
            }
        }
        lines.chunked(30).forEachIndexed { index, rows ->
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(595,842,index+1).create())
            try {
                val canvas = page.canvas
                ink.color = Color.rgb(12,35,44)
                canvas.drawRect(0f,0f,595f,76f,ink)
                ink.color = Color.rgb(99,236,198)
                ink.textSize = 19f
                canvas.drawText("KAT   /   RESEARCH ASSISTANT",40f,47f,ink)
                ink.color = Color.rgb(21,49,57)
                ink.textSize = 12f
                rows.forEachIndexed { i,line -> canvas.drawText(line,40f,110f+i*19f,ink) }
                if (index==0 && d.diagnostics && report.profile.isNotEmpty()) {
                    canvas.drawText("Peak I or Q magnitude by window · -80 to 0 dBFS",40f,714f,ink)
                    ink.color = Color.rgb(0,132,120)
                    report.profile.forEachIndexed { i,v ->
                        val x = 40f+i*16f
                        canvas.drawRect(x,783f-60f*peakHeight(v),x+12f,784f,ink)
                    }
                }
                if (index==0 && d.diagnostics) report.highShare?.let { fraction ->
                    ink.color=Color.rgb(21,49,57)
                    canvas.drawText("Stored waveform · time at each level",40f,716f,ink)
                    canvas.drawRect(40f,734f,552f,747f,ink)
                    ink.color=Color.rgb(0,132,120)
                    canvas.drawRect(40f,734f,40f+512f*fraction,747f,ink)
                    canvas.drawText("High %.1f%%".format(fraction*100),40f,769f,ink)
                    ink.color=Color.rgb(21,49,57)
                    canvas.drawText("Low %.1f%%".format((1-fraction)*100),450f,769f,ink)
                }
                canvas.drawText("KAT Mobile  /  Local report                                     Page ${index+1}",40f,816f,ink)
            } finally { pdf.finishPage(page) }
        }
        pdf.writeTo(stream)
    } finally { pdf.close() }
}

// The .part files this process is writing. Any other one was left by a process that died
// mid-build: nothing lists or deletes it, and with the original IQ it can be gigabytes.
private val building = mutableSetOf<String>()

internal suspend fun ResearchCase.save(root: File, d: ResearchDraft, progress: (Float)->Unit): File {
    check(root.isDirectory || root.mkdirs())
    val attachments = files(d)
    val size = attachments.values.sumOf { it.length() }
    val temp = synchronized(building) {
        root.listFiles().orEmpty().filter { it.name.startsWith("building-") && it.name.endsWith(".part") &&
            it.name !in building }.forEach { it.delete() }
        // Keep Android's own low-storage reserve (5 % of the volume, at most 500 MB) free.
        check(root.usableSpace > size + minOf(500L shl 20, root.totalSpace/20) + (8L shl 20))
        File.createTempFile("building-", ".part", root).also { building += it.name }
    }
    val context = currentCoroutineContext()
    try {
        ZipOutputStream(temp.outputStream().buffered()).use { zip ->
            fun entry(name: String, body: ()->Unit) {
                context.ensureActive()
                zip.putNextEntry(ZipEntry(name))
                body()
                zip.closeEntry()
            }
            fun text(name: String, value: String) = entry(name) { zip.write(value.toByteArray()) }
            fun json(name: String, value: Any) = text(name,StateFormat.gson.toJson(value))
            val manifest = linkedMapOf<String,Any>("format" to "kat-research-v1","files" to included(d))
            if (d.versions) {
                manifest["reportingApp"] = BuildConfig.VERSION_NAME
                manifest["reportingCore"] = BuildConfig.KAT_CORE
            }
            json("manifest.json",manifest)
            text("README.txt","KAT Research v1 · Open report.pdf first. Extract attachments before opening them.\n"+
                "Quick scans may miss errors. Full-scale samples alone do not prove clipping.\n"+
                "Raw IQ, charts and comments may contain sensitive information. Review before sharing.\n")
            text("notes.txt", "${d.title}\nObserved: ${d.actual}\nExpected: ${d.expected}")
            if (d.diagnostics) json("diagnostics.json",buildMap<String,Any> {
                put("checks",report.checks)
                if (report.profile.isNotEmpty()) put("peakByWindow",report.profile)
                report.highShare?.let { put("highFraction",it) }
            })
            if (d.radio) json("receiver.json",report.receiver)
            if (d.notes && report.notes.isNotEmpty()) json("annotations/notes.json",report.notes.toAnnotations())
            entry("report.pdf") { pdf(d,zip) }
            zip.setLevel(0)
            val bytes = ByteArray(128*1024)
            var copied = 0L
            attachments.forEach { (name,source) ->
                val expected = source.length()
                val stamp = source.lastModified()
                if (source==file) check(expected==report.length && stamp==report.modified)
                entry(name) {
                    source.inputStream().use { input ->
                        var remaining = expected
                        while (remaining>0) {
                            context.ensureActive()
                            val n = input.read(bytes,0,minOf(remaining,bytes.size.toLong()).toInt())
                            check(n>0)
                            zip.write(bytes,0,n)
                            remaining -= n
                            copied += n
                            progress(copied.toFloat()/size)
                        }
                        check(input.read()==-1 && source.lastModified()==stamp)
                    }
                }
            }
        }
        context.ensureActive()
        val name = d.title.trim().replace(Regex("[^\\p{L}\\p{N} _-]"),"_").take(48)
        val out = File(root,"$name-${System.currentTimeMillis()}.zip")
        Files.move(temp.toPath(),out.toPath())
        return out
    } finally {
        temp.delete()
        synchronized(building) { building -= temp.name }
    }
}

internal fun inspectPackage(file: File): String = ZipFile(file).use { zip ->
    val notes = requireNotNull(zip.getEntry("notes.txt"))
    require(notes.size in 0..16384)
    val text = zip.getInputStream(notes).bufferedReader().use { it.readText() }
    text+"\n\n"+zip.entries().asSequence().joinToString("\n") { "${it.name} · ${it.size} B" }
}
