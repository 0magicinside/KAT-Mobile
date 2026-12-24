package app.katmobile

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The app's side of key recovery, as desktop KAT's signal-menu "Recover key" (its `*_bf` jobs): a
 * long search the user starts on one remote's captures, runs in [RecoveryService] so it survives
 * the app going to the background, and ends by saving the key and re-decoding the remote's captures.
 * One search at a time. The key bytes are never shown — a car key is a vehicle secret, and the
 * others are reported only as a type and the remote's serial.
 *
 * A search that was running when the app's process ended is reported the next time the app starts
 * ([checkLastRun]), with Android's reason; if it was on the GPU, key searches move to the CPU
 * (Settings, KEY RECOVERY, turns the GPU back on): a phone's GPU driver can close the app where
 * desktop GPUs do not.
 */
object KeyRecovery {
    /** Which recovery a capture is eligible for, and the frames of the whole remote. */
    data class Candidate(
        val kind: String,
        /** For the button and messages: "HiTag2 key", "KeeLoq key", "JLR car key", "FAAC SLH seed". */
        val label: String,
        /** The remote, for the message: a serial or folded id, hex. */
        val serial: String,
        val captureIds: Set<String>,
        val frames: List<NativeRecover.Frame>,
    )

    /** A running search, for the UI and the service. */
    data class Running(
        val id: Long,
        val kind: String,
        val label: String,
        val serial: String,
        val captureIds: Set<String>,
        val percent: Int = 0,
        val engine: String = "CPU",
        val cpuFrom: Int = 0,
        /** The time left to the end of the range ("12 min"), once there is a rate; the search stops
         * at the key, on average halfway. */
        val left: String = "",
        /** The GPU it runs on, once that is up. */
        val gpu: String = "",
        /** Why the GPU failed or was set aside during this search, when it was: the phase it stalled
         * in or the driver's error, which a phone has no other place to show (KAT-Mobile #15). */
        val gpuProblem: String = "",
        /** How fast the CPU and the GPU are, when the search timed them and went on on the CPU. */
        val rates: String = "",
    ) {
        /** "37% · GPU (Adreno (TM) 740 (Vulkan)) · at most 12 min left", as desktop's progress line. */
        val progressLine: String get() = buildString {
            append("$percent%  ·  ")
            append(if (gpu.isNotBlank() && engine.startsWith("GPU")) "$engine · $gpu" else engine)
            if (cpuFrom > 0) append("  ·  CPU from $cpuFrom%")
            if (left.isNotBlank()) append("  ·  at most $left left")
        }
    }

    val running = MutableStateFlow<Running?>(null)
    /** The last finished result's message (also shown as a notice and a notification). */
    val lastMessage = MutableStateFlow<String?>(null)

    private val HITAG2 = setOf("Fiat V1", "Fiat V2", "Renault V1", "Hitag2")
    private const val KEELOQ_UNKNOWN = "KeeLoq (Unknown)"
    private val gson = Gson()

    /** The remotes recovered this session, not offered again even before their captures are
     * re-decoded. Read from the UI thread ([offer]) and written from the service's coroutine ([drive]). */
    private val recovered = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Remotes whose Fiat V1 epoch re-fit has been tried this session ([autoRefit]), so a burst of
     * presses of one remote starts a single sweep rather than one per press. */
    private val refitAttempted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun field(c: Capture, key: String): String? =
        c.decode.takeIf { it.isNotBlank() }?.let {
            runCatching { JsonParser.parseString(it).asJsonObject[key]?.takeIf { v -> v.isJsonPrimitive }?.asString }.getOrNull()
        }

    private fun bits(c: Capture): Int? =
        c.decode.takeIf { it.isNotBlank() }?.let { runCatching { JsonParser.parseString(it).asJsonObject["bits"]?.asInt }.getOrNull() }

    /** A Microchip HCS361 / HCS362 capture (`Microchip-HCS36x [KeeLoq (…)]`): its data is the
     * KeeLoq code word an HCS200 sends, so the KeeLoq search takes it (desktop's `is_keeloq_chip`). */
    private fun isKeeloqChip(protocol: String) = protocol.substringBefore(" [") in setOf("Microchip-HCS361", "Microchip-HCS362")

