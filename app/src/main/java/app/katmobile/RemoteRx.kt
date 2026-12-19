package app.katmobile

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.eclipse.paho.client.mqttv3.*
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.UUID
import java.text.DateFormat
import java.util.Date
import java.io.File
import org.json.JSONObject

private const val feed="kat/home/rx/princeton"
private const val sync="kat/home/rx/sync"

private fun phoneRoute(context:android.content.Context):String {
    val manager=context.getSystemService(android.net.ConnectivityManager::class.java)
    val caps=manager.getNetworkCapabilities(manager.activeNetwork) ?: return "No active network"
    return when {
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        else -> "Other network"
    }
}

@Composable
internal fun RemoteRxScreen(requested:Boolean?,onListening:(Boolean)->Unit,onSetup:(Boolean)->Unit) {
    val context=LocalContext.current
    val config=remember { File(context.noBackupFilesDir,"remote-rx.json") }
    val saved=remember { runCatching { JSONObject(config.readText()) }.getOrNull() }
    var host by remember { mutableStateOf(saved?.optString("host").orEmpty()) }
    var port by remember { mutableStateOf(saved?.optInt("port",8883)?.toString() ?: "8883") }
    var user by remember { mutableStateOf(saved?.optString("user").orEmpty()) }
    var pass by remember { mutableStateOf(saved?.optString("password").orEmpty()) }
    val listening=requested ?: (saved!=null)
    SideEffect { if(requested==null) onListening(listening) }
    var connected by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Disconnected") }
    var seen by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(0L) }
    var ledger by remember { mutableStateOf("") }
    var total by remember { mutableLongStateOf(0L) }
    var synced by remember { mutableLongStateOf(0L) }
    var battery by remember { mutableStateOf<Int?>(null) }
    var hz by remember { mutableLongStateOf(433920000) }
    var proof by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    val site="${host.lowercase()}:$port/$user"
    var checkStart by remember(site) { mutableLongStateOf(0) }
    var checkLedger by remember(site) { mutableStateOf("") }
    var checkBaseline by remember(site) { mutableLongStateOf(-1) }
    var checkMessage by remember(site) { mutableStateOf("") }
    var away by remember(site) { mutableStateOf<AwayReview?>(null) }
    var events by remember(site) { mutableStateOf(emptyList<RemotePress>()) }
    var newest by remember { mutableStateOf(true) }
    var limit by remember(site) { mutableIntStateOf(100) }
    var selected by remember(site) { mutableStateOf<RemotePress?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    var serverClient by remember { mutableStateOf<MqttClient?>(null) }
    var detailStatus by remember { mutableStateOf("") }
    var waiting by remember { mutableLongStateOf(0) }
    var ssid by remember { mutableStateOf("") }
    val scope=rememberCoroutineScope()
    val samples=remember { mutableStateListOf<Int?>() }
    val journal=remember { RemoteJournal(context.applicationContext) }
    DisposableEffect(journal) { onDispose { journal.close() } }
    LaunchedEffect(site,revision,newest,limit) { events=withContext(Dispatchers.IO){journal.recent(site,newest,limit)} }
    LaunchedEffect(site,revision,total) { away=withContext(Dispatchers.IO){journal.review(site)} }
    LaunchedEffect(checkStart) {
        if(checkStart!=0L) {
            delay(45000)
            checkStart=0
            checkMessage="Check timed out. No new SD event was verified. Try again."
        }
    }
    LaunchedEffect(Unit) { while(isActive) { now=SystemClock.elapsedRealtime(); delay(1000) } }
    LaunchedEffect(waiting) {
        if(waiting!=0L) {delay(12000); detailStatus="No reply from the Flipper · showing phone copy"; waiting=0}
    }
    fun fetch(e:RemotePress) {
        val client=serverClient
        waiting=0; detailStatus="Saved on this phone"
        if(!connected || client==null || ledger!=e.ledger || seen==0L || SystemClock.elapsedRealtime()-seen>12000) return
        detailStatus="Reading record from Flipper SD…";waiting=SystemClock.elapsedRealtime()
        scope.launch {
            try { withContext(Dispatchers.IO) {client.publish(sync,"D|${e.ledger}|${e.seq}".toByteArray(),1,false)} }
            catch(error:MqttException) {waiting=0;detailStatus="Flipper unreachable · showing phone copy"}
        }
    }
    LaunchedEffect(listening) {
        serverClient=null; ssid=""; connected=false; seen=0; ledger=""; total=0; synced=0; proof=""; samples.clear()
        if(!listening) { status="Disconnected"; return@LaunchedEffect }
        val inbox=Channel<String>(256)
        val client=MqttClient("ssl://$host:$port","kat-"+UUID.randomUUID().toString().take(16),MemoryPersistence())
        client.setCallback(object:MqttCallback {
            override fun connectionLost(cause:Throwable?) {}
            override fun deliveryComplete(token:IMqttDeliveryToken?) {}
            override fun messageArrived(topic:String,msg:MqttMessage) {
                if(topic==feed && !msg.isRetained && msg.payload.size<=192) inbox.trySend(String(msg.payload,Charsets.UTF_8))
            }
        })
        val options=MqttConnectOptions().apply { userName=user; password=pass.toCharArray(); connectionTimeout=8; keepAliveInterval=20; isHttpsHostnameVerificationEnabled=true }
        try {
            while(isActive) {
                status="Testing server…"
                try {
                    withContext(Dispatchers.IO){client.connect(options); client.subscribe(feed,1)}
                    connected=true; serverClient=client; status="Server connected"
                    config.writeText(JSONObject().put("host",host).put("port",port.toInt()).put("user",user).put("password",pass).toString())
                    var nextRequest=0L
                    var entryLedger=""
                    var entryCount=0L
                    while(client.isConnected && isActive) {
                        val line=withTimeoutOrNull(1000){inbox.receive()} ?: continue
                        val p=line.split('|')
                        when(p.firstOrNull()) {
                            "S" -> {
                                if(p.size !in 5..6 || !p[1].matches(Regex("[0-9a-f]{8}")) || !p[4].matches(Regex("([0-9a-f]{2}){0,12}"))) continue
                                val count=p[2].toLongOrNull()?.takeIf { it in 0..0xffffffffL } ?: continue
                                hz=p[3].toLongOrNull() ?: continue
                                val stamp=SystemClock.elapsedRealtime()
                                val changed=entryLedger!=p[1] || (seen>0 && stamp-seen>12000)
                                if(changed) {
                                    entryLedger=p[1]; entryCount=count
                                    nextRequest=0
                                }
                                if(checkStart!=0L) {
                                    if(checkLedger!=p[1] || stamp-seen>12000) {
                                        checkStart=0; checkMessage="Receiver changed or went offline. Run the check again."
                                    } else if(checkBaseline<0) {
                                        checkBaseline=count
                                        checkMessage="Bluetooth disconnected · Press your LED remote once now."
                                    }
                                }
                                if(changed || count!=total) {
                                    withContext(Dispatchers.IO){journal.observeTotal(site,p[1],count)}
                                    revision++
                                }
                                if(seen>0 && stamp-seen>6000) samples.add(null)
                                battery=p.getOrNull(5)?.toIntOrNull()?.takeIf { it in 0..100 }; seen=stamp; ledger=p[1]; total=count
                                samples.addAll(p[4].chunked(2).map { it.toInt(16)-128 })
                                while(samples.size>120) samples.removeAt(0)
                                synced=withContext(Dispatchers.IO){journal.cursor(site,ledger)}
                                if(synced<total && stamp>=nextRequest) {
                                    val request="G|$ledger|${synced+1}"
                                    withContext(Dispatchers.IO){client.publish(sync,request.toByteArray(),1,false)}
                                    nextRequest=stamp+2500
                                }
                            }
                            "N" -> if(p.size==3 && p[1]==ledger && p[2].matches(Regex("([0-9a-f]{2}){1,32}"))) {
                                ssid=String(p[2].chunked(2).map {it.toInt(16).toByte()}.toByteArray(),Charsets.UTF_8)
                            }
                            "D" -> {
                                val item=selected
                                if(item!=null && p.size in 5..6 && p[1]==item.ledger && p[2].toLongOrNull()==item.seq &&
                                    p[3].toLongOrNull()==item.seconds && p[4].toLongOrNull()==item.hz) {
                                    if(p.size==6) {
                                        val updated=withContext(Dispatchers.IO){journal.ingest(site,"E"+line.drop(1))}
                                        if(updated) revision++
                                        if(p[5].matches(Regex("([0-7][0-9a-f]|80|ff){24}"))) selected=item.copy(trace=p[5])
                                    }
                                    detailStatus="Verified on Flipper SD via internet"; waiting=0
                                }
                            }
                            "W" -> {
                                if(withContext(Dispatchers.IO){journal.ingest(site,line)}) revision++
                                val item=selected
                                if(item!=null && p.size==4 && item.ledger==p[1] && item.seq.toString()==p[2] &&
                                    decodeLedWave(p[3]).isNotEmpty()) selected=item.copy(wave=p[3])
                            }
                            "V" -> if(p.size==3) proof=p[1]
                            "E" -> {
                                val seq=p.getOrNull(2)?.toLongOrNull() ?: continue
                                val id=p.getOrNull(1) ?: continue
                                val delivery=when {
                                    entryLedger!=id -> "unknown"
                                    seq<=entryCount -> "history"
                                    SystemClock.elapsedRealtime()-seen>12000 -> "unknown"
                                    else -> "session"
                                }
                                if(withContext(Dispatchers.IO){journal.ingest(site,line,delivery)}) {
                                    revision++
                                    if(id==ledger) synced=withContext(Dispatchers.IO){journal.cursor(site,ledger)}
                                    // Remote constructs E only after re-reading this sequence from presses.bin.
                                    if(checkStart!=0L && checkBaseline>=0 && id==checkLedger && seq>checkBaseline && delivery=="session") {
                                        val route=phoneRoute(context)
                                        journal.markDeparture(site,id,seq)
                                        checkStart=0
                                        checkMessage="Verified · Event #$seq read from Flipper SD via MQTT · Phone: $route"
                                        revision++
                                    }
                                }
                            }
                        }
                    }
                } catch(e:MqttException) { status="Connection failed · MQTT ${e.reasonCode} · retrying" }
                if(checkStart!=0L) {checkStart=0;checkMessage="Server disconnected. Run the check again."}
                connected=false
                withContext(Dispatchers.IO){if(client.isConnected) runCatching { client.disconnectForcibly() }}
                delay(3000)
            }
        } finally {
            if(checkStart!=0L) {checkStart=0;checkMessage="Server disconnected. Run the check again."}
            connected=false;inbox.close()
            withContext(NonCancellable+Dispatchers.IO){runCatching {client.disconnectForcibly(0,500)};runCatching {client.close()}}
        }
    }
    if(confirmRemove) AlertDialog(onDismissRequest={confirmRemove=false},title={Text(if(selected==null) "Clear the signal list?" else "Remove this signal?")},
        text={Text("Hide from this phone. You can restore removed signals later.")},
        confirmButton={TextButton(onClick={journal.remove(site,selected);selected=null;confirmRemove=false;revision++}){Text("Remove")}},
        dismissButton={TextButton(onClick={confirmRemove=false}){Text("Cancel")}})
    else selected?.let { e ->
        AlertDialog(onDismissRequest={selected=null;waiting=0},title={Text("Princeton · #${e.seq}")},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(DateFormat.getDateTimeInstance().format(Date(e.seconds*1000)))
                Text("Internal CC1101 · AM/OOK")
                Text("Tuned frequency · ${frequency(e.hz)}")
                SavedReceptionTrace(e.trace)
                val pulses=remember(e.wave){decodeLedWave(e.wave)}
                Text("Pulse waveform",style=MaterialTheme.typography.titleMedium)
                if(pulses.isEmpty()) Text("No measured pulse timings available for this record.")
                else {
                    val capture=remember(pulses){Capture(pulses=pulses)}
                    Text("One frame · ${pulses.size} intervals · ${capture.durationUs} µs including final gap")
                    PulsePlot(capture,Modifier.fillMaxWidth().height(78.dp))
                    var expanded by remember(e.ledger,e.seq){mutableStateOf(false)}
                    TextButton(onClick={expanded=!expanded}) {Text(if(expanded) "Hide timings" else "Show all HIGH / LOW timings")}
                    if(expanded) pulses.chunked(2).forEachIndexed { i,pair ->
                        Text("${2*i+1}. HIGH ${pair[0].duration_us} µs    ${2*i+2}. LOW ${pair[1].duration_us} µs",
                            style=MaterialTheme.typography.bodySmall)
                    }
                }
                Text(detailStatus,style=MaterialTheme.typography.labelLarge)
                TextButton(onClick={fetch(e)},enabled=connected && waiting==0L && ledger==e.ledger){Text("Read from Flipper SD")}
            }
        },confirmButton={TextButton(onClick={selected=null;waiting=0}){Text("Done")}},
          dismissButton={TextButton(onClick={confirmRemove=true}){Text("Remove")}})
    }
    LazyColumn(verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=20.dp)) {
        item {
            Text("Long Range Remote RX",style=MaterialTheme.typography.headlineSmall)
            Text("INTERNAL RADIO   /   WI-FI UPLINK",style=MaterialTheme.typography.labelSmall)
            Text(status,modifier=Modifier.padding(vertical=6.dp))
            if(!listening) {
                OutlinedTextField(host,{host=it.trim()},label={Text("Server hostname")},singleLine=true)
                OutlinedTextField(port,{port=it},label={Text("TLS port")},singleLine=true)
                OutlinedTextField(user,{user=it},label={Text("Phone username")},singleLine=true)
                SecretField(pass,{pass=it},"Phone password")
            }
            TextButton(onClick={ onListening(!listening) },enabled=listening || (host.matches(Regex("[a-zA-Z0-9.-]{1,253}")) && port.toIntOrNull() in 1..65535 && user.isNotBlank() && pass.isNotEmpty())) {
                Text(if(listening) "Disconnect server" else "Test server")
            }
            RemoteSetup({
                checkLedger=ledger
                checkBaseline=-1
                checkStart=SystemClock.elapsedRealtime()
                checkMessage="Bluetooth disconnected · Waiting for a fresh receiver status…"
            },checkStart!=0L,connected && seen>0 && now-seen<=12000,onSetup,connected,host,port,proof,if(connected && seen>0 && now-seen<=12000) ssid else "",{journal.cursor(site,it)},{id,name->if(id==ledger || ledger.isEmpty()) ssid=name},{line->if(journal.ingest(site,line,"history")) revision++})
            if(checkMessage.isNotEmpty()) Text(checkMessage,style=MaterialTheme.typography.titleSmall)
            if(checkStart!=0L) TextButton(onClick={checkStart=0;checkMessage="Check canceled."}) {Text("Cancel check")}
        }
        item {
            val age=(now-seen).coerceAtLeast(0)/1000
            Text(when {seen==0L->"Waiting for Flipper"; !connected || age>12->"Flipper last seen ${age}s ago";else->"Flipper online · ${age}s ago"},style=MaterialTheme.typography.titleMedium)
            if(ssid.isNotBlank()) Text(if(connected && age<=12) "Connected to $ssid" else "Last Wi-Fi · $ssid",style=MaterialTheme.typography.bodyMedium)
            Text("INT · AM · ${frequency(hz)}"+(battery?.let { " · Battery $it%" } ?: ""),style=MaterialTheme.typography.labelLarge)
            val ink=MaterialTheme.colorScheme.primary
            val dim=MaterialTheme.colorScheme.outline
            Canvas(Modifier.fillMaxWidth().height(90.dp).padding(vertical=6.dp)) {
                for(i in 0..2) drawLine(dim.copy(alpha=.3f),Offset(0f,size.height*i/2),Offset(size.width,size.height*i/2))
                fun y(v:Int)=size.height*(1-(v.coerceIn(-120,-20)+120)/100f)
                for(i in 1 until samples.size) {
                    val a=samples[i-1] ?: continue;val b=samples[i] ?: continue
                    drawLine(ink,Offset(size.width*(i-1)/119,y(a)),Offset(size.width*i/119,y(b)),2.dp.toPx())
                }
            }
            Text("RSSI · −120 to −20 dBm" + (samples.lastOrNull()?.let{"  ·  $it dBm"} ?: ""))
            if(ledger.isNotEmpty()) Text("SD history · $synced / $total synced")
        }
        item {
            Text("While you were away",style=MaterialTheme.typography.titleMedium)
            val r=away
            if(r==null) Text("Waiting for the first receiver status.")
            else {
                Text("Since event #${r.baseline} · ${r.latest-r.baseline} new · ${r.latest-r.baseline-r.received} missing")
                Text("${r.session} during connection · ${r.history} from history",style=MaterialTheme.typography.bodyMedium)
                if(r.received>r.session+r.history) Text("${r.received-r.session-r.history} with unconfirmed delivery path")
                Text(when {
                    ledger.isNotBlank() && ledger!=r.ledger -> "Showing the previous SD journal. Run Leave site to start tracking this receiver."
                    !connected || seen==0L || now-seen>12000 -> "Last known totals. Reconnect for the current SD count."
                    else -> "History includes events already on SD at reconnect or read over Bluetooth."
                },style=MaterialTheme.typography.bodySmall)
            }
        }
        item {
            Text("Signal history",style=MaterialTheme.typography.titleMedium)
            Row {
                TextButton(onClick={newest=!newest}) {Text(if(newest) "Newest first" else "Oldest first")}
                TextButton(onClick={confirmRemove=true},enabled=events.isNotEmpty()) {Text("Clear list")}
                TextButton(onClick={journal.restore(site);revision++}) {Text("Restore")}
            }
        }
        if(events.isEmpty()) item {Text("No visible receptions.")}
        items(events,key={"${it.ledger}/${it.seq}"}) { e ->
            ListItem(modifier=Modifier.clickable { selected=e; fetch(e) },headlineContent={Text("Princeton")},supportingContent={Text("INT · AM · ${frequency(e.hz)} · #${e.seq}")},
                trailingContent={Text(DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(e.seconds*1000)))})
        }
        if(events.size==limit) item { TextButton(onClick={limit+=100}){Text("Show more")} }
    }
}

