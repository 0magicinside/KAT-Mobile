package app.katmobile

import androidx.core.content.edit

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import android.app.PendingIntent
import android.content.*
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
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
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

internal fun frequency(hz:Long)="%.3f MHz".format(Locale.US,hz/1e6)
private fun time(ms:Long)=SimpleDateFormat("HH:mm:ss",Locale.getDefault()).format(Date(ms))
private fun dateTime(ms:Long)=SimpleDateFormat("dd.MM.yyyy. · HH:mm:ss",Locale.getDefault()).format(Date(ms))
private fun shortDateTime(ms:Long)=SimpleDateFormat("dd.MM. · HH:mm",Locale.getDefault()).format(Date(ms))
private fun size(bytes:Long)=when{bytes>=1024*1024->"%.1f MB".format(bytes/1048576.0);bytes>=1024->"%.0f KB".format(bytes/1024.0);else->"$bytes B"}

/** Takes away the file a picker made for an export that did not happen; one the user chose to overwrite has content and stays. */
internal fun deleteIfEmpty(resolver:android.content.ContentResolver,uri:android.net.Uri){
    runCatching{
        val size=resolver.query(uri,arrayOf(android.provider.OpenableColumns.SIZE),null,null,null)?.use{if(it.moveToFirst()&&!it.isNull(0))it.getLong(0) else null}
        if(size==0L)android.provider.DocumentsContract.deleteDocument(resolver,uri)
    }
}

