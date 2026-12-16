package app.katmobile

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import kotlin.math.roundToInt

internal data class Appearance(
    val theme:String="Original", val background:String="070D10", val surface:String="101C23",
    val accent:String="60EBA9", val known:String="60EBA9", val unknown:String="FFA877",
    val signalsLayout:String="Follow Receive", val layout:String="Auto", val groups:Boolean=true, val home:Int=6, val signals:Int=50, val height:Int=150, val flipperHeight:Int=120, val reviewHeight:Int=100, val usbPlotCeiling:Int=0, val pulseRangeDb:Int=60, val waterfall:Int=64,
    val favorites:List<Station> = emptyList(),val step:Int=10,val palette:String="Ocean",val muted:Boolean=false,
    val shortcuts:List<String> = listOf("Mute","Tune","Favorites"),val sound:Boolean=false, val vibration:Boolean=false, val unique:Boolean=true, val auto:Boolean=false, val backgroundRx:Boolean=true, val backgroundNotice:Boolean=false,
    val silenceHackRF:Boolean=false, val silenceFlipper:Boolean=false
)
internal val LocalLook=compositionLocalOf { Appearance() }
internal val LocalUpdate=staticCompositionLocalOf<(Appearance)->Unit> { error("Missing appearance store") }
internal fun hex(s:String)=Color(android.graphics.Color.parseColor("#"+s))
internal val Bg:Color @Composable get()=if(LocalStyle.current.finish==Finish.Oled) Color.Black else when(LocalLook.current.theme){"Custom"->hex(LocalLook.current.background);"Nightveil"->Color(0xff080c0a);else->Color(0xff070d10)}
internal val Panel:Color @Composable get()=if(LocalStyle.current.finish==Finish.Oled) Color(0xff080b0d) else when(LocalLook.current.theme){"Custom"->hex(LocalLook.current.surface);"Nightveil"->Color(0xff151c18);else->Color(0xff101c23)}
internal val Green:Color @Composable get()=when(LocalLook.current.theme){"Custom"->hex(LocalLook.current.accent);"Nightveil"->Color(0xffb6d998);else->Color(0xff60eba9)}
internal val Cyan:Color @Composable get()=if(LocalLook.current.theme=="Original") Color(0xff65cfff) else Green
internal val Dim:Color @Composable get()=if(Panel.luminance()>.45f) Color(0xff374247) else Color(0xffa2b1b5)
@Composable internal fun signalColor(name:String)=hex(if(name.equals("unknown",true)||name.isBlank())LocalLook.current.unknown else LocalLook.current.known)

@Composable internal fun InstrumentTheme(content:@Composable ()->Unit){
    val context=LocalContext.current
    val prefs=remember{context.getSharedPreferences("instrument",Context.MODE_PRIVATE)}
    var look by remember{mutableStateOf(runCatching{StateFormat.gson.fromJson(prefs.getString("appearance",""),Appearance::class.java)}.getOrNull()?:Appearance())}
    val update:(Appearance)->Unit={look=it;prefs.edit().putString("appearance",StateFormat.gson.toJson(it)).apply()}
    val style = remember { DisplayStyle(context.applicationContext) }
    CompositionLocalProvider(LocalLook provides look, LocalUpdate provides update, LocalStyle provides style){
        val ink=if(Panel.luminance()>.45f)Color.Black else Color(0xffe5f0f2)
        val original = darkColorScheme(primary=Green,onPrimary=if(Green.luminance()>.4f)Color.Black else Color.White,
            secondary=Cyan,background=Bg,surface=Panel,onSurface=ink,onBackground=if(Bg.luminance()>.45f)Color.Black else Color.White)
        val palette = if (style.classic) original else original.copy(
            surfaceContainerLowest=Bg, surfaceContainerLow=Panel, surfaceContainer=Panel,
            surfaceContainerHigh=androidx.compose.ui.graphics.lerp(Panel,ink,.035f),
            surfaceContainerHighest=androidx.compose.ui.graphics.lerp(Panel,ink,.075f),
            surfaceVariant=androidx.compose.ui.graphics.lerp(Panel,ink,.08f),
            onSurfaceVariant=Dim, outline=Dim.copy(alpha=.54f), outlineVariant=Dim.copy(alpha=.25f),
            secondaryContainer=androidx.compose.ui.graphics.lerp(Panel,Green,.15f),onSecondaryContainer=ink,
            primaryContainer=androidx.compose.ui.graphics.lerp(Panel,Green,.15f),onPrimaryContainer=ink)
        val corners = if (style.classic) Shapes() else Shapes(
            extraSmall=androidx.compose.foundation.shape.RoundedCornerShape(9.dp),
            small=androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            medium=androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            large=androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
            extraLarge=androidx.compose.foundation.shape.RoundedCornerShape(26.dp))
        MaterialTheme(typography=if(style.classic) StudioType else VaultType,
            colorScheme=palette,shapes=corners,content=content)
    }
}
data class Detection(val source:String, val newProtocol:Boolean) {
    val flipper get() = source == RadioKind.FLIPPER.label || source == "Pocket BLE live"
}

internal fun Appearance.allowsDetection(event:Detection) =
    !muted && (!unique || event.newProtocol) && when {
        event.flipper -> !silenceFlipper
        event.source == RadioKind.HACKRF.label -> !silenceHackRF
        else -> true
    }

internal fun alertSignal(context:Context,look:Appearance){
    if(look.muted)return
    if(look.sound) runCatching{
        val tone=ToneGenerator(AudioManager.STREAM_MUSIC,50)
        tone.startTone(ToneGenerator.TONE_PROP_BEEP,75)
        Handler(Looper.getMainLooper()).postDelayed({tone.release()},140)
    }
    if(look.vibration) context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(55,VibrationEffect.DEFAULT_AMPLITUDE), android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_EVENT).build())
}

