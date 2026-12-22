package app.katmobile

import android.app.Activity
import android.os.Build
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.delay

private val LocalSecurityPanel = staticCompositionLocalOf<MutableState<Boolean>> { error("Missing security host") }

@Composable internal fun SecurityHost(activity: Activity, content: @Composable () -> Unit) {
    val panel = remember { mutableStateOf(false) }
    val show = panel.value && !AppLock.locked
    VaultWindow(activity, show)
    if (AppLock.locked) SideEffect { panel.value = false }
    CompositionLocalProvider(LocalSecurityPanel provides panel) {
        Box(Modifier.fillMaxSize()) {
            Box(if (show) Modifier.fillMaxSize().clearAndSetSemantics {} else Modifier.fillMaxSize()) { content() }
            if (show) {
                BackHandler { if (!AppLock.busy) panel.value = false }
                Surface(Modifier.fillMaxSize(), color = Bg) { VaultPanel { panel.value = false } }
            }
        }
    }
}

@Composable private fun VaultWindow(activity: Activity, editing: Boolean) {
    val secure = editing || AppLock.enabled && (AppLock.locked || AppLock.option("secure") ||
        (Build.VERSION.SDK_INT < 33 && AppLock.option("recents")))
    val hide = editing || AppLock.enabled && AppLock.option("recents")
    SideEffect {
        if (secure) activity.window.addFlags(FLAG_SECURE) else activity.window.clearFlags(FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(!hide)
    }
}

@Composable private fun VaultMark() {
    if (!LocalStyle.current.classic || !LocalStyle.current.motion) { BreathingGlyph(Icons.Outlined.Lock, 96.dp); return }
    val color = Green
    val pulse by rememberInfiniteTransition(label="Shield").animateFloat(.35f,.9f,
        infiniteRepeatable(tween(1950),RepeatMode.Reverse),label="Glow")
    Box(Modifier.size(96.dp),contentAlignment=Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Brush.radialGradient(listOf(color.copy(alpha=.2f*pulse),Color.Transparent)))
            drawCircle(color.copy(alpha=.25f),size.width*.38f,style=Stroke(1.dp.toPx()))
            repeat(48) { i ->
                val a = Math.PI*i/24
                val p = Offset(kotlin.math.cos(a).toFloat(),kotlin.math.sin(a).toFloat())
                drawLine(color.copy(alpha=if(i%6==0)pulse else .22f),center+p*size.width*.42f,
                    center+p*size.width*(if(i%6==0).49f else .45f),1.5.dp.toPx())
            }
        }
        Icon(Icons.Outlined.Lock,null,Modifier.size(34.dp),tint=color)
    }
}

@Composable private fun LockCanvas(
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.()->Unit
) {
    val color=Green
    BoxWithConstraints(Modifier.fillMaxSize().background(Bg)) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.radialGradient(listOf(color.copy(alpha=.095f),Color.Transparent),
                Offset(size.width/2,size.height*.23f),size.width*.8f))
            val grid=28.dp.toPx()
            for(i in 0..(size.width/grid).toInt()) drawLine(color.copy(.034f),Offset(grid*i,0f),Offset(grid*i,size.height))
            for(i in 0..(size.height/grid).toInt()) drawLine(color.copy(.034f),Offset(0f,grid*i),Offset(size.width,grid*i))
        }
        val limit = if (footer != null && maxWidth >= 600.dp) 584.dp else 408.dp
        Column(Modifier.align(Alignment.TopCenter).safeDrawingPadding().imePadding()
            .widthIn(max=limit).fillMaxSize()) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val height=maxHeight
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .heightIn(min=height).padding(horizontal=20.dp,vertical=14.dp),
                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center,content=content)
            }
            footer?.invoke()
        }
    }
}

@Composable private fun waitTime(): Long {
    var wait by remember(AppLock.version){mutableLongStateOf(AppLock.waitSeconds())}
    LaunchedEffect(AppLock.version){while(wait>0){delay(450);wait=AppLock.waitSeconds()}}
    return wait
}

