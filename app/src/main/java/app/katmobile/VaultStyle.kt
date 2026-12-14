package app.katmobile

import android.content.Context
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.sharp.GraphicEq as SharpGraphicEq
import androidx.compose.material.icons.sharp.Sensors as SharpSensors
import androidx.compose.material.icons.sharp.CloudQueue as SharpCloudQueue
import androidx.compose.material.icons.sharp.ListAlt as SharpListAlt
import androidx.compose.material.icons.sharp.FolderOpen as SharpFolderOpen
import androidx.compose.material.icons.sharp.Tune as SharpTune
import androidx.compose.material.icons.sharp.AutoAwesome as SharpAutoAwesome
import androidx.compose.material.icons.sharp.Lock as SharpLock
import androidx.compose.material.icons.sharp.VolumeOff as SharpVolumeOff
import androidx.compose.material.icons.sharp.VolumeUp as SharpVolumeUp
import androidx.compose.material.icons.filled.GraphicEq as FilledGraphicEq
import androidx.compose.material.icons.filled.Sensors as FilledSensors
import androidx.compose.material.icons.filled.CloudQueue as FilledCloudQueue
import androidx.compose.material.icons.filled.ListAlt as FilledListAlt
import androidx.compose.material.icons.filled.FolderOpen as FilledFolderOpen
import androidx.compose.material.icons.filled.Tune as FilledTune
import androidx.compose.material.icons.filled.AutoAwesome as FilledAutoAwesome
import androidx.compose.material.icons.filled.Lock as FilledLock
import androidx.compose.material.icons.filled.VolumeOff as FilledVolumeOff
import androidx.compose.material.icons.filled.VolumeUp as FilledVolumeUp
import androidx.compose.material.icons.rounded.GraphicEq as RoundedGraphicEq
import androidx.compose.material.icons.rounded.Sensors as RoundedSensors
import androidx.compose.material.icons.rounded.CloudQueue as RoundedCloudQueue
import androidx.compose.material.icons.rounded.ListAlt as RoundedListAlt
import androidx.compose.material.icons.rounded.FolderOpen as RoundedFolderOpen
import androidx.compose.material.icons.rounded.Tune as RoundedTune
import androidx.compose.material.icons.rounded.AutoAwesome as RoundedAutoAwesome
import androidx.compose.material.icons.rounded.Lock as RoundedLock
import androidx.compose.material.icons.rounded.VolumeOff as RoundedVolumeOff
import androidx.compose.material.icons.rounded.VolumeUp as RoundedVolumeUp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal enum class Finish(val title: String) {
    Cyber("Cyber"), Oled("AMOLED"), Minimal("Minimal"), Classic("Classic")
}

@Stable
internal class DisplayStyle(context: Context) {
    private val prefs = context.getSharedPreferences("kat_visual_style", Context.MODE_PRIVATE)
    var finish by mutableStateOf(Finish.entries.find { it.name == prefs.getString("finish", null) } ?: Finish.Cyber)
        private set
    var reduced by mutableStateOf(prefs.getBoolean("reduce", false))
        private set
    val classic get() = finish == Finish.Classic
    val motion get() = !reduced && finish != Finish.Minimal

    fun select(option: Finish) {
        finish = option
        prefs.edit().putString("finish", option.name).apply()
    }
    fun reduce(value: Boolean) {
        reduced = value
        prefs.edit().putBoolean("reduce", value).apply()
    }
}

internal val LocalStyle = staticCompositionLocalOf<DisplayStyle> { error("Missing visual style") }