class MainActivity:ComponentActivity(){
    private var incomingZip by mutableStateOf<android.net.Uri?>(null)
    private fun acceptZip(intent:Intent) {
        val uri=when(intent.action){
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> androidx.core.content.IntentCompat.getParcelableExtra(intent,Intent.EXTRA_STREAM,android.net.Uri::class.java)
            else -> null
        } ?: return
        if(uri.scheme=="content" && uri.authority!=null) incomingZip=uri
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptZip(intent)
    }
    private val links by viewModels<DeviceLinks>()
    private val permissionAction="app.katmobile.USB_PERMISSION"
    private val txPermissionAction="app.katmobile.USB_PERMISSION_TX"
    private val probePermissionAction="app.katmobile.USB_PERMISSION_PROBE"
    private val deviceChoices=kotlinx.coroutines.flow.MutableStateFlow<List<android.hardware.usb.UsbDevice>>(emptyList())
    private val receiver=object:BroadcastReceiver(){override fun onReceive(context:Context,intent:Intent){
        // Locked with one of KAT Mobile's own screens open: onStop has come and gone, so this is the leaving.
        if(intent.action==Intent.ACTION_SCREEN_OFF){
            if(ownScreen)leftApp()
            AppLock.background(screenOff=true)
            return
        }
        if(AppLock.locked)return
        if(intent.action==permissionAction||intent.action==txPermissionAction||intent.action==probePermissionAction){
            @Suppress("DEPRECATION")val device=intent.getParcelableExtra<android.hardware.usb.UsbDevice>(UsbManager.EXTRA_DEVICE)
            val usb = getSystemService(UsbManager::class.java)
            val granted = device != null && usb.hasPermission(device)
            links.update(usb, SdrDevices.devices(usb), if (granted) null else device)
            if(device==null||!granted){Hub.pendingTx.set(null);Hub.notice.value="USB permission was not granted"}
            // Asked for a transmission: it goes out now (Hub.pendingTx); a probe runs; else reception starts.
            else RadioService.action(this@MainActivity,when(intent.action){txPermissionAction->"TX";probePermissionAction->"PROBE";else->"START"},device.deviceName)
        }
    }}
    private val nearby=registerForActivityResult(ActivityResultContracts.RequestPermission()){ allowed ->
        if(allowed && !AppLock.locked) PocketBle.choose(this) else Hub.notice.value="Nearby devices permission is required for Bluetooth."
    }
    private fun choosePocket(){
        if(Build.VERSION.SDK_INT>=31 && checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            nearby.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
        else PocketBle.choose(this)
    }
    private val notifications=registerForActivityResult(ActivityResultContracts.RequestPermission()){}
    override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState)
        AppLock.init(this)
        if(AppLock.enabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        Hub.initialize(this)
        if(!NativeDecoder.available)Hub.notice.value="The native KAT core could not be loaded. Only basic decoders are available; check the APK architecture."
        val filter=IntentFilter().apply{addAction(permissionAction);addAction(txPermissionAction);addAction(probePermissionAction);addAction(Intent.ACTION_SCREEN_OFF)}
        androidx.core.content.ContextCompat.registerReceiver(this,receiver,filter,androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        // The saved session is read off the main thread (Hub.startLoad); nothing can change it until it is in.
        if(savedInstanceState==null) acceptZip(intent)
        else{incomingZip=savedInstanceState.getString("incomingZip")?.let(android.net.Uri::parse);picker=savedInstanceState.getString("picker")}
        setContent { InstrumentTheme {
            SecurityHost(this) {
            if (AppLock.locked) VaultUnlock() else {
                val opening by Hub.loading.collectAsStateWithLifecycle()
                if(opening) Opening() else App(links,::startRadio,::startDevice,deviceChoices,{deviceChoices.value=emptyList()},::startTransmit,::startProbe,::choosePocket,incomingZip,{incomingZip=null})
            }
            }
        } }
        if(!AppLock.locked && Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    private fun startRadio(){
        if(PocketBle.active.value) return
        try{
            check(!Hub.offlineBusy.value){"Stop IQ file analysis first"}
            val manager=getSystemService(UsbManager::class.java);val devices=SdrDevices.devices(manager).filterNot(SdrDevices::isFlipper)
            if(devices.isEmpty()){Hub.notice.value="No HackRF or RTL-SDR found. Connect it with a USB OTG cable and, if needed, a powered hub.";return}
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
                // Without a USB radio, a Flipper on Bluetooth sends it (KAT Pocket Remote 0.13+).
                if(PocketBle.canTransmit){PocketBle.transmit(request);return}
                val hasRtl=SdrDevices.devices(manager).any(SdrDevices::isRtlSdr)
                Hub.notice.value=when{
                    hasRtl->"RTL-SDR is receive-only. Connect a HackRF or a Flipper Zero to transmit."
                    PocketBle.active.value->"This KAT Pocket Remote cannot transmit. Install Remote 0.13 on the Flipper, or connect a HackRF or the Flipper with a USB cable."
                    else->"No HackRF or Flipper Zero to transmit with. Connect one with a USB OTG cable and, if needed, a powered hub."
                }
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
    override fun onSaveInstanceState(out:Bundle){super.onSaveInstanceState(out);out.putString("incomingZip",incomingZip?.toString());out.putString("picker",picker)}
    /**
     * KAT Mobile opened a screen of its own (a file picker, the share sheet, a permission or Bluetooth
     * switch-on request): going to it is not leaving the app, so Flipper RX goes on even with "Keep connected
     * RX running in background" off. It stopped on every Import, Export and "Open from phone" (a Bluetooth
     * Flipper had to be connected again). Every launch from this activity, a result launcher's included,
     * comes through here. Cleared when the activity resumes (a dialog that covers only part of it never stops
     * it); locking the phone while such a screen is open still counts as leaving (the receiver's SCREEN_OFF).
     */
    private var ownScreen=false
    private val filePickers=setOf(Intent.ACTION_CREATE_DOCUMENT,Intent.ACTION_OPEN_DOCUMENT,Intent.ACTION_OPEN_DOCUMENT_TREE,Intent.ACTION_GET_CONTENT)
    /** The action of the app's own file picker while it is open: the vault stays open behind it ([vaultDelayMs]). */
    private var picker:String?=null
    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent:Intent,requestCode:Int,options:Bundle?){
        ownScreen=true
        if(intent.action in filePickers)picker=intent.action
        try{super.startActivityForResult(intent,requestCode,options)}catch(e:RuntimeException){ownScreen=false;picker=null;throw e}
    }
    /**
     * A file picker's answer to an app the vault locked meanwhile (the screen went off, or the picker stayed open
     * for longer than [PICKER_MS]): the page that asked is gone, so nothing is read or written. It is said once
     * the vault is open again, and the empty file the picker made for an export goes.
     */
    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        val asked=picker
        picker=null
        if(asked==null || resultCode!=RESULT_OK || !AppLock.locked){super.onActivityResult(requestCode,resultCode,data);return}
        AppLock.afterUnlock="The vault locked while the file picker was open, so nothing was imported or exported. Try again."
        val uri=data?.data
        val resolver=applicationContext.contentResolver
        if(asked==Intent.ACTION_CREATE_DOCUMENT && uri!=null)Thread{deleteIfEmpty(resolver,uri)}.start()
    }
    /** "Keep connected RX running in background" off: leaving KAT Mobile, locking the phone included, stops Flipper reception. */
    private fun leftApp(){
        if(ConnectedRx.appearance(this).backgroundRx)return
        if(PocketBle.active.value)PocketBle.stop()
        else if(Hub.status.value.running && Hub.status.value.radioKind==RadioKind.FLIPPER)RadioService.action(this,"STOP")
    }
    override fun onStart(){AppLock.foreground();super.onStart();ConnectedRx.visible=true;ownScreen=false}
    override fun onResume(){AppLock.foreground();super.onResume();ownScreen=false;picker=null}
    override fun onDestroy(){
        // During active background RX the foreground service owns the radio.
        val receiving=PocketBle.active.value && Hub.status.value.running
        // Not when Android only recreates the activity (dark mode, unfolding): that ended reception with background RX off.
        if(!isChangingConfigurations && (!ConnectedRx.appearance(this).backgroundRx || !receiving)) PocketBle.stop()
        unregisterReceiver(receiver)
        super.onDestroy()
    }
    override fun onStop(){super.onStop();ConnectedRx.visible=false
        if(!isChangingConfigurations && !ownScreen)leftApp()
        if(!isChangingConfigurations) AppLock.background(picker=picker!=null)
        Hub.persist()}
}

@Composable internal fun Frame(title:String,modifier:Modifier=Modifier,action:(@Composable ()->Unit)?=null,content:@Composable ColumnScope.()->Unit){
    val panel = if (LocalLiveTile.current) modifier.testTag("live-frame") else modifier
    if (!LocalStyle.current.classic) {
        VaultSection(title,panel,action,content)
        return
    }
    Column(panel.fillMaxWidth().background(Panel,RoundedCornerShape(6.dp)).padding(horizontal=14.dp,vertical=10.dp + LocalFrameInset.current),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Row(Modifier,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Spacer(Modifier.size(3.dp,12.dp).background(Cyan));Text(title,color=Cyan,fontSize=11.sp,letterSpacing=1.2.sp,fontFamily=MeterFont,fontWeight=FontWeight.Bold)
            if (action != null) { Spacer(Modifier.weight(1f)); action() }
        };content()
    }
}

@Composable private fun App(
    links: DeviceLinks,
    start:()->Unit,
    pickDevice:(android.hardware.usb.UsbDevice)->Unit,
    deviceChoicesFlow:kotlinx.coroutines.flow.StateFlow<List<android.hardware.usb.UsbDevice>>,
    dismissDevices:()->Unit,
    transmit:(Hub.TxRequest)->Unit,
    probeFlipper:()->Unit,
    choosePocket:()->Unit,
    incomingZip:android.net.Uri?, dismissZip:()->Unit
){
    var updateCheck by remember { mutableIntStateOf(0) }
    UpdatePrompt(updateCheck)
    val pocketActive by PocketBle.active.collectAsStateWithLifecycle()
    val pocketChoice by PocketBle.selected.collectAsStateWithLifecycle()
    val s by Hub.settings.collectAsStateWithLifecycle();val status by Hub.status.collectAsStateWithLifecycle()
    val captures by Hub.captures.collectAsStateWithLifecycle();val notice by Hub.notice.collectAsStateWithLifecycle()
    val latestReception by Hub.latestReception.collectAsStateWithLifecycle()
    val offline by Hub.offlineBusy.collectAsStateWithLifecycle()
    val deviceChoices by deviceChoicesFlow.collectAsStateWithLifecycle()
    val context=androidx.compose.ui.platform.LocalContext.current
    val scope=rememberCoroutineScope()
    val look=LocalLook.current
    val update=LocalUpdate.current
    val devicesOpen by PocketBle.devicePicker.collectAsStateWithLifecycle()

    var showBleAlerts by rememberSaveable { mutableStateOf(false) }
    if(showBleAlerts) AlertDialog(onDismissRequest={showBleAlerts=false},title={Text("Detection alerts")},text={Column {
        Toggle("Detection sound",look.sound,true){update(look.copy(sound=it))}
        Toggle("Detection vibration",look.vibration,true){update(look.copy(vibration=it))}
        Toggle("New protocols only",look.unique,true){update(look.copy(unique=it))}
        if(look.muted) TextButton(onClick={update(look.copy(muted=false))}){Text("Alerts muted · Unmute")}
        TextButton(onClick={alertSignal(context,look)},enabled=!look.muted && (look.sound || look.vibration)){Text("Test alert")}
    }},confirmButton={TextButton(onClick={showBleAlerts=false}){Text("Done")}})
    var resetFlipper by rememberSaveable { mutableStateOf(false) }
    if(resetFlipper) AlertDialog(onDismissRequest={resetFlipper=false},title={Text("Reset display to defaults?")},text={Text("Restore the Flipper graph heights, USB scale and pulse range.")},
        confirmButton={TextButton(onClick={val defaults=Appearance();update(look.copy(reviewHeight=defaults.reviewHeight,flipperHeight=defaults.flipperHeight,usbPlotCeiling=defaults.usbPlotCeiling,pulseRangeDb=defaults.pulseRangeDb));resetFlipper=false}){Text("Yes, reset")}},
        dismissButton={TextButton(onClick={resetFlipper=false}){Text("No")}})
    var files by rememberSaveable { mutableStateOf(false) }
    if(files) SdBrowser(pocketActive || status.running || offline) {files=false}
    var quick by rememberSaveable{mutableStateOf(false)}
    val manager=remember{context.getSystemService(UsbManager::class.java)}
    var radios by remember{mutableStateOf(SdrDevices.devices(manager))}
    val sdrRadios=radios.filterNot(SdrDevices::isFlipper)
    val usbFlipper=radios.firstOrNull(SdrDevices::isFlipper)
    var companionCheck by rememberSaveable { mutableStateOf(false) }

    val btReady by PocketBle.ready.collectAsStateWithLifecycle()
    val attached=sdrRadios.isNotEmpty()
    val book = links.book
    var showConnection by rememberSaveable { mutableStateOf(false) }
    fun refreshRadios() {
        radios = SdrDevices.devices(manager)
        links.update(manager, radios)
    }
    val session by RxHealth.state.collectAsStateWithLifecycle()
    val usbRate = session?.takeIf { it.port.continuous && !it.ended && it.start == status.usbRxStartedMs }
        ?.last?.takeUnless { it.condition == RxCondition.STARTING }?.speed ?: status.bytesPerSecond
    if (showConnection) {
        val recent = (book.events + session?.events.orEmpty()).sortedByDescending { it.time }.take(8)
        ConnectionDetails(book.copy(events = recent), ::refreshRadios, {
            links.clearHistory()
            RxHealth.clear()
        }, session) { showConnection = false }
    }
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(context,lifecycle){
        val watcher=object:BroadcastReceiver(){override fun onReceive(c:Context,i:Intent){if(i.action==UsbManager.ACTION_USB_DEVICE_DETACHED && i.getParcelableExtra<android.hardware.usb.UsbDevice>(UsbManager.EXTRA_DEVICE)?.deviceName==Hub.verifiedFlipperUsb.value) Hub.verifiedFlipperUsb.value=null;refreshRadios()}}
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
    LaunchedEffect(Unit){Hub.detections.collect{event->val a=alerts.value;if((ConnectedRx.visible || !event.flipper) && a.allowsDetection(event))alertSignal(context,a)}}
    var tab by rememberSaveable{mutableIntStateOf(if(PocketBle.active.value || (status.running && status.radioKind==RadioKind.FLIPPER)) 5 else 0)}
    val iqReport by Hub.openedIqReport.collectAsStateWithLifecycle()
    iqReport?.let { key ->
        val report=remember(key){AnalysisHistory.read(context,android.net.Uri.parse(key))}
        LaunchedEffect(key){tab=2}
        report?.let { AnalysisView(it,key){Hub.openedIqReport.value=null} }
    }
    incomingZip?.let { uri ->
        AlertDialog(onDismissRequest=dismissZip,title={Text("Open SigMF recording")},text={
            Text(if(status.running || offline) "Stop the current reception or analysis, then open the ZIP again." else "Import the IQ recording into Archive and analyze it on this phone.")
        },confirmButton={TextButton(enabled=!status.running && !offline,onClick={
            dismissZip();tab=2
            runCatching{Hub.analyze(context,uri,true)}.onFailure{Hub.notice.value=it.message ?: "Could not open ZIP"}
        }){Text("Analyze ZIP")}},dismissButton={TextButton(onClick=dismissZip){Text("Cancel")}})
    }
    val finishedIq by Hub.finishedIq.collectAsStateWithLifecycle()
    var shareRecording by rememberSaveable { mutableStateOf(false) }
    var recordingSheet by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingAnalysis by rememberSaveable { mutableStateOf<String?>(null) }
    var seenIq by rememberSaveable { mutableStateOf(Hub.finishedIq.value?.path) }
    LaunchedEffect(finishedIq) {
        val path = finishedIq?.path
        if (path != null && seenIq != path && !s.iqAuto) {
            seenIq = path
            shareRecording = false
            recordingSheet = path
        }
    }
    LaunchedEffect(pendingAnalysis, status.running) {
        val path = pendingAnalysis
        if (path != null && !status.running) {
            pendingAnalysis = null
            tab = 2
            runCatching { Hub.analyze(context, android.net.Uri.fromFile(File(path))) }
                .onFailure { Hub.notice.value = it.message ?: "Analysis failed" }
        }
    }
    recordingSheet?.let { path ->
        RecordingActions(File(path), status.running, offline, shareRecording, { recordingSheet = null }) {
            recordingSheet = null
            pendingAnalysis = path
            if (status.running) RadioService.action(context, "STOP")
        }
    }
    var bluetooth by rememberSaveable { mutableStateOf(PocketBle.active.value) }
    val fapPrefs = remember { context.getSharedPreferences("flipper_updates", 0) }
    var autoFap by remember { mutableStateOf(fapPrefs.getBoolean("auto", false)) }
    var manageDevices by remember { mutableStateOf(false) }
    var automaticCheck by remember { mutableStateOf(false) }
    val updateIdle = !pocketActive && !status.running && !status.transmitting && !offline && tab != 6
    var checkedUsb by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(autoFap, usbFlipper?.deviceName, bluetooth, updateIdle, tab, companionCheck) {
        if (!autoFap || usbFlipper == null) checkedUsb = null
        else if (!bluetooth && tab == 5 && updateIdle && !companionCheck && checkedUsb != usbFlipper.deviceName) {
            checkedUsb = usbFlipper.deviceName
            automaticCheck = true
            companionCheck = true
        }
    }
    var screenDevice by remember { mutableStateOf<android.bluetooth.BluetoothDevice?>(null) }
    var fromRemote by remember { mutableStateOf(false) }
    val panelNav=remember(screenDevice){PanelNavigation(fromRemote)}
    val systemConnected=screenDevice!=null && panelNav.page==PanelPage.FLIPPER
    if (devicesOpen) RemoteDevices(context as ComponentActivity, manageDevices, onRemote = { device ->
        PocketBle.devicePicker.value=false
        manageDevices=false
        fromRemote=false
        screenDevice=device
    }, onClose = { manageDevices=false })
    if (companionCheck) CompanionCheck(usbFlipper,null,automaticCheck){companionCheck=false}

    screenDevice?.let { device ->
        FlipperScreen(context as ComponentActivity, device, fromRemote, panelNav, autoFap,
            close={screenDevice=null},
            files={screenDevice=null;files=true},
            launch={screenDevice=null;PocketBle.connect(context,device,true,afterLaunch=true)},
            remote={screenDevice=null;PocketBle.connect(context,device,true,afterLaunch=true)})
    }
    var longRxListening by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var longRxSetup by remember { mutableStateOf(false) }
    var modeNotice by remember { mutableStateOf<String?>(null) }
    modeNotice?.let { message ->
        AlertDialog(onDismissRequest={modeNotice=null},title={Text("Receiver in use")},
            text={Text(message)},confirmButton={TextButton(onClick={modeNotice=null}){Text("OK")}})
    }
    var switchTo by remember { mutableStateOf<Int?>(null) }
    var switching by remember { mutableStateOf(false) }
    var lastUsb by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingUsbSwitch by remember { mutableStateOf(false) }
    LaunchedEffect(usbFlipper?.deviceName){
        val name=usbFlipper?.deviceName
        if(name==null && pendingUsbSwitch){pendingUsbSwitch=false;switchTo=null}
        // Dual / Triple RX and RF Lab hold the HackRF outside the status above: opening the Flipper's page ended them without asking.
        if(name!=null && name!=lastUsb && tab==0 && longRxListening!=true && !pocketActive && !offline && !status.transmitting && !ParallelRx.active && !LabReceiver.active.get()){
            if(status.running && status.radioKind!=RadioKind.FLIPPER){
                pendingUsbSwitch=true
                switchTo=5
            }else{bluetooth=false;tab=5}
        }
        lastUsb=name
    }
    val flipperLive=status.running && status.radioKind==RadioKind.FLIPPER
    LaunchedEffect(pocketActive, btReady, flipperLive) {
        links.updateBluetooth(pocketActive, btReady || (pocketActive && flipperLive))
    }
    val recording by LedRecording.state.collectAsStateWithLifecycle()
    LaunchedEffect(flipperLive){if(!flipperLive) LedRecording.stop()}
    var ledExportPath by rememberSaveable { mutableStateOf<String?>(null) }
    val ledExport=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")){uri->
        val path=ledExportPath
        ledExportPath=null
        if(uri!=null && path!=null) scope.launch {
            runCatching { withContext(Dispatchers.IO) {
                File(path).inputStream().use { input ->
                    requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use { input.copyTo(it) }
                }
            } }.onSuccess { Hub.notice.value="Recording exported" }
                .onFailure { Hub.notice.value="Export failed: "+it.message }
        }
    }
    var chooseRecordedFrame by rememberSaveable { mutableStateOf(false) }
    var subRecordingPath by rememberSaveable { mutableStateOf<String?>(null) }
    var subRecordingFrame by rememberSaveable { mutableIntStateOf(1) }
    val subExport=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        val path=subRecordingPath
        val number=subRecordingFrame
        subRecordingPath=null
        if(uri!=null && path!=null) scope.launch {
            runCatching { withContext(Dispatchers.IO){
                val contents=StateFormat.rawSub(LedRecording.readFrame(File(path),number))
                requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use{it.write(contents)}
            } }.onSuccess { Hub.notice.value="RAW SUB saved" }.onFailure { Hub.notice.value="Export failed: "+it.message }
        }
    }
    fun saveRecordedFrame(number:Int){
        subRecordingPath=recording.file?.absolutePath ?: return
        subRecordingFrame=number
        chooseRecordedFrame=false
        subExport.launch("KAT-Princeton-$number.sub")
    }
    if(chooseRecordedFrame) AlertDialog(onDismissRequest={chooseRecordedFrame=false},title={Text("Choose a capture")},
        text={LazyColumn(Modifier.heightIn(max=320.dp)){items(recording.frames){i->
            TextButton(onClick={saveRecordedFrame(i+1)}){Text("Capture ${i+1} · Princeton")}
        }}},confirmButton={TextButton(onClick={chooseRecordedFrame=false}){Text("Close")}})
    var showRecordingResult by rememberSaveable { mutableStateOf(false) }
    var wasRecording by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(recording.active,recording.file){
        if(recording.active) wasRecording=true
        else if(wasRecording){wasRecording=false;showRecordingResult=recording.file!=null}
    }
    if(showRecordingResult && !chooseRecordedFrame && recording.file!=null){
        AlertDialog(onDismissRequest={showRecordingResult=false},title={Text("Recording result")},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("%.1f s · %d captures".format(recording.elapsed/1000.0,recording.frames))
                val last=recording.last
                if(last==null) Text("No complete Princeton frame was recorded. Start another recording and press the remote while the timer is running.")
                else {
                    Text("Latest capture · ${last.protocol} · ${last.pulses.size} pulses")
                    PulsePlot(last,Modifier.fillMaxWidth().height(92.dp))
                    OutlinedButton(onClick={if(recording.frames==1) saveRecordedFrame(1) else chooseRecordedFrame=true}){Text("Save signal (.sub)")}
                    TextButton(onClick={recording.file?.let{ledExportPath=it.absolutePath;ledExport.launch("KAT-recording.csv")}}){Text("Export session (.csv)")}
                }
            }},confirmButton={TextButton(onClick={showRecordingResult=false}){Text("Close")}})
    }
    val usbReady=usbFlipper!=null
    fun stopReceiver() { if(pocketActive) PocketBle.stop() else RadioService.action(context,"STOP") }
    if(switchTo!=null && !switching) AlertDialog(onDismissRequest={switchTo=null;pendingUsbSwitch=false},
        title={Text("Switch receiver?")},text={Text("Stop the current radio session before switching receivers.")},
        confirmButton={TextButton(onClick={switching=true;stopReceiver()}){Text("Stop and switch")}},
        dismissButton={TextButton(onClick={switchTo=null;pendingUsbSwitch=false}){Text("Cancel")}})
    LaunchedEffect(switching,status.running,pocketActive) {
        if(switching && !status.running && !pocketActive) {if(pendingUsbSwitch) bluetooth=false;pendingUsbSwitch=false;tab=switchTo?:tab;switchTo=null;switching=false}
    }
    var rxSince by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(flipperLive) { if(!flipperLive) rxSince=0 else if(rxSince==0L) rxSince=android.os.SystemClock.elapsedRealtime() }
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
    // Its id outlives the activity (dark mode, folding, split screen while a file picker is open): the open
    // signal went away with it, and what its picker or report draft was for.
    var selectedId by rememberSaveable{mutableStateOf<String?>(null)}
    var selected by remember{mutableStateOf(selectedId?.let{id->captures.firstOrNull{it.id==id}})}
    var reopening by remember{mutableStateOf(selectedId!=null&&selected==null)}
    val sessionLoading by Hub.loading.collectAsStateWithLifecycle()
    LaunchedEffect(captures,sessionLoading){if(reopening&&!sessionLoading){
        if(selected==null)selected=captures.firstOrNull{it.id==selectedId}
        reopening=false
    }}
    LaunchedEffect(selected?.id,reopening){if(!reopening)selectedId=selected?.id}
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
        if(what=="session")return StateFormat.gson.toJson(Saved(s,captures.filter { it.edgePreview==null })).toByteArray()
        val id=what.substringAfter(':')
        val c=captures.firstOrNull{it.id==id}?:latestReception?.takeIf{it.id==id}?:return null
        return runCatching{captureBytes(Hub.withIq(c),what.substringBefore(':'))}.getOrNull()
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        val what=exportWhat;val held=exportData;exportWhat=null;exportData=null
        if(uri!=null)scope.launch{
            val bytes=held?:what?.let{withContext(Dispatchers.Default){exportAgain(it)}}
            if(bytes==null){
                withContext(Dispatchers.IO){deleteIfEmpty(context.contentResolver,uri)}
                Hub.notice.value="Nothing exported: that capture is no longer in the list";return@launch
            }
            runCatching{withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri,"wt")!!.use{it.write(bytes)}}}.onSuccess{Hub.notice.value="File exported"}.onFailure{Hub.notice.value="Export failed"}
        }
    }
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)scope.launch{
        importBusy=true
        try{
            val fromSignals=tab==1
            val name=withContext(Dispatchers.IO){Hub.iqDocumentName(context,uri)}
            if(fromSignals && (IqFormat.fromName(name)!=null || withContext(Dispatchers.IO){Hub.isIqZip(context,uri,name)})){
                runCatching { context.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                Hub.analyze(context,uri,openReport=true)
                return@launch
            }
            // Read and sealed off the main thread: a full session or a .fob with raw IQ took seconds, and Android
            // reported the app as not responding.
            suspend fun showCapture(read:()->Capture){
                val c=withContext(Dispatchers.Default){read()}
                withContext(Dispatchers.IO){Hub.importCapture(c)}
                if(fromSignals) selected=c.withoutIq()
            }
            val text=withContext(Dispatchers.IO){context.contentResolver.openInputStream(uri)!!.use{input->
                val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                // As large as a saved session may be (StateFormat.decode): the app's own big session exports failed to import at 4 MB.
                while(true){val n=input.read(buffer);if(n<0)break;require(out.size()+n<=32*1024*1024){"File is too large"};out.write(buffer,0,n)}
                out.toString("UTF-8")
            }}
            when{
                text.trimStart().startsWith("{")->{
                    val session=withContext(Dispatchers.Default){if(com.google.gson.JsonParser.parseString(text).asJsonObject.has("captures"))StateFormat.decode(text) else null}
                    if(session!=null)sessionImport=session else showCapture{StateFormat.importFob(text)}
                }
                text.contains("Filetype: Flipper")->showCapture{StateFormat.importRawSub(text)}
                !fromSignals || name.endsWith(".ini",true)->Hub.configure(StateFormat.ini(text,s))
                else->error("Choose a RAW .sub, FOB, IQ recording or SigMF ZIP")
            };if(sessionImport==null && (!fromSignals || selected==null))Hub.notice.value="Import complete"
        }catch(e:CancellationException){throw e}
        catch(e:Exception){Hub.notice.value=e.message?:"Import failed"}finally{importBusy=false}
    }}
    // A capture whose raw IQ is in the library is put together after the destination is picked ([exportAgain]).
    fun exportCapture(c:Capture,format:String){try{exportData=if(c.iqInLibrary)null else captureBytes(c,format);exportWhat="$format:${c.id}";export.launch("KAT_${c.heardFrequency}_${c.id.take(8)}.$format")}catch(e:Exception){Hub.notice.value=e.message?:"Export failed"}}
    // KAT's core plans the transmission (Replay, or its encoder with the copies KAT sends); the radio service sends it.
    // Resume on Android main after planning, even when Compose uses an unconfined test dispatcher.
    fun send(c:Capture,action:String,button:TxButton?){scope.launch(Dispatchers.Main.immediate){
        try{
            if(c.edgePreview!=null){
                val pulses=requireNotNull(c.pairedLampPreview()){"This recording is for viewing only."}
                require(action=="replay" && PocketBle.standalone && PocketBle.selected.value!=null){"Connect KAT Pocket Remote via Bluetooth first."}
                PocketBle.sendLed(context as ComponentActivity,c.copy(pulses=pulses))
                return@launch
            }
            // The bench LED lamp's button keeps its own Bluetooth path (the Remote's 'L' command).
            // Everything else goes the usual way (startTransmit): a HackRF, a USB Flipper, else a
            // Flipper on Bluetooth with Remote 0.13. This used to refuse every other transmission
            // once a Bluetooth Flipper had been chosen, HackRF included, until the app restarted:
            // the choice outlives the connection.
            if (PocketBle.selected.value != null && action == "replay" && c.protocol == "Princeton" &&
                    kotlin.math.abs(c.frequency - 433920000L) < 1000L &&
                    ((c.serial == "0007315" && c.button == "0xF3") ||
                        (c.serial == "0073150" && c.button == "0x03" &&
                            c.recognition == "Pocket Remote · 24-bit LED frame · measured pulses")) &&
                    c.source == "Pocket BLE live") {
                PocketBle.sendLed(context as ComponentActivity,c)
                return@launch
            }
            val plan=withContext(Dispatchers.Default){NativeTx.plan(c,action,button?.code)}
            val what=when(action){"replay"->if(c.pulses.isEmpty())"a replay of the captured frame" else "a replay of ${c.pulses.size} pulses";"next"->"the next code"+plan.button_label?.let{" ($it)"}.orEmpty();else->plan.button_label?:button?.label?:"a button"}
            // Where the remote was heard (desktop KAT's `heard_frequency`), not where the radio was tuned.
            transmit(Hub.TxRequest(c.id,what,c.heardFrequency,plan))
        }catch(e:Exception){Hub.notice.value=e.message?:"This capture cannot be sent"}
    }}
    DisposableEffect(s.keepScreen){val window=(context as ComponentActivity).window;if(s.keepScreen)window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);onDispose{window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}}
    if(notice.isNotBlank())AlertDialog(onDismissRequest={Hub.notice.value=""},title={Text("KAT Mobile")},text={Text(notice)},confirmButton={TextButton(onClick={Hub.notice.value=""}){Text("OK")}})
    LaunchedEffect(radios, deviceChoices) {
        if (deviceChoices.any { it !in radios }) dismissDevices()
    }
    if(deviceChoices.isNotEmpty())AlertDialog(onDismissRequest=dismissDevices,title={Text("Select USB radio")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        deviceChoices.forEach{d->val k=SdrDevices.kindOf(d);OutlinedButton(onClick={pickDevice(d)},modifier=Modifier.fillMaxWidth()){
            Column(Modifier.weight(1f)){Text(SdrDevices.displayName(d),color=Green);Text(when(k){RadioKind.HACKRF->"RX + TX · CS8";RadioKind.FLIPPER->"RX + TX · pulses from its command line";else->"RX only · CU8"},color=Dim,fontSize=11.sp)}
        }}
    }},confirmButton={TextButton(onClick=dismissDevices){Text("Cancel")}})
    var pickFrequency by rememberSaveable{mutableStateOf(false)}
    var peakHold by rememberSaveable{mutableStateOf(false)}
    val displayContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val displayPrefs = remember(displayContext) { LocalDisplayPreferences(displayContext) }
    var hideCharts by remember { mutableStateOf(displayPrefs.hidden) }
    val liveHop=s.hopping && status.running && status.hopTotal>1 &&
        (status.radioKind==RadioKind.HACKRF || status.radioKind==RadioKind.RTLSDR)
    val hopTraces=rememberHopTraces(status,liveHop && !hideCharts,peakHold)
    val currentTrace=hopTraces[status.frequency]
    val chartStatus=if(liveHop)status.copy(spectrum=if(status.hopReady())status.spectrum else emptyList(),
        spectrumCenter=Wire.liveCenter(status.frequency,status.activeSampleRate)) else status
    val lastKnown by Hub.lastRecognized.collectAsStateWithLifecycle()
    val pocketTuning=tab==5 && bluetooth && pocketActive && pocketChoice!=null && PocketBle.standalone
    var savedDual by remember { mutableStateOf(false) }
    if(savedDual) SavedDualEvents { savedDual=false }
    var dualModeMenu by remember { mutableStateOf(false) }
    val dualMode by PocketBle.dualMode.collectAsStateWithLifecycle()
    val dualAvailable by PocketBle.dualAvailable.collectAsStateWithLifecycle()
    val canTune=!(status.running && bluetooth && dualMode!=0) && !offline&&!status.transmitting&&(!status.running||pocketTuning||(!s.hopping&&!status.iqArmed&&status.radioKind!=RadioKind.FLIPPER&&status.recording.isBlank()))
    fun tuneTo(hz:Long){
        if(!canTune || hz !in 1_000_000L..6_000_000_000L) return
        if(pocketTuning && !PocketBle.validRx(hz)){
            Hub.notice.value="CC1101 receive bands: 281–361, 378–481 and 749–962 MHz."
            return
        }
        if(pocketTuning && (btReady || status.running)) PocketBle.tune(hz)
        else if(!status.running) Hub.configure(s.copy(frequency=hz,hopping=if(tab==0 && !pocketActive)false else s.hopping))
        else Hub.manualTune.set(hz)
    }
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
    if(pickFrequency)FrequencyPicker(if(status.running)status.frequency else s.frequency,{pickFrequency=false},
        startSingle=if(tab==0 && !status.running && !pocketActive && canTune)({hz:Long->
            tuneTo(hz)
            pickFrequency=false
            start()
        }) else null){hz->
        tuneTo(hz)
        pickFrequency=false
    }
    var archivedId by rememberSaveable{mutableStateOf<String?>(null)}
    archivedId?.let{id->ArchivedRecord("live",id){archivedId=null}}
    if(clear)AlertDialog(onDismissRequest={clear=false},title={Text("Clear signal history?")},text={Text("Clears captured signal history. Settings and IQ files are retained.")},confirmButton={TextButton(onClick={Hub.delete(captures.map{it.id}.toSet(),all=true);selected=null;clear=false}){Text("Delete")}},dismissButton={TextButton(onClick={clear=false}){Text("Cancel")}})
    if(sessionImport!=null)AlertDialog(onDismissRequest={sessionImport=null},title={Text("Import a saved session?")},text={Text("Replaces the current signal history and settings with the contents of the file.")},confirmButton={TextButton(onClick={
        // A notice, not a crash: restore refuses while reception or an IQ analysis runs.
        val session=sessionImport;sessionImport=null
        if(session!=null)scope.launch{
            importBusy=true
            try{withContext(Dispatchers.IO){Hub.restore(session)};Hub.notice.value="Import complete"}
            catch(e:CancellationException){throw e}
            catch(e:Exception){Hub.notice.value=e.message?:"The session was not imported"}
            finally{importBusy=false}
        }}){Text("Import")}},dismissButton={TextButton(onClick={sessionImport=null}){Text("Cancel")}})
    if(selected!=null){val c=captures.firstOrNull{it.id==selected?.id}?:selected!!;AlertDialog(onDismissRequest={selected=null},title={Text("Signal details",fontFamily=MeterFont)},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Text("${captureChannel(c)} · ${c.rxLabel}\n${c.protocol} · ${captureSource(c)}",color=Cyan)
        SignalHistory(c){selected=it}
        Text("Received: ${dateTime(c.time)}",color=Dim,fontSize=12.sp)
        if(c.pairedLampPreview()!=null){
            val ready=pocketChoice!=null && PocketBle.standalone && (btReady || (pocketActive && status.running))
            OutlinedButton(onClick={send(c,"replay",null)},enabled=ready && !offline && !status.transmitting){Text("Replay")}
            if(!ready) Text("Connect KAT Pocket Remote via Bluetooth to replay this lamp button.",color=Dim,fontSize=12.sp)
        }
        if(c.edgePreview!=null) SavedEdgePreview(c.edgePreview) else if(c.rfPeak!=null) SavedRfPeak(c.rfPeak) else Text("${c.pulses.size} pulses · ${c.durationUs/1000.0} ms · ×${c.repeats}",fontFamily=MeterFont,fontSize=12.sp)
        if(c.recognition.isNotBlank())Text(c.recognition,color=Green,fontSize=12.sp)
        if(c.offsetHz?.isFinite()==true)Text("Receiver tuned to ${frequency(c.frequency)}",color=Dim,fontSize=12.sp)
        // Where it was heard and the burst's raw IQ, when the capture carries them (saved in its .fob).
        c.location?.let{g->
            val acc=g.accuracyM?.let{" (±${Math.round(it)} m)"}.orEmpty()
            Text(String.format(Locale.US,"Heard at: %.6f, %.6f%s [%s]",g.latitude,g.longitude,acc,g.source),color=Dim,fontSize=12.sp)
        }
        c.iqSummary?.let{Text("Raw IQ: $it",color=Dim,fontSize=12.sp)}
        // A frame can carry a button and counter but no serial (an Audi BCM2 key, Audi V3: the
        // car's key number, a MAC and a counter): say so, rather than hide what was read.
        if(c.serial.isNotBlank()||c.button.isNotBlank()||c.counter.isNotBlank())Text("Serial: ${c.serial.ifBlank{"none in this frame"}}\nButton: ${c.button.ifBlank{"-"}}\nCounter: ${c.counter.ifBlank{"-"}}",fontFamily=MeterFont,fontSize=12.sp)
        RecoverKeySection(c,captures)
        if(c.source!="Pocket Bluetooth" && c.rfPeak==null && c.edgePreview==null){
        TransmitControls(c,!status.transmitting&&!offline,status.running&&status.radioKind==RadioKind.RTLSDR,::send)
        PulsePlot(c,Modifier.fillMaxWidth().height(110.dp))
        val groups=c.pulses.groupingBy{(it.duration_us/25)*25}.eachCount().entries.sortedByDescending{it.value}.take(8)
        Text("PULSE DURATION",color=Dim,fontSize=11.sp)
        Text(groups.joinToString("\n"){"${it.key} µs  × ${it.value}"},fontFamily=MeterFont,fontSize=12.sp)
        Text("KAT FOB and RAW SUB preserve all saved pulses. The pulse count describes this capture; repeats are never added artificially.",color=Dim,fontSize=11.sp)
        }
        ResearchButton(capture=c)
        if(c.edgePreview==null) Row{TextButton(onClick={exportCapture(c,"fob")},enabled=c.pulses.isNotEmpty()){Text("KAT FOB")};TextButton(onClick={exportCapture(c,"sub")},enabled=c.pulses.isNotEmpty()){Text("RAW SUB")};TextButton(onClick={exportCapture(c,"json")}){Text("JSON")}}
    }},dismissButton={TextButton(onClick={Hub.delete(setOf(c.id));selected=null}){Text("Delete signal",color=MaterialTheme.colorScheme.error)}},confirmButton={TextButton(onClick={selected=null}){Text("Close")}})}
    var gallery by rememberSaveable { mutableStateOf(false) }
    var playerPath by rememberSaveable { mutableStateOf<String?>(null) }
    if(gallery) {
        ShotGallery({gallery=false}) { file,sample ->
            iqMarks(context).edit { putLong("position:"+file.name,sample) }
            gallery=false
            playerPath=file.path
        }
        return
    }
    val playerFile = playerPath
    if (playerFile != null) {
        IqPlayer(File(playerFile)) { playerPath = null }
        return
    }
    val visualStyle = LocalStyle.current
    val screen = androidx.compose.ui.platform.LocalConfiguration.current
    val receiverTab = tab == 0 || tab == 5
    var focus by rememberSaveable(tab) { mutableStateOf(false) }
    var touchLocked by remember(tab) { mutableStateOf(false) }
    val landscape = screen.screenWidthDp > screen.screenHeightDp
    val device = when {
        tab == 5 -> "Flipper"
        status.running && status.radioKind == RadioKind.RTLSDR -> "RTL-SDR"
        !status.running && sdrRadios.firstOrNull()?.let { SdrDevices.kindOf(it) } == RadioKind.RTLSDR -> "RTL-SDR"
        else -> "HackRF"
    }
    var lab by rememberSaveable { mutableStateOf(false) }
    if (lab) RfLabDialog(pickDevice) { lab = false }
    val work = remember(device, landscape, focus) { Workspace(context, device, landscape, focus) }
    val deck = work.deck
    if (quick) DisplayPanel(
        work = work, receiver = receiverTab, saver = hideCharts,
        setSaver = { hideCharts = it; displayPrefs.hidden = it },
        onFocus = { quick = false; focus = !focus },
        onLock = { quick = false; touchLocked = true },
        close = { quick = false }
    )
    if (focus) {
        FocusSystemBars()
        BackHandler { focus = false }
    }
    Box(Modifier.fillMaxSize()) {
    Scaffold(containerColor=Bg,bottomBar={if (!focus) VaultNavigation {
        val tabs=listOf(0 to ("HackRF" to Icons.Outlined.GraphicEq),5 to ("Flipper" to Icons.Outlined.Sensors),6 to ("Long RX" to Icons.Outlined.CloudQueue),1 to ("Signals" to Icons.Outlined.ListAlt),2 to ("Archive" to Icons.Outlined.FolderOpen),3 to ("Settings" to Icons.Outlined.Tune),4 to ("About" to Icons.Outlined.AutoAwesome))
        tabs.forEach { (id,item) -> VaultTab(item.first,item.second,selected=tab==id,onClick={
            if(id==6 && (pocketActive || btReady || flipperLive || usbReady)) {
                modeNotice=when {
                    pocketActive || btReady -> "Disconnect the Bluetooth link in Flipper before opening Long RX."
                    flipperLive -> "Stop USB reception and unplug the Flipper from the phone before opening Long RX."
                    else -> "Unplug the Flipper USB cable from the phone before opening Long RX."
                }
            } else if(id==5 && (longRxListening==true || longRxSetup)) {
                modeNotice=if(longRxSetup) "Finish the Bluetooth operation or close setup in Long RX before opening Flipper."
                    else "In Long RX, tap Disconnect server before opening Flipper."
            } else if((id==0 && (pocketActive || flipperLive)) || (id==5 && status.running && !flipperLive)) switchTo=id
            else {tab=id;if(id==1) protocolFilter=null}
        },enabled=!switching && !(status.transmitting && id in listOf(0,5))) }
    }}){insets->Column(Modifier.fillMaxSize().padding(insets).vaultBackdrop().padding(horizontal=when {
        visualStyle.classic -> 18.dp
        screen.screenWidthDp >= 700 -> 28.dp
        else -> 14.dp
    })){
        if (focus) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ focus = false }) { Text("Exit focus") }
            Text("$device · " + if (status.running) "LIVE" else "IDLE", color = Green, fontSize = 12.sp)
            IconButton({ quick = true }) { Icon(Icons.Outlined.Tune, "Display and alerts") }
            TextButton({ touchLocked = true }) { Text("Touch lock") }
            if (status.running) TextButton({ stopReceiver() }) { Text("Stop RX") }
        } else Row(Modifier.fillMaxWidth().vaultHeader(),verticalAlignment=Alignment.CenterVertically){
            BrandHeader(attached || status.running, Modifier.weight(1f))
            if(AppLock.enabled) IconButton(onClick={AppLock.lock()}){Icon(themedIcon(Icons.Outlined.Lock),"Lock now",tint=Green)}
            if(attached&&tab==0)IconButton(onClick={update(look.copy(muted=!look.muted))}){Icon(if(look.muted)themedIcon(Icons.Outlined.VolumeOff) else themedIcon(Icons.Outlined.VolumeUp),if(look.muted)"Unmute alerts" else "Mute alerts")}
            if (tab != 6) {
                val badge = if(tab==5 && bluetooth && systemConnected) LinkBadge.CONNECTED else book.badge(tab == 5, bluetooth, status.running, offline, status.transmitting)
                val stalled = session?.last?.condition == RxCondition.STALL
                LinkStatus(if (badge == LinkBadge.LIVE && stalled) LinkBadge.STALL else badge) {
                    if(systemConnected && tab==5) panelNav.showManager()
                    else { refreshRadios(); showConnection = true }
                }
            }
            IconButton(onClick={quick=true}){Icon(themedIcon(Icons.Outlined.Tune),"Display and alerts",Modifier.vaultTuneIcon(),tint=if(visualStyle.classic) LocalContentColor.current else Green)}

        }
        val wide=screen.screenWidthDp>=700 && !focus && Tile.History in deck.visible
        Row(Modifier.fillMaxWidth().weight(1f),horizontalArrangement=Arrangement.spacedBy(16.dp)){
        Box(Modifier.weight(1f).fillMaxHeight(),contentAlignment=Alignment.TopCenter) { Box(Modifier.widthIn(max=if(tab==0)960.dp else 840.dp).fillMaxSize()){when(tab){
            6->RemoteRxScreen(longRxListening,{longRxListening=it},{longRxSetup=it})
            0 -> DashboardFeed(work, "receiver-feed", 14.dp) {
                for (tile in deck.visible) when (tile) {
                    Tile.Radio -> {
                        workspaceItem(deck, tile) {
                            val radioTitle=when(status.radioKind){RadioKind.HACKRF->"RADIO / HACKRF";RadioKind.RTLSDR->"RADIO / RTL-SDR";RadioKind.FLIPPER->"RADIO / FLIPPER ZERO";null->"HACKRF / RTL-SDR"}
                            val radioSummary=if(status.radioKind==RadioKind.FLIPPER){
                                // The preset in use (while receiving), else the one it starts with.
                                "SUB-GHZ COMMAND LINE · "+status.flipperPreset.ifBlank{FlipperPresets.single(s)}+" · NO IQ, NO HOPPING"
                            }else if(status.radioKind==RadioKind.RTLSDR){
                                val rtlRate=if(status.running)status.activeSampleRate else s.rtlSampleRate
                                "${"%.2f".format(Locale.US,rtlRate/1e6)} MS/s   GAIN ${RtlSdrUsb.gainLabel(s.rtlAutoGain,s.rtlGainTenthsDb)}   PPM ${s.rtlPpm}${if(s.rtlBiasTee)"   BIAS-T"else""}"
                            }else{
                                "${s.sampleRate/1_000_000} MS/s   LNA ${s.lna}   VGA ${s.vga}   AMP ${if(s.amp)"ON"else"OFF"}"
                            }
                            // HackRF-only controls (its gain bar, Dual / Triple RX) are for a HackRF, or a radio not
                            // opened yet; HOP for anything but a Flipper, which does not hop. A Flipper keeps its
                            // own summary line ("SUB-GHZ COMMAND LINE · … · NO IQ, NO HOPPING").
                            val hackrfCard=status.radioKind==null||status.radioKind==RadioKind.HACKRF
                            Frame(radioTitle,action={
                                Row(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
                                    LabButton(enabled = !status.running && !status.transmitting && !offline && !pocketActive) { lab = true }
                                    if(!pocketActive && hackrfCard && parallelHomeEnabled()) ParallelEntry(!status.running && !offline && !status.transmitting,
                                        startHop=start){selected=it}
                                }
                            }){
                            val sdr = !pocketActive && status.radioKind != RadioKind.FLIPPER
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                Text(frequency(if(status.running)status.frequency else s.frequency)+" ▾",
                                    Modifier.weight(1f).testTag("radio-frequency").clickable(enabled=canTune){pickFrequency=true},
                                    fontSize=24.sp,fontFamily=MeterFont,fontWeight=FontWeight.Bold)
                                if(sdr) DemodulationButton(s.modulation,!status.running && !offline && !status.transmitting) { mode ->
                                    runCatching { Hub.configure(s.copy(modulation=mode)) }
                                        .onFailure { Hub.notice.value=it.message ?: "Stop RX before changing mode" }
                                }
                            }
                            if(sdr && status.running) ModulationStrip(status.modulationCounts)
                            if(!status.running && !pocketActive && !offline && hackrfCard){
                                GainBar(s,if(s.hopping)s.frequencies() else emptyList(),!status.transmitting){Hub.configure(it)}
                            }else Text(if(pocketActive && pocketTuning)"KAT Pocket Remote · AM" else if(pocketActive)"KAT Pocket Remote · Bluetooth" else if(status.running)status.device+"   ·   "+(if(status.radioKind==RadioKind.FLIPPER) size(usbRate)+"/s" else flowRate(usbRate)) else radioSummary,color=Dim,fontFamily=MeterFont,fontSize=11.sp)
                            if(!status.running && !pocketActive && !offline && status.radioKind!=RadioKind.FLIPPER){
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    FilterChip(!s.hopping,{Hub.configure(s.copy(hopping=false))},{Text("Single RX")},Modifier.weight(1f),enabled=!status.transmitting)
                                    FilterChip(s.hopping,{Hub.configure(s.copy(hopping=true))},{Text("HOP")},Modifier.weight(1f),enabled=!status.transmitting && s.hopFrequencies.isNotBlank())
                                }
                                if(s.hopFrequencies.isBlank())Text("Set frequencies in Dual / Triple or Settings to enable HOP.",color=Dim,fontSize=12.sp)
                                if(s.hopping)Text(s.frequencies().joinToString(" → "){mhzLabel(it)}+" MHz",fontSize=12.sp,color=Cyan,maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                                Button(onClick={if(status.running)stopReceiver() else start()},enabled=!offline&&!status.transmitting){Icon(if(status.running)Icons.Outlined.Stop else Icons.Outlined.PlayArrow,null);Text(if(pocketActive||status.running)"Stop RX" else if(s.hopping)"Start HOP" else "Start RX")}
                                OutlinedButton(onClick={RadioService.action(context,"RECORD")},enabled=status.running&&status.radioKind!=RadioKind.FLIPPER){Icon(if(status.recording.isNotBlank())Icons.Outlined.StopCircle else Icons.Outlined.FiberManualRecord,null);Text(if(status.iqArmed)"Disarm Auto IQ" else if(status.recording.isNotBlank())"Stop IQ" else if(s.iqAuto)"Arm Auto IQ" else "Record IQ")}
                            }
                            finishedIq?.takeIf { it.exists() && status.recording.isBlank() }?.let { file ->
                                TextButton(onClick = { shareRecording = false; recordingSheet = file.path }) { Text("Last IQ recording") }
                            }
                            if(status.iqArmed) Text(if(status.recording.isBlank()) "Armed · waiting for peak ≥ ${s.iqTriggerDb} dBFS" else "Auto IQ · recording above threshold",color=Cyan)
                            if(status.iqArmed) status.iqPeakDbfs?.let { peak ->
                                Text("Peak %.1f dBFS · threshold %d dBFS".format(Locale.US,peak,s.iqTriggerDb),color=Dim,fontFamily=MeterFont,fontSize=12.sp)
                            }
                            if(s.hopping)Text(if(status.running)"HOP ${status.hopIndex}/${status.hopTotal} · ${s.hopDwellMs} ms · ${status.hopSwitches} switches"else"HOP ready · ${s.hopDwellMs} ms per frequency",color=Green,fontFamily=MeterFont,fontSize=12.sp)
                            if(liveHop || (s.hopping && !status.running && !pocketActive && !offline))HopMonitor(s,status,hopTraces){hit->
                                selected=captures.lastOrNull{it.id==hit.id} ?: captures.lastOrNull{it.frequency==hit.frequency && it.source==hit.source && it.identity==hit.identity} ?: hit
                            }
                            if(!status.running&&!offline){
                                val description = book.summary(flipper = false)
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    Text(description,Modifier.weight(1f),color=if(book.usb.any { !it.flipper && it.access == Access.GRANTED })Green else Dim,fontSize=12.sp)
                                    TextButton(onClick={refreshRadios()}){Text("Refresh USB")}
                                }
                            }else Text(status.message,color=Dim,fontSize=12.sp)
                            if(status.radioKind!=RadioKind.FLIPPER)RecordingBudget(status.budgetRate(s),s.recordingQuotaMb,status.recordingBytes,status.recording,s.iqRecordingFormat)
                        }}
                    }
                    Tile.Power -> {
                        workspaceItem(deck, tile) {Frame("BATTERY / DISPLAY"){
                            PhoneBatteryRow()
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.weight(1f)) {
                                    Text("Display Power Saver", color = Cyan)
                                    Text(if (hideCharts) "Charts hidden" else "Charts visible", color = Dim, fontSize = 12.sp)
                                }
                                Switch(checked = hideCharts, onCheckedChange = {
                                    hideCharts = it
                                    displayPrefs.hidden = it
                                }, modifier = Modifier.semantics { contentDescription = "Display Power Saver" })
                            }
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(if(pocketActive)status.flipperPreset.ifBlank{"AM650"} else "${"%.1f".format(status.powerDb)} dBFS",color=Green,fontFamily=MeterFont);Text(if(pocketActive)size(status.bytes)+" pulses received" else (if(status.radioKind==RadioKind.FLIPPER) size(usbRate)+"/s" else flowRate(usbRate)),color=Dim,fontFamily=MeterFont,fontSize=12.sp)}}}
                    }
                    Tile.Spectrum -> {
                        if (!hideCharts) workspaceItem(deck, tile) { Frame(if(liveHop)"SPECTRUM · "+frequency(status.frequency) else "SPECTRUM") {
                            if(status.running&&status.radioKind==RadioKind.FLIPPER){
                                latestReception?.let{c->ResizePlot("Pulses",look.height,80,320,{update(look.copy(height=it))}){m->PulsePlot(c,m)}}?:Text("Waiting for pulses",color=Dim)
                            }else SpectrumPlot(chartStatus,if(status.running||offline)status.activeSampleRate else s.sampleRate,peakHold,{peakHold=!peakHold},canTune,::tuneTo,if(status.running)lastKnown else null, showWaterfall = false,hopPeak=if(liveHop)currentTrace?.peak else null)
                        } }
                    }
                    Tile.Waterfall -> {
                        if (!hideCharts && !(status.running && status.radioKind == RadioKind.FLIPPER)) workspaceItem(deck, tile) {
                            Frame(if(liveHop)"WATERFALL · "+frequency(status.frequency) else "WATERFALL") {
                                WaterfallPlot(chartStatus, if(status.running || offline) status.activeSampleRate else s.sampleRate,
                                    if(liveHop)currentTrace?.rows.orEmpty() else null)
                            }
                        }
                    }
                    Tile.Shortcuts -> workspaceItem(deck, tile) {
                        Column {Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            val buttonPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                            look.shortcuts.forEach{cmd->OutlinedButton(contentPadding = buttonPadding, onClick={when(cmd){
                                "Mute"->update(look.copy(muted=!look.muted));"Peak hold"->peakHold=!peakHold;"Signals"->tab=1;"Archive"->tab=2;"Favorites"->showFavorites=true;else->pickFrequency=true
                            }},enabled=cmd !in listOf("Tune","Favorites")||canTune){Text(if(cmd=="Mute"&&look.muted)"Unmute" else cmd)}}
                        }}
                        if(look.favorites.isNotEmpty())Column {Row(Modifier.horizontalScroll(rememberScrollState())){look.favorites.forEach{f->TextButton(onClick={tuneTo(f.hz)},enabled=canTune){Text("☆ "+f.name)}}}}
                    }
                    Tile.Latest -> workspaceItem(deck, tile) {
                        val reading = latestReception?.let { c -> seen[c.id]?.let { c.copy(time = it) } ?: c }
                        LatestReception(reading, status.running, offline, lastKnown = lastKnown) { signal ->
                            selected = captures.firstOrNull { it.id == signal.id } ?: signal
                        }
                    }
                    Tile.Session -> {
                        workspaceItem(deck, tile) {Frame(if(pocketActive)"BLUETOOTH / SESSION" else "USB / SESSION"){Text("${status.device}${if(status.firmware.isNotBlank())" · ${status.firmware}"else""}",color=Cyan,fontSize=12.sp);Text("${size(status.bytes)} received  ·  ${captures.size} signals",color=Dim,fontFamily=MeterFont,fontSize=12.sp)}}
                    }
                    Tile.History -> workspaceItem(deck, tile) {
                        Frame(if (look.groups) "RECENT PROTOCOLS" else "RECENT SIGNALS", action = {
                            TextButton(onClick = { protocolFilter = null; tab = 1 }) { Text("View all") }
                        }) {
                            if (captures.isEmpty()) EmptyState("Waiting for a signal","Start RX or import a RAW/FOB file. Live reception requires real USB samples.")
                            if (!wide && look.groups && homeGroups.isNotEmpty()) ProtocolShelf(homeGroups, ::openProtocol)
                            if (!wide && !look.groups) RecentRows(homeRows.take(look.home), s.fontSize) { selected = it }
                            if (!deck.locked && !wide) Spacer(Modifier.height(16.dp))
                        }
                    }
                    else -> Unit
                }
            }
            5 -> DashboardFeed(work, "flipper-feed", 12.dp) {
                val source=if(bluetooth) "Pocket BLE live" else RadioKind.FLIPPER.label
                for (tile in deck.visible) when (tile) {
                    Tile.Radio -> {
                        workspaceItem(deck, tile) { Frame("FLIPPER ZERO") {
                            val flow=FlipperFlow(bluetooth,pocketActive,btReady,flipperLive,usbReady,
                                status.running && !flipperLive,recording.active,
                                status.transmitting || offline || companionCheck || screenDevice!=null,
                                dualMode==0,pocketChoice!=null)
                            val connected=flow.connected
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                FlipperTool("USB cable",Icons.Outlined.Usb,flow.canSwitch,Modifier.weight(1f),!bluetooth){bluetooth=false}
                                FlipperTool("Bluetooth",Icons.Outlined.Bluetooth,flow.canSwitch,Modifier.weight(1f),bluetooth){bluetooth=true}
                                if(bluetooth) FlipperTool("Devices",Icons.Outlined.Devices,flow.idle,Modifier.weight(1f)){
                                    manageDevices=true;choosePocket()
                                }else FlipperTool("Update",Icons.Outlined.SystemUpdate,flow.idle,Modifier.weight(1f)){
                                    automaticCheck=false;companionCheck=true
                                }
                            }
                            val radioLabel=status.flipperRxRadio.takeIf{
                                connected && ((bluetooth && pocketActive) || (!bluetooth && flipperLive && !pocketActive))
                            }.orEmpty()
                            Text(when {
                                systemConnected -> "Connected · System Bluetooth"
                                !bluetooth && !flipperLive -> book.summary(flipper = true)
                                connected -> (if(bluetooth) "Connected · Bluetooth" else "Connected · USB") +
                                    if(radioLabel.isEmpty()) "" else " · "+radioLabel
                                pocketActive -> "Connecting…"
                                else -> "Disconnected"
                            },color=if(systemConnected || connected && (bluetooth || flipperLive || book.usb.any { it.flipper && it.access == Access.GRANTED })) Green else Dim,fontFamily=MeterFont)
                            if(systemConnected){
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                    FlipperTool("Disconnect",Icons.Outlined.LinkOff,true,Modifier.weight(1f)){screenDevice=null}
                                    FlipperTool("Remote",Icons.Outlined.SettingsRemote,true,Modifier.weight(1f),true){panelNav.showManager()}
                                    FlipperTool("Screen",Icons.Outlined.Smartphone,true,Modifier.weight(1f)){panelNav.showScreen()}
                                }
                                Text("Open Pocket Remote to start RX.",color=Dim,fontSize=13.sp)
                            } else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                if(bluetooth)FlipperTool(if(pocketActive)if(connected)"Disconnect" else "Cancel" else "Connect",
                                    if(pocketActive)Icons.Outlined.LinkOff else Icons.Outlined.Link,
                                    flow.canConnect,Modifier.weight(1f),!pocketActive){
                                    if(pocketActive)PocketBle.stop() else {
                                        manageDevices=false
                                        val device=pocketChoice
                                        if(device==null || !PocketBle.standalone)choosePocket()
                                        else {fromRemote=false;screenDevice=device}
                                    }
                                }
                                FlipperTool(if(flipperLive)"Stop RX" else "Start RX",
                                    if(flipperLive)Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                                    flow.canReceive,Modifier.weight(1f),flow.canReceive){
                                    if(flipperLive){
                                        if(bluetooth && PocketBle.localExit){
                                            fromRemote=false
                                            screenDevice=pocketChoice
                                        }
                                        stopReceiver()
                                    }else if(bluetooth)PocketBle.beginReception(context)
                                    else usbFlipper?.let(pickDevice)
                                }
                                FlipperTool(if(recording.active)"Stop rec" else "Record",
                                    if(recording.active)Icons.Outlined.Stop else Icons.Outlined.FiberManualRecord,
                                    flow.canRecord,Modifier.weight(1f),recording.active){
                                    if(recording.active)LedRecording.stop() else LedRecording.start(context)
                                }
                                if(bluetooth)FlipperTool("Screen",Icons.Outlined.Smartphone,flow.canScreen,Modifier.weight(1f)){
                                    pocketChoice?.takeIf{PocketBle.active.value}?.let{device->
                                        fromRemote=true
                                        PocketBle.stop()
                                        screenDevice=device
                                    }
                                }
                            }
                            if(bluetooth && !connected && !pocketActive && !systemConnected){
                                Text("Connect with the Flipper on its home screen, or with Pocket Remote open.",color=Dim,fontSize=13.sp)
                            }
                            if(connected && bluetooth){
                                val signal by PocketBle.linkDbm.collectAsStateWithLifecycle()
                                val streams by PocketBle.streamCapable.collectAsStateWithLifecycle()
                                val takesPresets by PocketBle.presetCapable.collectAsStateWithLifecycle()
                                Text(listOfNotNull(if(PocketBle.localExit)"Local Remote" else "Pocket Remote",
                                    signal?.let{"$it dBm"},if(streams==true)"Threshold ${s.flipperPeakDbm} dBm" else null).joinToString("  ·  "),
                                    color=Cyan,fontSize=12.sp)
                                if(streams==false || streams==true && !takesPresets)
                                    Text("Limited receiver support. Check for updates from Flipper Home.",color=MaterialTheme.colorScheme.error,fontSize=12.sp)
                            }
                            val probedDevice by Hub.verifiedFlipperUsb.collectAsStateWithLifecycle()
                            val moduleFound by Hub.usbModuleFound.collectAsStateWithLifecycle()
                            if(!bluetooth && usbFlipper!=null && probedDevice==usbFlipper.deviceName && moduleFound!=null){
                                Text(if(moduleFound==true) "External CC1101 detected" else "External CC1101 not detected",color=Dim,fontSize=13.sp)
                            }
                            if(bluetooth && connected && PocketBle.standalone) {
                                if(dualAvailable) {
                                    Text("Receiver mode",color=Dim)
                                    val modes=listOf("Single RX","AM EXT · FM INT","AM INT · FM EXT")
                                    OutlinedButton(enabled=btReady,onClick={dualModeMenu=true}) { Text(modes[dualMode]) }
                                    DropdownMenu(expanded=dualModeMenu,onDismissRequest={dualModeMenu=false}) {
                                        modes.forEachIndexed { index,label ->
                                            DropdownMenuItem(text={Text(label)},onClick={PocketBle.dualMode.value=index;dualModeMenu=false})
                                        }
                                    }
                                } else Text("Dual RX requires an external CC1101 and a Dual-capable Remote.",color=Dim,fontSize=12.sp)
                            }
                            if(bluetooth) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                FlipperTool("RAW files",Icons.Outlined.FolderOpen,flow.idle,Modifier.weight(1f)){files=true}
                                FlipperTool("Alerts",Icons.Outlined.VolumeUp,true,Modifier.weight(1f)){showBleAlerts=true}
                                FlipperTool("Dual log",Icons.Outlined.History,true,Modifier.weight(1f)){savedDual=true}
                                FlipperTool("Reset",Icons.Outlined.RestartAlt,flow.idle,Modifier.weight(1f)){resetFlipper=true}
                            }
                            if(recording.active || recording.file!=null){
                                var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
                                LaunchedEffect(recording.active){while(recording.active){now=android.os.SystemClock.elapsedRealtime();delay(250)}}
                                val sec=(if(recording.active) (now-recording.start).coerceAtLeast(0) else recording.elapsed)/1000
                                val caption=if(recording.active)"Recording" else "Last recording"
                                Text("%s  %02d:%02d   ·   %d captures".format(caption,sec/60,sec%60,recording.frames),color=if(recording.active)Green else Dim)
                                if(recording.active) recording.last?.let{PulsePlot(it,Modifier.fillMaxWidth().height(76.dp))}
                                else TextButton(onClick={showRecordingResult=true}){Text("View recording")}
                            }
                            val tuneEnabled=canTune && !(bluetooth && pocketActive && !PocketBle.standalone)
                            OutlinedButton(onClick={pickFrequency=true},enabled=tuneEnabled,modifier=Modifier.fillMaxWidth()){
                                Column(Modifier.weight(1f)){Text("TUNED FREQUENCY",fontFamily=MeterFont,fontSize=10.sp);Text(frequency(if(flipperLive) status.frequency else s.frequency),fontFamily=MeterFont,fontSize=23.sp,fontWeight=FontWeight.Bold)}
                                val presets=if(bluetooth && dualMode!=0) "${s.flipperAmPreset} + ${s.flipperFmPreset}" else FlipperPresets.single(s)
                                Text(if(flipperLive) status.flipperPreset.ifBlank{presets} else presets,fontFamily=MeterFont,fontSize=12.sp);Icon(Icons.Outlined.ExpandMore,"Choose frequency")
                            }
                            // The receiver's preset: a remote is read only with one near its own modulation (a
                            // Ford or Jaguar Land Rover key: F4). Settings, FLIPPER ZERO has the same choices.
                            fun choose(next:RadioSettings)=runCatching{Hub.configure(next)}.onFailure{Hub.notice.value=it.message?:"Check settings"}
                            fun named(list:List<String>,label:String)=list.first{FlipperPresets.label(it)==label}
                            if(bluetooth && dualMode!=0) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                Box(Modifier.weight(1f)){Choice("AM",s.flipperAmPreset,FlipperPresets.AM.map(FlipperPresets::label),!status.running&&!offline){choose(s.copy(flipperAmPreset=named(FlipperPresets.AM,it)))}}
                                Box(Modifier.weight(1f)){Choice("FM",s.flipperFmPreset,FlipperPresets.FM.map(FlipperPresets::label),!status.running&&!offline){choose(s.copy(flipperFmPreset=named(FlipperPresets.FM,it)))}}
                            } else Choice("Receive preset",FlipperPresets.single(s),(FlipperPresets.AM+FlipperPresets.FM).map(FlipperPresets::label),!status.running&&!offline){label->
                                val name=named(FlipperPresets.AM+FlipperPresets.FM,label)
                                choose(if(name in FlipperPresets.FM) s.copy(flipperFm=true,flipperFmPreset=name) else s.copy(flipperFm=false,flipperAmPreset=name))
                            }
                            if(flipperLive) Text(status.message,color=Dim,fontSize=12.sp)
                        } }
                    }
                    Tile.Level -> {
                        if(bluetooth && dualMode!=0) workspaceItem(deck, tile) {
                            val trace by PocketBle.dualHistory.trace.collectAsStateWithLifecycle()
                            Frame("DUAL CHANNEL MONITOR") { DualReview(trace,dualMode==1,status.frequency) }
                        } else workspaceItem(deck, tile) { Frame(if(bluetooth) "LIVE RF LEVEL" else "USB PULSE ACTIVITY") {
                            var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
                            LaunchedEffect(flipperLive){while(flipperLive){now=android.os.SystemClock.elapsedRealtime();delay(if(bluetooth) 500 else 80)}}
                            val start=if(bluetooth) rxSince else status.usbRxStartedMs
                            val seconds=if(flipperLive && start>0) ((now-start)/1000).coerceAtLeast(0) else 0
                            Text(if(flipperLive) "RX time  %02d:%02d".format(seconds/60,seconds%60) else "Receiver idle",fontFamily=MeterFont,color=Dim)
                            if(!bluetooth){
                                UsbPulseActivity(if(flipperLive) status.usbPulseActivity else emptyList(),now,if(flipperLive) start else 0L)
                                Text("RSSI unavailable over USB RAW",fontFamily=MeterFont,color=Dim,fontSize=12.sp)
                            }else if(flipperLive && status.rssiHistory.isNotEmpty()) LiveRadioLevel(status.rssiHistory)
                            else Text("Waiting for RF level",color=Dim)
                        } }
                    }
                    Tile.Review -> {
                        if(bluetooth && dualMode==0) workspaceItem(deck, tile) { Frame("SESSION REVIEW"){SessionReview(tuneTo=if(canTune && PocketBle.standalone) ::tuneTo else null){selected=it}} }
                    }
                    Tile.Pulses -> {
                        if(!bluetooth) workspaceItem(deck, tile) { Frame("LIVE PULSE SPECTRUM") {
                            val burst by Hub.lastFlipperBurst.collectAsStateWithLifecycle()
                            val last=burst?.capture?.takeIf{flipperLive && it.source==source}
                            FlipperSpectrum(last)
                            Text(if(last==null) "Waiting for pulses" else "Last capture · "+time(last.time),color=Dim,fontSize=11.sp)
                        } }
                    }
                    Tile.Latest -> {
                        workspaceItem(deck, tile) {
                            val burst by Hub.lastFlipperBurst.collectAsStateWithLifecycle()
                            val last=burst?.capture?.takeIf { it.source==source }
                            LatestReception(last,flipperLive,false,onDelete={Hub.delete(setOf(it.id))}){selected=it}
                        }
                    }
                    Tile.Log -> {
                        workspaceItem(deck, tile) {ActivityLog()}
                    }
                    else -> Unit
                }
            }
            1->SignalBrowser(controls = {
                if(status.running||offline)Text(if(status.running)"● RX active · history updates automatically"else"● IQ analysis · history updates automatically",color=Green,fontSize=12.sp,modifier=Modifier.padding(bottom=8.dp))
                protocolFilter?.let { name ->
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
                        TextButton(onClick={protocolFilter=null}){Icon(Icons.Outlined.ArrowBack,null);Spacer(Modifier.width(6.dp));Text("All protocols")}
                        ExportGroupButton(name)
                    }
                }
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(protocolFilter?:"Signals",fontSize=23.sp,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f));IconButton(onClick={Hub.undo()}){Icon(Icons.Outlined.Undo,"Undo deletion")};IconButton(onClick={clear=true},enabled=captures.isNotEmpty()){Icon(Icons.Outlined.DeleteSweep,"Clear history")}}
                Row(Modifier.horizontalScroll(rememberScrollState())){TextButton(onClick={import.launch(arrayOf("*/*"))},enabled=!importBusy&&!status.running&&!offline){Text("Import signal or IQ")};TextButton(onClick={exportData=null;exportWhat="session";export.launch("KAT-session.json")}){Text("Export recent session")}}
                if(protocolFilter==null){
                    OutlinedTextField(protocolSearch,{protocolSearch=it},label={Text("Search protocols")},leadingIcon={Icon(Icons.Outlined.Search,null)},trailingIcon={if(protocolSearch.isNotEmpty())IconButton(onClick={protocolSearch=""}){Icon(Icons.Outlined.Close,"Clear search")}},singleLine=true,modifier=Modifier.fillMaxWidth().padding(bottom=12.dp))
                }
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
                    listOf("All","Known","Unknown").forEach{f->FilterChip(selected=kind==f,onClick={kind=f;protocolFilter=null},label={Text(f)})}
                    TextButton(onClick={comparing=!comparing;firstId=null}){Text(if(comparing)"Cancel" else "Compare")}
                }
                if(comparing)Text(if(firstId==null)"Select recording A" else "Select a different recording for B",color=Cyan)
            }) {
                LibraryList("live",protocolSearch.trim(),protocolFilter,look.groups&&protocolFilter==null&&!comparing,look.signals,::openProtocol,{id->
                    if(comparing){if(firstId==null)firstId=id else if(firstId!=id)secondId=id}
                    else{val live=captures.firstOrNull{it.id==id};if(live!=null)selected=live else archivedId=id}
                },kind)
            }
            2->Archive(status, { playerPath = it }, {gallery=true}) { file, share -> shareRecording = share; recordingSheet = file.path }
            4->AboutPage{updateCheck++}
            3->Settings(s,status.running||offline,{selected=it},{import.launch(arrayOf("*/*"))},probeFlipper,{updateCheck++},autoFap,{autoFap=it; fapPrefs.edit().putBoolean("auto",it).apply()}){quick=true}
        } } }
        if(wide&&tab==0)Column(Modifier.width(310.dp).fillMaxHeight()){
            Text("LIVE CAPTURES",color=Cyan,fontFamily=MeterFont,fontSize=12.sp,modifier=Modifier.padding(bottom=12.dp))
            if(captures.isEmpty())EmptyState("Waiting for a signal","The list updates during reception.")
            LazyColumn{item{if(look.groups)ProtocolShelf(homeGroups,::openProtocol)else RecentRows(homeRows.take(look.home),s.fontSize){selected=it}}}
        }
        }
    }}
    if (touchLocked) TouchGuard(status.running, ::stopReceiver) { touchLocked = false }
    }
}

