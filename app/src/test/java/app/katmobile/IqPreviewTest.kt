package app.katmobile

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class IqPreviewTest {
    @Test fun zoomAtBothEdges() {
        assertEquals(0L..100L,iqViewport(0,400,4))
        assertEquals(300L..400L,iqViewport(400,400,4))
        assertEquals(150L..250L,iqViewport(200,400,4))
        assertEquals(0L..1L,iqViewport(1,1,16))
    }

    @Test fun timeUsesSampleRateAndLongPositions() {
        assertEquals("01:01.500",iqTime(123000000,2000000))
        assertEquals("60:00.000",iqTime(72000000000L,20000000))
    }

    @Test fun shortFilesAndAllWidths() = runBlocking {
        val f = File.createTempFile("preview",".raw")
        try {
            for (fmt in IqFormat.entries) {
                f.writeBytes(ByteArray(fmt.bytesPerPair * 8))
                val preview = IqPreview(f,fmt,250000)
                assertEquals(8L,preview.total)
                val frame = preview.frame(8,16)
                assertEquals(256,frame.trace.size)
                assertTrue(frame.trace.all { it.isFinite() })
                assertTrue(frame.cursor in frame.rows.indices)
            }
        } finally { f.delete() }
    }

    @Test fun rejectsBrokenPairs() {
        val f = File.createTempFile("preview",".cs8")
        try {
            assertTrue(runCatching { IqPreview(f,IqFormat.CS8,250000) }.isFailure)
            f.writeBytes(ByteArray(3))
            assertTrue(runCatching { IqPreview(f,IqFormat.CS8,250000) }.isFailure)
        } finally { f.delete() }
    }

    @Test fun seekReadsTheSelectedRegion() = runBlocking {
        val f = File.createTempFile("preview",".cs8")
        try {
            f.writeBytes(ByteArray(8192) { if(it<4096) 0 else 60 })
            val p=IqPreview(f,IqFormat.CS8,250000)
            val first=p.frame(0,1)
            assertTrue(p.frame(p.total,1).trace.max() > first.trace.max())
            assertEquals(first,p.frame(0,1))
        } finally { f.delete() }
    }
}
