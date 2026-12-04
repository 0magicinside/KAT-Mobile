package app.katmobile

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object Hub {
    val settings=MutableStateFlow(RadioSettings())
    val captures=MutableStateFlow<List<Capture>>(emptyList())
    // Session-only monitoring: never substitute a duplicate for the archived waveform.
    val detections=kotlinx.coroutines.flow.MutableSharedFlow<Boolean>(extraBufferCapacity=32,onBufferOverflow=kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    val manualTune=java.util.concurrent.atomic.AtomicReference<Long?>(null)
    val lastHeard=MutableStateFlow<Map<String,Long>>(emptyMap())
    val lastRecognized=MutableStateFlow<Capture?>(null)
    val latestReception=MutableStateFlow<Capture?>(null)
    val status=MutableStateFlow(RadioStatus())
    val logs=MutableStateFlow<List<String>>(emptyList())
    val notice=MutableStateFlow("")
    val offlineBusy=MutableStateFlow(false)
    /** A transmission for the radio service: the capture, what it sends, and KAT's plan of it. */
    data class TxRequest(val captureId:String,val what:String,val carrier:Long,val plan:TxPlan)
    val pendingTx=java.util.concurrent.atomic.AtomicReference<TxRequest?>(null)
    /** The last transmission's result, for the signal details. */
    val txMessage=MutableStateFlow("")
    /** The last Flipper Zero probe's lines (Settings, FLIPPER ZERO). */
    val flipperProbe=MutableStateFlow<List<String>>(emptyList())
    internal var library:SignalLibrary?=null
        private set
    private var vault:Vault?=null
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var pending:Job?=null
    private val writer=Mutex()
    private var removed:List<Capture> = emptyList()
    private var readable=true
    private var analysis:Job?=null
    /** The saved session is being read (decrypted and parsed off the main thread at start); the app shows
     * that it is opening it, and nothing is saved over it meanwhile. */
    val loading=MutableStateFlow(false)
    private var load:Job?=null
    /** Bumped by [restore]: a load that ends after a restore does not replace what was restored. */
    private var generation=0
    /** A save asked for while loading, written once the load is in. */
    private var saveWhenLoaded=false
    private fun bounded(items:List<Capture>):List<Capture>{
        var pulseCount=0;var metadataSize=0
        return items.asReversed().take(settings.value.maxCaptures).takeWhile{c->
            pulseCount+=c.pulses.size;metadataSize+=c.metadata.length
            pulseCount<=200_000&&metadataSize<=4*1024*1024
        }.asReversed()
    }
    @Synchronized fun initialize(context:Context){
        if(vault!=null)return
        val v=Vault(context.applicationContext);vault=v
        library=SignalLibrary(context.applicationContext)
        startLoad({v.load().also{state->runCatching{library?.migrate(state.captures)}.onFailure{notice.value="Signal library could not be opened: "+it.message}}},v::keepAside)
    }
    /** Read the saved session on a worker thread: on the main thread, the Keystore's AES-GCM and up to 32 MB of
     * JSON held the first screen for seconds on a full session, long enough for Android to report the app as not
     * responding. Saves wait for it (one written before it would replace the saved session with a part of it), and
     * what arrived meanwhile is kept after the saved captures; a [restore] meanwhile wins over the file. */
    @Synchronized internal fun startLoad(read:()->Saved,keepAside:()->String?){
        loading.value=true
        val started=generation
        load=scope.launch{
            val result=runCatching{read()}
            synchronized(this@Hub){
                result.onSuccess{
                    if(generation==started){
                        settings.value=it.settings
                        captures.value=bounded(it.captures.takeLast(it.settings.maxCaptures)+captures.value)
                    }
                }.onFailure{e->
                    // Kept aside, saving goes on: with `readable` false for good, every later save was dropped while the app said "Settings saved".
                    val kept=runCatching{keepAside()}.getOrNull()
                    if(kept!=null)notice.value="The saved session could not be read (${e.message}). It is kept as $kept in the app's files; new captures are saved again."
                    else{readable=false;notice.value="The saved session could not be read. The original is preserved; export it before resetting."}
                }
                loading.value=false
                if(saveWhenLoaded){saveWhenLoaded=false;persist()}
            }
        }
    }
    /** Until the saved session is in (or could not be read). */
    suspend fun awaitLoaded(){load?.join()}
    @Synchronized fun clearLog(){logs.value=emptyList()}
    @Synchronized fun log(text:String){logs.value=(logs.value+"${java.text.SimpleDateFormat("HH:mm:ss",java.util.Locale.US).format(java.util.Date())} $text").takeLast(200)}
    @Synchronized fun configure(s:RadioSettings){check(!loading.value){"The saved session is still opening"};check(!status.value.running&&!offlineBusy.value){"Stop reception or analysis before changing settings"};s.validate();settings.value=s;persist()}
    @Synchronized fun add(c:Capture){
        val identity=c.identity
        val same=captures.value.lastOrNull{it.frequency==c.frequency&&it.modulation==c.modulation&&it.identity==identity}
        // A repeat counts on the first reception, whose pulses the entry keeps: its measurement (SNR, offset) stays with them.
        if(same!=null&&(settings.value.ignoreDuplicates||c.time-same.time<500)){
            captures.value=captures.value.map{if(it.id==same.id)it.copy(repeats=it.repeats+1,
                protocol=if(c.protocol!="Unknown")c.protocol else it.protocol,recognition=it.recognition.ifBlank{c.recognition},offsetHz=it.offsetHz?:c.offsetHz)
                .let{merged->if(merged.decode.isBlank())merged.withDecode(c.decode)else merged} else it}
            // The panel shows the entry the repeat joined, so a send from it reaches that entry. It showed the
            // repeat's own copy, whose id is in no list: the frame sent was dropped, and "Send next code" sent the
            // same code again, which a car ignores.
            latestReception.value=captures.value.firstOrNull{it.id==same.id}?:c
        }else{
            captures.value=bounded(captures.value+c)
            latestReception.value=c
        }
        latestReception.value?.let{entry->runCatching{library?.put(entry,c.time)}.onFailure{notice.value="Signal not saved to library: "+it.message}}
        if(!offlineBusy.value){
            val entry=latestReception.value
            if(entry!=null){
                val liveReading=entry.copy(time=c.time,offsetHz=c.offsetHz)
                    latestReception.value=liveReading
                    if(entry.protocol.isNotBlank()&&!entry.protocol.equals("Unknown",true))lastRecognized.value=liveReading
                val times=lastHeard.value
                lastHeard.value=(if(times.size>=settings.value.maxCaptures)captures.value.mapNotNull{item->times[item.id]?.let{item.id to it}}.toMap() else times)+(entry.id to c.time)
                detections.tryEmit(c.repeats==1 && entry.id==c.id && same==null)
            }
        }
        if(settings.value.autosave)persist()
    }
    /** A transmission went out. A rolling code's capture keeps the frame sent (desktop KAT's `store_sent_frame`), so the next press sends the code after. */
    @Synchronized fun transmitted(r:TxRequest){
        val sent=r.plan.sent
        if(sent!=null){
            captures.value=captures.value.map{if(it.id==r.captureId)it.withDecode(sent.toString())else it}
            // The panel too when it shows that entry: it is sent from as well.
            if(latestReception.value?.id==r.captureId)captures.value.firstOrNull{it.id==r.captureId}?.let{latestReception.value=it}
        }
        val counter=sent?.get("counter")?.takeIf{it.isJsonPrimitive}?.asLong?.let{" · counter %04X".format(java.util.Locale.US,it)}.orEmpty()
        txMessage.value="Sent ${r.what}$counter · ${r.plan.modulation} · ${"%.3f".format(java.util.Locale.US,r.carrier/1e6)} MHz"
        log(txMessage.value)
        persist()
    }
    @Synchronized fun delete(ids:Set<String>,all:Boolean=false){library?.hide(if(all)null else ids);if(all||lastRecognized.value?.id in ids)lastRecognized.value=null;removed=captures.value.filter{it.id in ids};captures.value=captures.value.filterNot{it.id in ids};persist()}
    @Synchronized fun undo(){library?.hide(null,true);captures.value=bounded((captures.value+removed).distinctBy{it.id}.sortedBy{it.time});removed=emptyList();persist()}
    @Synchronized fun persist(){
        if(!readable)return
        // Never over a session still being read: once it is in.
        if(loading.value){saveWhenLoaded=true;return}
        pending?.cancel();val snapshot=Saved(settings.value,captures.value.toList())
        pending=scope.launch{delay(250);writer.withLock{runCatching{vault?.save(snapshot)}.onFailure{notice.value="Could not save: ${it.message}"}}}
    }
    /** The last save, waited for (end of reception). A failure is a notice, as in [persist]: it used to throw out of the receive job and crash the app (storage full, Keystore failure). */
    suspend fun flush(){load?.join();pending?.join();writer.withLock{if(readable)runCatching{vault?.save(Saved(settings.value,captures.value))}.onFailure{notice.value="Could not save: ${it.message}"}}}
    @Synchronized fun importCapture(c:Capture){
        // Imported metadata is kept as supplied; raw pulses never replace its saved counter.
        library?.put(c);captures.value=bounded(captures.value+c);persist()
    }
    @Synchronized fun restore(state:Saved){check(!status.value.running&&!offlineBusy.value){"Stop reception or the IQ analysis before importing a session"};state.settings.validate();library?.replace(state.captures);generation++;settings.value=state.settings;captures.value=bounded(state.captures);latestReception.value=null;lastRecognized.value=null;persist()}
    fun cancelAnalysis(){analysis?.cancel()}
    fun analyze(context:Context,uri:android.net.Uri){
        check(!status.value.running&&!offlineBusy.value){"Reception or analysis is already running"}
        offlineBusy.value=true
        analysis=scope.launch{
            val batch=java.util.UUID.randomUUID().toString();var complete=false
            val s=settings.value;var receiver:ReceivePipeline?=null
            try{
                val name=context.contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())it.getString(0)else""}.orEmpty().ifBlank{uri.lastPathSegment.orEmpty()}
                // 16-bit files too (a PortaPack .C16): read as 8-bit they analyzed to garbage, reported as complete.
                require(listOf(".cf32",".c16",".cs16").none{name.endsWith(it,true)}){"This version analyzes 8-bit IQ files (CS8, CU8, a PortaPack .C8)"}
                val unsigned=name.endsWith(".cu8",true)
                val iqFormat=if(unsigned)IqFormat.CU8 else IqFormat.CS8
                val spec=StateFormat.iqSpec(name,s)
                val counts=mutableMapOf<String,Int>();val measurements=mutableMapOf<String,SignalMeasurement>();var totalBytes=0L
                val engine=ReceivePipeline(s.copy(sampleRate=spec.rate,frequency=spec.target),spec.offsetHz,iqFormat,"IQ file"){c->library?.put(c,heard=totalBytes*500/spec.rate,collection=batch);counts[c.protocol]=(counts[c.protocol]?:0)+1;measurements[c.protocol]=SignalMeasurement(c.heardFrequency,c.modulation,c.pulses.size,c.durationUs);add(c)};receiver=engine
                status.value=RadioStatus(device="IQ file",activeSampleRate=spec.rate,frequency=engine.frequency,message="Analyzing: $name")
                context.contentResolver.openInputStream(uri)!!.use{input->
                    val buffer=ByteArray(32768);var carry=0;var read=0L;var refreshed=0L
                    while(true){ensureActive();val n=input.read(buffer,carry,buffer.size-carry);if(n<0){require(carry==0){"The IQ file contains an incomplete sample pair"};break}
                        val all=n+carry;val length=all and -2;val odd=if(all%2==1)buffer[all-1]else 0.toByte()
                        read+=length;totalBytes=read;engine.process(buffer,length)
                        if(System.currentTimeMillis()-refreshed>200){status.value=status.value.copy(bytes=read,powerDb=engine.powerDb,spectrumCenter=spec.target-spec.offsetHz.toLong(),spectrum=Spectrum.fft(buffer,length,unsigned));refreshed=System.currentTimeMillis()}
                        carry=all%2;if(carry==1)buffer[0]=odd
                    }
                };engine.flush();val previous=AnalysisHistory.read(context,uri)?.collection;AnalysisHistory.save(context,uri,AnalysisResult(name,totalBytes,spec.rate,spec.target,counts.toMap(),measurements.toMap(),batch,true));complete=true;previous?.let{library?.drop(it)};log("IQ analysis complete");status.value=status.value.copy(message="IQ analysis is complete")
            }catch(_:CancellationException){log("IQ analysis canceled")}
            catch(e:Exception){notice.value=e.message?:"Could not read the IQ file"}
            finally{if(!complete)runCatching{library?.drop(batch)};receiver?.close();offlineBusy.value=false;persist()}
        }
    }
}
