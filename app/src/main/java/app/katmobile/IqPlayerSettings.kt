package app.katmobile

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.*
import androidx.core.content.edit

internal val playerSpeeds=listOf(.1f,.25f,.5f,1f,2f,4f)

internal data class PlayerOptions(
    val speed:Float=1f, val zoom:Int=1, val seconds:Int=4,
    val peak:Boolean=false, val remember:Boolean=true
)

internal fun Context.playerPrefs()=getSharedPreferences("iq_player_options",Context.MODE_PRIVATE)

internal fun Context.readPlayerOptions():PlayerOptions {
    val values=playerPrefs().all
    if(values["remember"]==false) return PlayerOptions(remember=false)
    return PlayerOptions(
        speed=(values["speed"] as? Float)?.takeIf { it in playerSpeeds } ?: 1f,
        zoom=(values["zoom"] as? Int)?.takeIf { it in listOf(1,2,4,8,16) } ?: 1,
        seconds=(values["seconds"] as? Int)?.takeIf { it in listOf(1,4,10) } ?: 4,
        peak=values["peak"]==true
    )
}

internal fun Context.storePlayerOptions(options:PlayerOptions) {
    playerPrefs().edit {
        clear()
        putBoolean("remember",options.remember)
        if(options.remember) {
            putFloat("speed",options.speed)
            putInt("zoom",options.zoom)
            putInt("seconds",options.seconds)
            putBoolean("peak",options.peak)
        }
    }
}

@Composable internal fun PlayerSettings(options:PlayerOptions,change:(PlayerOptions)->Unit,close:()->Unit) {
    var confirm by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    StudioPage("PLAYER SETTINGS",close) {
        LazyColumn(verticalArrangement=Arrangement.spacedBy(14.dp)) {
            item {
                Row(Modifier.fillMaxWidth().toggleable(options.remember,role=Role.Switch,
                    onValueChange={change(options.copy(remember=it))}),verticalAlignment=Alignment.CenterVertically) {
                    Text("Remember player settings",Modifier.weight(1f))
                    Switch(options.remember,onCheckedChange=null)
                }
                Text(if(options.remember) "Use these settings across recordings and app restarts."
                    else "Changes last until you close this player. Reopening uses the defaults.",color=Dim)
            }
            item {
                HorizontalDivider()
                for((name,value) in listOf("Playback speed" to (options.speed.toString().removeSuffix(".0")+"×"),
                    "Timeline zoom" to (options.zoom.toString()+"×"),"Persistence" to (options.seconds.toString()+" s"),
                    "Peak hold" to if(options.peak) "On" else "Off")) {
                    Row(Modifier.fillMaxWidth().padding(vertical=10.dp)) {
                        Text(name,Modifier.weight(1f))
                        Text(value,color=Cyan,fontFamily=MeterFont)
                    }
                }
                HorizontalDivider()
            }
            item {
                Text("The playhead is saved separately for each recording. Playback, looping and Freeze never start automatically.",color=Dim)
                OutlinedButton(onClick={confirm=true},modifier=Modifier.fillMaxWidth().padding(top=16.dp)) {Text("Reset player settings")}
            }
        }
    }
    if(confirm) AlertDialog(onDismissRequest={confirm=false},
        title={Text("Reset player settings?")},
        text={Text("Restore 1× playback, 1× zoom, 4 s persistence, Peak hold off and remembering on. Recordings, annotations, bookmarks, snapshots and saved positions stay intact.")},
        dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}},
        confirmButton={TextButton(onClick={change(PlayerOptions());confirm=false}){Text("Reset",color=MaterialTheme.colorScheme.error)}})
}

private val playerHelp=listOf(
    "Inspect a recording" to "Play or drag the timeline to search for changes. Zoom narrows the time window. −FFT and +FFT move 1,024 sample pairs at a time. Your position is saved per recording.",
    "Read the plots" to "Spectrum shows level by frequency. Waterfall shows how it changes over time. The white line marks the playhead. Levels are relative to digital full scale (dBFS).",
    "Find recurring activity" to "Switch to Persistence and play forward. Brighter bins occur more often across up to 64 sampled FFTs in the last 1, 4 or 10 seconds. Short events can fall between samples. Peak hold marks maxima in white. Freeze holds the plot while you seek. Reset starts a new window.",
    "Review a short event" to "Set A and B or enter seconds in Studio → A/B range. Loop repeats that interval. Slow down to 0.1× for a closer look. Save IQ clip makes a separate recording.",
    "Bookmark or annotate" to "Bookmarks are local shortcuts. Use + Annotation at the playhead or on A–B. Tap a title to jump, Loop to repeat a range or Edit to change or delete it. Clips keep overlapping notes. Enable annotations explicitly when exporting a SigMF ZIP.",
    "Use fullscreen" to "Rotate to landscape or choose Studio → Fullscreen. Pinch to zoom frequency, drag to seek, double tap to reset and tap to show controls. Lock blocks gestures.",
    "Save and revisit" to "Studio → Snapshot saves a graph in Gallery. Open original recording returns to the saved sample if the source exists. Removing a gallery copy leaves the recording and external exports intact.",
    "Compare two spectra" to "Select two Spectrum snapshots in Gallery. Center frequency and sample rate must match. Keep receiver and gain settings consistent. Difference shows A minus B in dB. Imported PNGs have no trace data.",
    "Share findings" to "Create report includes three charts, filename and timestamps. Choose notes and snapshots, then preview each page before exporting or sharing. The PDF contains no raw IQ samples.",
    "Player settings" to "Studio → Player settings controls whether speed, zoom, persistence window and Peak hold carry over. Reset there restores only player preferences."
)

@Composable internal fun PlayerHelp(close:()->Unit) {
    StudioPage("QUICK HELP",close) {
        LazyColumn(verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=24.dp)) {
            items(playerHelp) { (heading,body) ->
                OutlinedCard(Modifier.fillMaxWidth(),colors=CardDefaults.outlinedCardColors(containerColor=Bg)) {
                    Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Text(heading,color=Cyan,fontFamily=MeterFont,fontSize=16.sp)
                        Text(body,color=Dim,fontSize=14.sp,lineHeight=20.sp)
                    }
                }
            }
        }
    }
}
