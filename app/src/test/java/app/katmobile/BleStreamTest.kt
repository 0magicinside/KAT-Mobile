package app.katmobile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hello mark that says a KAT Pocket Remote streams pulses (0.13+, companion/…/remote.c 'H'). */
class BleStreamTest {
    private fun hello(at10:ByteArray)=ByteArray(110).also{h->
        "KP1H".forEachIndexed{i,c->h[i]=c.code.toByte()}
        h[5]=0xf8.toByte()
        at10.copyInto(h,10)
    }

    @Test fun aRemoteThatStreamsSaysKats() {
        assertTrue(streamsPulses(hello(byteArrayOf('K'.code.toByte(),'A'.code.toByte(),'T'.code.toByte(),'S'.code.toByte(),1,115))))
    }

    @Test fun aRemoteThatTransmitsSaysSoAfterTheMark() {
        fun mark(vararg tail:Int)=byteArrayOf('K'.code.toByte(),'A'.code.toByte(),'T'.code.toByte(),'S'.code.toByte())+tail.map{it.toByte()}
        assertTrue(playsTransmissions(hello(mark(1,115,1))))
        assertFalse(playsTransmissions(hello(mark(1,115,0))))
        // Without the mark, byte 16 is an older Remote's LED timing: never read as transmit.
        assertFalse(playsTransmissions(hello(byteArrayOf(0x2C,0x01,0x84.toByte(),0x03,0,0,1))))
    }

    /** 0.14 takes receive presets ('C'): byte 16, bit 1; 0.13 plays transmissions only. */
    @Test fun aRemoteThatTakesPresetsSaysSo() {
        fun mark(vararg tail:Int)=byteArrayOf('K'.code.toByte(),'A'.code.toByte(),'T'.code.toByte(),'S'.code.toByte())+tail.map{it.toByte()}
        assertTrue(takesPresets(hello(mark(1,115,3))))
        assertTrue(playsTransmissions(hello(mark(1,115,3))))
        assertFalse(takesPresets(hello(mark(1,115,1))))
        assertFalse(takesPresets(hello(byteArrayOf(0x2C,0x01,0x84.toByte(),0x03,0,0,2))))
    }

    /** An older Remote carries its last LED frame there: a HIGH of 50–2300 µs, or nothing yet. */
    @Test fun anOlderRemoteDoesNot() {
        assertFalse(streamsPulses(hello(byteArrayOf(0x2C,0x01,0x84.toByte(),0x03))))
        assertFalse(streamsPulses(hello(ByteArray(6))))
        assertFalse(streamsPulses(hello(byteArrayOf('K'.code.toByte(),'A'.code.toByte(),'T'.code.toByte(),'S'.code.toByte(),0))))
        assertFalse(streamsPulses(ByteArray(12)))
    }
}
