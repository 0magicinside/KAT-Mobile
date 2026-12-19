package app.katmobile

import android.app.PendingIntent
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.abs
import kotlin.math.roundToLong
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import android.content.*
import android.hardware.usb.UsbManager
import android.view.WindowManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.Locale

private fun mhzText(hz:Long)=hz.toBigDecimal().movePointLeft(6).stripTrailingZeros().toPlainString()
private fun clockText(ms:Long)="%02d:%02d".format(Locale.US,ms/60000,ms/1000%60)

@Composable internal fun parallelHomeEnabled():Boolean {
    val prefs=LocalContext.current.getSharedPreferences("parallel_rx",0)
    var enabled by remember {mutableStateOf(prefs.getBoolean("home",true))}
    DisposableEffect(prefs) {
        val listener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { store,key ->
            if(key=="home" || key==null) enabled=store.getBoolean("home",true)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {prefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    return enabled
}

@Composable internal fun ParallelHomeToggle(){
    val prefs=LocalContext.current.getSharedPreferences("parallel_rx",0)
    Toggle("Show on HackRF home",parallelHomeEnabled(),true){prefs.edit().putBoolean("home",it).apply()}
}

@Composable internal fun ParallelEntry(enabled:Boolean, startHop:(()->Unit)?=null, draft:RadioSettings?=null, stageHop:((RadioSettings)->Unit)?=null, openSignal:(Capture)->Unit={}) {
    var show by rememberSaveable { mutableStateOf(false) }
    if(show) CompositionLocalProvider(LocalLiveTile provides false){
        ParallelPanel(openSignal,stageHop,startHop,draft) { show=false }
    }
    Surface(onClick={show=true},enabled=enabled,modifier=Modifier.heightIn(min=40.dp).testTag("parallel-open"),
        color=androidx.compose.ui.graphics.lerp(Panel,Green,if(enabled).08f else .02f),
        shape=RoundedCornerShape(LocalLook.current.skin?.radius?.dp ?: 12.dp),
        border=BorderStroke(1.dp,Green.copy(alpha=if(enabled).42f else .15f))) {
        Row(Modifier.padding(horizontal=8.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            val accent=if(enabled) Green else Dim
            val side=if(enabled) Cyan else Dim
            Canvas(Modifier.size(22.dp).background(accent.copy(alpha=.12f),androidx.compose.foundation.shape.CircleShape)){
                for(i in 0..2){
                    val x=size.width*(.30f+.2f*i)
                    val h=size.height*listOf(.13f,.26f,.18f)[i]
                    drawLine(if(i==1)accent else side,Offset(x,center.y-h),Offset(x,center.y+h),2.6.dp.toPx(),StrokeCap.Round)
                }
            }
            Text(if(startHop!=null)"Dual / Triple" else "Dual / Triple RX",fontWeight=FontWeight.Bold,color=accent,fontSize=12.sp,modifier=Modifier.weight(1f,fill=false))
        }
    }
}

@Composable private fun Lane(view:MonitorView,index:Int, state:ChannelStats, elapsed:Long, selected:Boolean, event:ChannelEvent?, inspect:(ChannelEvent)->Unit, select:()->Unit) {
    val tint=when(index){0->Green;1->Cyan;else->androidx.compose.ui.graphics.lerp(Cyan,Green,.5f)}
    Column(Modifier.fillMaxWidth().vaultSurface().clickable(onClick=select).padding(12.dp),
        verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Text(("${'A'+index}"),color=Bg,fontWeight=FontWeight.Bold,
                modifier=Modifier.background(tint,RoundedCornerShape(6.dp)).padding(horizontal=9.dp,vertical=4.dp))
            Text(mhzText(state.hz)+" MHz",Modifier.weight(1f),color=tint,fontWeight=FontWeight.Bold,fontSize=17.sp)
            Text(if(state.trace.isEmpty())"—" else "${state.db} dBFS",fontSize=13.sp)
        }
        val inactive=Dim.copy(alpha=.18f)
        if(view.meter)Canvas(Modifier.fillMaxWidth().height(10.dp)){
            val w=size.width/36
            repeat(36){ i ->
                drawRect(if((state.db+90)*36/90>i)tint else inactive,
                    Offset(i*w,0f),androidx.compose.ui.geometry.Size(w*.78f,size.height))
            }
        }
        if(view.trend)key(index,selected){
        val prefs=LocalContext.current.getSharedPreferences("parallel_rx",0)
        val key="plot-$index-$selected"
        var height by remember{mutableIntStateOf(prefs.getInt(key,if(selected)90 else 44))}
        ResizePlot("channel ${'A'+index}",height,36,240,{height=it;prefs.edit().putInt(key,it).apply()}){ m ->
        Canvas(m.padding(end=18.dp)){
            for(tick in 1..3)drawLine(inactive,Offset(0f,size.height*tick/4),Offset(size.width,size.height*tick/4))
            val values=state.trace
            fun point(i:Int)=Offset(size.width*(50-values.size+i)/49f,
                size.height*(-values[i]/90f).coerceIn(.03f,.97f))
            for(i in 1 until values.size)drawLine(tint,point(i-1),point(i),1.6.dp.toPx(),StrokeCap.Round)
        }}}
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            if(!view.protocols)Spacer(Modifier.weight(1f)) else if(event==null) Text("No packets",Modifier.weight(1f),color=Dim,fontSize=12.sp)
            else Text(event.capture.rxLabel+" · "+event.capture.protocol+"  ›",Modifier.weight(1f).clickable{inspect(event)}.padding(vertical=6.dp),color=tint,fontWeight=FontWeight.Bold)
            if(state.trace.isNotEmpty())Text("Peak ${state.trace.max()} dBFS",color=Dim,fontSize=12.sp)
            Text("AM ${state.modes.am}  FM ${state.modes.fm}",color=tint,fontSize=12.sp)
        }
        if(selected) Text(if(state.count>0)"Last hit  "+clockText(state.lastMs)+"  ·  "+
            ((elapsed-state.lastMs)/1000)+" s before snapshot" else "Listening for packets",
            fontSize=12.sp,color=Dim)
    }
}

@Composable internal fun ParallelGuide(){
    val steps=listOf(
        "1   Choose a receiver" to "Connect one HackRF over USB. Stop ordinary RX, Bluetooth and IQ analysis. Tap the main frequency and choose Tune & start RX for one frequency. Tune alone selects Single RX without starting. Both preserve your HOP list. Tap HOP to return to that list. Open Dual / Triple at the top of the radio card or below Frequency Hopping in Settings. Show on HackRF home controls the shortcut immediately and survives restarts. You can always open this monitor from Settings. Opening the monitor keeps your HOP list and timing unchanged.",
        "2   Set up the channels" to "Choose Dual or Triple. Enter MHz using a dot or comma, up to six decimal places. For example, try 433.92 and 433.42, then add 434.42. Use main frequency for A copies the saved receiver frequency without replacing B or C. Use different frequencies at least 0.400 MHz apart. A shared center must fit them within ±1.4 MHz and avoid the center spike. For distant bands such as 433 and 868 MHz, use Hop.",
        "Switch to HOP" to "Around A shows the outer limits for another channel. The full set must fit 2.8 MHz with a valid center. Compatible means simultaneous receive. For valid, distinct channels that cannot fit together, choose Switch to HOP. For example 101.3, 433 and 2412 MHz run in that order, one at a time. Confirm to replace the HOP list. Cancel keeps the old list. From Settings, save the form if auto-save is off. From HackRF, confirm to save the list and begin scanning automatically. The LIVE label follows the active frequency automatically. Other readings show their age. Spectrum, peak hold and waterfall follow the tuner and keep separate traces per frequency. Waterfall rows represent visits to that frequency, with gaps while the receiver listens elsewhere. Display Power Saver hides charts. All channels share modulation. Gain follows the default unless a frequency has a HOP profile. Set time per frequency in Switch to HOP or Settings → Frequency Hopping (250–30000 ms). A shorter interval returns sooner but leaves less time to receive a complete packet. With 1000 ms dwell, three channels take about three seconds per cycle. Short bursts may be missed. This does not decode broadcast audio or Wi-Fi traffic. Disable Hop in Settings for fixed tuning.",
        "3   Start reception" to "All lanes share the mode on the radio card. AUTO accepts AM and FM independently on each lane. Choose AM or FM to filter all lanes. Adjust LNA (0–40 dB) and VGA (0–62 dB) before Start. Use saved gains restores your normal values. Changes here last only until you close the monitor. This monitor uses 8 MS/s and a 3.5 MHz filter. AMP starts from Settings. Switch it off for strong signals. Nearby sets LNA 24 dB, VGA 16 dB and AMP off. If weak packets disappear, increase gain in small steps before trying AMP. All lanes share the antenna and analog gain. Allow USB access if asked. The last started channel list is remembered locally. Stop after 2 minutes is optional and leaves the review open. Without it RX continues until you stop or leave the app.",
        "Gain and profiles" to "Stop RX to edit gain. Tap LNA / VGA below the main frequency to apply defaults. Settings uses the same controls and its normal save policy. In HOP pick an MHz chip to override gain for that frequency. A dot marks an override. Use default removes it. Removing a frequency from the saved list drops its profile. Dual and Triple share one physical gain. Save as default updates Settings. Starting HOP from here saves the selected gain as default.",
        "View and lists" to "View hides meters, trends, protocol labels or frequency cards without stopping reception. Show all restores the view. Use Cards or Display Power Saver for the main spectrum and waterfall. HOP Hits freezes the latest 60 packets for review. Filter by frequency, tap for signal details or refresh. Clear hits only empties this view. The next HOP run starts fresh. Clear frequencies removes frequencies and overrides and turns off HOP. Neither deletes Signals or recordings.",
        "4   Read the meters" to "Each lane shows peak short-window power in dBFS and about ten seconds of recent levels. Peak is the highest reading on that graph. Tap a lane to enlarge it and filter the event list. All brings every lane back. Each hit is a received packet. Show unknown signals, Merge duplicates and Keep screen on follow the saved Settings. Unknown means the decoder could not name the protocol. Repeats of the same signal on one channel share an entry when merging is on. KAT also groups rapid repeats within 500 ms. The channel count includes repeats. The stopped summary counts named and unknown packets over the full run, even when older rows leave Hits. Several repeats can belong to one device. The meter can move even when nothing decodes.",
        "5   Spectrum and waterfall" to "The plot shows the middle 3.5 MHz of the shared IQ stream. A, B and C mark the channel centers. Tap the plot to measure a frequency, then tap again to clear the marker. Peak hold keeps the strongest reading at each frequency. The waterfall shows recent slices with the newest on top. Drag a bottom-right corner to resize a plot. Hide spectrum for a compact view. During reception drag A, B or C sideways to preview tuning in 10 kHz steps. Fine adjust by 1 kHz. Apply restarts all channels and clears this review, but leaves Signals intact. Cancel keeps the current run.",
        "6   Stop and review" to "Stop freezes the meters and the latest 60 events for review. Choose Edit to set up another run. Hits opens a stable copy of the latest 60 packets for the selected lane or All. Tap a protocol to filter, then any hit to inspect. Refresh updates this list without stopping reception. Counts in the filter refer to this snapshot only. Tap a protocol or recent hit for its time, frequency and pulse plot. Open signal ends the run and opens KAT details. Accepted packets go directly to Signals with the existing duplicate, history and session save settings. This does not start IQ recording. Phone shows battery level and battery temperature. Closing it clears the review. Leaving the app or locking the phone stops reception. Close the monitor to resume regular RX.",
        "7   What stays saved" to "Dual and Triple share A, B and C. A successful start remembers these frequencies locally. Clear frequencies empties all three fields, including C in Dual. Tick Also clear HOP to remove the HOP frequencies and their gain profiles too. Default gain stays unchanged. Settings changes follow auto-save. Clearing a list does not delete saved signals.",
        "8   Clear hits" to "Each monitor holds the most recent 60 entries across all frequencies. Older entries drop off as new ones arrive. Repeats can merge. Tap Clear list beside Hits during RX, or Clear hits inside the review. This resets the local list for all channels, even when filtered. Dual and Triple also reset packet counts. Reception continues and the list may fill again immediately. Settings → Archive → Recent session limit (default 500) bounds the recent session only. Large captures may shorten it. Signals has a separate local library that survives restarts. Review and delete stored captures in Signals.",
        "Limits" to "Digital filters cannot undo analog overload. Lower LNA or VGA if strong signals distort. If processing falls behind, try Dual. No device can guarantee every packet."
    )
    steps.forEach { (title,body) ->
        Text(title,color=Green,fontWeight=FontWeight.Bold,modifier=Modifier.padding(top=8.dp))
        Text(body,fontSize=14.sp,lineHeight=20.sp)
    }
}

@Composable private fun ParallelPanel(openSignal:(Capture)->Unit,stageHop:((RadioSettings)->Unit)?,startHop:(()->Unit)?,draft:RadioSettings?,close:()->Unit){
    val context=LocalContext.current
    val prefs=remember {context.getSharedPreferences("parallel_rx",0)}
    val usb=remember {context.getSystemService(UsbManager::class.java)}
    val scope=rememberCoroutineScope()
    val keyboard=LocalSoftwareKeyboardController.current
    val savedDefaults=Hub.settings.collectAsState().value
    val defaults=draft ?: savedDefaults
    var lna by rememberSaveable(defaults.lna) {mutableIntStateOf(defaults.lna)}
    var vga by rememberSaveable(defaults.vga) {mutableIntStateOf(defaults.vga)}
    var amp by rememberSaveable(defaults.amp) {mutableStateOf(defaults.amp)}
    val settings=defaults.copy(lna=lna,vga=vga,amp=amp)
    val resetHits=remember {java.util.concurrent.atomic.AtomicBoolean()}
    var confirmLiveClear by remember{mutableStateOf(false)}
    var clearList by remember {mutableStateOf(false)}
    var review by remember { mutableStateOf(false) }
    var inspected by remember {mutableStateOf<ChannelEvent?>(null)}
    var battery by remember {mutableStateOf("")}
    DisposableEffect(context){
        val receiver=object:BroadcastReceiver(){
            override fun onReceive(c:Context,intent:Intent){
                val level=intent.getIntExtra("level",-1)
                val scale=intent.getIntExtra("scale",100)
                val temp=intent.getIntExtra("temperature",-999)
                battery=if(level>=0 && scale>0) "Phone  "+(100*level/scale)+"%"+(if(temp != -999)"   ·   "+temp/10.0+" °C" else "") else ""
            }
        }
        ContextCompat.registerReceiver(context,receiver,IntentFilter(Intent.ACTION_BATTERY_CHANGED),ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {context.unregisterReceiver(receiver)}
    }
    var count by rememberSaveable { mutableIntStateOf(prefs.getInt("size",2).coerceIn(2,3)) }
    val fields=remember { mutableStateListOf("433.92","433.42","434.42").apply{
        indices.forEach { i -> this[i]=prefs.getString("ch$i",this[i]) ?: this[i] }
    }}
    var timed by rememberSaveable {mutableStateOf(false)}
    var help by rememberSaveable {mutableStateOf(false)}
    var worker by remember {mutableStateOf<Job?>(null)}
    var session by remember {mutableIntStateOf(0)}
    var snapshot by remember {mutableStateOf<ParallelFrame?>(null)}
    var charts by rememberSaveable { mutableStateOf(prefs.getBoolean("charts",true)) }
    var focus by remember {mutableIntStateOf(-1)}
    var message by remember {mutableStateOf("")}
    val scroll=rememberScrollState()
    fun top(){scope.launch { scroll.scrollTo(0) }}
    val active=worker!=null
    LaunchedEffect(session,active,timed){
        if(active && timed){
            snapshotFlow{snapshot?.elapsed ?: 0L}.first{it>=120000L}
            worker?.cancel()
        }
    }
    val result=remember(fields.toList(),count){runCatching {ParallelPlan.parse(fields.take(count))}}
    val transfer=remember(fields.toList(),count){runCatching{hopTransfer(fields.take(count))}.getOrNull()}
    var view by rememberMonitorView("parallel")
    var confirmHop by remember { mutableStateOf(false) }
    val action=context.packageName+".PARALLEL_PERMISSION"
    DisposableEffect(Unit){
        val receiver=object:BroadcastReceiver(){
            override fun onReceive(c:Context,intent:Intent){
                message=if(HackRfUsb.devices(usb).any{usb.hasPermission(it)}) "USB ready. Tap Start." else "USB access denied."
            }
        }
        ContextCompat.registerReceiver(context,receiver,IntentFilter(action),ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {context.unregisterReceiver(receiver);worker?.cancel()}
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP){ worker?.cancel() }

    val owner=LocalLifecycleOwner.current
    fun start(plan:ParallelPlan){
        if(worker!=null)return
        keyboard?.hide()
        val device=HackRfUsb.devices(usb).firstOrNull()
        if(device==null){message="Connect HackRF via USB OTG and try again.";return}
        if(!usb.hasPermission(device)){
            usb.requestPermission(device,PendingIntent.getBroadcast(context,73,Intent(action).setPackage(context.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            return
        }
        focus=-1
        top()
        message=""
        session++
        snapshot=ParallelFrame(plan.channels.map{ChannelStats(it,-100,0,"",0,emptyList())},emptyList(),0,0.0,false)
        val savedFields=fields.toList()
        var first=true
        worker=scope.launch {
            try{
                ParallelRx.run(usb,device,plan,settings,resetHits){ next ->
                    if(!resetHits.get())snapshot=next
                    if(first){
                        first=false
                        prefs.edit().putInt("size",plan.channels.size).apply {
                            savedFields.forEachIndexed { i,s -> putString("ch$i",s) }
                        }.apply()
                    }
                }
            } catch(_:CancellationException) {
                message="Reception stopped"
            } catch(e:Exception) {
                message=e.message ?: "USB disconnected"
            } catch(_:UnsatisfiedLinkError) {
                message="Receiver library unavailable for this phone."
            } finally {worker=null}
        }
    }
    // On some One UI versions a fullscreen dialog extends past the activity viewport.
    val bars=WindowInsets.systemBars.asPaddingValues()
    val reserve=bars.calculateTopPadding()+bars.calculateBottomPadding()
    Dialog(onDismissRequest={if(active)worker?.cancel() else if(help){help=false;top()}else close()},
        properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=true)){
        val window=(LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(active,window,settings.keepScreen){
            if(active && settings.keepScreen)window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose {window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
        }
        Surface(color=Bg,contentColor=MaterialTheme.colorScheme.onSurface,modifier=Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().vaultBackdrop().safeDrawingPadding().imePadding().padding(bottom=reserve).padding(horizontal=14.dp),
                verticalArrangement=Arrangement.spacedBy(8.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text(if(help)"RX Guide" else if(count==2)"Dual RX" else "Triple RX",Modifier.weight(1f),
                        color=Green,fontSize=22.sp,fontWeight=FontWeight.Bold)
                    if(active) Text("●  LIVE",color=Green,fontWeight=FontWeight.Bold)
                    else MonitorActions(help,{keyboard?.hide();help=!help;top()},close)
                }
                val frame=snapshot
                if(!help) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    Text(battery,color=Dim,fontSize=12.sp)
                    Text("LNA $lna   VGA $vga   ·   AMP ${if(amp)"ON" else "off"}",color=Cyan,fontSize=12.sp)
                }
                Column(Modifier.weight(1f).verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    if(help) ParallelGuide()
                    else if(frame==null){
                        Column(Modifier.fillMaxWidth().vaultSurface().padding(14.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                            Row(verticalAlignment=Alignment.CenterVertically){
                                Text("SIMULTANEOUS",color=Cyan,letterSpacing=1.sp,fontSize=12.sp,modifier=Modifier.weight(1f))
                                TextButton({keyboard?.hide();clearList=true},Modifier.testTag("parallel-clear")){Text("Clear frequencies")}
                            }
                            Text("From Settings   ·   ${defaults.modulation}   ·   "+(if(defaults.showUnknown)"Known + unknown" else "Known only"),color=Green,fontSize=13.sp)
                            Text((if(defaults.ignoreDuplicates)"Merge duplicates" else "Separate presses")+"   ·   "+(if(defaults.keepScreen)"Screen stays on" else "System timeout"),color=Dim,fontSize=12.sp)
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                for(n in 2..3) FilterChip(selected=count==n,onClick={count=n;message=""},
                                    label={Text(if(n==2)"Dual" else "Triple")},modifier=Modifier.weight(1f))
                            }
                            Toggle("Stop after 2 minutes",timed,true){timed=it}
                            val plan=result.getOrNull()
                            val a=runCatching{parseRxMHz(fields[0])}.getOrNull()
                            repeat(count){i->
                                OutlinedTextField(fields[i],{v->
                                    if(v.matches(Regex("[0-9]{0,4}([.,][0-9]{0,6})?"))){
                                        fields[i]=v;message=""
                                    }
                                },label={Text("Channel ${'A'+i} · MHz")},singleLine=true,
                                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),
                                    modifier=Modifier.fillMaxWidth().testTag("parallel-$i"))
                                if(i==0 && a!=null){
                                    val range=nearbyRange(a)
                                    Text("Around A   ·   "+mhzText(range.first)+" – "+mhzText(range.last)+" MHz",
                                        color=Cyan,fontSize=13.sp,modifier=Modifier.testTag("parallel-range"))
                                    Text("All channels must fit a 2.8 MHz span, at least 0.4 MHz apart. The center must also be clear.",color=Dim,fontSize=12.sp)
                                }
                            }
                            TextButton({fields[0]=mhzText(defaults.frequency);message=""}){
                                Text("Use main frequency for A   ·   ${mhzText(defaults.frequency)} MHz")
                            }
                            val tone=if(plan!=null)Green else MaterialTheme.colorScheme.error
                            Column(Modifier.fillMaxWidth().background(tone.copy(alpha=.09f),RoundedCornerShape(12.dp)).padding(12.dp),
                                verticalArrangement=Arrangement.spacedBy(4.dp)){
                                Text(if(plan!=null)"✓  Compatible · simultaneous RX" else "×  Cannot receive together",
                                    color=tone,fontWeight=FontWeight.Bold)
                                Text(if(plan!=null)"Shared center   "+mhzText(plan.center)+" MHz"
                                    else result.exceptionOrNull()?.message?.takeUnless{it=="Failed requirement."} ?: "Use 1 to 6000 MHz.",
                                    fontSize=13.sp)
                            }
                        }
                        Column(Modifier.fillMaxWidth().vaultSurface().padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                            Text("8 MS/s   ·   3.5 MHz   ·   ${settings.modulation}",color=Cyan)
                            Row(verticalAlignment=Alignment.CenterVertically){
                                Text(if(lna==defaults.lna && vga==defaults.vga && amp==defaults.amp)"Saved gains" else "Custom gains",Modifier.weight(1f),fontWeight=FontWeight.Bold)
                                TextButton({lna=defaults.lna;vga=defaults.vga;amp=defaults.amp}){Text("Use saved gains")}
                            }
                            GainControls(settings.rxGain()){lna=it.lna;vga=it.vga;amp=it.amp}
                            OutlinedButton({
                                if(stageHop==null)Hub.configure(defaults.withGain(settings.rxGain()))
                                else stageHop(defaults.withGain(settings.rxGain()))
                                message=if(stageHop==null)"Default gain saved" else "Settings updated"
                            },Modifier.fillMaxWidth().testTag("save-shared-gain"),enabled=settings.rxGain()!=defaults.rxGain()){
                                Text(if(stageHop==null)"Save as default" else "Use in Settings")
                            }
                            Text("Shared gain for simultaneous RX. Keep this screen open.",color=Dim,fontSize=13.sp)
                            Text("Hits go to Signals. Clear hits only resets this monitor.",color=Dim,fontSize=13.sp)
                        }
                    }else{
                        Text(clockText(frame.elapsed)+(if(timed)" of 02:00" else "")+"   /   %.1f MB/s".format(Locale.US,frame.mbps)+
                            "   /   ${settings.modulation}   ·   "+frame.channels.sumOf{it.count}.let{if(it==1)"1 hit" else "$it hits"},color=Cyan,fontSize=13.sp)
                        if(frame.clipped)Text(if(amp)"Clipping during this run. Try AMP off." else "Clipping during this run. Reduce gain.",color=MaterialTheme.colorScheme.error)
                        if(!active){
                            Column(Modifier.fillMaxWidth().vaultSurface().padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                                Text("SESSION TOTALS",color=Cyan,fontWeight=FontWeight.Bold,letterSpacing=1.sp,fontSize=12.sp)
                                frame.channels.forEachIndexed{i,c->
                                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                                        Text("${'A'+i}   "+mhzText(c.hz),color=Green,fontSize=13.sp)
                                        Text("AM ${c.modes.am}   ·   FM ${c.modes.fm}",fontSize=13.sp,color=Cyan)
                                    }
                                    Text("${c.known} known   ·   ${c.count-c.known} unknown",fontSize=12.sp,color=Dim)
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            for(i in -1 until count)FilterChip(focus==i,{focus=i;top()},
                                {Column(Modifier.fillMaxWidth().padding(vertical=5.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                    Text(if(i<0)"All" else "${'A'+i}",fontWeight=FontWeight.Bold,color=if(focus==i)Green else Cyan)
                                    Text(if(i<0)"dBFS" else if(frame.channels[i].trace.isEmpty())"—" else frame.channels[i].db.toString(),
                                        fontSize=12.sp,color=Dim)
                                }},modifier=Modifier.weight(1f).testTag("focus-$i"))
                        }
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Icon(Icons.Outlined.GraphicEq,null,tint=Cyan)
                            Text("  SPECTRUM",Modifier.weight(1f),fontSize=13.sp,fontWeight=FontWeight.Bold,letterSpacing=1.sp)
                            ViewMenu(view,frame.channels.map{it.hz}){view=it;focus=-1}
                            TextButton({charts=!charts;prefs.edit().putBoolean("charts",charts).apply()}){
                                Text(if(charts)"Hide spectrum" else "Show spectrum")
                            }
                        }
                        key(session){
                            BandPlot(frame,result.getOrThrow().center,charts,focus,active){ newPlan ->
                                scope.launch {
                                    worker?.cancelAndJoin()
                                    if(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)){
                                        newPlan.channels.forEachIndexed{i,hz->fields[i]=mhzText(hz)}
                                        start(newPlan)
                                    }
                                }
                            }
                        }
                        frame.channels.forEachIndexed{i,s->
                            if(focus==i || (focus<0 && (s.hz !in view.hidden || frame.channels.all{it.hz in view.hidden})))Lane(view,i,s,frame.elapsed,focus==i,frame.events.firstOrNull{it.index==i},{inspected=it}){focus=if(focus==i)-1 else i;top()}
                        }
                        Text("RECENT HITS   /   ${frame.events.size} OF 60",color=Cyan,fontSize=12.sp,letterSpacing=1.sp)
                        val visible=frame.events.filter{focus<0||it.index==focus}
                        if(visible.isEmpty())Text("No packets yet",color=Dim)
                        visible.forEach{event->
                            Row(Modifier.fillMaxWidth().vaultSurface().clickable{inspected=event}.padding(12.dp),
                                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                                Text("${'A'+event.index}",color=Green,fontWeight=FontWeight.Bold)
                                Column(Modifier.weight(1f)){
                                    Text(event.capture.rxLabel+" · "+event.capture.protocol+"  ×"+event.capture.repeats,fontWeight=FontWeight.Bold)
                                    Text(mhzText(event.capture.heardFrequency)+" MHz",color=Dim,fontSize=12.sp)
                                }
                                Text(clockText(event.elapsed)+"  ›",color=Cyan)
                            }
                        }
                    }
                }
                val useHop=frame==null && transfer!=null && result.isFailure
                if(!help && useHop){
                    OutlinedButton({keyboard?.hide();confirmHop=true},Modifier.fillMaxWidth().testTag("to-hop")){
                        Text("Switch to HOP",fontWeight=FontWeight.Bold,color=Green)
                    }
                    Text("One frequency at a time. Short signals can be missed.",color=Dim,fontSize=12.sp)
                }
                if(message.isNotEmpty()&&!help)Text(message,color=Cyan,fontSize=13.sp,maxLines=3)
                if(!help && !useHop){
                    Row(Modifier.fillMaxWidth().padding(bottom=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        if(frame!=null)OutlinedButton({review=true},Modifier.heightIn(min=50.dp).testTag("review-hits"),contentPadding=PaddingValues(horizontal=12.dp)){
                            Text("Hits  ${frame.events.size}",color=Green,fontWeight=FontWeight.Bold)
                        }
                        if(active && frame!=null)OutlinedButton({confirmLiveClear=true},
                            Modifier.heightIn(min=50.dp).testTag("live-clear"),
                            contentPadding=PaddingValues(horizontal=10.dp)){
                            Text("Clear list",color=Cyan,fontSize=13.sp)
                        }
                        if(!active && frame!=null)OutlinedButton({snapshot=null;message="";top()},Modifier.weight(1f)){Text("Edit")}
                        Button({if(active)worker?.cancel() else result.getOrNull()?.let(::start)},Modifier.weight(1f).heightIn(min=50.dp),
                            contentPadding=PaddingValues(horizontal=8.dp,vertical=10.dp),
                            enabled=active||result.isSuccess,shape=RoundedCornerShape(LocalLook.current.skin?.radius?.dp ?: 14.dp),colors=ButtonDefaults.buttonColors(containerColor=Green,contentColor=Bg)){
                            if(active || frame==null){
                                Icon(if(active)Icons.Outlined.Stop else Icons.Outlined.PlayArrow,null,Modifier.size(20.dp))
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(if(active)"Stop" else if(frame!=null)"Restart" else if(count==2)"Start Dual RX" else "Start Triple RX",
                                fontWeight=FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
    if(confirmHop && transfer!=null){
        var interval by remember(transfer){mutableStateOf(settings.hopDwellMs.toString())}
        val ms=interval.toIntOrNull() ?: 0
        val validInterval=ms in 250..30000
        var proposed by remember(transfer){mutableStateOf(settings.withHopList(transfer).copy(hopping=true))}
        AlertDialog(onDismissRequest={confirmHop=false},containerColor=Panel.copy(alpha=1f),
            title={Text("Switch to HOP?",color=Green)},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text(transfer.replace(",","  →  ")+" MHz",color=Cyan,fontWeight=FontWeight.Bold)
                Text("Replace the HOP list and enable sequential reception. Only one channel is active at a time. Short signals can be missed.")
                OutlinedTextField(interval,{if(it.length<=5 && it.all{c->c in '0'..'9'})interval=it},
                    label={Text("Time per frequency (ms)")},singleLine=true,isError=!validInterval,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),
                    modifier=Modifier.fillMaxWidth().testTag("hop-interval"),
                    supportingText={Text(if(validInterval)"Full cycle ≈ ${ms*proposed.frequencies().size} ms" else "Enter 250–30000 ms")})
                GainBar(proposed,proposed.frequencies(),tag="hop-gain-open"){proposed=it}
                Text(if(stageHop==null)"Saves ${proposed.rxGain().label()} as default. Matching HOP profiles take priority. Starts immediately."
                    else "This updates the Settings form. Save settings if auto-save is off, then tap Start HOP on HackRF.")
            }},
            confirmButton={TextButton({
                confirmHop=false
                try{
                    if(stageHop!=null)stageHop(proposed.copy(hopDwellMs=ms))
                    else {
                        val saved=Hub.settings.value
                        check(!Hub.status.value.transmitting && !PocketBle.active.value){"Stop the radio first"}
                        Hub.configure(saved.withHopList(transfer).withGain(proposed.rxGain()).copy(hopping=true,hopDwellMs=ms,hopGains=proposed.hopGains))
                    }
                    close()
                    if(stageHop==null)startHop?.invoke()
                } catch(e:Exception){message=e.message ?: "Could not set HOP"}
            },Modifier.testTag("confirm-hop"),enabled=validInterval){Text(if(startHop!=null)"Start HOP" else "Use frequencies")}},
            dismissButton={TextButton({confirmHop=false},Modifier.testTag("cancel-hop")){Text("Cancel")}})
    }
    if(clearList){
        var both by remember{mutableStateOf(false)}
        AlertDialog(onDismissRequest={clearList=false},containerColor=Panel.copy(alpha=1f),
            title={Text("Clear Dual / Triple list?",color=Green)},
            text={Column(Modifier.verticalScroll(rememberScrollState())){
                Text("Removes all three saved frequency fields. Signals and Archive are kept.")
                if(defaults.hopFrequencies.isNotBlank()){
                    Toggle("Also clear HOP list and gains",both,true){both=it}
                    if(both && stageHop!=null)Text("Save Settings to apply the HOP change if auto-save is off.",color=Dim)
                }
            }},
            confirmButton={TextButton({
                if(both){
                    val empty=defaults.withHopList("")
                    if(stageHop!=null)stageHop(empty) else Hub.configure(empty)
                }
                val editor=prefs.edit()
                fields.indices.forEach{i->fields[i]="";editor.putString("ch$i","")}
                editor.apply()
                message="";clearList=false
            },Modifier.testTag("confirm-parallel-clear")){Text("Clear list")}},
            dismissButton={TextButton({clearList=false}){Text("Cancel")}})
    }
    fun clearMonitor(){
        resetHits.set(active)
        snapshot=snapshot?.let{current->
            current.copy(events=emptyList(),channels=current.channels.map{
                it.copy(count=0,known=0,protocol="",lastMs=0)
            })
        }
        review=false
    }
    if(review) snapshot?.let{HitList(it,focus,{review=false},{event->inspected=event},::clearMonitor)}
    if(confirmLiveClear) ClearLiveDialog({confirmLiveClear=false}){confirmLiveClear=false;clearMonitor()}
    inspected?.let { event ->
        HitPreview(event,active,{inspected=null}){
            scope.launch {
                worker?.cancelAndJoin()
                try {
                    val hit=event.capture
                    val stored=Hub.captures.value.firstOrNull{it.id==hit.id}
                        ?: Hub.captures.value.lastOrNull{it.frequency==hit.frequency && it.source==hit.source &&
                            it.modulation==hit.modulation && it.rxMode==hit.rxMode && it.identity==hit.identity}
                        ?: hit
                    inspected=null
                    close()
                    openSignal(stored)
                } catch(e:Exception){ inspected=null;message=e.message ?: "Could not open signal" }
            }
        }
    }
}

@Composable internal fun GainControl(name:String,value:Int,limit:Int,step:Int,change:(Int)->Unit){
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Text("$name  $value dB",Modifier.weight(1f),color=Green,fontWeight=FontWeight.Bold)
        OutlinedButton({change(value-step)},enabled=value>0,modifier=Modifier.testTag("$name-down")){Text("−")}
        OutlinedButton({change(value+step)},enabled=value<limit,modifier=Modifier.testTag("$name-up")){Text("+")}
    }
}

@Composable internal fun HitPreview(event:ChannelEvent,active:Boolean,dismiss:()->Unit,save:()->Unit){
    val c=event.capture
    AlertDialog(onDismissRequest=dismiss,containerColor=Panel.copy(alpha=1f),
        title={Text("${'A'+event.index}  ·  ${c.protocol}",color=Green)},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("${captureChannel(c)}  ·  ${c.rxLabel}",color=Cyan)
            Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(c.time)),color=Dim)
            if(c.serial.isNotBlank())Text("Serial  ${c.serial}")
            if(c.button.isNotBlank())Text("Button  ${c.button}")
            if(c.counter.isNotBlank())Text("Counter  ${c.counter}")
            if(c.recognition.isNotBlank()) Text(c.recognition,color=Dim,fontSize=12.sp)
            Text("${c.pulses.size} pulses  ·  ×${c.repeats}")
            if(c.pulses.isNotEmpty())PulsePlot(c,Modifier.fillMaxWidth().height(100.dp))
            Text(if(active)"Open stops RX and shows signal details. Hits already go to Signals." else "Open closes this review. Hits already go to Signals.",color=Dim)
        }},
        confirmButton={TextButton(save){Text("Open signal")}},
        dismissButton={TextButton(dismiss){Text("Back")}})
}

@Composable private fun BandPlot(frame:ParallelFrame,center:Long,visible:Boolean,focus:Int,active:Boolean,applyPlan:(ParallelPlan)->Unit){
    val prefs=LocalContext.current.getSharedPreferences("parallel_rx",0)
    var height by remember {mutableIntStateOf(prefs.getInt("band",118))}
    var water by remember {mutableIntStateOf(prefs.getInt("water",52))}
    var waterfall by remember {mutableStateOf(prefs.getBoolean("fall",true))}
    var hold by remember {mutableStateOf(false)}
    var marker by remember {mutableIntStateOf(-1)}
    var peaks by remember {mutableStateOf(emptyList<Float>())}
    var rows by remember {mutableStateOf(emptyList<List<Float>>())}
    var moving by remember(active,visible){mutableIntStateOf(-1)}
    var candidate by remember {mutableLongStateOf(0L)}
    val freqs=frame.channels.map{it.hz}
    val bins=frame.spectrum
    LaunchedEffect(frame.elapsed,hold){
        if(bins.isNotEmpty()){
            if(rows.firstOrNull()!==bins)rows=(listOf(bins)+rows).take(32)
            peaks=if(!hold || peaks.size!=bins.size)bins else bins.mapIndexed{i,v->maxOf(v,peaks[i])}
        }
    }
    if(!visible)return
    val palette=LocalLook.current.palette
    val ink=Green
    val cursor=Cyan
    val grid=Dim.copy(alpha=.19f)
    val background=Bg
    val data=if(hold && peaks.size==bins.size)peaks else bins
    Column(Modifier.fillMaxWidth().vaultSurface().padding(10.dp)){
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(hold,{hold=!hold},{Text("Peak hold")},Modifier.weight(1f).testTag("band-hold"))
            FilterChip(waterfall,{waterfall=!waterfall;prefs.edit().putBoolean("fall",waterfall).apply()},
                {Text("Waterfall")},Modifier.weight(1f).testTag("band-fall"))
        }
        ResizePlot("RX spectrum",height,80,320,{height=it;prefs.edit().putInt("band",it).apply()}){ m ->
            Canvas(m.testTag("rx-band").background(background,RoundedCornerShape(8.dp))
                .pointerInput(active,center,freqs){
                    if(active){
                        var dx=0f
                        detectHorizontalDragGestures(
                            onDragStart={p->
                                dx=0f
                                val nearest=freqs.indices.minByOrNull{abs(p.x-size.width*(.5f+(freqs[it]-center)/3500000f))}!!
                                moving=if(abs(p.x-size.width*(.5f+(freqs[nearest]-center)/3500000f))<=30.dp.toPx())nearest else -1
                                if(moving>=0)candidate=freqs[moving]
                            },onDragCancel={moving=-1}
                        ){change,delta->
                            if(moving>=0){
                                change.consume()
                                dx+=delta
                                candidate=(freqs[moving]+(dx/size.width*350).roundToLong()*10000)
                                    .coerceIn(center-1750000,center+1750000)
                            }
                        }
                    }
                }.pointerInput(data.size){
                detectTapGestures{ pt->if(data.isNotEmpty())marker=if(marker>=0)-1 else (pt.x*data.size/size.width).toInt().coerceIn(data.indices)}
            }){
                val w=size.width
                val h=size.height
                for(i in 1..7)drawLine(grid,Offset(w*i/8,0f),Offset(w*i/8,h))
                for(i in 1..4)drawLine(grid,Offset(0f,h*i/5),Offset(w,h*i/5))
                frame.channels.forEachIndexed{i,c->
                    val x=w*(.5f+(c.hz-center)/3500000f)
                    val color=if(i==0)ink else cursor
                    drawRect(color.copy(alpha=if(focus==i).22f else .08f),Offset(x-w/35,0f),androidx.compose.ui.geometry.Size(w/17.5f,h))
                    drawLine(color.copy(alpha=.6f),Offset(x,18.dp.toPx()),Offset(x,h),1.dp.toPx())
                    drawContext.canvas.nativeCanvas.drawText(("${'A'+i}"),x,14.dp.toPx(),android.graphics.Paint(1).apply{
                        textAlign=android.graphics.Paint.Align.CENTER
                        textSize=12.dp.toPx()
                        this.color=color.toArgb()
                        isFakeBoldText=true
                    })
                }
                if(moving>=0){
                    val x=w*(.5f+(candidate-center)/3500000f)
                    drawLine(ink,Offset(x,0f),Offset(x,h),2.dp.toPx())
                }
                if(data.isNotEmpty()){
                    val path=Path()
                    data.forEachIndexed{i,v->
                        val x=w*(i+.5f)/data.size
                        val y=h*(1-(v+100)/106)
                        if(i==0)path.moveTo(x,y) else path.lineTo(x,y)
                    }
                    drawPath(path,ink,style=androidx.compose.ui.graphics.drawscope.Stroke(1.6.dp.toPx()))
                    path.lineTo(w,h);path.lineTo(0f,h);path.close()
                    drawPath(path,Brush.verticalGradient(listOf(ink.copy(alpha=.34f),ink.copy(alpha=.02f))))
                    if(marker in data.indices){
                        val x=w*(marker+.5f)/data.size
                        drawLine(cursor,Offset(x,0f),Offset(x,h),2.dp.toPx())
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical=4.dp),horizontalArrangement=Arrangement.SpaceBetween){
            listOf(center-1750000,center,center+1750000).forEach{
                Text("%.3f".format(Locale.US,it/1e6),color=Dim,fontSize=11.sp)
            }
        }
        if(moving>=0){
            val proposal=runCatching{ParallelPlan.parse(freqs.mapIndexed{i,hz->mhzText(if(i==moving)candidate else hz)})}
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("${'A'+moving}  ${mhzText(candidate)} MHz",Modifier.weight(1f),color=ink,fontWeight=FontWeight.Bold)
                TextButton({candidate-=1000},enabled=candidate>center-1750000){Text("−1 kHz")}
                TextButton({candidate+=1000},enabled=candidate<center+1750000){Text("+1 kHz")}
            }
            Text(if(proposal.isSuccess)"Apply restarts RX and clears this session." else "Check the band limits and 400 kHz spacing.",color=Dim,fontSize=12.sp)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton({moving=-1},Modifier.weight(1f)){Text("Cancel")}
                Button({moving=-1;applyPlan(proposal.getOrThrow())},Modifier.weight(1f).testTag("apply-band"),enabled=proposal.isSuccess && candidate!=freqs[moving]){Text("Apply")}
            }
        }else if(active)Text(if(freqs.size==3)"Drag A, B or C to tune" else "Drag A or B to tune",color=Dim,fontSize=12.sp)
        if(marker in data.indices)Text("%.4f MHz   %.1f dBFS".format(Locale.US,center/1e6+((marker+.5)/data.size-.5)*3.5,data[marker]),color=cursor)
        if(waterfall)ResizePlot("RX waterfall",water,32,200,{water=it;prefs.edit().putInt("water",it).apply()}){ m ->
            Canvas(m.background(background)){
                rows.forEachIndexed{r,row->row.forEachIndexed{i,v->
                    val w=size.width/row.size
                    val h=size.height/32
                    drawRect(waterColor(palette,((v+85)/75).coerceIn(0f,1f)),Offset(i*w,r*h),androidx.compose.ui.geometry.Size(w+1,h+1))
                }}
            }
        }
    }
}

@Composable internal fun HitList(frame:ParallelFrame,focus:Int,dismiss:()->Unit,inspect:(ChannelEvent)->Unit,clear:()->Unit){
    var confirm by remember{mutableStateOf(false)}
    var frozen by remember {mutableStateOf(frame)}
    var selected by remember {mutableStateOf<String?>(null)}
    val hits=remember(frozen,focus){frozen.events.filter{focus<0 || it.index==focus}}
    val counts=remember(hits){hits.groupingBy{it.capture.protocol}.eachCount()}
    val extra=frame.channels.sumOf{it.count}-frozen.channels.sumOf{it.count}
    AlertDialog(onDismissRequest=dismiss,containerColor=Panel.copy(alpha=1f),
        title={Text(if(focus<0)"All channels" else "Channel ${'A'+focus}",color=Green)},
        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("SNAPSHOT   /   "+clockText(frozen.elapsed)+"   ·   ${hits.size} of 60",color=Cyan,fontSize=12.sp)
            TextButton({confirm=true},Modifier.testTag("clear-parallel-hits"),enabled=frame.events.isNotEmpty()){Text("Clear hits")}
            if(hits.isEmpty()) Text("No packets in this view.",color=Dim)
            else {
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    FilterChip(selected==null,{selected=null},{Text("All")})
                    counts.forEach{(name,n)->FilterChip(selected==name,{selected=if(selected==name)null else name},{Text("$name  ·  $n")})}
                }
                Column(Modifier.heightIn(max=310.dp).verticalScroll(rememberScrollState())){
                    hits.filter{selected==null || it.capture.protocol==selected}.forEach{e->
                        Row(Modifier.fillMaxWidth().clickable{inspect(e)}.padding(vertical=10.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            Text("${'A'+e.index}",color=Green,fontWeight=FontWeight.Bold)
                            Column(Modifier.weight(1f)){
                                Text(e.capture.protocol+(if(e.capture.repeats>1)"  ×${e.capture.repeats}" else ""),fontWeight=FontWeight.Bold)
                                Text(e.capture.rxLabel+"  ·  "+mhzText(e.capture.heardFrequency)+" MHz",color=Dim,fontSize=12.sp)
                            }
                            Text(clockText(e.elapsed)+" ›",color=Cyan,fontSize=12.sp)
                        }
                        HorizontalDivider(color=Dim.copy(alpha=.2f))
                    }
                }
            }
        }},
        confirmButton={TextButton({frozen=frame;selected=null},enabled=extra>0){Text(if(extra>0)"Refresh (+$extra)" else "Up to date")}},
        dismissButton={TextButton(dismiss){Text("Back")}})
    if(confirm)AlertDialog(onDismissRequest={confirm=false},containerColor=Panel.copy(alpha=1f),
        title={Text("Clear hits on all channels?")},
        text={Text("Reset the monitor list and counts. Signals, Archive and frequency settings stay unchanged.")},
        confirmButton={TextButton({confirm=false;clear()}){Text("Clear")}},
        dismissButton={TextButton({confirm=false}){Text("Cancel")}})
}
