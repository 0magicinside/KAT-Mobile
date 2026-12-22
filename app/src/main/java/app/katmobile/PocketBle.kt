package app.katmobile



import android.Manifest

import android.annotation.SuppressLint

import android.app.AlertDialog

import android.bluetooth.BluetoothDevice

import android.bluetooth.BluetoothManager

import android.content.pm.PackageManager

import android.os.Build

import androidx.activity.ComponentActivity

import io.kat.pocket.BleLink

import io.kat.pocket.Wire

import kotlinx.coroutines.*

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update



/** Foreground-only Princeton LED reception using the KAT Pocket 0.5 remote service. */

internal object PocketBle {

    val active = MutableStateFlow(false)

    val dualAvailable = MutableStateFlow(false)
    /** The connected Remote streams pulses (0.13+): every protocol reads over Bluetooth. Null until a Remote answers. */
    val streamCapable = MutableStateFlow<Boolean?>(null)
    /** The connected Remote plays any transmission KAT builds (0.13+). */
    val txCapable = MutableStateFlow(false)
    /** The connected Remote receives with any preset KAT Mobile sends ('C', 0.14+); an older one with AM650 and FM238 only. */
    val presetCapable = MutableStateFlow(false)
    /** The running Remote session's link, while its Remote transmits. */
    @Volatile private var txLink: BleLink? = null
    /** A transmission is going out through the Remote. */
    @Volatile var sending = false
        private set
    val canTransmit get() = txLink != null

    /**
     * Send [request] through the connected KAT Pocket Remote, as a USB Flipper or a HackRF would:
     * KAT's transmission uploaded in chunks and played by the Flipper with the preset a `.sub`
     * would name (native/src/mobile_ble.rs). Receiving pauses for it and resumes; a rolling code's
     * capture keeps the frame sent.
     */
    fun transmit(request:Hub.TxRequest){
        val link=txLink
        if(link==null){Hub.notice.value="Connect KAT Pocket Remote 0.13 over Bluetooth first.";return}
        if(sending){Hub.notice.value="A transmission is already on air";return}
        sending=true
        Hub.status.update{it.copy(transmitting=true,message="Transmitting ${request.what}…")}
        Hub.txMessage.value="Transmitting ${request.what}…"
        CoroutineScope(Dispatchers.IO).launch {
            try{
                val packets=NativeBleStream.transmission(request.plan,request.carrier)
                packets.uploads.forEach(link::remoteUpload)
                link.remotePlay(packets.play,packets.airUs)
                Hub.transmitted(request)
            }catch(e:Exception){
                Hub.log("TX failed: ${e.message}")
                Hub.txMessage.value="Transmission failed: ${e.message}"
                Hub.notice.value="Transmission failed: ${e.message}"
            }finally{
                sending=false
                Hub.status.update{it.copy(transmitting=false,message=Hub.txMessage.value)}
            }
        }
    }
    val dualMode = MutableStateFlow(0)
    val swapDual = java.util.concurrent.atomic.AtomicBoolean(false)
    val dualHistory = DualHistory()

    val ready = MutableStateFlow(false)

    private var startGate = CompletableDeferred<Unit>()

    fun beginReception(context: android.content.Context) {
        if (!ready.value) return
        // Checked before the service starts: the session refused it and stopped the service at once, and Android
        // closes an app whose service is stopped before it showed its notification.
        val hz = pendingHz.get().takeIf { it != 0L } ?: Hub.settings.value.frequency
        if (standalone && !validRx(hz)) {
            Hub.notice.value = "CC1101 receive bands: 281–361, 378–481 and 749–962 MHz. Choose a frequency in one of them first."
            return
        }
        if (keepInBackground(context)) startGate.complete(Unit)
    }

    /**
     * With "Keep connected RX running in background" on, reception runs under [ConnectedBleService] (a
     * foreground service and a wake lock), so it goes on with the screen locked. False when that service
     * cannot start; reception does not start either.
     */
    private fun keepInBackground(context: android.content.Context): Boolean {
        if (!ConnectedRx.appearance(context).backgroundRx) return true
        return try { context.startForegroundService(android.content.Intent(context, ConnectedBleService::class.java)); true }
        catch (e: RuntimeException) { Hub.notice.value=e.message ?: "Background RX unavailable"; false }
    }

