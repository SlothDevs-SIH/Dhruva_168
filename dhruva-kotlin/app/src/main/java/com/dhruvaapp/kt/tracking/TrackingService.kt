package com.dhruvaapp.kt.tracking

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.Display
import androidx.core.app.NotificationCompat
import com.dhruvaapp.kt.R
import com.dhruvaapp.kt.auto.AndroidAutoConnectionState
import com.dhruvaapp.kt.auto.CarNavigationHub
import com.dhruvaapp.kt.auto.CarSpeedPermissionState
import com.dhruvaapp.kt.auto.VehicleSpeedAvailability
import com.dhruvaapp.kt.auto.VehicleSpeedHub
import com.dhruvaapp.kt.fusion.FusionState
import com.dhruvaapp.kt.fusion.NavigationMode
import com.dhruvaapp.kt.fusion.Vector3
import com.dhruvaapp.kt.fusion.VelocitySource
import com.dhruvaapp.kt.fusion.azimuthFromRotationMatrix
import com.dhruvaapp.kt.navigation.LatLon
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// TARGET_UPDATE_HZ matches the problem statement's 10Hz mobile update
// rate — same as TARGET_UPDATE_HZ in useDhruvaFusion.ts.
const val TARGET_UPDATE_HZ = 10
const val UPDATE_INTERVAL_MS = 1000L / TARGET_UPDATE_HZ

/** Measurement noise (variance, (m/s)^2) for the speed model's velocity
 * observation — same value and history as SPEED_MODEL_MEASUREMENT_NOISE
 * in useDhruvaFusion.ts (retuned 2026-09-07 from a flat 4.0). */
private const val SPEED_MODEL_MEASUREMENT_NOISE = 2.0

private const val EARTH_RADIUS_M = 6371000.0

// Drive-recorder GPS blackout test: while recording, GPS is ignored (but
// still logged as ground truth) for BLACKOUT_TEST_MS, first after
// FIRST_BLACKOUT_DELAY_MS and then BLACKOUT_GAP_MS after each one ends,
// and only once the car is actually moving.
private const val BLACKOUT_TEST_MS = 60_000L
private const val FIRST_BLACKOUT_DELAY_MS = 120_000L
private const val BLACKOUT_GAP_MS = 180_000L
private const val BLACKOUT_MIN_START_SPEED_MS = 3.0
/** No accurate fix this long after a blackout should end: give up scoring
 * it. Long, because a test can end inside a real tunnel. */
private const val BLACKOUT_SCORE_TIMEOUT_MS = 120_000L

/** A fix at least this accurate is GNSS-grade ground truth. */
internal const val ACCURATE_FIX_M = 25.0

/** Fixes worse than this are cell/Wi-Fi network positions (+/-100-300 m, no
 * speed). Found on the 2026-09-27 Katraj drive: after the tunnel the phone
 * gave only these for 80 s; taken as live GPS, their missing speed read as
 * 0 km/h and the marker jumped between them while driving at 45 km/h. */
internal const val COARSE_FIX_M = 50.0

/** How long after the last accurate fix coarse fixes stay ignored; past
 * this, a rough position beats unbounded dead-reckoning drift. */
internal const val COARSE_FIX_IGNORE_MS = 180_000L

/** Consecutive stationary-gate ticks (10 Hz) before a stop is believed
 * during an outage: the gate flags 1-3% of moving ticks on real drives. */
internal const val OUTAGE_STOP_CONFIRM_TICKS = 20

/** Confidence radius growth per metre driven without GNSS: about the median
 * drift measured on held-out IO-VNBD outages (ml/drift_benchmark.py). */
internal const val OUTAGE_RADIUS_PER_M = 0.25

/** A real (not simulated) GNSS gap this long is scored when it ends. */
private const val REAL_OUTAGE_SCORE_MS = 15_000L

/** Compass error Android may report for TYPE_ROTATION_VECTOR beyond which
 * the compass direction is not trusted for display. */
internal const val MAX_TRUSTED_COMPASS_ERROR_DEG = 30.0

/** Whether the shown direction can be trusted: a GPS course was seen, or
 * the compass is rated at least MEDIUM and (when Android reports it) its
 * estimated error is small. */
internal fun isHeadingTrusted(hasGpsCourse: Boolean, magneticAccuracy: Int, compassErrorDeg: Double?): Boolean {
    if (hasGpsCourse) return true
    if (magneticAccuracy < SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM) return false
    return compassErrorDeg == null || compassErrorDeg <= MAX_TRUSTED_COMPASS_ERROR_DEG
}

internal fun shouldIgnoreCoarseFix(accuracyM: Double, lastAccurateFixMs: Long, fixMs: Long): Boolean =
    accuracyM > COARSE_FIX_M && lastAccurateFixMs != 0L && fixMs - lastAccurateFixMs < COARSE_FIX_IGNORE_MS

/**
 * Speed fed to the filter during a GNSS outage: the last GPS-measured speed,
 * or 0 once the car has confirmably stopped. The trained speed model does
 * not transfer to real phones yet: on the 2026-09-27 Katraj drive it read a
 * near-constant ~31 km/h at 38-55 km/h (correlation -0.26; ml/replay_drive.py)
 * because IO-VNBD phones all lay flat. The old model-with-trust-decay input
 * fell to 0 after 21 s, and the bias-aware update then pinned the speed at
 * -bias: a constant 25 km/h in the tunnel whatever the car did.
 */
internal fun outageSpeedMs(heldGpsSpeedMs: Double, stationaryTicks: Int): Double =
    if (stationaryTicks >= OUTAGE_STOP_CONFIRM_TICKS) 0.0 else heldGpsSpeedMs

/** Window of the recent-speed average mixed into the held speed. */
internal const val HOLD_AVERAGE_WINDOW_MS = 30_000L

/**
 * Speed held through a GPS loss: half the last GPS speed, half the mean GPS
 * speed of the last 30 s (stops included). ml/held_speed_eval.py on 148 60 s
 * and 60 120 s GPS-good windows from 38 team drives: worst-quarter drift
 * 26.7% -> 22.8% (60 s) and 29.0% -> 23.1% (120 s), median unchanged
 * (11.0 -> 11.2%, 12.1 -> 10.7%). The last reading alone over-trusts one
 * moment of stop-and-go traffic.
 */
