package app.katmobile

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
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
    val raw = context.getSystemService(BatteryManager::class.java)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        ?.takeUnless { it == Int.MIN_VALUE }
    // Android specifies microamps. On the tested SM-S928B the property returns mA.
    val ma = raw?.let {
        if (Build.MODEL == "SM-S928B" && it in -20000..20000) it.toDouble() else it / 1000.0
    }
    val current = ma?.let { String.format(Locale.US, "%.0f mA", abs(it)) } ?: "— mA"
    val watts = if (ma != null && mv != null)
        String.format(Locale.US, "%.2f W", abs(ma) * mv / 1000000.0) else "— W"
    val direction = when {
        ma == null || ma == 0.0 -> ""
        ma > 0 -> "Charging · "
        else -> "Drain · "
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