    private suspend fun awaitReception(checkLink: () -> Unit) {

        Hub.log("Flipper Bluetooth connected")
        ready.value = true

        while (withTimeoutOrNull(1200) { startGate.await(); true } != true) checkLink()

        ready.value = false

    }

    private var session: Job? = null
    /** The link being opened (up to 20 s, and 60 more for pairing): Disconnect closes it, which ends the wait. */
    @Volatile private var opening: BleLink? = null

    val selected = MutableStateFlow<BluetoothDevice?>(null)

    var standalone = false

        private set

    private val pendingHz=java.util.concurrent.atomic.AtomicLong()

    fun validRx(hz:Long)=hz in 281000000L..361000000L || hz in 378000000L..481000000L || hz in 749000000L..962000000L

    fun tune(hz:Long){ BleHistory.tuning.value="Tuning…"; pendingHz.set(hz) }

    @Volatile private var remoteLink: BleLink? = null

    fun startSelected(activity: ComponentActivity) { selected.value?.let { start(activity,it) } }



    @SuppressLint("MissingPermission")

    fun choose(activity: ComponentActivity) {

        if (Build.VERSION.SDK_INT >= 31 &&

            activity.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {

            Hub.notice.value = "Allow Nearby devices to connect."

            return

        }

        val adapter = activity.getSystemService(BluetoothManager::class.java)?.adapter

        if (adapter == null) {

            Hub.notice.value = "Bluetooth is unavailable on this phone."

            return

        }

        if (!adapter.isEnabled) {

            activity.startActivity(android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))

            return

        }

        devicePicker.value=true
    }

    val devicePicker=MutableStateFlow(false)
    val linkDbm=MutableStateFlow<Int?>(null)

    @SuppressLint("MissingPermission")
    fun connect(activity:ComponentActivity,device:BluetoothDevice,remote:Boolean){
        // A check of the Remote that ends after the app locked connects here: the address would be
        // written beside the sealed copy of these preferences, and a locked app starts no radio.
        if(AppLock.locked)return
        val prefs=activity.getSharedPreferences("flipper_connections",0)
        prefs.edit().putStringSet("saved",prefs.getStringSet("saved",emptySet()).orEmpty()+device.address).apply()
        standalone=remote
        selected.value=device
        devicePicker.value=false
        start(activity,device)
    }

    fun forget(activity:ComponentActivity,device:BluetoothDevice){
        if(AppLock.locked)return
        val prefs=activity.getSharedPreferences("flipper_connections",0)
        prefs.edit().putStringSet("saved",prefs.getStringSet("saved",emptySet()).orEmpty()-device.address).apply()
        if(selected.value==device)selected.value=null
    }

    private data class State(val flags: Int, val hz: Long, val count: Long, val config: ByteArray, val history: Int, val file: String)

    private fun state(link: BleLink): State {

        val r = Wire.Reader(link.rpc.call(2, byteArrayOf()))

        val flags = r.u8()

        val hz = r.u32()

        r.i32()

        val count = r.u32()

        repeat(5) { r.u32() }

        val config = r.take(4)

        r.take(9)

        val history = r.u8()

        r.string() // firmware notice

        return State(flags, hz, count, config, history, r.string())

    }



    @SuppressLint("MissingPermission")

