package app.katmobile

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import android.app.PendingIntent
import android.content.*
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

private fun frequency(hz:Long)="%.3f MHz".format(Locale.US,hz/1e6)
private fun time(ms:Long)=SimpleDateFormat("HH:mm:ss",Locale.getDefault()).format(Date(ms))
private fun dateTime(ms:Long)=SimpleDateFormat("dd.MM.yyyy. · HH:mm:ss",Locale.getDefault()).format(Date(ms))
private fun shortDateTime(ms:Long)=SimpleDateFormat("dd.MM. · HH:mm",Locale.getDefault()).format(Date(ms))
private fun size(bytes:Long)=when{bytes>=1024*1024->"%.1f MB".format(bytes/1048576.0);bytes>=1024->"%.0f KB".format(bytes/1024.0);else->"$bytes B"}

class MainActivity:ComponentActivity(){
    private val permissionAction="app.katmobile.USB_PERMISSION"
    private val txPermissionAction="app.katmobile.USB_PERMISSION_TX"
    private val probePermissionAction="app.katmobile.USB_PERMISSION_PROBE"
    private val deviceChoices=kotlinx.coroutines.flow.MutableStateFlow<List<android.hardware.usb.UsbDevice>>(emptyList())
    private val receiver=object:BroadcastReceiver(){override fun onReceive(context:Context,intent:Intent){
        if(intent.action==permissionAction||intent.action==txPermissionAction||intent.action==probePermissionAction){
            @Suppress("DEPRECATION")val device=intent.getParcelableExtra<android.hardware.usb.UsbDevice>(UsbManager.EXTRA_DEVICE)
            if(device==null||!getSystemService(UsbManager::class.java).hasPermission(device)){Hub.pendingTx.set(null);Hub.notice.value="USB permission was not granted"}
            // Asked for a transmission: it goes out now (Hub.pendingTx); a probe runs; else reception starts.
            else RadioService.action(this@MainActivity,when(intent.action){txPermissionAction->"TX";probePermissionAction->"PROBE";else->"START"},device.deviceName)
        }
    }}
    private val notifications=registerForActivityResult(ActivityResultContracts.RequestPermission()){}
    override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);Hub.initialize(this)
        if(!NativeDecoder.available)Hub.notice.value="The native KAT core could not be loaded. Only basic decoders are available; check the APK architecture."
        val filter=IntentFilter().apply{addAction(permissionAction);addAction(txPermissionAction);addAction(probePermissionAction)}
        androidx.core.content.ContextCompat.registerReceiver(this,receiver,filter,androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        // The saved session is read off the main thread (Hub.startLoad); nothing can change it until it is in.
        setContent{InstrumentTheme{val opening by Hub.loading.collectAsStateWithLifecycle();if(opening)Opening() else App(::startRadio,::startDevice,deviceChoices,{deviceChoices.value=emptyList()},::startTransmit,::startProbe)}}
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    private fun startRadio(){
        try{
            check(!Hub.offlineBusy.value){"Stop IQ file analysis first"}
            val manager=getSystemService(UsbManager::class.java);val devices=SdrDevices.devices(manager)
            if(devices.isEmpty()){Hub.notice.value="No HackRF, RTL-SDR or Flipper Zero found. Connect it with a USB OTG cable and, if needed, a powered hub.";return}
            if(devices.size==1)startDevice(devices.first()) else deviceChoices.value=devices
        }catch(e:Exception){Hub.notice.value=e.message?:"USB is unavailable"}
    }
    private fun startDevice(device:android.hardware.usb.UsbDevice){
        deviceChoices.value=emptyList()
        try{
            check(!Hub.offlineBusy.value){"Stop IQ file analysis first"}
            val manager=getSystemService(UsbManager::class.java)
            if(manager.hasPermission(device))RadioService.action(this,"START",device.deviceName)
            else manager.requestPermission(device,PendingIntent.getBroadcast(this,4,Intent(permissionAction).setPackage(packageName).putExtra(UsbManager.EXTRA_DEVICE,device),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }catch(e:Exception){Hub.notice.value=e.message?:"USB is unavailable"}
    }
    /** Hand a transmission to the radio service; without USB access yet, Android asks, and it goes out once granted. */
    private fun startTransmit(request:Hub.TxRequest){
        try{
            check(!Hub.offlineBusy.value){"Stop IQ file analysis first"}
            check(!Hub.status.value.transmitting){"A transmission is already on air"}
            val manager=getSystemService(UsbManager::class.java)
            // Desktop KAT's transmitter: a HackRF, else a Flipper Zero.
            val device=HackRfUsb.devices(manager).firstOrNull()?:SdrDevices.devices(manager).firstOrNull(SdrDevices::isFlipper)
            if(device==null){
                val hasRtl=SdrDevices.devices(manager).any(SdrDevices::isRtlSdr)
                Hub.notice.value=if(hasRtl)"RTL-SDR is receive-only. Connect a HackRF or a Flipper Zero to transmit." else "No HackRF or Flipper Zero to transmit with. Connect one with a USB OTG cable and, if needed, a powered hub."
                return
            }
            Hub.pendingTx.set(request)
            if(manager.hasPermission(device))RadioService.action(this,"TX",device.deviceName)
            else manager.requestPermission(device,PendingIntent.getBroadcast(this,5,Intent(txPermissionAction).setPackage(packageName).putExtra(UsbManager.EXTRA_DEVICE,device),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }catch(e:Exception){Hub.pendingTx.set(null);Hub.notice.value=e.message?:"USB is unavailable"}
    }
    /** Probe the Flipper Zero (Settings, FLIPPER ZERO): what its firmware and radios offer; without USB access yet, Android asks first. */
    private fun startProbe(){
        try{
            val manager=getSystemService(UsbManager::class.java)
            val device=SdrDevices.devices(manager).firstOrNull(SdrDevices::isFlipper)
            if(device==null){Hub.notice.value="No Flipper Zero found. Connect it with a USB OTG cable.";return}
            if(manager.hasPermission(device))RadioService.action(this,"PROBE",device.deviceName)
            else manager.requestPermission(device,PendingIntent.getBroadcast(this,6,Intent(probePermissionAction).setPackage(packageName).putExtra(UsbManager.EXTRA_DEVICE,device),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }catch(e:Exception){Hub.notice.value=e.message?:"USB is unavailable"}
    }
    override fun onDestroy(){unregisterReceiver(receiver);super.onDestroy()}
    override fun onStop(){super.onStop();Hub.persist()}
}

@Composable private fun Frame(title:String,modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit){
    Column(modifier.fillMaxWidth().background(Panel,RoundedCornerShape(6.dp)).padding(horizontal=14.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Spacer(Modifier.size(3.dp,12.dp).background(Cyan));Text(title,color=Cyan,fontSize=11.sp,letterSpacing=1.2.sp,fontFamily=MeterFont,fontWeight=FontWeight.Bold)
        };content()
    }
}

@Composable private fun App(
    start:()->Unit,
    pickDevice:(android.hardware.usb.UsbDevice)->Unit,
    deviceChoicesFlow:kotlinx.coroutines.flow.StateFlow<List<android.hardware.usb.UsbDevice>>,
    dismissDevices:()->Unit,
    transmit:(Hub.TxRequest)->Unit,
    probeFlipper:()->Unit
){
    val s by Hub.settings.collectAsStateWithLifecycle();val status by Hub.status.collectAsStateWithLifecycle()
    val captures by Hub.captures.collectAsStateWithLifecycle();val notice by Hub.notice.collectAsStateWithLifecycle()
    val latestReception by Hub.latestReception.collectAsStateWithLifecycle()
    val offline by Hub.offlineBusy.collectAsStateWithLifecycle()
    val deviceChoices by deviceChoicesFlow.collectAsStateWithLifecycle()
    val context=androidx.compose.ui.platform.LocalContext.current
    val scope=rememberCoroutineScope()
    val look=LocalLook.current
    val update=LocalUpdate.current
    var quick by rememberSaveable{mutableStateOf(false)}
    val manager=remember{context.getSystemService(UsbManager::class.java)}
    var radios by remember{mutableStateOf(SdrDevices.devices(manager))}
    val attached=radios.isNotEmpty()
    fun refreshRadios(){radios=SdrDevices.devices(manager)}
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(context,lifecycle){
        val watcher=object:BroadcastReceiver(){override fun onReceive(c:Context,i:Intent){refreshRadios()}}
        val actions=IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply{addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)}
        // Both are broadcasts only the system sends, and a receiver that is not exported still gets the system's:
        // no other app needs to reach this one.
        androidx.core.content.ContextCompat.registerReceiver(context,watcher,actions,androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        refreshRadios()
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME)refreshRadios()}
        lifecycle.addObserver(observer)
        onDispose{context.unregisterReceiver(watcher);lifecycle.removeObserver(observer)}
    }
    val alerts=rememberUpdatedState(look)
    LaunchedEffect(Unit){Hub.detections.collect{isNew->val a=alerts.value;if(!a.unique||isNew)alertSignal(context,a)}}
    if(quick)AlertDialog(onDismissRequest={quick=false},title={Text("Display & alerts")},text={Column(Modifier.verticalScroll(rememberScrollState())){AppearanceControls()}},confirmButton={TextButton(onClick={quick=false}){Text("Done")}})
    var tab by rememberSaveable{mutableIntStateOf(0)}
    val focusManager=LocalFocusManager.current
    var kind by rememberSaveable{mutableStateOf("All")}
    var comparing by rememberSaveable{mutableStateOf(false)}
    var firstId by rememberSaveable{mutableStateOf<String?>(null)}
    var secondId by rememberSaveable{mutableStateOf<String?>(null)}
    if(firstId!=null&&secondId!=null)CompareView(firstId!!,secondId!!){secondId=null;firstId=null;comparing=false}
    var protocolFilter by rememberSaveable{mutableStateOf<String?>(null)}
    var protocolSearch by rememberSaveable{mutableStateOf("")}
    val seen by Hub.lastHeard.collectAsStateWithLifecycle()
    val ordered=remember(captures,seen){captures.map{c->seen[c.id]?.let{c.copy(time=it)}?:c}.sortedByDescending{it.time}}
    val homeRows=ordered
    val homeGroups=if(tab==0&&look.groups)Hub.library?.let{liveLibraryRows(it,"live","",null,true,look.home)}.orEmpty() else emptyList()
    fun openProtocol(name:String){focusManager.clearFocus();protocolFilter=name;kind="All";comparing=false;firstId=null;tab=1}
    var selected by remember{mutableStateOf<Capture?>(null)}
    BackHandler(enabled=tab==1&&protocolFilter!=null&&selected==null){protocolFilter=null}
    var clear by remember{mutableStateOf(false)}
    var exportData by remember{mutableStateOf<ByteArray?>(null)}
    // What the file picker is open for ("session", or "<format>:<capture id>"), kept when the activity is
    // recreated while it is open (dark mode, locale, multi-window): the bytes above are lost then, and the
    // file the picker made was left empty without a word. They are made again from it.
    var exportWhat by rememberSaveable{mutableStateOf<String?>(null)}
    var importBusy by remember{mutableStateOf(false)}
    var sessionImport by remember{mutableStateOf<Saved?>(null)}
    fun captureBytes(c:Capture,format:String)=when(format){"sub"->StateFormat.rawSub(c);"fob"->StateFormat.fob(c);else->StateFormat.captureJson(c,s.includeRaw)}.toByteArray()
    fun exportAgain(what:String):ByteArray?{
        if(what=="session")return StateFormat.gson.toJson(Saved(s,captures)).toByteArray()
        val id=what.substringAfter(':')
        val c=captures.firstOrNull{it.id==id}?:latestReception?.takeIf{it.id==id}?:return null
        return runCatching{captureBytes(c,what.substringBefore(':'))}.getOrNull()
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        val what=exportWhat;val held=exportData;exportWhat=null;exportData=null
        if(uri!=null)scope.launch{
            val bytes=held?:what?.let{withContext(Dispatchers.Default){exportAgain(it)}}
            if(bytes==null){
                runCatching{withContext(Dispatchers.IO){android.provider.DocumentsContract.deleteDocument(context.contentResolver,uri)}}
                Hub.notice.value="Nothing exported: that capture is no longer in the list";return@launch
            }
            runCatching{withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri,"wt")!!.use{it.write(bytes)}}}.onSuccess{Hub.notice.value="File exported"}.onFailure{Hub.notice.value="Export failed"}
        }
    }
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)scope.launch{
        importBusy=true
        try{
            val text=withContext(Dispatchers.IO){context.contentResolver.openInputStream(uri)!!.use{input->
                val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                // As large as a saved session may be (StateFormat.decode): the app's own big session exports failed to import at 4 MB.
                while(true){val n=input.read(buffer);if(n<0)break;require(out.size()+n<=32*1024*1024){"File is too large"};out.write(buffer,0,n)}
                out.toString("UTF-8")
            }}
            when{
                text.trimStart().startsWith("{")->if(com.google.gson.JsonParser.parseString(text).asJsonObject.has("captures"))sessionImport=StateFormat.decode(text)else Hub.importCapture(StateFormat.importFob(text))
                text.contains("Filetype: Flipper")->Hub.importCapture(StateFormat.importRawSub(text))
                else->Hub.configure(StateFormat.ini(text,s))
            };if(sessionImport==null)Hub.notice.value="Import complete"
        }catch(e:Exception){Hub.notice.value=e.message?:"Import failed"}finally{importBusy=false}
    }}
    fun exportCapture(c:Capture,format:String){try{exportData=captureBytes(c,format);exportWhat="$format:${c.id}";export.launch("KAT_${c.heardFrequency}_${c.id.take(8)}.$format")}catch(e:Exception){Hub.notice.value=e.message?:"Export failed"}}
    // KAT's core plans the transmission (Replay, or its encoder with the copies KAT sends); the radio service sends it.
    fun send(c:Capture,action:String,button:TxButton?){scope.launch{
        try{
            val plan=withContext(Dispatchers.Default){NativeTx.plan(c,action,button?.code)}
            val what=when(action){"replay"->"a replay of ${c.pulses.size} pulses";"next"->"the next code"+plan.button_label?.let{" ($it)"}.orEmpty();else->plan.button_label?:button?.label?:"a button"}
            // Where the remote was heard (desktop KAT's `heard_frequency`), not where the radio was tuned.
            transmit(Hub.TxRequest(c.id,what,c.heardFrequency,plan))
        }catch(e:Exception){Hub.notice.value=e.message?:"This capture cannot be sent"}
    }}
    DisposableEffect(s.keepScreen){val window=(context as ComponentActivity).window;if(s.keepScreen)window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);onDispose{window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}}
    if(notice.isNotBlank())AlertDialog(onDismissRequest={Hub.notice.value=""},title={Text("KAT Mobile")},text={Text(notice)},confirmButton={TextButton(onClick={Hub.notice.value=""}){Text("OK")}})
    if(deviceChoices.isNotEmpty())AlertDialog(onDismissRequest=dismissDevices,title={Text("Select USB radio")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        deviceChoices.forEach{d->val k=SdrDevices.kindOf(d);OutlinedButton(onClick={pickDevice(d)},modifier=Modifier.fillMaxWidth()){
            Column(Modifier.weight(1f)){Text(SdrDevices.displayName(d),color=Green);Text(when(k){RadioKind.HACKRF->"RX + TX · CS8";RadioKind.FLIPPER->"RX + TX · pulses from its command line";else->"RX only · CU8"},color=Dim,fontSize=11.sp)}
        }}
    }},confirmButton={TextButton(onClick=dismissDevices){Text("Cancel")}})
    var pickFrequency by rememberSaveable{mutableStateOf(false)}
    var peakHold by rememberSaveable{mutableStateOf(false)}
    val lastKnown by Hub.lastRecognized.collectAsStateWithLifecycle()
    val canTune=!offline&&!status.transmitting&&(!status.running||(!s.hopping&&status.radioKind!=RadioKind.FLIPPER&&status.recording.isBlank()))
    fun tuneTo(hz:Long){if(canTune&&hz in 1_000_000L..6_000_000_000L){if(status.running)Hub.manualTune.set(hz) else Hub.configure(s.copy(frequency=hz))}}
    var showFavorites by rememberSaveable{mutableStateOf(false)}
    if(showFavorites)AlertDialog(
        onDismissRequest={showFavorites=false},title={Text("Favorite frequencies")},
        text={Column(Modifier.verticalScroll(rememberScrollState())){
            if(look.favorites.isEmpty())Text("Save a named frequency in Tune receiver to see it here.")
            look.favorites.forEach{station->TextButton(onClick={tuneTo(station.hz);showFavorites=false},enabled=canTune){
                Text(station.name+"  ·  "+mhzLabel(station.hz)+" MHz")
            }}
        }},confirmButton={TextButton(onClick={showFavorites=false;pickFrequency=true}){Text("Manage frequencies")}},
        dismissButton={TextButton(onClick={showFavorites=false}){Text("Close")}})
    if(pickFrequency)FrequencyPicker(if(status.running)status.frequency else s.frequency,{pickFrequency=false}){hz->
        tuneTo(hz)
        pickFrequency=false
    }
    var archivedId by rememberSaveable{mutableStateOf<String?>(null)}
    archivedId?.let{id->ArchivedRecord("live",id){archivedId=null}}
    if(clear)AlertDialog(onDismissRequest={clear=false},title={Text("Clear signal history?")},text={Text("Clears captured signal history. Settings and IQ files are retained.")},confirmButton={TextButton(onClick={Hub.delete(captures.map{it.id}.toSet(),all=true);selected=null;clear=false}){Text("Delete")}},dismissButton={TextButton(onClick={clear=false}){Text("Cancel")}})
    if(sessionImport!=null)AlertDialog(onDismissRequest={sessionImport=null},title={Text("Import a saved session?")},text={Text("Replaces the current signal history and settings with the contents of the file.")},confirmButton={TextButton(onClick={
        // A notice, not a crash: restore refuses while reception or an IQ analysis runs.
        try{Hub.restore(sessionImport!!);Hub.notice.value="Import complete"}catch(e:Exception){Hub.notice.value=e.message?:"The session was not imported"};sessionImport=null}){Text("Import")}},dismissButton={TextButton(onClick={sessionImport=null}){Text("Cancel")}})
    if(selected!=null){val c=captures.firstOrNull{it.id==selected?.id}?:selected!!;AlertDialog(onDismissRequest={selected=null},title={Text("Signal details",fontFamily=MeterFont)},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Text("${captureChannel(c)} · ${c.modulation}\n${c.protocol} · ${c.source}",color=Cyan)
        Text("Received: ${dateTime(c.time)}",color=Dim,fontSize=12.sp)
        Text("${c.pulses.size} pulses · ${c.durationUs/1000.0} ms · ×${c.repeats}",fontFamily=MeterFont,fontSize=12.sp)
        if(c.recognition.isNotBlank())Text(c.recognition,color=Green,fontSize=12.sp)
        if(c.offsetHz?.isFinite()==true)Text("Receiver tuned to ${frequency(c.frequency)}",color=Dim,fontSize=12.sp)
        if(c.serial.isNotBlank())Text("Serial: ${c.serial}\nButton: ${c.button}\nCounter: ${c.counter}",fontFamily=MeterFont,fontSize=12.sp)
        TransmitControls(c,!status.transmitting&&!offline,status.running&&status.radioKind==RadioKind.RTLSDR,::send)
        PulsePlot(c,Modifier.fillMaxWidth().height(110.dp))
        val groups=c.pulses.groupingBy{(it.duration_us/25)*25}.eachCount().entries.sortedByDescending{it.value}.take(8)
        Text("PULSE DURATION",color=Dim,fontSize=11.sp)
        Text(groups.joinToString("\n"){"${it.key} µs  × ${it.value}"},fontFamily=MeterFont,fontSize=12.sp)
        Text("KAT FOB and RAW SUB preserve all saved pulses. The pulse count describes this capture; repeats are never added artificially.",color=Dim,fontSize=11.sp)
        Row{TextButton(onClick={exportCapture(c,"fob")},enabled=c.pulses.isNotEmpty()){Text("KAT FOB")};TextButton(onClick={exportCapture(c,"sub")},enabled=c.pulses.isNotEmpty()){Text("RAW SUB")};TextButton(onClick={exportCapture(c,"json")}){Text("JSON")}}
        TextButton(onClick={Hub.delete(setOf(c.id));selected=null}){Text("Delete signal",color=MaterialTheme.colorScheme.error)}
    }},confirmButton={TextButton(onClick={selected=null}){Text("Close")}})}
    Scaffold(containerColor=Bg,bottomBar={NavigationBar(containerColor=Bg){
        listOf("Receive" to Icons.Outlined.GraphicEq,"Signals" to Icons.Outlined.ListAlt,"Archive" to Icons.Outlined.FolderOpen,"Settings" to Icons.Outlined.Tune,"About" to Icons.Outlined.AutoAwesome).forEachIndexed{i,p->NavigationBarItem(selected=tab==i,onClick={tab=i;if(i==1)protocolFilter=null},icon={Icon(p.second,p.first)},label={Text(p.first,fontSize=11.sp)},colors=NavigationBarItemDefaults.colors(indicatorColor=Green.copy(alpha=.15f),selectedIconColor=Green))}
    }}){insets->Column(Modifier.fillMaxSize().padding(insets).padding(horizontal=18.dp)){
        Row(Modifier.fillMaxWidth().padding(vertical=16.dp),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("KAT",fontSize=23.sp,fontWeight=FontWeight.Black);ActivityDot(attached||status.running);Text("MOBILE",fontSize=19.sp,letterSpacing=1.sp)
                }
                Text("coded by CooKie",color=Dim,fontFamily=MeterFont,fontSize=10.sp)
            }
            if(attached&&tab==0)IconButton(onClick={update(look.copy(muted=!look.muted))}){Icon(if(look.muted)Icons.Outlined.VolumeOff else Icons.Outlined.VolumeUp,if(look.muted)"Unmute alerts" else "Mute alerts")}
            LinkStatus(when{status.transmitting->"TX";status.running->"RX LIVE";offline->"IQ FILE";attached->"CONNECTED";else->"IDLE"},attached||status.running)
            IconButton(onClick={quick=true}){Icon(Icons.Outlined.Tune,"Display and alerts")}

        }
        val wide=androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp>=700
        Row(Modifier.fillMaxWidth().weight(1f),horizontalArrangement=Arrangement.spacedBy(16.dp)){
        Box(Modifier.weight(1f).fillMaxHeight(),contentAlignment=Alignment.TopCenter) { Box(Modifier.widthIn(max=if(tab==0)960.dp else 840.dp).fillMaxSize()){when(tab){
            0->LazyColumn(modifier=Modifier.testTag("receiver-feed"),verticalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(bottom=20.dp)){
                item{
                    val radioTitle=when(status.radioKind){RadioKind.HACKRF->"RADIO / HACKRF";RadioKind.RTLSDR->"RADIO / RTL-SDR";RadioKind.FLIPPER->"RADIO / FLIPPER ZERO";null->"RADIO / SDR"}
                    val radioSummary=if(status.radioKind==RadioKind.FLIPPER){
                        "SUB-GHZ COMMAND LINE · OOK · NO IQ, NO HOPPING"
                    }else if(status.radioKind==RadioKind.RTLSDR){
                        val rtlRate=if(status.running)status.activeSampleRate else s.rtlSampleRate
                        "${"%.2f".format(Locale.US,rtlRate/1e6)} MS/s   GAIN ${RtlSdrUsb.gainLabel(s.rtlAutoGain,s.rtlGainTenthsDb)}   PPM ${s.rtlPpm}${if(s.rtlBiasTee)"   BIAS-T"else""}"
                    }else{
                        "${s.sampleRate/1_000_000} MS/s   LNA ${s.lna}   VGA ${s.vga}   AMP ${if(s.amp)"ON"else"OFF"}"
                    }
                    Frame(radioTitle){Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.Bottom){Text(frequency(if(status.running)status.frequency else s.frequency)+" ▾",Modifier.clickable(enabled=!offline&&!status.transmitting&&(!status.running||(!s.hopping&&status.radioKind!=RadioKind.FLIPPER&&status.recording.isBlank()))){pickFrequency=true},fontSize=26.sp,fontFamily=MeterFont,fontWeight=FontWeight.Bold);Text(s.modulation,color=Cyan)}
                    Text(if(status.running)status.device+"   ·   "+size(status.bytesPerSecond)+"/s" else radioSummary,color=Dim,fontFamily=MeterFont,fontSize=11.sp)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        Button(onClick={if(status.running)RadioService.action(context,"STOP")else start()},enabled=!offline&&!status.transmitting){Icon(if(status.running)Icons.Outlined.Stop else Icons.Outlined.PlayArrow,null);Text(if(status.running)"Stop RX"else"Start RX")}
                        OutlinedButton(onClick={RadioService.action(context,"RECORD")},enabled=status.running&&status.radioKind!=RadioKind.FLIPPER){Icon(if(status.recording.isNotBlank())Icons.Outlined.StopCircle else Icons.Outlined.FiberManualRecord,null);Text(if(status.recording.isNotBlank())"Stop IQ"else"Record IQ")}
                    }
                    if(s.hopping)Text(if(status.running)"HOP ${status.hopIndex}/${status.hopTotal} · ${s.hopDwellMs} ms · ${status.hopSwitches} switches"else"HOP ready · ${s.hopDwellMs} ms per frequency",color=Green,fontFamily=MeterFont,fontSize=12.sp)
                    if(!status.running&&!offline){
                        val description=if(radios.isEmpty())"No USB radio detected by Android" else radios.joinToString { d->
                            SdrDevices.displayName(d)+if(manager.hasPermission(d))" · ready for RX" else " · Start RX to allow access"
                        }
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            Text(description,Modifier.weight(1f),color=if(attached)Green else Dim,fontSize=12.sp)
                            TextButton(onClick={refreshRadios()}){Text("Refresh USB")}
                        }
                    }else Text(status.message,color=Dim,fontSize=12.sp)
                    if(status.radioKind!=RadioKind.FLIPPER)RecordingBudget(if(status.running)status.activeSampleRate else s.sampleRate,s.recordingQuotaMb,status.recordingBytes,status.recording.isNotBlank())
                }}
                item{Frame("SIGNAL / SPECTRUM"){if(status.running&&status.radioKind==RadioKind.FLIPPER){
                    latestReception?.let{c->ResizePlot("Pulses",look.height,80,320,{update(look.copy(height=it))}){m->PulsePlot(c,m)}}?:Text("Waiting for pulses",color=Dim)
                }else SpectrumPlot(status,if(status.running||offline)status.activeSampleRate else s.sampleRate,peakHold,{peakHold=!peakHold},canTune,::tuneTo,if(status.running)lastKnown else null)

                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("${"%.1f".format(status.powerDb)} dBFS",color=Green,fontFamily=MeterFont);Text("${size(status.bytesPerSecond)}/s",color=Dim,fontFamily=MeterFont,fontSize=12.sp)}}}
                item{Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    look.shortcuts.forEach{cmd->OutlinedButton(onClick={when(cmd){
                        "Mute"->update(look.copy(muted=!look.muted));"Peak hold"->peakHold=!peakHold;"Signals"->tab=1;"Archive"->tab=2;"Favorites"->showFavorites=true;else->pickFrequency=true
                    }},enabled=cmd !in listOf("Tune","Favorites")||canTune){Text(if(cmd=="Mute"&&look.muted)"Unmute" else cmd)}}
                }}
                if(look.favorites.isNotEmpty())item{Row(Modifier.horizontalScroll(rememberScrollState())){look.favorites.forEach{f->TextButton(onClick={tuneTo(f.hz)},enabled=canTune){Text("☆ "+f.name)}}}}
                item{LatestReception(latestReception?.let{c->seen[c.id]?.let{c.copy(time=it)}?:c},status.running,offline){reading->selected=captures.firstOrNull{it.id==reading.id}?:reading}}
                lastKnown?.let{r->item{Row(Modifier.fillMaxWidth().clickable{selected=captures.firstOrNull{it.id==r.id}?:r}.padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("LAST RECOGNIZED",color=Dim,fontFamily=MeterFont,fontSize=10.sp);Spacer(Modifier.width(10.dp));Text(r.protocol,color=signalColor(r.protocol),modifier=Modifier.weight(1f));Text(time(r.time),fontFamily=MeterFont,fontSize=11.sp)
                }}}
                item{Frame("USB / SESSION"){Text("${status.device}${if(status.firmware.isNotBlank())" · ${status.firmware}"else""}",color=Cyan,fontSize=12.sp);Text("${size(status.bytes)} received  ·  ${captures.size} signals",color=Dim,fontFamily=MeterFont,fontSize=12.sp)}}
                item{Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){Text(if(look.groups)"RECENT PROTOCOLS" else "RECENT SIGNALS",color=Cyan,fontFamily=MeterFont,fontSize=12.sp);TextButton(onClick={protocolFilter=null;tab=1}){Text("View all")}}}
                if(captures.isEmpty())item{EmptyState("Waiting for a signal","Start RX or import a RAW/FOB file. Live reception requires real USB samples.")}
                if(!wide&&look.groups&&homeGroups.isNotEmpty())item{ProtocolShelf(homeGroups,::openProtocol)}
                if(!wide&&!look.groups)item{RecentRows(homeRows.take(look.home),s.fontSize){selected=it}}

            }
            1->Column(Modifier.fillMaxSize()){
                if(status.running||offline)Text(if(status.running)"● RX active · history updates automatically"else"● IQ analysis · history updates automatically",color=Green,fontSize=12.sp,modifier=Modifier.padding(bottom=8.dp))
                if(protocolFilter!=null)TextButton(onClick={protocolFilter=null}){Icon(Icons.Outlined.ArrowBack,null);Spacer(Modifier.width(6.dp));Text("All protocols")}
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(protocolFilter?:"Signals",fontSize=23.sp,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f));IconButton(onClick={Hub.undo()}){Icon(Icons.Outlined.Undo,"Undo deletion")};IconButton(onClick={clear=true},enabled=captures.isNotEmpty()){Icon(Icons.Outlined.DeleteSweep,"Clear history")}}
                Row{TextButton(onClick={import.launch(arrayOf("*/*"))},enabled=!importBusy&&!status.running){Text("Import RAW / FOB")};TextButton(onClick={exportData=StateFormat.gson.toJson(Saved(s,captures)).toByteArray();exportWhat="session";export.launch("KAT-session.json")}){Text("Export recent session")}}
                if(protocolFilter==null){
                    OutlinedTextField(protocolSearch,{protocolSearch=it},label={Text("Search protocols")},leadingIcon={Icon(Icons.Outlined.Search,null)},trailingIcon={if(protocolSearch.isNotEmpty())IconButton(onClick={protocolSearch=""}){Icon(Icons.Outlined.Close,"Clear search")}},singleLine=true,modifier=Modifier.fillMaxWidth().padding(bottom=12.dp))
                }
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
                    listOf("All","Known","Unknown").forEach{f->FilterChip(selected=kind==f,onClick={kind=f;protocolFilter=null},label={Text(f)})}
                    TextButton(onClick={comparing=!comparing;firstId=null}){Text(if(comparing)"Cancel" else "Compare")}
                }
                if(comparing)Text(if(firstId==null)"Select recording A" else "Select a different recording for B",color=Cyan)
                LibraryList("live",protocolSearch.trim(),protocolFilter,look.groups&&protocolFilter==null&&!comparing,look.signals,::openProtocol,{id->
                    if(comparing){if(firstId==null)firstId=id else if(firstId!=id)secondId=id}
                    else{val live=captures.firstOrNull{it.id==id};if(live!=null)selected=live else archivedId=id}
                },kind)

            }
            2->Archive(status)
            4->AboutPage()
            3->Settings(s,status.running||offline,{import.launch(arrayOf("*/*"))},probeFlipper){quick=true}
        } } }
        if(wide&&tab==0)Column(Modifier.width(310.dp).fillMaxHeight()){
            Text("LIVE CAPTURES",color=Cyan,fontFamily=MeterFont,fontSize=12.sp,modifier=Modifier.padding(bottom=12.dp))
            if(captures.isEmpty())EmptyState("Waiting for a signal","The list updates during reception.")
            LazyColumn{item{if(look.groups)ProtocolShelf(homeGroups,::openProtocol)else RecentRows(homeRows.take(look.home),s.fontSize){selected=it}}}
        }
        }
    }}
}

