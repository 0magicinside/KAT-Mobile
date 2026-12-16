package app.katmobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

@Composable private fun RxCondition.ink() = when(this) {
    RxCondition.STALL, RxCondition.LOST -> MaterialTheme.colorScheme.error
    RxCondition.LOW, RxCondition.DROP -> if(Panel == Color.White) Color(0xff985200) else Color(0xffffae55)
    RxCondition.FLOW -> Green
    RxCondition.LINK -> Cyan
    else -> Dim
}

private fun RxPoint.fraction(port: RxPort): Float = when {
    port.continuous -> (ratio?.toFloat() ?: 0f).coerceIn(0f,1f)
    port == RxPort.BLE -> dbm?.let { ((it+105)/65f).coerceIn(0f,1f) } ?: 0f
    else -> (speed/65536f).coerceIn(0f,1f)
}

@Composable private fun InfoField(name: String, value: String, color: Color) {
    Column {
        Text(name, color=Dim,fontFamily=MeterFont,fontSize=11.sp)
        Text(value,color=color,fontFamily=MeterFont,fontWeight=FontWeight.SemiBold,fontSize=15.sp)
    }
}

internal fun flowRate(speed:Long) = String.format(Locale.US,"%.3f MB/s",speed/1e6)
private fun received(bytes:Long) = if(bytes<1000000000L) String.format(Locale.US,"%.1f MB",bytes/1e6)
    else String.format(Locale.US,"%.3f GB",bytes/1e9)

@Composable internal fun HealthPanel(session: RxSession) {
    val latest = session.last ?: return
    val port = session.port
    var cursor by remember(session.start) { mutableStateOf<Long?>(null) }
    val chosen = session.points.find { it.time == cursor }
    val point = chosen ?: latest
    val ink = point.condition.ink()
    val bars = session.points.map { it.condition.ink() }
    val dim = Dim
    val latestSession by rememberUpdatedState(session)
    Column(Modifier.fillMaxWidth().background(Bg, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(port.title, color=Cyan, fontSize=13.sp,fontFamily=MeterFont)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(point.condition.title,Modifier.weight(1f),color=ink,fontWeight=FontWeight.Bold,fontSize=18.sp)
            Text(rxClock(point.time-session.start),color=Dim,fontFamily=MeterFont,fontSize=13.sp)
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            if(port.continuous && session.ended && chosen==null) {
                InfoField("MEAN FLOW",flowRate(session.meanSpeed),Cyan)
                InfoField("RECEIVED",received(point.bytes),Cyan)
            } else if(port.continuous) {
                InfoField("USB FLOW", flowRate(point.speed),ink)
                val ratio=point.ratio
                InfoField("OF TARGET",if(ratio!=null && point.condition!=RxCondition.STARTING)
                    String.format(Locale.US,"%.1f%%",ratio*100) else "—",ink)
            } else if(port==RxPort.BLE) {
                InfoField("BT LINK",point.dbm?.let { "$it dBm" } ?: "—",ink)
                InfoField("REPORTED GAPS",point.dropped.toString(),ink)
            } else {
                InfoField("USB TRAFFIC","${point.speed} B/s",ink)
            }
        }
        if (port.continuous && (!session.ended || chosen!=null)) {
            Text("Received  ·  ${received(point.bytes)}",color=Dim,fontSize=12.sp,fontFamily=MeterFont)
        }
        Canvas(Modifier.fillMaxWidth().height(62.dp).pointerInput(session.start) {
            detectTapGestures { pos ->
                cursor = latestSession.inspect(cursor, pos.x/size.width)
            }
        }) {
            val step=size.width/60f
            val w=step*.74f
            for (i in 0..59) drawRoundRect(dim.copy(.16f),Offset(i*step,0f), Size(w,size.height),CornerRadius(w/2))
            session.points.forEachIndexed { index, p ->
                val i=59-((latest.time-p.time)/1000).toInt().coerceIn(0,59)
                val h=(size.height*p.fraction(port)).coerceAtLeast(5.dp.toPx())
                drawRoundRect(bars[index],Offset(i*step,size.height-h),Size(w,h),CornerRadius(w/2))
                if (p.time==chosen?.time) drawRect(dim,Offset(i*step,0f),Size(w,3.dp.toPx()))
            }
        }
        Text(if(chosen==null) "Last 60 s  ·  Tap a bar to inspect" else
            "${(latest.time-point.time)/1000}s ago  ·  Tap again to return",fontSize=11.sp,color=Dim)
        if(port.continuous) {
            Text("Target ${flowRate(point.expected)}  ·  ${session.stalls} stalls",
                fontSize=12.sp,color=Dim)
            if(point.condition==RxCondition.STALL) Text("No USB update for ${(point.age ?: 0)/1000} s. Check the cable and power.", color=ink,fontSize=13.sp)
            if(point.condition==RxCondition.LOW) Text("Throughput is below 85% of the target. This does not measure lost samples.",fontSize=12.sp,color=Dim)
        } else Text(if(port==RxPort.BLE) "Bluetooth strength only. No reading is shown as —." else
            "USB activity can be quiet between events.",color=Dim,fontSize=12.sp)
    }
}