    private fun start(activity: ComponentActivity, device: BluetoothDevice) {

        if (active.value || Hub.status.value.running || Hub.offlineBusy.value) return

        active.value = true

        startGate = CompletableDeferred()

        val app = activity.applicationContext
        val link = BleLink(app)

        val job = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.LAZY) {

            var remote = false

            var started = false

            var stream = false

            var saved: ByteArray? = null

            try {

                Hub.status.value = RadioStatus(message = "Connecting to Pocket via Bluetooth…")

                link.onSignalStrength=java.util.function.IntConsumer {linkDbm.value=it.takeIf { v -> v in -126..0 }}
                opening = link
                try { link.open(device) } finally { opening = null }

                ensureActive()

                if (standalone) {

                    fun helloFlags():Int{
                        val hello=link.remoteCommand('H')
                        val flags=hello[5].toInt()
                        streamCapable.value=streamsPulses(hello)
                        txCapable.value=playsTransmissions(hello)
                        presetCapable.value=takesPresets(hello)
                        txLink=if(txCapable.value) link else null
                        dualAvailable.value = flags and 10 == 10
                        Hub.status.value=Hub.status.value.copy(flipperRxRadio=if(flags and 2!=0) "EXT" else "INT")
                        BleHistory.link.value=if(flags and 1!=0) "Connected · Remote RX active" else "Connected · Remote idle"
                        return flags
                    }
                    fun confirmed(reply:ByteArray):Long =

                        java.nio.ByteBuffer.wrap(reply).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(10).toLong() and 0xffffffffL

                    val capabilities=helloFlags()
                    BleHistory.boundary()
                    pendingHz.set(0)
                    val requestedOnConnect=Hub.settings.value.frequency
                    BleHistory.tuning.value=if(validRx(requestedOnConnect)){
                        val actual=confirmed(link.remoteTune(requestedOnConnect))
                        "Confirmed · ${actual} Hz"
                    } else "Select a supported receive frequency"
                    val supportsRssi=capabilities and 0x80 != 0
                    val supportsUnknown=capabilities and 0x40 != 0
                    val hasPreview=capabilities and 0x20 != 0
                    val triggerThreshold=Hub.settings.value.flipperPeakDbm
                    val ledPreview=capabilities and 0x10 != 0
                    val previewDecoder=ProtocolRecognizer()
                    fun fetchPreview() {
                        val report=link.remoteCommand('W')
                        val c=EdgePreview.read(report,triggerThreshold,System.currentTimeMillis()) ?: return
                        if(ledPreview && report[5].toInt() and 0x10!=0){
                            val us=EdgePreview.ledDurations(link.remoteCommand('B'))
                            val trace=requireNotNull(c.edgePreview).copy(ledUs=us,
                                ledEndOffsetMs=java.nio.ByteBuffer.wrap(report).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(82))
                            val match=previewDecoder.identify(us.mapIndexed{i,t->Pulse(i%2==0,t)},"AM",c.frequency,true)
                            // The Remote supplies timings; the phone identifies the LED frame.
                            Hub.add(c.copy(edgePreview=trace,protocol=match?.name ?: "Unknown",
                                    recognition="Peak-triggered LED frame · measured HIGH/LOW timings").identifyPrincetonPreview())
                        } else if(Hub.settings.value.flipperShowUnknown) Hub.add(c)
                    }
                    val peaks=RfPeakRecorder(Hub.settings.value.flipperPeakDbm)
                    fun savePeak(peak:RfPeak?,hz:Long) {
                        if(peak==null || !Hub.settings.value.flipperShowUnknown) return
                        Hub.add(Capture(frequency=hz,protocol="Unknown",source="Pocket BLE live",
                            rfPeak=peak,recentPeakDbm=peak.peakDbm,recognition="RF peak · RSSI recording"))
                    }
                    val rssi=ArrayDeque<Int>(64)

                    remoteLink = link
                    awaitReception {
                        helloFlags()
                        val requested=pendingHz.getAndSet(0)
                        if(requested!=0L){
                            val actual=confirmed(link.remoteTune(requested))
                            BleHistory.tuning.value="Confirmed · ${actual} Hz"
                            Hub.rememberPocketFrequency(requested)
                        }
                    }

                    val initialHz=pendingHz.getAndSet(0).takeIf{it!=0L} ?: Hub.settings.value.frequency

                    require(validRx(initialHz)) { "Choose a CC1101 receive frequency before starting." }

                    var channelRequest=initialHz
                    var frequency=confirmed(link.remoteTune(initialHz))
                    Hub.rememberPocketFrequency(initialHz)
                    BleHistory.tuning.value="Confirmed · ${frequency} Hz"

                    // Remote 0.13+ streams every receiver's pulses to KAT's decoders, squelched at the
                    // peak threshold; an older one sends only 24-bit LED frames, so no car key arrives.
                    val streaming=streamCapable.value==true
                    if(streaming){
                        link.remoteCommand('S')
                        link.remoteStream(Hub.settings.value.flipperPeakDbm,true)
                    } else Hub.notice.value="This KAT Pocket Remote reads only 24-bit LED remotes over Bluetooth. Install Remote 0.13 on the Flipper to read every remote."
                    /**
                     * The Remote's receivers start with [presets] (Settings, FLIPPER ZERO: the one
                     * radio's, or Dual RX's AM and FM ones), sent before each start. A Remote older
                     * than 0.14 has AM650 and FM238 only: those, and a notice when others were chosen.
                     * The presets in use, and whether each is 2-FSK.
                     */
                    fun usePresets(presets:List<String>):List<Pair<String,Boolean>>{
                        val fixed=listOf("AM650" to false,"FM238" to true)
                        if(!presetCapable.value){
                            val missing=presets.filterIndexed{role,name->name!=fixed[role].first}
                            // A Remote older than 0.13 streams nothing: its own notice (above) says so.
                            if(missing.isNotEmpty()&&streaming) Hub.notice.value="KAT Pocket Remote 0.13 receives with AM650 on one radio, and AM650 + FM238 in Dual RX. Install Remote 0.14 on the Flipper to receive with ${missing.joinToString(" and ")}."
                            return fixed.take(presets.size)
                        }
                        return presets.mapIndexed{role,name->
                            val p=NativeBleStream.rxPreset(role,name)
                            link.remotePreset(p.packet)
                            name to p.fm
                        }
                    }
                    val recognizer=ProtocolRecognizer()
                    fun deliver(burst:NativeFlipper.Burst,modulation:String,receiver:String){
                        if(burst.pulses.size !in 8..32768 || burst.pulses.any{it==0||it==Int.MIN_VALUE}) return
                        val pulses=burst.pulses.map{Pulse(it>0,minOf(kotlin.math.abs(it),60_000_000))}
                        recognizer.flipperReception(pulses,frequency,"Pocket BLE live",Hub.settings.value.flipperShowUnknown,
                            "KAT Pocket Remote · Bluetooth · $receiver",modulation=modulation)?.let(Hub::add)
                    }

                    var mode=dualMode.value
                    if(mode!=0) {
                        check(dualAvailable.value) { "Dual RX requires an external CC1101 and a Dual-capable Remote." }
                        remoteLink=null
                        dualHistory.clear()
                        // Receiver 0 is the AM radio, 1 the FM radio; mode 1 puts AM on the external CC1101.
                        var presets=listOf("AM650" to false,"FM238" to true)
                        fun dualReceivers()=listOf(false to "AM "+(if(mode==1) "EXT" else "INT")+" · "+presets[0].first,
                            true to "FM "+(if(mode==1) "INT" else "EXT")+" · "+presets[1].first)
                        var dualStreams:PocketStreams?=null
                        try {
                            presets=usePresets(listOf(Hub.settings.value.flipperAmPreset,Hub.settings.value.flipperFmPreset))
                            val ack=link.remoteCommand(if(mode==1) 'D' else 'E')
                            check(ack[5].toInt() and 1 != 0) { "Dual RX did not start." }
                            if(streaming) dualStreams=PocketStreams(link,frequency,dualReceivers(),::deliver)
                            Hub.status.value=RadioStatus(running=true,device=device.name,radioKind=RadioKind.FLIPPER,
                                frequency=frequency,flipperRxRadio="INT + EXT",flipperPreset="${presets[0].first} + ${presets[1].first}",
                                message=if(streaming) "Dual RX · every protocol on AM and FM · paired channel levels" else "Dual RX · paired channel levels")
                            Hub.lastFlipperBurst.value=null
                            val supportsAmFrames=ack[5].toInt() and 8!=0
                            var lastAmFrame=0L
                            BleHistory.link.value="Connected · Dual RX"
                            swapDual.set(false)
                            while(isActive) {
                                if(swapDual.getAndSet(false)) {
                                    dualStreams?.close()
                                    dualStreams=null
                                    link.remoteCommand('S')
                                    mode=3-mode
                                    val switched=link.remoteCommand(if(mode==1) 'D' else 'E')
                                    check(switched[5].toInt() and 1!=0) { "Dual receiver swap failed" }
                                    if(streaming) dualStreams=PocketStreams(link,frequency,dualReceivers(),::deliver)
                                    lastAmFrame=0
                                    dualHistory.clear()
                                    Hub.lastFlipperBurst.value=null
                                    dualMode.value=mode
                                }
                                val drained=dualStreams
                                if(drained!=null) drained.drain(160) else delay(160)
                                val report=link.remoteCommand('J')
                                check(report[6].toInt()==mode) { "Remote mode changed. Reconnect to resume." }
                                if(report[10].toInt()!=0 || report[11].toInt()!=0) {
                                    val pair=report[7].toInt() to report[8].toInt()
                                    val data=java.nio.ByteBuffer.wrap(report).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                                    val timed=report[9].toInt()==1
                                    dualHistory.append(System.currentTimeMillis(),if(mode==1) pair.second else pair.first,if(mode==1) pair.first else pair.second,if(timed) data.getInt(16).toLong() and 0xffffffffL else null)
                                    val seq=java.nio.ByteBuffer.wrap(report).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(12).toLong() and 0xffffffffL
                                    if(supportsAmFrames && seq!=lastAmFrame) {
                                        val snapshot=link.remoteCommand('K')
                                        val durations=EdgePreview.ledDurations(snapshot)
                                        lastAmFrame=frameCount(snapshot)
                                        val antenna=if(mode==1) "EXT" else "INT"
                                        val peak=if(mode==1) pair.second else pair.first
                                        val frame=Capture(frequency=frequency,source="Pocket BLE live",
                                            recentPeakDbm=peak,edgePreview=EdgePreview(0,emptyList(),triggerThreshold,peak,durations))
                                            .identifyPrincetonPreview()
                                        if(frame.protocol=="Princeton") {
                                            if(timed && seq==lastAmFrame) dualHistory.attach(DualFrame(data.getInt(20).toLong() and 0xffffffffL,durations))
                                            // Streaming, KAT's decoders read this frame from the AM stream.
                                            if(dualStreams==null) Hub.add(frame.copy(edgePreview=null,pulses=durations.mapIndexed { i,us -> Pulse(i%2==0,us) },
                                                recognition="Dual RX · AM $antenna · measured Princeton PWM"))
                                        }
                                    }
                                }
                            }
                        } finally {
                            runCatching { dualStreams?.close() }
                            runCatching { link.remoteCommand('X') }
                        }
                        return@launch
                    }
                    val (singlePreset,singleFm)=usePresets(listOf(FlipperPresets.single(Hub.settings.value))).first()
                    if(hasPreview) link.configurePreview(if(ledPreview || Hub.settings.value.flipperShowUnknown) triggerThreshold else 0,ledPreview)
                    val startReply=link.remoteCommand('R')
                    check(startReply[5].toInt() and 1!=0){"The remote did not enter RX"}
                    val baseline = frameCount(startReply)
                    Hub.lastFlipperBurst.value=null

                    var last = baseline

                    var pulseBytes=0L

                    val singleStreams=if(streaming) PocketStreams(link,frequency,
                        listOf(singleFm to (if(singleFm) "FM " else "AM ")+Hub.status.value.flipperRxRadio.ifBlank{"INT"}+" · "+singlePreset),::deliver) else null

                    remoteLink = link

                    try {

                        while(isActive) {

                            val requested=pendingHz.getAndSet(0)

                            if(requested!=0L) {

                                try {

                                    val ack=link.remoteTune(requested)
                                    BleHistory.boundary()

                                    savePeak(peaks.finish(),frequency)
                                    val tuned=confirmed(ack)
                                    // The Remote restarted its receiver (and stream) on the new channel. The frames ours
                                    // still held were heard on the old one: they were saved with the new, and Replay sent there.
                                    singleStreams?.restart(tuned)
                                    frequency=tuned
                                    channelRequest=requested

                                    last=frameCount(ack)
                                    rssi.clear()


                                    BleHistory.tuning.value="Confirmed · ${frequency} Hz"
                                    Hub.rememberPocketFrequency(requested)

                                } catch(e:IllegalArgumentException){BleHistory.tuning.value="Tune failed · still ${frequency} Hz";Hub.notice.value=e.message.orEmpty()}

                            }

                            val previousBurst=Hub.lastFlipperBurst.value
                            // Every protocol: what the Remote streamed since the last level poll.
                            singleStreams?.drain(160)
                            val report = link.remoteCommand(if(supportsUnknown) 'U' else if(supportsRssi) 'M' else 'P')
                            if(supportsRssi && report.size>=111 && report[5].toInt() and 1 != 0) {
                                if(rssi.size==64) rssi.removeFirst()
                                rssi.addLast(report[110].toInt())
                            }

                            val flags=report[5].toInt()

                            val antenna=if(flags and 2!=0) "EXT" else "INT"

                            val screen=if(flags and 4!=0) " · Screen off" else ""

                            val count = frameCount(report)
                            if(hasPreview && flags and 0x20 != 0) fetchPreview()
                            if(!hasPreview && supportsRssi && report.size>=111 && flags and 1!=0)
                                savePeak(peaks.read(android.os.SystemClock.elapsedRealtime(),report[110].toInt(),count!=last),frequency)

                            // Manual recording reads the measured PWM frame even without an RSSI trigger.
                            // Not beside a stream, whose frames are recorded as they are decoded: every press counted twice.
                            if(singleStreams==null && ledPreview && count!=last && LedRecording.state.value.active){
                                val data=java.nio.ByteBuffer.wrap(report).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                                val us=List(50){i->data.getShort(10+2*i).toInt() and 65535}
                                val c=Capture(frequency=frequency,source="Pocket BLE live",protocol="Unknown",
                                    edgePreview=EdgePreview(0,emptyList(),triggerThreshold,0,us)).identifyPrincetonPreview()
                                if(c.protocol=="Princeton"){
                                    val pulses=us.mapIndexed{i,t->Pulse(i%2==0,t)}
                                    LedRecording.accept(c.copy(edgePreview=null,pulses=pulses))
                                }
                            }
                            if(ledPreview) last=count
                            if(count != last) {

                                val data=java.nio.ByteBuffer.wrap(report).order(java.nio.ByteOrder.LITTLE_ENDIAN)

                                val pulses=List(50){ i -> Pulse(i%2==0,data.getShort(10+2*i).toInt() and 65535) }

                                if(pulses.any { it.duration_us==0 }) {
                                    Hub.log("Flipper Bluetooth · Incomplete LED frame")
                                    last=count
                                    continue
                                }

                                var word=0

                                for(i in 0 until 48 step 2) {

                                    word=(word shl 1) or (if(pulses[i].duration_us>pulses[i+1].duration_us) 1 else 0)

                                }

                                val ledButton=if(word ushr 4==0x73150) word and 15 else null
                                // Streaming, KAT's decoders read this frame from the stream.
                                if(singleStreams==null) recognizer.flipperReception(pulses,frequency,"Pocket BLE live",
                                    Hub.settings.value.flipperShowUnknown,
                                    "Pocket Remote · 24-bit LED frame · measured pulses",
                                    ledButton,rssi.takeLast(4).maxOrNull())?.let(Hub::add)
                                val skipped=((count-last) and 0xffffffffL)-1
                                if(skipped>0) Hub.log("Flipper Bluetooth · $skipped intervening LED frames unavailable")

                                pulseBytes+=100

                                last=count

                            }

                            BleHistory.link.value=if(flags and 1!=0) "Connected · Remote RX active" else "Connected · Remote idle"
                            if(supportsRssi && flags and 1!=0 && report.size>=111){
                                val frame=Hub.lastFlipperBurst.value.takeIf{it!==previousBurst}?.capture?.takeIf{it.pulses.isNotEmpty() || !it.edgePreview?.ledUs.isNullOrEmpty()}
                                BleHistory.append(report[110].toInt(),frequency,antenna,frame,channelRequest)
                            }
                            // While the Remote transmits, the status says so (PocketBle.transmit restores it).
                            if(!sending) Hub.status.value=RadioStatus(running=flags and 1!=0,device=device.name,radioKind=RadioKind.FLIPPER,

                                frequency=frequency,flipperRxRadio=antenna,flipperPreset=singlePreset,rssiHistory=rssi.toList(),bytes=pulseBytes+2*(singleStreams?.words ?: 0L),
                                message=if(singleStreams!=null) "KAT Pocket Remote · $antenna$screen · every protocol · ${singleStreams.bursts} bursts"
                                    else "KAT Pocket Remote · $antenna$screen · ${(count-baseline) and 0xffffffffL} LED frames")

                            if(singleStreams==null) delay(160)

                        }

                    } finally {

                        runCatching { singleStreams?.close() }
                        savePeak(peaks.finish(),frequency)
                        remoteLink=null

                        if(hasPreview) runCatching {
                            link.remoteCommand('S')
                            fetchPreview()
                        }
                        runCatching { link.remoteCommand('X') }

                    }

                    return@launch

                }

                var status = link.rpc.start()

                var attempts = 0

                while (status != 0 && attempts++ < 24) {

                    delay(350)

                    status = link.rpc.start()

                }

                check(status == 0) { "Return to KAT Home and disconnect the Pocket companion first." }

                remote = true

                delay(250)

                val hello = Wire.Reader(link.rpc.call(1, byteArrayOf())).string()

                check(hello.contains("0.5.")) { "This test requires KAT Pocket 0.5 firmware." }

                val initial = state(link)

                check(initial.flags and 7 == 0) { "Stop the active Flipper radio session first." }

                fun radioName(s:State)=if(s.flags and 8!=0) "EXT" else "INT"
                Hub.status.value=Hub.status.value.copy(flipperRxRadio=radioName(initial))
                awaitReception { Hub.status.value=Hub.status.value.copy(flipperRxRadio=radioName(state(link))) }

                val target = initial.config.copyOf().apply { this[0]=2; this[1]=0; this[2]=0 }

                if (!initial.config.contentEquals(target)) {

                    saved = initial.config

                    link.rpc.call(3, target)

                }

                ensureActive()

                link.rpc.call(30,byteArrayOf(1))

                stream = true

                link.rpc.call(5, byteArrayOf(1))

                started = true
                Hub.lastFlipperBurst.value=null

                delay(180)

                val rxState=state(link)
                check(rxState.flags and 1 != 0) { "Radio did not start." }

                var totalBytes = 0L

                var packets = 0L

                var previous = emptyList<Pulse>()

                var lastTick = -1L

                val recognizer = ProtocolRecognizer()

                while (isActive) {

                    val reply = link.rpc.call(31, byteArrayOf())

                    val r = Wire.Reader(reply)

                    val lost = r.u32()

                    val now = r.u32()

                    val queued = r.u8()

                    if (queued > 0) {

                        val tick = r.u32()

                        val count = r.u8()

                        require(count in 2..72 && r.left() == count*4) { "Invalid LED edge packet" }

                        val edges = List(count) {

                            val t = r.i32()

                            Pulse(t > 0, kotlin.math.abs(t))

                        }

                        val adjacent = lastTick >= 0 && ((tick-lastTick) and 0xffffffffL) <= 150 && previous.lastOrNull()==edges.first()

                        val window = if(adjacent) previous + edges.drop(1) else edges

                        previous = edges

                        lastTick = tick

                        totalBytes += count*4

                        packets++

                        val match = recognizer.identify(window, "AM", 433920000, true)

                        if(match != null && match.bits==24 && match.name.startsWith("Princeton")) {

                            val capture = Capture(time=System.currentTimeMillis()-((now-tick) and 0xffffffffL),

                                frequency=433920000,protocol=match.name,source="Pocket BLE live",pulses=window,

                                recognition=match.evidence).withDecode(match.decode)

                            Hub.add(capture)

                        }

                    }

                    Hub.status.value=RadioStatus(running=true, device=device.name, radioKind=RadioKind.FLIPPER,

                        frequency=433920000,flipperRxRadio=radioName(rxState),bytes=totalBytes,gaps=lost,

                        message="Bluetooth live · $packets pulse packets · $lost dropped")

                    if(queued < 2) delay(90)

                }

            } catch (e: CancellationException) { throw e }

            catch (e: Exception) {
                android.util.Log.w("PocketBle","Receiver session stopped",e)
                // Not for a Disconnect, which cancels the session: whatever it cut short failed for that reason.
                if (isActive) {
                    ConnectedRx.interrupted(app)
                    Hub.notice.value = e.cause?.message ?: e.message ?: "Pocket RPC timed out. Return to Pocket Home and reconnect."
                }
            }

            finally {

                if (stream) runCatching { link.rpc.call(30,byteArrayOf(0)) }

                if (started) runCatching { link.rpc.call(5,byteArrayOf(0)) }

                saved?.let { runCatching { link.rpc.call(3,it) } }

                if (remote) runCatching { link.rpc.call(if (sendingLed) 32 else 18,byteArrayOf()) }

                remoteLink = null
                txLink = null
                link.close()
                // ConnectedBleService ends itself once `active` is false: stopped from here before it had shown its
                // notification, Android closed the app.
                dualAvailable.value=false
                streamCapable.value=null
                txCapable.value=false
                presetCapable.value=false
                dualMode.value=0
                dualHistory.clear()
                linkDbm.value=null
                BleHistory.link.value="Disconnected";BleHistory.boundary();BleHistory.tuning.value=""

                Hub.status.value = RadioStatus()

                ready.value = false

                LedRecording.stop()
                active.value = false

            }

        }

