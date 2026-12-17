package app.katmobile

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class IqDensityTest {
    @Test fun countFrequencyAndHoldHighestLevel() {
        val d = IqDensity(0,100)
        repeat(3) { d.add(List(256) { -80f }) }
        d.add(List(256) { if(it==12) -20f else -80f })
        assertEquals(4,d.frames)
        assertEquals(3,d.hits[86*256+12])
        assertEquals(1,d.hits[26*256+12])
        assertEquals(26,d.peak[12])
        assertEquals(86,d.peak[13])
        assertEquals(1024,d.hits.sum())
    }

    @Test fun boundedWindowsAndResetAcrossFormats() = runBlocking {
        val file = File.createTempFile("density",".raw")
        try {
            for (format in IqFormat.entries) {
                file.writeBytes(ByteArray(160000 * format.bytesPerPair))
                val preview = IqPreview(file,format,16000)
                val end = preview.density(160000,1,0)
                assertEquals(144000L,end.first)
                assertEquals(159999L,end.last)
                assertTrue(end.frames in 1..64)
                assertEquals(64,preview.density(160000,10,0).frames)
                assertEquals(1,preview.density(80001,4,80001).frames)
                assertEquals(0L,preview.density(0,1,80001).first)
                file.writeBytes(ByteArray(format.bytesPerPair))
                assertEquals(1,IqPreview(file,format,16000).density(1,4,0).frames)
            }
        } finally { file.delete() }
    }
}
