package app.katmobile

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.math.abs

internal class LocalDisplayPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("display_only", Context.MODE_PRIVATE)
    var hidden: Boolean
        get() = prefs.getBoolean("hide_charts", false)
        set(value) { prefs.edit().putBoolean("hide_charts", value).apply() }
}

private data class PhoneReading(val level: Int?, val text: String)

private fun readPhone(context: Context): PhoneReading {
    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    fun field(key: String) = battery?.takeIf { it.hasExtra(key) }?.getIntExtra(key, 0)
    val scale = field(BatteryManager.EXTRA_SCALE) ?: 100
    val level = field(BatteryManager.EXTRA_LEVEL)?.takeIf { scale > 0 && it in 0..scale }
        ?.let { it * 100 / scale }
    val mv = field(BatteryManager.EXTRA_VOLTAGE)?.takeIf { it > 0 }
    val temp = field(BatteryManager.EXTRA_TEMPERATURE)?.let {
        String.format(Locale.US, "%.1f °C", it / 10.0)
    } ?: "— °C"
    val rawCurrent = context.getSystemService(BatteryManager::class.java)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        ?.takeUnless { it == Int.MIN_VALUE }
    // BATTERY_PROPERTY_CURRENT_NOW is documented as microamps, but many OEMs (Samsung and
    // others) report milliamps, and some invert the sign. A real phone current is at most
    // ~15 A, so a magnitude far above that must be microamps: detect the unit by magnitude
    // instead of keying off one phone model. We show the magnitude; direction comes from status.
    val ma = rawCurrent?.let {
        val mag = abs(it.toLong())
        if (mag >= 50_000L) mag / 1000.0 else mag.toDouble()
    }
    val current = ma?.let { String.format(Locale.US, "%.0f mA", it) } ?: "— mA"
    val watts = if (ma != null && mv != null)
        String.format(Locale.US, "%.2f W", ma * mv / 1000000.0) else "— W"
    // Charge direction from the reliable battery status, not the current's sign.
    val direction = when (field(BatteryManager.EXTRA_STATUS)) {
        BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL -> "Charging · "
        BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Drain · "
        else -> ""
    }
    return PhoneReading(level, direction + current + "   " + watts + "   " + temp)
}

@Composable internal fun PhoneBatteryRow() {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    var reading by remember { mutableStateOf(PhoneReading(null, "Reading battery…")) }
    LaunchedEffect(context, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                reading = withContext(Dispatchers.IO) {
                    try { readPhone(context) }
                    catch (_: SecurityException) { PhoneReading(null, "Battery unavailable") }
                }
                delay(1000)
            }
        }
    }
    val pct = reading.level
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Phone battery", color = Dim, fontSize = 12.sp)
        Text(pct?.let { "$it%" } ?: "—", fontFamily = FontFamily.Monospace,
            color = if (pct != null && pct < 20) Color(0xFFFF925C) else Green)
    }
    Text(reading.text, color = Dim, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
}
