package app.katmobile

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.runtime.*
import kotlinx.coroutines.*

/** The least time the vault stays open behind the app's own file picker. */
internal const val PICKER_MS = 300_000L

/**
 * How long after the app was left the vault locks: at once when the screen went off ([screenOff]), else after the
 * delay the user chose. The app's own file picker is not leaving: a locked app cannot take its answer, and with
 * "Now" every import did nothing and every export left an empty file. It has a limit because the app cannot see
 * the user go on from the picker to somewhere else.
 */
internal fun vaultDelayMs(seconds: Int, screenOff: Boolean, picker: Boolean): Long = when {
    screenOff -> 0L
    picker -> maxOf(seconds*1000L, PICKER_MS)
    else -> seconds*1000L
}

internal object AppLock {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var app: android.app.Application
    private val prefs get() = app.getSharedPreferences("kat_vault_1", 0)
    private var master: ByteArray? = null
    var locked by mutableStateOf(false)
        private set
    var enabled by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var incomplete by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
    var progress by mutableStateOf("")
        private set
    var version by mutableIntStateOf(0)
    private var timeout: Job? = null
    private var due = Long.MAX_VALUE
    private var epoch = 0L
    private var active = false
    private var relock = false
    @Synchronized fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext as android.app.Application
        enabled = prefs.contains("pin")
        locked = enabled
        if (enabled) {
            incomplete = prefs.getBoolean("unsealed",true)
            work {
                progress="Checking storage…"
                withContext(Dispatchers.IO) { LockedFiles(app,ByteArray(0)).cleanup() }
            }
        }
    }
    fun blocked(ctx: Context): Boolean { init(ctx); return locked }
    fun privateAlerts(ctx: Context): Boolean {
        init(ctx)
        return enabled && (locked || option("private"))
    }
    fun option(name: String, default: Boolean = true): Boolean { version; return prefs.getBoolean(name,default) }
    val length get() = prefs.getInt("length",6)
    val seconds get() = prefs.getInt("delay",0)
    /** Said once the vault is open again (closing it clears every notice). */
    var afterUnlock = ""
    val attempts get() = prefs.getInt("failed",0)
    val recoverable get() = prefs.contains("recovery")
    private fun bootCount() = android.provider.Settings.Global.getInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
    fun waitSeconds(): Long {
        if (attempts < 3) return 0L
        val ms = if (bootCount()==prefs.getInt("boot",-2)) prefs.getLong("uptime",0)-SystemClock.elapsedRealtime()
            else prefs.getLong("until",0)-System.currentTimeMillis()
        return (ms.coerceIn(0,PinEnvelope.delaySeconds(attempts)*1000L)+999)/1000
    }
    fun foreground() {
        active = true
        timeout?.cancel()
        if (SystemClock.elapsedRealtime() >= due) lock()
        due = Long.MAX_VALUE
    }
    /** The app is left, or covered by its own file picker ([picker]). */
    fun background(screenOff: Boolean = false, picker: Boolean = false) {
        // The activity stops with the screen too, and calls this again. Android 14 can hold the broadcast back
        // until the app is in front once more: it then locked KAT in the middle of use, one delay later.
        if (screenOff && !option("screen")) return
        active = false
        if (busy) relock = true
        if (!enabled || locked) return
        val delayMs = vaultDelayMs(seconds, screenOff, picker)
        due = minOf(due, SystemClock.elapsedRealtime()+delayMs)
        timeout?.cancel()
        if (delayMs==0L) lock() else timeout=scope.launch {
            delay((due-SystemClock.elapsedRealtime()).coerceAtLeast(0))
            if (!active) lock()
        }
    }
    private fun work(block: suspend () -> Unit) {
        if (busy) return
        busy=true
        message=""
        progress="Checking security…"
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (failure: Exception) {
                if (enabled && locked) incomplete=true
                val full = generateSequence<Throwable>(failure) { it.cause }.any {
                    it is VaultSpaceException || it.message?.contains("ENOSPC")==true
                }
                message=if(full) "Operation incomplete. Free up space on this device, then try again."
                    else "Operation incomplete. Check storage and try again."
            }
            finally {
                busy=false
                if (relock) { relock=false; lock() }
            }
        }
    }
    private fun clearTimer() = prefs.edit().remove("failed").remove("until").remove("uptime").commit()
    private suspend fun verify(input: String, recovery: Boolean=false): ByteArray? {
        if (waitSeconds()>0) return null
        val field = if (recovery) "recovery" else "pin"
        val blob = requireNotNull(prefs.getString(field,null))
        val result = withContext(Dispatchers.Default) { PinEnvelope.unwrap(blob,input,field) }
        if (result==null) {
            val count=attempts+1
            val ms=PinEnvelope.delaySeconds(count)*1000L
            check(prefs.edit().putInt("failed",count).putInt("boot",bootCount()).putLong("until",System.currentTimeMillis()+ms)
                .putLong("uptime",SystemClock.elapsedRealtime()+ms).commit())
            message=if (recovery) "Incorrect recovery code" else "Incorrect PIN"
            version++
        } else check(clearTimer())
        return result
    }
    fun authorize(pin: String, ok: (Long)->Unit) = work {
        val token=epoch
        val result=verify(pin) ?: return@work
        result.fill(0)
        if (token==epoch && !locked && !relock) ok(token)
    }
    fun setup(pin: String, recovery: String?, token: Long?, done: (Long)->Unit) = work {
        require(pin.length in listOf(4,6,8) && pin.all { it in '0'..'9' })
        check(!locked && (!enabled || token==epoch))
        val key = if(enabled) requireNotNull(master) else PinEnvelope.random(32)
        val wrapped=withContext(Dispatchers.Default) { PinEnvelope.wrap(key,pin,"pin") }
        val rescue=withContext(Dispatchers.Default) { recovery?.let { PinEnvelope.wrap(key,it,"recovery") } }
        val edit=prefs.edit().putString("pin",wrapped).putInt("length",pin.length)
        if (!enabled) edit.putString("recovery",rescue).putBoolean("unsealed",true)
        check(edit.commit())
        master=key
        enabled=true
        epoch++
        version++
        done(epoch)
    }
    fun disable(token: Long) {
        check(!locked && enabled && epoch==token && master!=null)
        if (!prefs.edit().clear().commit()) { message="Storage unavailable";return }
        master?.fill(0);master=null;enabled=false;epoch++;version++
    }
    fun options(token: Long, values: Map<String,Boolean>, seconds: Int) {
        check(!locked && enabled && epoch==token)
        val edit=prefs.edit().putInt("delay",seconds)
        values.forEach { (k,v)->edit.putBoolean(k,v) }
        edit.apply()
        version++
    }
    fun lock() {
        if (!enabled || locked) return
        if (busy) { relock=true;return }
        epoch++
        locked=true
        timeout?.cancel()
        due=Long.MAX_VALUE
        val key=requireNotNull(master)
        master=null
        work { seal(key) }
    }
    private suspend fun seal(key:ByteArray) {
        incomplete=true
        try {
            Hub.pendingTx.set(null)
            PocketBle.stop()
            Hub.cancelAnalysis()
            KeyRecovery.cancel()
            val radioService=Intent(app, RadioService::class.java)
            // The Bluetooth reception's service ends with its session.
            app.stopService(radioService)
            app.getSystemService(NotificationManager::class.java)?.apply { cancel(6202);cancel(10) }
            progress="Closing session…"
            withContext(Dispatchers.IO) {
                withTimeoutOrNull(30_000) {
                    // RF Lab drives the HackRF in its own USB session, outside Hub.status: wait for
                    // it too (its pages cancel on ON_STOP) before sealing `rf_lab`.
                    while (Hub.offlineBusy.value || Hub.exportingIq.value || PocketBle.active.value ||
                        Hub.status.value.running || Hub.status.value.recording.isNotEmpty() ||
                        LabReceiver.active.get() || ParallelRx.active) delay(100)
                    true
                } ?: error("Receiver busy")
                Hub.closeForLock()
                progress="Sealing files…"
                LockedFiles(app,key).run(true)
            }
            check(prefs.edit().putBoolean("unsealed",false).commit())
            incomplete=false
            message=""
        } finally { key.fill(0) }
    }
    fun retry(pin:String) = work {
        if (!locked || !enabled || !incomplete) return@work
        val key=verify(pin) ?: return@work
        seal(key)
        progress="Encryption complete"
    }
    fun unlock(input: String, recovery: Boolean=false) = work {
        if (!locked) return@work
        val key=verify(input,recovery) ?: return@work
        try {
            check(prefs.edit().putBoolean("unsealed",true).commit())
            progress="Opening files…"
            withContext(Dispatchers.IO) { LockedFiles(app,key).run(false) }
            if (recovery) {
                check(prefs.edit().clear().commit())
                enabled=false
                key.fill(0)
                Hub.notice.value="Recovery complete. Set a new PIN in Security & Privacy."
            } else master=key
            epoch++
            Hub.initialize(app,unlocked=true)
            locked=false
            incomplete=false
            version++
            if (Hub.notice.value.isBlank()) Hub.notice.value=afterUnlock
            afterUnlock=""
        } catch (e: Exception) { key.fill(0);throw e }
    }
}
