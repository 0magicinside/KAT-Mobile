package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class BugReportTest {
    @Test fun arbitraryLogTextCannotReachTheReport() {
        val logs = listOf("12:01:23 RX stopped: password abc /private/file",
            "Nexus serial 555", "Connected to 192.168.1.2", "TX failed: example@example.com",
            "Export failed: content://secret")
        assertEquals("RX stopped → TX failed → Export failed", reportErrors(logs))
        assertEquals("None recognized", reportErrors(listOf("filename: TX failed: private")))
        assertEquals(5, reportErrors(List(10) { "RX stopped: 123" }).split(" → ").size)
    }

    @Test fun minimalReportKeepsDescriptionAndAppVersion() {
        val minimal = reportText("Проба & +", "")
        assertTrue(minimal.startsWith("Проба & +\n\nKAT Mobile "))
        assertTrue(minimal.contains(BuildConfig.VERSION_NAME))
        assertFalse(minimal.contains("Phone:"))
        assertEquals(minimal + "\nPhone: test", reportText("Проба & +", "Phone: test"))
    }
}