@Composable internal fun AppearanceControls(){
    val p=LocalLook.current;val change=LocalUpdate.current;val context=LocalContext.current
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        StylePicker()
        Choice("Theme",p.theme,listOf("Original","Nightveil","Custom"),true){change(p.copy(theme=it))}
        ThemePreviews()
        Choice("Waterfall palette",p.palette,listOf("Ocean","Ember","Phosphor"),true){change(p.copy(palette=it))}
        ShortcutEditor()
        if(p.theme=="Custom"){
            ColorField("Background",p.background){change(p.copy(background=it))}
            ColorField("Surface",p.surface){change(p.copy(surface=it))}
            ColorField("Accent",p.accent){change(p.copy(accent=it))}
        }
        ColorField("Recognized",p.known){change(p.copy(known=it))}
        ColorField("Unknown",p.unknown){change(p.copy(unknown=it))}
        Text("◆  Recognized     433.920 MHz",color=signalColor("Known"),fontFamily=MeterFont)
        Text("◇  Unknown",color=signalColor("Unknown"),fontFamily=MeterFont)
        Toggle("Group by protocol",p.groups,true){change(p.copy(groups=it))}
        Choice("Receive layout",p.layout,listOf("Auto","One column","Two columns"),true){change(p.copy(layout=it))}
        Choice("Receive limit",p.home.toString(),listOf("3","6","10","20","50"),true){change(p.copy(home=it.toInt()))}
        Choice("Signals layout",p.signalsLayout,listOf("Follow Receive","Stacked cards","Two columns","Compact list"),true){change(p.copy(signalsLayout=it))}
        Choice("Signals limit",p.signals.toString(),listOf("10","25","50","100","250","500"),true){change(p.copy(signals=it.toInt()))}
        Toggle("Detection sound",p.sound,true){change(p.copy(sound=it))}
        Toggle("Detection vibration",p.vibration,true){change(p.copy(vibration=it))}
        Toggle("Alert on new protocols only",p.unique,true){change(p.copy(unique=it))}
        TextButton(onClick={alertSignal(context,p)},enabled=p.sound||p.vibration){Text("Test alert")}
    }
}
@Composable private fun ColorField(label:String,value:String,save:(String)->Unit){
    var draft by remember(value){mutableStateOf(value)}
    OutlinedTextField(draft,{s->draft=s.removePrefix("#").uppercase().take(6);if(draft.matches(Regex("[0-9A-F]{6}")))save(draft)},
        label={Text(label)},prefix={Text("#")},singleLine=true,leadingIcon={Box(Modifier.size(18.dp).background(hex(value),CircleShape))},modifier=Modifier.fillMaxWidth())
}
@Composable internal fun ActivityDot(active:Boolean){
    val alpha=if(active && LocalStyle.current.motion){
        val motion=rememberInfiniteTransition(label="radio")
        val level by motion.animateFloat(.38f,1f,infiniteRepeatable(tween(950),RepeatMode.Reverse),label="heartbeat")
        level
    }else if(active) 1f else .45f
    Box(Modifier.padding(horizontal=5.dp).size(7.dp).background(Green.copy(alpha=alpha),CircleShape))
}
@Composable internal fun ResizePlot(label:String,height:Int,min:Int,max:Int,save:(Int)->Unit,content:@Composable (Modifier)->Unit){
    val density=LocalDensity.current
    val onSave by rememberUpdatedState(save)
    var current by remember(height){mutableFloatStateOf(height.toFloat())}
    val ink=Dim
    Box(Modifier.fillMaxWidth().height(current.dp)){
        content(Modifier.fillMaxSize())
        Box(Modifier.align(Alignment.BottomEnd).size(44.dp).semantics{contentDescription="Resize "+label}.pointerInput(density,min,max){
            detectVerticalDragGestures(onDragEnd={onSave(current.roundToInt())},onDragCancel={current=height.toFloat()}){event,dy->
                event.consume();current=(current+dy/density.density).coerceIn(min.toFloat(),max.toFloat())
            }
        },contentAlignment=Alignment.BottomEnd){
            Canvas(Modifier.padding(4.dp).size(16.dp)){for(i in 1..3){val d=size.width*i/3;drawLine(ink,Offset(size.width-d,size.height),Offset(size.width,size.height-d),2f)}}
        }
    }
}
@Composable internal fun LinkStatus(badge: LinkBadge, open: () -> Unit) {
    val connected = badge.active
    val label = badge.label
    val ink = when (badge) {
        LinkBadge.DENIED, LinkBadge.LOST, LinkBadge.STALL -> MaterialTheme.colorScheme.error
        LinkBadge.DETECTED, LinkBadge.MULTIPLE, LinkBadge.CONNECTING -> Cyan
        else -> if (connected) Green else Dim
    }
    val pulse=if(connected && LocalStyle.current.motion){val t=rememberInfiniteTransition(label="connected")
        val p by t.animateFloat(0f,1f,infiniteRepeatable(tween(920),RepeatMode.Reverse),label="status pulse");p
    }else 0f
    Box(Modifier.width(90.dp).heightIn(min = 48.dp).clickable(
        role = Role.Button, onClickLabel = "Device connection", onClick = open
    ), contentAlignment = Alignment.Center) {
        Text(label,Modifier.graphicsLayer{scaleX=1f+.055f*pulse;scaleY=scaleX}
            .background(ink.copy(alpha = .09f), CircleShape)
            .border(1.dp, ink.copy(alpha = .28f), CircleShape)
            .padding(horizontal = 7.dp, vertical = 4.dp),color=ink,
            fontFamily=MeterFont,fontSize=11.sp,fontWeight=FontWeight((500+300*pulse).toInt()))
    }
}