    /** Whether the remote [c] came from has a key KAT does not know, which the search can recover.
     * KeeLoq as desktop's menu decides it, by name: a 64-bit frame no key decrypts is
     * "KeeLoq (Unknown)", an HCS361 / HCS362 one "Microchip-HCS36x [KeeLoq (Unknown)]" (those are
     * receive-only, known key or not). The others as KAT's core decides it: a HiTag2 remote's decode
     * says "encoder-capable" with or without a key, since its encoder can replay it, so the core looks
     * for a key that verifies the frame (one saved by a recovery too, also after a restart). */
    private fun keyUnknown(c: Capture): Boolean = decodedAs(c).let { name ->
        when {
            isKeeloqChip(name) -> name.endsWith("[$KEELOQ_UNKNOWN]")
            name.startsWith("KeeLoq") -> name == KEELOQ_UNKNOWN && bits(c) == 64
            else -> !NativeTx.actions(c.decode).key_known
        }
    }

    /** What [c] was decoded as ("KeeLoq (Unknown)", "Ford V1 (JLR)"). A reception is listed under its
     * decoder's name ("KeeLoq", "Ford V1"); only a desktop .fob's protocol says more, so the recovery
     * was offered for those files and never for a KeeLoq, JLR or FAAC remote the phone had heard. */
    private fun decodedAs(c: Capture): String = field(c, "protocol") ?: c.protocol

    private fun frame(c: Capture): NativeRecover.Frame? {
        val data = field(c, "data") ?: return null
        val bits = bits(c) ?: return null
        return NativeRecover.Frame(c.protocol, data, field(c, "extra"), bits)
    }

    /** By the name it is listed under first: the decode is JSON, and [offer] asks of every capture in the session. */
    private fun kindOf(c: Capture): Pair<String, String>? = when {
        c.protocol in HITAG2 -> "hitag2" to "HiTag2 key"
        c.protocol.startsWith("KeeLoq") || isKeeloqChip(c.protocol) -> "keeloq" to "KeeLoq key"
        c.protocol == "Faac SLH" -> "faac" to "FAAC SLH seed"
        c.protocol.startsWith("Ford V1") && decodedAs(c) == "Ford V1 (JLR)" -> "jlr" to "JLR car key"
        else -> null
    }

    /** How a remote's captures are grouped: by folded id for JLR (the serial is enciphered), else
     * by serial. */
    private fun remoteKey(c: Capture, kind: String): String? = when (kind) {
        "jlr" -> field(c, "data")?.let { runCatching { (it.toULong(16) and 0xFFFFu).toString(16) }.getOrNull() }
        else -> c.serial.takeIf { it.isNotBlank() }
    }

    /** What the signal details offer for [selected]. */
    sealed interface Offer {
        /** Enough presses: the recovery can start. */
        data class Ready(val candidate: Candidate) : Offer
        /** An eligible protocol whose key is unknown, but not enough distinct presses yet. */
        data class NeedMore(val label: String, val have: Int, val need: Int) : Offer
        /** Not a recoverable capture (or its key is already known / was recovered). */
        data object None : Offer
    }

    /** The recovery offered for [selected] given all [captures]. */
    fun offer(selected: Capture, captures: List<Capture>): Offer {
        val (kind, label) = kindOf(selected) ?: return Offer.None
        if (!keyUnknown(selected)) return Offer.None
        val key = (remoteKey(selected, kind) ?: return Offer.None).lowercase()
        if ("$kind/$key" in recovered) return Offer.None
        // Two presses of a KeeLoq remote fit a wrong key about as often as the right one.
        val min = if (kind == "faac" || kind == "keeloq") 3 else 2
        val group = captures.filter { kindOf(it)?.first == kind && remoteKey(it, kind)?.lowercase() == key && keyUnknown(it) }
        // Distinct presses (different frames) only.
        // The core's HiTag2 search starts from the first frame, and pairs the newest that goes with it: the
        // capture shown, as desktop's. Started from the oldest, it was refused when that one was another button's
        // (FCA fobs), or searched for a key two presses days apart do not share.
        val shownFirst = if (kind == "hitag2") group.sortedByDescending { it.id == selected.id } else group
        val frames = shownFirst.mapNotNull(::frame).distinctBy { it.data to it.extra }
        return if (frames.size >= min) {
            Offer.Ready(Candidate(kind, label, key.uppercase(), group.map { it.id }.toSet(), frames))
        } else {
            Offer.NeedMore(label, frames.size, min)
        }
    }

