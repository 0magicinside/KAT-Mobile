package app.katmobile

import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * CC1101 presets supported by the Flipper Zero `pp_bridge` FAP (`pp_resolve_preset` in pp_bridge_app.c).
 * Unlike stock Flipper CLI `subghz rx_raw` (OOK-only), `pp_bridge` exposes full AM/OOK and 2-FSK/FM RX/TX.
 */
enum class FlipperPreset(
    val wireName:String,
    val label:String,
    val modulation:String,
    val subPreset:String
) {
    AM650("AM650","AM 650 kHz (OOK)","AM","FuriHalSubGhzPresetOok650Async"),
    AM270("AM270","AM 270 kHz (OOK)","AM","FuriHalSubGhzPresetOok270Async"),
    FM476("FM476","2-FSK 47.6 kHz (FM)","FM","FuriHalSubGhzPreset2FSKDev476Async"),
    FM12K("FM12K","2-FSK 12 kHz (FM)","FM","FuriHalSubGhzPreset2FSKDev12KAsync"),
    FM238("FM238","2-FSK 2.38 kHz (FM)","FM","FuriHalSubGhzPreset2FSKDev238Async");

    companion object {
        fun byName(name:String):FlipperPreset=entries.firstOrNull{it.wireName.equals(name,ignoreCase=true)}?:AM650

        /** Map a desktop-KAT [TxPlan] to the closest `pp_bridge` CC1101 preset. */
        fun fromTxPlan(plan:TxPlan):FlipperPreset {
            val p=plan.preset.trim()
            if(p.equals("FuriHalSubGhzPresetOok270Async",ignoreCase=true)||p.equals("AM270",ignoreCase=true))return AM270
            if(p.equals("FuriHalSubGhzPresetOok650Async",ignoreCase=true)||p.equals("AM650",ignoreCase=true))return AM650
            if(p.equals("FuriHalSubGhzPreset2FSKDev238Async",ignoreCase=true)||p.equals("FM238",ignoreCase=true))return FM238
            if(p.equals("FuriHalSubGhzPreset2FSKDev12KAsync",ignoreCase=true)||p.equals("FM12K",ignoreCase=true))return FM12K
            if(p.equals("FuriHalSubGhzPreset2FSKDev476Async",ignoreCase=true)||p.equals("FM476",ignoreCase=true))return FM476
            if(!plan.fsk)return AM650
            val dev=abs(plan.deviation_hz)
            return when {
                dev in 1.0..6_000.0 -> FM238
                dev in 6_000.0..25_000.0 -> FM12K
                else -> FM476
            }
        }
    }
}

/** Parsed RX pulse line (`P <+us> <-us> . ...`) emitted by `pp_bridge`. */
data class PpPulseBatch(val pulses:IntArray,val overrun:Boolean)

/** Pure formatting and parsing rules matching `pp_bridge_app.c` verbatim. */
object PpBridgeWire {
    /** `pp_dispatch_line` splits into `char* argv[8]` (1 command + max 7 pulse arguments). */
    const val TX_DATA_MAX_PER_LINE=7
    /** `PP_MAX_TX_PULSES` in `pp_bridge_app.c`: RAM TX accepts up to 4096 pulses. */
    const val RAM_TX_MAX_PULSES=4096
    /** Safe raw byte chunk for `UPLOAD_HEX` (256 bytes = 512 hex chars << `PP_LINE_BUF_CAP` 1024). */
    const val UPLOAD_CHUNK_BYTES=256
    /** `PP_CUSTOM_PRESET_MAX` in `pp_bridge_app.c`. */
    const val CUSTOM_PRESET_MAX_BYTES=128

    /** Parse a `P ...` line from `pp_bridge`; returns null if not a `P` line. */
    fun parsePulseLine(line:String):PpPulseBatch? {
        if(!line.startsWith("P ")&&line!="P")return null
        val out=ArrayList<Int>(32)
        var overrun=false
        var i=1
        val n=line.length
        while(i<n){
            while(i<n&&(line[i]==' '||line[i]=='\t'))i++
            if(i>=n)break
            val start=i
            while(i<n&&line[i]!=' '&&line[i]!='\t')i++
            val tok=line.substring(start,i)
            if(tok=="."){
                overrun=true
            }else{
                val v=tok.toIntOrNull()
                if(v!=null&&v!=0&&v!=Int.MIN_VALUE)out.add(v)
            }
        }
        return PpPulseBatch(out.toIntArray(),overrun)
    }

