package app.katmobile

import android.Manifest

import android.annotation.SuppressLint

import android.bluetooth.BluetoothDevice

import android.bluetooth.BluetoothManager

import android.content.pm.PackageManager

import android.os.Build

import androidx.activity.compose.rememberLauncherForActivityResult

import androidx.activity.result.contract.ActivityResultContracts

import androidx.compose.foundation.layout.*

import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.ui.text.input.VisualTransformation

import androidx.compose.runtime.*

import androidx.compose.ui.Modifier

import androidx.compose.ui.platform.LocalContext

import androidx.compose.ui.text.input.PasswordVisualTransformation

import androidx.compose.ui.unit.dp

import io.kat.pocket.BleLink

import kotlinx.coroutines.*

import java.util.Locale

import java.util.UUID

@Composable
internal fun SecretField(value:String, change:(String)->Unit, title:String, enabled:Boolean=true) {
    var visible by remember(title) { mutableStateOf(false) }
    OutlinedTextField(value,change,label={Text(title)},enabled=enabled,singleLine=true,
        modifier=Modifier.fillMaxWidth(),
        visualTransformation=if(visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon={IconButton(onClick={visible=!visible}) {
            Icon(if(visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                 if(visible) "Hide password" else "Show password")
        }})
}

@SuppressLint("MissingPermission")

@Composable

internal fun RemoteSetup(onLeave:()->Unit,checking:Boolean,canLeave:Boolean,onSetup:(Boolean)->Unit,server:Boolean,host:String,port:String,proof:String,reportedNetwork:String,cursor:(String)->Long,onNetwork:(String,String)->Unit,onEvent:(String)->Unit) {

    val ctx=LocalContext.current

    val scope=rememberCoroutineScope()

    val currentProof by rememberUpdatedState(proof)

    var historyOnly by remember { mutableStateOf(false) }
    var network by remember { mutableStateOf("") }
    var opened by remember { mutableStateOf(false) }

    var busy by remember { mutableStateOf(false) }

    var message by remember { mutableStateOf("") }

    var devices by remember { mutableStateOf(emptyList<BluetoothDevice>()) }

    var link by remember { mutableStateOf<BleLink?>(null) }

    var selected by remember { mutableStateOf<BluetoothDevice?>(null) }

    var aps by remember { mutableStateOf(emptyList<String>()) }

    var chooseNetwork by remember { mutableStateOf(false) }

    var ssid by remember { mutableStateOf("") }

    var wifi by remember { mutableStateOf("") }

    val vault=remember { Vault(ctx.applicationContext) }
    val profiles=remember { ctx.getSharedPreferences("remote-wifi-profiles",0) }
    val names=remember { mutableStateListOf<String>().apply { addAll(profiles.all.keys.sorted()) } }
    var showProfiles by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf("") }
    var rememberNetwork by remember { mutableStateOf(true) }
    var reused by remember { mutableStateOf(false) }
    fun useProfile(name:String) {
        val stored=profiles.getString(name,null)
        wifi=if(stored.isNullOrEmpty()) "" else runCatching {
            String(vault.open(android.util.Base64.decode(stored,android.util.Base64.NO_WRAP)),Charsets.UTF_8)
        }.getOrDefault("")
        reused=wifi.isNotEmpty()
        ssid=name
    }
    var pubUser by remember { mutableStateOf("") }

    var pubPass by remember { mutableStateOf("") }

    var mhz by remember { mutableStateOf("433.920") }

    SideEffect { onSetup(opened || busy || link!=null) }
    DisposableEffect(Unit) { onDispose { link?.close(); onSetup(false) } }

    fun close() {

        link?.close(); link=null; opened=false; wifi="";pubPass="";pubUser=""; ssid=""; aps=emptyList()

    }

    LaunchedEffect(server) { if(!server && !historyOnly) close() }

    fun choose() {

        val adapter=ctx.getSystemService(BluetoothManager::class.java)?.adapter

        if(adapter?.isEnabled!=true) { message="Enable Bluetooth on the phone.";return }

        devices=adapter.bondedDevices.toList()

        opened=true

        message=if(devices.isEmpty()) "Pair your Flipper in Android Bluetooth settings first." else "Open KAT Pocket Remote on the paired Flipper."

    }

    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if(it) choose() else message="Nearby devices permission is required for setup." }

    suspend fun freshLink():BleLink {

        val device=selected ?: error("Choose your Flipper again.")

        link?.close()

        val fresh=BleLink(ctx.applicationContext)

        link=fresh

        withContext(Dispatchers.IO) {

            delay(350)

            fresh.open(device)

            fresh.cloudCommand('O',"")

        }

        return fresh

    }

    fun runStep(block:suspend ()->Unit) {

        busy=true

        scope.launch {

            try { block() }

            catch(e:CancellationException) { throw e }

            catch(e:Exception) { message=e.message ?: "Bluetooth setup failed" }

            finally { busy=false }

        }

    }

    fun openPicker(history:Boolean) {
        historyOnly=history
        network=""
        if(Build.VERSION.SDK_INT>=31 && ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED)
            permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        else choose()
    }
    suspend fun readHistory(active:BleLink) {
        val info=withContext(Dispatchers.IO){active.cloudCommand('I',"")}.split('|')
        require(info.size==2 && info[0].matches(Regex("[0-9a-f]{8}"))) { "Unrecognized SD journal" }
        val last=info[1].toLong()
        val previous=cursor(info[0])
        val first=if(previous>=last) last else previous+1
        if(last>0) for(i in first..last) {
            message="Reading SD record $i of $last…"
            val event=withContext(Dispatchers.IO){active.cloudCommand('R',i.toString())}
            check(event.startsWith("E|${info[0]}|$i|")) { "Unexpected SD record" }
            onEvent(event.removeSuffix("|W"))
            if(event.endsWith("|W")) {
                val wave=withContext(Dispatchers.IO) {
                    active.cloudCommand('X',i.toString())+active.cloudCommand('Y',i.toString())
                }
                check(decodeLedWave(wave).isNotEmpty()) { "Pulse readings incomplete. Read SD history again." }
                onEvent("W|${info[0]}|$i|$wave")
            }
        }
        check(cursor(info[0])>=last) { "SD transfer incomplete. Tap Read SD history to resume." }
        close()
        message=when {
            last==0L -> "SD checked · no events recorded."
            previous>=last -> "SD checked · all $last events already on this phone."
            else -> "SD synced · ${last-previous} new · $last on this phone."
        }
    }
    if(forget.isNotEmpty()) AlertDialog(onDismissRequest={forget=""},title={Text("Forget this network?")},
        text={Text("Remove the saved Wi-Fi profile from this phone? The Flipper keeps its current connection.")},
        confirmButton={TextButton(onClick={profiles.edit().remove(forget).apply();names.remove(forget);if(ssid==forget){ssid="";wifi=""};forget=""}){Text("Forget")}},
        dismissButton={TextButton(onClick={forget=""}){Text("Cancel")}})
    if(showProfiles && forget.isEmpty()) AlertDialog(onDismissRequest={showProfiles=false},title={Text("Saved Wi-Fi networks")},text={
        androidx.compose.foundation.lazy.LazyColumn {
            if(names.isEmpty()) item {Text("Save the current network name, or remember its password during setup.")}
            if(reportedNetwork.isNotBlank() && reportedNetwork !in names) item {
                TextButton(onClick={
                    profiles.edit().putString(reportedNetwork,"").apply()
                    names.add(reportedNetwork);names.sort()
                }) {Text("Save current network: $reportedNetwork")}
            }
            items(names.size) { i ->
                val name=names[i]
                Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(name)
                        Text(if(profiles.getString(name,"").isNullOrEmpty()) "Name only" else "Password saved",style=MaterialTheme.typography.labelSmall)
                    }
                    if(link!=null && !historyOnly) TextButton(enabled=!busy,onClick={useProfile(name);showProfiles=false}) {Text("Use")}
                    TextButton(onClick={forget=name}) {Text("Forget")}
                }
            }
        }
    },confirmButton={TextButton(onClick={showProfiles=false}){Text("Done")}})
    TextButton(onClick={showProfiles=true}) {Text("Saved networks · ${names.size}")}
    OutlinedButton(enabled=canLeave && !busy && !checking,onClick={
        close()
        onLeave()
    }) {Text("Leave site")}
    if(checking) return
    if(!opened) {
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(enabled=server && !busy,onClick={openPicker(false)}) {Text("Set up Flipper")}
            OutlinedButton(enabled=!busy,onClick={openPicker(true)}) {Text("Read SD history")}
        }
    } else TextButton(enabled=!busy,onClick={close()}) {Text("Close Bluetooth")}
    if(message.isNotBlank()) Text(message,style=MaterialTheme.typography.bodySmall)
    if(!opened) return
    val active=link

    if(active==null) {

        devices.forEach { device ->

            TextButton(enabled=!busy,onClick={ runStep {

                selected=device

                val candidate=BleLink(ctx.applicationContext)

                link=candidate

                try {

                    message=if(historyOnly) "Connecting to read the SD card…" else "Connecting to Flipper…"

                    val tuned=withContext(Dispatchers.IO) {

                        candidate.open(device);candidate.cloudCommand('O',"");delay(250)

                        candidate.cloudCommand('O',"").toLongOrNull()

                    }

                    if(tuned!=null) mhz=String.format(Locale.US,"%.3f",tuned/1e6)

                    if(historyOnly) readHistory(candidate)
                    else {
                        network=withContext(Dispatchers.IO){runCatching { candidate.cloudCommand('Z',"") }.getOrDefault("")}
                        message=if(network.isBlank()) "Bluetooth connected" else "Connected to $network"
                    }

                } catch(e:Exception) {candidate.close(); link=null;throw e}

            } }) { Text(device.name ?: "Paired device") }

        }

        return

    }

    if(historyOnly) return
    Text("Receiver frequency (AM/OOK)",style=MaterialTheme.typography.labelMedium)

    OutlinedTextField(mhz,{mhz=it},enabled=!busy,label={Text("Frequency in MHz")},singleLine=true)

    OutlinedButton(enabled=!busy,onClick={runStep {

        message="Scanning from the Flipper…"

        aps=withContext(Dispatchers.IO) {

            val count=active.cloudCommand('S',"").toInt().coerceIn(0,20)

            (0 until count).map { active.cloudCommand('N',it.toString()) }

        }

        chooseNetwork=aps.isNotEmpty()

        message=if(aps.isEmpty()) "No networks found." else "Choose a Wi-Fi network."

    }}) {Text("Scan Wi-Fi")}

    if(aps.isNotEmpty()) {

        Box {

            OutlinedButton(enabled=!busy,onClick={chooseNetwork=true}) {Text(ssid.ifEmpty { "Choose network" })}

            DropdownMenu(expanded=chooseNetwork,onDismissRequest={chooseNetwork=false}) {

                DropdownMenuItem(text={Text("Keep current Wi-Fi")},onClick={ssid="";wifi="";chooseNetwork=false})

                aps.forEach { name -> DropdownMenuItem(text={Text(name)},onClick={useProfile(name);chooseNetwork=false}) }

            }

        }

    }

    if(ssid.isNotEmpty()) SecretField(wifi,{wifi=it;reused=false},"Wi-Fi password · $ssid",!busy)

    if(ssid.isNotEmpty()) Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(rememberNetwork,{rememberNetwork=it},enabled=!busy); Text("Remember this Wi-Fi on my phone")
    }
    Text("Flipper publisher account · leave both blank to keep its saved account.",style=MaterialTheme.typography.bodySmall)

    OutlinedTextField(pubUser,{pubUser=it},enabled=!busy,label={Text("Flipper username")},singleLine=true)

    SecretField(pubPass,{pubPass=it},"Flipper password",!busy)

    val hz=mhz.replace(',','.').toBigDecimalOrNull()?.movePointRight(6)?.let { runCatching { it.longValueExact() }.getOrNull() }

    Button(enabled=!busy && hz!=null && PocketBle.validRx(hz) && (pubUser.isBlank()==pubPass.isEmpty()),onClick={runStep {

        val nonce=UUID.randomUUID().toString().replace("-","")

        message="Saving settings and testing the Flipper uplink…"

        val provision=freshLink()

        withContext(Dispatchers.IO) {

            provision.cloudCommand('H',host);provision.cloudCommand('T',port)

            if(pubUser.isNotBlank()) {provision.cloudCommand('U',pubUser);provision.cloudCommand('P',pubPass)}

            provision.cloudCommand('F',hz.toString());provision.cloudCommand('W',ssid);provision.cloudCommand('K',wifi)

            try {
                provision.cloudCommand('J',nonce)
            } catch(e:IllegalStateException) {
                if(!e.message.orEmpty().contains("declined (2)")) throw e
                withContext(Dispatchers.Main) { message="Waiting for the Wi-Fi uplink, then retrying..." }
                delay(2000)
                provision.cloudCommand('K',wifi)
                try { provision.cloudCommand('J',nonce) }
                catch(retry:IllegalStateException) {
                    throw IllegalStateException("Uplink verification failed. Check the Wi-Fi password and Flipper broker credentials.",retry)
                }
            }

        }

        if(withTimeoutOrNull(15000){while(currentProof!=nonce) delay(100); true}!=true)

            error("Flipper responded, but the phone did not receive its test message. Check the broker permissions.")

        val info=withContext(Dispatchers.IO) {
            val name=runCatching { provision.cloudCommand('Z',"") }.getOrDefault("")
            val ledger=runCatching { provision.cloudCommand('I',"").substringBefore('|') }.getOrDefault("")
            ledger to name
        }
        if(info.second.isNotEmpty()) {
            onNetwork(info.first,info.second)
            if(rememberNetwork && ssid==info.second) {
                val stored=android.util.Base64.encodeToString(vault.seal(wifi.toByteArray()),android.util.Base64.NO_WRAP)
                profiles.edit().putString(ssid,stored).apply()
                if(ssid !in names) { names.add(ssid);names.sort() }
            }
        }
        close()
        message=if(info.second.isBlank()) "Uplink verified · Bluetooth disconnected."
            else "Connected to ${info.second} · Uplink verified"
    }}) {Text(if(busy) "Connecting…" else if(reused && ssid.isNotEmpty()) "Connect" else "Save & connect")}
    Text("Verifies the uplink before disconnecting Bluetooth.",style=MaterialTheme.typography.bodySmall)
    if(message.isNotBlank()) Text(message,style=MaterialTheme.typography.bodySmall)
}
