package app.katmobile

import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.Locale

internal enum class RxPort(val title: String, val continuous: Boolean = false) {
    HACKRF("HackRF · USB", true), RTL("RTL-SDR · USB", true),
    SERIAL("Flipper Zero · USB"), BLE("Flipper Zero · Bluetooth")
}
internal enum class RxCondition(val title: String) {
    STARTING("Starting"), FLOW("Flowing"), LOW("Below target"), STALL("No update"),
    LINK("Connected"), DROP("Packet gap"), PAUSE("Paused"), STOP("Stopped"), LOST("Interrupted")
}
internal data class RxPoint(val time: Long, val condition: RxCondition, val speed: Long,
    val expected: Long, val age: Long?, val dbm: Int?, val dropped: Long, val bytes: Long) {
    val ratio get() = if (expected > 0) speed.toDouble()/expected else null
}
internal fun rxClock(ms: Long): String {
    val sec = ms.coerceAtLeast(0)/1000
    return String.format(Locale.US,"%02d:%02d:%02d",sec/3600,sec/60%60,sec%60)
}
internal data class RxSession(
    val port: RxPort, val start: Long, val points: List<RxPoint> = emptyList(),
    val events: List<LinkEvent> = emptyList(), val stalls: Int = 0,
    val previousBytes: Long = 0, val previousTime: Long = start
) {
    val last get() = points.lastOrNull()
    val ended get() = last?.condition == RxCondition.STOP || last?.condition == RxCondition.LOST
    val duration get() = (last?.time ?: start)-start

    val meanSpeed get() = if (previousTime>start) previousBytes*1000/(previousTime-start) else 0L

    fun inspect(current: Long?, fraction: Float): Long? {
        if (current != null && points.any { it.time == current }) return null
        val end = last?.time ?: return null
        val secondsAgo = 59 - (fraction*60).toInt().coerceIn(0,59)
        return points.lastOrNull { (end-it.time)/1000 == secondsAgo.toLong() }?.time?.takeUnless { it == end }
    }

    private fun append(p: RxPoint, wall: Long, event: String?): RxSession {
        val recent = (points.filter { p.time-it.time < 60000 } + p).takeLast(60)
        val log = if (event == null) events else (listOf(LinkEvent(wall,event))+events).take(8)
        return copy(points=recent,events=log)
    }

    fun sample(s: RadioStatus, now: Long, wall: Long, dbm: Int? = null): RxSession {
        if (ended) return this
        val expected = if(port.continuous) s.activeSampleRate * 2L else 0L
        val stamp = if(port.continuous) s.rxUpdateMs else now
        val age = if(port.continuous) (now-stamp.coerceAtLeast(start)).coerceAtLeast(0) else null
        val dt = stamp-previousTime
        val speed = when {
            !port.continuous -> if (port == RxPort.SERIAL) s.bytesPerSecond else 0L
            dt <= 0 -> 0L
            else -> (s.bytes-previousBytes).coerceAtLeast(0)*1000/dt
        }
        val before = last?.condition
        val state = when {
            s.transmitting -> RxCondition.PAUSE
            !port.continuous -> if(s.gaps > (last?.dropped ?: 0L)) RxCondition.DROP else RxCondition.LINK
            age != null && age >= 3000 -> RxCondition.STALL
            stamp <= 0L || now-start < 1000 -> RxCondition.STARTING
            speed < expected * .85 -> RxCondition.LOW
            else -> RxCondition.FLOW
        }
        val newStall = state == RxCondition.STALL && before != state
        val msg = when {
            last == null -> "RX started · ${port.title}"
            newStall -> "No USB update for 3 s"
            before == RxCondition.STALL && state in listOf(RxCondition.FLOW,RxCondition.LOW) -> "USB updates resumed"
            state == RxCondition.DROP && before != state -> "Bluetooth packet gap"
            else -> null
        }
        val point = RxPoint(now,state,speed,expected,age,if(port==RxPort.BLE) dbm else null,s.gaps,s.bytes)
        return append(point,wall,msg).copy(stalls=stalls+if(newStall) 1 else 0,
            previousBytes=s.bytes,previousTime=stamp.coerceAtLeast(start))
    }

    fun finish(now: Long, wall: Long, interrupted: Boolean): RxSession {
        if (ended) return this
        val state = if (interrupted) RxCondition.LOST else RxCondition.STOP
        val point = RxPoint(now,state,0,last?.expected ?: 0,null,null,last?.dropped ?: 0,previousBytes)
        return append(point,wall,"RX ${state.title.lowercase()} · ${rxClock(now-start)}")
    }
}

// Only read the existing status flow. No device commands, automatic restart or idle timer.
internal object RxHealth {
    private val current = MutableStateFlow<RxSession?>(null)
    val state = current.asStateFlow()
    private var job: Job? = null

    private fun source(s: RadioStatus): Pair<RxPort,Long>? {
        if (!s.running) return null
        val port = when(s.radioKind) {
            RadioKind.HACKRF -> RxPort.HACKRF
            RadioKind.RTLSDR -> RxPort.RTL
            RadioKind.FLIPPER -> if(PocketBle.active.value) RxPort.BLE else RxPort.SERIAL
            null -> return null
        }
        if(port != RxPort.BLE && s.usbRxStartedMs == 0L) return null
        return port to s.usbRxStartedMs
    }

    @Synchronized fun watch(scope: CoroutineScope) {
        if(job?.isActive == true) return
        job = scope.launch {
            Hub.status.map(::source).distinctUntilChanged().collectLatest { key ->
                if(key == null) return@collectLatest
                val (port, started) = key
                val start = started.takeIf { it > 0 } ?: SystemClock.elapsedRealtime()
                current.value = RxSession(port,start,events=current.value?.events.orEmpty())
                try {
                    while(isActive) {
                        val s = Hub.status.value
                        if(source(s) != key) break
                        val strength = if(port==RxPort.BLE) PocketBle.linkDbm.value else null
                        current.update { it?.sample(s,SystemClock.elapsedRealtime(),System.currentTimeMillis(),strength) }
                        delay(1000)
                    }
                } finally {
                    current.update { it?.finish(SystemClock.elapsedRealtime(),System.currentTimeMillis(),false) }
                }
            }
        }
    }

    fun interrupted(): String? {
        val old = current.getAndUpdate { it?.finish(SystemClock.elapsedRealtime(),System.currentTimeMillis(),true) }
        return old?.takeUnless { it.ended }?.let { rxClock(SystemClock.elapsedRealtime()-it.start) }
    }
    fun clear() {
        current.update { if(it?.ended==true) null else it?.copy(events=emptyList()) }
    }
}
