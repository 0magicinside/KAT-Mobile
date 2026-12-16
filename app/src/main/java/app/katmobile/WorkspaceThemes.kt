package app.katmobile

import android.content.Intent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import androidx.core.content.edit

internal data class WorkspaceTheme(
    val name: String, val base: String, val panel: String, val accent: String,
    val secondary: String, val radius: Int, val palette: String, val mono: Boolean = false
)

internal val studioThemes = listOf(
    WorkspaceTheme("Vector", "030B12", "0B1C29", "46FFCB", "50CBFF", 8, "Phosphor", true),
    WorkspaceTheme("Orbit", "100C20", "211932", "C4A4FF", "FF89CE", 26, "Ocean"),
    WorkspaceTheme("Ember", "110F0D", "231B17", "FFAA53", "FF7655", 5, "Ember"),
    WorkspaceTheme("Crimson", "11060C", "29131A", "FF677F", "FFB49D", 1, "Ember", true),
    WorkspaceTheme("Ghost", "101720", "1B2632", "DAF5FF", "82BCFF", 14, "Ocean"),
    WorkspaceTheme("Amber", "100C03", "241B08", "FFD16A", "FFAC44", 4, "Ember", true),
    WorkspaceTheme("Arctic", "061328", "102641", "75D5FF", "A6B8FF", 18, "Ocean"),
    WorkspaceTheme("Stealth", "000000", "080A0B", "DADFE1", "94CDBE", 10, "Phosphor")
)
internal val Appearance.skin get() = studioThemes.find { it.name == theme }

private val shield = GenericShape { size, _ ->
    val w = size.width
    val h = size.height
    moveTo(.5f*w, 0f)
    lineTo(.96f*w, .14f*h)
    cubicTo(.96f*w, .62f*h, .9f*w, .82f*h, .5f*w, h)
    cubicTo(.1f*w, .82f*h, .04f*w, .62f*h, .04f*w, .14f*h)
    close()
}

private val crystal = GenericShape { size, _ ->
    val w = size.width
    val h = size.height
    moveTo(.5f*w, 0f)
    lineTo(.95f*w, .24f*h)
    lineTo(.95f*w, .76f*h)
    lineTo(.5f*w, h)
    lineTo(.05f*w, .76f*h)
    lineTo(.05f*w, .24f*h)
    close()
}

private fun avatarShape(name: String) = when (name) {
    "Vector" -> CutCornerShape(4.dp, 14.dp, 4.dp, 14.dp)
    "Ember" -> RoundedCornerShape(50, 10, 50, 50)
    "Crimson" -> shield
    "Ghost" -> RoundedCornerShape(50, 50, 18, 18)
    "Amber" -> CutCornerShape(29)
    "Arctic" -> crystal
    "Stealth" -> CutCornerShape(0, 32, 0, 32)
    "Original" -> RoundedCornerShape(32)
    "Classic" -> RoundedCornerShape(12)
    "Nightveil" -> RoundedCornerShape(50, 8, 50, 8)
    else -> CircleShape
}

@Composable
private fun ThemeAvatar(theme: WorkspaceTheme, active: Boolean, modifier: Modifier, select: () -> Unit) {
    val icon = when (theme.name) {
        "Vector" -> Icons.Rounded.Navigation
        "Orbit" -> Icons.Rounded.RocketLaunch
        "Ember" -> Icons.Rounded.LocalFireDepartment
        "Crimson" -> Icons.Rounded.Bolt
        "Ghost" -> Icons.Rounded.SmartToy
        "Amber" -> Icons.Rounded.WbSunny
        "Arctic" -> Icons.Rounded.AcUnit
        "Stealth" -> Icons.Rounded.VisibilityOff
        "Original" -> Icons.Rounded.GraphicEq
        "Classic" -> Icons.Rounded.Radio
        "Nightveil" -> Icons.Rounded.Nightlight
        else -> Icons.Rounded.Palette
    }
    val silhouette = avatarShape(theme.name)
    val ink = hex(theme.accent)
    val panel = hex(theme.panel)
    val label = MaterialTheme.colorScheme.onBackground
    val mark = if (ink.luminance() > .35f) Color.Black else Color.White
    Column(modifier.testTag("preview-" + theme.name).clip(RoundedCornerShape(14.dp))
        .selectable(active, role = Role.RadioButton, onClick = select).padding(vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(46.dp), contentAlignment = Alignment.Center) {
            val fill = Brush.linearGradient(listOf(lerp(panel, ink, .26f), panel, hex(theme.base)))
            Box(Modifier.fillMaxSize().border(if (active) 2.dp else 1.dp,
                if (active) ink else ink.copy(alpha = .42f), silhouette)
                .padding(if (active) 4.dp else 1.dp).background(fill, silhouette),
                contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(24.dp), tint = ink)
            }
            if (active) Icon(Icons.Rounded.Check, null, Modifier.align(Alignment.BottomEnd)
                .size(16.dp).background(ink, CircleShape).padding(2.dp), tint = mark)
        }
        Text(theme.name, color = if (active) Green else label, fontSize = 12.sp, lineHeight = 16.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
    }
}

