package app.katmobile

import android.app.*
import android.content.*
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import java.io.BufferedOutputStream
import java.io.File

class RadioService:Service() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var job:Job?=null
    private var txJob:Job?=null
    /** Receiving stopped for a transmission and starts again after it: the receiver's end does not stop the service. */
    @Volatile private var pausedForTx=false
    @Volatile private var radio:SdrUsb?=null
    @Volatile private var activeDeviceName=""
    @Volatile private var activeIqFormat=IqFormat.CS8
    @Volatile private var activeSampleRate=2_000_000
    private var wake:PowerManager.WakeLock?=null
    private val fileLock=Any()
    private var recording:BufferedOutputStream?=null
    private var recordFile:File?=null
    private var recorded=0L
    private var recordLimit=0L
    private var lastFrequency=0L
    private var bytes=0L
    /** The Flipper Zero receiving now (its device name): its loop owns the console, so a transmission waits there ([flipperTx]). */
    @Volatile private var flipperReceiving:String?=null
    /** A transmission for the receiving Flipper, sent by its loop between reads. */
    private val flipperTx=java.util.concurrent.atomic.AtomicReference<Hub.TxRequest?>(null)
    /** A probe of a Flipper Zero (Settings, FLIPPER ZERO): its own short session. */
    private var probeJob:Job?=null
    override fun onBind(intent:Intent?)=null
    override fun onCreate(){super.onCreate();Hub.initialize(this);getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("radio","USB radio reception",NotificationManager.IMPORTANCE_LOW))}
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val action=intent?.action
        if(action in FOREGROUND_ACTIONS){
            // Started with startForegroundService: Android requires startForeground() before the
            // service stops, even when the device turns out to be gone (it crashed the app).
            try{startForeground(8,notification())}catch(e:Exception){Hub.notice.value=e.message?:"Reception did not start";if(action=="TX")Hub.pendingTx.set(null);stopIfIdle();return START_NOT_STICKY}
            // Not before the saved session is in: its settings (frequency, gains) and captures are what is used.
            if(Hub.loading.value){Hub.notice.value="The saved session is still opening; try again in a moment";if(action=="TX")Hub.pendingTx.set(null);stopIfIdle();return START_NOT_STICKY}
            val manager=getSystemService(UsbManager::class.java)
            val device=manager.deviceList.values.firstOrNull{
                it.deviceName==intent?.getStringExtra("device")&&when(action){
                    "TX"->HackRfUsb.supported(it)||SdrDevices.isFlipper(it)
                    "PROBE"->SdrDevices.isFlipper(it)
                    else->SdrDevices.supported(it)
                }
            }
            if(device==null||!manager.hasPermission(device)){Hub.notice.value="The USB device is no longer available";if(action=="TX")Hub.pendingTx.set(null);stopIfIdle();return START_NOT_STICKY}
        }else if(!busy()){stopSelf();return START_NOT_STICKY}
        when(action){
            "START"->if(probeJob?.isActive==true)Hub.notice.value="The Flipper Zero is being probed; start reception in a moment" else if(!busy())startReceiver(intent.getStringExtra("device").orEmpty())
            "TX"->transmit(intent.getStringExtra("device").orEmpty())
            "PROBE"->probeFlipper(intent.getStringExtra("device").orEmpty())
            "RECORD"->toggleRecording()
            else->{radio?.stop();job?.cancel();txJob?.cancel();closeRecording();stopSelf()}
        }
        return START_NOT_STICKY
    }
    private fun busy()=job?.isActive==true||txJob?.isActive==true||probeJob?.isActive==true||flipperTx.get()!=null
    private fun stopIfIdle(){if(!busy())stopSelf()}
    /** One transmission (Hub.pendingTx). Receiving pauses for it and resumes, as desktop KAT does with one HackRF. */
    private fun transmit(name:String){
        val request=Hub.pendingTx.getAndSet(null)?:run{stopIfIdle();return}
        TxBand.refusal(request.carrier)?.let{Hub.notice.value=it;Hub.txMessage.value=it;stopIfIdle();return}
        if(txJob?.isActive==true||flipperTx.get()!=null){Hub.notice.value="A transmission is already on air";return}
        if(recording!=null){Hub.notice.value="Stop the IQ recording before transmitting";stopIfIdle();return}
        val flipper=getSystemService(UsbManager::class.java).deviceList.values.firstOrNull{it.deviceName==name&&SdrDevices.isFlipper(it)}
        if(flipper!=null){transmitWithFlipper(flipper,request);return}
        val receiving=job?.isActive==true
        val resumeDevice=activeDeviceName.ifBlank{name}
        txJob=scope.launch{
            Hub.status.update{it.copy(transmitting=true,message="Transmitting ${request.what}…")}
            Hub.txMessage.value="Transmitting ${request.what}…"
            var resume=receiving
            try{
                // The samples first: nothing is keyed until they are ready.
                val iq=NativeTx.iq(request.plan)
                if(receiving){pausedForTx=true;radio?.stop();job?.cancelAndJoin()}
                val manager=getSystemService(UsbManager::class.java)
                val device=manager.deviceList.values.firstOrNull{it.deviceName==name&&HackRfUsb.supported(it)}?:error("HackRF is unavailable")
                val s=Hub.settings.value
                HackRfUsb(manager,device).use{usb->usb.transmit(iq,request.carrier,s.txVga,s.txAmp){!isActive}}
                Hub.transmitted(request)
            }catch(e:CancellationException){resume=false;throw e}
            catch(e:Exception){
                Hub.log("TX failed: ${e.message}")
                Hub.txMessage.value="Transmission failed: ${e.message}"
                Hub.notice.value="Transmission failed: ${e.message}"
            }catch(e:OutOfMemoryError){
                // An Error, not an Exception: it crashed the app (a send near the 10 s cap needs a 40 MB IQ array).
                Hub.log("TX failed: out of memory")
                Hub.txMessage.value="Transmission failed: too long for this phone's memory"
                Hub.notice.value=Hub.txMessage.value
            }finally{
                pausedForTx=false
                Hub.status.update{it.copy(transmitting=false,message=Hub.txMessage.value)}
                // Not after Stop: cancelling the send aborts it with an ordinary exception, not a
                // CancellationException, so `resume` stayed true and reception restarted into a
                // service being destroyed (the UI then stayed on LIVE RX).
                if(resume&&isActive&&scope.isActive)startReceiver(resumeDevice) else if(job?.isActive!=true)stopSelf()
            }
        }
    }
    private fun txStarted(request:Hub.TxRequest){
        Hub.status.update{it.copy(transmitting=true,message="Transmitting ${request.what}…")}
        Hub.txMessage.value="Transmitting ${request.what}…"
    }
    private fun txFailed(e:Exception){
        Hub.log("TX failed: ${e.message}")
        Hub.txMessage.value="Transmission failed: ${e.message}"
        Hub.notice.value="Transmission failed: ${e.message}"
    }
    /**
     * A transmission through a Flipper Zero, as desktop KAT sends one: KAT's core writes it as a RAW
     * .sub on the Flipper's SD card and plays it (`subghz tx_from_file`). When the Flipper is
     * receiving, its loop sends it between reads (receiving pauses and resumes); else a session of
     * its own opens the console for it.
     */
    private fun transmitWithFlipper(device:UsbDevice,request:Hub.TxRequest){
        if(flipperReceiving==device.deviceName&&job?.isActive==true){txStarted(request);flipperTx.set(request);return}
        if(probeJob?.isActive==true){Hub.pendingTx.set(null);Hub.notice.value="The Flipper Zero is being probed; send again in a moment";stopIfIdle();return}
        txJob=scope.launch{
            txStarted(request)
            try{
                val external=Hub.settings.value.flipperExternal
                FlipperUsb(getSystemService(UsbManager::class.java),device).use{usb->NativeFlipper.open(usb).use{session->
                    if(external)useFlipperRadio(session,true)
                    session.transmit(request.plan,request.carrier)
                }}
                Hub.transmitted(request)
            }catch(e:CancellationException){throw e}
            catch(e:Exception){txFailed(e)}
            finally{
                Hub.status.update{it.copy(transmitting=false,message=Hub.txMessage.value)}
                if(job?.isActive!=true)stopSelf()
            }
        }
    }
    /** A transmission the receiving Flipper's loop picked up. */
    private fun sendOnFlipper(session:NativeFlipper.Session,request:Hub.TxRequest){
        try{session.transmit(request.plan,request.carrier);Hub.transmitted(request)}
        catch(e:Exception){txFailed(e)}
        finally{Hub.status.update{it.copy(transmitting=false,message=Hub.txMessage.value)}}
    }
    /** Ask [session] for the external CC1101 (desktop KAT's `flipper_radio = external`); the built-in radio, and why, when the probe fails. Said in a notice. */
    private fun useFlipperRadio(session:NativeFlipper.Session,external:Boolean):NativeFlipper.Radio? =
        try{session.useRadio(external).also{Hub.notice.value="Flipper Zero: ${it.summary}";Hub.log("Flipper Zero radio: ${it.summary}")}}
        catch(e:Exception){Hub.notice.value="Flipper Zero: using the built-in radio (the external one could not be checked: ${e.message})";Hub.log("Flipper Zero radio check failed: ${e.message}");null}
    /** What the Flipper's firmware and radios offer (desktop KAT's `:flipper`), in a short session of its own; not while it receives. Without receiving or sending. */
    private fun probeFlipper(name:String){
        if(flipperReceiving!=null||job?.isActive==true){Hub.notice.value="Stop reception to probe the Flipper Zero";stopIfIdle();return}
        if(txJob?.isActive==true||probeJob?.isActive==true){Hub.notice.value="The Flipper Zero is busy; probe it in a moment";stopIfIdle();return}
        val manager=getSystemService(UsbManager::class.java)
        val device=manager.deviceList.values.firstOrNull{it.deviceName==name&&SdrDevices.isFlipper(it)}
        if(device==null){Hub.notice.value="The Flipper Zero is no longer available";stopIfIdle();return}
        Hub.flipperProbe.value=listOf("Probing the Flipper Zero…")
        probeJob=scope.launch{
            try{
                val radio=FlipperUsb(manager,device).use{usb->NativeFlipper.open(usb).use{it.probe()}}
                Hub.flipperProbe.value=radio.report
                Hub.log("Flipper Zero probe · ${radio.report.joinToString(" · ")}")
            }catch(e:CancellationException){throw e}
            catch(e:Exception){Hub.flipperProbe.value=listOf("The probe failed: ${e.message}");Hub.notice.value="Flipper Zero: ${e.message}"}
            finally{if(job?.isActive!=true&&txJob?.isActive!=true)stopSelf()}
        }
    }
    /**
     * Receive with a Flipper Zero, as desktop KAT does (`src/radio/flipper.rs`): `subghz rx_raw` on
     * its command line streams the CC1101's pulses; KAT's core reads them as they come and cuts each
     * frame its decoders find out of the noise around it, and the frame is listed like an SDR's
     * burst. No IQ, so no spectrum, no level and no recording; no hopping (each retune restarts
     * `rx_raw`); OOK, the firmware's own receive preset.
     */
    private fun startFlipperReceiver(manager:UsbManager,device:UsbDevice){
        val s=Hub.settings.value
        val frequency=s.frequency
        activeDeviceName=device.deviceName
        flipperReceiving=device.deviceName
        lastFrequency=frequency
        Hub.lastRecognized.value=null
        Hub.status.value=RadioStatus(running=true,device=SdrDevices.displayName(device),radioKind=RadioKind.FLIPPER,frequency=frequency,message="Opening the Flipper Zero's console…")
        holdWakeLock()
        job=scope.launch{
            val recognizer=ProtocolRecognizer()
            fun accept(b:NativeFlipper.Burst){
                if(b.pulses.size !in 8..32768||b.pulses.any{it==0||it==Int.MIN_VALUE})return
                // At most 60 s a pulse, as a saved session allows: a longer one (the silence a burst
                // ended on) made the session unreadable at the next start.
                val pulses=b.pulses.map{Pulse(it>0,minOf(kotlin.math.abs(it),60_000_000))}
                val match=recognizer.identify(pulses,"AM",frequency,receiverPath=true)
                if(match==null&&!s.showUnknown)return
                Hub.add(Capture(frequency=frequency,modulation="AM",protocol=match?.name?:"Unknown",source=RadioKind.FLIPPER.label,
                    recognition=listOfNotNull(match?.evidence,"Flipper Zero · rx_raw").joinToString(" · "),pulses=pulses).withDecode(match?.decode.orEmpty()))
            }
            try{
                FlipperUsb(manager,device).use{usb->
                    NativeFlipper.open(usb).use{session->
                        val radio=if(s.flipperExternal)useFlipperRadio(session,true) else null
                        session.startRx(frequency)
                        Hub.status.value=Hub.status.value.copy(firmware=usb.description,
                            message=if(s.hopping)"Reception is active · a Flipper does not hop: ${"%.3f".format(java.util.Locale.US,frequency/1e6)} MHz only" else "Reception is active")
                        Hub.log("Flipper Zero RX opened · ${usb.description} · subghz rx_raw $frequency"+(radio?.let{" · ${it.summary}"}?:""))
                        var refresh=SystemClock.elapsedRealtime();var counted=0L
                        while(isActive){
                            flipperTx.getAndSet(null)?.let{sendOnFlipper(session,it)}
                            val out=session.pump()
                            out.bursts.forEach(::accept)
                            if(out.closed)error(out.error?:"The Flipper's console closed (unplugged?)")
                            out.error?.let{error("Flipper Zero: $it")}
                            val now=SystemClock.elapsedRealtime()
                            if(now-refresh>=200){
                                val total=usb.bytesReceived
                                Hub.status.update{it.copy(bytes=total,bytesPerSecond=(total-counted)*1000/(now-refresh).coerceAtLeast(1))}
                                counted=total;refresh=now
                            }
                        }
                        session.stopRx().bursts.forEach(::accept)
                    }
                }
            }catch(_:CancellationException){}
            catch(e:Exception){Hub.log("RX stopped: ${e.message}");Hub.notice.value=e.message?:"Flipper Zero reception interrupted"}
            finally{
                flipperReceiving=null
                flipperTx.getAndSet(null)?.let{txFailed(IllegalStateException("the Flipper stopped receiving before it was sent"));Hub.status.update{it.copy(transmitting=false)}}
                Hub.status.value=Hub.status.value.copy(running=false,message="Reception stopped",bytesPerSecond=0,recording="")
                releaseWakeLock()
                withContext(NonCancellable){Hub.flush()};if(txJob?.isActive!=true)stopSelf()
            }
        }
    }
    private fun notification():Notification {
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,1,Intent(this,RadioService::class.java).setAction("STOP"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val label=Hub.status.value.radioKind?.label?:"USB"
        return Notification.Builder(this,"radio").setSmallIcon(R.drawable.ic_radio).setContentTitle("KAT Mobile · RX ($label)")
            .setContentText("${"%.3f".format(Hub.status.value.frequency/1e6)} MHz · $label reception")
            .setContentIntent(open).setOngoing(true).addAction(Notification.Action.Builder(null,"Stop",stop).build()).build()
    }
    private fun startReceiver(name:String){
        val manager=getSystemService(UsbManager::class.java)
        val device=manager.deviceList.values.firstOrNull{it.deviceName==name&&SdrDevices.supported(it)}
        val kind=device?.let(SdrDevices::kindOf)
        if(device==null||kind==null||!manager.hasPermission(device)){Hub.notice.value="USB SDR device is unavailable or permission is missing";stopSelf();return}
        if(kind==RadioKind.FLIPPER){startFlipperReceiver(manager,device);return}
        val s=Hub.settings.value
        val rate=if(kind==RadioKind.RTLSDR)s.rtlSampleRate else s.sampleRate
        activeDeviceName=device.deviceName
        activeSampleRate=rate
        activeIqFormat=if(kind==RadioKind.RTLSDR)IqFormat.CU8 else IqFormat.CS8
        Hub.lastRecognized.value=null
        Hub.status.value=RadioStatus(running=true,device=SdrDevices.displayName(device),radioKind=kind,activeSampleRate=rate,frequency=s.frequency,message="Opening ${kind.label} USB reception…")
        holdWakeLock()
        job=scope.launch {
            var engine:ReceivePipeline?=null
            try{
                SdrDevices.open(manager,device).use{usb->
                    radio=usb
                    val usbRate=usb.sampleRate(s)
                    val iqFormat=usb.iqFormat
                    val displayWindow=SpectrumWindow(iqFormat.unsigned)
                    activeSampleRate=usbRate
                    activeIqFormat=iqFormat
                    val hopFrequencies=if(s.hopping)s.frequencies()else emptyList()
                    lastFrequency=hopFrequencies.firstOrNull()?:s.frequency
                    val center=Wire.liveCenter(lastFrequency,usbRate);usb.configure(s,center)
                    engine=ReceivePipeline(s.copy(sampleRate=usbRate,frequency=lastFrequency),(lastFrequency-center).toDouble(),iqFormat,usb.kind.label,Hub::add)
                    Hub.status.value=Hub.status.value.copy(radioKind=usb.kind,activeSampleRate=usbRate,firmware=usb.description,frequency=lastFrequency,hopIndex=if(s.hopping)1 else 0,hopTotal=hopFrequencies.size,hopSwitches=0,message="Reception is active")
                    Hub.log("${usb.kind.label} USB RX opened · ${usb.description} · $usbRate S/s · ${iqFormat.label} · KAT LO $center Hz")
                    bytes=0L;var intervalBytes=0L;var refresh=SystemClock.elapsedRealtime()
                    val pendingFrequency=java.util.concurrent.atomic.AtomicReference<Long?>(null)
                    val switching=java.util.concurrent.atomic.AtomicBoolean(false)
                    coroutineScope {
                        val hopper=if(s.hopping)launch(Dispatchers.Default){
                            val schedule=HopSchedule(hopFrequencies,s.hopDwellMs,SystemClock.elapsedRealtime())
                            runHopTimer(schedule,SystemClock::elapsedRealtime){hop->
                                ensureActive()
                                switching.set(true)
                                try{
                                    val nextFrequency=hop.frequency
                                    val nextCenter=Wire.liveCenter(nextFrequency,usbRate)
                                    // The hardware timer does not wait for IQ or a detected signal.
                                    usb.tune(nextCenter)
                                    pendingFrequency.set(nextFrequency)
                                    Hub.status.update{it.copy(frequency=nextFrequency,hopIndex=hop.index+1,hopTotal=hop.frequencies.size,hopSwitches=hop.switches)}
                                }finally{switching.set(false)}
                            }
                        }else null
                        try{
                            usb.read(hopping=s.hopping)receive@{chunk,n,generation->
                                ensureActive()
                                Hub.manualTune.getAndSet(null)?.let{target->
                                    synchronized(fileLock){
                                        if(s.hopping||recording!=null)Hub.notice.value="Stop hopping or IQ recording before tuning"
                                        else{
                                            usb.tune(Wire.liveCenter(target,usbRate));pendingFrequency.set(target);lastFrequency=target
                                            Hub.settings.update{it.copy(frequency=target)}
                                            Hub.status.update{it.copy(frequency=target)}
                                            Hub.persist()
                                        }
                                    }
                                }
                                if(switching.get()||!usb.isCurrentGeneration(generation))return@receive
                                pendingFrequency.getAndSet(null)?.let{target->
                                    // Only this RX thread owns the decoder; the timer never waits for it.
                                    engine!!.flush()
                                    lastFrequency=target
                                    displayWindow.clear()
                                    val targetCenter=Wire.liveCenter(target,usbRate)
                                    engine=ReceivePipeline(s.copy(sampleRate=usbRate,frequency=target),(target-targetCenter).toDouble(),iqFormat,usb.kind.label,Hub::add)
                                }
                                if(switching.get()||!usb.isCurrentGeneration(generation))return@receive
                                bytes+=n;intervalBytes+=n
                                    synchronized(fileLock){recording?.let{out->
                                        if(recorded+n>recordLimit||recordFile!!.usableSpace<100L*1024*1024){closeRecording();Hub.notice.value="IQ recording stopped: quota or low storage"}
                                        else{out.write(chunk,0,n);recorded+=n}
                                    }}
                                    displayWindow.observe(chunk,n)
                                    engine!!.process(chunk,n)
                                    val now=SystemClock.elapsedRealtime()
                                    if(now-refresh>=200){
                                        val rateBps=intervalBytes*1000/(now-refresh).coerceAtLeast(1)
                                        // Hop owns frequency/status fields, so an in-flight block cannot overwrite them.
                                        val power=engine!!.powerDb;val spectrum=displayWindow.finish()
                                        Hub.status.update{it.copy(bytes=bytes,bytesPerSecond=rateBps,
                                            powerDb=power,spectrum=spectrum,spectrumCenter=Wire.liveCenter(lastFrequency,usbRate),recording=recordFile?.name.orEmpty(),recordingBytes=recorded)}
                                        refresh=now;intervalBytes=0
                                    }
                            }
                        }finally{withContext(NonCancellable){hopper?.cancelAndJoin()}}
                    }
                }
            }catch(_:CancellationException){}
            catch(e:Exception){Hub.log("RX stopped: ${e.message}");Hub.notice.value=e.message?:"USB reception interrupted"}
            finally{
                Hub.manualTune.set(null);runCatching{engine?.flush()}.onFailure{Hub.log("KAT DSP finalization: ${it.message}")};engine?.close();radio=null;closeRecording();Hub.status.value=Hub.status.value.copy(running=false,message="Reception stopped",bytesPerSecond=0,recording="")
                releaseWakeLock()
                withContext(NonCancellable){Hub.flush()};if(!pausedForTx)stopSelf()
            }
        }
    }
    private fun toggleRecording(){
        try{synchronized(fileLock){
            if(recording!=null){closeRecording();return}
            check(Hub.status.value.running){"Start reception first"}
            check(Hub.status.value.radioKind!=RadioKind.FLIPPER){"A Flipper Zero gives pulses, not IQ: recording needs a HackRF or an RTL-SDR"}
            val s=Hub.settings.value;check(!s.hopping){"Disable Hop before IQ recording; recordings require a fixed frequency"}
            val dir=File(getExternalFilesDir(null),"recordings").apply{mkdirs()}
            check(dir.usableSpace>100L*1024*1024){"Not enough storage"}
            check(dir.listFiles().orEmpty().sumOf{it.length()}<s.recordingQuotaMb*1024L*1024L){"IQ quota reached; delete or export old recordings"}
            recordLimit=s.recordingQuotaMb*1024L*1024L-dir.listFiles().orEmpty().sumOf{it.length()}
            val iq=activeIqFormat
            val rate=activeSampleRate
            val center=Wire.liveCenter(lastFrequency,rate)
            val file=File(dir,"kat_${center}Hz_${rate}sps_rx${lastFrequency}Hz_${System.currentTimeMillis()}.${iq.extension}")
            recorded=0;recordFile=file;recording=file.outputStream().buffered(256*1024)
            val metadata=StateFormat.gson.toJsonTree(s).asJsonObject.apply{addProperty("center_frequency",center);addProperty("target_frequency",lastFrequency);addProperty("sample_rate",rate);addProperty("input_offset_hz",lastFrequency-center);addProperty("iq_format",iq.label)}
            File(dir,file.name+".json").writeText(StateFormat.gson.toJson(metadata))
            Hub.status.value=Hub.status.value.copy(recording=file.name);Hub.log("IQ recording (${iq.label}): ${file.name}")
        }}catch(e:Exception){Hub.notice.value=e.message?:"Recording did not start"}
    }
    private fun closeRecording(){synchronized(fileLock){runCatching{recording?.close()};if(recordFile!=null)Hub.log("IQ recording complete · $recorded bytes");recording=null;recordFile=null;Hub.status.value=Hub.status.value.copy(recording="")}}
    /** One wake lock while receiving: each start (and each resume after a HackRF transmission) took a new 24 h lock without releasing the last, and they stayed held once the app was idle. */
    private fun holdWakeLock(){releaseWakeLock();wake=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"KAT:rx").apply{acquire(24*60*60*1000L)}}
    private fun releaseWakeLock(){wake?.let{if(it.isHeld)it.release()};wake=null}
    override fun onDestroy(){radio?.stop();job?.cancel();scope.cancel();closeRecording();releaseWakeLock();super.onDestroy()}
    companion object {
        /** The actions that start foreground work. STOP and RECORD only act on a running service: sent with startForegroundService, a new instance for them would have to call startForeground() or Android crashes the app (a second tap on Stop while reception winds down did). */
        private val FOREGROUND_ACTIONS=setOf("START","TX","PROBE")
        fun action(context:Context,action:String,device:String=""){
            val intent=Intent(context,RadioService::class.java).setAction(action).putExtra("device",device)
            if(action in FOREGROUND_ACTIONS)context.startForegroundService(intent) else context.startService(intent)
        }
    }
}
