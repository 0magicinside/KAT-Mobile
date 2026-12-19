package app.katmobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

data class RxGain(val lna:Int,val vga:Int,val amp:Boolean){
    fun validate(){
        require(lna in 0..40 && lna%8==0 && vga in 0..62 && vga%2==0){"Check LNA and VGA"}
    }
    fun label()="LNA $lna   VGA $vga   AMP "+if(amp)"ON" else "OFF"
}
data class HopGain(val hz:Long,val gain:RxGain)
internal fun RadioSettings.rxGain()=RxGain(lna,vga,amp)
internal fun RadioSettings.withGain(g:RxGain)=copy(lna=g.lna,vga=g.vga,amp=g.amp)
internal fun RadioSettings.gainFor(hz:Long)=hopGains.firstOrNull{it.hz==hz}?.gain ?: rxGain()
internal fun RadioSettings.withHopList(list:String):RadioSettings {
    if(list.isBlank())return copy(hopping=false,hopFrequencies="",hopGains=emptyList())
    val next=copy(hopFrequencies=list)
    val allowed=next.frequencies().toSet()
    return next.copy(hopGains=hopGains.filter{it.hz in allowed})
}

@Composable internal fun GainControls(g:RxGain,change:(RxGain)->Unit){
    GainControl("LNA",g.lna,40,8){change(g.copy(lna=it))}
    GainControl("VGA",g.vga,62,2){change(g.copy(vga=it))}
    Toggle("RF amplifier (AMP)",g.amp,true){change(g.copy(amp=it))}
    Text(if(g.amp)"Strong signals can clip. Try AMP off first." else "AMP off · a good starting point for nearby signals.",color=Dim,fontSize=12.sp)
    OutlinedButton({change(RxGain(24,16,false))},Modifier.fillMaxWidth()){Text("Nearby  ·  24 / 16 dB  ·  AMP off")}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun GainEditor(s:RadioSettings,channels:List<Long>,close:()->Unit,save:(RadioSettings)->Unit){
    var draft by remember {mutableStateOf(s)}
    var target by remember {mutableStateOf<Long?>(null)}
    val hz=target
    val g=if(hz==null)draft.rxGain() else draft.gainFor(hz)
    val custom=hz!=null && draft.hopGains.any{it.hz==hz}
    fun update(gain:RxGain?){
        draft=if(hz==null)draft.withGain(gain ?: s.rxGain())
        else draft.copy(hopGains=draft.hopGains.filterNot{it.hz==hz}+
            if(gain!=null)listOf(HopGain(hz,gain)) else emptyList())
    }
    AlertDialog(onDismissRequest=close,containerColor=Panel.copy(alpha=1f),title={Text("HackRF gain",color=Green)},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(7.dp)){
            if(channels.isNotEmpty()){
                Text("Defaults apply everywhere. Pick a frequency to override them in HOP only.",color=Dim,fontSize=12.sp)
                FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    FilterChip(hz==null,{target=null},{Text("Default")})
                    channels.distinct().forEach{f->
                        FilterChip(hz==f,{target=f},{Text(mhzLabel(f)+" MHz"+if(draft.hopGains.any{it.hz==f})" •" else "")},
                            Modifier.testTag("gain-hz-$f"))
                    }
                }
            }
            Text(if(hz==null)"Default gain" else mhzLabel(hz)+" MHz  ·  "+if(custom)"Custom" else "Default",
                color=Cyan,fontWeight=FontWeight.Bold)
            GainControls(g){update(it)}
            if(hz!=null)TextButton({update(null)},enabled=custom){Text("Use default for this frequency")}
            if(channels.isNotEmpty() && draft.hopGains.isNotEmpty())TextButton({draft=draft.copy(hopGains=emptyList())}){Text("Reset all HOP gains")}
        }},
        confirmButton={Button({save(draft);close()},Modifier.testTag("apply-gain")){Text("Apply")}},
        dismissButton={TextButton(close){Text("Cancel")}})
}

@Composable internal fun GainBar(s:RadioSettings,channels:List<Long>,enabled:Boolean=true,tag:String="gain-open",save:(RadioSettings)->Unit){
    var show by remember {mutableStateOf(false)}
    if(show && enabled)GainEditor(s,channels,{show=false},save)
    OutlinedButton({show=true},Modifier.fillMaxWidth().testTag(tag),enabled=enabled,
        contentPadding=PaddingValues(horizontal=10.dp,vertical=6.dp)){
        Text(s.rxGain().label(),Modifier.weight(1f),color=Green,fontSize=12.sp,fontFamily=MeterFont)
        Text(if(s.hopGains.isEmpty())"Edit ›" else "Edit · ${s.hopGains.size} ›",color=Cyan,fontSize=12.sp)
    }
}

@Composable internal fun ClearHop(s:RadioSettings,enabled:Boolean,save:(RadioSettings)->Unit){
    var confirm by remember {mutableStateOf(false)}
    TextButton({confirm=true},enabled=enabled && s.hopFrequencies.isNotBlank(),modifier=Modifier.testTag("clear-hop")){
        Text("Clear frequencies",fontSize=12.sp)
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},containerColor=Panel.copy(alpha=1f),
        title={Text("Clear HOP list?")},text={Text("Turns off HOP and removes its frequencies and gain overrides. Saved signals and recordings stay intact.")},
        confirmButton={TextButton({save(s.withHopList(""));confirm=false},Modifier.testTag("confirm-clear-hop")){Text("Clear list")}},
        dismissButton={TextButton({confirm=false}){Text("Cancel")}})
}
