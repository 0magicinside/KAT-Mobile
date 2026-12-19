package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class FlipperReportTest {
    @Test fun namesHandleOptionalTimeAndUnsafeCharacters() {
        assertEquals("Moj_LED-USB-0001.sub",ExportNaming("Moj/LED",false).name("USB",0,"0001",".sub"))
        assertEquals("KAT-Bluetooth-0002.json",ExportNaming(" ",false).name("Bluetooth",0,"0002",".json"))
        assertTrue(Regex("LED-USB-[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{2}-[0-9]{2}-[0-9]{2}-0003[.]sub").matches(ExportNaming("LED",true).name("USB",0,"0003",".sub")))
    }
    private fun pulses(code:Int)=buildList {
        for(bit in 23 downTo 0) {
            val set=(code shr bit) and 1 != 0
            add(Pulse(true,if(set) 900 else 300))
            add(Pulse(false,if(set) 300 else 900))
        }
        add(Pulse(true,300))
        add(Pulse(false,9300))
    }
    @Test fun referenceFrameSurvivesUsbNoiseAndRepeats() {
        val f=pulses(0x731503)
        val burst=listOf(Pulse(false,32))+f+f+Pulse(true,24)
        assertEquals(f.map{it.duration_us},Capture(protocol="Princeton",pulses=burst).measuredReferenceLampFrame())
    }
    @Test fun unrelatedFramesOnlyProduceSummary() {
        assertNull(Capture(protocol="Princeton",pulses=pulses(0x715503)).measuredReferenceLampFrame())
        assertNull(Capture(protocol="Unknown",pulses=pulses(0x731503)).measuredReferenceLampFrame())
    }
}
