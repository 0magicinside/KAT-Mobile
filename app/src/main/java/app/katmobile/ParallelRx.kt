package app.katmobile

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import kotlinx.coroutines.*
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

internal const val RX_BLOCK = 262144

internal fun parseRxMHz(field:String):Long {
    require(field.matches(Regex("[0-9]{1,4}([.,][0-9]{1,6})?"))) {
        "Enter MHz using up to six decimal places."
    }
    return RadioSettings.mhz(field)
}

internal fun nearbyRange(a:Long):LongRange =
    max(1_000_000L,a-2_800_000L)..min(6_000_000_000L,a+2_800_000L)

internal fun hopTransfer(fields:List<String>):String {
    require(fields.size in 2..3)
    val hz=fields.map(::parseRxMHz)
    require(hz.distinct().size==hz.size){"Use different frequencies."}
    return hz.joinToString(","){it.toBigDecimal().movePointLeft(6).stripTrailingZeros().toPlainString()}
}

internal data class ParallelPlan(val channels: List<Long>, val center: Long) {
    companion object {
        fun parse(fields: List<String>): ParallelPlan {
            require(fields.size in 2..3)
            val channels = fields.map(::parseRxMHz)
            require(channels.distinct().size==channels.size){"Use different frequencies."}
            val sorted = channels.sorted()
            require(sorted.zipWithNext().all { (a,b) -> b-a >= 400_000 }) {
                "Keep channels at least 0.400 MHz apart."
            }
            // Keep the LO away from wanted channels and out of the filter skirts.
            val low = max(1_000_000L, sorted.last()-1_400_000)
            val high = min(6_000_000_000L, sorted.first()+1_400_000)
            val mid = (sorted.first()+sorted.last())/2
            val center = (listOf(mid,low,high) + sorted.flatMap { listOf(it-175_000, it+175_000) })
                .filter { f -> f in low..high && sorted.all { abs(it-f)>=175_000 } }
                .minByOrNull { abs(it-mid) }
            requireNotNull(center) { "No shared center. Keep the total span within 2.8 MHz and avoid the center spike, or use Hop." }
            return ParallelPlan(channels,center)
        }
    }
}

internal class ParallelFir(plan: ParallelPlan) {
    private external fun storage(): Int
    private external fun setup(memory: ByteBuffer, offsets: IntArray): Boolean
    private external fun process(memory: ByteBuffer, bytes: ByteArray, n: Int, out: Array<ByteArray>): Int
    private val memory: ByteBuffer
    val streams = Array(plan.channels.size) { ByteArray(RX_BLOCK/8) }
    init {
        System.loadLibrary("kat_fir")
        memory = ByteBuffer.allocateDirect(storage())
        check(setup(memory,plan.channels.map { (it-plan.center).toInt() }.toIntArray()))
    }
    fun split(bytes: ByteArray, n: Int): Int =
        process(memory,bytes,n,streams).also { check(it>=0) { "Invalid USB block" } }
}

internal data class ChannelStats(val hz: Long, val db: Int, val count: Int,
    val protocol: String, val lastMs: Long, val trace: List<Int>, val known:Int=0, val modes:ModulationCounts=ModulationCounts())
internal data class ChannelEvent(val index: Int, val elapsed: Long, val capture: Capture)
internal data class ParallelFrame(val channels: List<ChannelStats>, val events: List<ChannelEvent>,
    val elapsed: Long, val mbps: Double, val clipped: Boolean, val spectrum: List<Float> = emptyList())

internal fun RadioSettings.forParallel(plan:ParallelPlan) = copy(
    frequency=plan.center, sampleRate=8000000, bandwidth=3500000, hopping=false,
    psaKeySearch=false, autosave=false, iqAuto=false
)

// Match Hub's repeat policy within each lane, keeping the original pulse measurement.
internal class HitBuffer(private val settings:RadioSettings){
    private val recent=ArrayDeque<ChannelEvent>()
    fun clear()=recent.clear()
    fun snapshot()=recent.toList()
    fun add(index:Int,now:Long,c:Capture):Boolean{
        if(!settings.showUnknown && c.protocol=="Unknown")return false
        if(abs(c.offsetHz ?: 0.0)>100000)return false
        val id=c.identity
        val same=recent.firstOrNull{it.index==index && it.capture.frequency==c.frequency &&
            it.capture.modulation==c.modulation && it.capture.source==c.source && it.capture.identity==id}
        val hit=if(same!=null && (settings.ignoreDuplicates || c.time-same.capture.time<500)){
            recent.remove(same)
            val original=same.capture
            original.copy(repeats=original.repeats+1,protocol=if(c.protocol=="Unknown")original.protocol else c.protocol,
                recognition=original.recognition.ifBlank{c.recognition},offsetHz=original.offsetHz?:c.offsetHz)
                .let{if(it.decode.isBlank())it.withDecode(c.decode) else it}
        }else c
        recent.addFirst(ChannelEvent(index,now,hit))
        if(recent.size>60)recent.removeLast()
        return true
    }
}