@Composable internal fun StylePicker() {
    val style = LocalStyle.current
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Interface style", style = MaterialTheme.typography.titleMedium)
        val columns = if (LocalConfiguration.current.fontScale > 1.35f || LocalConfiguration.current.screenWidthDp < 340) 1 else 2
        Finish.entries.chunked(columns).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { option ->
                    val selected = option == style.finish
                    val shape = RoundedCornerShape(if (option == Finish.Classic) 6.dp else 14.dp)
                    val tint = if (selected) Green else Dim
                    Column(Modifier.weight(1f).background(if (option == Finish.Oled) Color.Black else Bg, shape)
                        .border(1.dp, tint.copy(alpha = if (selected) .85f else .26f), shape)
                        .selectable(selected, role = Role.RadioButton) { style.select(option) }.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(when (option) {
                                Finish.Cyber -> Icons.Outlined.AutoAwesome
                                Finish.Oled -> Icons.Outlined.DarkMode
                                Finish.Minimal -> Icons.Outlined.Remove
                                Finish.Classic -> Icons.Outlined.GridView
                            }, null, Modifier.size(20.dp), tint = tint)
                            Spacer(Modifier.weight(1f))
                            if (selected) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = Green)
                        }
                        Text(option.title, color = if (option == Finish.Oled) Color.White else MaterialTheme.colorScheme.onBackground,
                            fontSize = 15.sp, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Toggle("Reduce motion", style.reduced, true, style::reduce)
        HorizontalDivider(color = Dim.copy(alpha = .2f))
    }
}

