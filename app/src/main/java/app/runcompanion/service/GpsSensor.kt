package app.runcompanion.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import app.runcompanion.core.GpsFix
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class GpsLink { NO_PERMISSION, LOCATION_OFF, SEARCHING, WEAK, GOOD }

data class GpsState(
    val link: GpsLink = GpsLink.SEARCHING,
    /** Accuracy of the latest fix in metres (smaller is better). */
    val accuracyM: Float? = null,
)

/**
 * Phase 6: the phone's GPS, one reading a second. Shared by the workout service and the Preview
 * screen (which starts it early so there's a fix by the time you press Start): each calls [acquire]
 * while it needs GPS and [release] when done, and GPS stays on while anyone holds it.
 *
 * Uses the GPS chip directly (no Google Play services), which gives steady 1-second readings with speed.
 */
@SuppressLint("MissingPermission") // every location call is behind hasPermission()
class GpsSensor private constructor(private val context: Context) {

    companion object {
        private const val TAG = "GpsSensor"
        /** A fix this accurate or better counts as a good signal. */
        const val GOOD_ACCURACY_M = 20f
        private const val STALE_MS = 5_000L

        @Volatile private var instance: GpsSensor? = null
        fun get(context: Context): GpsSensor = instance ?: synchronized(this) {
            instance ?: GpsSensor(context.applicationContext).also { instance = it }
        }

        fun hasPermission(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private val manager = context.getSystemService(LocationManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val users = HashSet<String>()
    private var listening = false
    private var lastFixAt = 0L

    private val _state = MutableStateFlow(GpsState())
    val state: StateFlow<GpsState> = _state

    private val _fixes = MutableSharedFlow<GpsFix>(extraBufferCapacity = 64)
    /** Every reading, as it arrives (on the main thread). */
    val fixes: SharedFlow<GpsFix> = _fixes

    /** The latest fix, if it's no more than a few seconds old. */
    @Volatile var lastFix: GpsFix? = null
        private set

    fun freshFix(): GpsFix? = lastFix?.takeIf { SystemClock.elapsedRealtime() - lastFixAt <= STALE_MS }

    fun hasPermission(): Boolean = hasPermission(context)

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val fix = GpsFix(
                timeMs = location.elapsedRealtimeNanos / 1_000_000,
                lat = location.latitude,
                lon = location.longitude,
                accuracyM = if (location.hasAccuracy()) location.accuracy else 99f,
                speedMps = if (location.hasSpeed()) location.speed else null,
            )
            lastFix = fix
            lastFixAt = SystemClock.elapsedRealtime()
            _state.value = GpsState(if (fix.accuracyM <= GOOD_ACCURACY_M) GpsLink.GOOD else GpsLink.WEAK, fix.accuracyM)
            _fixes.tryEmit(fix)
        }

        override fun onProviderEnabled(provider: String) { main.post { ensureListening() } }

        override fun onProviderDisabled(provider: String) {
            _state.value = GpsState(GpsLink.LOCATION_OFF)
        }
    }

    /** Rechecks every few seconds: notices a lost signal, and starts once permission or location is turned on. */
    private val watchdog = object : Runnable {
        override fun run() {
            if (users.isEmpty()) return
            ensureListening()
            val st = _state.value
            if (listening && (st.link == GpsLink.GOOD || st.link == GpsLink.WEAK) &&
                SystemClock.elapsedRealtime() - lastFixAt > STALE_MS
            ) {
                _state.value = GpsState(GpsLink.SEARCHING)
            }
            main.postDelayed(this, 3_000)
        }
    }

    fun acquire(user: String) = main.post {
        users += user
        if (users.size == 1) { main.removeCallbacks(watchdog); main.post(watchdog) }
        ensureListening()
    }

    fun release(user: String) = main.post {
        users -= user
        if (users.isEmpty()) { main.removeCallbacks(watchdog); stopListening() }
    }

    private fun ensureListening() {
        if (users.isEmpty()) return
        when {
            !hasPermission() -> { stopListening(); _state.value = GpsState(GpsLink.NO_PERMISSION); return }
            manager == null || !manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> {
                _state.value = GpsState(GpsLink.LOCATION_OFF); return
            }
        }
        if (listening) return
        try {
            val request = LocationRequest.Builder(1_000L)
                .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                .setMinUpdateIntervalMillis(1_000L)
                .build()
            manager!!.requestLocationUpdates(LocationManager.GPS_PROVIDER, request, context.mainExecutor, listener)
            listening = true
            if (_state.value.link != GpsLink.GOOD && _state.value.link != GpsLink.WEAK) _state.value = GpsState(GpsLink.SEARCHING)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't start GPS", e)
        }
    }

    private fun stopListening() {
        if (listening) runCatching { manager?.removeUpdates(listener) }
        listening = false
        lastFix = null
        if (_state.value.link == GpsLink.GOOD || _state.value.link == GpsLink.WEAK) _state.value = GpsState(GpsLink.SEARCHING)
    }
}
