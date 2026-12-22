package app.katmobile

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock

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

    /** Where the phone is, if tagging is on and it was located in the last [MAX_AGE_MS]; null otherwise:
     * a capture was tagged with the last fix however old it was, where the phone had been hours before. */
    fun current(): CaptureLocation? =
        if (enabled && SystemClock.elapsedRealtime() - lastAt <= MAX_AGE_MS) last else null

    private const val MAX_AGE_MS = 120_000L
    /** When [last] was measured ([SystemClock.elapsedRealtime]). */
    @Volatile private var lastAt = 0L
    private fun heard(loc: Location) {
        val at = loc.elapsedRealtimeNanos / 1_000_000
        if (last == null || at >= lastAt) { last = fix(loc); lastAt = at }
    }

    @SuppressLint("MissingPermission") // guarded by hasPermission
    private fun start() {
        if (!::app.isInitialized || !hasPermission(app) || listener != null) return
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        // Every method: until Android 11 the interface has no defaults for them, and a provider switched
        // on or off called one that was not there (the app crashed).
        val l = object : LocationListener {
            override fun onLocationChanged(location: Location) = heard(location)
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        listener = l
        // Also a provider that is off now: with location switched on later, no fix ever came.
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) runCatching {
            lm.requestLocationUpdates(p, 5_000L, 0f, l, Looper.getMainLooper())
            lm.getLastKnownLocation(p)?.let(::heard)
        }
    }

    private fun stop() {
        val l = listener ?: return
        listener = null
        last = null
        lastAt = 0L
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
