package app.katmobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class EdgePreview(val before:Int,val bins:List<Int>,val threshold:Int,val peak:Int,val ledUs:List<Int>? = null,val ledEndOffsetMs:Int=0) {
    companion object {
        internal fun ledDurations(reply:ByteArray):List<Int> {
            require(reply.size==110 && (reply[3]=='B'.code.toByte() || reply[3]=='K'.code.toByte()) && reply[4]==0.toByte()){"Incomplete LED snapshot"}
            val data=ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN)
            return List(50){i->data.getShort(10+2*i).toInt() and 65535}.also{values->
                require(values.all{it in 1..30000}){"Invalid LED pulse timing"}
            }
        }
        internal fun read(report:ByteArray,threshold:Int,now:Long):Capture? {
            if(report.size!=110 || report[3]!='W'.code.toByte()) return null
            val length=report[6].toInt() and 255
            val before=report[7].toInt() and 255
            if(before>16 || length !in before+1..before+48) return null
            val buffer=ByteBuffer.wrap(report).order(ByteOrder.LITTLE_ENDIAN)
            val hz=buffer.getInt(9).toLong() and 0xffffffffL
            val age=buffer.getInt(13).toLong() and 0xffffffffL
            val peak=report[8].toInt()
            val trace=EdgePreview(before,List(length){ report[it+17].toInt() and 255 },threshold,peak)
            return Capture(time=now-age,frequency=hz,source="Pocket BLE live",protocol="Unknown",
                recentPeakDbm=peak,edgePreview=trace,recognition="Peak-triggered transition preview")
        }
    }
}

/** Recognize a measured Princeton-family PWM frame by timing, independently of transmitter address. */
internal fun Capture.identifyPrincetonPreview():Capture {
    if(source!="Pocket BLE live" || protocol!="Unknown") return this
    val us=edgePreview?.ledUs ?: return this
    if(us.size!=50 || us[48] !in 70..2000 || us[49] !in 3000..30000) return this
    var longHighCount=0
    var shortest=Int.MAX_VALUE
    var longest=0
    for(i in 0 until 48 step 2){
        val high=us[i]
        val low=us[i+1]
        if(high !in 50..2300 || low !in 20..2400) return this
        val period=high+low
        if(period !in 370..3200) return this
        shortest=minOf(shortest,period)
        longest=maxOf(longest,period)
        val bit=when(high*100/period){
            in 10..40 -> 0
            in 60..90 -> 1
            else -> return this
        }
        longHighCount+=bit
    }
    if(longest*10>shortest*17 || longHighCount !in 1..23) return this
    return copy(protocol="Princeton",recognition="Princeton-family PWM timing · 24 measured pulse pairs")
}

internal fun Capture.pairedLampPreview():List<Pulse>? {
    val times=edgePreview?.ledUs ?: return null
    if(source!="Pocket BLE live") return null
    return confirmedLampPulses(times)
}

/** The same personal LED reference frame for measured USB and Bluetooth receptions. */
internal fun Capture.confirmedLampPulses(times:List<Int>):List<Pulse>? {
    if(modulation!="AM" || frequency !in 433919001L..433920999L ||
        !protocol.startsWith("Princeton") || times.size!=50 || times.any { it !in 1..30000 } ||
        times[49]<3000) return null
    val matches=(0 until 24).all { bit ->
        val highLonger=times[2*bit]>times[2*bit+1]
        highLonger==((0x731503 ushr (23-bit)) and 1==1)
    }
    return if(matches) times.mapIndexed { i,t -> Pulse(i%2==0,t) } else null
}

@Composable internal fun SavedEdgePreview(preview:EdgePreview) {
    // Older stored previews predate ledUs and Gson can leave the field null.
    val led=preview.ledUs.orEmpty()
    if(led.isNotEmpty()){
        Text("Measured LED frame · ${led.size} pulses",fontFamily=MeterFont,color=Cyan)
        val startUs=preview.ledEndOffsetMs*1000L-led.sumOf{it.toLong()}
        Text("Frame start ≈ ${startUs/1000} ms relative to trigger",fontSize=12.sp,color=Dim)
        val pulses=led.mapIndexed{i,us->Pulse(i%2==0,us)}
        PulsePlot(Capture(pulses=pulses),Modifier.fillMaxWidth().height(96.dp))
        led.chunked(2).forEachIndexed { i,pair ->
            Text("%02d  HIGH %5d µs     %02d  LOW %5d µs".format(i*2+1,pair[0],i*2+2,pair[1]),fontSize=12.sp,fontFamily=MeterFont)
        }
        Spacer(Modifier.height(8.dp))
    }
    val ink=Green
    val marker=Cyan
    Text("Transition activity · 8 ms per column",fontFamily=MeterFont,color=ink,fontSize=13.sp)
    Canvas(Modifier.fillMaxWidth().height(105.dp)) {
        val dx=size.width/preview.bins.size
        val max=preview.bins.maxOrNull()?.coerceAtLeast(1)?:1
        preview.bins.forEachIndexed { i,v ->
            val x=dx*(i+.5f)
            drawLine(ink,Offset(x,size.height),Offset(x,size.height*(1f-v.toFloat()/max)),dx*.8f)
        }
        val trigger=dx*preview.before
        drawLine(marker,Offset(trigger,0f),Offset(trigger,size.height),2.dp.toPx())
    }
    Text("Before trigger: ${8*preview.before} ms · From trigger bin: ${8*(preview.bins.size-preview.before)} ms",color=Dim,fontSize=12.sp)
    Text("Peak ${preview.peak} dBm · Threshold ${preview.threshold} dBm",color=Dim,fontSize=12.sp)
}
