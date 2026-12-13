package app.katmobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import kotlinx.coroutines.*

internal object ConnectedRx {
    @Volatile var visible = false
    fun appearance(context: Context): Appearance {
        val json = context.getSharedPreferences("instrument", Context.MODE_PRIVATE).getString("appearance", "")
        return runCatching { StateFormat.gson.fromJson(json, Appearance::class.java) }.getOrNull() ?: Appearance()
    }

    fun monitor(context: Context, scope: CoroutineScope, bluetooth: Boolean) = scope.launch {
        Hub.detections.collect { isNew ->
            if (!AppLock.locked && !visible && PocketBle.active.value == bluetooth && Hub.status.value.radioKind == RadioKind.FLIPPER) {
                val look = appearance(context)
                if (look.backgroundRx && !look.muted && (!look.unique || isNew)) {
                    alertSignal(context, look)
                    if (look.backgroundNotice) notify(context, "Flipper received a signal")
                }
            }
        }
    }

    fun interrupted(context: Context) {
        if (!visible && appearance(context).backgroundRx) notify(context, "Flipper reception stopped. Check the connection.")
    }

    fun notification(context: Context, channel: String, title: String): Notification.Builder {
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_radio)
            .setContentTitle(if(AppLock.privateAlerts(context)) "KAT Mobile" else title).setContentIntent(open)
    }

    private fun notify(context: Context, title: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("connected_rx_events", "Flipper reception updates", NotificationManager.IMPORTANCE_LOW))
        manager.notify(6202, notification(context, "connected_rx_events", title).setAutoCancel(true).build())
    }
}

class ConnectedBleService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wake: PowerManager.WakeLock? = null
    override fun onBind(intent: Intent?) = null
    override fun onCreate() {
        super.onCreate()
        ConnectedRx.monitor(this, scope, bluetooth = true)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("connected_ble_rx", "Connected Bluetooth reception", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 2, Intent(this, ConnectedBleService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        try {
            startForeground(6201, ConnectedRx.notification(this, "connected_ble_rx", "Flipper RX · Bluetooth")
                .setOngoing(true).addAction(Notification.Action.Builder(null, "Stop RX", stop).build()).build())
            if (intent?.action == "STOP" || !PocketBle.active.value) {
                PocketBle.stop()
                stopSelf()
            } else if (wake == null) {
                // With a timeout, as RadioService's: Android lets go after a day whatever happens here.
                wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KAT:ConnectedBleRx").apply { acquire(24 * 60 * 60 * 1000L) }
            }
        } catch (e: RuntimeException) {
            Hub.notice.value = e.message ?: "Background Bluetooth reception could not start"
            PocketBle.stop()
            stopSelf()
        }
        return START_NOT_STICKY
    }
    override fun onTaskRemoved(rootIntent: Intent?) {
        PocketBle.stop()
        stopSelf()
    }
    override fun onDestroy() {
        scope.cancel()
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}
