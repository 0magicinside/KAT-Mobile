package app.katmobile

import com.google.gson.JsonParser
import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.zip.ZipInputStream
import kotlin.math.abs

/** Read exactly one matching pair. Archive paths never become filesystem paths. */
internal fun importSigmf(input: InputStream, dir: File, quota: Long, checkActive: () -> Unit): File {
    check(dir.isDirectory || dir.mkdirs()) { "Recording storage is unavailable" }
    val used = dir.listFiles().orEmpty().sumOf { it.length() }
    val temp = File.createTempFile(".sigmf-", ".part", dir)
    try {
        val capacity = minOf(quota - used, dir.usableSpace - 100L * 1024 * 1024)
        val digest = MessageDigest.getInstance("SHA-256")
        var metadata: ByteArray? = null
        var metaStem: String? = null
        var dataStem: String? = null
        var skipped = 0L
        var entries = 0
        var total = 0L
        val buffer = ByteArray(65536)
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                checkActive()
                val entry = zip.nextEntry ?: break
                require(++entries <= 64) { "Too many ZIP entries" }
                if (entry.isDirectory) {
                    require(zip.read() == -1) { "Invalid directory entry" }
                    continue
                }
                val stem = entry.name.substringBeforeLast('.')
                val extension = if(entry.name.startsWith("__MACOSX/") || entry.name.substringAfterLast('/').startsWith("._")) "" else entry.name.substringAfterLast('.')
                when (extension) {
                    "sigmf-meta" -> {
                        require(metadata == null) { "Select a ZIP containing one recording" }
                        metaStem = stem
                        val out = ByteArrayOutputStream()
                        while (true) {
                            checkActive()
                            val n = zip.read(buffer)
                            if (n < 0) break
                            require(out.size() + n <= 1024 * 1024) { "SigMF metadata is too large" }
                            out.write(buffer, 0, n)
                        }
                        metadata = out.toByteArray()
                    }
                    "sigmf-data" -> {
                        require(dataStem == null) { "Select a ZIP containing one recording" }
                        dataStem = stem
                        temp.outputStream().buffered().use { out ->
                            while (true) {
                                checkActive()
                                val n = zip.read(buffer)
                                if (n < 0) break
                                total += n
                                check(total <= capacity) { "Recording exceeds available IQ storage" }
                                out.write(buffer, 0, n)
                                digest.update(buffer, 0, n)
                            }
                        }
                    }
                    else -> while (true) {
                        checkActive()
                        val n = zip.read(buffer)
                        if (n < 0) break
                        skipped += n
                        require(skipped <= 1024 * 1024) { "Too much unrelated data in the SigMF ZIP" }
                    }
                }
            }
        }
        require(metaStem != null && metaStem == dataStem && total > 0) { "Missing or mismatched SigMF pair" }
        val meta = requireNotNull(metadata)
        val json = JsonParser.parseString(meta.toString(Charsets.UTF_8)).asJsonObject
        val global = json.getAsJsonObject("global") ?: error("Missing SigMF global metadata")
        val format = when (global.get("core:datatype")?.asString) {
            "ci8" -> IqFormat.CS8
            "cu8" -> IqFormat.CU8
            "ci16_le" -> IqFormat.CS16
            "cf32_le" -> IqFormat.CF32
            else -> error("Unsupported SigMF sample format")
        }
        require(total % format.bytesPerPair == 0L) { "Incomplete IQ sample pair" }
        require((global.get("core:num_channels")?.asInt ?: 1) == 1 &&
            (global.get("core:trailing_bytes")?.asLong ?: 0) == 0L) { "Expected single-channel raw IQ" }
        val capture = json.getAsJsonArray("captures")?.singleOrNull()?.asJsonObject
            ?: error("Expected a single fixed-frequency capture")
        require(capture.get("core:sample_start")?.asLong == 0L && (capture.get("core:header_bytes")?.asLong ?: 0) == 0L) { "Unsupported capture layout" }
        val rate = global.get("core:sample_rate")?.asBigDecimal?.intValueExact() ?: error("Missing sample rate")
        val center = capture.get("core:frequency")?.asBigDecimal?.longValueExact() ?: error("Missing capture frequency")
        // Older KAT exports preserve the receiver target in the paired entry names.
        val target = Regex("_rx([0-9]+)Hz", RegexOption.IGNORE_CASE).find(metaStem.substringAfterLast('/'))?.groupValues?.get(1)?.toLongOrNull() ?: center
        require(rate in 250000..20000000 && center in 0..6000000000L && target in 1000000..6000000000L && abs(target-center)<=rate/2) { "Unsupported SigMF tuning or sample rate" }
        digest.update(meta)
        val id = digest.digest().take(12).joinToString("") { "%02x".format(it) }
        val file = File(dir, "sigmf-${id}_${center}Hz_${rate}sps_rx${target}Hz.${format.extension}")
        if (file.exists()) return file
        val sidecar = File(file.path + ".json")
        val props = JsonObject().apply {
            val notes = parseNotes(json["annotations"], total / format.bytesPerPair)
            if (notes.isNotEmpty()) add("annotations", notes.toAnnotations())
            capture.get("core:datetime")?.asString?.let { timestamp ->
                runCatching { Instant.parse(timestamp).toEpochMilli() }.getOrNull()?.let { addProperty("start_ms",it) }
            }
        }
        try {
            sidecar.writeText(props.toString())
            check(temp.renameTo(file)) { "Could not save imported recording" }
        } catch(e: Exception) {
            sidecar.delete()
            throw e
        }
        return file
    } finally { temp.delete() }
}
