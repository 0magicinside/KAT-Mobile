package app.katmobile

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.time.*
import java.util.zip.*

class GroupExportTest {
    @Test fun streamsBeyondRecentLimits(){
        val rows=(1..2001).map{LibraryRow(it.toString(),"Unknown",10000L+it,433920000L,1,2)}
        val sample=Capture(time=1234L,protocol="Unknown",repeats=2,serial="private",metadata="private",
            decode="private",location=CaptureLocation(1.0,2.0),pulses=List(110){Pulse(it%2==0,500)})
        val output=ByteArrayOutputStream()
        val result=writeSignalGroup("Unknown",rows,output,{sample})
        assertEquals(ExportStats(2001,4002,0),result)
        ZipInputStream(output.toByteArray().inputStream()).use{zip->
            assertEquals("captures.json",zip.nextEntry.name)
            val text=zip.readBytes().decodeToString()
            assertFalse(text.contains("private"))
            assertFalse(text.contains("location"))
            val list=JsonParser.parseString(text).asJsonObject.getAsJsonArray("captures")
            assertEquals(2001,list.size())
            assertEquals(110,list[2000].asJsonObject.getAsJsonArray("pulses").size())
            assertEquals("manifest.json",zip.nextEntry.name)
            assertEquals(4002,JsonParser.parseString(zip.readBytes().decodeToString()).asJsonObject["receptions"].asInt)
        }
    }
    @Test fun noPulsesAndMissingRows(){
        val row=LibraryRow("a","Known",0,315000000,1,1)
        assertEquals(1,writeSignalGroup("Known",listOf(row),ByteArrayOutputStream(),{Capture(protocol="Known")}).empty)
        assertThrows(IllegalStateException::class.java){
            writeSignalGroup("Known",listOf(row),ByteArrayOutputStream(),{null})
        }
    }
    @Test fun usesLocalDay(){
        val t=Instant.parse("2025-12-31T23:30:00Z").toEpochMilli()
        assertEquals(LocalDate.of(2026,1,1),groupDay(t,ZoneOffset.ofHours(1)))
        assertEquals(LocalDate.of(2025,12,31),groupDay(t,ZoneOffset.UTC))
    }
}
