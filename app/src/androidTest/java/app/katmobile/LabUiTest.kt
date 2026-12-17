package app.katmobile

import android.graphics.BitmapFactory
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.ByteArrayOutputStream
import org.junit.*

class LabUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun fineProtocolMatchesPacketOnly() {
        val hz = 433920000L
        val center = hz - 1000000L
        val bytes = ByteArrayOutputStream()
        val noise = java.util.Random(1901)
        val wave = IntArray(8) { (55 * kotlin.math.cos(it * Math.PI / 4)).toInt() }
        fun segment(us: Int, on: Boolean) {
            repeat(us * 8) { i ->
                bytes.write(noise.nextInt(9) - 4 + if (on) wave[i % 8] else 0)
                bytes.write(noise.nextInt(9) - 4 + if (on) wave[(i + 6) % 8] else 0)
            }
        }
        segment(30000, false)
        repeat(5) {
            "101001011001011010010110".forEach { bit ->
                segment(if (bit == '1') 1170 else 390, true)
                segment(if (bit == '1') 390 else 1170, false)
            }
            segment(390, true)
            segment(11700, false)
        }
        segment(180000, false)
        var iq = bytes.toByteArray()
        fun decode(target: String? = null): FineMatch? {
            val meter = LabMeter(hz, LabGain(24,24), center)
            FineDecoder(hz, center, target).use { decoder ->
                for (start in iq.indices step 262144) {
                    val end = minOf(iq.size, start + 262144)
                    for (i in start..(end - 8192) step 16384) {
                        meter.frame(iq, i)
                        decoder.frame(i / 2L + 2048, meter.sample())
                    }
                    decoder.process(iq.copyOfRange(start, end), end - start, start / 2L)
                    decoder.take()?.let { return it }
                }
            }
            return null
        }
        Assert.assertTrue(decode()?.protocol?.startsWith("Princeton") == true)
        Assert.assertNull(decode("Nexus / TFA TH"))
        Assert.assertNotNull(decode("Princeton / EV1527"))
        bytes.reset()
        segment(30000, false)
        repeat(5) {
            "010100101000000011001000111100110010".forEach { bit ->
                segment(500, true)
                segment(if (bit == '1') 2000 else 1000, false)
            }
            segment(500, true)
            segment(4000, false)
        }
        segment(180000, false)
        iq = bytes.toByteArray()
        Assert.assertEquals("Nexus / TFA TH", decode()?.protocol)
        Assert.assertNull(decode("Princeton / EV1527"))
        iq = ByteArray(262144)
        Assert.assertNull(decode())
    }

    @Test fun exportAndThemes() {
        val context = ui.activity.applicationContext
        check(context.packageName.endsWith(".qa"))
        val look = context.getSharedPreferences("instrument", 0)
        val style = context.getSharedPreferences("kat_visual_style", 0)
        val controls = context.getSharedPreferences("fine_controls",0)
        val before = controls.all
        val original = look.getString("appearance", null)
        val finish = style.getString("finish", null)
        try {
            for ((i, name) in (studioThemes.map { it.name } + listOf("Original","Classic","Nightveil")).withIndex()) {
                controls.edit().clear().commit()
                look.edit().putString("appearance", StateFormat.gson.toJson(Appearance(theme = name))).apply()
                style.edit().putString("finish", Finish.entries[i % Finish.entries.size].name).apply()
                ui.activityRule.scenario.recreate()
                if (ui.onAllNodesWithText("Guide").fetchSemanticsNodes().isEmpty()) ui.onNodeWithText("RF Lab").performClick()
                ui.onNodeWithText("RF Fine Tune").performScrollTo().performClick()
                ui.onNodeWithText("Start Auto Fine Tune").performScrollTo().assertIsEnabled()
                ui.onNodeWithTag("toggle-Use all protocols").performScrollTo().performClick()
                ui.onNodeWithText("Signal: Auto").assertDoesNotExist()
                ui.onNodeWithTag("toggle-Use all protocols").performClick()
                ui.onNodeWithText("Signal: Auto").performScrollTo().performClick()
                ui.onNodeWithText("Burst").performClick()
                ui.onNodeWithText("Signal: Burst").assertExists()
                ui.onNodeWithTag("toggle-Auto gain").performScrollTo().performClick()
                ui.onNodeWithText("Start fixed").performScrollTo().assertIsEnabled()
                ui.onAllNodesWithText("RF Lab").onLast().performClick()
                ui.onNodeWithText("Measure A").performScrollTo().assertIsNotEnabled()
                if (ui.onAllNodesWithText("FIELD GUIDE").fetchSemanticsNodes().isEmpty()) ui.onNodeWithText("Guide").performClick()
                ui.waitUntil(3000) { ui.onAllNodesWithText("FIELD GUIDE").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("Close").performClick()
                ui.waitUntil(3000) { ui.onAllNodesWithText("Measure A").fetchSemanticsNodes().isEmpty() }
            }
        } finally {
            controls.edit().clear().apply {
                before.forEach { (key, v) -> when (v) {
                    is String -> putString(key,v)
                    is Boolean -> putBoolean(key,v)
                    is Int -> putInt(key,v)
                } }
            }.commit()
            look.edit().putString("appearance", original).commit()
            style.edit().putString("finish", finish).commit()
        }
        val row = LabReading(97500000, LabGain(24,32), -21.0, -55.0, listOf(-21.0,-21.1), 38, false)
        val report = LabSession(123, "Reference", "Test", List(3) { List(6) { row } }, false)
        val stream = ByteArrayOutputStream()
        report.png(stream, 0xff000000.toInt(), -1, -1, -1)
        val image = stream.toByteArray()
        Assert.assertEquals(1240, BitmapFactory.decodeByteArray(image,0,image.size).width)
        Assert.assertEquals(19, report.csv().trim().lines().size)
    }
    @Test fun settingsAndHistory() {
        val context = ui.activity.applicationContext
        check(context.packageName.endsWith(".qa"))
        ui.waitUntil(5000) { !Hub.loading.value }
        val old = Hub.settings.value
        val prefs = context.getSharedPreferences("rf_lab",0)
        val original = prefs.getString("sessions",null)
        val row = LabReading(97500000, LabGain(24,28), -18.0, -55.0, listOf(-18.1,-17.9), 32, false)
        val session = LabSession(123, "First", "Second", listOf(listOf(row)), true)
        fun tap(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()
        try {
            prefs.edit().putString("sessions",StateFormat.gson.toJson(listOf(session))).commit()
            ui.onNodeWithText("RF Lab").performClick()
            ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("8000")
            ui.onAllNodes(hasSetTextAction())[0].assertTextContains("")
            ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("abc")
            ui.onAllNodes(hasSetTextAction())[0].assertTextContains("")
            ui.onNodeWithText("Measure A").assertIsNotEnabled()
            ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("97,5")
            ui.onNodeWithText("Measure A").assertIsEnabled()
            ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("97.5")
            ui.onNodeWithText("Measure A").assertIsNotEnabled()
            ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("100.1")
            ui.onNodeWithText("Measure A").assertIsEnabled()
            tap("History (1)")
            tap("Open session")
            tap("Use gains & frequency in RX")
            ui.onNodeWithText("Cancel").performClick()
            Assert.assertEquals(old,Hub.settings.value)
            tap("Use gains & frequency in RX")
            ui.onNodeWithText("Apply").performClick()
            ui.waitUntil(3000) { Hub.settings.value.frequency == row.hz }
            Assert.assertEquals(old.copy(frequency = row.hz, lna = 24, vga = 28, amp = false, hopping = false), Hub.settings.value)
            tap("Delete test")
            ui.onNodeWithText("Cancel").performClick()
            tap("Delete test")
            ui.onNodeWithText("Delete").performClick()
            ui.onNodeWithText("History (0)").assertExists()
        } finally {
            prefs.edit().putString("sessions",original).commit()
            if (Hub.settings.value != old) Hub.configure(old)
            kotlinx.coroutines.runBlocking { Hub.flush() }
        }
    }
    @Test fun reviewSelectionInPortraitAndLandscape() {
        val first = FinePoint(1, 0, 433920000, LabGain(24,24), TuneSample(-20.0,-50.0,42,false),
            true, true, protocol = "Princeton", spread = .1)
        val options = podium(listOf(first, first.copy(time=2, gain=LabGain(40,18,true), spread=.2),
            first.copy(time=3, protocol="Nexus / TFA TH")))
        val original = ui.activity.requestedOrientation
        var chosen: FinePoint? = null
        try {
            ui.runOnUiThread {
                ui.activity.setContent {
                    InstrumentTheme {
                        FineResults(options, null, {}, { chosen = it }, { chosen = it }, {}, { chosen = it })
                    }
                }
            }
            fun tap(text: String) = ui.onNodeWithText(text, substring=true).performScrollTo().performClick()
            tap("SECOND BEST")
            tap("Save profile")
            ui.runOnIdle { Assert.assertEquals(2L, chosen?.time) }
            tap("Nexus / TFA TH")
            ui.onNodeWithText("SECOND BEST", substring=true).assertDoesNotExist()
            tap("Load reading")
            ui.runOnIdle { Assert.assertEquals(3L, chosen?.time) }
            ui.activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            ui.waitUntil(10000) { ui.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
            tap("Princeton / EV1527")
            tap("SECOND BEST")
            tap("Use & start RX")
            ui.runOnIdle { Assert.assertEquals(2L, chosen?.time) }
        } finally {
            ui.activity.requestedOrientation = original
        }
    }

    @Test fun profileAndSessionRoundTrip() {
        val app = ui.activity.applicationContext
        check(app.packageName.endsWith(".qa"))
        val isolated = object : android.content.ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) =
                app.getSharedPreferences("rf_review_fixture_" + name, mode)
        }
        val settings = tunedSettings(Hub.settings.value, 433920000, LabGain(40,18,true))
        val prefs = isolated.getSharedPreferences("settings_profiles_v1",0)
        try {
            prefs.edit().clear().putString("bad", "broken").commit()
            val selection = FineSelection(protocol = "Princeton / EV1527")
            saveTunedProfile(isolated, "Review", settings, Appearance(), selection)
            Assert.assertEquals(FinePreset("Review", settings, selection), fineProfiles(isolated).single())
            val first = FinePoint(1, 0, 433920000, LabGain(24,24), TuneSample(-20.0,-50.0,42,false),
                true, true, protocol = "Princeton", spread = .1)
            val history = FineHistory(isolated)
            history.clear()
            val pair = podium(listOf(first, first.copy(time=2, gain=LabGain(40,18,true), spread=.2)))
            pair.forEach(history::add)
            Assert.assertEquals(pair, podium(FineHistory(isolated).points))
        } finally {
            prefs.edit().clear().commit()
            FineHistory(isolated).clear()
        }
    }

    @Test fun fineHistoryClearIsIsolated() {
        val app = ui.activity.applicationContext
        check(app.packageName.endsWith(".qa"))
        val isolated = object : android.content.ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) =
                app.getSharedPreferences("rf_lab_test_only", mode)
        }
        val history = FineHistory(isolated)
        history.add(FinePoint(2000, 1000, 97500000, LabGain(16,24), TuneSample(-21.0,-55.0,30,false),false,true, recommended = true, resultType = "SESSION BEST"))
        Assert.assertTrue(FineHistory(isolated).points.isNotEmpty())
        val result = history.points.first()
        history.add(result.copy(recommended = false, protocol = "Princeton"))
        history.add(result.copy(marked = true, protocol = "Nexus / TFA TH"))
        history.add(result.copy(session = 999L))
        history.deleteSession(1000L)
        Assert.assertEquals(listOf(999L), FineHistory(isolated).points.map { it.session })
        history.clear()
        Assert.assertTrue(FineHistory(isolated).points.isEmpty())
    }
}
