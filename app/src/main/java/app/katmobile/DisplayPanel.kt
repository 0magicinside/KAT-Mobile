package app.katmobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

// A single silhouette follows the selected theme across the menu and navigation.
@Composable internal fun Emblem(symbol: ImageVector, label: String?, size: Dp, tint: Color) {
    val name = LocalLook.current.theme
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val u = this.size.minDimension / 32
            val pen = Stroke(1.6f*u, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val contour = Path()
            when (name) {
                "Orbit", "Ghost" -> {
                    contour.moveTo(4*u,17*u); contour.lineTo(4*u,3*u)
                    contour.lineTo(11*u,7*u); contour.lineTo(21*u,7*u)
                    contour.lineTo(28*u,3*u); contour.lineTo(28*u,17*u)
                    contour.cubicTo(28*u,33*u,4*u,33*u,4*u,17*u)
                }
                "Ember", "Crimson", "Amber" -> {
                    contour.moveTo(2*u,4*u); contour.lineTo(16*u,7*u)
                    contour.lineTo(30*u,4*u); contour.lineTo(27*u,22*u)
                    contour.lineTo(16*u,30*u); contour.lineTo(5*u,22*u)
                    contour.close()
                }
                else -> {
                    contour.addRoundRect(RoundRect(Rect(3*u,6*u,29*u,28*u),CornerRadius(5*u)))
                    contour.moveTo(16*u,2*u); contour.lineTo(16*u,6*u)
                    contour.moveTo(u,15*u); contour.lineTo(3*u,15*u)
                    contour.moveTo(29*u,15*u); contour.lineTo(31*u,15*u)
                }
            }
            drawPath(contour, tint.copy(alpha=.08f))
            drawPath(contour, tint, style=pen)
        }
        Icon(symbol, label, Modifier.offset(y=size*.035f).size(size*.46f), tint=tint)
    }
}

@Composable private fun MenuLink(title:String, detail:String, icon:ImageVector, action:()->Unit) {
    val shape = RoundedCornerShape((LocalLook.current.skin?.radius ?: 16).dp)
    Surface(onClick=action, shape=shape, color=Panel, border=BorderStroke(1.dp, Green.copy(alpha=.18f))) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(14.dp)) {
            Emblem(icon,null,40.dp,Green)
            Column(Modifier.weight(1f)) {
                Text(title, style=MaterialTheme.typography.titleMedium)
                Text(detail, fontSize=13.sp, color=Dim)
            }
            Icon(Icons.Rounded.ChevronRight,null,tint=Cyan)
        }
    }
}