/** Desktop KAT's transmit actions: Replay for any capture; a car remote's Lock, Unlock, Trunk and Panic; a gate remote's next code and its own buttons. */
@Composable private fun TransmitControls(c:Capture,enabled:Boolean,rtlRxOnly:Boolean,send:(Capture,String,TxButton?)->Unit){
    val tx=remember(c.decode){NativeTx.actions(c.decode)}
    val message by Hub.txMessage.collectAsStateWithLifecycle()
    Text("TRANSMIT",color=Dim,fontSize=11.sp)
    if(rtlRxOnly)Text("RTL-SDR is receive-only; transmitting requires a HackRF or a Flipper Zero.",color=Dim,fontSize=11.sp)
    Row{
        TextButton(onClick={send(c,"replay",null)},enabled=enabled&&c.pulses.isNotEmpty()){Text("Replay")}
        if(tx.encodes&&tx.gate)TextButton(onClick={send(c,"next",null)},enabled=enabled){Text("Send next code")}
    }
    if(tx.encodes&&!tx.gate)tx.buttons.chunked(2).forEach{row->Row{row.forEach{b->TextButton(onClick={send(c,"button",b)},enabled=enabled){Text("TX ${b.label}")}}}}
    if(tx.encodes&&tx.gate&&tx.buttons.isNotEmpty()){
        var open by remember{mutableStateOf(false)}
        Box{
            OutlinedButton(onClick={open=true},enabled=enabled){Text("Send button…")}
            DropdownMenu(expanded=open,onDismissRequest={open=false}){tx.buttons.forEach{b->DropdownMenuItem(text={Text(b.label)},onClick={open=false;send(c,"button",b)})}}
        }
    }
    if(!tx.encodes&&c.decode.isNotBlank())Text("KAT cannot build this remote's codes (its key is not known): Replay only.",color=Dim,fontSize=11.sp)
    if(message.isNotBlank())Text(message,color=Green,fontSize=11.sp)
}

