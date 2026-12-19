package app.katmobile

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

/** Settings profiles carry HOP's per-frequency gains (#24) and still refuse anything malformed. */
class ProfileRadioTest {
    private val current = RadioSettings()

    @Test fun aProfileWithHopGainsLoads() {
        // Before the fix every profile saved after #24 held "hopGains": [] and none loaded.
        assertEquals(current, mergeRadio(portableRadio(current), current))
        val saved = RadioSettings(hopping = true, hopFrequencies = "433.92,868.35",
            hopGains = listOf(HopGain(433_920_000, RxGain(24, 30, false)), HopGain(868_350_000, RxGain(40, 16, true))))
        val loaded = mergeRadio(portableRadio(saved), current)
        assertEquals(saved.hopGains, loaded.hopGains)
        assertEquals("433.92,868.35", loaded.hopFrequencies)
    }

    @Test fun malformedHopGainsAndListsElsewhereAreRefused() {
        val radio = portableRadio(current)
        fun with(key: String, json: String) = radio.deepCopy().apply { add(key, JsonParser.parseString(json)) }
        val bad = listOf(
            """[{"hz":"433920000","gain":{"lna":24,"vga":30,"amp":false}}]""", // hz as text
            """[{"hz":433920000,"gain":{"lna":24,"vga":30}}]""",               // no amp
            """[{"hz":433920000,"gain":{"lna":24,"vga":30,"amp":false},"x":1}]""", // an extra field
            """[{"hz":433920000,"gain":{"lna":25,"vga":30,"amp":false}}]""",   // not an LNA step
            """[{"hz":433920000,"gain":{"lna":24,"vga":30,"amp":false}},{"hz":433920000,"gain":{"lna":8,"vga":8,"amp":false}}]""", // same frequency twice
            """{"hz":433920000}""", "[1]", "\"[]\"")
        for (json in bad) assertThrows(json, Exception::class.java) { mergeRadio(with("hopGains", json), current) }
        assertThrows(IllegalArgumentException::class.java) { mergeRadio(with("lna", "[24]"), current) }
        assertThrows(IllegalArgumentException::class.java) { mergeRadio(with("txVga", "40"), current) } // local only
    }
}
