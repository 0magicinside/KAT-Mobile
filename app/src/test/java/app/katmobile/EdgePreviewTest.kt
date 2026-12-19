package app.katmobile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class EdgePreviewTest {
    @Test fun ledDurationsSurviveSavingAndReopeningViewOnly(){
        val report=ByteBuffer.allocate(110).order(ByteOrder.LITTLE_ENDIAN)
        report.put(3,'B'.code.toByte())
        val values=List(50){if(it==49) 7501 else 170+it}
        values.forEachIndexed{i,t->report.putShort(10+2*i,t.toShort())}
        val preview=EdgePreview(16,List(64){0},-65,-48,EdgePreview.ledDurations(report.array()),8)
        val c=Capture(edgePreview=preview)
        val reopened=StateFormat.decode(StateFormat.gson.toJson(Saved(captures=listOf(c)))).captures.single()
        assertEquals(values,reopened.edgePreview!!.ledUs)
        assertTrue(reopened.pulses.isEmpty())
    }
    @Test fun princetonPreviewAcceptsDifferentAddressesAndRejectsBalancedPulses(){
        for((word,unit) in listOf(0x731503 to 130,0x555403 to 480)){
            val times=buildList {
                for(bit in 23 downTo 0){
                    val one=(word shr bit) and 1==1
                    add(if(one) unit*3 else unit)
                    add(if(one) unit else unit*3)
                }
                add(unit)
                add(unit*31)
            }
            val preview=EdgePreview(0,listOf(2),-65,-50,times)
            val capture=Capture(source="Pocket BLE live",protocol="Unknown",edgePreview=preview)
            val named=capture.identifyPrincetonPreview()
            assertEquals("Princeton",named.protocol)
            if(word==0x731503){
                assertEquals(times,named.pairedLampPreview()!!.map{it.duration_us})
                val otherButton=times.toMutableList().apply{val h=get(46);set(46,get(47));set(47,h)}
                assertNull(named.copy(edgePreview=preview.copy(ledUs=otherButton)).pairedLampPreview())
            } else assertNull(named.pairedLampPreview())
            val invalid=capture.copy(edgePreview=preview.copy(ledUs=times.toMutableList().apply{set(0,get(1))}))
            assertEquals("Unknown",invalid.identifyPrincetonPreview().protocol)
        }
    }
    @Test fun readsPreviewWithPrehistoryAndNoRawPayload() {
        val b=ByteBuffer.allocate(110).order(ByteOrder.LITTLE_ENDIAN)
        b.put(3,'W'.code.toByte());b.put(6,64);b.put(7,16);b.put(8,-54)
        b.putInt(9,433920000);b.putInt(13,405);b.put(33,23)
        val c=requireNotNull(EdgePreview.read(b.array(),-65,1000))
        assertEquals(595L,c.time);assertEquals(433920000L,c.frequency)
        assertTrue(c.pulses.isEmpty());assertEquals(23,c.edgePreview!!.bins[16])
        assertEquals(c.edgePreview,StateFormat.decode(StateFormat.gson.toJson(Saved(captures=listOf(c)))).captures.single().edgePreview)
        b.put(6,0);assertNull(EdgePreview.read(b.array(),-65,1000))
        b.put(6,90);assertNull(EdgePreview.read(b.array(),-65,1000))
    }
}