    /** Desktop's per-tick Fiat V1 epoch re-fit (`refit_fiat_v1_epochs`), run on ingest ([Hub.add]):
     * when a Fiat V1 capture whose saved key has drifted past a counter wrap is added, sweep the
     * saved key's epochs on a background thread (~0.2 s, no search, no second press) and, on a fit,
     * save it and re-decode the remote's captures so they send fresh codes — with no "Recover key"
     * tap. A no-op for any other capture, a remote with no saved key, or one tried already. */
    fun autoRefit(capture: Capture, captures: List<Capture>) {
        if (capture.protocol != "Fiat V1" || !keyUnknown(capture)) return
        val key = (remoteKey(capture, "hitag2") ?: return).lowercase()
        if ("hitag2/$key" in recovered || !refitAttempted.add("hitag2/$key")) return
        val frame = frame(capture) ?: return
        Thread {
            val reply = NativeRecover.fiatV1Refit(frame)
            if (reply.status == "refit") {
                recovered += "hitag2/$key"
                val ids = captures.filter { remoteKey(it, "hitag2")?.lowercase() == key }.map { it.id }.toSet() + capture.id
                Hub.redecodeCaptures(ids)
                reply.message?.let { Hub.log(it) }
            }
        }.apply { isDaemon = true; name = "kat-fiat-refit" }.start()
    }

    /** What a recovery does and roughly how long, for the button's hint. */
    fun hint(kind: String): String = when (kind) {
        "hitag2" -> "Two presses of the remote recover its HiTag2 key. On the phone's GPU if it has one, else the CPU — this can take a while."
        "keeloq" -> "Three presses recover a magic-serial KeeLoq key (a 2^32 search, GPU or CPU)."
        "jlr" -> "Two presses recover the fob's car key (a 2^32 search). The key is a vehicle secret and is not shown."
        "faac" -> "Three or more presses recover the remote's seed (a 2^32 search)."
        else -> ""
    }

    /** Whether a long search is running (only one at a time). */
    fun busy() = running.value != null

    /** Start [candidate]'s search in the foreground service. Returns an error, or null on success. */
    fun start(context: Context, candidate: Candidate): String? {
        if (busy()) return "A key recovery is already running"
        val app = context.applicationContext
        val dir = java.io.File(app.filesDir, "kat").apply { mkdirs() }.absolutePath
        val learning = if (candidate.kind == "keeloq") "auto" else null
        val started = NativeRecover.start(candidate.kind, candidate.frames, dir, learning, candidate.serial)
        val id = started.id ?: return started.error ?: "The recovery could not start"
        val r = Running(id, candidate.kind, candidate.label, candidate.serial, candidate.captureIds,
            engine = if (candidate.kind in GPU_KINDS && gpuAllowed(app) && !gpuAvoided) "GPU (starting)" else "CPU")
        running.value = r
        mark(app, r)
        val intent = Intent(app, RecoveryService::class.java).setAction("START")
        try {
            app.startForegroundService(intent)
        } catch (e: Exception) {
            // Android refused the foreground service (the app in the background, a vendor's limit):
            // a search left running without it could not be followed or cancelled.
            NativeRecover.cancel(id)
            running.value = null
            unmark(app)
            return "Key recovery could not start in the foreground: ${e.message ?: e.javaClass.simpleName}"
        }
        Hub.log("${candidate.label} recovery started · remote ${candidate.serial}")
        return null
    }

    /** Ask the running search to stop. */
    fun cancel() {
        running.value?.let { NativeRecover.cancel(it.id) }
    }

    /**
     * Drive the running search to completion (the service calls this): poll progress, and when it is
     * done, re-decode the remote's captures and report. Returns when there is nothing left to run.
     */
    suspend fun drive(context: Context) {
        val app = context.applicationContext
        // The engine phase the rate is measured in (desktop's `phase_rate`): a GPU that came up
        // after a minute, or a CPU that took over from it, is timed on its own.
        var phase = Triple("", 0L, 0L)
        while (true) {
            val r = running.value ?: return
            val result = NativeRecover.take(r.id)
            if (result == null) {
                val p = NativeRecover.progress(r.id)
                if (p != null) {
                    val now = SystemClock.elapsedRealtime()
                    if (p.engine != phase.first || p.done < phase.third) phase = Triple(p.engine, now, p.done)
                    val (_, since, from) = phase
                    val left = if (p.done > from && now > since) {
                        durationLabel((p.total - p.done).toDouble() * (now - since) / (p.done - from) / 1000.0)
                    } else ""
                    val next = r.copy(percent = p.percent, engine = p.engine, cpuFrom = p.cpu_from, left = left, gpu = p.gpu.orEmpty(), gpuProblem = p.gpu_problem.orEmpty(), rates = p.rates.orEmpty())
                    if (next.engine != r.engine || next.gpu != r.gpu) mark(app, next)
                    running.value = next
                }
                delay(400)
                continue
            }
            // Don't offer this remote again, even before its captures are re-decoded.
            if (result.status == "found") recovered += "${r.kind}/${r.serial.lowercase()}"
            if (result.redecode) {
                // The search is over: an app that closes now is not the GPU's doing.
                mark(app, r.copy(engine = "Re-decoding", gpu = ""))
                Hub.redecodeCaptures(r.captureIds)
            }
            Hub.log(result.message)
            // Desktop shows how a search ended on its status line; here a notice and a notification
            // (a cancel the user asked for goes to the log only).
            if (result.status != "cancelled") {
                lastMessage.value = result.message
                Hub.notice.value = result.message
            }
            unmark(app)
            running.value = null
            return
        }
    }