internal fun holdSpeedMs(lastMs: Double, recentMeanMs: Double): Double = 0.5 * lastMs + 0.5 * recentMeanMs

/** Time-weighted-by-sample mean of speeds over a sliding window (10 Hz samples). */
internal class RecentSpeedWindow(private val windowMs: Long) {
    private val samples = ArrayDeque<Pair<Long, Double>>()
    private var sum = 0.0

    fun add(tMs: Long, speedMs: Double) {
        samples.addLast(tMs to speedMs)
        sum += speedMs
        trim(tMs)
    }

    fun mean(nowMs: Long): Double? {
        trim(nowMs)
        return if (samples.isEmpty()) null else sum / samples.size
    }

    private fun trim(nowMs: Long) {
        while (samples.isNotEmpty() && nowMs - samples.first().first > windowMs) {
            sum -= samples.removeFirst().second
        }
    }
}

/** Share of the ML model in the outage speed (the rest is the held GPS
 * speed). Chosen by ml/blend_eval.py on 80 held-out GPS-off windows from 22
 * team drives with the mount-augmented IO-VNBD model
 * (ml/speed_model_mountaug.tflite): hold 12.7% median / 32.4% p75 drift,
 * model alone 14.8% / 28.3%, 50/50 blend 12.4% / 22.7% (hold wins on steady
 * drives, the model on stop-and-go). Any share 0.25-0.75 scored similarly. */
internal const val MODEL_BLEND_SHARE = 0.5

/** Time constant of the per-phone model offset learned while GPS is live. */
internal const val MODEL_OFFSET_TAU_S = 30.0

/** Moving-GPS time the offset must have been learned over before the model
 * may take part. Found 2026-09-27: at walking pace the offset never learned,
 * so the raw model (~47 km/h on this phone) went in as-is and a still phone
 * showed 0.5 x 47 = ~24 km/h during a GPS loss. */
internal const val MODEL_OFFSET_MIN_LEARNED_S = 60.0

/**
 * Outage speed: a blend of the held GPS speed and the model's speed with
 * this phone's offset removed (the model reads a steady amount high or low
 * per phone/mount, but follows speed changes). 0 on a confirmed stop; the
 * held speed alone when the model has no output.
 */
internal fun blendedOutageSpeedMs(
    heldGpsSpeedMs: Double,
    modelMs: Double?,
    modelOffsetMs: Double,
    stationaryTicks: Int,
    offsetLearnedS: Double,
): Double {
    if (stationaryTicks >= OUTAGE_STOP_CONFIRM_TICKS) return 0.0
    if (modelMs == null || !modelMs.isFinite()) return heldGpsSpeedMs
    // Without a learned offset the raw model is tens of km/h off: hold only.
    if (offsetLearnedS < MODEL_OFFSET_MIN_LEARNED_S) return heldGpsSpeedMs
    val corrected = max(0.0, modelMs - modelOffsetMs)
    return (1 - MODEL_BLEND_SHARE) * heldGpsSpeedMs + MODEL_BLEND_SHARE * corrected
}

/** One step of the offset's moving average toward (model - GPS). */
internal fun updatedModelOffsetMs(offsetMs: Double, modelMs: Double, gpsMs: Double, dtS: Double): Double {
    val a = min(1.0, dtS / MODEL_OFFSET_TAU_S)
    return offsetMs + a * ((modelMs - gpsMs) - offsetMs)
}

/** Per-tick pulls toward a matched road during dead reckoning (10 Hz: the
 * sideways error mostly closes within ~1 s, the heading within ~2 s). */
internal const val ROAD_POSITION_GAIN = 0.1
internal const val ROAD_HEADING_GAIN = 0.05

/** Beyond this along-road offset the matched point is not a perpendicular
 * foot (the road line ended - map tiles cut roads into pieces) and gives no
 * sideways information. */
internal const val ROAD_MAX_ALONG_OFFSET_M = 5.0

/**
 * The sideways (cross-road) part of the offset (dx east, dy north, metres)
 * from the estimate to its matched road point, or null when the point lies
 * mostly along the road. Only this part may be corrected: found on testers'
 * drives (2026-09-27) - pulling toward the full point froze the position
 * for 35 s at 21 km/h, because at the end of a road piece the "nearest road
 * point" is behind the vehicle and the pull held it there every tick.
 */
internal fun crossTrackOffsetM(dx: Double, dy: Double, roadBearingDeg: Double): Pair<Double, Double>? {
    val b = Math.toRadians(roadBearingDeg)
    val ux = kotlin.math.sin(b) // road direction, east component
    val uy = kotlin.math.cos(b) // road direction, north component
    val along = dx * ux + dy * uy
    if (abs(along) > ROAD_MAX_ALONG_OFFSET_M) return null
    return (dx - along * ux) to (dy - along * uy)
}

/** The direction along a two-way road closest to the current heading. */
internal fun roadAlignedHeadingDeg(headingDeg: Double, roadBearingDeg: Double): Double {
    val forward = (roadBearingDeg % 360 + 360) % 360
    val backward = (forward + 180) % 360
    return if (abs(angleDiffDeg(forward, headingDeg)) <= abs(angleDiffDeg(backward, headingDeg))) forward else backward
}

/** How far to move the dead-reckoned position toward a network fix:
 * the scalar Kalman gain for estimate std radiusM vs fix std accuracyM. */
internal fun networkFixGain(radiusM: Double, accuracyM: Double): Double {
    val p = radiusM * radiusM
    return p / (p + accuracyM * accuracyM)
}

/** Honest confidence radius: grows with distance driven since the last
 * fresh fix instead of a fixed 3 m/min (which showed +/-7 m after a minute in
 * a tunnel while the real error was hundreds of metres). */
internal fun outageRadiusM(distanceSinceFixM: Double): Double =
    ((5.0 + OUTAGE_RADIUS_PER_M * distanceSinceFixM) * 10).roundToInt() / 10.0

/** Max GPS fix age for pulling heading toward GPS course / compass. Must
 * match APP_FRESH_FIX_S in ml/pipeline_eval.py. */
private const val FRESH_GPS_FIX_S = 3.0

private const val DIAG_LOG_TAG = "DhruvaNav"
private const val DIAG_LOG_INTERVAL_MS = 1000L