internal class ParallelDecoder(val plan: ParallelPlan, settings: RadioSettings,
    val onCapture: (Int,Capture)->Unit = { _,_ -> }) : AutoCloseable {
    private val fir = ParallelFir(plan)
    private val started = SystemClock.elapsedRealtime()
    private val events = HitBuffer(settings)
    private val levels = IntArray(plan.channels.size) { -100 }
    private val stats = plan.channels.map { ChannelStats(it,-100,0,"",0,emptyList()) }.toMutableList()
    private val pipes = mutableListOf<ReceivePipeline>()
    private var clipped = false
    private val spectrum=SpectrumWindow(false)
    private var previous = started
    private var bytes = 0L
    init {
        try {
            plan.channels.forEachIndexed { i,hz ->
                pipes += ReceivePipeline(settings.copy(frequency=hz,sampleRate=500000),
                    125000.0,IqFormat.CS16,"HackRF · channel ${'A'+i}") { c ->
                    // Noise outside the wanted passband is not a second reception.
                    val now = SystemClock.elapsedRealtime()-started
                    if(events.add(i,now,c)){
                        stats[i]=stats[i].copy(modes=stats[i].modes.add(c.modulation),count=stats[i].count+1,protocol=c.protocol,lastMs=now,
                            known=stats[i].known + if(c.protocol=="Unknown") 0 else 1)
                        onCapture(i,c)
                    }
                }
            }
        } catch (e:Throwable) { close(); throw e }
    }
    private val chunk=ByteArray(RX_BLOCK)
    private var filled=0
    fun accept(input: ByteArray, length: Int) {
        require(length in 0..input.size)
        var pos=0
        while(pos<length) {
            val n=min(length-pos,RX_BLOCK-filled)
            input.copyInto(chunk,filled,pos,pos+n)
            filled+=n
            pos+=n
            if(filled==RX_BLOCK){
                spectrum.observe(chunk,filled)
                if(fir.split(chunk,filled)>0) clipped=true
                bytes+=filled
                for(i in pipes.indices){
                    val data=fir.streams[i]
                    pipes[i].process(data)
                    // Peak of short RMS windows (32 IQ pairs), relative to full scale.
                    var peak=0.0
                    for (base in data.indices step 128) {
                        var sum=0L
                        for (k in base until base+128 step 2) {
                            val v=(data[k].toInt() and 255) or (data[k+1].toInt() shl 8)
                            sum+=v.toLong()*v
                        }
                        if(sum>peak) peak=sum.toDouble()
                    }
                    levels[i]=max(levels[i], (10*log10(max(1.0,peak)/(32.0*32768*32768))).roundToInt())
                }
                filled=0
            }
        }
    }
    fun clearHits(){
        events.clear()
        stats.indices.forEach { i -> stats[i]=stats[i].copy(modes=ModulationCounts(),count=0,known=0,protocol="",lastMs=0) }
    }
    fun frame(): ParallelFrame {
        val now=SystemClock.elapsedRealtime()
        val rate=bytes/(now-previous).coerceAtLeast(1)/1000.0
        previous=now
        bytes=0
        stats.indices.forEach { i ->
            stats[i]=stats[i].copy(db=levels[i],trace=(stats[i].trace+levels[i]).takeLast(50))
            levels[i]=-100
        }
        return ParallelFrame(stats.toList(),events.snapshot(),now-started,rate,clipped,spectrum.finish().drop(72).take(112))
    }
    override fun close(){ pipes.forEach { it.close() } }
}

internal object ParallelRx {
    private val owned=AtomicBoolean()
    /** Dual / Triple RX holds the HackRF (RadioService refuses to start meanwhile). */
    val active:Boolean get()=owned.get()
    suspend fun run(usb: UsbManager, device: UsbDevice, plan: ParallelPlan, base: RadioSettings,
                    reset: AtomicBoolean=AtomicBoolean(), update: (ParallelFrame)->Unit) = withContext(Dispatchers.IO) {
        check(owned.compareAndSet(false,true)) { "Previous receiver is stopping" }
        try {
            check(!Hub.status.value.running && !Hub.status.value.transmitting &&
                !Hub.offlineBusy.value && !PocketBle.active.value) { "Stop the other receiver first" }
            val config=base.forParallel(plan)
            // One pool slot per USB read, sized to it: below Android 9 a read is 16 KiB, so 32
            // RX_BLOCK slots held ~32 ms and a GC pause ended the run with "RX queue full". Keep the
            // same ~0.5 s of samples on every version (the decoder re-blocks them to RX_BLOCK).
            val transfer=HackRfUsb.transferSize(false)
            val slots=32*RX_BLOCK/transfer
            val pool=ArrayBlockingQueue<ByteArray>(slots)
            repeat(slots){pool.add(ByteArray(transfer))}
            val queue=ArrayBlockingQueue<Pair<ByteArray,Int>>(slots)
            ParallelDecoder(plan,config){_,capture->Hub.addParallel(capture)}.use { decoder ->
                HackRfUsb(usb,device).use { radio ->
                    radio.configure(config,plan.center)
                    coroutineScope {
                        val reader=launch(Dispatchers.IO){
                            radio.read(false){ b,n,_ ->
                                ensureActive()
                                val item=pool.poll() ?: error("RX queue full. Try Dual RX.")
                                b.copyInto(item,0,0,n)
                                queue.add(item to n)
                            }
                        }
                        try {
                            var refresh=SystemClock.elapsedRealtime()
                            while(isActive){
                                val next=queue.poll(150,TimeUnit.MILLISECONDS)
                                if(next==null){ ensureActive(); check(reader.isActive) { "USB receiver stopped" }; continue }
                                if(reset.getAndSet(false))decoder.clearHits()
                                decoder.accept(next.first,next.second)
                                pool.add(next.first)
                                val now=SystemClock.elapsedRealtime()
                                if(now-refresh>=200){update(decoder.frame());refresh=now}
                            }
                        } finally { reader.cancel() }
                    }
                }
            }
        } finally { owned.set(false) }
    }
}
