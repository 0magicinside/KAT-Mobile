package app.katmobile

import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal enum class CompanionFirmware(val directory: String) {
    Doctor006("doctor-006"),
    Unleashed095("unleashed-095");

    val assetPath get() = "$directory/kat_pocket_remote.fap"
}

internal data class CompanionManifest(val version: Int, val api: Int, val target: Int) {
    val versionLabel get() = "${version ushr 16}.${version and 0xffff}"
}

internal object CompanionPackage {
    private const val maxSize = 512 * 1024
    private val digestLine = Regex("""([0-9a-f]{64}) [ *](\S+)""")

    fun expectedDigest(checksums: String, firmware: CompanionFirmware): String =
        checksums.lineSequence().mapNotNull { digestLine.matchEntire(it.trim()) }
            .filter { it.groupValues[2] == firmware.assetPath }
            .map { it.groupValues[1] }.single()

    fun verify(bytes: ByteArray, expected: String): CompanionManifest {
        require(bytes.size in 52..maxSize) { "Invalid FAP size" }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(hash == expected) { "FAP failed SHA-256 verification" }
        return manifest(bytes)
    }

    fun manifest(bytes: ByteArray): CompanionManifest {
        require(bytes.size in 52..maxSize) { "Invalid FAP size" }
        val elf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun short(at: Int) = elf.getShort(at).toInt() and 0xffff
        fun range(start: Int, length: Int) = start >= 0 && length >= 0 && start <= bytes.size - length
        require(elf.getInt(0) == 0x464c457f && elf.get(4).toInt() == 1 && elf.get(5).toInt() == 1 && short(18) == 40) {
            "Expected a Flipper ARM ELF"
        }
        val table = elf.getInt(32)
        val stride = short(46)
        val count = short(48)
        val strings = short(50)
        require(stride == 40 && strings in 1 until count && range(table, stride * count)) { "Invalid FAP section table" }
        val names = elf.getInt(table + strings * stride + 16)
        val namesLength = elf.getInt(table + strings * stride + 20)
        require(range(names, namesLength)) { "Invalid FAP section names" }
        val sectionName = ".fapmeta".toByteArray()
        val header = (1 until count).singleOrNull { index ->
            val offset = elf.getInt(table + index * stride)
            offset >= 0 && offset < namesLength - sectionName.size &&
                sectionName.indices.all { bytes[names + offset + it] == sectionName[it] } &&
                bytes[names + offset + sectionName.size] == 0.toByte()
        }?.let { table + it * stride } ?: error("Missing FAP manifest")
        val start = elf.getInt(header + 16)
        val size = elf.getInt(header + 20)
        require(size >= 52 && range(start, size) && elf.getInt(start) == 0x52474448 &&
            elf.getInt(start + 4) == 1) { "Invalid FAP manifest" }
        val name = bytes.copyOfRange(start + 20, start + 52).toString(Charsets.US_ASCII).substringBefore('\u0000')
        require(name == "KAT Pocket Remote" && short(start + 12) == 7) { "Unexpected Flipper app or hardware target" }
        return CompanionManifest(elf.getInt(start + 16), elf.getInt(start + 8), short(start + 12))
    }

    suspend fun fetch(release: OfficialRelease, firmware: CompanionFirmware): Pair<ByteArray, CompanionManifest> =
        withContext(Dispatchers.IO) {
            require(Regex("""[0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5}""").matches(release.version))
            val commit = JsonParser.parseString(read(URL(
                "https://api.github.com/repos/KaraZajac/KAT-Mobile/commits/v${release.version}"
            )).toString(Charsets.UTF_8)).asJsonObject["sha"].asString
            require(Regex("[0-9a-f]{40}").matches(commit)) { "Invalid GitHub commit ID" }
            val base = "https://raw.githubusercontent.com/KaraZajac/KAT-Mobile/$commit/companion"
            val expected = expectedDigest(read(URL("$base/SHA256SUMS")).toString(Charsets.UTF_8), firmware)
            val bytes = read(URL("$base/${firmware.assetPath}"))
            bytes to verify(bytes, expected)
        }

    private suspend fun read(url: URL): ByteArray = withContext(Dispatchers.IO) {
        val connection = url.openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 10000
            connection.setRequestProperty("User-Agent", "KAT-Mobile Companion Check")
            check(connection.responseCode == 200) { "GitHub returned HTTP ${connection.responseCode}" }
            connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(output.size() + count <= maxSize) { "Companion download too large" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }
}
