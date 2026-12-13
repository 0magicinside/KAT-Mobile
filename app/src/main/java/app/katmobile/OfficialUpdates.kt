package app.katmobile

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

internal data class OfficialRelease(val version:String,val apk:String?, val digest:String?=null, val notes:String="")
internal object UpdateFeed {
    const val repo="https://github.com/KaraZajac/KAT-Mobile"
    private val stable=Regex("""[0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5}""")
    /** The release notes for the popup: CRLF normalised and KAT's trailing Claude Code attribution dropped. */
    fun cleanNotes(body:String):String=body.replace("\r\n","\n").substringBefore("\n🤖").trim()
    fun newer(candidate:String, installed:String):Boolean {
        val current=installed.substringBefore('-')
        require(stable.matches(candidate) && stable.matches(current))
        val difference=candidate.split('.').map(String::toInt).zip(current.split('.').map(String::toInt)).firstOrNull{it.first!=it.second}
        return difference!=null && difference.first>difference.second
    }
    fun parse(json:String):OfficialRelease {
        val data=JsonParser.parseString(json).asJsonObject
        check(!data["draft"].asBoolean && !data["prerelease"].asBoolean)
        val version=data["tag_name"].asString.removePrefix("v")
        check(stable.matches(version))
        val name="KAT-Mobile-$version.apk"
        val url="$repo/releases/download/v$version/$name"
        val found=data.getAsJsonArray("assets").firstOrNull{it.asJsonObject.let{asset->
            asset["name"].asString==name && asset["browser_download_url"].asString==url
        }}
        val notes=data["body"]?.takeIf{it.isJsonPrimitive}?.asString?.let{cleanNotes(it)}.orEmpty()
        return OfficialRelease(version,url.takeIf{found!=null},found?.asJsonObject?.get("digest")?.takeIf{it.isJsonPrimitive}?.asString,notes)
    }
    suspend fun fetch():OfficialRelease=withContext(Dispatchers.IO){
        val connection=URL("https://api.github.com/repos/KaraZajac/KAT-Mobile/releases/latest").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout=8000
            connection.readTimeout=8000
            connection.instanceFollowRedirects=false
            connection.setRequestProperty("Accept","application/vnd.github+json")
            connection.setRequestProperty("User-Agent","KAT-Mobile/"+BuildConfig.VERSION_NAME)
            check(connection.responseCode==200){"GitHub returned HTTP "+connection.responseCode}
            connection.inputStream.bufferedReader().use{parse(it.readText())}
        } finally {connection.disconnect()}
    }
}