/** Displacement-derived course below this speed is position jitter. Must
 * match APP_MIN_COURSE_SPEED_MS in ml/pipeline_eval.py. */
internal const val MIN_COURSE_SPEED_MS = 1.5

/** The receiver's own Doppler speed stays near 0 when still, so it can be
 * trusted lower. 0.8 keeps driving accuracy identical in
 * ml/drift_benchmark.py (1.5 worsened p90 69% -> 73%). Must match
 * APP_MIN_DOPPLER_COURSE_MS. */
internal const val MIN_DOPPLER_COURSE_SPEED_MS = 0.8

/**
 * Whether a GPS fix's direction reflects real travel rather than jitter.
 * Found on the phone (2026-09-27): lying still, 1 m of position jitter per
 * 1 s fix read as ~1 m/s of "motion", its bearing (exactly 90.0 when two
 * fixes differed only in longitude) became the heading, and it then counted
 * as the first GPS course so the compass never corrected it again.
 * Trust the receiver's Doppler speed + bearing, or a displacement clearly
 * larger than the fix's own accuracy.
 */
/**
 * GPS speed fed to the filter. The receiver's own (Doppler) speed wins
 * whenever it reports one; "distance jumped / time" is only a fallback, and
 * only when the jump is bigger than both fixes' accuracy combined. Found on
 * the phone indoors (2026-09-27): the first Wi-Fi/cell fix and the first GPS
 * fix can be 10-40 m apart ~1 s apart, which the old max(displacement,
 * Doppler) rule turned into 36-144 km/h, so the speedometer read ~30 km/h
 * at app start and the filter dead-reckoned the position off the building.
 */
internal fun effectiveGpsSpeedMs(
    dopplerSpeedMs: Double?,
    displacementM: Double?,
    dtSec: Double?,
    accuracyM: Double,
    prevAccuracyM: Double?,
): Double? {
    if (dopplerSpeedMs != null) return dopplerSpeedMs
    if (displacementM == null || dtSec == null || dtSec <= 0) return null
    val noiseM = max(5.0, accuracyM + (prevAccuracyM ?: accuracyM))
    return if (displacementM > noiseM) displacementM / dtSec else null
}

internal fun isGpsCourseReliable(
    dopplerSpeedMs: Double?,
    hasBearing: Boolean,
    displacementM: Double?,
    dtSec: Double?,
    accuracyM: Double,
): Boolean {
    if (dopplerSpeedMs != null && dopplerSpeedMs > MIN_DOPPLER_COURSE_SPEED_MS && hasBearing) return true
    if (displacementM != null && dtSec != null && dtSec > 0) {
        return displacementM > max(5.0, 1.5 * accuracyM) && displacementM / dtSec > MIN_COURSE_SPEED_MS
    }
    return false
}

private fun latLonToLocalXY(lat: Double, lon: Double, originLat: Double, originLon: Double): Pair<Double, Double> {
    val lat0 = originLat * PI / 180
    val lon0 = originLon * PI / 180
    val latR = lat * PI / 180
    val lonR = lon * PI / 180
    return (EARTH_RADIUS_M * (lonR - lon0) * cos(lat0)) to (EARTH_RADIUS_M * (latR - lat0))
}

fun localXYToLatLon(x: Double, y: Double, originLat: Double, originLon: Double): LatLon {
    val lat0 = originLat * PI / 180
    val lat = originLat + (y / EARTH_RADIUS_M) * (180 / PI)
    val lon = originLon + (x / (EARTH_RADIUS_M * cos(lat0))) * (180 / PI)
    return LatLon(lat, lon)
}

fun haversineDistanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = (lat2 - lat1) * PI / 180
    val dLon = (lon2 - lon1) * PI / 180
    val a = sin(dLat / 2) * sin(dLat / 2) +
        cos(lat1 * PI / 180) * cos(lat2 * PI / 180) * sin(dLon / 2) * sin(dLon / 2)
    return EARTH_RADIUS_M * 2 * atan2(sqrt(a), sqrt(1 - a))
}

fun calculateBearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val y = sin((lon2 - lon1) * PI / 180) * cos(lat2 * PI / 180)
    val x = cos(lat1 * PI / 180) * sin(lat2 * PI / 180) -
        sin(lat1 * PI / 180) * cos(lat2 * PI / 180) * cos((lon2 - lon1) * PI / 180)
    val bearingRad = atan2(y, x)
    return (bearingRad * 180 / PI + 360) % 360
}

fun angleDiffDeg(target: Double, current: Double): Double {
    var diff = (target - current) % 360
    if (diff > 180) diff -= 360
    if (diff < -180) diff += 360
    return diff
}

/** Clamped so the Kalman gain stays responsive (K~0.8), tracking real
 * movement with near-zero latency rather than lagging behind it — same
 * values as gpsAccuracyToNoiseVariance in useDhruvaFusion.ts. */
private fun gpsAccuracyToNoiseVariance(accuracyMetres: Double): Double {
    val effectiveStd = min(max(accuracyMetres * 0.2, 1.2), 3.0)
    return effectiveStd * effectiveStd
}