        session = job

        job.start()

    }

    private fun frameCount(report: ByteArray) = java.nio.ByteBuffer.wrap(report).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(6).toLong() and 0xffffffffL



    @Volatile private var sendingLed = false



    suspend fun sendLed(activity: ComponentActivity,capture:Capture) {

        check(dualMode.value==0) { "Stop Dual RX first." }
        check(!sendingLed) { "An LED command is already in progress." }

        check(!Hub.offlineBusy.value) { "Stop IQ analysis first." }

        val device = checkNotNull(selected.value)

        if (standalone) {

            sendingLed=true

            try {

                withContext(Dispatchers.IO) {

                    val frame=capture.pulses.asSequence().windowed(50).firstOrNull { pulses ->

                        pulses.indices.all { i -> pulses[i].level==(i%2==0) && pulses[i].duration_us in 1..30000 } &&

                        pulses.last().duration_us>=3000 && (0 until 24).all { bit ->

                            (pulses[2*bit].duration_us>pulses[2*bit+1].duration_us)==((0x731503 ushr (23-bit)) and 1==1)

                        }

                    } ?: error("No complete measured frame for the paired LED button in this recording.")

                    val data=java.nio.ByteBuffer.allocate(100).order(java.nio.ByteOrder.LITTLE_ENDIAN)

                    frame.forEach { data.putShort(it.duration_us.toShort()) }

                    val live=remoteLink

                    if(live!=null) live.remoteLed(data.array()) else {

                        check(!active.value) { "Wait for the receiver to connect." }

                        val temporary=BleLink(activity.applicationContext)

                        try {

                            temporary.open(device)

                            temporary.remoteCommand('H')

                            temporary.remoteLed(data.array())

                            temporary.remoteCommand('X')

                        } finally { temporary.close() }

                    }

                }

                Hub.notice.value="Flipper completed the LED transmission."

            } finally { sendingLed=false }

            return

        }

        val resumeRx = active.value && Hub.status.value.running

        check(resumeRx || !Hub.status.value.running) { "Stop the other receiver first." }

        sendingLed = true

        try {

            session?.cancelAndJoin()

            withContext(Dispatchers.IO) {

                val link = BleLink(activity.applicationContext)

                val path = "/ext/kat_led_${java.util.UUID.randomUUID()}.sub"

                val file = listOf("Filetype: Flipper SubGhz Key File", "Version: 1",

                    "Frequency: 433920000", "Preset: FuriHalSubGhzPresetOok650Async",

                    "Protocol: Princeton", "Bit: 24", "Key: 00 00 00 00 00 73 15 03",

                    "TE: 125", "Guard_time: 30", "").joinToString("\n")

                var opened = false

                var uploaded = false

                fun command(kind: Int, data: ByteArray, step: String) {

                    val status = link.rpc.rpc(kind, data)

                    check(status == 0) { "$step failed (Flipper status $status)." }

                }

                try {

                    link.open(device)

                    command(11, Wire.cat(Wire.str(1,path), Wire.bytes(2,Wire.str(4,file))), "LED file transfer")

                    uploaded = true

                    val launchRadio = Wire.cat(Wire.str(1,"KAT Radio"),Wire.str(2,"RPC"))

                    var launch = link.rpc.rpc(16,launchRadio)

                    if (resumeRx) repeat(15) {

                        if (launch == 17) { delay(120); launch = link.rpc.rpc(16,launchRadio) }

                    }

                    check(launch != 17) { "Pocket Home or another Flipper app holds the radio launcher. Close it before Bluetooth TX." }

                    check(launch == 0) { "Open KAT Radio failed (Flipper status $launch)." }

                    opened = true

                    var loaded = 21 // KAT Radio registers its RPC handler after loading its plugins.

                    repeat(40) {

                        if (loaded == 21) { delay(150); loaded = link.rpc.rpc(48,Wire.str(1,path)) }

                    }

                    check(loaded == 0) { "Load LED button failed (Flipper status $loaded)." }

                    try {

                        command(49, byteArrayOf(), "Press LED button")

                        delay(120)

                    } finally {

                        command(50, byteArrayOf(), "Release LED button")

                    }

                    delay(300)

                } finally {

                    if (opened) runCatching { link.rpc.rpc(47,byteArrayOf()) }

                    if (uploaded) runCatching { link.rpc.rpc(12,Wire.str(1,path)) }

                    link.close()

                }

            }

            Hub.notice.value = "Flipper confirmed the LED button press and release."

        } finally {

            sendingLed = false

            // As Start RX resumes it: under the background service too, which the session's end stopped.
            if (resumeRx && selected.value == device && !activity.isDestroyed) { start(activity,device); if (keepInBackground(activity)) startGate.complete(Unit) }

        }

    }



    fun stop() { session?.cancel(); opening?.abandon() }

}

