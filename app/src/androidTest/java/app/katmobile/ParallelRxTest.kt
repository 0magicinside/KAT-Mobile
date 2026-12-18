package app.katmobile

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class ParallelRxTest {
    @Test fun arbitraryOffsetsAreIsolatedAcrossBlockBoundaries() {
        val p=ParallelPlan.parse(listOf("433.927","433.471","434.489"))
        val filters=ParallelFir(p)
        val bytes=ByteArray(RX_BLOCK)
        val offset=p.channels[1]-p.center
        repeat(3) { block ->
            for(i in 0 until bytes.size/2) {
                val phase=2*PI*offset*(i+block*bytes.size/2)/8000000
                bytes[2*i]=(80*cos(phase)).roundToInt().toByte()
                bytes[2*i+1]=(80*sin(phase)).roundToInt().toByte()
            }
            assertEquals(0,filters.split(bytes,bytes.size))
            filters.streams.forEachIndexed { lane,iq ->
                fun read(i:Int)=(iq[i].toInt() and 255) or (iq[i+1].toInt() shl 8)
                for(k in (if(block==0) 64 else 0) until iq.size step 4){
                    val level=hypot(read(k).toDouble(),read(k+2).toDouble())
                    if(lane==1) assertTrue(level in 19900.0..21000.0)
                    else assertTrue(level<300)
                }
            }
        }
    }

    @Test fun simultaneousWeatherPacketsReachOnlyTheirOwnLanes(){
        for(n in 2..3){
            val plan=ParallelPlan.parse(listOf("433.92","433.42","434.42").take(n))
            val ids=listOf(82,98,146)
            val hits=mutableSetOf<Int>()
            val data=ByteArray(8_000_000)
            val noise=java.util.Random(41)
            for(i in data.indices) data[i]=(noise.nextInt(5)-2).toByte()
            for(i in 0 until n){
                val level=listOf(32,8,2)[i]
                val freq=plan.channels[i]-plan.center
                val tone=IntArray(640){k->
                    val phi=2*PI*freq*(k/2)/8000000
                    (level*(if(k%2==0)cos(phi) else sin(phi))).roundToInt()
                }
                var pos=480000
                fun segment(us:Int,on:Boolean){
                    val end=pos+us*16
                    if(on)for(j in pos until end)data[j]=(data[j]+tone[j%tone.size]).toByte()
                    pos=end
                }
                repeat(5){
                    (ids[i].toString(2).padStart(8,'0')+"1000000011001000111100110010").forEach{
                        segment(500,true);segment(if(it=='1')2000 else 1000,false)
                    }
                    segment(500,true);segment(4000,false)
                }
            }
            ParallelDecoder(plan,RadioSettings()){ i,c ->
                if(c.protocol.startsWith("Nexus")){
                    assertTrue(c.recognition,c.recognition.contains("sensor ${ids[i]} ·"))
                    hits.add(i)
                }
            }.use { rx ->
                for(i in data.indices step 16384){
                    val chunk=data.copyOfRange(i,min(data.size,i+16384))
                    rx.accept(chunk,chunk.size)
                }
            }
            assertEquals((0 until n).toSet(),hits)
        }
    }
}
