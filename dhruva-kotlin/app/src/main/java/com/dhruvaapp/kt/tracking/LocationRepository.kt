package com.dhruvaapp.kt.tracking

import android.annotation.SuppressLint
import android.content.Context
import android.os.Looper
import android.util.Log
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "LocationRepository"

/** A location older than this may still give a position, but its speed and
 * bearing are from the past (e.g. a cached fix from the previous drive). */
internal const val MAX_COURSE_FIX_AGE_MS = 3000L

/** Whether a fix's speed/bearing still describe current motion. Found
 * 2026-09-27: getCurrentLocation() can return a cached fix whose bearing is
 * from the last trip; stamped as fresh, it became the "GPS course" at app
 * start and pointed the arrow the wrong way until the user drove off. */
internal fun courseFieldsUsable(fixAgeMs: Long): Boolean = fixAgeMs in 0..MAX_COURSE_FIX_AGE_MS

data class GpsFix(
    val lat: Double,
    val lon: Double,
    val accuracy: Double,
    val speedMs: Double?,
    val headingDeg: Double?,
    val timeMs: Long,
    /** False for a cached/old fix: position only, never a course source. */
    val courseUsable: Boolean = true,
)

/**
 * Kotlin port of the GPS-handling portion of useDhruvaFusion.ts, using
 * FusedLocationProviderClient (Google Play Services) — the direct native
 * replacement for @react-native-community/geolocation, which itself
 * wraps the same underlying provider.
 *
 * Reproduces the same retry/watchdog shape as the TS source:
 * - requestFreshFix(): high-accuracy attempt, falling back to a lower-
 *   accuracy one on failure (mirrors the nested getCurrentPosition calls).
 * - startWatching(): continuous updates (mirrors watchPosition), interval
 *   1000ms / fastest 500ms — same values as the TS source.
 * - A 4s watchdog restarts the fresh-fix attempt when fixes are stale
 *   (>14s), and restarts continuous updates entirely when very stale
 *   (>25s) or never started — same thresholds as the TS source.
 */
@SuppressLint("MissingPermission") // caller (TrackingService) only starts this after permission is confirmed granted
class LocationRepository(context: Context) {
    private val client: FusedLocationProviderClient = LocationServices.getFusedLocationProviderClient(context)
    private var onFix: ((GpsFix) -> Unit)? = null
    private var watching = false
    private var lastFixTimeMs = 0L
    private var watchdogJob: Job? = null

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { handleLocation(it) }
        }
    }

    private fun handleLocation(location: android.location.Location) {
        lastFixTimeMs = System.currentTimeMillis()
        val fixAgeMs = if (location.elapsedRealtimeNanos > 0) {
            (android.os.SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000
        } else {
            0L
        }
        val fresh = courseFieldsUsable(fixAgeMs)
        val speedMs = if (fresh && location.hasSpeed() && location.speed >= 0) location.speed.toDouble() else null
        val headingDeg = if (fresh && location.hasBearing()) location.bearing.toDouble() else null
        onFix?.invoke(
            GpsFix(
                lat = location.latitude,
                lon = location.longitude,
                accuracy = if (location.hasAccuracy()) location.accuracy.toDouble() else 15.0,
                speedMs = speedMs,
                headingDeg = headingDeg,
                timeMs = lastFixTimeMs,
                courseUsable = fresh,
            ),
        )
    }

    fun requestFreshFix() {
        val cancelSource = CancellationTokenSource()
        val highAccuracyRequest = CurrentLocationRequest.Builder()
            .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
            .setDurationMillis(5000)
            .build()
        client.getCurrentLocation(highAccuracyRequest, cancelSource.token)
            .addOnSuccessListener { location ->
                if (location != null) {
                    handleLocation(location)
                } else {
                    requestFallbackFix()
                }
            }
            .addOnFailureListener { requestFallbackFix() }
    }

    private fun requestFallbackFix() {
        val cancelSource = CancellationTokenSource()
        val lowAccuracyRequest = CurrentLocationRequest.Builder()
            .setPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY)
            .setDurationMillis(5000)
            .build()
        client.getCurrentLocation(lowAccuracyRequest, cancelSource.token)
            .addOnSuccessListener { location -> location?.let { handleLocation(it) } }
            .addOnFailureListener { Log.i(TAG, "fallback fix also failed") }
    }

    fun startWatching() {
        if (watching) {
            client.removeLocationUpdates(locationCallback)
        }
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
            .setMinUpdateIntervalMillis(500L)
            .build()
        client.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
        watching = true
    }

    /** Starts the fresh-fix attempt, continuous watching, and the 4s
     * watchdog — mirrors the TS source's effect body starting these
     * three together after permission is confirmed. */
    fun start(scope: CoroutineScope, onFix: (GpsFix) -> Unit) {
        this.onFix = onFix
        requestFreshFix()
        startWatching()

        watchdogJob = scope.launch {
            while (true) {
                delay(4000)
                val ageSec = if (lastFixTimeMs > 0) (System.currentTimeMillis() - lastFixTimeMs) / 1000.0 else null
                val isOffline = ageSec == null || ageSec > 14
                if (isOffline) {
                    requestFreshFix()
                    if ((ageSec != null && ageSec > 25) || !watching) {
                        startWatching()
                    }
                }
            }
        }
    }

    fun stop() {
        watchdogJob?.cancel()
        watchdogJob = null
        if (watching) {
            client.removeLocationUpdates(locationCallback)
            watching = false
        }
        onFix = null
    }
}
