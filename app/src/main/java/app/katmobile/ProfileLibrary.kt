package app.katmobile

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ProfileAlerts(val sound:Boolean, val vibration:Boolean, val muted:Boolean,
    val unique:Boolean, val backgroundRx:Boolean, val backgroundNotice:Boolean,
    val silenceHackRF:Boolean=false, val silenceFlipper:Boolean=false)
internal data class FineSelection(val all: Boolean = false, val protocol: String? = null, val rawMode: String = "AUTO")
internal data class FinePreset(val name: String, val radio: RadioSettings, val selection: FineSelection)

private data class SettingsProfile(val format:String, val version:Int, val name:String,
    val radio:JsonObject, val alerts:ProfileAlerts, val prefix:String, val timestamp:Boolean, val autoExport:Boolean,
    val fine: FineSelection? = null)

private val gson get() = StateFormat.gson
private val localOnly = setOf("txVga", "txAmp", "psaKeySearch", "rtlBiasTee")

internal fun portableRadio(settings:RadioSettings) = gson.toJsonTree(settings).asJsonObject.apply {
    localOnly.forEach(::remove)
}

private fun SettingsProfile.radioFor(current:RadioSettings) = mergeRadio(radio, current)

/**
 * [current] with a profile's portable radio settings. A profile is untrusted input (it can be
 * imported from a file), so each setting must be one [current] has, of the same JSON type: a
 * primitive, or — the one list, HOP's per-frequency gains ([HopGain]) — an array of
 * `{"hz":…, "gain":{"lna":…, "vga":…, "amp":…}}`; and the result must [RadioSettings.validate].
 */
internal fun mergeRadio(radio:JsonObject, current:RadioSettings):RadioSettings {
    val allowed = portableRadio(current)
    val merged = gson.toJsonTree(current).asJsonObject
    for ((key,value) in radio.entrySet()) {
        val expected = allowed[key]
        require(expected != null) { "Unsupported radio setting: $key" }
        if (expected.isJsonArray) {
            require(key == "hopGains" && value.isJsonArray && value.asJsonArray.all(::isHopGain)) { "Unsupported radio setting: $key" }
        } else {
            require(expected.isJsonPrimitive && value.isJsonPrimitive) { "Unsupported radio setting: $key" }
            val actual = value.asJsonPrimitive
            require(actual.isBoolean == expected.asJsonPrimitive.isBoolean && actual.isNumber == expected.asJsonPrimitive.isNumber)
        }
        merged.add(key,value)
    }
    return gson.fromJson(merged,RadioSettings::class.java).also { it.validate(); requireNotNull(it.iqRecordingFormat) }
}

private fun JsonElement?.isNumberValue() = this != null && isJsonPrimitive && asJsonPrimitive.isNumber
private fun JsonElement?.isBooleanValue() = this != null && isJsonPrimitive && asJsonPrimitive.isBoolean
private fun isHopGain(e:JsonElement):Boolean {
    val hop = e.takeIf { it.isJsonObject }?.asJsonObject ?: return false
    val gain = hop["gain"]?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
    return hop.keySet() == setOf("hz", "gain") && hop["hz"].isNumberValue() &&
        gain.keySet() == setOf("lna", "vga", "amp") && gain["lna"].isNumberValue() &&
        gain["vga"].isNumberValue() && gain["amp"].isBooleanValue()
}

private fun parseProfile(json:String):SettingsProfile {
    val root = JsonParser.parseString(json).asJsonObject
    require(root["format"]?.asString == "kat-mobile-settings" && root["version"]?.asInt == 1) { "Unsupported settings profile" }
    for (key in listOf("sound","vibration","muted","unique","backgroundRx","backgroundNotice"))
        require(root.getAsJsonObject("alerts")[key]?.asJsonPrimitive?.isBoolean == true)
    for (key in listOf("timestamp","autoExport")) require(root[key]?.asJsonPrimitive?.isBoolean == true)
    return gson.fromJson(root,SettingsProfile::class.java).also {
        require(it.name.isNotBlank() && it.name.length <= 60 && it.prefix.length <= 40)
        it.radioFor(Hub.settings.value)
    }
}

internal fun fineProfiles(context: android.content.Context): List<FinePreset> =
    context.getSharedPreferences("settings_profiles_v1", 0).all.values.filterIsInstance<String>()
        .mapNotNull { json ->
            runCatching {
                val profile = parseProfile(json)
                require(listOf("frequency", "lna", "vga", "amp").all { profile.radio.has(it) })
                val selection = profile.fine?.takeIf { s ->
                    s.protocol.orEmpty().length <= 100 && SignalMode.entries.any { it.name == s.rawMode }
                } ?: FineSelection()
                FinePreset(profile.name, profile.radioFor(Hub.settings.value), selection)
            }.getOrNull()
        }.sortedBy { it.name.lowercase() }

internal fun saveTunedProfile(context: android.content.Context, name: String, radio: RadioSettings, look: Appearance,
                             selection: FineSelection = FineSelection()) {
    radio.validate()
    require(name.isNotBlank() && name.length <= 60)
    val profile = SettingsProfile("kat-mobile-settings", 1, name.trim(), portableRadio(radio),
        ProfileAlerts(look.sound, look.vibration, look.muted, look.unique, look.backgroundRx,
            look.backgroundNotice, look.silenceHackRF, look.silenceFlipper),
        FlipperReports.prefix, FlipperReports.timestamp, FlipperReports.enabled, selection)
    context.getSharedPreferences("settings_profiles_v1", 0).edit()
        .putString(UUID.randomUUID().toString(), gson.toJson(profile)).apply()
}