data class DhruvaFusionState(
    val fused: FusionState? = null,
    val headingDeg: Double? = null,
    val uncertaintyM: Double? = null,
    val gnssAgeSec: Double? = null,
    val isInertialOnly: Boolean = false,
    val modelStatus: String = "loading…",
    val modelVelocityKmh: Double? = null,
    val fusedLatLon: LatLon? = null,
    val gpsNeverFixedTimeout: Boolean = false,
    val hasGyroscope: Boolean? = null,
    val gpsStatus: String = "requesting permission…",
    /** Android reports the magnetometer as low/unreliable accuracy (near a
     * laptop, magnet or metal): the UI asks for a figure-8 calibration. */
    val compassNeedsCalibration: Boolean = false,
    /** Direction known: from GPS travel, or from a compass Android itself
     * rates as good. False = the arrow is shown dimmed (a disturbed compass
     * near a laptop can point 180 deg off, and nothing but motion fixes it). */
    val headingTrusted: Boolean = false,
    /** Drive recorder (Info panel "Rec"): see TrackingService.startRecording. */
    val recording: Boolean = false,
    val recordingFileName: String? = null,
    val recordingStartedAtMs: Long = 0L,
    /** A simulated GPS blackout is running: GPS is logged but ignored. */
    val testBlackoutEndsAtMs: Long = 0L,
    val nextTestBlackoutAtMs: Long = 0L,
    /** Results of finished blackouts this recording, newest last. */
    val blackoutResults: List<String> = emptyList(),
    // --- Android Auto vehicle speed & dynamic navigation mode diagnostics ---
    val navigationMode: NavigationMode = NavigationMode.PHONE_INERTIAL_FALLBACK,
    val gnssReliable: Boolean = false,
    val androidAutoConnectionState: AndroidAutoConnectionState = AndroidAutoConnectionState.DISCONNECTED,
    val carAppSessionActive: Boolean = false,
    val carSpeedPermissionState: CarSpeedPermissionState = CarSpeedPermissionState.UNKNOWN,
    val vehicleSpeedAvailability: VehicleSpeedAvailability = VehicleSpeedAvailability.UNAVAILABLE,
    val rawVehicleSpeedKmh: Double? = null,
    val rawVehicleSignedSpeedKmh: Double? = null,
    val gnssSpeedKmh: Double? = null,
    val phoneEstimatedSpeedKmh: Double? = null,
    val activeVelocitySource: VelocitySource = VelocitySource.INITIALIZED_PRIOR_HOLD,
    val vehicleSpeedAgeMs: Long? = null,
    val vehicleSpeedError: String? = null,
    val headingUncertaintyDeg: Double? = null,
    val ukfPositionUncertaintyM: Double? = null,
    val fallbackReason: String = "initializing",
    val modelOffsetKmh: Double = 0.0,
    /** True once the service has been explicitly stopped (user notification button,
     * task swipe-away, or idle background timeout) so bound UI can unbind cleanly. */
    val trackingStopped: Boolean = false,
)

/**
 * Kotlin port of useDhruvaFusion.ts's tick loop, as a foreground Service
 * (not Activity-scoped listeners) — this is "real advantage #1" from the
 * RN-vs-Kotlin decision: continuous sensor+GPS tracking that survives
 * backgrounding, which the RN app's manifest never had permissions or
 * infrastructure for at all.
 *
 * Preserves the TS source's exact tick ordering, including the
 * fidelity-critical details: the pre-predict single zero-velocity update
 * (isStationaryNow) shared by all downstream branches rather than each
 * recomputing/reapplying it, the Tier-3 gyro-less route-heading override,
 * the GPS-speed-trustworthy gate, and the dead-reckoning trust-decay
 * curve. See each section's comment for the specific bug history behind
 * why it's shaped this way — those comments are carried over from the
 * TS source, not invented here.
 */
class TrackingService : Service(), SensorEventListener {