    /** Parse an `R <tenths_dBm>` RSSI line (e.g. `R -845` -> `-84.5f`); returns null otherwise. */
    fun parseRssiLine(line:String):Float? {
        if(!line.startsWith("R "))return null
        val tenths=line.substring(2).trim().toIntOrNull()?:return null
        return tenths/10f
    }

    /** Format `TX_DATA` command lines strictly respecting `pp_dispatch_line`'s `argv[8]` limit (<= 7 pulses/line). */
    fun buildTxDataLines(pulses:IntArray):List<String> {
        val clean=pulses.filter{it!=0&&it!=Int.MIN_VALUE}
        require(clean.isNotEmpty()){"No valid TX pulses"}
        require(clean.size<=RAM_TX_MAX_PULSES){"RAM TX supports at most $RAM_TX_MAX_PULSES pulses"}
        val lines=ArrayList<String>((clean.size+TX_DATA_MAX_PER_LINE-1)/TX_DATA_MAX_PER_LINE)
        var i=0
        while(i<clean.size){
            val end=minOf(i+TX_DATA_MAX_PER_LINE,clean.size)
            val sb=StringBuilder(72).append("TX_DATA")
            for(j in i until end)sb.append(' ').append(clean[j])
            lines.add(sb.toString())
            i=end
        }
        return lines
    }

    /** Validate a `CUSTOM` CC1101 preset hex string identically to `pp_validate_custom_preset` in `pp_bridge_app.c`. */
    fun isValidCustomPresetHex(hex:String):Boolean {
        if(hex.length<20||hex.length%2!=0)return false
        val len=hex.length/2
        if(len<10||len>CUSTOM_PRESET_MAX_BYTES)return false
        val bytes=ByteArray(len)
        for(i in 0 until len){
            val hi=Character.digit(hex[i*2],16)
            val lo=Character.digit(hex[i*2+1],16)
            if(hi<0||lo<0)return false
            bytes[i]=((hi shl 4) or lo).toByte()
        }
        var i=0
        while(i+1<len){
            if(bytes[i].toInt()==0&&bytes[i+1].toInt()==0)return (i+2+8)==len
            i+=2
        }
        return false
    }

    /** Build a Flipper RAW `.sub` file for the `UPLOAD_BEGIN txsub` / `TX_FILE_TMP` fallback (> 4096 pulses). */
    fun buildRawSub(freqHz:Long,preset:FlipperPreset,pulses:IntArray,customHex:String?=null):String {
        val clean=pulses.filter{it!=0&&it!=Int.MIN_VALUE}
        require(clean.isNotEmpty()){"No valid TX pulses"}
        val sb=StringBuilder(clean.size*7+256)
        sb.append("Filetype: Flipper SubGhz RAW File\n")
        sb.append("Version: 1\n")
        sb.append("Frequency: ").append(freqHz).append('\n')
        if(customHex!=null){
            require(isValidCustomPresetHex(customHex)){"Invalid custom CC1101 preset"}
            sb.append("Preset: FuriHalSubGhzPresetCustom\n")
            sb.append("Custom_preset_module: CC1101\n")
            sb.append("Custom_preset_data: ")
            for(i in customHex.indices step 2){
                if(i>0)sb.append(' ')
                sb.append(customHex[i].uppercaseChar()).append(customHex[i+1].uppercaseChar())
            }
            sb.append('\n')
        }else{
            sb.append("Preset: ").append(preset.subPreset).append('\n')
        }
        sb.append("Protocol: RAW\n")
        var i=0
        while(i<clean.size){
            val end=minOf(i+512,clean.size)
            sb.append("RAW_Data:")
            for(j in i until end)sb.append(' ').append(clean[j])
            sb.append('\n')
            i=end
        }
        return sb.toString()
    }

    private const val HEX="0123456789ABCDEF"

    fun hexEncode(data:ByteArray,offset:Int=0,length:Int=data.size-offset):String {
        val out=CharArray(length*2)
        for(i in 0 until length){
            val b=data[offset+i].toInt() and 0xFF
            out[i*2]=HEX[b ushr 4]
            out[i*2+1]=HEX[b and 0x0F]
        }
        return String(out)
    }
}

/**
 * Interactive session client for the Flipper Zero `ProtoPirate Bridge` FAP (`pp_bridge_app.c`).
 *
 * Thread-safe for concurrent hopping (`tuneRx` from a timer thread while `streamRx` pumps lines on
 * the RX thread): all serial reads are serialized through [pumpOnce], asynchronous `P`/`R`/`EVT`
 * lines are dispatched cleanly without corrupting command `OK`/`ERR` replies, and [cmdLock]
 * serializes commands so only one request is in flight at a time.
 */
