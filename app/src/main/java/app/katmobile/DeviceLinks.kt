package app.katmobile

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

internal enum class Access { NEEDED, GRANTED, DENIED }
internal enum class BleLink { OFF, CONNECTING, CONNECTED }
internal data class UsbLink(val key: String, val name: String, val flipper: Boolean, val access: Access) {
    val detail get() = when (access) {
        Access.GRANTED -> "USB access granted"
        Access.DENIED -> "USB access denied"
        Access.NEEDED -> "USB access required"
    }
}

internal data class LinkEvent(val time: Long, val message: String)
internal enum class LinkBadge(val label: String, val active: Boolean = false) {
    WAITING("WAITING"), LOST("USB LOST"), DETECTED("DETECTED"), DENIED("NO ACCESS"),
    MULTIPLE("MULTIPLE"), CONNECTING("LINKING"), CONNECTED("CONNECTED", true),
    STALL("RX STALL"), LIVE("RX LIVE", true), FILE("IQ FILE"), TX("TX", true)
}

// Session only. Keep display names for the UI, never persist USB paths or Bluetooth addresses.
internal data class LinkBook(
    val usb: List<UsbLink> = emptyList(),
    val ble: BleLink = BleLink.OFF,
    val events: List<LinkEvent> = emptyList(),
    val lastLost: Map<Boolean, String> = emptyMap()
) {
    fun clearHistory() = copy(events = emptyList())

    fun scan(found: List<UsbLink>, now: Long, deniedKey: String? = null): LinkBook {
        val previous = usb.associateBy { it.key }
        val lost = lastLost.toMutableMap()
        val changes = mutableListOf<LinkEvent>()
        for (old in usb) if (found.none { it.key == old.key }) {
            lost[old.flipper] = old.name
            changes += LinkEvent(now, old.name + " · USB disconnected")
        }
        val current = found.map { link ->
            val old = previous[link.key]
            val next = if (link.access != Access.GRANTED &&
                (link.key == deniedKey || old?.access == Access.DENIED)) link.copy(access = Access.DENIED) else link
            if (old == null || old.access != next.access) {
                val message = when {
                    old != null -> next.detail
                    lost[link.flipper] == next.name -> "USB reconnected"
                    else -> "USB detected"
                }
                changes += LinkEvent(now, next.name + " · " + message)
            }
            lost.remove(link.flipper)
            next
        }
        return copy(usb = current, lastLost = lost, events = (changes.asReversed() + events).take(8))
    }

    fun bluetooth(next: BleLink, now: Long): LinkBook {
        if (next == ble) return this
        val text = when (next) {
            BleLink.CONNECTING -> "Connecting"
            BleLink.CONNECTED -> "Connected"
            BleLink.OFF -> "Disconnected"
        }
        return copy(ble = next, events = (listOf(LinkEvent(now, "Flipper Bluetooth · " + text)) + events).take(8))
    }

    fun badge(flipper: Boolean, wireless: Boolean, running: Boolean, offline: Boolean, transmitting: Boolean): LinkBadge {
        if (transmitting) return LinkBadge.TX
        if (running) return LinkBadge.LIVE
        if (offline) return LinkBadge.FILE
        if (flipper && wireless) return when (ble) {
            BleLink.CONNECTED -> LinkBadge.CONNECTED
            BleLink.CONNECTING -> LinkBadge.CONNECTING
            BleLink.OFF -> LinkBadge.WAITING
        }
        val matches = usb.filter { it.flipper == flipper }
        if (matches.isEmpty()) return if (flipper in lastLost) LinkBadge.LOST else LinkBadge.WAITING
        if (matches.size > 1) return LinkBadge.MULTIPLE
        return when (matches.single().access) {
            Access.NEEDED -> LinkBadge.DETECTED
            Access.DENIED -> LinkBadge.DENIED
            Access.GRANTED -> LinkBadge.CONNECTED
        }
    }

    fun summary(flipper: Boolean): String {
        val radios = usb.filter { it.flipper == flipper }
        if (radios.isEmpty()) return lastLost[flipper]?.let { "$it disconnected · Waiting for USB" }
            ?: if (flipper) "Waiting for Flipper Zero · USB OTG" else "Waiting for HackRF or RTL-SDR · USB OTG"
        if (radios.size > 1) return "${radios.size} USB radios · Tap status for details"
        val radio = radios.single()
        return radio.name + " · " + when (radio.access) {
            Access.GRANTED -> "Ready for RX"
            Access.NEEDED -> "Start RX to allow USB access"
            Access.DENIED -> "USB denied · Start RX to retry"
        }
    }
}

private val UsbDevice.attachmentKey get() = "$deviceName:$vendorId:$productId"

internal class DeviceLinks : ViewModel() {
    var book by mutableStateOf(LinkBook())
        private set

    fun clearHistory() {
        book = book.clearHistory()
    }

    fun update(manager: UsbManager, devices: List<UsbDevice>, denied: UsbDevice? = null) {
        val snapshot = devices.map {
            UsbLink(it.attachmentKey, SdrDevices.displayName(it), SdrDevices.isFlipper(it),
                if (manager.hasPermission(it)) Access.GRANTED else Access.NEEDED)
        }
        book = book.scan(snapshot, System.currentTimeMillis(), denied?.attachmentKey)
    }

    fun updateBluetooth(active: Boolean, ready: Boolean) {
        book = book.bluetooth(when {
            ready -> BleLink.CONNECTED
            active -> BleLink.CONNECTING
            else -> BleLink.OFF
        }, System.currentTimeMillis())
    }
}
