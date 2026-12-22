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
import kotlinx.coroutines.flow.first

internal object ConnectedRx {
    @Volatile var visible = false
    fun appearance(context: Context): Appearance {
        val json = context.getSharedPreferences("instrument", Context.MODE_PRIVATE).getString("appearance", "")
        return runCatching { StateFormat.gson.fromJson(json, Appearance::class.java) }.getOrNull() ?: Appearance()
    }

    fun monitor(context: Context, scope: CoroutineScope, bluetooth: Boolean) = scope.launch {
        Hub.detections.collect { event ->
            if (!AppLock.locked && !visible && event.flipper && (event.source == "Pocket BLE live") == bluetooth) {
                val look = appearance(context)
                if (look.backgroundRx && look.allowsDetection(event)) {
                    alertSignal(context, look)
                    if (look.backgroundNotice) notify(context, "Flipper received a signal")
                }
            }
        }
    }

    fun interrupted(context: Context, flipper: Boolean = true) {
        if (Hub.status.value.transmitting) return
        val elapsed = RxHealth.interrupted()
        val look = appearance(context)
        val receiver = if (flipper) "Flipper" else "USB"
        val title = "$receiver RX interrupted" + (elapsed?.let { " after $it" } ?: "") + ". Check the connection."
        if (!visible && look.backgroundRx && (flipper || look.backgroundNotice)) {
            runCatching { notify(context, title, !flipper) }
        }
        if (elapsed != null && !AppLock.locked && (visible || look.backgroundRx))
            runCatching { alertSignal(context, look) }
    }

    fun notification(context: Context, channel: String, title: String): Notification.Builder {
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_radio)
            .setContentTitle(if(AppLock.privateAlerts(context)) "KAT Mobile" else title).setContentIntent(open)
    }

    private fun notify(context: Context, title: String, usb: Boolean = false) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = if (usb) "usb_rx_events" else "connected_rx_events"
        val label = if (usb) "USB reception interruptions" else "Flipper reception updates"
        manager.createNotificationChannel(NotificationChannel(channel, label, NotificationManager.IMPORTANCE_LOW))
        manager.notify(if (usb) 6203 else 6202, notification(context, channel, title).setAutoCancel(true).build())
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
            } else {
                // With a timeout, as RadioService's: Android lets go after a day whatever happens here.
                if (wake == null) wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KAT:ConnectedBleRx").apply { acquire(24 * 60 * 60 * 1000L) }
                // Until the session ends; a start for the next one that came meanwhile keeps it.
                scope.launch { PocketBle.active.first { !it }; stopSelf(startId) }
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