@Composable private fun PinPad(title:String, length:Int, hint:String="", onPin:(String)->Unit) {
    var pin by remember(title,length){mutableStateOf("")}
    val disabled=AppLock.busy
    val wait=waitTime()
    val digits=remember(title,AppLock.version){
        (1..9).toList().plus(0).let{if(AppLock.option("shuffle",false))it.shuffled(java.security.SecureRandom()) else it}
    }
    val haptic=LocalHapticFeedback.current
    val shake=remember { Animatable(0f) }
    val error=AppLock.message
    LaunchedEffect(error) {
        if(error.startsWith("Incorrect")) {
            repeat(3){shake.animateTo(7f,tween(45));shake.animateTo(-7f,tween(45))}
            shake.animateTo(0f,tween(45))
        }
    }
    Text("K A T    /    M O B I L E",fontFamily=MeterFont,color=Green,fontSize=12.sp)
    VaultMark()
    Text(title,fontSize=25.sp,fontWeight=FontWeight.Bold)
    Row(Modifier.padding(vertical=20.dp).offset { IntOffset(shake.value.dp.roundToPx(),0) },horizontalArrangement=Arrangement.spacedBy(14.dp)){
        repeat(length){i->
            Box(Modifier.size(13.dp).border(1.dp,Green.copy(alpha=.72f),CircleShape)
                .background(if(i<pin.length)Green else Color.Transparent,CircleShape))
        }
    }
    Text(when{wait>0->"Try again in "+wait+"s";disabled->AppLock.progress;error.isNotEmpty()->error;else->hint},
        color=if(wait>0 || error.isNotEmpty())MaterialTheme.colorScheme.error else Dim,
        fontSize=13.sp,textAlign=TextAlign.Center)
    Spacer(Modifier.height(16.dp))
    for (r in 0..3) Row(Modifier.widthIn(max=312.dp).fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
        for(col in 0..2){
            val pos=r*3+col
            val digit=when(pos){9->null;10->digits.last();11->null;else->digits[pos]}
            val label=digit?.toString() ?: if(pos==9)"Clear PIN" else "Backspace"
            Surface(onClick={
                if(AppLock.option("haptic"))haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                AppLock.message=""
                if(digit==null)pin=if(pos==9)"" else pin.dropLast(1)
                else {
                    pin+=digit
                    if(pin.length==length){val value=pin;pin="";onPin(value)}
                }
            },enabled=!disabled && wait==0L,shape=RoundedCornerShape(20.dp),
                border=BorderStroke(1.dp,Green.copy(alpha=if(digit==null).05f else .17f)),
                color=if(digit==null)Color.Transparent else Panel,
                modifier=Modifier.weight(1f).padding(vertical=4.dp).height(62.dp).testTag("pad-"+label)){
                Box(contentAlignment=Alignment.Center){
                    if(digit!=null) Text(label,fontSize=25.sp,fontFamily=MeterFont)
                    else Icon(if(pos==9) Icons.Outlined.Clear else Icons.Outlined.Backspace,label,tint=Green)
                }
            }
        }
    }
}