    /** Stop the running search because nothing can follow it any more (the service could not run or
     * is going): cancel it in the core, clear it, and say why ([message]; null: say nothing). */
    fun abandon(context: Context, message: String?) {
        val r = running.value ?: return
        NativeRecover.cancel(r.id)
        running.value = null
        unmark(context.applicationContext)
        if (message != null) {
            Hub.log(message)
            Hub.notice.value = message
        }
    }

    /** "12 s", "4 min", "1 h 05 min" (desktop's `duration_label`). */
    fun durationLabel(secs: Double): String {
        val s = Math.round(secs.coerceAtLeast(0.0))
        return when {
            s < 100 -> "$s s"
            s < 6000 -> "${(s + 30) / 60} min"
            else -> "${s / 3600} h ${"%02d".format(java.util.Locale.US, (s % 3600) / 60)} min"
        }
    }

    // ---- the GPU preference, and a search the app's process did not live to finish ----------------

    /** The searches that can run on the GPU (JLR and FAAC are CPU-only, as on desktop). */
    private val GPU_KINDS = setOf("hitag2", "keeloq")
    private const val PREFS = "key_recovery"
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Set once this process told the core to keep off the GPU: it stays off until the app restarts. */
    @Volatile private var gpuAvoided = false

    /** Whether key searches may use the GPU (Settings, KEY RECOVERY): on unless the user turned it off
     * or a GPU search closed the app. */
    fun gpuAllowed(context: Context) = prefs(context).getBoolean("gpu", true)

    /** The GPU backends Settings offers. */
    val GPU_BACKENDS = listOf("Auto", "OpenCL", "Vulkan")

    /** The GPU backend the key searches use (Settings, KEY RECOVERY): "Auto" unless the user chose.
     * One that was chosen is used even where the CPU is faster; "Auto" times both. */
    fun gpuBackend(context: Context): String =
        prefs(context).getString("gpu_backend", "Auto")?.takeIf { it in GPU_BACKENDS } ?: "Auto"

    fun setGpuBackend(context: Context, name: String) {
        prefs(context).edit().putString("gpu_backend", name).apply()
        NativeRecover.setGpuBackend(name)
    }

    /** What a backend choice does, for Settings. */
    fun gpuBackendNote(name: String): String = when (name) {
        "OpenCL" -> "OpenCL, even where the CPU is faster: the GPU vendor's compute API (Qualcomm's on a Snapdragon phone). On a phone without OpenCL, HiTag2 searches run on the CPU; KeeLoq's use Vulkan."
        "Vulkan" -> "Vulkan, even where the CPU is faster: how key searches ran before OpenCL."
        else -> "Auto: a search times the CPU and the GPU for a few seconds each and goes on with the faster one. On the GPU, HiTag2 searches use OpenCL on a Snapdragon (Adreno) phone, where Vulkan could stall partway, and Vulkan elsewhere."
    }

    fun setGpuAllowed(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("gpu", on).remove("gpu_off").apply()
        if (!on) avoidGpu("turned off in Settings")
    }

    /** Why the GPU is off, for Settings: the search that closed the app, or null (the user's choice
     * or on). Whether turning it on waits for a restart. */
    fun gpuNote(context: Context): String = when {
        !gpuAllowed(context) -> prefs(context).getString("gpu_off", null)
            ?.let { "Off since a key recovery on the GPU closed the app ($it)." }
            ?: "Off: key searches run on the CPU."
        gpuAvoided -> "On from the next time KAT Mobile starts; this session's searches stay on the CPU."
        else -> "Key searches can run on the phone's GPU instead of on every CPU core; the result is the same."
    }

    private fun avoidGpu(why: String) {
        gpuAvoided = true
        NativeRecover.avoidGpu(why)
    }

    /** What is kept while a search runs: enough to say, after the process ended, which search it was
     * and whether the GPU was searching. */
    private data class Marker(val kind: String = "", val label: String = "", val serial: String = "",
        val engine: String = "", val gpu: String = "", val started: Long = 0)

