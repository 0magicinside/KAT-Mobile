package app.katmobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*

private val darkSwatches = listOf(
    "000000","070D10","111827","142331","202635","303947",
    "04191D","072D33","102B25","102216","212C18","303020",
    "0F102B","211932","2B1B38","30192A","29131A","301B11",
    "07152B","102641","16374E","1B2632","101C23","292828"
)
private val brightSwatches = listOf(
    "FFFFFF","D6E4EF","91B8DE","75D5FF","65CFFF","7CA7FF",
    "46FFCB","60EBA9","84F67A","B6D998","D4FB69","FFF37B",
    "FFD16A","FFAA53","FFA877","FF8768","FF677F","FF89CE",
    "FFBEE4","E097FF","C4A4FF","B2B2FF","92F4FF","94CDBE"
)

@Composable private fun Swatches(value:String, dark:Boolean, change:(String)->Unit) {
    val colors = if (dark) darkSwatches else brightSwatches
    Column(verticalArrangement=Arrangement.spacedBy(3.dp)) {
        colors.chunked(6).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { rgb ->
                    val ink = hex(rgb)
                    Box(Modifier.weight(1f).height(48.dp).testTag("color-$rgb")
                        .semantics { contentDescription = "Color #$rgb"; selected = value == rgb }
                        .clickable { change(rgb) }, contentAlignment=Alignment.Center) {
                        Box(Modifier.size(38.dp).border(if(value == rgb) 2.dp else 1.dp,
                            if(value == rgb) MaterialTheme.colorScheme.onSurface else Dim.copy(alpha=.5f), CircleShape)
                            .padding(4.dp).background(ink,CircleShape), contentAlignment=Alignment.Center) {
                            if (value == rgb) Icon(Icons.Rounded.Check,null, Modifier.size(19.dp),
                                tint=if(ink.luminance()>.18f) Color.Black else Color.White)
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun PaletteEditor(signals:Boolean) {
    val p = LocalLook.current
    val change = LocalUpdate.current
    val labels = if (signals) listOf("Recognized","Unknown") else listOf("Accent","Background","Surface")
    val values = if (signals) listOf(p.known,p.unknown) else listOf(p.accent,p.background,p.surface)
    var field by rememberSaveable(signals) { mutableIntStateOf(0) }
    val save:(String)->Unit = { value ->
        change(when(labels[field]) {
            "Recognized" -> p.copy(known=value)
            "Unknown" -> p.copy(unknown=value)
            "Background" -> p.copy(background=value)
            "Surface" -> p.copy(surface=value)
            else -> p.copy(accent=value)
        })
    }
    if(signals) {
        Text("◆  Recognized     433.920 MHz",color=signalColor("Known"),fontFamily=MeterFont)
        Text("◇  Unknown",color=signalColor("Unknown"),fontFamily=MeterFont)
    } else {
        Column(Modifier.fillMaxWidth().background(hex(p.background),RoundedCornerShape(15.dp))
            .border(1.dp,Dim.copy(alpha=.35f),RoundedCornerShape(15.dp)).padding(10.dp)) {
            Row(Modifier.fillMaxWidth().background(hex(p.surface),RoundedCornerShape(10.dp)).padding(14.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Text("KAT  •  MOBILE",color=hex(p.accent),fontFamily=MeterFont,modifier=Modifier.weight(1f))
                Text("433.920",color=if(hex(p.surface).luminance()>.3f) Color.Black else Color.White,fontFamily=MeterFont)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(5.dp)) {
        labels.forEachIndexed { index,label ->
            Surface(onClick={field=index}, modifier=Modifier.weight(1f),shape=RoundedCornerShape(12.dp),
                color=Panel, border=BorderStroke(1.dp, if(index==field) Green else Dim.copy(alpha=.2f))) {
                Column(Modifier.padding(vertical=10.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Box(Modifier.size(18.dp).background(hex(values[index]),CircleShape).border(1.dp,Dim,CircleShape))
                    Text(label,fontSize=13.sp)
                }
            }
        }
    }
    Swatches(values[field],!signals && field!=0,save)
    MoreOptions("Hex code") { key(field) { ColorField(labels[field],values[field],save) } }
    if(!signals) MoreOptions("Saved colors & sharing") { SavedColorSets() }
}