    inner class LocalBinder : Binder() {
        fun getService(): TrackingService = this@TrackingService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tickJob: Job? = null

    private val _state = MutableStateFlow(DhruvaFusionState())
    val state: StateFlow<DhruvaFusionState> = _state.asStateFlow()

    /** Set by the UI layer (mirrors activeRoutePolylineRef) — read fresh
     * every tick for the Tier-3 fallback. (lon, lat) pairs, matching
     * Routing.kt's coordinate convention. */
    @Volatile
    var activeRoutePolyline: List<Pair<Double, Double>>? = null

    // --- Sensors ---
    private lateinit var sensorManager: SensorManager
    private var latestAccel: Vector3? = null
    // Defaults to zero, not null — see orientation.ts/useDhruvaFusion.ts's
    // header: gating the tick loop on "a gyro reading arrived" means the
    // loop never runs on gyro-less hardware. Zero is the mathematically
    // correct "no rotation info this tick" input either way.
    private var latestGyro = Vector3(0.0, 0.0, 0.0)
    private var latestMag: Vector3? = null
    private var latestGrav: Vector3? = null

    private var gyroEverSeen = false
    private var hasGyroscope: Boolean? = null
    private var gyroAvailabilityTimeoutJob: Job? = null

    // --- Fusion ---
    private val mountedAtMs = System.currentTimeMillis()
    private val coordinator = NavigationFusionCoordinator(
        targetUpdateHz = TARGET_UPDATE_HZ,
        mountedAtMs = mountedAtMs,
    )
    private var speedModel: SpeedModel? = null
    private var lastDiagLogMs = 0L

    // --- GPS-derived state ---
    private lateinit var locationRepository: LocationRepository

    // --- Android rotation vector & magnetometer accuracy ---
    private val rotationMatrix = FloatArray(9)
    private var latestRotationVectorHeadingDeg: Double? = null
    private var latestRotationVectorTimeMs = 0L
    private var latestCompassErrorDeg: Double? = null // TYPE_ROTATION_VECTOR values[4], if reported
    private var magneticAccuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH

    // Screen rotation (Surface.ROTATION_*): the arrow follows the top of the
    // screen as shown, which in landscape is a side edge of the phone.
    @Volatile private var displayRotation = 0
    private var displayManager: DisplayManager? = null
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) readDisplayRotation()
        }
    }

    private fun readDisplayRotation() {
        displayRotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
    }

    /** Latest road the UI matched during dead reckoning; consumed by the
     * next tick (set on the main thread, read on the tick thread). */
    @Volatile private var pendingRoadConstraint: RoadConstraintInput? = null

    /** Called by the map screen while dead reckoning on a matched major
     * road (or the active route) running the way the vehicle is heading. */
    fun applyRoadConstraint(point: LatLon, roadBearingDeg: Double) {
        pendingRoadConstraint = RoadConstraintInput(point, roadBearingDeg, System.currentTimeMillis())
    }
    private var gpsNeverFixedTimeoutJob: Job? = null

    // --- Drive recorder + simulated GPS blackout test ---
    // GPS fixes arrive on the main thread, ticks on Dispatchers.Default.
    @Volatile private var recorder: DriveRecorder? = null
    @Volatile private var blackoutEndsAtMs = 0L // 0 = no blackout running
    @Volatile private var nextBlackoutAtMs = 0L
    private var blackoutStartedAtMs = 0L
    private var blackoutTruePathM = 0.0
    private var blackoutLastTrueFix: LatLon? = null
    private var latestRealFix: LatLon? = null

    /** Starts logging raw sensors, every GPS fix and the app's own output
     * to recordingsDir()/<baseName>.csv, with automatic GPS blackout tests.
     * Returns the file name, or null if it failed. */
    fun startRecording(baseName: String, autoGpsTests: Boolean = true): String? {
        if (recorder != null) return recorder?.file?.name
        val rec = runCatching { DriveRecorder(recordingsDir(this), baseName) }.getOrElse {
            android.util.Log.e("TrackingService", "drive recorder failed to open", it)
            return null
        }
        val now = System.currentTimeMillis()
        blackoutEndsAtMs = 0L
        // Off = record only; real tunnels are still scored (scoreRealOutage).
        nextBlackoutAtMs = if (autoGpsTests) now + FIRST_BLACKOUT_DELAY_MS else Long.MAX_VALUE
        recorder = rec
        _state.value = _state.value.copy(
            recording = true,
            recordingFileName = rec.file.name,
            recordingStartedAtMs = now,
            testBlackoutEndsAtMs = 0L,
            nextTestBlackoutAtMs = nextBlackoutAtMs,
            blackoutResults = emptyList(),
        )
        return rec.file.name
    }

    /** Returns the finished CSV, or null if nothing was recording. */
    fun stopRecording(): File? {
        val rec = recorder ?: return null
        recorder = null
        blackoutEndsAtMs = 0L // a half-finished blackout is not scored
        rec.close()
        _state.value = _state.value.copy(recording = false, testBlackoutEndsAtMs = 0L, nextTestBlackoutAtMs = 0L)
        if (!hardwareStopped && !uiVisible) scheduleIdleStopIfNeeded()
        return rec.file
    }

    private fun startTestBlackout(now: Long) {
        blackoutStartedAtMs = now
        blackoutTruePathM = 0.0
        blackoutLastTrueFix = latestRealFix
        blackoutEndsAtMs = now + BLACKOUT_TEST_MS
        _state.value = _state.value.copy(testBlackoutEndsAtMs = blackoutEndsAtMs)
    }

    /** Scores the blackout against the first real fix after it: how far the
     * app's position (what the user saw) is from where the car really was. */
    private fun finishTestBlackout(fix: GpsFix?, now: Long) {
        val shown = _state.value.fusedLatLon
        val durationS = (now - blackoutStartedAtMs) / 1000.0
        val errorM = if (fix != null && shown != null) haversineDistanceM(shown.lat, shown.lon, fix.lat, fix.lon) else null
        val driftPct = errorM?.let { blackoutDriftPct(it, blackoutTruePathM) }
        recorder?.row(
            mapOf(
                "t_ms" to now, "type" to "blackout",
                "bo_duration_s" to durationS, "bo_true_path_m" to blackoutTruePathM,
                "bo_error_m" to errorM, "bo_drift_pct" to driftPct,
                "gps_lat" to fix?.lat, "gps_lon" to fix?.lon, "gps_acc" to fix?.accuracy,
                "app_lat" to shown?.lat, "app_lon" to shown?.lon,
            ),
        )
        val n = _state.value.blackoutResults.size + 1
        val text = when {
            errorM == null -> "GPS test $n: no GPS afterwards to score it"
            driftPct == null -> "GPS test $n: off by %.0f m (car barely moved: %.0f m)".format(errorM, blackoutTruePathM)
            else -> "GPS test $n: %.1f%% drift — off by %.0f m after %.0f m".format(driftPct, errorM, blackoutTruePathM)
        }
        blackoutEndsAtMs = 0L
        nextBlackoutAtMs = now + BLACKOUT_GAP_MS
        _state.value = _state.value.copy(
            testBlackoutEndsAtMs = 0L,
            nextTestBlackoutAtMs = nextBlackoutAtMs,
            blackoutResults = _state.value.blackoutResults + text,
        )
    }

    /** While recording, a real GNSS gap (tunnel, underpass) is scored the
     * same way as a simulated one when accurate GPS returns. The true path
     * is the straight line across the gap, so the drift % is slightly
     * pessimistic on a curved tunnel. */
    private fun scoreRealOutage(fix: GpsFix) {
        val rec = recorder ?: return
        val before = latestRealFix ?: return
        val lastAccurate = coordinator.getLastAccurateFixTimeMs()
        val gapMs = fix.timeMs - lastAccurate
        if (lastAccurate == 0L || gapMs < REAL_OUTAGE_SCORE_MS) return
        val shown = _state.value.fusedLatLon ?: return
        val errorM = haversineDistanceM(shown.lat, shown.lon, fix.lat, fix.lon)
        val chordM = haversineDistanceM(before.lat, before.lon, fix.lat, fix.lon)
        val driftPct = blackoutDriftPct(errorM, chordM)
        rec.row(
            mapOf(
                "t_ms" to fix.timeMs, "type" to "outage",
                "bo_duration_s" to gapMs / 1000.0, "bo_true_path_m" to chordM,
                "bo_error_m" to errorM, "bo_drift_pct" to driftPct,
                "gps_lat" to fix.lat, "gps_lon" to fix.lon, "gps_acc" to fix.accuracy,
                "app_lat" to shown.lat, "app_lon" to shown.lon,
            ),
        )
        val text = if (driftPct == null) {
            "Real GPS loss %.0f s: off by %.0f m".format(gapMs / 1000.0, errorM)
        } else {
            "Real GPS loss %.0f s: %.1f%% drift — off by %.0f m after %.0f m".format(gapMs / 1000.0, driftPct, errorM, chordM)
        }
        _state.value = _state.value.copy(blackoutResults = _state.value.blackoutResults + text)
    }

    override fun onCreate() {
        super.onCreate()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        displayManager = (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).also {
            it.registerDisplayListener(displayListener, android.os.Handler(android.os.Looper.getMainLooper()))
        }
        readDisplayRotation()
        locationRepository = LocationRepository(applicationContext)
        VehicleSpeedHub.startConnectionMonitoring(applicationContext)
        // The speed model is optional: a phone that can't load it must still navigate, not crash.
        speedModel = runCatching { SpeedModel(applicationContext) }
            .onFailure { android.util.Log.e("TrackingService", "speed model failed to load; continuing without it", it) }
            .getOrNull()
        _state.value = _state.value.copy(modelStatus = if (speedModel != null) "loaded, filling window…" else "speed model unavailable")
    }

    @Volatile
    private var trackingStarted = false
    @Volatile
    private var hardwareStopped = false
    @Volatile
    private var uiVisible = false
    private var idleStopJob: Job? = null

    /** Notifies the service whether [com.dhruvaapp.kt.MainActivity] is currently visible.
     * When hidden with no active route, recording, or Android Auto session, tracking shuts
     * down after [IDLE_BACKGROUND_STOP_DELAY_MS] so GPS/sensors/ML do not drain battery. */
    fun setUiVisible(visible: Boolean) {
        uiVisible = visible
        if (visible) {
            idleStopJob?.cancel()
            idleStopJob = null
        } else {
            scheduleIdleStopIfNeeded()
        }
    }

    private fun scheduleIdleStopIfNeeded() {
        idleStopJob?.cancel()
        if (!shouldStopForIdleNow()) {
            idleStopJob = null
            return
        }
        idleStopJob = serviceScope.launch {
            delay(IDLE_BACKGROUND_STOP_DELAY_MS)
            if (shouldStopForIdleNow()) {
                Log.i("TrackingService", "Stopping idle background tracking to save battery")
                stopSelfAndHardware()
            }
        }
    }

    private fun shouldStopForIdleNow(): Boolean = TrackingLifecyclePolicy.shouldStopWhenIdle(
        BackgroundTrackingContext(
            uiVisible = uiVisible,
            hasActiveRoute = activeRoutePolyline != null,
            isRecording = recorder != null,
            carAppSessionActive = VehicleSpeedHub.state.value.carAppSessionActive,
        ),
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Log.i("TrackingService", "Received ACTION_STOP; shutting down tracking")
            stopSelfAndHardware()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification())
        // Real bug caught live (2026-09-24): a Service is a per-app
        // singleton — calling startForegroundService() again on an
        // already-running instance (e.g. every time the Activity is
        // relaunched) re-invokes onStartCommand() on the SAME instance.
        // Unconditionally calling startTracking() here launched a second
        // concurrent tick-loop coroutine + sensor registration + GPS
        // watch racing the first one on the same mutable `rows` buffer in
        // SpeedModel, producing a genuine data race.
        // START_NOT_STICKY ensures Android never silently resurrects GPS,
        // sensors, and TFLite in the background after the process stops.
        if (!trackingStarted && !hardwareStopped) {
            trackingStarted = true
            startTracking()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onTaskRemoved(rootIntent: Intent?) {
        val carSessionActive = VehicleSpeedHub.state.value.carAppSessionActive
        if (TrackingLifecyclePolicy.shouldStopOnTaskRemoved(carSessionActive)) {
            Log.i("TrackingService", "App removed from recents; stopping tracking and sensors")
            if (ScreenRecordService.isRecording) {
                startService(
                    Intent(this, ScreenRecordService::class.java).setAction(ScreenRecordService.ACTION_STOP),
                )
            }
            stopSelfAndHardware()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopTracking()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun stopSelfAndHardware() {
        stopTracking()
        _state.value = _state.value.copy(trackingStopped = true, gpsStatus = "stopped")
        CarNavigationHub.updateFusionState(_state.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    fun setManualOrigin(lat: Double, lon: Double) {
        coordinator.setManualOrigin(lat, lon)
        _state.value = _state.value.copy(
            uncertaintyM = 50.0, // honest "this is a guess" uncertainty, not GPS-grade precision
            fusedLatLon = LatLon(lat, lon),
            gpsNeverFixedTimeout = false,
        )
        CarNavigationHub.updateFusionState(_state.value)
    }

    private fun startTracking() {
        registerSensors()

        gyroAvailabilityTimeoutJob = serviceScope.launch {
            delay(3000)
            if (!gyroEverSeen) {
                hasGyroscope = false
                _state.value = _state.value.copy(hasGyroscope = false)
            }
        }

        // Dead reckoning has no starting point of its own without at
        // least one GPS fix ever landing — see useDhruvaFusion.ts's
        // comment. 15s comfortably clears both nested fresh-fix timeouts.
        gpsNeverFixedTimeoutJob = serviceScope.launch {
            delay(15000)
            if (coordinator.getOriginLatLon() == null) {
                _state.value = _state.value.copy(gpsNeverFixedTimeout = true)
            }
        }

        locationRepository.start(serviceScope) { fix -> handleGpsFix(fix) }
        _state.value = _state.value.copy(gpsStatus = "waiting for fix…")

        // Keep activeRoutePolyline synced with routes started/stopped from Android Auto.
        serviceScope.launch {
            CarNavigationHub.activeRoute.collect { route ->
                activeRoutePolyline = route?.coordinates
                if (route == null && !uiVisible && !hardwareStopped) {
                    scheduleIdleStopIfNeeded()
                }
            }
        }

        // When a projected Android Auto session ends while the phone UI is hidden,
        // re-evaluate whether background tracking still has any reason to stay alive.
        serviceScope.launch {
            var wasCarActive = VehicleSpeedHub.state.value.carAppSessionActive
            VehicleSpeedHub.state.collect { snap ->
                val isCarActive = snap.carAppSessionActive
                if (wasCarActive && !isCarActive && !uiVisible) {
                    scheduleIdleStopIfNeeded()
                }
                wasCarActive = isCarActive
            }
        }

        tickJob = serviceScope.launch {
            while (isActive) {
                tick()
                delay(UPDATE_INTERVAL_MS)
            }
        }
    }

    private fun stopTracking() {
        if (hardwareStopped) return
        hardwareStopped = true
        idleStopJob?.cancel()
        idleStopJob = null
        tickJob?.cancel()
        tickJob = null
        stopRecording()
        gyroAvailabilityTimeoutJob?.cancel()
        gyroAvailabilityTimeoutJob = null
        gpsNeverFixedTimeoutJob?.cancel()
        gpsNeverFixedTimeoutJob = null
        sensorManager.unregisterListener(this)
        displayManager?.unregisterDisplayListener(displayListener)
        locationRepository.stop()
        VehicleSpeedHub.stopConnectionMonitoring()
        speedModel?.close()
        speedModel = null
    }

    // --- Sensors ---

    private fun registerSensors() {
        val types = listOf(
            Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_MAGNETIC_FIELD, Sensor.TYPE_GRAVITY,
            Sensor.TYPE_ROTATION_VECTOR,
        )
        val samplingPeriodUs = (UPDATE_INTERVAL_MS * 1000).toInt()
        var anyRegistered = false
        for (type in types) {
            val sensor = sensorManager.getDefaultSensor(type)
            if (sensor != null) {
                sensorManager.registerListener(this, sensor, samplingPeriodUs)
                anyRegistered = true
            } else if (type == Sensor.TYPE_GYROSCOPE) {
                // No gyroscope hardware at all — same signal as the TS
                // source's RxJS error channel for a rejected subscription.
                hasGyroscope = false
                _state.value = _state.value.copy(hasGyroscope = false)
            }
        }
        if (!anyRegistered) {
            android.util.Log.w("TrackingService", "no motion sensors available on this device")
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            latestRotationVectorHeadingDeg = azimuthFromRotationMatrix(rotationMatrix, displayRotation)
            latestRotationVectorTimeMs = System.currentTimeMillis()
            // Android's own estimate of the heading error (radians), or -1.
            latestCompassErrorDeg = event.values.getOrNull(4)
                ?.takeIf { it >= 0f && it.isFinite() }
                ?.let { Math.toDegrees(it.toDouble()) }
            return
        }
        val v = Vector3(event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble())
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> latestAccel = v
            Sensor.TYPE_GYROSCOPE -> {
                latestGyro = v
                if (!gyroEverSeen) {
                    gyroEverSeen = true
                    hasGyroscope = true
                    _state.value = _state.value.copy(hasGyroscope = true)
                }
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                latestMag = v
                magneticAccuracy = event.accuracy
            }
            Sensor.TYPE_GRAVITY -> latestGrav = v
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor?.type == Sensor.TYPE_MAGNETIC_FIELD) magneticAccuracy = accuracy
    }

    // --- GPS ---

    private fun handleGpsFix(fix: GpsFix) {
        val blackoutEnd = blackoutEndsAtMs
        val inTestBlackout = blackoutEnd != 0L && fix.timeMs < blackoutEnd
        recorder?.row(
            mapOf(
                "t_ms" to fix.timeMs, "type" to "gps", "blackout" to inTestBlackout,
                "gps_lat" to fix.lat, "gps_lon" to fix.lon, "gps_acc" to fix.accuracy,
                "gps_speed" to fix.speedMs, "gps_bearing" to fix.headingDeg, "gps_course_usable" to fix.courseUsable,
            ),
        )
        val accurate = fix.accuracy <= ACCURATE_FIX_M
        if (blackoutEnd != 0L) {
            // Ground truth path length for the drift %; coarse fixes are
            // skipped rather than adding zig-zag.
            if (accurate) {
                blackoutLastTrueFix?.let { blackoutTruePathM += haversineDistanceM(it.lat, it.lon, fix.lat, fix.lon) }
                blackoutLastTrueFix = LatLon(fix.lat, fix.lon)
            }
            if (inTestBlackout) return // the app must not see this fix
            // Score only against GNSS-grade truth (a +/-200 m network fix
            // after a tunnel once "measured" 2359% drift).
            if (!accurate) return
            finishTestBlackout(fix, fix.timeMs)
        } else if (accurate) {
            scoreRealOutage(fix)
        }
        val accepted = coordinator.onGpsFix(fix)
        if (!accepted) return
        if (accurate) {
            latestRealFix = LatLon(fix.lat, fix.lon)
        }
        _state.value = _state.value.copy(
            gpsStatus = "live",
            fusedLatLon = coordinator.getFusedLatLon() ?: LatLon(fix.lat, fix.lon),
            gpsNeverFixedTimeout = false,
        )
        CarNavigationHub.updateFusionState(_state.value)
    }

    // --- The fusion tick loop ---

    private fun tick() {
        tickFusion()
        val rec = recorder ?: return
        val now = System.currentTimeMillis()
        val blackoutEnd = blackoutEndsAtMs
        if (blackoutEnd == 0L) {
            val lastFix = coordinator.getLastGpsFixTimeMs()
            val gnssAge = if (lastFix != 0L) (now - lastFix) / 1000.0 else null
            val driving = gnssAge != null && gnssAge < FRESH_GPS_FIX_S &&
                (coordinator.getLatestGpsSpeedMs() ?: 0.0) > BLACKOUT_MIN_START_SPEED_MS && latestRealFix != null
            // Waits for real driving: a blackout while parked says nothing.
            if (now >= nextBlackoutAtMs && driving) startTestBlackout(now)
        } else if (now > blackoutEnd + BLACKOUT_SCORE_TIMEOUT_MS) {
            finishTestBlackout(null, now)
        }
        recordTick(rec, now)
    }

    private fun recordTick(rec: DriveRecorder, now: Long) {
        val s = _state.value
        val accel = latestAccel
        val mag = latestMag
        val grav = latestGrav
        rec.row(
            mapOf(
                "t_ms" to now, "type" to "tick",
                "ax" to accel?.x, "ay" to accel?.y, "az" to accel?.z,
                "gx" to latestGyro.x, "gy" to latestGyro.y, "gz" to latestGyro.z,
                "mx" to mag?.x, "my" to mag?.y, "mz" to mag?.z,
                "grx" to grav?.x, "gry" to grav?.y, "grz" to grav?.z,
                "rv_heading" to latestRotationVectorHeadingDeg,
                "app_heading" to s.headingDeg, "app_speed_kmh" to s.modelVelocityKmh,
                "ukf_v" to s.fused?.v, "ukf_b" to s.fused?.b,
                "app_lat" to s.fusedLatLon?.lat, "app_lon" to s.fusedLatLon?.lon,
                "gnss_age_s" to s.gnssAgeSec, "inertial" to s.isInertialOnly, "blackout" to (blackoutEndsAtMs != 0L),
                "display_rot" to displayRotation,
                "model_kmh" to coordinator.getLastModelPredictionMs()?.let { it * 3.6 },
                "model_offset_kmh" to s.modelOffsetKmh,
                "compass_err_deg" to latestCompassErrorDeg, "mag_acc" to magneticAccuracy,
                "has_gps_course" to coordinator.getHasGpsCourse(), "heading_trusted" to s.headingTrusted,
                "nav_mode" to s.navigationMode.name,
                "aa_conn" to s.androidAutoConnectionState.name,
                "aa_session" to s.carAppSessionActive,
                "car_speed_perm" to s.carSpeedPermissionState.name,
                "car_speed_avail" to s.vehicleSpeedAvailability.name,
                "raw_car_speed_kmh" to s.rawVehicleSpeedKmh,
                "gnss_speed_kmh" to s.gnssSpeedKmh,
                "phone_est_speed_kmh" to s.phoneEstimatedSpeedKmh,
                "vel_source" to s.activeVelocitySource.name,
                "car_speed_age_ms" to s.vehicleSpeedAgeMs,
                "heading_unc_deg" to s.headingUncertaintyDeg,
                "ukf_pos_unc_m" to s.ukfPositionUncertaintyM,
                "fallback_reason" to s.fallbackReason,
            ),
        )
    }

    private fun tickFusion() {
        val now = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val accel = latestAccel ?: return // no sensor data yet

        val model = speedModel
        val grav = latestGrav
        if (coordinator.getOriginLatLon() != null && model != null && grav != null) {
            model.pushSample(
                SpeedModelSample(
                    accelX = accel.x, accelY = accel.y, accelZ = accel.z,
                    gravX = grav.x, gravY = grav.y, gravZ = grav.z,
                    gyroX = latestGyro.x, gyroY = latestGyro.y, gyroZ = latestGyro.z,
                ),
            )
        }
        val modelIndicatesStationary = model?.isLikelyStationary() ?: true
        val modelPredictionMs = if (coordinator.getOriginLatLon() != null) model?.predictVelocityMs() else null
        val roadConstraint = pendingRoadConstraint
        pendingRoadConstraint = null
        val carSnapshot = VehicleSpeedHub.snapshotAt(nowElapsed)

        val out = coordinator.tick(
            FusionTickInput(
                nowMs = now,
                nowElapsedMs = nowElapsed,
                accel = accel,
                gyro = latestGyro,
                mag = latestMag,
                grav = grav,
                rotationVectorHeadingDeg = latestRotationVectorHeadingDeg,
                rotationVectorTimeMs = latestRotationVectorTimeMs,
                compassErrorDeg = latestCompassErrorDeg,
                magneticAccuracy = magneticAccuracy,
                hasGyroscope = hasGyroscope,
                modelIndicatesStationary = modelIndicatesStationary,
                modelPredictionMs = modelPredictionMs,
                activeRoutePolyline = activeRoutePolyline,
                roadConstraint = roadConstraint,
                vehicleSpeedSnapshot = carSnapshot,
            ),
        )

        _state.value = _state.value.copy(
            fused = out.fused,
            headingDeg = out.headingDeg,
            headingUncertaintyDeg = out.headingUncertaintyDeg,
            uncertaintyM = out.uncertaintyM,
            ukfPositionUncertaintyM = out.ukfPositionUncertaintyM,
            gnssAgeSec = out.gnssAgeSec,
            gnssReliable = out.gnssReliable,
            isInertialOnly = out.isInertialOnly,
            modelStatus = out.modelStatus,
            modelVelocityKmh = out.modelVelocityKmh,
            fusedLatLon = out.fusedLatLon ?: _state.value.fusedLatLon,
            compassNeedsCalibration = out.compassNeedsCalibration,
            headingTrusted = out.headingTrusted,
            navigationMode = out.navigationMode,
            androidAutoConnectionState = out.androidAutoConnectionState,
            carAppSessionActive = out.carAppSessionActive,
            carSpeedPermissionState = out.carSpeedPermissionState,
            vehicleSpeedAvailability = out.vehicleSpeedAvailability,
            rawVehicleSpeedKmh = out.rawVehicleSpeedKmh,
            rawVehicleSignedSpeedKmh = out.rawVehicleSignedSpeedKmh,
            gnssSpeedKmh = out.gnssSpeedKmh,
            phoneEstimatedSpeedKmh = out.phoneEstimatedSpeedKmh,
            activeVelocitySource = out.activeVelocitySource,
            vehicleSpeedAgeMs = out.vehicleSpeedAgeMs,
            vehicleSpeedError = out.vehicleSpeedError,
            fallbackReason = out.fallbackReason,
            modelOffsetKmh = out.modelOffsetKmh,
        )
        CarNavigationHub.updateFusionState(_state.value)

        if (out.modeChangedFrom != null || now - lastDiagLogMs >= DIAG_LOG_INTERVAL_MS) {
            lastDiagLogMs = now
            val transition = out.modeChangedFrom?.let { " [${it.name} -> ${out.navigationMode.name}]" } ?: ""
            Log.d(
                DIAG_LOG_TAG,
                "mode=${out.navigationMode}$transition gnssReliable=${out.gnssReliable} aa=${out.androidAutoConnectionState} " +
                    "carAvail=${out.vehicleSpeedAvailability} carSpeed=${out.rawVehicleSpeedKmh?.let { "%.1f".format(it) }}km/h " +
                    "carAge=${out.vehicleSpeedAgeMs}ms gnssSpeed=${out.gnssSpeedKmh?.let { "%.1f".format(it) }}km/h " +
                    "phoneSpeed=${out.phoneEstimatedSpeedKmh?.let { "%.1f".format(it) }}km/h " +
                    "ukfV=${out.fused?.v?.let { "%.2f".format(it) }}m/s src=${out.activeVelocitySource} " +
                    "posUnc=${out.uncertaintyM?.let { "%.1f".format(it) }}m hdgUnc=${out.headingUncertaintyDeg?.let { "%.1f".format(it) }}deg " +
                    "reason=${out.fallbackReason}",
            )
        }
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "DHRUVA tracking", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
        val stopIntent = Intent(this, TrackingService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DHRUVA")
            .setContentText("Tracking position")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.stop_tracking), stopPendingIntent)
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.dhruvaapp.kt.TRACKING_STOP"
        private const val CHANNEL_ID = "dhruva_tracking"
        private const val NOTIFICATION_ID = 1

        fun stop(context: Context) {
            context.stopService(Intent(context, TrackingService::class.java))
        }
    }
}