@Composable
private fun SavedReceptionTrace(trace:String) {
    if(trace.isEmpty()) {
        Text("No RSSI trace was saved for this record.",style=MaterialTheme.typography.bodySmall)
        return
    }
    val levels=remember(trace){trace.chunked(2).map { it.toInt(16).let { v -> if(v==255) null else v-128 } }}
    val measured=levels.filterNotNull()
    if(measured.isEmpty()) {Text("No RSSI samples in this window.");return}
    Text("Recorded signal strength",style=MaterialTheme.typography.titleSmall)
    val ink=MaterialTheme.colorScheme.primary
    val grid=MaterialTheme.colorScheme.outline.copy(alpha=.35f)
    Canvas(Modifier.fillMaxWidth().height(88.dp)) {
        for(i in 0..2) drawLine(grid,Offset(0f,size.height*i/2),Offset(size.width,size.height*i/2))
        var previous:Offset?=null
        levels.forEachIndexed { i,value ->
            val point=value?.let {Offset(size.width*i/levels.lastIndex,size.height*(-it.coerceIn(-128,0))/128f)}
            if(point!=null) {
                previous?.let {drawLine(ink,it,point,2.dp.toPx())}
                drawCircle(ink,1.5.dp.toPx(),point)
            }
            previous=point
        }
    }
    Text("1.2 s ending at detection · 50 ms bins",style=MaterialTheme.typography.labelSmall)
    Text("Peak ${measured.max()} dBm · minimum ${measured.min()} dBm · ${measured.size}/24 bins",style=MaterialTheme.typography.bodySmall)
}