@Composable internal fun VaultUnlock() {
    val activity=LocalContext.current as Activity
    BackHandler { activity.moveTaskToBack(true) }
    var recover by remember{mutableStateOf(false)}
    var retry by remember(AppLock.incomplete){mutableStateOf(false)}
    LockCanvas {
        if(AppLock.incomplete && !AppLock.busy) {
            Text("Protection incomplete",color=MaterialTheme.colorScheme.error,fontWeight=FontWeight.Bold)
            Text("Some files may still be unencrypted. Free up storage if needed. Retry with your PIN to keep the app locked.",
                textAlign=TextAlign.Center,fontSize=14.sp)
            if(!recover) OutlinedButton(onClick={retry=!retry;AppLock.message=""}) {
                Text(if(retry)"Back to unlock" else "Retry encryption")
            }
        }
        if(!recover) {
            val sealing=retry && AppLock.incomplete
            key(sealing) {
                PinPad(if(sealing)"Retry encryption" else "KAT Vault",AppLock.length,
                    if(sealing)"Enter your PIN to encrypt and stay locked" else "Enter your PIN to unlock"){
                    if(sealing) AppLock.retry(it) else AppLock.unlock(it)
                }
            }
            if(AppLock.recoverable) TextButton(onClick={recover=true;AppLock.message=""},enabled=!AppLock.busy){Text("Use recovery code")}
        } else {
            VaultMark()
            Text("Recover access",style=MaterialTheme.typography.headlineSmall)
            Text("Your one-time code removes the PIN on this installation. Set a new PIN afterwards.",textAlign=TextAlign.Center)
            var code by remember{mutableStateOf("")}
            OutlinedTextField(code,{code=it.uppercase().filter{ch->ch in "0123456789ABCDEF"}.take(32)},
                label={Text("Recovery code")},singleLine=true,visualTransformation=PasswordVisualTransformation(),
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
            val wait=waitTime()
            Text(if(wait>0)"Try again in "+wait+"s" else AppLock.message,color=MaterialTheme.colorScheme.error)
            Button(onClick={AppLock.unlock(code,true);code=""},enabled=wait==0L && code.length==32 && !AppLock.busy){Text("Recover and remove PIN")}
            TextButton(onClick={recover=false;AppLock.message=""}){Text("Back to PIN")}
        }
        if(AppLock.busy) LinearProgressIndicator(Modifier.width(170.dp))
        Spacer(Modifier.height(12.dp))
        Text("AES-256-GCM   /   DEVICE KEY",color=Dim,fontFamily=MeterFont,fontSize=11.sp)
    }
}

@Composable internal fun VaultSettings() {
    var open by LocalSecurityPanel.current
    OutlinedButton(onClick={open=true;AppLock.message=""},modifier=Modifier.fillMaxWidth()) {
        Icon(Icons.Outlined.Shield,null,tint=Green)
        Spacer(Modifier.width(10.dp))
        Text("Security & Privacy",modifier=Modifier.weight(1f))
        Text(if(AppLock.enabled)"ON" else "OFF",fontFamily=MeterFont)
    }

}

@Composable private fun VaultPanel(close:()->Unit){
    var phase by remember{mutableStateOf(if(AppLock.enabled)"verify" else "settings")}
    var token by remember{mutableStateOf<Long?>(null)}
    var length by remember{mutableIntStateOf(AppLock.length)}
    var first by remember{mutableStateOf("")}
    var rescue by remember{mutableStateOf<String?>(null)}
    var wantCode by remember{mutableStateOf(true)}
    var details by remember { mutableStateOf(false) }
    var seconds by remember{mutableIntStateOf(AppLock.seconds)}
    var options by remember { mutableStateOf(listOf("screen","secure","recents","haptic","shuffle","private")
        .associateWith{AppLock.option(it,it!="shuffle")}) }
    fun finish(){
        AppLock.setup(first,rescue?.replace("-",""),token) {
            AppLock.options(it,options,seconds)
            first="";rescue=null;close()
        }
    }
    val actions: @Composable () -> Unit = {
        HorizontalDivider(color=Green.copy(alpha=.18f))
        Row(Modifier.fillMaxWidth().background(Bg).padding(horizontal=20.dp,vertical=12.dp),
            horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
            val button=Modifier.weight(1f).heightIn(min=52.dp)
            OutlinedButton(onClick=close,enabled=!AppLock.busy,modifier=button.testTag("vault-cancel")) { Text("Cancel") }
            Button(onClick={
                if(AppLock.enabled) { AppLock.options(requireNotNull(token),options,seconds);close() }
                else phase="create"
            },enabled=!AppLock.busy,modifier=button.testTag("vault-primary")) {
                Text(if(AppLock.enabled) "Save settings" else "Set PIN",textAlign=TextAlign.Center)
            }
        }
    }
    key(phase) {
    LockCanvas(footer=if(phase=="settings") actions else null) {
        when(phase){
            "verify" -> PinPad("Security & Privacy",AppLock.length,"Confirm your PIN"){value->
                AppLock.authorize(value){token=it;phase="settings"}
            }
            "create" -> PinPad("Create PIN",length,"Use a PIN you do not use elsewhere"){first=it;phase="confirm"}
            "confirm" -> PinPad("Confirm PIN",length,"Enter the same PIN again"){
                if(it!=first){first="";phase="create";AppLock.message="PINs did not match"}
                else if(wantCode && !AppLock.enabled){rescue=PinEnvelope.recoveryCode();phase="recovery"}
                else finish()
            }
            "recovery" -> {
                VaultMark()
                Text("Save this recovery code",style=MaterialTheme.typography.titleLarge)
                Text("Write it down offline. Anyone with it can remove your PIN. This code works only on this installation and will not be shown again.",color=Dim)
                Text(rescue.orEmpty().chunked(20).joinToString("\n"),fontFamily=MeterFont,color=Green,fontSize=20.sp,modifier=Modifier.padding(vertical=24.dp))
                Button(onClick={finish()},enabled=!AppLock.busy){Text("I saved it · Enable lock")}
                if(AppLock.message.isNotBlank())Text(AppLock.message)
            }
            "disable" -> {
                Text("Remove app lock?",style=MaterialTheme.typography.titleLarge)
                Text("Your data will stay on this phone. The recovery code and PIN will stop working.")
                Button(onClick={AppLock.disable(requireNotNull(token));close()}){Text("Remove PIN")}
            }
            else -> {
                Text("K A T    /    V A U L T",color=Green,fontFamily=MeterFont)
                VaultMark()
                Text("Security & Privacy",style=MaterialTheme.typography.headlineSmall)
                Text(if(AppLock.enabled)"PIN active · "+AppLock.length+" digits" else "Lock your KAT Mobile",color=Green)
                Spacer(Modifier.height(12.dp))
                if(AppLock.enabled) {
                    Surface(shape=RoundedCornerShape(16.dp),color=Panel,modifier=Modifier.fillMaxWidth()){
                        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                            Text("SECURITY STATUS",fontFamily=MeterFont,fontSize=12.sp,color=Green)
                            Text("Android Keystore   ·   AES-256-GCM",fontSize=13.sp)
                            Text("Recovery code   ·   "+if(AppLock.recoverable)"Set" else "Off",fontSize=13.sp)
                            Text("Files   ·   Open until next lock",fontSize=13.sp)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Text("Locking stops RX and encrypts private files. Exports stay outside the vault.",
                    fontSize=13.sp,color=Dim,textAlign=TextAlign.Center)
                TextButton(onClick={details=!details}) { Text(if(details)"Hide details" else "How it works") }
                if(details) {
                    Text("Your session, signal library, private recordings and selected settings are open while you use KAT. Keep space free and let encryption finish. If interrupted, check the warning and retry.",
                        fontSize=13.sp,color=Dim)
                    Spacer(Modifier.height(12.dp))
                }
                Text(if(AppLock.enabled)"New PIN length · applies with Change PIN" else "PIN length")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    listOf(4,6,8).forEach{n-> FilterChip(length==n,{length=n},label={Text("$n digits")})}
                }
                if(length==4)Text("A 6 or 8 digit PIN is stronger.",color=Cyan)
                if(!AppLock.enabled)Toggle("One-time recovery code",wantCode,true){wantCode=it}
                if(!AppLock.enabled && !wantCode)Text("Without your PIN there is no recovery.",color=MaterialTheme.colorScheme.error)
                Text("Lock after leaving KAT",fontWeight=FontWeight.Bold)
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                    mapOf(0 to "Now",30 to "30s",60 to "1m",300 to "5m",900 to "15m").forEach{(n,label)->
                        FilterChip(seconds==n,{seconds=n},label={Text(label)})
                    }
                }
                mapOf("screen" to "Lock on screen off","shuffle" to "Shuffle keypad","haptic" to "Key vibration",
                    "secure" to "Block screenshots","recents" to "Hide recent preview","private" to "Private notifications").forEach{(k,label)->
                    Toggle(label,options.getValue(k),true){options=options+(k to it)}
                }
                if(details) Text("Choosing a file to import or export does not lock KAT: the vault stays open behind the file picker for 5 minutes, or for the time above if that is longer. Lock on screen off still applies.",fontSize=12.sp,color=Dim)
                if(details) Text("Wrong PIN delays after 3, 5 and 10 attempts are 30 seconds, 5 minutes and 30 minutes. No data is erased.",fontSize=12.sp,color=Dim)
                if(AppLock.enabled){
                    OutlinedButton(onClick={phase="create"}){Text("Change PIN")}
                    TextButton(onClick={phase="disable"}){Text("Disable lock")}
                }
            }
        }
        if(phase!="settings") TextButton(onClick=close,enabled=!AppLock.busy){Text("Cancel")}
    }
    }
}