// Cache the grid, brushes and paths until the size or palette changes.
@Composable internal fun Modifier.vaultBackdrop(): Modifier {
    if (LocalStyle.current.finish != Finish.Cyber) return this
    val tone = Green
    return drawWithCache {
        val step = 32.dp.toPx()
        val grid = Path().apply {
            var x = 0f
            while (x < size.width) { moveTo(x, 0f); lineTo(x, size.height); x += step }
            var y = 0f
            while (y < size.height) { moveTo(0f, y); lineTo(size.width, y); y += step }
        }
        val wash = Brush.radialGradient(listOf(tone.copy(alpha=.095f), Color.Transparent),
            center = Offset(size.width*.12f, 0f), radius = 340.dp.toPx())
        onDrawBehind {
            drawRect(wash)
            drawPath(grid, tone.copy(alpha=.037f), style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
        }
    }
}

@Composable internal fun Modifier.vaultSurface(): Modifier {
    val finish = LocalStyle.current.finish
    if (finish == Finish.Classic) return background(Panel, RoundedCornerShape(6.dp))
    val shape = RoundedCornerShape(if (finish == Finish.Minimal) 12.dp else 19.dp)
    val fill = if (finish == Finish.Cyber) lerp(Panel, Green, .026f) else Panel
    return background(Brush.verticalGradient(listOf(fill,Panel)), shape)
        .border(1.dp, Dim.copy(alpha=if (finish == Finish.Oled) .26f else .15f), shape)
}

@Composable internal fun BreathingGlyph(icon: ImageVector, diameter: Dp) {
    val style = LocalStyle.current
    val tone = Green
    val animated = style.motion && style.finish == Finish.Cyber
    val phase = if (animated) rememberInfiniteTransition(label="Emblem").animateFloat(
        .34f, .98f, infiniteRepeatable(tween(1950), RepeatMode.Reverse),label="Halo") else null
    Box(Modifier.size(diameter),contentAlignment=Alignment.Center) {
        if (style.finish != Finish.Minimal) Canvas(Modifier.fillMaxSize()) {
            val glow = phase?.value ?: .72f
            val r = size.minDimension / 2f
            if (animated) drawCircle(Brush.radialGradient(listOf(tone.copy(alpha=.18f*glow),Color.Transparent)))
            drawCircle(tone.copy(alpha=.26f), r*.76f, style=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            repeat(48) { n ->
                val angle = PI * n / 24
                val delta = Offset(cos(angle).toFloat(),sin(angle).toFloat())
                val major = n % 6 == 0
                drawLine(tone.copy(alpha=if(major)glow else .22f),center+delta*(r*.84f),
                    center+delta*(r*if(major).99f else .91f),if(major)1.6.dp.toPx() else 1.dp.toPx())
            }
        }
        Icon(themedIcon(icon),null,Modifier.size(diameter*.40f),tint=tone)
    }
}

@Composable internal fun VaultHeading(title:String, subtitle:String, icon:ImageVector) {
    val wide = LocalConfiguration.current.screenWidthDp >= 700
    Row(Modifier.fillMaxWidth().padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(15.dp)) {
        BreathingGlyph(icon, if(wide) 80.dp else 62.dp)
        Column(Modifier.weight(1f)) {
            Text(title,fontSize=if(wide) 34.sp else 29.sp,lineHeight=36.sp,
                fontFamily=DisplayFont,fontWeight=FontWeight.SemiBold)
            Text(subtitle,fontSize=13.sp,color=Dim)
        }
    }
}

@Composable internal fun VaultSection(title:String, modifier: Modifier, content:@Composable ColumnScope.()->Unit) {
    val minimal = LocalStyle.current.finish == Finish.Minimal
    Column(modifier.fillMaxWidth().vaultSurface().padding(horizontal=15.dp,vertical=13.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
            val accent = Green
            if(!minimal) Canvas(Modifier.size(14.dp)) {
                drawCircle(accent.copy(alpha=.27f),style=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                drawCircle(accent, radius = 2.5.dp.toPx())
            }
            Text(title,color=Cyan,fontSize=12.sp,lineHeight=17.sp,letterSpacing=.9.sp,
                fontFamily=MeterFont,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
            if (!minimal) Spacer(Modifier.width(24.dp).height(2.dp).background(Green.copy(alpha=.55f)))
        }
        HorizontalDivider(color=Dim.copy(alpha=.14f))
        content()
    }
}

@Composable internal fun StyleFilter(names:List<String>, active:String, change:(String)->Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement=Arrangement.spacedBy(7.dp)) {
        names.forEach { name ->
            FilterChip(selected=name==active,onClick={change(name)},label={Text(name)},
                shape=RoundedCornerShape(12.dp),colors=FilterChipDefaults.filterChipColors(
                    selectedContainerColor=Green.copy(alpha=.16f),selectedLabelColor=Green))
        }
    }
}


@Composable internal fun Modifier.vaultHeader(): Modifier {
    val finish = LocalStyle.current.finish
    if (finish == Finish.Classic) return padding(vertical=16.dp)
    val shape = RoundedCornerShape(if (finish == Finish.Minimal) 10.dp else 18.dp)
    val surface = if (finish == Finish.Oled) Color.Black else Panel
    val start = if (finish == Finish.Cyber) lerp(surface, Green, .11f) else surface
    return padding(vertical=7.dp)
        .background(Brush.horizontalGradient(listOf(start,surface)),shape)
        .border(1.dp,Green.copy(alpha=if(finish==Finish.Minimal) .09f else .24f),shape)
        .padding(start=10.dp,end=3.dp,top=5.dp,bottom=5.dp)
}

@Composable internal fun Modifier.vaultTuneIcon(): Modifier {
    if (LocalStyle.current.classic) return this
    return size(36.dp).background(Green.copy(alpha=.11f),RoundedCornerShape(12.dp)).padding(7.dp)
}

@Composable internal fun VaultNavigation(content: @Composable RowScope.() -> Unit) {
    val style = LocalStyle.current
    if (style.classic) {
        NavigationBar(containerColor=Bg,content=content)
        return
    }
    val screen = LocalConfiguration.current
    val cell = maxOf(48f, 44f * screen.fontScale)
    val narrow = screen.screenWidthDp < 7 * cell + 12
    val surface = if (style.finish == Finish.Oled) Color.Black else Panel
    Column(Modifier.fillMaxWidth().background(surface).navigationBarsPadding()) {
        HorizontalDivider(color=Green.copy(alpha=.19f))
        Row(Modifier.fillMaxWidth()
            .then(if(narrow) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
            .padding(horizontal=6.dp,vertical=6.dp).selectableGroup(),content=content)
    }
}

@Composable internal fun RowScope.VaultTab(name:String, glyph:ImageVector, selected:Boolean,
    onClick:()->Unit, enabled:Boolean) {
    val style = LocalStyle.current
    if (style.classic) {
        NavigationBarItem(selected=selected,onClick=onClick,enabled=enabled,
            icon={Icon(glyph,name)},label={Text(name,fontSize=10.sp,maxLines=1,softWrap=false)},
            colors=NavigationBarItemDefaults.colors(indicatorColor=Green.copy(alpha=.15f),selectedIconColor=Green))
        return
    }
    val screen = LocalConfiguration.current
    val cell = maxOf(48f,44f * screen.fontScale)
    val narrow = screen.screenWidthDp < 7 * cell + 12
    val shape = RoundedCornerShape(if(style.finish==Finish.Minimal) 7.dp else 14.dp)
    val accent = Green
    val tint = when { !enabled -> Dim.copy(alpha=.45f); selected -> accent; else -> Dim }
    val alpha by animateFloatAsState(if(selected) 1f else 0f,
        animationSpec=tween(if(style.motion) 170 else 0),label="Tab highlight")
    val size = if(narrow) Modifier.width(cell.dp) else Modifier.weight(1f)
    Column(size.padding(horizontal=1.dp).clip(shape)
        .background(Brush.verticalGradient(listOf(accent.copy(alpha=.19f*alpha),accent.copy(alpha=.055f*alpha))))
        .border(1.dp,accent.copy(alpha=.42f*alpha),shape)
        .selectable(selected=selected,enabled=enabled,role=Role.Tab,onClick=onClick)
        .padding(vertical=7.dp),horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Icon(themedIcon(glyph),name,Modifier.size(22.dp),tint=tint)
        Text(name,color=tint,fontFamily=DisplayFont,fontWeight=FontWeight.SemiBold,
            fontSize=if(screen.screenWidthDp>=600) 12.sp else 10.sp,
            lineHeight=14.sp,letterSpacing=0.sp,maxLines=1,softWrap=false)
    }
}

@Composable internal fun themedIcon(original: ImageVector): ImageVector {
    val finish = LocalStyle.current.finish
    if (finish == Finish.Classic) return original
    return remember(original, finish) {
        fun choose(angular: ImageVector, solid: ImageVector, soft: ImageVector) = when(finish) {
            Finish.Cyber -> angular
            Finish.Oled -> solid
            Finish.Minimal -> soft
            Finish.Classic -> original
        }
        when (original) {
            Icons.Outlined.GraphicEq -> choose(Icons.Sharp.SharpGraphicEq, Icons.Filled.FilledGraphicEq, Icons.Rounded.RoundedGraphicEq)
            Icons.Outlined.Sensors -> choose(Icons.Sharp.SharpSensors, Icons.Filled.FilledSensors, Icons.Rounded.RoundedSensors)
            Icons.Outlined.CloudQueue -> choose(Icons.Sharp.SharpCloudQueue, Icons.Filled.FilledCloudQueue, Icons.Rounded.RoundedCloudQueue)
            Icons.Outlined.ListAlt -> choose(Icons.Sharp.SharpListAlt, Icons.Filled.FilledListAlt, Icons.Rounded.RoundedListAlt)
            Icons.Outlined.FolderOpen -> choose(Icons.Sharp.SharpFolderOpen, Icons.Filled.FilledFolderOpen, Icons.Rounded.RoundedFolderOpen)
            Icons.Outlined.Tune -> choose(Icons.Sharp.SharpTune, Icons.Filled.FilledTune, Icons.Rounded.RoundedTune)
            Icons.Outlined.AutoAwesome -> choose(Icons.Sharp.SharpAutoAwesome, Icons.Filled.FilledAutoAwesome, Icons.Rounded.RoundedAutoAwesome)
            Icons.Outlined.Lock -> choose(Icons.Sharp.SharpLock, Icons.Filled.FilledLock, Icons.Rounded.RoundedLock)
            Icons.Outlined.VolumeOff -> choose(Icons.Sharp.SharpVolumeOff, Icons.Filled.FilledVolumeOff, Icons.Rounded.RoundedVolumeOff)
            Icons.Outlined.VolumeUp -> choose(Icons.Sharp.SharpVolumeUp, Icons.Filled.FilledVolumeUp, Icons.Rounded.RoundedVolumeUp)
            else -> original
        }
    }
}
