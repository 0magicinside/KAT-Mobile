package app.katmobile

import com.google.gson.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal const val NOTE_LIMIT = 128
internal val noteKinds = listOf("Note", "Review", "Event")
internal data class IqNote(val start: Long, val end: Long, val title: String,
                           val comment: String = "", val kind: String = "Note") {
    // Half-open ranges. A point occupies one sample.
    fun clipped(range: IqSampleRange): IqNote? {
        val a = maxOf(start, range.start)
        val b = minOf(end, range.end)
        return if (a >= b) null else copy(start = a - range.start, end = b - range.start)
    }
}

internal fun List<IqNote>.toAnnotations() = JsonArray().apply {
    for (note in this@toAnnotations.sortedBy { it.start }) add(JsonObject().apply {
        addProperty("core:sample_start", note.start)
        addProperty("core:sample_count", note.end - note.start)
        addProperty("core:label", note.title)
        val prefix = if (note.kind == "Note") "" else "[KAT:" + note.kind + "] "
        if (prefix.isNotEmpty() || note.comment.isNotEmpty()) addProperty("core:comment", prefix + note.comment)
    })
}

internal fun parseNotes(data: JsonElement?, total: Long): List<IqNote> {
    if (data == null || !data.isJsonArray) return emptyList()
    return data.asJsonArray.asSequence().mapNotNull { entry ->
        if (!entry.isJsonObject) return@mapNotNull null
        val obj = entry.asJsonObject
        fun text(key: String) = obj[key]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
        fun number(key: String) = obj[key]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toLongOrNull()
        val start = number("core:sample_start") ?: return@mapNotNull null
        val size = number("core:sample_count") ?: if (obj.has("core:sample_count")) return@mapNotNull null else 1L
        if (start !in 0 until total || size < 0) return@mapNotNull null
        val comment = text("core:comment")
        val kind = noteKinds.drop(1).find { comment.startsWith("[KAT:$it] ") }
        IqNote(start, start + size.coerceIn(1, total-start),
            text("core:label").take(80).ifBlank { "Annotation" },
            (if (kind == null) comment else comment.removePrefix("[KAT:$kind] ")).take(512), kind ?: "Note")
    }.take(NOTE_LIMIT).sortedBy { it.start }.toList()
}

// Local recordings store the radio settings alongside the raw samples. An
// imported stream may have no settings, and the active receiver is unrelated.
internal fun JsonObject.recordedMode(): String? =
    get("modulation")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.savedMode()

internal fun File.iqMetadata(): JsonObject {
    val meta = File(path + ".json")
    return if (meta.exists()) JsonParser.parseString(meta.readText()).asJsonObject else JsonObject()
}

internal fun File.saveNotes(notes: List<IqNote>) {
    check(isFile) { "Recording unavailable" }
    val meta = iqMetadata()
    if (notes.isEmpty()) meta.remove("annotations") else meta.add("annotations", notes.toAnnotations())
    val tmp = File.createTempFile("iq-notes-", ".part", parentFile)
    try {
        tmp.writeText(meta.toString())
        Files.move(tmp.toPath(), File(path + ".json").toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally { tmp.delete() }
}
