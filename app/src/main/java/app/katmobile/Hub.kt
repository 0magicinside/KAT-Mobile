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
    val detections=kotlinx.coroutines.flow.MutableSharedFlow<Detection>(extraBufferCapacity=32,onBufferOverflow=kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    val manualTune=java.util.concurrent.atomic.AtomicReference<Long?>(null)
    val lastHeard=MutableStateFlow<Map<String,Long>>(emptyMap())
    val lastRecognized=MutableStateFlow<Capture?>(null)
    data class LiveBurst(val capture:Capture,val receivedAt:Long)
    val lastFlipperBurst=MutableStateFlow<LiveBurst?>(null)
    val latestReception=MutableStateFlow<Capture?>(null)
    val finishedIq = MutableStateFlow<java.io.File?>(null)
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
    val verifiedFlipperUsb = MutableStateFlow<String?>(null)
    val usbModuleFound=MutableStateFlow<Boolean?>(null)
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
    /** The newest of [items] the session holds. One too large by itself is left out alone: the list ended at it,
     * so an imported .fob with 4 MB of raw IQ emptied the whole session (it is in the library: [importCapture]). */
    private fun bounded(items:List<Capture>):List<Capture>{
        var pulseCount=0;var metadataSize=0
        return items.asReversed().take(settings.value.maxCaptures).filter{it.pulses.size<=200_000&&it.metadata.length<=4*1024*1024}.takeWhile{c->
            pulseCount+=c.pulses.size;metadataSize+=c.metadata.length
            pulseCount<=200_000&&metadataSize<=4*1024*1024
        }.asReversed()
    }
    internal suspend fun closeForLock() {
        load?.join()
        pending?.cancelAndJoin()
        writer.withLock {
            synchronized(this@Hub) {
                if (readable) vault?.save(Saved(settings.value,captures.value))
                library?.close()
                library=null; vault=null
                captures.value=emptyList(); settings.value=RadioSettings()
                latestReception.value=null; lastRecognized.value=null; lastFlipperBurst.value=null
                lastHeard.value=emptyMap(); removed=emptyList(); finishedIq.value=null
                logs.value=emptyList(); notice.value=""; txMessage.value=""
                status.value=RadioStatus(); flipperProbe.value=emptyList()
                verifiedFlipperUsb.value=null
                generation++; readable=true; saveWhenLoaded=false
            }
        }
    }
    @Synchronized fun initialize(context:Context, unlocked:Boolean=false){
        if (!unlocked && AppLock.blocked(context)) return
        if(vault!=null)return
        // The core's key folder: where key recovery saves and reads the user's recovered keys.
        runCatching{val dir=java.io.File(context.applicationContext.filesDir,"kat").apply{mkdirs()};log(NativeDecoder.setConfigDir(dir.absolutePath))}
        // A key recovery the last process did not finish (the app closed during it): reported, and
        // the GPU kept off if it was searching on it.
        runCatching{KeyRecovery.checkLastRun(context)}
        val v=Vault(context.applicationContext);vault=v
        library=SignalLibrary(context.applicationContext)
        RxHealth.watch(scope)
        FlipperReports.init(context)
        LocationTag.init(context)
        startLoad({v.load().let { it.copy(captures=it.captures.map(Capture::identifyPrincetonPreview)) }.also{state->runCatching{library?.migrate(state.captures)}.onFailure{notice.value="Signal library could not be opened: "+it.message}}},v::keepAside)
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
    /** Re-decode the captures in [ids] from their pulses after key recovery saved a key: the core's
     * keystore now holds it, so they decode as a fresh reception would (a KeeLoq (Unknown) becomes
     * KeeLoq (BF_…), a HiTag2 or JLR fob becomes sendable). Captures without pulses are left as they are. */
    @Synchronized fun redecodeCaptures(ids:Set<String>){
        if(ids.isEmpty())return
        val changed=mutableListOf<Capture>()
        captures.value=captures.value.map{c->
            if(c.id !in ids || c.pulses.isEmpty())c
            else NativeDecoder.identify(c.pulses,c.frequency,c.modulation)?.takeIf{it.decode.isNotBlank()}
                ?.let{rec->c.copy(protocol=rec.name.substringBefore(" + "),recognition=rec.evidence).withDecode(rec.decode).also(changed::add)}?:c
        }
        refreshLibrary(changed)
        persist()
    }
    /** The library's copies of [changed] too: Signals went on listing the remote under its name before the key
     * was found, and a group export held a counter already sent. */
    private fun refreshLibrary(changed:List<Capture>){
        if(changed.isNotEmpty())runCatching{library?.refresh(changed)}.onFailure{notice.value="Signal not saved to library: "+it.message}
    }
    @Synchronized fun rememberPocketFrequency(hz:Long){settings.value=settings.value.copy(frequency=hz);persist()}
    @Synchronized fun configure(s:RadioSettings){check(!loading.value){"The saved session is still opening"};check(!status.value.running&&!offlineBusy.value){"Stop reception or analysis before changing settings"};s.validate();settings.value=s;persist()}
    @Synchronized fun add(incoming:Capture, keySearch:Boolean=true){
        // Tag a live reception with where it was heard, when location tagging is on (Settings).
        // Imports and IQ files keep the location of their file (a recording analysed at home was not heard
        // there); rf-peak previews are not stamped.
        val c=if(incoming.location==null && !incoming.source.contains("import",ignoreCase=true) && incoming.source!="IQ file" && incoming.rfPeak==null && incoming.edgePreview==null)
            LocationTag.current()?.let{incoming.copy(location=it)}?:incoming else incoming
        // An undecrypted PSA (TEA) frame waits for PSA's key search ([KeySearch]) and joins the list
        // when it ends. Without the search (Settings): a listed PSA frame joins undecrypted and an
        // unchecked one is dropped, as desktop KAT does without `autobf`.
        // A non-PSA capture joins the list now; a Fiat V1 one also has its saved key re-fit to the
        // counter's epoch if it has drifted past a wrap, so it resolves without "Recover key" ([KeyRecovery.autoRefit]).
        val need=KeySearch.need(c.decode)?:return run{ addListed(c); KeyRecovery.autoRefit(c, captures.value) }
        fun undecrypted(why:String)=c.copy(recognition=c.recognition.replace("Key search pending",why))
        if(!keySearch||!settings.value.psaKeySearch)return if(need.unchecked)Unit else addListed(undecrypted(if(keySearch)"key search off" else "no key search in Dual / Triple RX"))
        when(val known=KeySearch.known(need)){
            is KeySearch.Outcome.Recovered->return add(c.withKey(known))
            is KeySearch.Outcome.NotFound->return if(need.unchecked)Unit else addListed(c.withoutKey(known))
            null->{}
        }
        val fresh=!KeySearch.waiting(need)
        val queued=KeySearch.submit(need,c.decode){outcome->
            when(outcome){
                is KeySearch.Outcome.Recovered->{val found=c.withKey(outcome);add(found);log("PSA key found · ${outcome.label} · serial ${found.serial}")}
                is KeySearch.Outcome.NotFound->if(!need.unchecked)addListed(c.withoutKey(outcome))
            }
        }
        if(queued&&fresh)log("PSA frame · searching its key (${KeySearch.searching.value} waiting)")
        // Too many frames wait already (a burst of noise): an unchecked one is dropped, a listed one joins undecrypted.
        if(!queued&&!need.unchecked)addListed(undecrypted("key search skipped: too many waiting"))
    }
    /** A capture from Dual / Triple RX: as [add] — location tag, PSA noise filtering, the Fiat V1
     * epoch re-fit — but without PSA's key search, which runs on every core for seconds and would
     * starve the parallel decoders; a frame that needs one is handled as with the search off. */
    @Synchronized internal fun addParallel(c:Capture) = add(c, keySearch=false)

    /** [c] into the list ([add] once PSA's key search, if any, has ended). */

    @Synchronized private fun addListed(c:Capture){
        val name=c.protocol.trim()
        val newProtocol = !offlineBusy.value && captures.value.none { it.protocol.trim().equals(name,true) } &&
            runCatching { library?.hasProtocol(name) != true }.getOrDefault(false)
        val identity=c.identity
        val same=captures.value.lastOrNull{it.sameReceptionAs(c,identity)}
        // A repeat counts on the first reception, whose pulses the entry keeps: its measurement (SNR, offset) stays with them.
        // Within half a second of the last one heard, as desktop KAT: counted from the first, a held button was a new entry every 500 ms.
        if(same!=null&&(settings.value.ignoreDuplicates||c.time-(lastHeard.value[same.id]?:same.time)<500)){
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
        latestReception.value?.let{entry->runCatching{library?.record(entry,c)}.onFailure{notice.value="Signal not saved to library: "+it.message}}
        if(c.source=="Pocket BLE live" || c.source==RadioKind.FLIPPER.label) {
            if(!offlineBusy.value) FlipperReports.accept(c)
            if(c.edgePreview==null) LedRecording.accept(c)
            lastFlipperBurst.value=LiveBurst(c.copy(id=latestReception.value?.id ?: c.id,repeats=latestReception.value?.repeats ?: c.repeats),android.os.SystemClock.elapsedRealtime())
            log("Flipper · "+captureSource(c)+" · "+c.protocol+" · "+(c.edgePreview?.let{"transition preview · ${it.peak} dBm"} ?: c.rfPeak?.let{"peak ${it.peakDbm} dBm"} ?: "${c.pulses.size} pulses"))
        }
        if(!offlineBusy.value){
            val entry=latestReception.value
            if(entry!=null){
                val liveReading=entry.copy(time=c.time,offsetHz=c.offsetHz)
                    latestReception.value=liveReading
                    if(entry.protocol.isNotBlank()&&!entry.protocol.equals("Unknown",true))lastRecognized.value=liveReading
                val times=lastHeard.value
                lastHeard.value=(if(times.size>=settings.value.maxCaptures)captures.value.mapNotNull{item->times[item.id]?.let{item.id to it}}.toMap() else times)+(entry.id to c.time)
                detections.tryEmit(Detection(c.source,newProtocol))
            }
        }
        if(settings.value.autosave)persist()
    }
    /** A transmission went out. A rolling code's capture keeps the frame sent (desktop KAT's `store_sent_frame`), so the next press sends the code after. */
    @Synchronized fun transmitted(r:TxRequest){
        val sent=r.plan.sent
        if(sent!=null){
            captures.value=captures.value.map{if(it.id==r.captureId)it.withDecode(sent.toString())else it}
            refreshLibrary(captures.value.filter{it.id==r.captureId})
            // The panel too when it shows that entry: it is sent from as well.
            if(latestReception.value?.id==r.captureId)captures.value.firstOrNull{it.id==r.captureId}?.let{latestReception.value=it}
        }
        val counter=sent?.get("counter")?.takeIf{it.isJsonPrimitive}?.asLong?.let{" · counter %04X".format(java.util.Locale.US,it)}.orEmpty()
        txMessage.value="Sent ${r.what}$counter · ${r.plan.modulation} · ${"%.3f".format(java.util.Locale.US,r.carrier/1e6)} MHz"
        log(txMessage.value)
        persist()
    }
    @Synchronized internal fun deleteGroup(row:LibraryRow) {
        val members=library?.liveGroup(row.protocol) ?: return
        if(members.size!=row.count || members.values.sum()!=row.hits){
            notice.value="Group changed. Review it and try again."
            return
        }
        delete(members.keys)
    }

    @Synchronized internal fun deleteReception(id:String,seq:Long):Capture? {
        val db=requireNotNull(library)
        val before=requireNotNull(db.get(id))
        if(before.repeats<=1){
            requireNotNull(db.receipt(id,seq))
            delete(setOf(id))
            return null
        }
        val (updated,heard)=db.removeRepeat(id,seq)
        captures.value=captures.value.map{if(it.id==id)it.copy(repeats=updated.repeats) else it}
        if(id in lastHeard.value) lastHeard.value=lastHeard.value+(id to heard)
        if(lastFlipperBurst.value?.capture?.id==id)lastFlipperBurst.value=null
        refreshLatest(setOf(id),false)
        persist()
        return updated
    }

    private var removedTimes = emptyMap<String,Long>()
    @Synchronized fun delete(ids:Set<String>,all:Boolean=false) {
        val targets = if (all) captures.value.mapTo(mutableSetOf()) { it.id } else ids
        library?.hide(if (all) null else targets)
        removed = captures.value.filter { it.id in targets }
        removedTimes = lastHeard.value.filterKeys { all || it in targets }
        captures.value = if (all) emptyList() else captures.value.filterNot { it.id in targets }
        lastHeard.value = if (all) emptyMap() else lastHeard.value - targets
        refreshLatest(targets,all)
        persist()
    }
    private fun refreshLatest(targets:Set<String>,all:Boolean){
        fun newest(knownOnly:Boolean):Capture? {
            val times = lastHeard.value
            val entry = captures.value.filter { !knownOnly || it.protocol.isNotBlank() && !it.protocol.equals("Unknown",true) }
                .maxByOrNull { times[it.id] ?: it.time } ?: return null
            return entry.copy(time=times[entry.id] ?: entry.time)
        }
        if (all || lastFlipperBurst.value?.capture?.id in targets) lastFlipperBurst.value=null
        if (all || latestReception.value?.id in targets) latestReception.value = newest(false)
        if (all || lastRecognized.value?.id in targets) lastRecognized.value = newest(true)
    }
    @Synchronized fun undo(){
        library?.hide(null,true)
        captures.value=bounded((captures.value+removed).distinctBy{it.id}.sortedBy{it.time})
        lastHeard.value=removedTimes+lastHeard.value
        removed=emptyList()
        removedTimes=emptyMap()
        persist()
    }
    @Synchronized fun persist(){
        if(!readable || AppLock.locked)return
        // Never over a session still being read: once it is in.
        if(loading.value){saveWhenLoaded=true;return}
        pending?.cancel();val snapshot=Saved(settings.value,captures.value.toList())
        pending=scope.launch{delay(250);writer.withLock{runCatching{vault?.save(snapshot)}.onFailure{notice.value="Could not save: ${it.message}"}}}
    }
    /** The last save, waited for (end of reception). A failure is a notice, as in [persist]: it used to throw out of the receive job and crash the app (storage full, Keystore failure). */
    suspend fun flush(){load?.join();pending?.join();writer.withLock{if(readable)runCatching{vault?.save(Saved(settings.value,captures.value))}.onFailure{notice.value="Could not save: ${it.message}"}}}
    fun importCapture(c:Capture){
        // Imported metadata is kept as supplied; raw pulses never replace its saved counter. Sealed before
        // taking the lock, which the screen waits for: a .fob with raw IQ is megabytes.
        library?.put(c)
        synchronized(this){captures.value=bounded(captures.value+c.withoutIq());persist()}
    }
    /** [c] with the raw IQ its import left in the library ([Capture.withoutIq]), for an export. */
    internal fun withIq(c:Capture):Capture =if(!c.iqInLibrary)c
        else runCatching{library?.get(c.id)}.getOrNull()?.let{c.copy(metadata=it.metadata)}?:c
    /** Replaces the session and the library's live signals. Not for the main thread: a full session takes seconds to seal. */
    fun restore(state:Saved){
        fun idle()=check(!status.value.running&&!offlineBusy.value){"Stop reception or the IQ analysis before importing a session"}
        idle();state.settings.validate()
        val db=library;val rows=db?.sealed(state.captures)
        synchronized(this){
            idle()
            if(db!=null&&rows!=null)db.replace(rows)
            generation++;settings.value=state.settings;captures.value=bounded(state.captures)
            latestReception.value=null;lastRecognized.value=null
            // Nothing of the session before: "Undo" put its deleted signals into this one.
            removed=emptyList();removedTimes=emptyMap();lastHeard.value=emptyMap()
            persist()
        }
    }
    val exportingIq = MutableStateFlow(false)

    fun exportRecording(context: Context, uri: android.net.Uri, file: java.io.File, target: IqFormat?, includeNotes: Boolean = false) {
        if (!exportingIq.compareAndSet(false, true)) return
        val resolver = context.applicationContext.contentResolver
        scope.launch {
            try {
                val source = requireNotNull(IqFormat.fromName(file.name))
                if(target==null) {
                    val stream=resolver.openOutputStream(uri,"wt") ?: error("Could not open destination")
                    stream.use { exportSigmf(file,it,settings.value,includeNotes) }
                } else file.inputStream().use { input ->
                    val stream = resolver.openOutputStream(uri, "wt") ?: error("Could not open destination")
                    stream.use { input.exportIq(source, target, it) { ensureActive() } }
                }
                notice.value = "IQ recording exported"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                notice.value = e.message ?: "IQ export failed"
            } finally {
                exportingIq.value = false
            }
        }
    }

    fun cancelAnalysis(){analysis?.cancel()}
    internal fun iqDocumentName(context:Context,uri:android.net.Uri):String {
        val column=android.provider.OpenableColumns.DISPLAY_NAME
        return context.contentResolver.query(uri,arrayOf(column),null,null,null)?.use {
            if(it.moveToFirst()) it.getString(0) else null
        }.orEmpty().ifBlank { uri.lastPathSegment.orEmpty() }
    }
    internal fun isIqZip(context:Context,uri:android.net.Uri,name:String):Boolean =
        name.endsWith(".zip",true) || context.contentResolver.getType(uri) in setOf("application/zip","application/x-zip-compressed")

    val openedIqReport=MutableStateFlow<String?>(null)
    fun analyze(context:Context,uri:android.net.Uri, sharedZip:Boolean=false,openReport:Boolean=false){
        check(!status.value.running&&!offlineBusy.value){"Reception or analysis is already running"}
        offlineBusy.value=true
        analysis=scope.launch{
            val batch=java.util.UUID.randomUUID().toString();var complete=false
            val s=settings.value;var receiver:ReceivePipeline?=null
            try{
                val suppliedName=iqDocumentName(context,uri)
                val zip = sharedZip || isIqZip(context,uri,suppliedName)
                val recordingUri = if(zip) {
                    status.value=RadioStatus(device="IQ file",message="Opening SigMF ZIP…")
                    val root=requireNotNull(context.getExternalFilesDir(null)) { "Recording storage is unavailable" }
                    val file=requireNotNull(context.contentResolver.openInputStream(uri)) { "Could not open ZIP" }.use {
                        importSigmf(it,java.io.File(root,"recordings"),s.recordingQuotaMb*1048576L){ensureActive()}
                    }
                    android.net.Uri.fromFile(file)
                } else uri
                val name=if(zip) recordingUri.lastPathSegment!! else suppliedName
                val iqFormat=IqFormat.fromName(name) ?: IqFormat.CS8
                val spec=StateFormat.iqSpec(name,s)
                val counts=mutableMapOf<String,Int>();val measurements=mutableMapOf<String,SignalMeasurement>();var totalBytes=0L
                val engine=ReceivePipeline(s.copy(sampleRate=spec.rate,frequency=spec.target),spec.offsetHz,iqFormat,"IQ file"){c->library?.put(c,heard=(c.iqSampleRange?.start ?: (totalBytes/iqFormat.bytesPerPair))*1000/spec.rate,collection=batch);counts[c.protocol]=(counts[c.protocol]?:0)+1;measurements[c.protocol]=SignalMeasurement(c.heardFrequency,c.modulation,c.pulses.size,c.durationUs,c.rxMode);add(c)};receiver=engine
                status.value=RadioStatus(device="IQ file",activeSampleRate=spec.rate,frequency=engine.frequency,message="Analyzing: $name")
                context.contentResolver.openInputStream(recordingUri)!!.use{input->
                    var refreshed=0L
                    input.readIqBlocks(iqFormat) { buffer,length ->
                        ensureActive()
                        totalBytes+=length
                        engine.process(buffer,length)
                        if(System.currentTimeMillis()-refreshed>200) {
                            status.value=status.value.copy(bytes=totalBytes,powerDb=engine.powerDb,
                                spectrumCenter=spec.target-spec.offsetHz.toLong(),spectrum=Spectrum.fft(buffer,length,iqFormat))
                            refreshed=System.currentTimeMillis()
                        }
                    }
                };engine.flush();val previous=AnalysisHistory.read(context,recordingUri)?.collection;AnalysisHistory.save(context,recordingUri,AnalysisResult(name,totalBytes,spec.rate,spec.target,counts.toMap(),measurements.toMap(),batch,true,totalBytes/iqFormat.bytesPerPair));complete=true;previous?.let{library?.drop(it)};log("IQ analysis complete");status.value=status.value.copy(message="IQ analysis is complete")
                if(zip || openReport) openedIqReport.value=recordingUri.toString()
            }catch(_:CancellationException){log("IQ analysis canceled")}
            catch(e:Exception){notice.value=e.message?:"Could not read the IQ file"}
            finally{if(!complete)runCatching{library?.drop(batch)};receiver?.close();offlineBusy.value=false;persist()}
        }
    }
}
