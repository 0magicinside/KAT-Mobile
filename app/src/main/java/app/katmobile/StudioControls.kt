package app.katmobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.math.BigDecimal
import java.util.Locale

internal val DisplayFont=FontFamily(Font(R.font.barlowsemicondensed_regular),Font(R.font.barlowsemicondensed_semibold,FontWeight.SemiBold))
internal val MeterFont=FontFamily(Font(R.font.ibmplexmono_regular),Font(R.font.ibmplexmono_semibold,FontWeight.SemiBold))
private val base=Typography()
internal val StudioType=Typography(
    bodyLarge=base.bodyLarge.copy(fontFamily=DisplayFont),bodyMedium=base.bodyMedium.copy(fontFamily=DisplayFont),
    titleLarge=base.titleLarge.copy(fontFamily=DisplayFont,fontWeight=FontWeight.SemiBold),
    titleMedium=base.titleMedium.copy(fontFamily=DisplayFont,fontWeight=FontWeight.SemiBold),
    labelLarge=base.labelLarge.copy(fontFamily=DisplayFont,fontWeight=FontWeight.SemiBold),
    labelMedium=base.labelMedium.copy(fontFamily=DisplayFont),labelSmall=base.labelSmall.copy(fontFamily=DisplayFont)
)
internal val VaultType = StudioType.copy(
    headlineSmall=StudioType.headlineSmall.copy(fontFamily=DisplayFont,fontWeight=FontWeight.SemiBold),
    headlineMedium=StudioType.headlineMedium.copy(fontFamily=DisplayFont,fontWeight=FontWeight.SemiBold),
    titleSmall=StudioType.titleSmall.copy(fontFamily=DisplayFont,fontWeight=FontWeight.SemiBold),
    bodySmall=StudioType.bodySmall.copy(fontFamily=DisplayFont,lineHeight=17.sp),
    labelLarge=StudioType.labelLarge.copy(letterSpacing=.25.sp)
)
internal data class Station(val hz:Long,val name:String)
internal fun mhzLabel(hz:Long):String=BigDecimal.valueOf(hz,6).stripTrailingZeros().toPlainString()
private val phosphor=listOf(Color(0xff08120d),Color(0xff397c55),Color(0xffddf59d))
private val ember=listOf(Color(0xff1c1025),Color(0xffb34654),Color(0xffffdf83))
private val ocean=listOf(Color(0xff08141f),Color(0xff226f9a),Color(0xffa4fac6))
internal fun waterColor(palette:String,t:Float):Color {
    val stops=when(palette){
        "Phosphor"->phosphor
        "Ember"->ember
        else->ocean
    }
    return if(t<.5f)lerp(stops[0],stops[1],t*2) else lerp(stops[1],stops[2],t*2-1)
}
@Composable internal fun ShortcutEditor(){
    val p=LocalLook.current;val change=LocalUpdate.current
    val all=listOf("Mute","Tune","Favorites","Peak hold","Signals","Archive")
    p.shortcuts.forEachIndexed{i,name->Choice("Shortcut "+(i+1),name,all.filter{it==name||it !in p.shortcuts},true){v->
        change(p.copy(shortcuts=p.shortcuts.toMutableList().apply{set(i,v)}))
    }}
}
@Composable internal fun FrequencyPicker(hz:Long,close:()->Unit,startSingle:((Long)->Unit)?=null,apply:(Long)->Unit){
    val look=LocalLook.current;val update=LocalUpdate.current
    var value by rememberSaveable{mutableStateOf(mhzLabel(hz))}
    val valid=runCatching{parseRxMHz(value)}.getOrNull()
    var name by rememberSaveable{mutableStateOf("")}
    AlertDialog(onDismissRequest=close,containerColor=Panel.copy(alpha=1f),title={Column{Text("Tune receiver");Text(mhzLabel(hz)+" MHz · current channel",fontFamily=MeterFont,color=Cyan,fontSize=13.sp)}},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
        OutlinedTextField(value,{value=it},singleLine=true,label={Text("Frequency (MHz)")},isError=valid==null,
            keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),modifier=Modifier.fillMaxWidth().testTag("single-mhz"))
        if(valid==null)Text("Enter 1–6000 MHz, up to six decimal places.",color=MaterialTheme.colorScheme.error)
        if(startSingle!=null){
            Text("Single frequency · HOP will turn off. Your list stays saved.",color=Dim,fontSize=13.sp)
            Button({valid?.let(startSingle)},enabled=valid!=null,modifier=Modifier.fillMaxWidth().testTag("single-start")){
                Text("Tune & start RX")
            }
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            TextButton(onClick={valid?.let{value=mhzLabel((it-look.step*1000L).coerceAtLeast(1_000_000))}},enabled=valid!=null){Text("−")}
            Box(Modifier.weight(1f)){Choice("Step",look.step.toString(),listOf("1","10","100"),true){update(look.copy(step=it.toInt()))}}
            TextButton(onClick={valid?.let{value=mhzLabel((it+look.step*1000L).coerceAtMost(6_000_000_000L))}},enabled=valid!=null){Text("+")}
        }
        Text("Step in kHz",color=Dim,fontSize=11.sp)
        Text("PRESETS",fontFamily=MeterFont,color=Cyan,fontSize=11.sp)
        Row(Modifier.horizontalScroll(rememberScrollState())){listOf("315","433.92","868.35","915").forEach{TextButton(onClick={value=it}){Text(it+" MHz")}}}
        HorizontalDivider()
        OutlinedTextField(name,{name=it.take(32)},label={Text("Favorite name")},singleLine=true)
        TextButton(onClick={valid?.let{f->val entry=Station(f,name.trim().ifEmpty{mhzLabel(f)+" MHz"});update(look.copy(favorites=(look.favorites.filter{it.hz!=f}+entry)));name=""}},enabled=valid!=null){Text("☆ Save favorite")}
        look.favorites.forEach{f->Row(verticalAlignment=Alignment.CenterVertically){TextButton(onClick={value=mhzLabel(f.hz)},modifier=Modifier.weight(1f)){Text(f.name+" · "+mhzLabel(f.hz),maxLines=1,overflow=TextOverflow.Ellipsis)};TextButton(onClick={update(look.copy(favorites=look.favorites-f))}){Text("Remove")}}}
    }},confirmButton={TextButton(onClick={valid?.let(apply)},enabled=valid!=null){Text("Tune")}},dismissButton={TextButton(onClick=close){Text("Cancel")}})
}
