package app.katmobile

import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class IqNotesTest {
    @Test fun boundariesAndRebasing() {
        val r = IqSampleRange(100,150)
        assertNull(IqNote(99,100,"left").clipped(r))
        assertNull(IqNote(150,151,"right").clipped(r))
        assertEquals(IqNote(24,25,"point"), IqNote(124,125,"point").clipped(r))
        assertEquals(IqNote(0,50,"range"), IqNote(20,300,"range").clipped(r))
    }

    @Test fun invalidAndOversizedInput() {
        val data = JsonParser.parseString("""[{},null,{"core:sample_start":-1},{"core:sample_start":12},
            {"core:sample_start":2,"core:sample_count":-1},
            {"core:sample_start":8,"core:sample_count":9223372036854775807}]""")
        assertEquals(listOf(IqNote(8,10,"Annotation")),parseNotes(data,10))
        assertEquals(NOTE_LIMIT,parseNotes(List(200) { IqNote(1,2,"ok") }.toAnnotations(),10).size)
    }

    @Test fun optInZipRoundTripAndMetadataPreservation() {
        val dir = Files.createTempDirectory("iq-annotation").toFile()
        try {
            val file = File(dir,"test_433920000Hz_2000000sps_1234567890.cs8")
            file.writeBytes(ByteArray(2048) { it.toByte() })
            File(file.path+".json").writeText("""{"start_ms":1234567890,"other":7}""")
            val notes = listOf(IqNote(0,1,"Start"),IqNote(3,1024,"Test","Čć ✨","Review"))
            file.saveNotes(notes)
            assertEquals(7,file.iqMetadata()["other"].asInt)
            for (include in listOf(false,true)) {
                val zip = ByteArrayOutputStream()
                exportSigmf(file,zip,RadioSettings(),include)
                val restored = importSigmf(zip.toByteArray().inputStream(),dir,1048576) {}
                assertEquals(if(include) notes else emptyList(),parseNotes(restored.iqMetadata()["annotations"],1024))
                assertArrayEquals(file.readBytes(),restored.readBytes())
            }
            file.saveNotes(emptyList())
            assertFalse(file.iqMetadata().has("annotations"))
        } finally { dir.deleteRecursively() }
    }
}