class PpBridgeSession(
    private val serial:FlipperSerial,
    private val clockMs:()->Long=System::currentTimeMillis
):AutoCloseable {
    private val cmdLock=Any()
    private val pumpLock=Any()
    private val writeLock=Any()
    private val closed=AtomicBoolean(false)
    private val streaming=AtomicBoolean(false)
    private val remoteBye=AtomicBoolean(false)
    private val replyQueue=LinkedBlockingQueue<String>()
    private val lineBuf=ByteArrayOutputStream(512)
    private val readScratch=ByteArray(2048)

    @Volatile private var pulseSink:((IntArray,Boolean)->Unit)?=null
    @Volatile private var rssiSink:((Float)->Unit)?=null

    var bridgeVersion:Int=0
        private set

    /**
     * Synchronize with the Flipper CLI prompt (`>: `) and start `pp_bridge session`.
     * Fails with a clear message if the ProtoPirate Bridge FAP is not open on the Flipper.
     */
    fun openSession():Int=synchronized(cmdLock){
        check(!closed.get()){"Flipper session is closed"}
        writeRaw("\u0003\r")
        waitForCliPrompt(3000)
        // Drain any remaining banner/echo bytes until quiet for 120 ms (bounded to 1 s).
        drainQuiet(120,1000)
        lineBuf.reset()
        replyQueue.clear()

        writeRaw("pp_bridge session\r")
        val deadline=clockMs()+4000
        while(clockMs()<deadline){
            val line=readRawLine(minOf(250,(deadline-clockMs()).toInt().coerceAtLeast(1)))
            if(line==null){
                if(closed.get())error("Flipper Zero disconnected while starting ProtoPirate Bridge")
                continue
            }
            val clean=stripAnsi(line).trim()
            if(clean.isEmpty()||clean=="pp_bridge session")continue
            if(clean.startsWith("OK SESSION ")){
                bridgeVersion=clean.removePrefix("OK SESSION ").trim().split(' ').first().toIntOrNull()?:1
                return@synchronized bridgeVersion
            }
            if(clean.startsWith("ERR ")){
                error("ProtoPirate Bridge refused session: ${clean.removePrefix("ERR ").trim()}")
            }
            if(clean.contains("command not found",ignoreCase=true)||
                clean.contains("Unknown command",ignoreCase=true)||
                clean==">:"||clean.endsWith(">:")
            ){
                error("ProtoPirate Bridge app is not open on the Flipper Zero. Open Sub-GHz -> ProtoPirate Bridge on the Flipper and try again.")
            }
        }
        error("Timed out waiting for ProtoPirate Bridge session on the Flipper Zero")
    }

    fun ping():String {
        val reply=sendCommand("PING",3000)
        check(reply.startsWith("PONG ")){reply}
        return reply
    }

    fun startRx(freqHz:Long,externalRadio:Boolean,preset:FlipperPreset,customHex:String?=null):Long {
        val ext=if(externalRadio)1 else 0
        val cmd=if(customHex!=null){
            require(PpBridgeWire.isValidCustomPresetHex(customHex)){"Invalid custom CC1101 preset"}
            "RX_START $freqHz $ext CUSTOM $customHex"
        }else{
            "RX_START $freqHz $ext ${preset.wireName}"
        }
        val reply=sendCommand(cmd,4000)
        check(reply.startsWith("OK RX ")){formatBridgeError("RX_START",reply)}
        return reply.split(' ').getOrNull(2)?.toLongOrNull()?:freqHz
    }

    fun tuneRx(freqHz:Long):Long {
        val reply=sendCommand("RX_TUNE $freqHz",3000)
        check(reply.startsWith("OK TUNE ")){formatBridgeError("RX_TUNE",reply)}
        return reply.split(' ').getOrNull(2)?.toLongOrNull()?:freqHz
    }

    fun stopRx(){
        val reply=sendCommand("RX_STOP",3000)
        check(reply.startsWith("OK RX_STOP")){formatBridgeError("RX_STOP",reply)}
    }

    /**
     * Pump incoming `P ...` pulse lines, `R ...` RSSI updates and any interleaved command replies
     * until [shouldStop] returns true, the Flipper sends `EVT BYE`, or USB disconnects.
     */
    fun streamRx(
        shouldStop:()->Boolean,
        onPulses:(IntArray,Boolean)->Unit,
        onRssi:(Float)->Unit,
        onStarted:()->Unit={}
    ){
        pulseSink=onPulses
        rssiSink=onRssi
        streaming.set(true)
        onStarted()
        try{
            while(!closed.get()&&!remoteBye.get()&&!shouldStop()){
                pumpOnce(100)
            }
            if(remoteBye.get())error("ProtoPirate Bridge was closed on the Flipper Zero")
            if(closed.get()&&!shouldStop())error("Flipper Zero USB connection was lost")
        }finally{
            streaming.set(false)
            pulseSink=null
            rssiSink=null
        }
    }

    /**
     * Transmit [pulses] through `pp_bridge`: uses fast RAM TX (`TX_BEGIN`/`TX_DATA`/`TX_COMMIT`)
     * up to 4096 pulses, and automatically falls back to `.sub` hex upload (`UPLOAD_BEGIN txsub`/
     * `UPLOAD_HEX`/`TX_FILE_TMP`) for longer waveforms.
     */
    fun transmitPulses(
        freqHz:Long,
        externalRadio:Boolean,
        repeat:Int,
        preset:FlipperPreset,
        pulses:IntArray,
        customHex:String?=null,
        airUs:Long=0L
    ){
        val rep=repeat.coerceIn(1,20)
        val ext=if(externalRadio)1 else 0
        val clean=pulses.filter{it!=0&&it!=Int.MIN_VALUE}.toIntArray()
        require(clean.isNotEmpty()){"No valid TX pulses to send"}
        val txTimeoutMs=(airUs/1000L*rep+16_000L).coerceIn(16_000L,45_000L)

        if(clean.size<=PpBridgeWire.RAM_TX_MAX_PULSES){
            val beginCmd=if(customHex!=null){
                require(PpBridgeWire.isValidCustomPresetHex(customHex)){"Invalid custom CC1101 preset"}
                "TX_BEGIN $freqHz $ext $rep CUSTOM $customHex"
            }else{
                "TX_BEGIN $freqHz $ext $rep ${preset.wireName}"
            }
            val beginReply=sendCommand(beginCmd,4000)
            check(beginReply.startsWith("OK TX_READY")){formatBridgeError("TX_BEGIN",beginReply)}

            for(line in PpBridgeWire.buildTxDataLines(clean)){
                val r=sendCommand(line,3000)
                check(r.startsWith("OK TX_CHUNK")){formatBridgeError("TX_DATA",r)}
            }
            val done=sendCommand("TX_COMMIT",txTimeoutMs)
            check(done.startsWith("OK TX_DONE")){formatBridgeError("TX_COMMIT",done)}
        }else{
            val subBytes=PpBridgeWire.buildRawSub(freqHz,preset,clean,customHex).toByteArray(Charsets.UTF_8)
            val beginReply=sendCommand("UPLOAD_BEGIN txsub",4000)
            check(beginReply.startsWith("OK UPLOAD_READY")){formatBridgeError("UPLOAD_BEGIN",beginReply)}

            var off=0
            while(off<subBytes.size){
                val len=minOf(PpBridgeWire.UPLOAD_CHUNK_BYTES,subBytes.size-off)
                val hex=PpBridgeWire.hexEncode(subBytes,off,len)
                val r=sendCommand("UPLOAD_HEX $hex",4000)
                check(r.startsWith("OK UPLOAD_CHUNK")){formatBridgeError("UPLOAD_HEX",r)}
                off+=len
            }
            val done=sendCommand("TX_FILE_TMP $rep $ext",txTimeoutMs)
            check(done.startsWith("OK TX_DONE")){formatBridgeError("TX_FILE_TMP",done)}
        }
    }

    override fun close(){
        if(closed.compareAndSet(false,true)){
            runCatching{writeRaw("QUIT\r")}
            replyQueue.offer("ERR Flipper session closed")
            runCatching{serial.close()}
        }
    }

    private fun sendCommand(command:String,timeoutMs:Long):String=synchronized(cmdLock){
        check(!closed.get()){"Flipper session is closed"}
        check(!remoteBye.get()){"ProtoPirate Bridge was closed on the Flipper Zero"}
        replyQueue.clear()
        writeRaw("$command\r")
        val deadline=clockMs()+timeoutMs
        while(clockMs()<deadline){
            val waitSlice=if(streaming.get())minOf(50L,(deadline-clockMs()).coerceAtLeast(1L)) else 0L
            val reply=if(waitSlice>0L)replyQueue.poll(waitSlice,TimeUnit.MILLISECONDS) else replyQueue.poll()
            if(reply!=null)return@synchronized reply
            if(!streaming.get()){
                val rem=(deadline-clockMs()).toInt().coerceIn(1,50)
                pumpOnce(rem)
                val after=replyQueue.poll()
                if(after!=null)return@synchronized after
            }
            if(closed.get())error("Flipper Zero connection closed while waiting for `$command`")
            if(remoteBye.get())error("ProtoPirate Bridge exited on the Flipper Zero")
        }
        error("Timed out waiting for ProtoPirate Bridge response to `$command`")
    }

    private fun pumpOnce(timeoutMs:Int){
        val lines=ArrayList<String>()
        synchronized(pumpLock){
            val n=serial.read(readScratch,timeoutMs)
            if(n<0){
                closed.set(true)
                replyQueue.offer("ERR Flipper Zero disconnected")
                return
            }
            if(n==0)return
            for(i in 0 until n){
                val b=readScratch[i].toInt() and 0xFF
                if(b=='\n'.code){
                    lines.add(lineBuf.toString("UTF-8").trimEnd('\r'))
                    lineBuf.reset()
                }else if(lineBuf.size()<4096){
                    lineBuf.write(b)
                }
            }
        }
        for(raw in lines){
            dispatchLine(stripAnsi(raw).trim())
        }
    }

    private fun dispatchLine(line:String){
        if(line.isEmpty())return
        when {
            line.startsWith("P ")||line=="P" -> {
                val batch=PpBridgeWire.parsePulseLine(line)?:return
                if(batch.pulses.isNotEmpty()||batch.overrun){
                    pulseSink?.invoke(batch.pulses,batch.overrun)
                }
            }
            line.startsWith("R ") -> {
                PpBridgeWire.parseRssiLine(line)?.let{rssiSink?.invoke(it)}
            }
            line.startsWith("EVT BYE") -> {
                remoteBye.set(true)
                replyQueue.offer("ERR ProtoPirate Bridge exited on the Flipper Zero")
            }
            line.startsWith("OK")||line.startsWith("ERR")||line.startsWith("PONG") -> {
                replyQueue.offer(line)
            }
        }
    }

    private fun waitForCliPrompt(timeoutMs:Long){
        val seen=ByteArrayOutputStream(512)
        val deadline=clockMs()+timeoutMs
        val buf=ByteArray(512)
        while(clockMs()<deadline){
            val rem=(deadline-clockMs()).toInt().coerceIn(1,100)
            val n=serial.read(buf,rem)
            if(n<0){closed.set(true);error("Flipper Zero console closed during handshake")}
            if(n>0){
                seen.write(buf,0,n)
                val text=seen.toString("UTF-8")
                if(text.contains(">: "))return
            }
        }
        error("No CLI prompt from Flipper Zero. Make sure USB is connected and no other app holds the console.")
    }

    private fun drainQuiet(quietMs:Long,maxMs:Long){
        val start=clockMs()
        var lastData=start
        val buf=ByteArray(512)
        while(clockMs()-lastData<quietMs&&clockMs()-start<maxMs){
            val n=serial.read(buf,25)
            if(n<0){closed.set(true);return}
            if(n>0)lastData=clockMs()
        }
    }

    private fun readRawLine(timeoutMs:Int):String? {
        val deadline=clockMs()+timeoutMs
        synchronized(pumpLock){
            while(clockMs()<deadline){
                val existing=extractLineFromBuf()
                if(existing!=null)return existing
                val rem=(deadline-clockMs()).toInt().coerceIn(1,50)
                val n=serial.read(readScratch,rem)
                if(n<0){closed.set(true);return null}
                if(n>0){
                    lineBuf.write(readScratch,0,n)
                    val got=extractLineFromBuf()
                    if(got!=null)return got
                }
            }
            return extractLineFromBuf()
        }
    }

    private fun extractLineFromBuf():String? {
        val data=lineBuf.toByteArray()
        val nl=data.indexOf('\n'.code.toByte())
        if(nl<0)return null
        val line=String(data,0,nl,Charsets.UTF_8).trimEnd('\r')
        lineBuf.reset()
        if(nl+1<data.size)lineBuf.write(data,nl+1,data.size-(nl+1))
        return line
    }

    private fun writeRaw(text:String){
        val bytes=text.toByteArray(Charsets.UTF_8)
        synchronized(writeLock){
            val n=serial.write(bytes,bytes.size)
            if(n!=bytes.size){
                closed.set(true)
                error("Failed to write to Flipper Zero USB console")
            }
        }
    }

    companion object {
        private val ANSI_RE=Regex("\u001B\\[[0-9;?]*[A-Za-z]")
        internal fun stripAnsi(s:String):String=if('\u001B' in s)ANSI_RE.replace(s,"") else s

        private fun formatBridgeError(cmd:String,reply:String):String {
            val detail=reply.removePrefix("ERR ").trim()
            return if(reply.startsWith("ERR "))"Flipper Bridge $cmd failed: $detail" else "Unexpected Flipper Bridge response to $cmd: $reply"
        }
    }
}
