package app.katmobile

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class IqFileTest {
    @Test fun splitReadsKeepPairsAndRejectTruncatedInput() {
        for(format in IqFormat.values()) {
            val bytes=ByteArray(format.bytesPerPair*19) { it.toByte() }
            val input=object:ByteArrayInputStream(bytes) {
                override fun read(b:ByteArray, off:Int, len:Int)=super.read(b,off,minOf(3,len))
            }
            val out=ByteArrayOutputStream()
            input.readIqBlocks(format) { buf,n ->
                assertEquals(0,n % format.bytesPerPair)
                out.write(buf,0,n)
            }
            assertArrayEquals(bytes,out.toByteArray())
            assertTrue(runCatching { bytes.copyOf(bytes.size-1).inputStream().readIqBlocks(format){ _,_ -> } }
                .exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun wideFormatSpectraAgreeForTheSameComplexTone() {
        val s16=ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
        val f32=ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)
        for(i in 0 until 1024) {
            val phase=2*Math.PI*100*i/1024
            for(v in listOf(kotlin.math.cos(phase),kotlin.math.sin(phase))) {
                val sample=(12000*v).toInt().toShort()
                s16.putShort(sample);f32.putFloat(sample/32768f)
            }
        }
        val levels=Spectrum.fft(s16.array(),4096,IqFormat.CS16)
        assertEquals(153,levels.indices.maxBy { levels[it] })
        assertEquals(levels,Spectrum.fft(f32.array(),8192,IqFormat.CF32))
    }
}