@Composable
internal fun StudioPicker(openCustom: () -> Unit) {
    val look = LocalLook.current
    val update = LocalUpdate.current
    val context = LocalContext.current
    val style = LocalStyle.current
    val options = studioThemes + listOf(
        WorkspaceTheme("Original","070D10","101C23","60EBA9","65CFFF",18,"Ocean"),
        WorkspaceTheme("Classic","070D10","101C23","60EBA9","65CFFF",6,"Ocean"),
        WorkspaceTheme("Nightveil","080C0A","151C18","B6D998","B6D998",12,"Phosphor"),
        WorkspaceTheme("Custom",look.background,look.surface,look.accent,look.accent,14,look.palette)
    )
    val skin = options.find { it.name == look.theme } ?: options.first()
    val choice = skin.name
    val shape = RoundedCornerShape(skin.radius.dp)
    val accent = hex(skin.accent)
    val secondary = hex(skin.secondary)
    val face = if (skin.mono) FontFamily.Monospace else FontFamily.SansSerif
    Column(Modifier.fillMaxWidth().background(hex(skin.base), shape)
        .border(1.dp, accent.copy(alpha = .45f), shape).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("●  $choice", color = accent, fontFamily = face, fontSize = 18.sp, modifier = Modifier.weight(1f))
            Text("ACTIVE", color = secondary, fontSize = 10.sp, fontFamily = MeterFont)
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().background(hex(skin.panel), shape).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("433.920 MHz", color = if (hex(skin.panel).luminance() > .35f) Color.Black else Color.White, fontFamily = face, fontSize = 15.sp)
            Canvas(Modifier.weight(1f).padding(start = 10.dp).height(28.dp)) {
                val points = listOf(37,34,38,33,31,24,32,30,9,4,25,28,36,31,35,32,37)
                fun point(i: Int) = Offset(i * size.width / points.lastIndex, points[i] * size.height / 42)
                for (i in 1..points.lastIndex) drawLine(accent, point(i-1), point(i), 1.6.dp.toPx())
                drawLine(secondary, Offset(size.width/2, 0f), Offset(size.width/2, size.height), 1.dp.toPx())
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        val columns = (maxWidth.value / (72f * LocalDensity.current.fontScale)).toInt().coerceIn(1, 4)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            options.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { option ->
                        ThemeAvatar(option, choice == option.name, Modifier.weight(1f)) {
                            style.select(when (option.name) {
                                "Classic" -> Finish.Classic
                                "Stealth" -> Finish.Oled
                                "Ghost", "Nightveil" -> Finish.Minimal
                                else -> Finish.Cyber
                            })
                            update(look.copy(theme = option.name, palette = option.palette))
                            if (option.name == "Custom") openCustom()
                        }
                    }
                }
            }
        }
    }
    if (choice != "Custom") Row {
        TextButton(onClick = {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "KAT Mobile · Display & alerts → Look & feel → $choice\n" +
                    "Background #${skin.base} · Panel #${skin.panel} · Accent #${skin.accent} · ${skin.palette}")
            context.startActivity(Intent.createChooser(send, "Share theme"))
        }) { Text("Share colors") }
    }

}

@Composable internal fun SavedColorSets() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("workspace_colors", 0) }
    var names by remember { mutableStateOf(prefs.all.keys.sorted()) }
    var name by rememberSaveable { mutableStateOf("") }
    val look = LocalLook.current
    val update = LocalUpdate.current
    val key = name.trim()
    OutlinedTextField(name, { name = it.take(30) }, label = { Text("Custom theme name") }, singleLine = true)
    Row {
        TextButton({
            val colors = listOf(look.background, look.surface, look.accent, look.palette)
            prefs.edit { putString(key, colors.joinToString("/")) }
            names = prefs.all.keys.sorted()
            name = ""
        }, enabled = key.isNotEmpty() && key !in names) { Text("Save colors") }
        TextButton({
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,
                "KAT Mobile · Custom · $key\nBackground #${look.background} · Panel #${look.surface} · Accent #${look.accent} · ${look.palette}")
            context.startActivity(Intent.createChooser(send, "Share colors"))
        }) { Text("Share colors") }
    }
    names.forEach { title ->
        val values = prefs.getString(title, null)?.split("/") ?: return@forEach
        if (values.size == 4 && values.take(3).all { it.matches(Regex("[0-9a-fA-F]{6}")) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ update(look.copy(background = values[0], surface = values[1], accent = values[2], palette = values[3])) },
                    Modifier.weight(1f)) { Text(title) }
                TextButton({
                    prefs.edit { remove(title) }
                    names = names - title
                }) { Text("Remove") }
            }
        }
    }
}

internal fun workspaceShapes(theme: WorkspaceTheme?, base: Shapes): Shapes {
    if (theme == null) return base
    val shape = RoundedCornerShape(theme.radius.dp)
    return base.copy(small=shape, medium=shape, large=shape, extraLarge=shape)
}

internal fun workspaceType(theme: WorkspaceTheme?, base: Typography): Typography {
    if (theme == null) return base
    val face = when {
        theme.mono -> MeterFont
        theme.radius > 12 -> FontFamily.SansSerif
        else -> DisplayFont
    }
    return base.copy(
        titleLarge=base.titleLarge.copy(fontFamily=face),
        titleMedium=base.titleMedium.copy(fontFamily=face),
        headlineSmall=base.headlineSmall.copy(fontFamily=face),
        labelLarge=base.labelLarge.copy(fontFamily=face),
        bodyMedium=base.bodyMedium.copy(fontFamily=face),
        bodyLarge=base.bodyLarge.copy(fontFamily=face)
    )
}