@Composable internal fun ProfileLibrary(running:Boolean, snapshot:()->RadioSettings, applied:(RadioSettings)->Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings_profiles_v1",0) }
    val look = LocalLook.current
    val update = LocalUpdate.current
    val scope = rememberCoroutineScope()
    var open by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf("") }
    var notice by rememberSaveable { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    val profiles = remember(revision) { prefs.all.mapNotNull { (key,value) ->
        (value as? String)?.let { runCatching { key to parseProfile(it) }.getOrNull() }
    }.sortedBy { it.second.name.lowercase() } }
    fun store(profile:SettingsProfile) {
        val id = UUID.randomUUID().toString()
        prefs.edit().putString(id,gson.toJson(profile)).apply()
        selected=id
        revision++
    }
    fun filename(profile:SettingsProfile) = profile.name.replace(Regex("[^a-zA-Z0-9_-]"),"_")+".kat-settings.json"
    var exportId by rememberSaveable { mutableStateOf("") }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = prefs.getString(exportId,null)
        if(uri!=null && json!=null) scope.launch {
            runCatching { withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { it.write(json) }
            } }.onSuccess { notice="Backup exported" }.onFailure { notice="Export failed: "+it.message }
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) scope.launch {
            runCatching { withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use {
                    val buf=CharArray(32769)
                    var n=0
                    while(n<buf.size) { val count=it.read(buf,n,buf.size-n); if(count<0) break; n+=count }
                    require(n<buf.size) { "Profile exceeds 32 KB" }
                    parseProfile(String(buf,0,n))
                }
            } }.onSuccess { store(it); notice="Imported. Tap Apply to use this profile." }.onFailure { notice="Import failed: "+it.message }
        }
    }
    OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth()) { Text("Backup & Restore Settings") }
    if(!open) return
    AlertDialog(onDismissRequest={open=false}, title={Text("Settings profiles")}, text={Column(
        Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text("Save your receiver, Auto IQ, export names and alerts. Wi-Fi and MQTT credentials stay on this phone.",color=Dim)
        OutlinedTextField(name,{name=it.take(60)},singleLine=true,label={Text("Profile name")})
        Row {
            Button(enabled=name.isNotBlank(),onClick={
                runCatching {
                    val radio=snapshot().also { it.validate() }
                    require(profiles.none { it.second.name.equals(name.trim(),true) }) { "Choose a new profile name" }
                    store(SettingsProfile("kat-mobile-settings",1,name.trim(),portableRadio(radio),
                        ProfileAlerts(look.sound,look.vibration,look.muted,look.unique,look.backgroundRx,look.backgroundNotice,look.silenceHackRF,look.silenceFlipper),
                        FlipperReports.prefix,FlipperReports.timestamp,FlipperReports.enabled))
                }.onSuccess { name=""; notice="Saved on this phone. Use Export to choose a backup location." }.onFailure { notice=it.message.orEmpty() }
            }) { Text("Save profile") }
            TextButton(onClick={import.launch(arrayOf("application/json","text/plain","application/octet-stream"))}) { Text("Import file") }
        }
        profiles.forEach { (id,profile) ->
            FilterChip(selected=id==selected,onClick={selected=id;notice=""},label={Text(profile.name)})
        }
        profiles.firstOrNull { it.first==selected }?.let { (id,profile) ->
            Text("IQ prefix · "+(profile.radio["iqPrefix"]?.asString ?: "Current")+"    Flipper prefix · "+profile.prefix,color=Dim)
            Row {
                TextButton(enabled=!running,onClick={
                    runCatching {
                        val next=profile.radioFor(Hub.settings.value)
                        Hub.configure(next)
                        applied(next)
                        val a=profile.alerts
                        update(look.copy(sound=a.sound,vibration=a.vibration,muted=a.muted,unique=a.unique,
                            silenceHackRF=a.silenceHackRF,silenceFlipper=a.silenceFlipper,
                            backgroundRx=a.backgroundRx,backgroundNotice=a.backgroundNotice))
                        FlipperReports.prefix=profile.prefix
                        FlipperReports.timestamp=profile.timestamp
                        FlipperReports.enabled=profile.autoExport
                    }.onSuccess { notice="Applied · "+profile.name }.onFailure { notice=it.message.orEmpty() }
                }) { Text("Apply") }
                TextButton(onClick={exportId=id; export.launch(filename(profile))}) { Text("Export") }
                TextButton(onClick={
                    runCatching {
                        val dir=File(context.cacheDir,"iq-share").apply { mkdirs() }
                        val file=File(dir,"profile-$id.kat-settings.json").apply { writeText(gson.toJson(profile)) }
                        val uri=FileProvider.getUriForFile(context,context.packageName+".iqfiles",file,filename(profile))
                        val intent=Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM,uri)
                        intent.clipData=ClipData.newRawUri(profile.name,uri)
                        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        context.startActivity(Intent.createChooser(intent,"Share settings profile"))
                    }.onFailure { notice="Share failed: "+it.message }
                }) { Text("Share") }
            }
        }
        if(notice.isNotEmpty()) Text(notice,color=Cyan)
    }},confirmButton={TextButton(onClick={open=false}){Text("Done")}})
}
