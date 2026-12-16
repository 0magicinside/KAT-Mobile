package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class DeviceLinksTest {
    private val radio = UsbLink("a", "HackRF One", false, Access.NEEDED)
    private val flipper = UsbLink("b", "Flipper Zero", true, Access.GRANTED)
    private fun LinkBook.label(flipper: Boolean = false, wireless: Boolean = false) =
        badge(flipper, wireless, false, false, false)

    @Test fun permissionDoesNotRequireASecondAttach() {
        val found = LinkBook().scan(listOf(radio), 1)
        assertEquals(LinkBadge.DETECTED, found.label())
        val denied = found.scan(listOf(radio), 2, radio.key)
        assertEquals(LinkBadge.DENIED, denied.label())
        assertEquals(denied, denied.scan(listOf(radio), 3))
        val ready = denied.scan(listOf(radio.copy(access = Access.GRANTED)), 4)
        assertEquals(LinkBadge.CONNECTED, ready.label())
        assertEquals(3, ready.events.size)
    }

    @Test fun disconnectAndReplugStartWithFreshPermission() {
        val initial = LinkBook()
        assertEquals(LinkBadge.WAITING, initial.label())
        val lost = initial.scan(listOf(radio), 1, radio.key).scan(emptyList(), 2)
        assertEquals(LinkBadge.LOST, lost.label())
        assertEquals(lost, lost.scan(emptyList(), 3))
        val back = lost.scan(listOf(radio.copy(key = "other")), 4)
        assertEquals(LinkBadge.DETECTED, back.label())
        assertTrue(back.events.first().message.contains("reconnected"))
    }

    @Test fun usbFamiliesAreIndependent() {
        val both = LinkBook().scan(listOf(flipper,radio), 1)
        assertEquals(LinkBadge.CONNECTED, both.label(true))
        assertEquals(LinkBadge.DETECTED, both.label())
        val only = both.scan(listOf(flipper), 2)
        assertEquals(LinkBadge.LOST, only.label())
        assertEquals(LinkBadge.CONNECTED, only.label(true))
        assertEquals(LinkBadge.WAITING, only.label(true,true))
    }

    @Test fun multipleAndReplacement() {
        val rtl = UsbLink("z", "RTL-SDR", false, Access.GRANTED)
        val both = LinkBook().scan(listOf(radio,rtl), 1)
        assertEquals(LinkBadge.MULTIPLE, both.label())
        assertEquals(LinkBadge.CONNECTED, both.scan(listOf(rtl),2).label())
    }

    @Test fun bluetoothUpdatesOnlyOnChanges() {
        val linking = LinkBook().bluetooth(BleLink.CONNECTING, 1)
        assertEquals(LinkBadge.CONNECTING, linking.label(true,true))
        val ready = linking.bluetooth(BleLink.CONNECTED, 2)
        assertEquals(LinkBadge.CONNECTED, ready.label(true,true))
        assertEquals(ready, ready.bluetooth(BleLink.CONNECTED, 3))
        assertEquals(LinkBadge.WAITING,ready.bluetooth(BleLink.OFF,4).label(true,true))
    }

    @Test fun liveAndFileModesTakePrecedence() {
        val b = LinkBook()
        assertEquals(LinkBadge.LIVE,b.badge(false,false,true,false,false))
        assertEquals(LinkBadge.FILE,b.badge(false,false,false,true,false))
        assertEquals(LinkBadge.TX,b.badge(false,false,true,false,true))
    }

    @Test fun clearKeepsConnectionsAndRecordsOnlyNewChanges() {
        val before = LinkBook().scan(listOf(radio, flipper), 1, radio.key)
            .bluetooth(BleLink.CONNECTED, 2).scan(listOf(radio), 3)
        val cleared = before.clearHistory()
        assertEquals(before.copy(events = emptyList()), cleared)
        assertEquals(cleared, cleared.scan(listOf(radio), 4).bluetooth(BleLink.CONNECTED, 5))
        assertEquals(6L, cleared.scan(emptyList(), 6).events.single().time)
    }

    @Test fun historyIsBounded() {
        var b = LinkBook()
        for (t in 1L..16L) b = b.scan(if(t % 2L == 1L) listOf(radio) else emptyList(), t)
        assertEquals((16L downTo 9L).toList(), b.events.map { it.time })
    }
}
