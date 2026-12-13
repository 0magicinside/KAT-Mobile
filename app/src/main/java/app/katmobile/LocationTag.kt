package app.katmobile

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper

/**
 * Tags captures with where they were heard, when the user turns it on in Settings. Uses the
 * platform [LocationManager] (no Google Play Services). The fix is written only into the save file
 * on this phone — it is never sent anywhere.
 */
object LocationTag {
    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences("location_tag", Context.MODE_PRIVATE)
    @Volatile private var last: CaptureLocation? = null
    private var listener: LocationListener? = null

    /** Wire up at startup; begins listening if tagging was left on and the permission is still held. */
    fun init(context: Context) {
        if (!::app.isInitialized) app = context.applicationContext
        if (enabled) start()
    }

    var enabled: Boolean
        get() = ::app.isInitialized && prefs.getBoolean("enabled", false)
        private set(v) {
            if (::app.isInitialized) prefs.edit().putBoolean("enabled", v).apply()
        }

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** The Settings toggle. Turning it on needs the location permission already granted. */
    fun setEnabled(context: Context, on: Boolean) {
        if (!::app.isInitialized) app = context.applicationContext
        enabled = on && hasPermission(context)
        if (enabled) start() else stop()
    }

    /** The freshest fix, if tagging is on and a fix has arrived; null otherwise. */
    fun current(): CaptureLocation? = if (enabled) last else null

    @SuppressLint("MissingPermission") // guarded by hasPermission
    private fun start() {
        if (!::app.isInitialized || !hasPermission(app) || listener != null) return
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        val l = LocationListener { loc -> last = fix(loc) }
        listener = l
        runCatching {
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (lm.isProviderEnabled(p)) {
                    lm.requestLocationUpdates(p, 5_000L, 0f, l, Looper.getMainLooper())
                    lm.getLastKnownLocation(p)?.let { k -> if (last == null) last = fix(k) }
                }
            }
        }
    }

    private fun stop() {
        val l = listener ?: return
        listener = null
        last = null
        if (::app.isInitialized) {
            (app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager)?.removeUpdates(l)
        }
    }

    private fun fix(loc: Location) = CaptureLocation(
        latitude = loc.latitude,
        longitude = loc.longitude,
        altitudeM = if (loc.hasAltitude()) loc.altitude else null,
        accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
        fixTime = loc.time.takeIf { it > 0 },
        source = "android",
    )
}
