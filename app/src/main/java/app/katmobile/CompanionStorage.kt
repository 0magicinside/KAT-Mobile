package app.katmobile

import io.kat.pocket.RpcPipe
import io.kat.pocket.Wire
import java.io.ByteArrayOutputStream

internal object CompanionStorage {
    private const val directory = "/ext/apps/Sub-GHz"
    private const val name = "kat_pocket_remote.fap"
    private const val active = "$directory/$name"
    private const val staged = "$directory/kat_pocket_remote.part"
    private const val backup = "$directory/kat_pocket_remote.previous"

    data class State(val firmware: CompanionFirmware, val current: CompanionManifest?, val sdkApi: Int?)

    fun inspect(rpc: RpcPipe): State {
        val info = mutableMapOf<String, String>()
        rpc.query(32, 33, byteArrayOf()) {
            val fields = Wire.fields(it)
            info[Wire.data(fields, 1).toString(Charsets.UTF_8)] = Wire.data(fields, 2).toString(Charsets.UTF_8)
        }
        val firmware = when (listOf(info["firmware_version"], info["firmware_branch"]).firstOrNull {
            it == "doctor-006" || it == "unleashed-095"
        }) {
            "doctor-006" -> CompanionFirmware.Doctor006
            "unleashed-095" -> CompanionFirmware.Unleashed095
            else -> error("No matching official FAP for this Flipper firmware.")
        }
        val entries = entries(rpc)
        val file = when {
            name in entries -> active
            backup.substringAfterLast('/') in entries -> backup
            else -> null
        }
        val major = info["firmware_sdk_major"]?.toIntOrNull()?.takeIf { it in 0..0xffff }
        val minor = info["firmware_sdk_minor"]?.toIntOrNull()?.takeIf { it in 0..0xffff }
        val sdkApi = if (major != null && minor != null) (major shl 16) or minor else null
        return State(firmware, file?.let { CompanionPackage.manifest(read(rpc, it)) }, sdkApi)
    }

    fun install(rpc: RpcPipe, before: State, bytes: ByteArray, manifest: CompanionManifest) {
        check(inspect(rpc) == before) { "The Flipper or installed FAP changed. Check again." }
        check(before.sdkApi == null || before.sdkApi == manifest.api) { "Official FAP API does not match this Flipper SDK." }
        val current = before.current
        check(current == null || (current.api == manifest.api &&
            Integer.compareUnsigned(current.version, manifest.version) < 0)) { "No compatible newer FAP is available." }

        requireStatus(rpc.rpc(13, Wire.str(1, directory)), "create app folder", 6)
        val files = entries(rpc)
        val previous = backup.substringAfterLast('/')
        if (previous in files && name !in files) rename(rpc, backup, active)

        rpc.writeFile(staged, bytes)
        check(read(rpc, staged).contentEquals(bytes)) { "The file received by the Flipper does not match the verified FAP." }

        val hasActive = name in entries(rpc)
        if (hasActive) {
            requireStatus(rpc.rpc(12, Wire.str(1, backup)), "remove earlier backup", 7)
            rename(rpc, active, backup)
        }
        try {
            rename(rpc, staged, active)
        } catch (failure: Exception) {
            if (hasActive) runCatching {
                if (name !in entries(rpc)) rename(rpc, backup, active)
            }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    private fun rename(rpc: RpcPipe, from: String, to: String) =
        requireStatus(rpc.rpc(30, Wire.cat(Wire.str(1, from), Wire.str(2, to))), "rename SD file")

    private fun requireStatus(status: Int, operation: String, allowed: Int = 0) {
        check(status == 0 || status == allowed) { "Could not $operation (Flipper status $status)." }
    }

    private fun entries(rpc: RpcPipe): Set<String> {
        val names = mutableSetOf<String>()
        // Some SD cards do not have this category until their first app is installed.
        try {
            rpc.storage(7, 8, directory) {
                names += Wire.data(Wire.fields(it), 2).toString(Charsets.UTF_8)
            }
        } catch (e: IllegalStateException) {
            if (e.message != "Flipper storage returned status 7") throw e
        }
        return names
    }

    private fun read(rpc: RpcPipe, path: String): ByteArray {
        val out = ByteArrayOutputStream()
        rpc.storage(9, 10, path) {
            val data = Wire.data(Wire.fields(it), 4)
            check(out.size() + data.size <= 512 * 1024) { "The installed file is too large." }
            out.write(data)
        }
        return out.toByteArray()
    }
}

internal class CompanionUsbRpc(private val serial: FlipperUsb) : AutoCloseable {
    val rpc = RpcPipe { bytes -> check(serial.write(bytes, bytes.size) == bytes.size) { "USB disconnected." } }
    private var reader: Thread? = null

    fun open() {
        val command = "start_rpc_session\r".toByteArray()
        val acknowledgment = "start_rpc_session\r\n"
        check(serial.write(command, command.size) == command.size) { "USB disconnected." }
        val start = android.os.SystemClock.elapsedRealtime()
        val console = StringBuilder()
        val buffer = ByteArray(1024)
        while (!console.endsWith(acknowledgment)) {
            check(android.os.SystemClock.elapsedRealtime() - start < 4000 && console.length < 16384) {
                "Flipper did not enter USB RPC. Return to the home screen and reconnect."
            }
            val count = serial.read(buffer, 250)
            check(count >= 0) { "USB disconnected." }
            console.append(String(buffer, 0, count, Charsets.US_ASCII))
        }
        reader = kotlin.concurrent.thread(isDaemon = true, name = "Flipper companion RPC") {
            try {
                while (true) {
                    val count = serial.read(buffer, 250)
                    if (count < 0) break
                    if (count > 0) rpc.feed(buffer.copyOf(count))
                }
            } catch (e: Exception) {
                rpc.fail(e)
            } finally {
                rpc.fail(IllegalStateException("USB disconnected."))
            }
        }
        check(rpc.rpc(5, byteArrayOf()) == 0) { "Flipper USB RPC did not respond." }
    }

    override fun close() {
        if (reader != null) runCatching { rpc.rpc(19, byteArrayOf()) }
        serial.close()
        reader?.join(500)
    }
}