internal fun captureChannel(c:Capture):String{
    val measured=c.offsetHz?.isFinite()==true
    val label=if(!measured)"Tuned" else if(c.modulation=="FM")"Burst center" else "Carrier"
    return label+"  "+frequency(if(measured)c.heardFrequency else c.frequency)
}
@Composable private fun LatestReception(c:Capture?,running:Boolean,offline:Boolean,open:(Capture)->Unit){
    Frame("LATEST RECEIVED SIGNAL",Modifier.fillMaxWidth().testTag("latest-reception")){
        if(c==null){
            Text(if(running||offline)"Waiting for a new signal…"else"Start reception for live monitoring",color=Dim,fontSize=12.sp)
        }else{
            Text(c.protocol,color=signalColor(c.protocol),fontSize=21.sp,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
            Text("${captureChannel(c)} · ${c.modulation} · ${time(c.time)}",color=Cyan,fontFamily=MeterFont,fontSize=12.sp)
            Text("${c.pulses.size} pulses · ${c.source}",color=Dim,fontSize=12.sp)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("Receptions  ×${c.repeats}",color=Dim,fontSize=10.sp,modifier=Modifier.weight(1f))
                TextButton(onClick={open(c)}){Text("Details")}
            }
        }
    }
}
@Composable private fun EmptyState(title:String,description:String){Column(Modifier.fillMaxWidth().padding(vertical=30.dp),horizontalAlignment=Alignment.CenterHorizontally){KatMark();Text(title,fontSize=18.sp,modifier=Modifier.padding(top=12.dp));Text(description,color=Dim,fontSize=12.sp,modifier=Modifier.padding(12.dp))}}
@Composable private fun ProtocolShelf(groups:List<LibraryRow>,open:(String)->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
        val cols=when(LocalLook.current.layout){"One column"->1;"Two columns"->2;else->if(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp>=600)2 else 1}
        groups.chunked(cols).forEach{row->Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
            row.forEach{g->ProtocolTile(g,Modifier.weight(1f)){open(g.protocol)}}
            if(row.size<cols)Spacer(Modifier.weight(1f))
        }}
    }
}
@Composable private fun ProtocolTile(group:LibraryRow,modifier:Modifier=Modifier,click:()->Unit){
    Surface(onClick=click,color=Panel,shape=RoundedCornerShape(9.dp),border=BorderStroke(1.dp,Dim.copy(alpha=.20f)),modifier=modifier.testTag("protocol-group-${group.protocol}")){
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Icon(Icons.Outlined.Sensors,null,tint=Cyan,modifier=Modifier.size(18.dp));Spacer(Modifier.weight(1f))
                Surface(color=Green.copy(alpha=.12f),shape=RoundedCornerShape(7.dp)){Text("×"+group.hits,color=Green,fontFamily=MeterFont,fontWeight=FontWeight.Bold,fontSize=12.sp,modifier=Modifier.padding(horizontal=8.dp,vertical=3.dp))}
            }
            Text(group.protocol,color=signalColor(group.protocol),fontSize=15.sp,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
            Text("${recordCount(group.count)} · ${time(group.heard)}",color=Dim,fontSize=10.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
}
@Composable private fun CaptureRow(c:Capture,font:Int,click:()->Unit){
    Surface(onClick=click,color=Panel,shape=RoundedCornerShape(12.dp),border=BorderStroke(1.dp,Color(0xFF1C303A)),modifier=Modifier.testTag("capture-row")){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(c.protocol+"  ·  "+time(c.time),color=signalColor(c.protocol),fontWeight=FontWeight.Medium,fontSize=(font-1).coerceIn(11,16).sp,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                Icon(Icons.Outlined.ChevronRight,null,tint=Dim,modifier=Modifier.size(18.dp))
            }
            Text("${captureChannel(c)} · ${c.modulation} · ${c.pulses.size} pulses",color=Cyan,fontFamily=MeterFont,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text("${c.source} · ${"%.1f".format(c.durationUs/1000.0)} ms · ×${c.repeats}",color=Dim,fontSize=10.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
}

@Composable internal fun PulsePlot(c:Capture,modifier:Modifier){val trace=Green;Canvas(modifier.background(Bg,RoundedCornerShape(8.dp))){
    val pulses=c.pulses.take(160);val total=pulses.sumOf{it.duration_us.toLong()}.coerceAtLeast(1);var x=0f;val path=Path()
    pulses.forEachIndexed{index,p->val y=if(p.level)size.height*.2f else size.height*.8f;if(index==0)path.moveTo(x,y)else path.lineTo(x,y);x+=p.duration_us.toFloat()/total*size.width;path.lineTo(x,y)}
    drawPath(path,trace,style=androidx.compose.ui.graphics.drawscope.Stroke(2f))
}}
@Composable private fun SpectrumPlot(status:RadioStatus,rate:Int,hold:Boolean,toggle:()->Unit,canTune:Boolean,tune:(Long)->Unit,lastKnown:Capture?){
    val bins=status.spectrum
    val centerHz=status.spectrumCenter
    var marker by remember(centerHz,rate){mutableIntStateOf(-1)}
    var peaks by remember(centerHz,rate,hold,status.running){mutableStateOf(emptyList<Float>())}
    LaunchedEffect(bins,hold,centerHz,rate){if(hold&&bins.isNotEmpty())peaks=if(peaks.size!=bins.size)bins else bins.mapIndexed{i,v->max(v,peaks[i])}}
    val shown=if(hold&&peaks.size==bins.size)peaks else bins
    val hit=lastKnown?.takeIf{it.frequency==status.frequency && it.offsetHz?.isFinite()==true && bins.isNotEmpty() && kotlin.math.abs(it.heardFrequency-centerHz)<=rate/2}
    val markedHz=if(marker in bins.indices)centerHz+((marker+.5)/bins.size-.5).times(rate).roundToLong() else 0L
    Row(verticalAlignment=Alignment.CenterVertically){Text(if(hold)"PEAK HOLD" else "LIVE TRACE",color=Cyan,modifier=Modifier.weight(1f),fontFamily=MeterFont,fontSize=11.sp);TextButton(onClick=toggle){Text(if(hold)"Show live" else "Peak hold")}}

    val trace=Green;val center=Cyan
    val appearance=LocalLook.current;val update=LocalUpdate.current
    ResizePlot("Spectrum",appearance.height,80,320,{update(appearance.copy(height=it))}){m->Canvas(m.background(Bg,RoundedCornerShape(10.dp)).pointerInput(bins.size,centerHz){detectTapGestures{point->if(bins.isNotEmpty())marker=(point.x/size.width*bins.size).toInt().coerceIn(bins.indices)}}){
        for(i in 1..4)drawLine(Color(0xFF20323C),Offset(0f,size.height*i/5),Offset(size.width,size.height*i/5))
        for(i in 1..5)drawLine(Color(0xFF20323C),Offset(size.width*i/6,0f),Offset(size.width*i/6,size.height))
        val data=shown
        if(data.isNotEmpty()){val p=Path();data.forEachIndexed{i,v->val x=i.toFloat()/(data.size-1)*size.width;val y=(1-(v+100)/106)*size.height;if(i==0)p.moveTo(x,y)else p.lineTo(x,y)};drawPath(p,trace,style=androidx.compose.ui.graphics.drawscope.Stroke(2f))}
        hit?.let{val x=size.width*(.5f+(it.heardFrequency-centerHz).toFloat()/rate)
            drawLine(trace,Offset(x,0f),Offset(x,size.height*.18f),3f)}
        if(marker in bins.indices){val mx=(marker+.5f)/bins.size*size.width;drawLine(center,Offset(mx,0f),Offset(mx,size.height),2f)}
        drawLine(center.copy(alpha=.5f),Offset(size.width/2,0f),Offset(size.width/2,size.height),1f)
    }}
    if(centerHz>0)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){listOf(centerHz-rate/2,centerHz,centerHz+rate/2).forEach{Text(frequency(it),fontFamily=MeterFont,color=Dim,fontSize=10.sp)}}
    hit?.let{Text("Last recognized  ·  "+it.protocol+"  ·  "+captureChannel(it),color=Green,fontFamily=MeterFont,fontSize=11.sp)}
    if(marker in shown.indices){
        val noise=remember(bins){bins.sorted()[bins.size/2]}
        Text(String.format(Locale.US,"M  %.4f MHz   %.1f dBFS   Δ %.1f dB",markedHz/1e6,shown[marker],shown[marker]-noise),color=Cyan,fontFamily=MeterFont,fontSize=11.sp)
        TextButton(onClick={tune(markedHz);marker=-1},enabled=canTune&&markedHz in 1_000_000L..6_000_000_000L){Text("Tune to marker")}
    }
    var history by remember(centerHz,rate,status.running){mutableStateOf<List<List<Float>>>(emptyList())}
    LaunchedEffect(status.spectrum,status.frequency){if(status.running&&status.spectrum.isNotEmpty())history=(listOf(status.spectrum)+history).take(32)}
    ResizePlot("Waterfall",appearance.waterfall,32,200,{update(appearance.copy(waterfall=it))}){m->Canvas(m.background(Bg)){
        history.forEachIndexed{row,bins->bins.forEachIndexed{col,v->val t=((v+85)/75).coerceIn(0f,1f)
            val color=waterColor(appearance.palette,t)
            drawRect(color,Offset(col.toFloat()/bins.size*size.width,row.toFloat()/32*size.height),androidx.compose.ui.geometry.Size(size.width/bins.size+1,size.height/32+1))
        }}
    }
    }
}

@Composable private fun Settings(s:RadioSettings,running:Boolean,import:()->Unit,probeFlipper:()->Unit,appearance:()->Unit){
    var edit by remember(s){mutableStateOf(s)}
    var frequency by remember(s){mutableStateOf((s.frequency/1e6).toString())}
    var catalog by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    fun save(){try{val next=edit.copy(frequency=RadioSettings.mhz(frequency));Hub.configure(next);Hub.notice.value="Settings saved"}catch(e:Exception){Hub.notice.value=e.message?:"Check settings"}}
    val look=LocalLook.current;val update=LocalUpdate.current
    var search by rememberSaveable{mutableStateOf("")}
    fun matches(words:String)=words.contains(search.trim(),true)
    var reset by rememberSaveable{mutableStateOf(false)}
    LaunchedEffect(edit,frequency,look.auto,running){
        if(look.auto&&!running){delay(650);runCatching{val next=edit.copy(frequency=RadioSettings.mhz(frequency));if(next!=s)Hub.configure(next)}}
    }
    if(reset)AlertDialog(onDismissRequest={reset=false},title={Text("Restore default settings?")},text={Text("Are you sure? This restores radio, appearance and alert settings. Your captures and recordings are kept.")},confirmButton={TextButton(onClick={val defaults=RadioSettings();Hub.configure(defaults);edit=defaults;frequency=(defaults.frequency/1e6).toString();update(Appearance());reset=false}){Text("Restore defaults")}},dismissButton={TextButton(onClick={reset=false}){Text("Cancel")}})
    if(catalog)ProtocolCatalog{catalog=false}
    LazyColumn(Modifier.testTag("settings-list"),verticalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(bottom=30.dp)){
        item{Text("Settings",fontSize=28.sp,fontWeight=FontWeight.Bold);Text("KAT controls · USB reception",color=Dim,fontSize=12.sp)}
        item{OutlinedTextField(search,{search=it},label={Text("Search settings")},singleLine=true,modifier=Modifier.fillMaxWidth())}
        if(matches("appearance theme colors vibration sound mute alerts waterfall palette shortcuts layout signals"))item{OutlinedButton(onClick=appearance,modifier=Modifier.fillMaxWidth()){Text("Appearance & alerts   ·   "+look.theme)}}
        if(matches("PROTOCOLS / KAT RX "))item{Frame("PROTOCOLS / KAT RX"){
            Text(if(NativeDecoder.available)"${NativeDecoder.protocols.size} native KAT receive decoders"else"Native core unavailable",color=Green,fontSize=15.sp)
            Text("AUTO checks both AM and FM paths. The registry is KAT's; not every physical model has been verified. Transmit from a signal's details.",color=Dim,fontSize=12.sp)
            OutlinedButton(onClick={catalog=true}){Text("View supported protocols")}
        }}
        if(matches("RADIO frequency gain lna vga amp sample rate bandwidth demodulation"))item{Frame("RADIO"){OutlinedTextField(frequency,{frequency=it},label={Text("Frequency (MHz)")},enabled=!running,singleLine=true,modifier=Modifier.fillMaxWidth());Choice("Sample rate",edit.sampleRate.toString(),listOf(2_000_000,4_000_000,8_000_000,10_000_000,16_000_000,20_000_000).map{it.toString()},!running){value->val rate=value.toInt();edit=edit.copy(sampleRate=rate,bandwidth=edit.bandwidth.coerceAtMost(Wire.bandwidths.last{it<=rate}))};Choice("LNA gain (dB)",edit.lna.toString(),(0..40 step 8).map{it.toString()},!running){edit=edit.copy(lna=it.toInt())};Choice("VGA gain (dB)",edit.vga.toString(),(0..62 step 2).map{it.toString()},!running){edit=edit.copy(vga=it.toInt())};Toggle("RF amplifier (AMP)",edit.amp,!running){edit=edit.copy(amp=it)};Choice("Filter bandwidth",edit.bandwidth.toString(),Wire.bandwidths.filter{it<=edit.sampleRate}.map{it.toString()},!running){edit=edit.copy(bandwidth=it.toInt())};Choice("Demodulation",edit.modulation,listOf("AUTO","AM","FM"),!running){edit=edit.copy(modulation=it)}}}
        if(matches("RTL-SDR (RX ONLY) gain ppm bias tee rate"))item{Frame("RTL-SDR (RX ONLY)",Modifier.testTag("rtlsdr-settings")){
            Choice("RTL-SDR sample rate",edit.rtlSampleRate.toString(),RtlSdrUsb.SAMPLE_RATES.map{it.toString()},!running){edit=edit.copy(rtlSampleRate=it.toInt())}
            Toggle("Auto tuner gain (AGC)",edit.rtlAutoGain,!running){edit=edit.copy(rtlAutoGain=it)}
            Choice("Manual tuner gain",RtlSdrUsb.gainLabel(false,edit.rtlGainTenthsDb),RtlSdrUsb.R82XX_GAINS_TENTHS_DB.map{RtlSdrUsb.gainLabel(false,it)},!running&&!edit.rtlAutoGain){label->
                RtlSdrUsb.R82XX_GAINS_TENTHS_DB.firstOrNull{RtlSdrUsb.gainLabel(false,it)==label}?.let{edit=edit.copy(rtlGainTenthsDb=it)}
            }
            NumberField("Frequency correction (PPM)",edit.rtlPpm,!running){edit=edit.copy(rtlPpm=it)}
            Toggle("Bias-Tee (~4.5 V DC)",edit.rtlBiasTee,!running){edit=edit.copy(rtlBiasTee=it)}
            Text("Direct USB OTG for RTL2832U dongles with R820T / R820T2 / R828D tuners (including RTL-SDR Blog V3/V4). Keep Bias-Tee OFF unless powering an active LNA/antenna; DC-shorted antennas may damage the dongle.",color=Dim,fontSize=11.sp)
        }}
        if(matches("FLIPPER ZERO external probe"))item{Frame("FLIPPER ZERO",Modifier.testTag("flipper-settings")){
            Toggle("External CC1101 module, if fitted",edit.flipperExternal,!running){edit=edit.copy(flipperExternal=it)}
            Text("A CC1101 board on the Flipper's GPIO header. Every firmware sends on it; only doctor-firmware also receives on it. Without one, or for what the firmware cannot do on it, the built-in radio is used. The radio set in the Flipper's own Sub-GHz app does not apply here.",color=Dim,fontSize=12.sp)
            OutlinedButton(onClick=probeFlipper,enabled=!running){Text("Probe the Flipper")}
            val probe by Hub.flipperProbe.collectAsStateWithLifecycle()
            probe.forEach{Text(it,fontSize=12.sp,color=Dim)}
        }}
        if(matches("TRANSMIT "))item{Frame("TRANSMIT"){Choice("TX power",txPowerLabel(edit.txVga,edit.txAmp),TX_POWER_STEPS.map{(g,a)->txPowerLabel(g,a)},!running){label->TX_POWER_STEPS.firstOrNull{(g,a)->txPowerLabel(g,a)==label}?.let{(g,a)->edit=edit.copy(txVga=g,txAmp=a)}};Text("Replay, Send next code and the car and gate buttons (in a signal's details) transmit through the HackRF with this TX gain and RF amplifier, as desktop KAT does. Receiving pauses for a transmission. Transmit only to systems you own or may test.",color=Dim,fontSize=11.sp)}}
        if(matches("FREQUENCY HOPPING dwell interval frequencies"))item{Frame("FREQUENCY HOPPING"){Toggle("Hop",edit.hopping,!running){edit=edit.copy(hopping=it)};OutlinedTextField(edit.hopFrequencies,{edit=edit.copy(hopFrequencies=it)},label={Text("Frequencies in MHz, separated by commas")},enabled=!running,modifier=Modifier.fillMaxWidth());NumberField("Time per frequency (ms)",edit.hopDwellMs,!running){edit=edit.copy(hopDwellMs=it)};Text("Hop continuously cycles through the list at the set interval, without waiting for a signal to end. A transmission crossing a hop may be incomplete. IQ recording uses one fixed frequency.",color=Dim,fontSize=11.sp)}}
        if(matches("SIGNAL / DETECTION "))item{Frame("SIGNAL / DETECTION"){Text("Original KAT DSP: carrier detection, channel filtering, adaptive AM/FM thresholds and pulse extraction. Bursts close after 80 ms of silence. Legacy manual detector settings do not control this pipeline.",color=Dim,fontSize=12.sp);Toggle("Show unknown signals",edit.showUnknown,!running){edit=edit.copy(showUnknown=it)};Toggle("Merge duplicates",edit.ignoreDuplicates,!running){edit=edit.copy(ignoreDuplicates=it)}}}
        if(matches("SESSION / ARCHIVE maximum quota session raw export font size keep screen on"))item{Frame("SESSION / ARCHIVE"){NumberField("Recent session limit",edit.maxCaptures,!running){edit=edit.copy(maxCaptures=it)};NumberField("IQ quota (MB)",edit.recordingQuotaMb,!running){edit=edit.copy(recordingQuotaMb=it)};Toggle("Save session automatically",edit.autosave,!running){edit=edit.copy(autosave=it)};Toggle("Include RAW pulses in JSON export",edit.includeRaw,!running){edit=edit.copy(includeRaw=it)};Toggle("Keep screen on",edit.keepScreen,!running){edit=edit.copy(keepScreen=it)};NumberField("Signal text size",edit.fontSize,!running){edit=edit.copy(fontSize=it)}}}
        item{Toggle("Auto-save radio settings",look.auto,true){update(look.copy(auto=it))};Button(onClick=::save,enabled=!running,modifier=Modifier.fillMaxWidth()){Text("Save settings")};Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){TextButton(onClick={reset=true},enabled=!running){Text("Restore defaults",color=MaterialTheme.colorScheme.error,fontSize=12.sp)}};OutlinedButton(onClick=import,enabled=!running,modifier=Modifier.fillMaxWidth()){Text("Import KAT config.ini / RAW / FOB")};if(running)Text("Stop RX to change settings.",color=Cyan)}

    }
}

@Composable private fun AboutPage(){
    val uriHandler=androidx.compose.ui.platform.LocalUriHandler.current
    var whatsNew by rememberSaveable{mutableStateOf(false)}
    if(whatsNew)WhatsNew{whatsNew=false}
    LazyColumn(Modifier.testTag("about-list"),verticalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(bottom=24.dp)){
        item{Text("About",style=MaterialTheme.typography.headlineMedium)}
        item{Frame("KAT MOBILE"){Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){OutlinedButton(onClick={whatsNew=true}){Text("What's new")};OutlinedButton(onClick={uriHandler.openUri("https://kat.karazajac.io/")}){Text("Kara Zajac ↗")}};OutlinedButton(
            onClick={uriHandler.openUri("https://github.com/KaraZajac/KAT-Mobile")},
            modifier=Modifier.fillMaxWidth()
        ){Text("Explore KAT Mobile on GitHub ↗")};Text("KAT Mobile RX ${BuildConfig.VERSION_NAME}\nReceive core: KAT ${BuildConfig.KAT_CORE}\nRadios: HackRF (RX + TX) · RTL-SDR R820T/R820T2/R828D (RX only) · Flipper Zero (RX + TX, its command line)\nConnection: Android USB Host, no root or external driver required.",fontSize=12.sp,color=Dim);Text("${NativeDecoder.protocols.size} native KAT receive decoders, plus Nexus/TFA and Rubicson/Solight sensors. A format match does not confirm a manufacturer; not every physical model has been verified.",fontSize=12.sp,color=Dim);Text("KAT's receive core identifies each signal, and KAT's encoders send Replay, Send next code and the car and gate buttons through the HackRF or a Flipper Zero (a signal's details, Transmit). Key recovery is not part of the app. Imported FOB metadata is preserved.",fontSize=12.sp,color=Dim);Text("Data stays on this device. Sessions use Android Keystore encryption; IQ recordings are stored in app-private storage. No network permission.",fontSize=12.sp,color=Dim);Text("KAT source: BSD-3-Clause, © 2026 .kara. Embedded RTL-SDR control driver adapted from rtl-sdr-rs (MPL-2.0). Original license notices are included in the project and APK.",fontSize=11.sp,color=Dim)}}
        item{Surface(color=androidx.compose.ui.graphics.lerp(Panel,Cyan,.08f),shape=RoundedCornerShape(8.dp),modifier=Modifier.fillMaxWidth().testTag("kara-thanks")){
            Column(Modifier.fillMaxWidth().padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally){
                Text("Thank you",color=Cyan,fontFamily=FontFamily.Serif,fontStyle=androidx.compose.ui.text.font.FontStyle.Italic,fontSize=21.sp)
                Text("Thank you, Kara, for supporting me in developing the Android app.",textAlign=androidx.compose.ui.text.style.TextAlign.Center,fontSize=13.sp)
                Spacer(Modifier.height(6.dp));Text("CooKie",color=Green,fontFamily=FontFamily.Serif,fontWeight=FontWeight.Bold,letterSpacing=1.sp)
            }
        }}
    }
}

@Composable private fun WhatsNew(close:()->Unit){
    AlertDialog(onDismissRequest=close,title={Text("What's new · ${BuildConfig.VERSION_NAME}")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("VAG: the next code as the remote counts",color=Green,fontWeight=FontWeight.Bold)
        Text("\"Send next code\" moved a VAG remote's counter 3 a press, as only the Audi A3's remotes do. A 2018 Audi Q3, Passats, the Golf 4 and Skoda and Seat remotes move it 1 and now get the code they send next. And about one A3 press in five is no longer shown as a remote with a random serial.")
        Text("Live frequencies, a signal library and IQ analysis",color=Green,fontWeight=FontWeight.Bold)
        Text("By CooKie. Receive shows the carrier or burst centre each press was heard on, and the spectrum keeps short bursts, with peak hold, a marker and tuning to it. Every capture stays in an encrypted library on the phone after it leaves the recent session: search it, group it by protocol, compare two waveforms, export one again. IQ analyses are saved and can be reopened. Themes, detection alerts, shortcuts, searchable settings and an About tab.")
        Text("KAT 1.34.4's receive core",color=Green,fontWeight=FontWeight.Bold)
        Text("Updated to KAT 1.34.4's core. KAT 1.34.4 transmits at the captured remote's clock and keeps the Fiat V1 key the same across a counter wrap, both on the desktop; KAT Mobile tracks the same receive core.")
        Text("Faster start with a big saved session",color=Green,fontWeight=FontWeight.Bold)
        Text("A big saved session was decrypted and read on the main thread before the first screen, long enough on a full one for Android to report the app as not responding. It is read in the background now while the app shows \"Opening the saved session…\"; nothing is saved over it until it is in, and reception waits for it.")
        Text("Next code after a repeated press",color=Green,fontWeight=FontWeight.Bold)
        Text("\"Send next code\" from LATEST RECEIVED SIGNAL sent the same code again once a repeat of the press had come in, and a car ignores a code it has seen. The panel now shows the list entry the repeat joined, and follows it after a send.")
        Text("Bug fixes",color=Green,fontWeight=FontWeight.Bold)
        Text("Stop and Record no longer crash the app. An export no longer leaves an empty file when the screen is rebuilt while the file picker is open, the app imports its own session exports up to the 32 MB it saves, and a desktop config.ini imports as KAT writes it. A capture is never sent outside 300–928 MHz.")
        Text("External CC1101 on a Flipper Zero",color=Green,fontWeight=FontWeight.Bold)
        Text("Settings, FLIPPER ZERO: ask the Flipper for a CC1101 module on its GPIO header, falling back to its built-in radio. Every firmware sends on the module; doctor-firmware also receives on it. \"Probe the Flipper\" shows what its firmware and radios offer, without receiving or sending.")
        Text("Fiat remotes read more often",color=Green,fontWeight=FontWeight.Bold)
        Text("A Fiat V1 (HITAG2) remote sends one full frame per press, so a single pulse the radio bent lost the press. KAT now takes pulses up to 150 µs off where the Flipper firmwares take 100: on a tester's recordings of 300 presses, 185 frames instead of 132, each one checked by the remote's key.")
        Text("Three more remotes transmit",color=Green,fontWeight=FontWeight.Bold)
        Text("AstroStart 2000, Audiovox PRO and Compustar remotes send fixed codes, and FoxFW 2.1.1 now replays them; KAT does the same, pulse for pulse, from a capture or an imported key.")
        Text("BelKorn gate remotes",color=Green,fontWeight=FontWeight.Bold)
        Text("A new decoder for gate and barrier remotes sold as Korn, BelGate, Furniteh and other brands. Their rolling code is not encrypted, so KAT can send a remote's next press, with any of its buttons.")
        Text("Subaru V2 remote",color=Green,fontWeight=FontWeight.Bold)
        Text("A decoder for an Australian 433.92 MHz Subaru remote-head key (FoxFW names it after the Liberty GT). Its rolling code is encrypted, so KAT identifies the remote and its key ID and can replay a press, but does not make new codes.")
        Text("Flipper Zero over USB OTG",color=Green,fontWeight=FontWeight.Bold)
        Text("A Flipper Zero receives and transmits, as with desktop KAT: its command line streams the pulses its CC1101 hears, and KAT cuts each frame its decoders find out of the noise; a transmission is written to its SD card and played. No IQ, so no spectrum, recording or hopping. Close any app on the Flipper first.")
        Text("Sent where it was heard",color=Green,fontWeight=FontWeight.Bold)
        Text("A capture goes out on the frequency its remote was heard on, the tuned frequency plus the offset KAT's receiver measured, and so do its .sub and .fob exports. Ford V1 remotes get their whole press (three sends, flags 00, 08 and 10).")
        Text("One entry per press",color=Green,fontWeight=FontWeight.Bold)
        Text("Every press and button of a remote is its own signal (a Ford V1 remote's presses were counted as one), and noise is no longer read as a Siemens or Microchip remote.")
        Text("KAT ${BuildConfig.KAT_CORE} receive core",color=Green,fontWeight=FontWeight.Bold)
        Text("This release's core is KAT ${BuildConfig.KAT_CORE}'s: its ${NativeDecoder.protocols.size} decoders and its encoders, with Ford V1's whole press, the Siemens and Microchip noise checks, and the Flipper Zero's console session, which KAT Mobile uses unchanged.")
        Text("RTL-SDR over USB OTG",color=Green,fontWeight=FontWeight.Bold)
        Text("Direct receive-only support for RTL2832U dongles with R820T, R820T2 and R828D tuners (including RTL-SDR Blog V3/V4) over Android's USB Host API — no root and no external driver app required. Includes live CU8 spectrum/waterfall, frequency hopping, .cu8 IQ recording, auto/manual tuner gain, PPM correction and optional bias-tee.")
        Text("1.30.0",color=Dim,fontWeight=FontWeight.Bold)
        Text("Transmit",color=Green,fontWeight=FontWeight.Bold)
        Text("KAT Mobile transmits through the HackRF, as KAT does. Replay sends a capture's pulses; a car remote's Lock, Unlock, Trunk and Panic and a gate remote's Send next code and buttons come from KAT's encoders, and a rolling code's counter advances with every press. Receiving pauses for a transmission; TX power is in Settings.")
        Text("KAT 1.30.0 receive core",color=Green,fontWeight=FontWeight.Bold)
        Text("KAT Mobile's version now follows KAT's: that release's receive core was KAT 1.30.0's, with KAT's decoders, its encoders, and KAT's embedded keys, which it now loads at start as KAT does: the Kia V3/V4, V5 and V6, VAG, PSA, Ford V1, BMW V3 and Audi V3 decoders decrypt with them.")
        Text("KAT's official Android app",color=Green,fontWeight=FontWeight.Bold)
        Text("KAT Mobile is now built and tested from github.com/KaraZajac/KAT-Mobile on every change. Its application ID is io.karazajac.katmobile, so it installs beside the earlier test builds; the notification's Stop button is now in English.")
        Text("0.8.0",color=Dim,fontWeight=FontWeight.Bold)
        Text("English edition",color=Green,fontWeight=FontWeight.Bold)
        Text("All screens, settings, notifications and app messages are now in English.")
        Text("KAT 1.29.0 receive core",color=Green,fontWeight=FontWeight.Bold)
        Text("${NativeDecoder.protocols.size} native receive decoders (previously 150), with decoder fixes and improved recognition of BMW, Fiat/Maserati, Ford, Honda, PSA and other formats. The supported-protocol catalog lists the formats included in this build.")
        Text("New format recognition",color=Green,fontWeight=FontWeight.Bold)
        Text("New upstream receive formats include BMW FZV, Subaru V1, Lexus UX, Volvo S40 and PSA 2-Button. Recognition does not guarantee compatibility with every physical remote.")
        Text("Monitoring and capture compatibility",color=Green,fontWeight=FontWeight.Bold)
        Text("Grouped history, the latest-reception panel, all saved RAW pulses and FOB/SUB/JSON export are retained. Fixed-dwell hopping runs independently of signal detection; a hop can interrupt a transmission.")
        Text("Android scope",color=Green,fontWeight=FontWeight.Bold)
        Text("This is a receive-only Android adaptation. Desktop TX/replay, key recovery, per-remote Nissan tagging, additional radio drivers and terminal tools are not Android features. Existing FOB metadata is preserved.")
        Text("Thanks, Kara",color=Green,fontWeight=FontWeight.Bold)
        Text("Thank you, Kara, for supporting me in developing the Android app. CooKie")
    }},confirmButton={TextButton(onClick=close){Text("Close")}})
}

@Composable private fun ProtocolCatalog(close:()->Unit){
    var search by remember{mutableStateOf("")}
    val entries=remember(search){NativeDecoder.protocols.filter{it.name.contains(search,true)||it.format.contains(search,true)}}
    AlertDialog(onDismissRequest=close,containerColor=Panel,tonalElevation=0.dp,titleContentColor=Green,textContentColor=Dim,title={Text("KAT RX · ${NativeDecoder.protocols.size}")},text={
        Column(Modifier.fillMaxWidth().heightIn(max=450.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            OutlinedTextField(search,{search=it},label={Text("Search protocols")},singleLine=true,modifier=Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp)){
                items(entries,key={it.name}){p->Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally){Text(p.name,color=Green,fontFamily=MeterFont,fontSize=13.sp);Text("${p.rf} · ${p.coding}\n${p.format}",textAlign=androidx.compose.ui.text.style.TextAlign.Center,fontSize=11.sp,color=Dim)}}
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Close")}})
}
/** While the saved session is read at start ([Hub.startLoad]). */
@Composable private fun Opening(){
    Surface(Modifier.fillMaxSize().testTag("opening")){
        Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally){
            CircularProgressIndicator(color=Green)
            Spacer(Modifier.height(16.dp))
            Text("Opening the saved session…",color=Dim,fontFamily=MeterFont)
        }
    }
}
@Composable internal fun Choice(label:String,value:String,values:List<String>,enabled:Boolean,change:(String)->Unit){var open by remember{mutableStateOf(false)};Box{OutlinedButton(onClick={open=true},enabled=enabled,modifier=Modifier.fillMaxWidth()){Text("$label: $value",modifier=Modifier.weight(1f));Icon(Icons.Outlined.ExpandMore,null)};DropdownMenu(expanded=open,onDismissRequest={open=false}){values.forEach{v->DropdownMenuItem(text={Text(v)},onClick={change(v);open=false})}}}}
@Composable internal fun Toggle(label:String,value:Boolean,enabled:Boolean,change:(Boolean)->Unit){Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(label,modifier=Modifier.weight(1f),fontSize=13.sp);Switch(checked=value,onCheckedChange=change,enabled=enabled)}}
@Composable private fun NumberField(label:String,value:Int,enabled:Boolean,change:(Int)->Unit){var text by remember(value){mutableStateOf(value.toString())};OutlinedTextField(text,{text=it;it.toIntOrNull()?.let(change)},label={Text(label)},singleLine=true,enabled=enabled,modifier=Modifier.fillMaxWidth())}

@Composable private fun Archive(status:RadioStatus){
    val context=androidx.compose.ui.platform.LocalContext.current;val scope=rememberCoroutineScope()
    var refresh by remember{mutableIntStateOf(0)}
    var reportKey by rememberSaveable{mutableStateOf<String?>(null)}
    remember(reportKey){reportKey?.let{AnalysisHistory.read(context,android.net.Uri.parse(it))}}?.let{AnalysisView(it){reportKey=null}}
    val settings by Hub.settings.collectAsStateWithLifecycle()
    val files=remember(refresh,status.recording){File(context.getExternalFilesDir(null),"recordings").listFiles().orEmpty().filter{it.extension in listOf("cs8","cu8")}.sortedByDescending{it.lastModified()}}
    // The recording the picker is open for, by path: kept when the activity is recreated meanwhile (it was
    // lost, and the picked file left empty).
    var selected by rememberSaveable{mutableStateOf<String?>(null)};var busy by remember{mutableStateOf(false)}
    val offline by Hub.offlineBusy.collectAsStateWithLifecycle()
    var imported by rememberSaveable{mutableStateOf<String?>(null)}
    val importedReport=remember(imported,offline){imported?.let{AnalysisHistory.read(context,android.net.Uri.parse(it))}}
    var pendingDelete by rememberSaveable{mutableStateOf<String?>(null)}
    pendingDelete?.let{path->
        val target=File(path)
        AlertDialog(onDismissRequest={pendingDelete=null},containerColor=Panel,
            title={Text("Delete this recording?")},text={Text(target.name+"\n\nThis also removes its saved analysis.")},
            dismissButton={TextButton(onClick={pendingDelete=null}){Text("No")}},
            confirmButton={TextButton(enabled=!offline&&!busy&&status.recording!=target.name,onClick={
                pendingDelete=null
                if(target.delete()){
                    File(path+".json").delete()
                    AnalysisHistory.remove(context,android.net.Uri.fromFile(target))
                    refresh++
                }else Hub.notice.value="Could not delete recording"
            }){Text("Yes, delete",color=MaterialTheme.colorScheme.error)}})
    }
    val iqImport=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)runCatching{Hub.analyze(context,uri);imported=uri.toString()}.onFailure{Hub.notice.value=it.message.orEmpty()}}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->val file=selected?.let(::File);selected=null;if(uri!=null&&file!=null)scope.launch{busy=true;try{withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri,"wt")!!.use{out->file.inputStream().use{it.copyTo(out)}}};Hub.notice.value="IQ recording exported"}catch(e:Exception){Hub.notice.value=e.message?:"Export failed"}finally{busy=false}}}
    LazyColumn(verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=20.dp)){
        item{Text("IQ archive",fontSize=28.sp,fontWeight=FontWeight.Bold);Text("CS8 / CU8 · raw complex samples",color=Dim,fontSize=12.sp);Row{TextButton(onClick={refresh++}){Text("Refresh")};TextButton(onClick={if(offline)Hub.cancelAnalysis()else iqImport.launch(arrayOf("*/*"))},enabled=!status.running){Text(if(offline)"Cancel analysis"else"Analyze IQ file")}}}
        if(status.radioKind!=RadioKind.FLIPPER)item{RecordingBudget(if(status.running)status.activeSampleRate else settings.sampleRate,settings.recordingQuotaMb,status.recordingBytes,status.recording.isNotBlank())}
        if(importedReport!=null)item{OutlinedButton(onClick={reportKey=imported}){Text("View analysis · "+importedReport.name)}}
        if(files.isEmpty())item{EmptyState("No IQ recordings","Enable recording during USB reception.")}
        items(files,key={it.path}){file->val fileUri=android.net.Uri.fromFile(file)
            val saved=remember(file.path,offline,refresh){AnalysisHistory.read(context,fileUri)}
            Frame(file.name){Text(size(file.length()),color=Dim)
            if(saved!=null)OutlinedButton(onClick={reportKey=fileUri.toString()}){Text("View analysis")}
            Row{TextButton(onClick={runCatching{Hub.analyze(context,android.net.Uri.fromFile(file))}.onFailure{Hub.notice.value=it.message.orEmpty()}},enabled=!status.running&&!offline&&file.name!=status.recording){Text("Analyze")};TextButton(onClick={selected=file.path;export.launch(file.name)},enabled=!busy&&file.name!=status.recording){Text("Export")};TextButton(onClick={pendingDelete=file.path},enabled=!offline&&!busy&&file.name!=status.recording){Text("Delete",color=MaterialTheme.colorScheme.error)}}}}
        item{Frame("ACTIVITY LOG"){
            val logs by Hub.logs.collectAsStateWithLifecycle()
            if(logs.isEmpty())Text("No entries",color=Dim,fontSize=12.sp)
            else Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
                logs.takeLast(12).asReversed().forEachIndexed{index,line->
                    if(index>0)HorizontalDivider(color=Dim.copy(alpha=.18f))
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        Text(line.substringBefore(' '),fontFamily=MeterFont,fontSize=11.sp,color=Cyan)
                        Text(line.substringAfter(' '),fontSize=12.sp,lineHeight=16.sp)
                    }
                }
            }
            TextButton(onClick=Hub::clearLog,enabled=logs.isNotEmpty()){Text("Clear log")}
        }}
    }
}

@Composable private fun RecentRows(rows:List<Capture>,font:Int,open:(Capture)->Unit){
    val columns=when(LocalLook.current.layout){"One column"->1;"Two columns"->2;else->if(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp>=600)2 else 1}
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){rows.chunked(columns).forEach{line->
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){line.forEach{c->Box(Modifier.weight(1f)){CaptureRow(c,font){open(c)}}};if(line.size<columns)Spacer(Modifier.weight(1f))}
    }}
}
