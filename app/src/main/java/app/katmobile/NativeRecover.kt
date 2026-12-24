package app.katmobile

import com.google.gson.Gson
import com.google.gson.JsonParser

/**
 * KAT's key recovery over JNI ([mobile_recover][NativeDecoder]): one background search at a time.
 * The app starts a search with the frames of one remote, polls its progress, may cancel it, and
 * takes the result when it is done. The recovered key is never returned — the core saves it to the
 * key folder and the live keystore, and the app re-decodes the remote's captures from their pulses.
 */
object NativeRecover {
    private val gson = Gson()

    /** One captured press, as the core takes it: protocol and the decoded frame (hex). */
    data class Frame(val protocol: String, val data: String, val extra: String?, val bits: Int)

    /** What [start] returns: the running search's id, or a user-facing reason it could not start. */
    data class Start(val id: Long?, val error: String?)

    /** A running search's progress (0..=99 while running, 100 when done); [done] of [total]
     * candidates, for the time left; the [gpu] searching, once it is up; why the GPU failed or
     * was set aside during this search ([gpu_problem]: the phase it stalled in, a driver error); and
     * how fast both are, when the CPU was found to be the faster one ([rates]). */
    data class Progress(val running: Boolean = false, val percent: Int = 0, val engine: String = "CPU", val cpu_from: Int = 0,
        val done: Long = 0, val total: Long = 0, val gpu: String? = null, val gpu_problem: String? = null, val rates: String? = null)

    /** A finished search: "found" | "not_found" | "cancelled" | "error", a message, and whether the
     * app should re-decode the remote's captures (a key was saved). */
    data class Result(val status: String = "error", val message: String = "", val redecode: Boolean = false)

    /** What [fiatV1Refit] made of a capture: "refit" (a saved key re-fit at a new epoch and was
     * saved), "none" (nothing to do), "error". */
    data class Refit(val status: String = "none", val message: String? = null)

    /**
     * Start a recovery. [kind] is "hitag2", "keeloq", "jlr" or "faac"; [learning] is the KeeLoq
     * learning type ("auto", "6", "7", "8"), ignored otherwise; [serial] (hex) is used for FAAC's
     * message and seed file. [configDir] is the key folder.
     */
    fun start(kind: String, frames: List<Frame>, configDir: String, learning: String? = null, serial: String? = null): Start {
        if (!NativeDecoder.available) return Start(null, "The native KAT core is not loaded")
        val request = gson.toJson(mapOf(
            "kind" to kind,
            "learning" to learning,
            "config_dir" to configDir,
            "serial" to serial,
            "frames" to frames,
        ))
        return runCatching {
            val o = JsonParser.parseString(nativeStart(request) ?: return Start(null, "The recovery could not start")).asJsonObject
            Start(o["id"]?.takeIf { it.isJsonPrimitive }?.asLong, o["error"]?.takeIf { it.isJsonPrimitive }?.asString)
        }.getOrElse { Start(null, it.message ?: "The recovery could not start") }
    }

    /** The search's progress, or null when the core could not say (the last one stands). */
    fun progress(id: Long): Progress? =
        runCatching { nativeProgress(id)?.let { gson.fromJson(it, Progress::class.java) } }.getOrNull()

    fun cancel(id: Long) { runCatching { nativeCancel(id) } }

    /** The result once the search has finished (and the job is cleared); null while it runs. */
    fun take(id: Long): Result? =
        runCatching { nativeTake(id)?.let { gson.fromJson(it, Result::class.java) } }.getOrNull()

    /** Sweep a saved Fiat V1 key's epochs for one capture's [frame] and save it at the epoch that
     * fits (desktop's `refit_fiat_v1_epochs`): a capture whose counter wrapped past the decoder's
     * one-wrap retry resolves without "Recover key", with no search and no second press. A no-op
     * for any other frame or a remote with no saved key. Runs on the caller's thread (~0.2 s worst
     * case) — call it off the UI thread. */
    fun fiatV1Refit(frame: Frame): Refit {
        if (!NativeDecoder.available) return Refit()
        val json = runCatching { nativeFiatV1Refit(gson.toJson(frame)) }.getOrNull() ?: return Refit()
        return runCatching { gson.fromJson(json, Refit::class.java) }.getOrNull() ?: Refit()
    }

    /** Keep key searches off the GPU until the app restarts (a GPU driver that closed the app). */
    fun avoidGpu(why: String) { if (NativeDecoder.available) runCatching { nativeAvoidGpu(why) } }

    /** The GPU backend the key searches use: "Auto" (OpenCL on a Qualcomm Adreno, else Vulkan, and
     * the CPU where that is faster), "Vulkan" or "OpenCL" (Settings, KEY RECOVERY). */
    fun setGpuBackend(name: String) {
        val code = when (name) { "Vulkan" -> 1; "OpenCL" -> 2; else -> 0 }
        if (NativeDecoder.available) runCatching { nativeSetGpuBackend(code) }
    }

    @JvmStatic private external fun nativeStart(request: String): String?
    @JvmStatic private external fun nativeFiatV1Refit(request: String): String?
    @JvmStatic private external fun nativeProgress(id: Long): String?
    @JvmStatic private external fun nativeCancel(id: Long)
    @JvmStatic private external fun nativeTake(id: Long): String?
    @JvmStatic private external fun nativeAvoidGpu(why: String)
    @JvmStatic private external fun nativeSetGpuBackend(backend: Int)
}
