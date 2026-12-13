package app.katmobile

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class VaultStreamTest {
    private val key=PinEnvelope.random(32)
    private fun transform(bytes:ByteArray, encrypt:Boolean, id:String="file",secret:ByteArray=key):ByteArray {
        val out=ByteArrayOutputStream()
        VaultStream.transform(bytes.inputStream(),out,secret,id,if(encrypt)bytes.size.toLong() else null)
        return out.toByteArray()
    }
    @Test fun roundTripAndAuthentication(){
        for(size in listOf(0,1,262144,524299)){
            val plain=PinEnvelope.random(size)
            val locked=transform(plain,true)
            assertArrayEquals(plain,transform(locked,false))
            assertFalse(locked.contentEquals(transform(plain,true)))
            assertTrue(runCatching{transform(locked,false,"other")}.isFailure)
            assertTrue(runCatching{transform(locked,false,secret=PinEnvelope.random(32))}.isFailure)
            assertTrue(runCatching{transform(locked.copyOf(locked.size-1),false)}.isFailure)
            assertTrue(runCatching{transform(locked+1.toByte(),false)}.isFailure)
            locked[locked.lastIndex]=(locked.last().toInt() xor 1).toByte()
            assertTrue(runCatching{transform(locked,false)}.isFailure)
        }
    }
    @Test fun noDataWipe(){
        assertEquals(listOf(0,0,30,30,300,300,1800,1800),listOf(1,2,3,4,5,9,10,20).map(PinEnvelope::delaySeconds))
        assertEquals(32,PinEnvelope.recoveryCode().replace("-","").length)
    }
}