/** Desktop KAT's transmit actions: Replay for any capture; a car remote's Lock, Unlock, Trunk and Panic; a gate remote's
 * next code and its own buttons. A remote KAT can only replay (a HiTag2 key it does not know) gets Replay alone. */
@Composable private fun TransmitControls(c:Capture,enabled:Boolean,rtlRxOnly:Boolean,send:(Capture,String,TxButton?)->Unit){
    // A finished key recovery can make the same decode sendable: its key is saved now.
    val recovery by KeyRecovery.running.collectAsStateWithLifecycle()
    val tx=remember(c.decode,recovery?.id){NativeTx.actions(c.decode)}
    val message by Hub.txMessage.collectAsStateWithLifecycle()
    Text("TRANSMIT",color=Dim,fontSize=11.sp)
    if(rtlRxOnly)Text("RTL-SDR is receive-only; transmitting requires a HackRF or a Flipper Zero.",color=Dim,fontSize=11.sp)
    Row{
        TextButton(onClick={send(c,"replay",null)},enabled=enabled&&(c.pulses.isNotEmpty()||tx.rebuilds_replay)){Text("Replay")}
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
    if(!tx.encodes&&c.decode.isNotBlank())Text(if(tx.key_known)"KAT can only replay this remote: it cannot build its codes." else "KAT cannot build this remote's codes (its key is not known): Replay only.",color=Dim,fontSize=11.sp)
    if(message.isNotBlank())Text(message,color=Green,fontSize=11.sp)
}

internal fun captureSource(c:Capture)=when(c.source){
    "Pocket BLE live" -> "Flipper BT"
    RadioKind.FLIPPER.label -> "Flipper USB"
    RadioKind.HACKRF.label -> "HackRF USB"
    RadioKind.RTLSDR.label -> "RTL-SDR USB"
    else -> c.source
}

internal fun captureChannel(c:Capture):String{
    val measured=c.offsetHz?.isFinite()==true
    val label=if(!measured)"Tuned" else if(c.modulation=="FM")"Burst center" else "Carrier"
    return label+"  "+frequency(if(measured)c.heardFrequency else c.frequency)
}
@Composable private fun LatestReception(c:Capture?,running:Boolean,offline:Boolean,onDelete:((Capture)->Unit)?=null,lastKnown:Capture?=null,open:(Capture)->Unit){
    Frame("LATEST RECEIVED SIGNAL",Modifier.fillMaxWidth().testTag("latest-reception")){
        if(c==null){
            Text(if(running||offline)"Waiting for a new signal…"else"Start reception for live monitoring",color=Dim,fontSize=12.sp)
        }else{
            CommandName(c)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Text(c.protocol,Modifier.weight(1f),color=signalColor(c.protocol),fontSize=21.sp,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                if(c.modulation=="AM" || c.modulation=="FM") ModulationBadge(c.modulation,c.rxMode)
            }
            c.recentPeakDbm?.let { Text("Recent RF peak  $it dBm",color=Cyan,fontFamily=MeterFont,fontSize=12.sp) }
            Text("${captureChannel(c)} · ${time(c.time)}",color=Cyan,fontFamily=MeterFont,fontSize=12.sp)
            Text(if(c.edgePreview?.ledUs.orEmpty().isNotEmpty()) "Measured LED frame · 50 pulses" else if(c.edgePreview!=null) "Transition preview · ${captureSource(c)}" else if(c.rfPeak!=null) "RSSI recording · ${captureSource(c)}" else "${c.pulses.size} pulses · ${captureSource(c)}",color=Dim,fontSize=12.sp)
            Row(Modifier.fillMaxWidth().padding(end = 26.dp),verticalAlignment=Alignment.CenterVertically){
                Text("Receptions  ×${c.repeats}",color=Dim,fontSize=10.sp,modifier=Modifier.weight(1f))
                if(onDelete!=null) TextButton(onClick={onDelete(c)}){Text("Delete",color=MaterialTheme.colorScheme.error)}
                TextButton(onClick={open(c)}){Text("Details")}
            }
        }
        lastKnown?.let { signal ->
            Row(Modifier.fillMaxWidth().padding(end = 28.dp).clickable { open(signal) }
                .padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("LAST RECOGNIZED", color = Dim, fontFamily = MeterFont, fontSize = 10.sp)
                Spacer(Modifier.width(10.dp))
                Text(signal.protocol, color = signalColor(signal.protocol), modifier = Modifier.weight(1f))
                Text(time(signal.time), fontFamily = MeterFont, fontSize = 11.sp)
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
            if(group.paths.isNotBlank())Text(group.paths,color=Cyan,fontSize=11.sp)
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
            CommandName(c)
            Text("${captureChannel(c)} · ${c.rxLabel} · ${c.pulses.size} pulses",color=Cyan,fontFamily=MeterFont,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text("${captureSource(c)} · ${"%.1f".format(c.durationUs/1000.0)} ms · ×${c.repeats}",color=Dim,fontSize=10.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
}

@Composable internal fun PulsePlot(c:Capture,modifier:Modifier){val trace=Green;Canvas(modifier.background(Bg,RoundedCornerShape(8.dp))){
    val pulses=c.pulses.take(160);val total=pulses.sumOf{it.duration_us.toLong()}.coerceAtLeast(1);var x=0f;val path=Path()
    pulses.forEachIndexed{index,p->val y=if(p.level)size.height*.2f else size.height*.8f;if(index==0)path.moveTo(x,y)else path.lineTo(x,y);x+=p.duration_us.toFloat()/total*size.width;path.lineTo(x,y)}
    drawPath(path,trace,style=androidx.compose.ui.graphics.drawscope.Stroke(2f))
}}
// Keep the next card anchored when the first recognition arrives or changes.
@Composable internal fun SpectrumRecognition(protocol: String?, channel: String?) {
    val ink = if (protocol == null) Dim else Green
    Column(Modifier.fillMaxWidth()) {
        Text("Last recognized  ·  " + (protocol ?: "—"), color = ink, fontFamily = MeterFont,
            fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(channel ?: "Waiting for a signal…", color = ink, fontFamily = MeterFont,
            fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable private fun SpectrumPlot(status:RadioStatus,rate:Int,hold:Boolean,toggle:()->Unit,canTune:Boolean,tune:(Long)->Unit,lastKnown:Capture?,showWaterfall:Boolean=true,hopPeak:List<Float>?=null){
    val bins=status.spectrum
    val centerHz=status.spectrumCenter
    var marker by remember(centerHz,rate){mutableIntStateOf(-1)}
    var peaks by remember(centerHz,rate,hold,status.running){mutableStateOf(emptyList<Float>())}
    LaunchedEffect(bins,hold,centerHz,rate){if(hold&&bins.isNotEmpty())peaks=if(peaks.size!=bins.size)bins else bins.mapIndexed{i,v->max(v,peaks[i])}}
    val shown=if(hold && hopPeak!=null && hopPeak.size==bins.size)hopPeak else if(hold&&peaks.size==bins.size)peaks else bins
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
    if (status.running) SpectrumRecognition(hit?.protocol, hit?.let(::captureChannel))
    if(marker in shown.indices){
        val noise=remember(bins){bins.sorted()[bins.size/2]}
        Text(String.format(Locale.US,"M  %.4f MHz   %.1f dBFS   Δ %.1f dB",markedHz/1e6,shown[marker],shown[marker]-noise),color=Cyan,fontFamily=MeterFont,fontSize=11.sp)
        TextButton(onClick={tune(markedHz);marker=-1},enabled=canTune&&markedHz in 1_000_000L..6_000_000_000L){Text("Tune to marker")}
    }
    if (showWaterfall) WaterfallPlot(status,rate)
}

@Composable private fun WaterfallPlot(status: RadioStatus, rate: Int, hopRows:List<List<Float>>?=null) {
    val appearance = LocalLook.current
    val update = LocalUpdate.current
    val centerHz = status.spectrumCenter
    var history by remember(centerHz,rate,status.running){mutableStateOf<List<List<Float>>>(emptyList())}
    LaunchedEffect(status.spectrum,status.frequency){if(hopRows==null&&status.running&&status.spectrum.isNotEmpty())history=(listOf(status.spectrum)+history).take(32)}
    ResizePlot("Waterfall",appearance.waterfall,32,200,{update(appearance.copy(waterfall=it))}){m->Canvas(m.background(Bg)){
        (hopRows?:history).forEachIndexed{row,bins->bins.forEachIndexed{col,v->val t=((v+85)/75).coerceIn(0f,1f)
            val color=waterColor(appearance.palette,t)
            drawRect(color,Offset(col.toFloat()/bins.size*size.width,row.toFloat()/32*size.height),androidx.compose.ui.geometry.Size(size.width/bins.size+1,size.height/32+1))
        }}
    }
    }
}

@Composable private fun Settings(s:RadioSettings,running:Boolean,openSignal:(Capture)->Unit,import:()->Unit,probeFlipper:()->Unit,checkUpdate:()->Unit,autoFap:Boolean,setAutoFap:(Boolean)->Unit,appearance:()->Unit){
    var edit by remember(s){mutableStateOf(s)}
    var frequency by remember(s){mutableStateOf((s.frequency/1e6).toString())}
    var catalog by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    fun save(){try{val next=edit.withHopList(edit.hopFrequencies).copy(frequency=RadioSettings.mhz(frequency));Hub.configure(next);Hub.notice.value="Settings saved"}catch(e:Exception){Hub.notice.value=e.message?:"Check settings"}}
    val look=LocalLook.current;val update=LocalUpdate.current
    var search by rememberSaveable{mutableStateOf("")}
    val modern = !LocalStyle.current.classic
    var category by rememberSaveable { mutableStateOf("All") }
    fun matches(words:String):Boolean {
        if(search.isNotBlank()) return words.contains(search.trim(),true)
        if(!modern || category=="All") return true
        val group = when(words.substringBefore(' ').lowercase()) {
            "general","updates" -> "General"
            "appearance" -> "Display"
            "security","location" -> "Privacy"
            "session","backup","iq" -> "Storage"
            else -> "Other"
        }
        return group==category
    }
    val appearanceStyle = LocalStyle.current
    var reset by rememberSaveable{mutableStateOf(false)}
    fun autoSave(){val next=edit.withHopList(edit.hopFrequencies).copy(frequency=RadioSettings.mhz(frequency));if(next!=s)Hub.configure(next)}
    var unsaved by remember{mutableStateOf("")}
    LaunchedEffect(edit,frequency,look.auto,running){
        if(look.auto&&!running){delay(650);unsaved=runCatching{autoSave()}.exceptionOrNull()?.let{it.message?:"check the values"}.orEmpty()} else unsaved=""
    }
    // Leaving the page within that pause dropped the edit, and one value that does not fit kept every later
    // edit from being saved: both without a word.
    val leaving by rememberUpdatedState{
        if(look.auto&&!running&&!AppLock.locked)runCatching{autoSave()}.onFailure{Hub.notice.value="Settings not saved: "+(it.message?:"check the values")}
    }
    DisposableEffect(Unit){onDispose{leaving()}}
    if(reset)AlertDialog(onDismissRequest={reset=false},title={Text("Restore default settings?")},text={Text("Are you sure? This restores radio, appearance and alert settings. Your captures, recordings and favorite frequencies are kept.")},confirmButton={TextButton(onClick={val defaults=RadioSettings();Hub.configure(defaults);edit=defaults;frequency=(defaults.frequency/1e6).toString();appearanceStyle.select(Finish.Cyber);appearanceStyle.reduce(false);update(Appearance(favorites=look.favorites));reset=false}){Text("Restore defaults")}},dismissButton={TextButton(onClick={reset=false}){Text("Cancel")}})
    if(catalog)ProtocolCatalog{catalog=false}
    LazyColumn(Modifier.testTag("settings-list"),verticalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(bottom=30.dp)){
        item{if(modern) VaultHeading("Settings","Personalize your workspace",Icons.Outlined.Tune)
            else {Text("Settings",fontSize=28.sp,fontWeight=FontWeight.Bold);Text("KAT controls · USB reception",color=Dim,fontSize=12.sp)}}
        item{OutlinedTextField(search,{search=it},label={Text("Search settings")},singleLine=true,modifier=Modifier.fillMaxWidth())}
        if(modern && search.isBlank()) item {
            StyleFilter(listOf("All","General","Display","Privacy","Storage","Other"),category){category=it}
        }
        if(matches("general detection alerts sound vibration notifications mute new signals only new protocols only duplicates repeats hackrf flipper usb bluetooth"))item{
            Frame("GENERAL · DETECTION ALERTS"){
                val context = LocalContext.current
                Toggle("HackRF alerts",!look.silenceHackRF,true){update(look.copy(silenceHackRF=!it))}
                Toggle("Flipper alerts · USB & Bluetooth",!look.silenceFlipper,true){update(look.copy(silenceFlipper=!it))}
                Toggle("Detection sound",look.sound,true){update(look.copy(sound=it))}
                Toggle("Detection vibration",look.vibration,true){update(look.copy(vibration=it))}
                Toggle("New protocols only",look.unique,true){update(look.copy(unique=it))}
                Text("One alert per protocol name across all radios while it is in Signals. Repeats are still saved. Deleting the last entry resets that name.",color=Dim,fontSize=12.sp)
                if(look.muted) TextButton(onClick={update(look.copy(muted=false))}){Text("Alerts muted · Unmute")}
                OutlinedButton(onClick={alertSignal(context,look)},enabled=!look.muted && (look.sound || look.vibration)){Text("Test alert")}
            }
        }
        if(matches("security privacy pin lock kat vault"))item{VaultSettings()}
        if(matches("updates github stable check on startup version"))item{Frame("APP UPDATES"){UpdateSettings(checkUpdate)}}
        if(matches("appearance display look feel cards reduce motion theme colors vibration sound mute alerts waterfall palette shortcuts layout signals"))item{OutlinedButton(onClick=appearance,modifier=Modifier.fillMaxWidth()){Text("Display & alerts   ·   "+look.theme)}}
        if(matches("PROTOCOLS / KAT RX "))item{Frame("PROTOCOLS / KAT RX"){
            Text(if(NativeDecoder.available)"${NativeDecoder.protocols.size} native KAT receive decoders"else"Native core unavailable",color=Green,fontSize=15.sp)
            Text("Choose AUTO, AM or FM for SDR reception in RADIO. Flipper receive presets are separate.",color=Dim,fontSize=12.sp)
            OutlinedButton(onClick={catalog=true}){Text("View supported protocols")}
        }}
        if(matches("IQ RECORDING format original c16 cf32 quota storage sigmf zip share export auto peak threshold pre-roll name"))item{Frame("IQ RECORDING"){
            Choice("Recording format",edit.iqRecordingFormat.label,RecordingFormat.entries.map { it.label },!running){ label ->
                edit = edit.copy(iqRecordingFormat = RecordingFormat.entries.first { it.label == label })
                if (look.auto) runCatching { Hub.configure(edit.withHopList(edit.hopFrequencies).copy(frequency=RadioSettings.mhz(frequency))) }
                    .onFailure { Hub.notice.value = it.message ?: "Check settings" }
            }
            Text(when(edit.iqRecordingFormat) {
                RecordingFormat.ORIGINAL -> "Record IQ saves the native I/Q samples in a .cs8 file from HackRF or a .cu8 file from RTL-SDR."
                RecordingFormat.C16 -> "Signed 16-bit I/Q · twice the storage of Original."
                RecordingFormat.CF32 -> "32-bit floating-point I/Q · four times the storage of Original."
            },color=Dim,fontSize=12.sp)
            Choice("Pre-roll (seconds)",edit.iqPreSeconds.toString(),(0..5).map { it.toString() },!running){edit=edit.copy(iqPreSeconds=it.toInt())}
            val hackSeconds=preRollBytes(edit.iqPreSeconds,edit.sampleRate)/(2.0*edit.sampleRate)
            val rtlSeconds=preRollBytes(edit.iqPreSeconds,edit.rtlSampleRate)/(2.0*edit.rtlSampleRate)
            Text("Available at selected rates: %.2f s HackRF / %.2f s RTL-SDR (16 MiB limit).".format(Locale.US,hackSeconds,rtlSeconds),color=Dim,fontSize=12.sp)
            Toggle("Use SigMF ZIP for Export and Share",edit.iqZipForTransfer,!running){edit=edit.copy(iqZipForTransfer=it)}
            Text("Create a ZIP when you export or share. Archive keeps the original for analysis.",color=Dim,fontSize=12.sp)
            Toggle("Save SigMF metadata beside recordings",edit.iqSaveSigmf,!running){edit=edit.copy(iqSaveSigmf=it)}
            Toggle("Auto IQ · peak trigger",edit.iqAuto,!running){edit=edit.copy(iqAuto=it)}
            if(edit.iqAuto){
                Text("Set the frequency on the receiver screen, start RX, then arm Auto IQ. A peak at or above your threshold starts a file.",color=Dim,fontSize=12.sp)
                Choice("Peak threshold (dBFS)",edit.iqTriggerDb.toString(),(-60..0).step(3).map{it.toString()},!running){edit=edit.copy(iqTriggerDb=it.toInt())}
                Choice("Quiet time to close (ms)",edit.iqQuietMs.toString(),listOf("100","250","500","1000","2000","3000"),!running){edit=edit.copy(iqQuietMs=it.toInt())}
            }
            OutlinedTextField(edit.iqPrefix,{ if(it.length<=24 && it.all { c -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c=='-' }) edit=edit.copy(iqPrefix=it) },enabled=!running,singleLine=true,label={Text("Filename prefix")})
            NumberField("IQ quota (MB)",edit.recordingQuotaMb,!running){edit=edit.copy(recordingQuotaMb=it)}
        }}
        if(matches("RADIO frequency gain lna vga amp sample rate bandwidth demodulation auto am fm ook fsk"))item{Frame("RADIO"){OutlinedTextField(frequency,{frequency=it},label={Text("Frequency (MHz)")},enabled=!running,singleLine=true,modifier=Modifier.fillMaxWidth());Choice("Sample rate",edit.sampleRate.toString(),listOf(2_000_000,4_000_000,8_000_000,10_000_000,16_000_000,20_000_000).map{it.toString()},!running){value->val rate=value.toInt();edit=edit.copy(sampleRate=rate,bandwidth=edit.bandwidth.coerceAtMost(Wire.bandwidths.last{it<=rate}))};GainBar(edit,runCatching{edit.frequencies()}.getOrDefault(emptyList()),!running){edit=it};Choice("Filter bandwidth",edit.bandwidth.toString(),Wire.bandwidths.filter{it<=edit.sampleRate}.map{it.toString()},!running){edit=edit.copy(bandwidth=it.toInt())};Choice("Demodulation",edit.modulation,sdrModes,!running){edit=edit.copy(modulation=it)}
            Text("AUTO accepts AM (OOK) and FM (2-FSK) on the same frequency. Stop RX to change mode.",color=Dim,fontSize=12.sp)
        }}
        if(matches("RTL-SDR (RX ONLY) gain ppm bias tee rate"))item{Frame("RTL-SDR (RX ONLY)",Modifier.testTag("rtlsdr-settings")){
            Choice("RTL-SDR sample rate",edit.rtlSampleRate.toString(),RtlSdrUsb.SAMPLE_RATES.map{it.toString()},!running){edit=edit.copy(rtlSampleRate=it.toInt())}
            Toggle("Auto tuner gain (AGC)",edit.rtlAutoGain,!running){edit=edit.copy(rtlAutoGain=it)}
            val rtlTunerGains=RtlSdrUsb.gainsFor(Hub.status.collectAsState().value.firmware)
            Choice("Manual tuner gain",RtlSdrUsb.gainLabel(false,edit.rtlGainTenthsDb),rtlTunerGains.map{RtlSdrUsb.gainLabel(false,it)},!running&&!edit.rtlAutoGain){label->
                rtlTunerGains.firstOrNull{RtlSdrUsb.gainLabel(false,it)==label}?.let{edit=edit.copy(rtlGainTenthsDb=it)}
            }
            NumberField("Frequency correction (PPM)",edit.rtlPpm,!running){edit=edit.copy(rtlPpm=it)}
            Toggle("Bias-Tee (~4.5 V DC)",edit.rtlBiasTee,!running){edit=edit.copy(rtlBiasTee=it)}
            Text("Direct USB OTG for RTL2832U dongles with R820T / R820T2 / R828D or Elonics E4000 tuners (including RTL-SDR Blog V3/V4). Manual gain steps above match whichever tuner was last opened this session; reconnect the dongle once if they look wrong. Keep Bias-Tee OFF unless powering an active LNA/antenna; DC-shorted antennas may damage the dongle.",color=Dim,fontSize=11.sp)
        }}
        if(matches("FLIPPER ZERO updates auto export file name prefix date time test compare folder receptions external probe unknown protocols USB Bluetooth spectrum display scale peak sensitivity gain pulses RSSI recording background screen locked notify notification vibration modulation preset AM FM FSK F4 Ford Jaguar"))item{Frame("FLIPPER ZERO",Modifier.testTag("flipper-settings")){
            Toggle("Check for Flipper updates automatically",autoFap,true,setAutoFap)
            Text("Ask GitHub for a newer KAT Pocket Remote when connecting via Bluetooth or opening Flipper with USB attached.",color=Dim,fontSize=12.sp)
            Choice("Receive (one radio)",if(edit.flipperFm) "FM" else "AM",listOf("AM","FM"),!running){edit=edit.copy(flipperFm=it=="FM")}
            Choice("AM preset",FlipperPresets.label(edit.flipperAmPreset),FlipperPresets.AM.map(FlipperPresets::label),!running){l->edit=edit.copy(flipperAmPreset=FlipperPresets.AM.first{FlipperPresets.label(it)==l})}
            Choice("FM preset",FlipperPresets.label(edit.flipperFmPreset),FlipperPresets.FM.map(FlipperPresets::label),!running){l->edit=edit.copy(flipperFmPreset=FlipperPresets.FM.first{FlipperPresets.label(it)==l})}
            Text("The preset sets the Flipper's receiver, and a remote is read only with one near its own modulation: a Ford or Jaguar Land Rover key needs FM with F4, a PSA key F3, a Kia FM476. Dual RX receives with the AM preset on one radio and the FM preset on the other. Over Bluetooth, KAT Pocket Remote 0.14 takes any preset on either firmware. Over USB, doctor-firmware's rx_raw takes them (F3, F2 and Honda1 only from its setting_user file); other firmwares receive with their own AM.",color=Dim,fontSize=12.sp)
            ReportSettings()
            Toggle("Keep connected RX running in background",look.backgroundRx,!running){update(look.copy(backgroundRx=it))}
            Toggle("Notify on background reception",look.backgroundNotice,look.backgroundRx){update(look.copy(backgroundNotice=it))}
            Text("While connected over USB or Bluetooth, detections go to Signals even with the screen locked. Alerts follow your mute and new-protocols-only settings. Turned off, Flipper RX stops when you leave KAT Mobile.",color=Dim,fontSize=12.sp)
            Choice("USB activity scale",if(look.usbPlotCeiling>0) look.usbPlotCeiling.toString() else "Auto",listOf("Auto","100","300","1000"),true){update(look.copy(usbPlotCeiling=it.toIntOrNull() ?: 0))}
            Choice("Pulse spectrum range (relative dB)",(look.pulseRangeDb.takeIf{it in listOf(30,60,90)} ?: 60).toString(),listOf("30","60","90"),true){update(look.copy(pulseRangeDb=it.toInt()))}
            Text("USB scale sets the top of the activity graph in pulses per update. Spectrum range sets the depth below the strongest band. Both apply immediately and only change the display.",color=Dim,fontSize=12.sp)
            Toggle("Show unknown protocols",edit.flipperShowUnknown,!running){edit=edit.copy(flipperShowUnknown=it)}
            Text("Include unidentified activity in Latest and Signals. Measured LED snapshots are kept even if the phone cannot name the protocol.",color=Dim,fontSize=12.sp)
            NumberField("Bluetooth peak threshold (dBm)",edit.flipperPeakDbm,!running){edit=edit.copy(flipperPeakDbm=it)}
            Text("Pocket Remote 0.8 saves one complete LED-style PWM frame at the RF threshold when available. Open Details for individual HIGH and LOW durations.",color=Dim,fontSize=12.sp)
            Toggle("Prefer external CC1101 over USB",edit.flipperExternal,!running){edit=edit.copy(flipperExternal=it)}
            Text("Checks the GPIO module when USB reception starts. USB RX uses EXT when the module answers and the firmware supports selecting it for RAW reception. Unleashed 095 uses INT for USB RAW. Bluetooth follows the radio selected by KAT Pocket Remote.",color=Dim,fontSize=12.sp)
            OutlinedButton(onClick=probeFlipper,enabled=!running){Text("Probe the Flipper")}
            val probe by Hub.flipperProbe.collectAsStateWithLifecycle()
            probe.forEach{Text(it,fontSize=12.sp,color=Dim)}
        }}
        if(matches("TRANSMIT "))item{Frame("TRANSMIT"){Choice("TX power",txPowerLabel(edit.txVga,edit.txAmp),TX_POWER_STEPS.map{(g,a)->txPowerLabel(g,a)},!running){label->TX_POWER_STEPS.firstOrNull{(g,a)->txPowerLabel(g,a)==label}?.let{(g,a)->edit=edit.copy(txVga=g,txAmp=a)}};Text("Replay, Send next code and the car and gate buttons (in a signal's details) transmit through the HackRF with this TX gain and RF amplifier, as desktop KAT does. Receiving pauses for a transmission. Transmit only to systems you own or may test.",color=Dim,fontSize=11.sp)}}
        if(matches("FREQUENCY HOPPING dwell interval frequencies"))item{Frame("FREQUENCY HOPPING"){Toggle("Hop",edit.hopping,!running){edit=edit.copy(hopping=it)};OutlinedTextField(edit.hopFrequencies,{edit=edit.copy(hopFrequencies=it)},label={Text("Frequencies in MHz, separated by commas")},enabled=!running,modifier=Modifier.fillMaxWidth());ClearHop(edit,!running){edit=it};NumberField("Time per frequency (ms)",edit.hopDwellMs,!running){edit=edit.copy(hopDwellMs=it)};Text("Hop continuously cycles through the list at the set interval, without waiting for a signal to end. A transmission crossing a hop may be incomplete. IQ recording uses one fixed frequency.",color=Dim,fontSize=11.sp)}}
        if(matches("FREQUENCY HOPPING HackRF dual triple simultaneous parallel rx")) item {
            Frame("PARALLEL RX"){
                ParallelHomeToggle()
                ParallelEntry(!running && !Hub.status.collectAsStateWithLifecycle().value.transmitting && !PocketBle.active.collectAsStateWithLifecycle().value,
                    draft=edit,stageHop={updated->
                        edit=updated
                        if(!look.auto)Hub.notice.value="HOP list updated · Save settings to apply"
                    },openSignal=openSignal)
            }
        }
        if(matches("SIGNAL / DETECTION PSA key search"))item{Frame("SIGNAL / DETECTION"){Text("Original KAT DSP: carrier detection, channel filtering, adaptive AM/FM thresholds and pulse extraction. Bursts close after 80 ms of silence. Legacy manual detector settings do not control this pipeline.",color=Dim,fontSize=12.sp);Toggle("Show unknown signals",edit.showUnknown,!running){edit=edit.copy(showUnknown=it)};Toggle("Merge duplicates",edit.ignoreDuplicates,!running){edit=edit.copy(ignoreDuplicates=it)};Toggle("PSA key search",edit.psaKeySearch,!running){edit=edit.copy(psaKeySearch=it)};Text("An undecrypted PSA (Peugeot, Citroën) remote's key is searched in the background, as desktop KAT does: a few seconds of every core for each new remote. Its signal appears when the search ends.",color=Dim,fontSize=12.sp)}}
        if(matches("KEY RECOVERY GPU Vulkan OpenCL backend Adreno HiTag2 KeeLoq search"))item{Frame("KEY RECOVERY"){
            val context=LocalContext.current
            var gpu by remember{mutableStateOf(KeyRecovery.gpuAllowed(context))}
            Toggle("Use the GPU",gpu,true){gpu=it;KeyRecovery.setGpuAllowed(context,it)}
            Text(remember(gpu){KeyRecovery.gpuNote(context)},color=Dim,fontSize=12.sp)
            var backend by remember{mutableStateOf(KeyRecovery.gpuBackend(context))}
            Choice("GPU backend",backend,KeyRecovery.GPU_BACKENDS,gpu){backend=it;KeyRecovery.setGpuBackend(context,it)}
            Text(KeyRecovery.gpuBackendNote(backend),color=Dim,fontSize=12.sp)
        }}
        if(matches("LOCATION GPS tag captures where heard geotag"))item{Frame("LOCATION"){
            val context=LocalContext.current
            var on by remember{mutableStateOf(LocationTag.enabled)}
            val ask=androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()){ res->
                LocationTag.setEnabled(context,res.values.any{it});on=LocationTag.enabled
            }
            Toggle("Tag captures with location (GPS)",on,true){want->
                if(want){if(LocationTag.hasPermission(context)){LocationTag.setEnabled(context,true);on=LocationTag.enabled}
                    else ask.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION,android.Manifest.permission.ACCESS_COARSE_LOCATION))}
                else{LocationTag.setEnabled(context,false);on=false}
            }
            Text("When on, each new capture is tagged with the phone's location and saved in its .fob. The location stays on this phone — KAT never sends it anywhere. Needs the location permission and location switched on in Android.",color=Dim,fontSize=12.sp)
        }}
        if(matches("SESSION / ARCHIVE maximum quota session raw export font size keep screen on"))item{Frame("SESSION / ARCHIVE"){NumberField("Recent session limit",edit.maxCaptures,!running){edit=edit.copy(maxCaptures=it)};Toggle("Save session automatically",edit.autosave,!running){edit=edit.copy(autosave=it)};Toggle("Include RAW pulses in JSON export",edit.includeRaw,!running){edit=edit.copy(includeRaw=it)};Toggle("Keep screen on",edit.keepScreen,!running){edit=edit.copy(keepScreen=it)};NumberField("Signal text size",edit.fontSize,!running){edit=edit.copy(fontSize=it)}}}
        item{Toggle("Auto-save radio settings",look.auto,true){update(look.copy(auto=it))};if(unsaved.isNotBlank())Text("Not saved: $unsaved",color=MaterialTheme.colorScheme.error);Button(onClick=::save,enabled=!running,modifier=Modifier.fillMaxWidth()){Text("Save settings")};Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){TextButton(onClick={reset=true},enabled=!running){Text("Restore defaults",color=MaterialTheme.colorScheme.error,fontSize=12.sp)}};OutlinedButton(onClick=import,enabled=!running,modifier=Modifier.fillMaxWidth()){Text("Import KAT config.ini / RAW / FOB")};if(running)Text("Stop RX to change settings.",color=Cyan)}

        if(matches("Backup & Restore Settings profiles import export share")) item {
            ProfileLibrary(running, { edit.copy(frequency=RadioSettings.mhz(frequency)) }) {
                edit=it
                frequency=(it.frequency/1e6).toString()
            }
        }

    }
}

@Composable private fun AboutAction(label:String, icon:androidx.compose.ui.graphics.vector.ImageVector, tint:Color, modifier:Modifier, click:()->Unit) {
    Surface(onClick=click, modifier=modifier, shape=RoundedCornerShape(10.dp),
        color=androidx.compose.ui.graphics.lerp(Panel,tint,0.07f), border=BorderStroke(1.dp,tint.copy(alpha=0.38f))) {
        Column(Modifier.padding(horizontal=2.dp,vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Icon(icon,contentDescription=null,tint=tint,modifier=Modifier.size(19.dp))
            Text(label,fontSize=11.sp,lineHeight=14.sp,fontWeight=FontWeight.Medium,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable private fun AboutPage(checkUpdate:()->Unit){
    val uriHandler=androidx.compose.ui.platform.LocalUriHandler.current
    // A phone without a browser (or with it disabled) has nothing that opens a link: the app crashed.
    fun open(url:String){runCatching{uriHandler.openUri(url)}.onFailure{Hub.notice.value="No browser available to open $url"}}
    var whatsNew by rememberSaveable{mutableStateOf(false)}
    if(whatsNew)WhatsNew{whatsNew=false}
    var reporting by rememberSaveable{mutableStateOf(false)}
    if(reporting) BugReportDialog { reporting=false }
    LazyColumn(Modifier.testTag("about-list"),verticalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(bottom=24.dp)){
        item{if(LocalStyle.current.classic) Text("About",style=MaterialTheme.typography.headlineMedium)
            else VaultHeading("About","App information and credits",Icons.Outlined.AutoAwesome)}
        item{Column(Modifier.fillMaxWidth().vaultSurface().padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Text("KAT MOBILE",color=Color(0xff65cfff),fontFamily=MeterFont,fontWeight=FontWeight.Bold,letterSpacing=1.sp)
                Text("Version – "+BuildConfig.VERSION_NAME,color=Green,fontFamily=MeterFont,fontSize=13.sp)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                AboutAction("Changes",Icons.Outlined.AutoAwesome,Color(0xff93caff),Modifier.weight(1f)){whatsNew=true}
                AboutAction("Update",Icons.Outlined.SystemUpdate,Green,Modifier.weight(1f),checkUpdate)
                AboutAction("Website",Icons.Outlined.AccountCircle,Color(0xffc3a5ff),Modifier.weight(1f)){open("https://kat.karazajac.io/")}
                AboutAction("GitHub",Icons.Outlined.Code,Color(0xffe7bc83),Modifier.weight(1f)){open("https://github.com/KaraZajac/KAT-Mobile")}
            }
            OutlinedButton(onClick={reporting=true},modifier=Modifier.fillMaxWidth()){
                Icon(Icons.Outlined.BugReport,null,tint=Green)
                Spacer(Modifier.width(8.dp))
                Text("Report a bug")
            }
            Text("Core: kat-core ${BuildConfig.KAT_CORE}, shared with desktop KAT and KAT-GUI\nRadios: HackRF (RX + TX) · RTL-SDR R820T/R820T2/R828D/E4000 (RX only) · Flipper Zero (RX + TX, its command line)\nConnections: Android USB Host or Bluetooth with KAT Pocket Remote.",fontSize=12.sp,color=Dim);Text("${NativeDecoder.protocols.size} native KAT receive decoders, plus Nexus/TFA and Rubicson/Solight sensors. A format match does not confirm a manufacturer; not every physical model has been verified.",fontSize=12.sp,color=Dim);Text("KAT's receive core identifies each signal, and KAT's encoders send Replay, Send next code and the car and gate buttons through the HackRF or a Flipper Zero (a signal's details, Transmit). Key recovery runs KAT's own engines on the phone, from a signal's details: HiTag2 (Fiat, Renault), KeeLoq magic-serial, Ford V1 (JLR) and FAAC SLH, from several presses of one remote — on the phone's GPU if it has one, else the CPU. PSA's key search still runs in the background (Settings, SIGNAL / DETECTION). Imported FOB metadata is preserved.",fontSize=12.sp,color=Dim);Text("Long Range Remote RX",fontWeight=FontWeight.Bold)
            Text("Before leaving a receiver on site, use Leave site to verify a new SD event over MQTT. When you return, While you were away shows how many events reached your phone and whether any are still missing.",fontSize=12.sp,color=Dim)
            Text("Sessions use Android Keystore encryption. IQ recordings stay in app-private storage. When you enable Long Range Remote RX, the phone connects to your MQTT broker over TLS for receiver status and reception history. Checking for app updates, and checking or installing the Flipper's KAT Pocket Remote app, ask GitHub (api.github.com, github.com and raw.githubusercontent.com) for the newest release and the official FAP, only when you check or turn these checks on; nothing about you or your signals is sent.",fontSize=12.sp,color=Dim);Text("KAT source: BSD-3-Clause, © 2026 .kara. Embedded RTL-SDR control driver adapted from rtl-sdr-rs (MPL-2.0); its E4000 tuner driver is ported from librtlsdr (GPL-2.0-or-later), so this app as built is distributed under the GPL, version 3 or later. License texts are included in the project and APK.",fontSize=11.sp,color=Dim)}}
        item{Frame("IQ RECORDINGS AND SIGNALS"){
            Text("Record continuously or arm a peak trigger on the tuned frequency. From Archive, analyze a recording, select a detection and save or share the clip.")
            Text("In Signals, import a signal or IQ file, name a decoded command and open its reception history to inspect or export one reception.",color=Dim,fontSize=13.sp)
        }}
        item { Frame("SDR / AUTO AM + FM") {
            Text("Stop RX and tap the mode beside the frequency, or open Settings → Radio → Demodulation and save. New setups start in AUTO. Existing AM and FM choices are kept.")
            Text("AUTO checks amplitude (AM/OOK) and frequency shifts (FM/2-FSK) in the same samples. A manual choice filters the other path. The badge shows the path that produced each reception, including Unknown.")
            Text("AM and FM totals restart with each RX session and count accepted hits before the library groups repeats. HOP adds visits across frequencies, one frequency at a time. Dual and Triple use one mode with separate totals for each channel.")
            Text("Matching copies from both paths in one burst count once. Distinct results can appear together. Flipper presets are independent.",color=Dim)
        } }
        item{Frame("SIGNALS / EXPORT GUIDE"){ GroupExportGuide() }}
        item { Frame("HACKRF / DUAL & TRIPLE RX") { ParallelGuide() } }
        item { Frame("RESEARCH ASSISTANT") { ResearchGuide() } }
        item { Frame("RF LAB / HACKRF") { LabHelp() } }
        item{Frame("FLIPPER DUAL RX"){
            Text("Use the internal CC1101 and an external module together over Bluetooth. KAT Pocket Remote listens on one frequency with the AM preset on one radio and the FM preset on the other (the Flipper tab; 0.14 takes any preset, 0.13 AM650 and FM238), and KAT's decoders read both.")
            Text("Tap a trace to inspect both levels. Select Princeton frame to see where a measured LED frame falls on the Flipper timeline. Named Dual events stay on this phone and can be reopened from the Flipper tab.",color=Dim,fontSize=13.sp)
        }}
        item{Surface(color=androidx.compose.ui.graphics.lerp(Panel,Cyan,.08f),shape=RoundedCornerShape(8.dp),modifier=Modifier.fillMaxWidth().testTag("kara-thanks")){
            Column(Modifier.fillMaxWidth().padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally){
                Text("Thank you",color=Cyan,fontFamily=FontFamily.Serif,fontStyle=androidx.compose.ui.text.font.FontStyle.Italic,fontSize=21.sp)
                Text("Thank you, Kara, for supporting me in developing the Android app.",textAlign=androidx.compose.ui.text.style.TextAlign.Center,fontSize=13.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { open("https://github.com/viruskrew") },
                    border = androidx.compose.foundation.BorderStroke(1.dp, Green)
                ) {
                    Text("AcidCooKie", fontFamily = FontFamily.Monospace, color = Green)
                }
            }
        }}
    }
}

/** "Recover key" in the signal details: KAT's engines run on the phone to find an unknown remote's
 * key from several presses, as desktop KAT's signal menu does. One search at a time. */
@Composable private fun RecoverKeySection(c:Capture,captures:List<Capture>){
    val context=LocalContext.current
    val running by KeyRecovery.running.collectAsStateWithLifecycle()
    val offer=remember(c.id,captures,running){KeyRecovery.offer(c,captures)}
    val mine=running?.captureIds?.contains(c.id)==true
    when{
        mine->running?.let{r->
            Text("Recovering ${r.label} · ${r.serial}",color=Green,fontSize=12.sp)
            LinearProgressIndicator(progress={r.percent/100f},modifier=Modifier.fillMaxWidth())
            Text(r.progressLine,color=Dim,fontSize=11.sp,fontFamily=MeterFont)
            if(r.gpuProblem.isNotBlank()&&r.engine.startsWith("CPU"))Text(r.gpuProblem,color=Dim,fontSize=11.sp)
            if(r.rates.isNotBlank())Text(r.rates,color=Dim,fontSize=11.sp)
            OutlinedButton(onClick={KeyRecovery.cancel()}){Text("Cancel recovery")}
        }
        offer is KeyRecovery.Offer.Ready->{
            Button(onClick={KeyRecovery.start(context,offer.candidate)?.let{Hub.notice.value=it}},enabled=running==null){
                Text("Recover ${offer.candidate.label}")
            }
            Text(KeyRecovery.hint(offer.candidate.kind),color=Dim,fontSize=11.sp)
            if(running!=null)Text("Another key recovery is running.",color=Dim,fontSize=11.sp)
        }
        offer is KeyRecovery.Offer.NeedMore->
            Text("Capture ${offer.need} presses of this remote to recover its ${offer.label} (${offer.have} so far).",color=Dim,fontSize=11.sp)
        else->{}
    }
}

@Composable private fun WhatsNew(close:()->Unit){
    AlertDialog(onDismissRequest=close,title={Text("What's new · ${BuildConfig.VERSION_NAME}")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("KAT Mobile on 32-bit phones",color=Green,fontWeight=FontWeight.Bold)
        Text("Small phones with Android Go, such as the Motorola Moto E15, could not install the app: their Android is a 32-bit one, even on a 64-bit processor. The one APK is for both kinds of phone now. Decoders: kat-core 2.5.1, as in 2.5.0.")
        Text("2.5.0 · Updates on mobile networks, and the Hyundai Ioniq",color=Green,fontWeight=FontWeight.Bold)
        Text("Check for updates asks GitHub's website where its API has had enough questions from your network, as happens on mobile networks, and says why when GitHub cannot be asked. The key of a 2019 Hyundai Ioniq (Europe) is read, with its counter and its button. Decoders: kat-core 2.5.0.")
        Text("2.4.0 · The Flipper's screen on your phone",color=Green,fontWeight=FontWeight.Bold)
        Text("Flipper → Bluetooth → Connect, with the Flipper on its home screen: Screen shows its display and works its keys. The same panel installs, updates and opens KAT Pocket Remote over Bluetooth, on Unleashed 0.95 too. With the Remote already open, Connect goes straight to it. Decoders: kat-core 2.4.0.")
        Text("2.3.1 · Recover key works right after a search ends",color=Green,fontWeight=FontWeight.Bold)
        Text("A key search started in the moment another ended or was cancelled was given up without a word, or closed the app. Decoders: kat-core 2.3.1.")
        Text("2.2.0 · Kia and Hyundai keys are not read as Peugeot ones",color=Green,fontWeight=FontWeight.Bold)
        Text("Now and then a Kia or Hyundai key's press was also listed as a Peugeot remote: 6 of 400 made-up Kia V0 presses passed PSA's four-bit checksum. A frame that goes on past its 80th bit is no PSA frame. Decoders: kat-core 2.2.0.")
        Text("2.1.0 · Subaru keys: 2-FSK recordings, and the button",color=Green,fontWeight=FontWeight.Bold)
        Text("A 2016 Subaru BRZ key (314.35 MHz, 2-FSK) is read from a recording made with an FSK preset too, and Subaru V2 shows which button was pressed: Lock, Unlock or Trunk. Decoders: kat-core 2.1.0.")
        Text("2.0.1 · Recover key uses the faster of GPU and CPU",color=Green,fontWeight=FontWeight.Bold)
        Text("A phone's CPU can be much faster than its GPU: on a Snapdragon 8 Gen 3 a HiTag2 search needs up to 51 minutes on the CPU and almost 3 hours on the GPU, and KAT took the GPU. With GPU backend on Auto (Settings → KEY RECOVERY), a HiTag2 or KeeLoq search now times both for a few seconds, trying keys all the while, and goes on with the faster one. The progress says which, and how much each of them tries in a second (#15).")
        Text("2.0.0 · One KAT, one number",color=Green,fontWeight=FontWeight.Bold)
        Text("KAT Mobile, desktop KAT and the new KAT-GUI, a desktop interface that shows signals like a logic analyzer, are built on one library now, kat-core. A decoder that is added or fixed there is in all three, and they carry the same version from here on.")
        Text("2.0.0 · AUTO hears AM and FM at once",color=Green,fontWeight=FontWeight.Bold)
        Text("With a HackRF or an RTL-SDR, AUTO takes the on-off keyed and the 2-FSK path from the same reception, so an ordinary remote and a sensor on one frequency are both heard without switching. New setups start with it; a saved AM or FM choice is kept. Every new capture says which path read it, and Export group can write a PDF table.")
        Text("2.0.0 · Recording Doctor and research reports",color=Green,fontWeight=FontWeight.Bold)
        Text("Archive → Inspect recording checks a saved IQ recording without changing it: damaged ends, constant or full-scale samples, DC offset, and details that disagree with the file name. Signals → Signal details → Create research report sums up one signal without its pulses, identifiers or location. Nothing is uploaded.")
        Text("2.0.0 · More frames are checked, fewer false ones listed",color=Green,fontWeight=FontWeight.Bold)
        Text("The checksums of Mazda, BMW, Chevrolet, Buick, GMC, Holden, Kia Mobis, Kia Forte and iDo remotes are checked now, so a damaged frame is not listed as a remote of its own any more. BMW and Mini buttons have their right names, almost twice as many BMW FZV presses are read, and Fiat V1 presses with a damaged beginning are too.")
        Text("2.0.0 · A long list of fixes",color=Green,fontWeight=FontWeight.Bold)
        Text("The vault opens again after a late write and stays open behind the app's own file picker. Exports go on from the last code sent. HackRF transmissions end cleanly, and sending works on Android 8. A Peugeot or Citroën command keeps its key's fast bit clock. Recover key is offered for the KeeLoq, Jaguar Land Rover and FAAC remotes the phone heard, and a KeeLoq key is saved only once three presses agree. Decoders: kat-core 2.0.0.")
        Text("1.61.0 · IQ Studio, RF Lab, Dual / Triple RX",color=Green,fontWeight=FontWeight.Bold)
        Text("Archive → Player reviews, annotates and compares saved IQ recordings. RF Lab, on the HackRF's radio card, compares two antennas and finds the most stable receive gains for one remote. Dual / Triple RX receives two or three nearby frequencies at once, each with its own decoder. In Signals, hold a group to export its pulse timings as a ZIP. RTL-SDR dongles with an Elonics E4000 tuner receive, contributed by @0magicinside; release APKs are GPL-3.0-or-later since then. Receive core: KAT 1.61.0.")
        Text("1.60.1 · Newer Jaguar Land Rover fobs read and send correctly",color=Green,fontWeight=FontWeight.Bold)
        Text("A 2016-and-newer Jaguar Land Rover keyless fob marks every press with a 'generation' flag on its button byte. KAT Mobile now reads that flag, so these fobs' buttons show as Lock, Unlock and so on instead of 'Other', and — once you've loaded the car's key — keeps the flag when you send a different button, so the code goes out in the form the car accepts. Older fobs are unchanged. Receive core: KAT 1.60.1.")
        Text("1.60.0 · A Fiat remote re-fits its key by itself after the counter rolls over",color=Green,fontWeight=FontWeight.Bold)
        Text("When a Fiat V1 remote has been pressed so often that its counter has rolled over well past the point where you recovered its key, KAT Mobile now re-fits that key to the new count on its own the moment the remote is heard again — no 'Recover key' tap and no second press — so it keeps sending fresh codes. A remote KAT has no key for is left untouched. Receive core: KAT 1.60.0.")
        Text("1.59.0 · A recovered Fiat or Renault key is fixed — it doesn't change when you start the car",color=Green,fontWeight=FontWeight.Bold)
        Text("When KAT recovers a Fiat V1 or Renault V1 remote's key, it now says plainly that the key itself never changes — only the rolling code does, once per button press, and starting the car doesn't touch it. These remotes carry a hidden high counter (an 'epoch'); KAT re-fits the saved key as that counter advances, so one remote captured at two different times is recognised as one even if its saved key bytes look different. Receive core: KAT 1.59.0.")
        Text("1.58.0 · Keys recovered from hardened HiTag2 car remotes",color=Green,fontWeight=FontWeight.Bold)
        Text("Some Chrysler, Dodge and Ram keyless remotes scramble their rolling code with a random mask the car keeps changing, which had defeated the usual key search. KAT now reads the hidden keystream and recovers a key from two presses of the same button captured in one burst, before the car is next used — enough to follow that mask session's codes. The key is per-session: it stops working once the car changes its mask. A new research report explains the scheme. Receive core: KAT 1.58.0.")
        Text("1.57.0 · Encrypted Jaguar Land Rover key messages are recognised",color=Green,fontWeight=FontWeight.Bold)
        Text("Newer Jaguar Land Rover keys send their button messages in one of two forms. An open key (an unlocked or aftermarket one) sends them in the clear, which KAT already read and can follow with the next code. A locked key, like a 2021 Range Rover Velar's ultra-wideband key, encrypts them. KAT now recognises the encrypted form and lists it as JLR V2 (encrypted): it reads the key's folded ID but no button or counter, and offers nothing to send. Receive core: KAT 1.57.0.")
        Text("1.56.0 · Themes, an IQ player, a connection panel and RX health",color=Green,fontWeight=FontWeight.Bold)
        Text("Twelve colour themes, and a home dashboard whose cards you can show, hide, reorder and resize live. Open an archived IQ recording to scrub its waterfall, bookmark positions and export a precise clip. The header now tells a USB radio Android has only detected from one it can use; tap it for the connection panel, with recent connections and the last sixty seconds of reception as a live chart that keeps its trace after a USB drop. By AcidCooKie. Receive core: KAT 1.56.0 (unchanged).")
        Text("1.55.0 · HiTag2 key recovery on Snapdragon (Adreno) phones runs faster on OpenCL",color=Green,fontWeight=FontWeight.Bold)
        Text("On a Qualcomm Adreno phone the HiTag2 key search on OpenCL was running slower than the phone's own CPU. KAT now asks the Adreno to hold its clocks up for the search (Qualcomm's performance hint), uses the GPU's preferred work-group size, and runs a leaner kernel that no longer keeps a table in slow memory. The search and the key it finds are unchanged. Receive core: KAT 1.55.0.")
        Text("1.54.0 · Old Chamberlain remotes whose clock runs off now read",color=Green,fontWeight=FontWeight.Bold)
        Text("An old remote's clock can run fast or slow — a 1983 Chamberlain G-3494 runs 7% fast — and the Chamberlain decoder used to read nothing from such a remote, because it expected exactly 1 ms timing. It now measures each signal's own timing, so these remotes decode. Receive core: KAT 1.54.0.")
        Text("1.53.0 · A clear answer when a JLR car key can't be recovered",color=Green,fontWeight=FontWeight.Bold)
        Text("When a key search finds nothing for a confirmed single Jaguar / Land Rover (Ford V1 JLR) fob, the app now explains why: the car most likely uses a full-entropy key (2016 and newer, Hitag-Pro), which can't be recovered from captured presses — it lives only in the car module's memory. Before, it asked you to capture another press and try again, which can never help for such a car. Receive core: KAT 1.53.0.")
        Text("1.52.0 · Key recovery on Snapdragon phones runs on OpenCL",color=Green,fontWeight=FontWeight.Bold)
        Text("On a phone with a Qualcomm Adreno GPU, the HiTag2 key search now runs on Qualcomm's OpenCL, a separate driver from Vulkan, which could stop answering partway through a search (#15). Other phones keep Vulkan; Settings → KEY RECOVERY → GPU backend chooses Auto, OpenCL or Vulkan. When a search's GPU stalls or fails and the CPU takes over, the progress view now says what the GPU was doing, for a bug report. Receive core: KAT 1.52.0.")
        Text("1.51.0 · A new look, four interface styles, and a phone-battery meter",color=Green,fontWeight=FontWeight.Bold)
        Text("Choose a theme in Display & alerts → Look & feel. Hold the top of a card to move it. Drag the lower right corner to resize it. Lock the layout in Cards. The Receive screen also shows a live phone-battery meter — level, charge or drain, power and temperature — with a Display Power Saver toggle that hides the spectrum to save power on long captures. By AcidCooKie. Receive core: KAT 1.50.0 (unchanged).")
        Text("1.50.1 · Key recovery no longer crashes when cancelled quickly",color=Green,fontWeight=FontWeight.Bold)
        Text("Cancelling a key search right after starting it — or starting one with a large saved session — could close the app. Recovery now enters the foreground immediately, so it can't miss Android's deadline. Receive core: KAT 1.50.0 (unchanged).")
        Text("1.50.0 · Save where a signal was heard, plus KAT Vault and signal management",color=Green,fontWeight=FontWeight.Bold)
        Text("Captures now save more: the capture time, the raw pulses, and — new — where the signal was heard. Turn on Tag captures with location (GPS) in Settings (off by default; it asks for the location permission) and each reception is stamped with the phone's location and saved in its .fob. The location stays on the phone and is never sent anywhere; the signal detail shows it, and an imported desktop recording's raw IQ. The Update dialog now shows the changelog. Also new: KAT Vault — an optional PIN lock with encrypted private files (Settings → Security & Privacy); delete a protocol group or a single reception from Signals, with Undo, and silence HackRF or Flipper alerts; and About → Report a bug. Receive core: KAT 1.50.0.")
        Text("1.49.0 · The 2023 Land Rover Defender key fob — read and build its codes",color=Green,fontWeight=FontWeight.Bold)
        Text("A new decoder and encoder for the 2023 Land Rover Defender (L663) keyless fob: the app reads its button, counter and key identity, and can build the next code. The fob's rolling code has no cryptographic authentication — the button and counter are only XOR-masked with the key's own identity, which is sent in the clear in the same message — so one captured press determines every future code. Written up as a KAT research report, with Tomasz Drewczynski. Receive core: KAT 1.49.0.")
        Text("1.48.0 · Fiat V1 remotes transmit Close, and every button by its real name",color=Green,fontWeight=FontWeight.Bold)
        Text("A Fiat V1 remote's Transmit buttons now read Close, Trunk, Lock and Unlock — the remote's own buttons — in place of the generic Lock, Unlock, Trunk and Panic. Close, which no generic button could reach, now transmits. Receive core: KAT 1.48.0.")
        Text("1.47.1 · Key recovery on the phone's GPU is much faster",color=Green,fontWeight=FontWeight.Bold)
        Text("A HiTag2 or KeeLoq key search on the phone's GPU was running far slower than the hardware allows — it could estimate tens of hours for a search a desktop finishes in minutes. It sized its GPU work by the clock, but on a phone each round-trip to the GPU costs far more than the small amount of work it was sending, so the GPU sat idle between round-trips. It now sends much larger batches, keeping the GPU busy. Receive core: KAT 1.47.1.")
        Text("1.47.0 · Nice FloR-S and Nice One remotes transmit",color=Green,fontWeight=FontWeight.Bold)
        Text("The receive core moved to KAT 1.47.0: Nice FloR-S and Nice One gate and garage remotes now decode their serial and counter and transmit — Send next code, the remote's own buttons, and Replay for a saved capture — where before the app could only read them. These remotes roll their code with a table a Flipper keeps in its secure area; KAT now ships that table, so it emulates them the way doctor-firmware does on a Flipper.")
        Text("1.46.2 · Key recovery says how it ended",color=Green,fontWeight=FontWeight.Bold)
        Text("When a search ends, the app now shows whether it found a key, as desktop KAT does, with a notification if you are elsewhere, and the progress line has the time left. If the app closes during a search, its next start says why; if the search was on the GPU, key searches move to the CPU (Settings, KEY RECOVERY, turns the GPU back on). KeeLoq recovery also takes Microchip HCS361 / HCS362 remotes.")
        Text("1.46.2 · New protocol and decode fixes",color=Green,fontWeight=FontWeight.Bold)
        Text("The receive core moved to KAT 1.45.0: it adds PPA gate and garage-door remotes (decode and transmit), checks Feron frames, stops a false Holtek HT12X repeat, reads a stretched Security+ 1.0 start pulse and sends its right next code, and descrambles a Nice O-Code counter.")
        Text("1.46.1 · Recover key for Fiat and Renault remotes",color=Green,fontWeight=FontWeight.Bold)
        Text("A Fiat V1, Fiat V2 or Renault V1 remote whose key KAT does not know now gets Recover key in its details: 1.45.0 and 1.46.0 never offered it for these. Until its key is known, it gets Replay alone: TX Lock and the other car commands sent its captured press whatever button they named.")
        Text("1.46.0 · Flipper app updates from the phone",color=Green,fontWeight=FontWeight.Bold)
        Text("Check Update, on the Flipper tab, reads the KAT Pocket Remote app on your Flipper and the official one for its firmware, verifies the official FAP's SHA-256, and installs or updates it over Bluetooth or USB OTG — no computer needed. Turn on automatic checks in Settings, FLIPPER ZERO. By AcidCooKie.")
        Text("1.46.0 · Back up and restore your settings",color=Green,fontWeight=FontWeight.Bold)
        Text("Settings, Backup & Restore Settings, saves the receiver, Auto IQ, export names and alerts as named profiles you can switch between, export to a file, import, or share with another phone. Wi-Fi and MQTT credentials, captures and folder grants stay on this phone. By AcidCooKie.")
        Text("1.45.0 · Key recovery on the phone",color=Green,fontWeight=FontWeight.Bold)
        Text("A signal's details now have Recover key, running KAT's own engines to find an unknown remote's key from several presses: HiTag2 (Fiat, Renault), KeeLoq magic-serial, Ford V1 (JLR) and FAAC SLH. It runs on the phone's GPU if it has one, else the CPU, in the background with a progress notification and Cancel. When a key is found the remote's captures decode with it, and the key is kept for next time. A JLR car key is never shown.")
        Text("1.44.1 · Hyundai trunk buttons",color=Green,fontWeight=FontWeight.Bold)
        Text("KAT 1.44.1's core: a Hyundai i40's Kia V5 remote sends 0x5 for its boot button, and Hyundai i30 Kia V2 remotes send 0x9. Both showed as Other; they are Trunk now, and TX Trunk sends them. Signal details show the button and counter of a remote that sends no serial, such as an Audi key of the BCM2 system (Audi V3).")
        Text("1.44.0 · App updates and Flipper exports",color=Green,fontWeight=FontWeight.Bold)
        Text("Check for official releases from About, Update, or Settings, APP UPDATES; turn on the check at startup there if you want it. KAT Mobile downloads the release's APK and checks its SHA-256, package, version and signing certificate before Android's installer opens. Auto-export saves a Flipper's known receptions as files, in a folder and with a name you choose, and Compare two receptions sets USB and Bluetooth side by side. By AcidCooKie.")
        Text("Fixed",color=Cyan,fontWeight=FontWeight.Bold)
        Text("Renault V1 (KAT 1.44.0's core) reads both long frames of a press: the second was lost when the first ended in a 1 bit.")
        Text("1.43.0 · A Flipper's receive preset",color=Green,fontWeight=FontWeight.Bold)
        Text("Choose what a Flipper receives with, on the Flipper tab under the frequency or in Settings, FLIPPER ZERO: AM650, AM270 or AM101 for AM, FM238, FM476, F4, F3, F2, Honda1, FM12K or FM20K for FM, each labelled with the remotes it reads. A Ford or Jaguar Land Rover key needs F4. Over Bluetooth, KAT Pocket Remote 0.14 (in the companion folder) loads any of them on Unleashed and doctor-firmware; over USB, doctor-firmware's console takes them.")
        Text("Fixed",color=Cyan,fontWeight=FontWeight.Bold)
        Text("A fast PSA remote, such as a 2016 Peugeot 208 or a Citroën key, received through a Flipper never reached the key search: it does now, over USB and Bluetooth. Send next code names a PSA remote's button as the remote numbers it, and from a held press sends a new press.")
        Text("1.42.3 · Flipper RX with the phone locked",color=Green,fontWeight=FontWeight.Bold)
        Text("Start RX with a Flipper on USB or Bluetooth, then lock the phone or switch apps: receptions keep arriving in Signals. Over Bluetooth an ongoing notification shows it, with Stop RX. Settings, FLIPPER ZERO: Keep connected RX running in background (on by default), Notify on background reception and Detection vibration. By AcidCooKie.")
        Text("1.42.2 · PSA key search",color=Green,fontWeight=FontWeight.Bold)
        Text("An undecrypted PSA (Peugeot, Citroën) remote's key is searched in the background, as desktop KAT does: a 2016 Peugeot 208 and the other TEA-mode PSA remotes read with their serial, button and counter, and can be sent. Each new frame takes a few seconds; the switch is in Settings, SIGNAL / DETECTION.")
        Text("Sent as the remote sends",color=Cyan,fontWeight=FontWeight.Bold)
        Text("Send next code and the car buttons keep the recorded remote's clock. A fast PSA remote such as the 208 goes out at its own half bit, and Send next code keeps a PSA remote's button: an Unlock was sent as Lock.")
        Text("1.42.0 · Car keys and transmit over Bluetooth",color=Green,fontWeight=FontWeight.Bold)
        Text("With KAT Pocket Remote 0.13 on the Flipper, every remote KAT reads arrives over Bluetooth, car keys and 2-FSK remotes included. Dual RX now decodes both radios: an AM/OOK remote from one, a 2-FSK remote from the other. Without a HackRF or a USB Flipper, Replay, the car buttons and Send next code go out through the Flipper.")
        Text("Fixed",color=Cyan,fontWeight=FontWeight.Bold)
        Text("After a Bluetooth Flipper had been connected, nothing could be sent, not even through a HackRF or a USB Flipper, until the app restarted. Transmissions now go to a HackRF first, then a USB Flipper, then a Flipper on Bluetooth.")
        Text("1.41.0 · Every KAT protocol",color=Green,fontWeight=FontWeight.Bold)
        Text("The receive core now comes from KAT 1.41.0, released together with this version: all 170 of KAT's decoders. New are HT680 (Holtek HT680 tri-state gate and garage remotes) and Chamberlain / LiftMaster remotes with a 3-position DIP switch, and BMW FZV receptions are no longer hidden as failed checks.")
        Text("1.41.0 · IQ clips and named signals",color=Green,fontWeight=FontWeight.Bold)
        Text("IQ recording settings",color=Cyan,fontWeight=FontWeight.Bold)
        Text("Keep the receiver’s native format (.cs8 on HackRF, .cu8 on RTL-SDR), or record C16 or CF32. Set the pre-roll, storage quota and filename prefix. SigMF metadata and ZIP packaging for export or sharing are optional.")
        Text("Auto IQ",color=Cyan,fontWeight=FontWeight.Bold)
        Text("Start RX on the frequency you want and arm Auto IQ. Choose the peak threshold that starts a recording and the quiet time that closes it. Each recording gets a timestamp.")
        Text("Archive, clips and sharing",color=Cyan,fontWeight=FontWeight.Bold)
        Text("Open a detection on the IQ timeline, choose the padding around it and save that part as a clip. Analyze the clip independently, export it in the original format, C16, CF32 or SigMF ZIP, or share it through Android. Open a received SigMF ZIP directly in KAT Mobile.")
        Text("Import signal or IQ",color=Cyan,fontWeight=FontWeight.Bold)
        Text("In Signals, choose a RAW SUB or KAT FOB to inspect its pulses. Select an IQ recording or SigMF ZIP to open the same analysis as Archive.")
        Text("Individual receptions",color=Cyan,fontWeight=FontWeight.Bold)
        Text("Show receptions lists new arrivals separately, with timestamps, spacing, pulse counts, duration and peak strength when available. Export one reception as JSON. A stored Princeton waveform can also be saved as RAW SUB or KAT FOB.")
        Text("Remember label",color=Cyan,fontWeight=FontWeight.Bold)
        Text("Give an identified command a local name. It appears in Latest received signal, in its details and beside the protocol in the Signals list. Other buttons can have their own names.")
        Text("1.41.0 · Check your receiver before leaving",color=Green,fontWeight=FontWeight.Bold)
        Text("Leave site disconnects Bluetooth and waits for a fresh receiver status. Trigger one new event to see its SD record number and the phone’s network when it arrives over MQTT.")
        Text("While you were away",color=Cyan,fontWeight=FontWeight.Bold)
        Text("After a successful check, follow new events from that point. See how many arrived during the connection, how many were recovered from history and how many are still missing. The summary survives closing and reopening the app.")
        Text("1.40.2 · Long Range Remote RX",color=Green,fontWeight=FontWeight.Bold)
        Text("Test your MQTT broker, then connect over Bluetooth to set the receiver frequency and choose a Wi-Fi network for the ESP-AT module. Once the uplink is verified, follow the receiver from the Long RX tab over cellular or Wi-Fi.")
        Text("Live reception and SD history",color=Cyan,fontWeight=FontWeight.Bold)
        Text("Watch receiver status and signal strength live. The Flipper keeps a local journal while the phone is away. Open a saved event to inspect its reception trace and, when available, the measured HIGH and LOW pulse durations.")
        Text("1.40.1 · Dual AM/FM reception",color=Green,fontWeight=FontWeight.Bold)
        Text("Connect KAT Pocket Remote 0.11 with an external CC1101 attached. Choose AM EXT / FM INT or AM INT / FM EXT. Dual channel monitor shows two activity strips, resizable level plots and 64 paired readings on a shared dBm scale.")
        Text("Inspect a burst",color=Cyan,fontWeight=FontWeight.Bold)
        Text("Tap either trace to hold both readings. Last peak keeps a rise of 10 dB or more above the recent median. Princeton frame aligns the 50 measured AM pulse durations with both traces using the Flipper clock. The shaded band marks the frame and the cursor shows the paired interval. Return to live resumes scrolling.")
        Text("Save and compare events",color=Cyan,fontWeight=FontWeight.Bold)
        Text("Save event keeps a named window on the phone. Swap radios reverses the receivers at the same frequency and starts a fresh trace. Open Saved Dual events even while disconnected. Compare radios pairs two saved windows at the same frequency with opposite assignments. FM shows received power; LED frame identification uses the AM channel.")
        Text("Earlier changes · 1.40.0",color=Dim,fontWeight=FontWeight.Bold)
        Text("Flipper display and tuning",color=Green,fontWeight=FontWeight.Bold)
        Text("Resize Session Review from its lower-right corner. Select an RSSI reading to recall the receiver channel. Bluetooth link strength is shown separately. RAW files show pulse timing and available format matches. Reset restores the Flipper display settings.",color=Dim,fontSize=13.sp)
        Text("Bluetooth session review",color=Green,fontWeight=FontWeight.Bold)
        Text("Hold the last 30 seconds of RSSI and tap a reading to see its frequency, radio and available capture. Save matching 10-second INT and EXT windows for comparison. A gap marks interrupted reception. Sound and vibration follow your detection alert settings.",color=Dim,fontSize=13.sp)
        Text("RAW file browser",color=Cyan,fontWeight=FontWeight.Bold)
        Text("Open a RAW SUB from your phone during reception. For Flipper SD, disconnect Remote and return the Flipper to its home screen. Browse folders and inspect the waveform page by page.",color=Dim,fontSize=13.sp)
        Text("Flipper workspace",color=Green,fontWeight=FontWeight.Bold)
        Text("The connection status identifies the active INT or EXT receiver. USB attachment opens the Flipper tab from HackRF. Start RX shows a timer, pulse activity and a ten-second peak marker. Adjust the USB scale and pulse spectrum range in Flipper Zero settings. Bluetooth shows live RSSI. Record collects Princeton captures. Stop recording opens the waveform, individual RAW SUB export and session CSV, or an empty-session summary.")
        Text("Ford V3: Trunk reads as Trunk",color=Green,fontWeight=FontWeight.Bold)
        Text("A European Ford key's Trunk press (Ford V3, as a 2017 C-Max sends it) was shown as Lock. The button now reads as the key sends it: Lock, Unlock, Trunk or Panic.")
        Text("Next codes shaped like the remotes'",color=Green,fontWeight=FontWeight.Bold)
        Text("\"Send next code\" now sends what the remotes send, checked against every remote in KAT's recording library: a Fiat V2 press (Alfa Romeo, Maserati, Jeep, Chrysler) is a wake-up burst and five frames 125 ms apart, VAG Golf 4-era fobs get their own shorter preamble, a Kia V3/V4 press opens with the remote's 60 ms carrier, and PSA 2-Button repeats every 240 ms. Kia V5 copies no longer run into each other, and Ford V0 frames stay 100 ms apart.")
        Text("VAG: the next code as the remote counts",color=Green,fontWeight=FontWeight.Bold)
        Text("\"Send next code\" moved a VAG remote's counter 3 a press, as only the Audi A3's remotes do. A 2018 Audi Q3, Passats, the Golf 4 and Skoda and Seat remotes move it 1 and now get the code they send next. And about one A3 press in five is no longer shown as a remote with a random serial.")
        Text("Live frequencies, a signal library and IQ analysis",color=Green,fontWeight=FontWeight.Bold)
        Text("By AcidCooKie. Receive shows the carrier or burst centre each press was heard on, and the spectrum keeps short bursts, with peak hold, a marker and tuning to it. Every capture stays in an encrypted library on the phone after it leaves the recent session: search it, group it by protocol, compare two waveforms, export one again. IQ analyses are saved and can be reopened. Themes, detection alerts, shortcuts, searchable settings and an About tab.")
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
        Text("kat-core ${BuildConfig.KAT_CORE}",color=Green,fontWeight=FontWeight.Bold)
        Text("The decoders are those of kat-core ${BuildConfig.KAT_CORE}, the library KAT Mobile shares with desktop KAT and KAT-GUI: its ${NativeDecoder.protocols.size} decoders and its encoders, with Ford V1's whole press, the Siemens and Microchip noise checks, and the Flipper Zero's console session, which KAT Mobile uses unchanged.")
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
        Text("Thank you, Kara, for supporting me in developing the Android app. AcidCooKie")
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
@Composable internal fun Toggle(label:String,value:Boolean,enabled:Boolean,change:(Boolean)->Unit){Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(label,modifier=Modifier.weight(1f),fontSize=13.sp);Switch(checked=value,onCheckedChange=change,enabled=enabled,modifier=Modifier.testTag("toggle-$label"))}}
@Composable private fun NumberField(label:String,value:Int,enabled:Boolean,change:(Int)->Unit){var text by remember(value){mutableStateOf(value.toString())};OutlinedTextField(text,{text=it;it.toIntOrNull()?.let(change)},label={Text(label)},singleLine=true,enabled=enabled,modifier=Modifier.fillMaxWidth())}

@Composable private fun Archive(status:RadioStatus, openPlayer:(String)->Unit, openGallery:()->Unit, openRecording:(File,Boolean)->Unit){
    val context=androidx.compose.ui.platform.LocalContext.current;val scope=rememberCoroutineScope()
    var refresh by remember{mutableIntStateOf(0)}
    var reportKey by rememberSaveable{mutableStateOf<String?>(null)}
    remember(reportKey){reportKey?.let{AnalysisHistory.read(context,android.net.Uri.parse(it))}}?.let{AnalysisView(it,reportKey!!){reportKey=null}}
    val settings by Hub.settings.collectAsStateWithLifecycle()
    val analysisRevision by AnalysisHistory.revision.collectAsStateWithLifecycle()
    val openIq by Hub.openedIqReport.collectAsStateWithLifecycle()
    val files=remember(refresh,status.recording,analysisRevision,reportKey,openIq){File(context.getExternalFilesDir(null),"recordings").listFiles().orEmpty().filter{it.isFile && IqFormat.fromName(it.name)!=null}.sortedByDescending{it.lastModified()}}
    val offline by Hub.offlineBusy.collectAsStateWithLifecycle()
    var imported by rememberSaveable{mutableStateOf<String?>(null)}
    val historyRevision by AnalysisHistory.revision.collectAsStateWithLifecycle()
    val importedReport=remember(imported,historyRevision){imported?.let{AnalysisHistory.read(context,android.net.Uri.parse(it))}}
    var pendingDelete by rememberSaveable{mutableStateOf<String?>(null)}
    pendingDelete?.let{path->
        val target=File(path)
        AlertDialog(onDismissRequest={pendingDelete=null},containerColor=Panel,
            title={Text("Delete this recording?")},text={Text(target.name+"\n\nThis also removes its bookmarks and saved analysis.")},
            dismissButton={TextButton(onClick={pendingDelete=null}){Text("No")}},
            confirmButton={TextButton(enabled=!offline&&status.recording!=target.name,onClick={
                pendingDelete=null
                if(target.delete()){
                    File(path+".json").delete()
                    File(target.parentFile,target.nameWithoutExtension+".sigmf-meta").delete()
                    iqMarks(context).edit { remove(target.name);remove("position:"+target.name) }
                    AnalysisHistory.remove(context,android.net.Uri.fromFile(target))
                    refresh++
                }else Hub.notice.value="Could not delete recording"
            }){Text("Yes, delete",color=MaterialTheme.colorScheme.error)}})
    }
    val iqImport=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)runCatching{
        runCatching { context.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        Hub.analyze(context,uri);imported=uri.toString()
    }.onFailure{Hub.notice.value=it.message.orEmpty()}}
    LazyColumn(verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=20.dp)){
        item{
            val formats = "CS8 / CU8 / C16 / CF32 · SigMF ZIP"
            if (LocalStyle.current.classic) {
                Text("IQ archive",fontSize=28.sp,fontWeight=FontWeight.Bold)
                Text(formats,color=Dim,fontSize=12.sp)
            } else VaultHeading("IQ archive",formats,Icons.Outlined.FolderOpen)
            DoctorActivity()
            ResearchButton()
            TextButton(onClick=openGallery) { Text("Snapshot gallery") }
            Row{TextButton(onClick={refresh++}){Text("Refresh")};TextButton(onClick={if(offline)Hub.cancelAnalysis()else iqImport.launch(arrayOf("*/*"))},enabled=!status.running){Text(if(offline)"Cancel analysis"else"Analyze IQ file")}}}
        if(status.radioKind!=RadioKind.FLIPPER)item{RecordingBudget(status.budgetRate(settings),settings.recordingQuotaMb,status.recordingBytes,status.recording,settings.iqRecordingFormat)}
        if(importedReport!=null)item{OutlinedButton(onClick={reportKey=imported}){Text("View analysis · "+importedReport.name)}}
        if(files.isEmpty())item{EmptyState("No IQ recordings","Enable recording during USB reception.")}
        items(files,key={it.path}){file->val fileUri=android.net.Uri.fromFile(file)
            val saved=remember(file.path,historyRevision,refresh){AnalysisHistory.read(context,fileUri)}
            Frame(file.name,Modifier.testTag("archive-file-"+file.name)){Text(size(file.length()),color=Dim)
            OutlinedButton(onClick={openPlayer(file.path)}, enabled=file.name!=status.recording && !offline && !status.running){ Text("Player") }
            ResearchButton(file=file,enabled=file.name!=status.recording && !offline && !status.running)
            if(saved!=null)OutlinedButton(onClick={reportKey=fileUri.toString()}){Text("View analysis")}
            Row{TextButton(onClick={runCatching{Hub.analyze(context,android.net.Uri.fromFile(file))}.onFailure{Hub.notice.value=it.message.orEmpty()}},enabled=!status.running&&!offline&&file.name!=status.recording){Text("Analyze")};TextButton(onClick={openRecording(file,false)},enabled=file.name!=status.recording){Text("Export")};TextButton(onClick={openRecording(file,true)},enabled=file.name!=status.recording){Text("Share")};TextButton(onClick={pendingDelete=file.path},enabled=!offline&&file.name!=status.recording){Text("Delete",color=MaterialTheme.colorScheme.error)}}}}
        item{ActivityLog()}
    }
}

@Composable private fun ActivityLog(){
    Frame("ACTIVITY LOG"){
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
    }
}

@Composable private fun RecentRows(rows:List<Capture>,font:Int,open:(Capture)->Unit){
    val columns=when(LocalLook.current.layout){"One column"->1;"Two columns"->2;else->if(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp>=600)2 else 1}
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){rows.chunked(columns).forEach{line->
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){line.forEach{c->Box(Modifier.weight(1f)){CaptureRow(c,font){open(c)}}};if(line.size<columns)Spacer(Modifier.weight(1f))}
    }}
}

@Composable internal fun FlipperTool(label:String,icon:androidx.compose.ui.graphics.vector.ImageVector,
    enabled:Boolean,modifier:Modifier,highlight:Boolean=false,activate:()->Unit){
    val ink=when{highlight->Green;enabled->Cyan;else->Dim.copy(alpha=.58f)}
    Surface(onClick=activate,enabled=enabled,modifier=modifier,shape=RoundedCornerShape(12.dp),
        border=androidx.compose.foundation.BorderStroke(1.dp,ink.copy(alpha=if(highlight).62f else if(enabled).26f else .12f)),
        color=if(highlight)Green.copy(alpha=.12f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha=.32f)){
        Column(Modifier.padding(horizontal=2.dp,vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=Arrangement.spacedBy(4.dp)){
            Icon(icon,null,Modifier.size(19.dp),tint=ink)
            Text(label,color=if(enabled && !highlight)MaterialTheme.colorScheme.onSurface else ink,
                fontSize=if(label.length>9)11.sp else 12.sp,lineHeight=16.sp,maxLines=1,
                overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@android.annotation.SuppressLint("MissingPermission")
@Composable private fun RemoteDevices(activity:ComponentActivity, manage:Boolean, onRemote:(android.bluetooth.BluetoothDevice)->Unit, onClose:()->Unit){
    val adapter=activity.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
    val devices=remember { adapter?.bondedDevices.orEmpty().filter{it.name.orEmpty().contains("Flipper",true)}.sortedBy{it.name} }
    var picked by remember { mutableStateOf<android.bluetooth.BluetoothDevice?>(null) }
    val prefs=remember { activity.getSharedPreferences("flipper_connections",0) }
    var otherFirmware by remember(picked) { mutableStateOf(false) }
    val close={PocketBle.devicePicker.value=false;onClose()}
    AlertDialog(onDismissRequest=close,icon={Icon(Icons.Outlined.Bluetooth,null,tint=Cyan)},
        title={Text(picked?.name ?: "Flipper devices")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
            val device=picked
            if(device==null){
                Text(if(devices.isEmpty()) "Pair a Flipper in Android Bluetooth settings." else if(manage)"Manage paired devices" else "Choose a paired Flipper",color=Dim)
                devices.forEach{d->OutlinedButton(onClick={if(manage)picked=d else onRemote(d)},modifier=Modifier.fillMaxWidth()){
                    Icon(Icons.Outlined.Sensors,null);Text(d.name,Modifier.weight(1f).padding(start=8.dp));Icon(Icons.Outlined.ChevronRight,null)
                }}
            }else{
                Text("Connect from Flipper Home to check for updates and choose a mode.",color=Dim)
                Button(onClick={onRemote(device)},modifier=Modifier.fillMaxWidth()){Text("Connect Flipper")}
                OutlinedButton(onClick={close();PocketBle.connect(activity,device,true)},modifier=Modifier.fillMaxWidth()){Text("Remote already open")}
                TextButton(onClick={otherFirmware=!otherFirmware}){Text(if(otherFirmware) "Hide firmware options" else "Other firmware options")}
                if(otherFirmware){
                    Text("For a Flipper running the full KAT Pocket 0.5 firmware. If KAT Pocket Remote is open, use Connect Remote above.",color=Dim)
                    OutlinedButton(onClick={PocketBle.connect(activity,device,false)},modifier=Modifier.fillMaxWidth()){Text("Connect to Pocket firmware")}
                }
                if(device.address in prefs.getStringSet("saved",emptySet()).orEmpty())TextButton(onClick={PocketBle.forget(activity,device);picked=null}){Text("Forget saved connection")}
            }
        }},dismissButton={TextButton(onClick=close){Text("Close")}},confirmButton={if(picked==null)TextButton(onClick={close();activity.startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))}){Text("Pair device")}else TextButton(onClick={picked=null}){Text("Back")}})
}
