package app.katmobile

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Runs a key-recovery search ([KeyRecovery]) in the foreground, so a search that takes minutes or
 * hours is not killed when the app goes to the background. The ongoing notification shows the
 * progress and has a Cancel action; a partial wake lock keeps the CPU awake. The search itself runs
 * on the core's own thread — this service polls it and, when it ends, re-decodes the remote's
 * captures, posts how it ended and stops. A search this service cannot follow is cancelled, never
 * left running on its own (it could not be seen or stopped).
 */
class RecoveryService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        // The channel must exist before the first startForeground() builds a notification on it.
        // Heavier start-up (Hub.initialize) is deferred to onStartCommand, after startForeground.
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("recovery", "Key recovery", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Honour the foreground-service contract first, before any other work: a service started
        // with startForegroundService() must call startForeground() within a few seconds or Android
        // kills the process (ForegroundServiceDidNotStartInTimeException). Loading the session, an
        // immediate cancel, or a locked app must not delay this call.
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(9, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(9, notification())
            }
        } catch (e: Exception) {
            KeyRecovery.abandon(this, "Key recovery stopped: Android did not let it run in the foreground (${e.message ?: e.javaClass.simpleName}).")
            stopSelf()
            return START_NOT_STICKY
        }
        if (AppLock.blocked(this)) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        if (intent?.action == "CANCEL") {
            KeyRecovery.cancel()
            // A Cancel from a notification the app's last process left: nothing here to follow.
            if (job?.isActive != true) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            return START_NOT_STICKY
        }
        if (job?.isActive == true) return START_STICKY
        Hub.initialize(this)
        wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kat:recovery")
            .apply { runCatching { acquire(12 * 60 * 60 * 1000L) } }
        job = scope.launch {
            // The notification follows what it shows, not every poll.
            val notifier = launch {
                KeyRecovery.running.map { it?.let { r -> r.percent to r.progressLine } }.distinctUntilChanged().collectLatest { shown ->
                    if (shown != null) runCatching { getSystemService(NotificationManager::class.java).notify(9, notification()) }
                }
            }
            try {
                KeyRecovery.drive(this@RecoveryService)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                KeyRecovery.abandon(this@RecoveryService, "Key recovery stopped on an app error: ${e.message ?: e.javaClass.simpleName}.")
            } finally {
                notifier.cancel()
                withContext(NonCancellable) { finish() }
            }
        }
        return START_STICKY
    }

    private fun finish() {
        // A search still running here lost its driver (the service is going): stop it rather than
        // leave it searching where nothing shows it or can cancel it.
        if (KeyRecovery.running.value != null) KeyRecovery.abandon(this, null)
        KeyRecovery.lastMessage.value?.let(::notifyResult)
        KeyRecovery.lastMessage.value = null
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        job?.cancel()
        if (KeyRecovery.running.value != null) KeyRecovery.abandon(this, null)
        wake?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }

    /** How the search ended, after its progress notification is gone: the app may be in the background. */
    private fun notifyResult(message: String) {
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        // The expanded text too: it showed the remote's serial and key under a private notification.
        val shown=if(AppLock.privateAlerts(this)) "Task finished" else message
        runCatching {
            getSystemService(NotificationManager::class.java).notify(10, Notification.Builder(this, "recovery")
                .setContentTitle(if(AppLock.privateAlerts(this)) "KAT Mobile" else "Key recovery finished")
                .setContentText(shown)
                .setStyle(Notification.BigTextStyle().bigText(shown))
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build())
        }
    }

    private fun notification(): Notification {
        val r = KeyRecovery.running.value
        val title = r?.let { "Recovering ${it.label.lowercase()} · ${it.serial}" } ?: "Key recovery"
        val text = r?.progressLine ?: "Working…"
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val cancel = PendingIntent.getService(this, 1, Intent(this, RecoveryService::class.java).setAction("CANCEL"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "recovery")
            .setContentTitle(if(AppLock.privateAlerts(this)) "KAT Mobile" else title)
            .setContentText(if(AppLock.privateAlerts(this)) "Task active" else text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Cancel", cancel).build())
            .also { if (r != null && r.percent in 0..100) it.setProgress(100, r.percent, false) }
            .build()
    }
}
