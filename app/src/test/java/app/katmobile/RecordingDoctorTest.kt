package app.katmobile

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordingDoctorTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun file(ext: String="cs8", data: ByteArray=byteArrayOf(1,2,3,4)): File =
        tmp.newFile("unit_433920000Hz_2000000sps_rx433920000Hz.$ext").apply { writeBytes(data) }

    @Test fun shortAndPartial() {
        val f=file(data=byteArrayOf())
        assertEquals("Error", inspectIq(f,true).result)
        f.writeBytes(byteArrayOf(1,2,3))
        val result=inspectIq(f,false)
        assertEquals("Error",result.result)
        assertTrue(result.summary().contains("1 trailing"))
        assertEquals(3L,f.length())
    }

    @Test fun knownFormats() {
        for (ext in listOf("cs8","c8","cu8","c16","cs16","cf32")) {
            val data=ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            when (ext) {
                "cs8","c8" -> data.put(127).put(-128).put(0).put(1)
                "cu8" -> data.put(0).put(-1).put(127).put(-128)
                "c16","cs16" -> data.putShort(32767).putShort(-32768).putShort(0).putShort(1)
                else -> data.putFloat(1f).putFloat(-1f).putFloat(0f).putFloat(.1f)
            }
            val f=file(ext,data.array().copyOf(data.position()))
            val report=inspectIq(f,true)
            assertEquals(ext,"Warning",report.result)
            assertTrue(report.summary().contains("50.0000%"))
            assertEquals(2,report.profile.size)
        }
    }

    @Test fun invalidFloat() {
        val f=file("cf32",ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(Float.NaN).putFloat(0f).array())
        assertEquals("Error",inspectIq(f,true).result)
    }

    @Test fun quickAndDeepCoverage() {
        val f=file(data=ByteArray(1000000){ (it%16).toByte() })
        val quick=inspectIq(f,false)
        assertTrue(quick.summary().contains("131072 / 500000"))
        val full=inspectIq(f,true)
        assertTrue(full.summary().contains("500000 / 500000"))
        assertEquals(32,full.profile.size)
        assertEquals("Unknown",full.receiver["Receiver"])
        assertThrows(InterruptedException::class.java) { inspectIq(f,true){ if(it>.25f) throw InterruptedException() } }
    }

    @Test fun metadataAndPrivacy() {
        val f=file()
        val side=File(f.path+".json")
        side.writeText("""{"sample_rate":1234567,"modulation":"AUTO","recording_receiver":"HackRF","initial_lna":24,"secret":"private","location":"private"}""")
        val r=inspectIq(f,true)
        assertEquals("Warning",r.result)
        assertFalse(r.summary().contains("Duration"))
        assertEquals("AUTO",r.receiver["RX mode"])
        assertEquals("24",r.receiver["Initial LNA (dB)"])
        assertFalse(r.receiver.toString().contains("private"))
        val item=ResearchCase(r,f)
        val preview=item.description(ResearchDraft(versions=false,radio=false,diagnostics=false))
        assertFalse(preview.contains("HackRF"))
        assertFalse(preview.contains("diagnostics.json"))
        assertFalse(preview.contains("recordings/"))
        side.writeText("{")
        assertEquals("Warning", inspectIq(f,false).result)
        side.writeText("""{"sample_rate":2000000,"iq_format":"CS8"}""")
        assertEquals("Healthy", inspectIq(f,false).result)
    }

    @Test fun eightBitMeansMatchReference() {
        val data = kotlin.random.Random(33).nextBytes(812000)
        for (ext in listOf("cs8","cu8")) {
            val r=inspectIq(file(ext,data),true)
            fun value(i:Int) = if (ext=="cs8") data[i]/128.0 else ((data[i].toInt() and 255)-127.5)/128.0
            fun mean(i:Int) = decimal((i until data.size step 2).sumOf { value(it) } / (data.size/2))
            assertEquals(mean(0)+" / "+mean(1),r.checks.first { it.label.startsWith("DC") }.value)
        }
    }

    @Test fun silentStream() {
        assertTrue(inspectIq(file(data=ByteArray(200)),false).summary().contains("Constant samples"))
    }
}
