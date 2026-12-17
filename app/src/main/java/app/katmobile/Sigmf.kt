package app.katmobile

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal fun sigmfMetadata(file: File, format: IqFormat, spec: IqSpec, start: Long?, local: Boolean, notes: List<IqNote> = emptyList()): String {
    val datatype = when (format) {
        IqFormat.CS8 -> "ci8"
        IqFormat.CU8 -> "cu8"
        IqFormat.CS16 -> "ci16_le"
        IqFormat.CF32 -> "cf32_le"
    }
    val global = JsonObject().apply {
        addProperty("core:version", "1.2.6")
        addProperty("core:datatype", datatype)
        addProperty("core:sample_rate", spec.rate)
        if (local) addProperty("core:dataset", file.name)
    }
    val capture = JsonObject().apply {
        addProperty("core:sample_start", 0)
        addProperty("core:frequency", spec.center)
        start?.let { addProperty("core:datetime", Instant.ofEpochMilli(it).toString()) }
    }
    return JsonObject().apply {
        add("global", global)
        add("captures", JsonArray().apply { add(capture) })
        add("annotations", notes.toAnnotations())
    }.toString()
}

internal fun exportSigmf(file: File, output: OutputStream, settings: RadioSettings, includeNotes: Boolean = false) {
    val source = requireNotNull(IqFormat.fromName(file.name))
    val spec = StateFormat.iqSpec(file.name, settings)
    val meta = file.iqMetadata()
    val notes = if (includeNotes) parseNotes(meta["annotations"], file.length()/source.bytesPerPair) else emptyList()
    val start = meta.get("start_ms")?.asLong
    val time = start ?: file.nameWithoutExtension.substringAfterLast('_').toLongOrNull()
    ZipOutputStream(output.buffered()).use { zip ->
        zip.setLevel(0)
        zip.putNextEntry(ZipEntry(file.nameWithoutExtension + ".sigmf-meta"))
        zip.write(sigmfMetadata(file, source, spec, time, false, notes).toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.putNextEntry(ZipEntry(file.nameWithoutExtension + ".sigmf-data"))
        file.inputStream().use { it.copyTo(zip, 65536) }
        zip.closeEntry()
    }
}