    @android.annotation.SuppressLint("ApplySharedPref") // at once, below
    private fun mark(context: Context, r: Running) {
        val marker = Marker(r.kind, r.label, r.serial, r.engine, r.gpu, System.currentTimeMillis())
        // Written at once: a driver that takes the process down leaves no time for a deferred write.
        prefs(context).edit().putString("running", gson.toJson(marker)).commit()
    }

    private fun unmark(context: Context) {
        prefs(context).edit().remove("running").apply()
    }

    /**
     * At the app's start ([Hub.initialize]): keep the GPU off if Settings say so, and report a search
     * the last process did not finish — Android's reason (API 30+), and if it was on the GPU and the
     * app closed without the user or an update closing it, keep the GPU off from now on.
     */
    @android.annotation.SuppressLint("ApplySharedPref") // reported once, even if this process ends too
    fun checkLastRun(context: Context) {
        val app = context.applicationContext
        NativeRecover.setGpuBackend(gpuBackend(app))
        if (!gpuAllowed(app)) avoidGpu("turned off in Settings")
        val p = prefs(app)
        val marker = p.getString("running", null)?.let { runCatching { gson.fromJson(it, Marker::class.java) }.getOrNull() } ?: return
        p.edit().remove("running").commit()
        val exit = lastExit(app, marker.started)
        val exitReason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) exit?.reason else null
        val reason = exit?.let(::exitLabel) ?: "Android kept no reason"
        val what = "${marker.label} recovery of remote ${marker.serial}"
        // The phone restarted since the search began: nothing went wrong in the app.
        val rebooted = System.currentTimeMillis() - SystemClock.elapsedRealtime() > marker.started
        val byUser = exitReason in BENIGN_EXITS
        // A driver that takes the app down shows as a native crash, a kill or no reason at all; a
        // Java exception, or Android reclaiming memory, is not the GPU's doing.
        val gpuSuspect = marker.engine.startsWith("GPU") && (exitReason == null || exitReason in GPU_EXITS)
        val message = when {
            rebooted -> "The $what stopped when the phone restarted."
            byUser -> "The $what stopped when the app was closed ($reason)."
            gpuSuspect -> {
                val gpu = marker.gpu.ifBlank { "the phone's GPU" }
                p.edit().putBoolean("gpu", false).putString("gpu_off", reason).apply()
                avoidGpu("it closed the app during a search")
                "KAT Mobile closed during the $what on the GPU ($gpu): $reason. Key recovery now runs on the CPU; " +
                    "Settings, KEY RECOVERY, turns the GPU back on. Please report it with the phone's model (${device()})."
            }
            else -> "KAT Mobile closed during the $what: $reason. Start it again from the remote's details. " +
                "Please report it with the phone's model (${device()})."
        }
        Hub.log(message)
        if (!byUser && !rebooted) Hub.notice.value = message
    }

    /** Exits the user or the system's package handling asked for: not the search's doing. */
    private val BENIGN_EXITS = setOf(10 /* USER_REQUESTED */, 11 /* USER_STOPPED */, 15 /* PACKAGE_STATE_CHANGE */,
        16 /* PACKAGE_UPDATED */, 8 /* PERMISSION_CHANGE */)

    /** Exits a GPU driver causes: unknown, killed by a signal, a native crash, not responding, other. */
    private val GPU_EXITS = setOf(0 /* UNKNOWN */, 2 /* SIGNALED */, 5 /* CRASH_NATIVE */, 6 /* ANR */, 13 /* OTHER */)

    private fun device() = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"

    /** The app's own process exit since [since] (newest first), where Android keeps it (API 30+). */
    private fun lastExit(context: Context, since: Long): ApplicationExitInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, 0, 8)
                .firstOrNull { it.timestamp >= since && it.processName == context.packageName }
        }.getOrNull()
    }

    private fun exitLabel(e: ApplicationExitInfo): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "the app closed"
        val why = when (e.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash, signal ${e.status}"
            ApplicationExitInfo.REASON_CRASH -> "app crash"
            ApplicationExitInfo.REASON_ANR -> "not responding"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "closed by Android for memory"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "closed by Android for its CPU use"
            ApplicationExitInfo.REASON_SIGNALED -> "killed, signal ${e.status}"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "closed by the user"
            ApplicationExitInfo.REASON_USER_STOPPED -> "stopped by the user"
            ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "the app was updated"
            else -> "closed, reason ${e.reason}"
        }
        // Android's own words where they add to the reason (an exception, an ANR's cause); a native
        // crash's description is just "crash".
        val detail = e.description?.trim()?.take(160)?.takeIf { it.isNotBlank() && !it.equals("crash", ignoreCase = true) }
        return if (detail == null) why else "$why: $detail"
    }
}