@Composable internal fun UpdatePrompt(checkId:Int) {
    val context=LocalContext.current
    val prefs=remember{context.getSharedPreferences("official_updates",Context.MODE_PRIVATE)}
    var release by remember {mutableStateOf<OfficialRelease?>(null)}
    var message by remember {mutableStateOf<String?>(null)}
    LaunchedEffect(checkId) {
        val manual=checkId>0
        if(!manual && !prefs.getBoolean("auto",false))return@LaunchedEffect
        val now=System.currentTimeMillis()
        if(!manual && now-prefs.getLong("last_success",0L) in 0 until 6*60*60*1000L)return@LaunchedEffect
        release=null
        message=if(manual)"Checking GitHub…" else null
        try{
            val latest=UpdateFeed.fetch()
            prefs.edit().putLong("last_success",now).apply()
            if(UpdateFeed.newer(latest.version,BuildConfig.VERSION_NAME)){
                release=latest
                message=null
            } else message=if(manual)"You’re up to date. Latest stable release: "+latest.version else null
        }catch(e:CancellationException){throw e}
        catch(e:Exception){message=if(manual)"Could not check GitHub. Check your connection and try again." else null}
    }
    var confirm by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var percent by remember { mutableIntStateOf(0) }
    var readyVersion by androidx.compose.runtime.saveable.rememberSaveable {mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    if(readyVersion!=null){
        val version=readyVersion!!
        fun openInstaller(){
            readyVersion=null
            runCatching{VerifiedApk.install(context,version)}.onFailure{message="Could not open installer: "+it.localizedMessage}
        }
        val permission=androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()){
            if(context.packageManager.canRequestPackageInstalls()) openInstaller()
        }
        LaunchedEffect(version){if(context.packageManager.canRequestPackageInstalls()) openInstaller()}
        if(!context.packageManager.canRequestPackageInstalls()) AlertDialog(onDismissRequest={readyVersion=null},title={Text("Ready to install")},
            text={Text("The official APK is verified. Android requires permission for KAT Mobile to open its installer. Allow this source, then return here.")},
            confirmButton={Button(onClick={
                runCatching{permission.launch(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+context.packageName)))}.onFailure{readyVersion=null;message="Could not open Android settings."}
            }){Text("Open Android settings")}},
            dismissButton={TextButton(onClick={readyVersion=null}){Text("Cancel")}})
        return
    }
    val latest=release
    if(latest!=null && (confirm || downloading)){
        AlertDialog(onDismissRequest={if(!downloading)confirm=false},title={Text(if(downloading)"Downloading update" else "Download and install?")},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("KAT Mobile "+BuildConfig.VERSION_NAME+" → "+latest.version)
                if(downloading){ LinearProgressIndicator(modifier=Modifier.fillMaxWidth()); Text("$percent%") }
                else Text("Download the official APK from GitHub and verify its signature before opening the Android installer.")
            }},
            confirmButton={if(!downloading)Button(onClick={
                downloading=true
                scope.launch {
                    try {
                        VerifiedApk.download(context,latest){percent=it}
                        readyVersion=latest.version
                        release=null
                    } catch(e:CancellationException){throw e}
                    catch(e:Exception){release=null;message="Update download failed: "+(e.localizedMessage ?: "Try again")}
                    finally{downloading=false;confirm=false}
                }
            }){Text("Yes, download")}},
            dismissButton={if(!downloading)TextButton(onClick={confirm=false}){Text("Cancel")}})
        return
    }
    if(latest!=null || message!=null) AlertDialog(onDismissRequest={release=null;message=null},
        title={Text(if(latest!=null)"Update available" else "KAT Mobile updates")},
        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Installed · "+BuildConfig.VERSION_NAME)
            if(latest!=null){
                Text("Latest stable · "+latest.version,color=Green)
                if(latest.notes.isNotBlank()){
                    Text("What's new",color=Green)
                    Box(Modifier.heightIn(max=240.dp).verticalScroll(rememberScrollState())){
                        Text(latest.notes,fontSize=13.sp)
                    }
                }
                Text("Install the official GitHub release on this device.")
            } else Text(message.orEmpty())
        }},
        confirmButton={if(latest!=null) Button(onClick={
            if(latest.apk!=null && latest.digest!=null){confirm=true;return@Button}
            val dest=UpdateFeed.repo+"/releases/tag/v"+latest.version
            runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(dest)))}.onSuccess{release=null}.onFailure{release=null;message="No browser available to open GitHub."}
        }){Text(if(latest.apk==null || latest.digest==null)"Open release" else "Get update")} else TextButton(onClick={message=null}){Text("Close")}},
        dismissButton={if(latest!=null)TextButton(onClick={release=null}){Text("Later")}})
}

@Composable internal fun UpdateSettings(check:()->Unit) {
    val context=LocalContext.current
    val prefs=remember{context.getSharedPreferences("official_updates",Context.MODE_PRIVATE)}
    var auto by remember{mutableStateOf(prefs.getBoolean("auto",false))}
    Toggle("Check for updates on startup",auto,true){
        auto=it
        prefs.edit().putBoolean("auto",it).apply()
        if(it)check()
    }
    Text("Checks KaraZajac/KAT-Mobile on GitHub for stable releases.",color=Dim)
    OutlinedButton(onClick=check,modifier=Modifier.fillMaxWidth()){Text("Check for updates")}
}
