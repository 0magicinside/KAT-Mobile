package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class BleRawFileTest {
    private val header="Filetype: Flipper SubGhz RAW File\nVersion: 1\nFrequency: 433920000\nProtocol: RAW\n"
    @Test fun preservesAllRowsAndTheirPolarity() {
        val r=BleFiles.parse(header+"RAW_Data: -1000 41 -72\r\nRAW_Data: 155 -324\n")
        assertEquals(433920000L,r.frequency)
        assertEquals(listOf(Pulse(false,1000),Pulse(true,41),Pulse(false,72),Pulse(true,155),Pulse(false,324)),r.pulses)
    }
    @Test fun repeatedLampTimingRecognizedAndUnknownPreserved(){
        val pairs=(0 until 24).joinToString(" "){if(it%2==0)"320 -960" else "960 -320"}
        val pulseRow="RAW_Data: $pairs 320 -10000"
        val am=header+"Preset: FuriHalSubGhzPresetOok650Async\n"
        assertTrue(BleFiles.parse(am+pulseRow+"\n"+pulseRow).protocol.contains("Princeton"))
        assertEquals("Unknown",BleFiles.parse(am+"RAW_Data: 111 -121").protocol)
    }
    @Test fun rejectsIncompleteAndInvalidFiles(){
        listOf(header,header+"RAW_Data: 10 0",header+"RAW_Data: -2147483648",header.replace("Protocol: RAW","Protocol: Other")+"RAW_Data: 32").forEach{
            assertTrue(runCatching{BleFiles.parse(it)}.isFailure)
        }
    }
}