@Composable internal fun DisplayPanel(work:Workspace, receiver:Boolean, saver:Boolean,
    setSaver:(Boolean)->Unit,onFocus:()->Unit,onLock:()->Unit,close:()->Unit) {
    var page by rememberSaveable { mutableStateOf("") }
    val p = LocalLook.current
    val update = LocalUpdate.current
    val context = LocalContext.current
    val style = LocalStyle.current
    val back: () -> Unit = {
        when(page) {
            "" -> close()
            "Custom colors","Signal colors" -> page = "Look & feel"
            else -> page = ""
        }
    }
    // Wrap-content dialogs can measure against the full display on Android 15+.
    // Cap the entire panel to the activity's usable area before scrolling its body.
    BoxWithConstraints(Modifier.safeDrawingPadding()) {
        val panelBounds = Modifier.sizeIn(maxWidth = maxWidth, maxHeight = maxHeight)
        Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(panelBounds.imePadding().padding(12.dp).widthIn(max=490.dp).fillMaxWidth(),
                shape=RoundedCornerShape((p.skin?.radius ?: 22).dp), color=Bg,
                contentColor=MaterialTheme.colorScheme.onBackground, border=BorderStroke(1.dp,Green.copy(alpha=.32f))) {
                Column(Modifier.padding(16.dp), verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        if (page.isNotEmpty()) IconButton(back) { Icon(Icons.Rounded.ChevronLeft,"Back",tint=Green) }
                        Text(page.ifEmpty { "Display & alerts" }, Modifier.weight(1f), style=MaterialTheme.typography.titleLarge)
                        if (page.endsWith("colors")) {
                            IconButton(close) { Icon(Icons.Rounded.Close,"Close",tint=MaterialTheme.colorScheme.onBackground) }
                        } else TextButton(close) { Text("Done",color=MaterialTheme.colorScheme.onBackground) }
                    }
                    key(page) {
                        Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()),
                            verticalArrangement=Arrangement.spacedBy(10.dp)) {
                            when(page) {
                                "" -> {
                                    MenuLink("Look & feel",p.theme,Icons.Rounded.Palette) {page="Look & feel"}
                                    MenuLink("Cards",if(receiver) work.receiver + if(work.focus) " · Focus" else " · Dashboard"
                                        else "Layout & shortcuts",Icons.Rounded.Dashboard) {page="Cards"}
                                    MenuLink("Alerts",when {
                                        p.muted -> "Muted"
                                        p.sound && p.vibration -> "Sound & vibration"
                                        p.sound -> "Sound"
                                        p.vibration -> "Vibration"
                                        else -> "Silent"
                                    },Icons.Rounded.NotificationsActive) {page="Alerts"}
                                    if(receiver) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onFocus,Modifier.weight(1f),contentPadding=PaddingValues(8.dp)) {
                                            Icon(Icons.Rounded.Fullscreen,null); Text(if(work.focus) "Exit focus" else "Focus")
                                        }
                                        OutlinedButton(onLock,Modifier.weight(1f),contentPadding=PaddingValues(8.dp)) {
                                            Icon(Icons.Rounded.TouchApp,null); Text("Touch lock")
                                        }
                                    }
                                }
                                "Look & feel" -> {
                                    StudioPicker { page = "Custom colors" }
                                    MoreOptions("Fine tune") {
                                        Toggle("Reduce motion",style.reduced,true,style::reduce)
                                        Choice("Waterfall palette",p.palette,listOf("Ocean","Ember","Phosphor"),true){update(p.copy(palette=it))}
                                        OutlinedButton({page="Signal colors"},Modifier.fillMaxWidth()) { Text("Signal colors") }
                                    }
                                }
                                "Custom colors" -> PaletteEditor(false)
                                "Signal colors" -> PaletteEditor(true)
                                "Cards" -> {
                                    if(receiver) {
                                        val deck = work.deck
                                        Text("Hold the top of a card, then drag to move it. Pull its lower right corner to resize.",color=Dim)
                                        Toggle("Lock layout",deck.locked,true){work.save(deck.copy(locked=it))}
                                        if(work.receiver!="Flipper") Toggle("Display Power Saver",saver,true,setSaver)
                                        MoreOptions("Visible cards") {
                                            deck.order.filter { it != Tile.Radio }.forEach { tile ->
                                                Toggle(tile.title,tile in deck.visible,!deck.locked){work.save(deck.toggle(tile))}
                                            }
                                        }
                                        var reset by remember { mutableStateOf(false) }
                                        if (reset) AlertDialog(onDismissRequest={reset=false},title={Text("Reset this layout?")},
                                            text={Text("Restore card order, sizes and visibility for this screen only.")},
                                            confirmButton={TextButton({work.save(work.default);reset=false}){Text("Reset")}},
                                            dismissButton={TextButton({reset=false}){Text("Cancel")}})
                                        TextButton({reset=true},enabled=!deck.locked){Text("Reset layout")}
                                    }
                                    MoreOptions("Shortcuts") { ShortcutEditor() }
                                    MoreOptions("Signal lists") {
                                        Toggle("Group by protocol",p.groups,true){update(p.copy(groups=it))}
                                        Choice("Receive layout",p.layout,listOf("Auto","One column","Two columns"),true){update(p.copy(layout=it))}
                                        Choice("Receive limit",p.home.toString(),listOf("3","6","10","20","50"),true){update(p.copy(home=it.toInt()))}
                                        Choice("Signals layout",p.signalsLayout,listOf("Follow Receive","Stacked cards","Two columns","Compact list"),true){update(p.copy(signalsLayout=it))}
                                        Choice("Signals limit",p.signals.toString(),listOf("10","25","50","100","250","500"),true){update(p.copy(signals=it.toInt()))}
                                    }
                                }
                                "Alerts" -> {
                                    Toggle("Mute all",p.muted,true){update(p.copy(muted=it))}
                                    Toggle("Detection sound",p.sound,!p.muted){update(p.copy(sound=it))}
                                    Toggle("Detection vibration",p.vibration,!p.muted){update(p.copy(vibration=it))}
                                    Toggle("New protocols only",p.unique,!p.muted){update(p.copy(unique=it))}
                                    Button({alertSignal(context,p)},enabled=!p.muted&&(p.sound||p.vibration)){Text("Test alert")}
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun MoreOptions(title:String, content:@Composable ()->Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    OutlinedButton({expanded=!expanded}, Modifier.fillMaxWidth()) {
        Text(title,Modifier.weight(1f))
        Icon(if(expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null)
    }
    if(expanded) content()
}

@Composable internal fun BrandHeader(active: Boolean, modifier: Modifier) {
    BoxWithConstraints(modifier) {
        val version = BuildConfig.VERSION_NAME.substringBefore('-')
        val available = maxWidth.value / androidx.compose.ui.platform.LocalDensity.current.fontScale
        val compact = available < 220
        val wrap = available < 174
        val radius = (LocalLook.current.skin?.radius ?: 14).coerceIn(4,12)
        val badge: @Composable () -> Unit = {
            val shape = RoundedCornerShape(radius.dp)
            Text("v$version", fontFamily=MeterFont, color=Green, maxLines=1,
                fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold,
                fontSize=if(compact) 10.sp else 11.sp, lineHeight=14.sp,
                modifier=Modifier.background(Green.copy(alpha=.105f),shape)
                    .border(1.dp,Green.copy(alpha=.36f),shape)
                    .padding(horizontal=7.dp,vertical=2.dp))
        }
        Column(verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("KAT",color=Green,fontFamily=DisplayFont,fontSize=if(compact) 18.sp else 22.sp,
                    fontWeight=androidx.compose.ui.text.font.FontWeight.Black)
                ActivityDot(active)
                Text("MOBILE",fontFamily=DisplayFont,fontSize=if(compact) 14.sp else 18.sp,
                    letterSpacing=1.sp, maxLines=1, color=MaterialTheme.colorScheme.onSurface)
                if (!wrap) {
                    Spacer(Modifier.width(8.dp))
                    badge()
                }
            }
            if(wrap) badge()
            else Text("coded by AcidCooKie",fontSize=10.sp,lineHeight=13.sp,color=Dim,fontFamily=MeterFont,maxLines=1)
        }
    }
}
