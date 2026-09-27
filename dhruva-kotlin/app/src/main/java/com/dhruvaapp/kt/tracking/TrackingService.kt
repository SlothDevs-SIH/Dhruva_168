package com.dhruvaapp.kt.tracking

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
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
import android.view.Display
import androidx.core.app.NotificationCompat
import com.dhruvaapp.kt.fusion.EulerAngles
import com.dhruvaapp.kt.fusion.FusionState
import com.dhruvaapp.kt.fusion.OrientationFilter
import com.dhruvaapp.kt.fusion.UnscentedFusionFilter
import com.dhruvaapp.kt.fusion.Vector3
import com.dhruvaapp.kt.fusion.azimuthFromRotationMatrix
import com.dhruvaapp.kt.fusion.verticalYawRateRadS
import com.dhruvaapp.kt.navigation.LatLon
import com.dhruvaapp.kt.navigation.routeHeadingNear
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
    private val orientationFilter = OrientationFilter(TARGET_UPDATE_HZ.toDouble())
    private val fusionFilter = UnscentedFusionFilter()
    private var speedModel: SpeedModel? = null

    // --- GPS-derived state (mirrors the TS refs) ---
    private lateinit var locationRepository: LocationRepository
    private var latestGpsHeadingDeg: Double? = null
    private var prevGpsFix: Triple<Double, Double, Long>? = null // lat, lon, timeMs
    private var prevGpsFixAccuracyM: Double? = null
    private var latestGpsSpeedMs: Double? = null
    private var lastGpsFixTimeMs = 0L
    private var hasSeenRealGpsSpeed = false
    private var latestGpsSpeedIsMeasured = false // latest fix carried a receiver (Doppler) speed

    // --- Position/heading state ---
    private var compassOffsetDeg = 2.0 // calibrated: brings raw heading directly to true North
    private var hasGpsCourse = false // a moving-GPS heading has been seen this session
    private var latestGpsCourseReliable = false // see isGpsCourseReliable

    // Android's own fused orientation (TYPE_ROTATION_VECTOR), preferred over
    // the raw accel+mag azimuth as the compass reference.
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
    private var fusedHeadingDeg: Double? = null
    private var originLatLon: LatLon? = null
    private var targetLatLon: LatLon? = null
    private var smoothLatLon: LatLon? = null
    private var wasInertial = false
    private var lastTickMs: Long? = null
    private var heldGpsSpeedMs = 0.0 // speed held through an outage (see holdSpeedMs)
    private val recentGpsSpeeds = RecentSpeedWindow(HOLD_AVERAGE_WINDOW_MS)
    private var outageStationaryTicks = 0
    private var outageDistanceM = 0.0 // driven since the last fresh fix
    private var lastModelPredictionMs: Double? = null // raw model output, logged for retraining
    private var modelOffsetMs = 0.0 // this phone's model offset (model - GPS), learned while GPS is live
    private var modelOffsetLearnedS = 0.0 // moving-GPS seconds the offset has been learned over
    private var lastAccurateFixTimeMs = 0L
    private var routeHeadingSegmentHint: Int? = null

    /** Latest road the UI matched during dead reckoning; consumed by the
     * next tick (set on the main thread, read on the tick thread). */
    private data class RoadConstraint(val point: LatLon, val bearingDeg: Double, val atMs: Long)
    @Volatile private var pendingRoadConstraint: RoadConstraint? = null

    /** Called by the map screen while dead reckoning on a matched major
     * road (or the active route) running the way the vehicle is heading. */
    fun applyRoadConstraint(point: LatLon, roadBearingDeg: Double) {
        pendingRoadConstraint = RoadConstraint(point, roadBearingDeg, System.currentTimeMillis())
    }
    private val mountedAtMs = System.currentTimeMillis()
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

    /** A coarse network fix during dead reckoning: not live GNSS (no speed,
     * no heading, no marker jump), just a pull toward it weighted by both
     * accuracies. Replayed on the Katraj tunnel (146 s, 1.9 km): error when
     * GPS returned 277 m with network fixes ignored, 78 m with this. */
    private fun applyNetworkFix(fix: GpsFix) {
        val origin = originLatLon ?: return
        if (!wasInertial) return // GPS is fresh; nothing to correct
        val k = networkFixGain(outageRadiusM(outageDistanceM), fix.accuracy)
        val s = fusionFilter.getState()
        val (fx, fy) = latLonToLocalXY(fix.lat, fix.lon, origin.lat, origin.lon)
        fusionFilter.setPosition(s.x + k * (fx - s.x), s.y + k * (fy - s.y))
        // The estimate is now that much more certain: shrink the radius.
        val radius = outageRadiusM(outageDistanceM) * sqrt(1 - k)
        outageDistanceM = max(0.0, (radius - 5.0) / OUTAGE_RADIUS_PER_M)
    }

    /** While recording, a real GNSS gap (tunnel, underpass) is scored the
     * same way as a simulated one when accurate GPS returns. The true path
     * is the straight line across the gap, so the drift % is slightly
     * pessimistic on a curved tunnel. */
    private fun scoreRealOutage(fix: GpsFix) {
        val rec = recorder ?: return
        val before = latestRealFix ?: return
        val gapMs = fix.timeMs - lastAccurateFixTimeMs
        if (lastAccurateFixTimeMs == 0L || gapMs < REAL_OUTAGE_SCORE_MS) return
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
        // The speed model is optional (outage speed is held GPS speed): a
        // phone that can't load it must still navigate, not crash.
        speedModel = runCatching { SpeedModel(applicationContext) }
            .onFailure { android.util.Log.e("TrackingService", "speed model failed to load; continuing without it", it) }
            .getOrNull()
        _state.value = _state.value.copy(modelStatus = if (speedModel != null) "loaded, filling window…" else "speed model unavailable")
    }

    @Volatile
    private var trackingStarted = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        // Real bug caught live (2026-09-24): a Service is a per-app
        // singleton — calling startForegroundService() again on an
        // already-running instance (e.g. every time the Activity is
        // relaunched) re-invokes onStartCommand() on the SAME instance.
        // Unconditionally calling startTracking() here launched a second
        // concurrent tick-loop coroutine + sensor registration + GPS
        // watch racing the first one on the same mutable `rows` buffer in
        // SpeedModel, producing a genuine data race (a null-array read
        // crash in SpeedModelGate.computeIsStationary from a torn read).
        // Idempotency guard: only actually start once per process.
        if (!trackingStarted) {
            trackingStarted = true
            startTracking()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        super.onDestroy()
        stopTracking()
    }

    fun setManualOrigin(lat: Double, lon: Double) {
        originLatLon = LatLon(lat, lon)
        fusionFilter.resetPosition(0.0, 0.0)
        targetLatLon = LatLon(lat, lon)
        smoothLatLon = LatLon(lat, lon)
        _state.value = _state.value.copy(
            uncertaintyM = 50.0, // honest "this is a guess" uncertainty, not GPS-grade precision
            fusedLatLon = LatLon(lat, lon),
            gpsNeverFixedTimeout = false,
        )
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
            if (originLatLon == null) {
                _state.value = _state.value.copy(gpsNeverFixedTimeout = true)
            }
        }

        locationRepository.start(serviceScope) { fix -> handleGpsFix(fix) }
        _state.value = _state.value.copy(gpsStatus = "waiting for fix…")

        tickJob = serviceScope.launch {
            while (isActive) {
                tick()
                delay(UPDATE_INTERVAL_MS)
            }
        }
    }

    private fun stopTracking() {
        tickJob?.cancel()
        stopRecording()
        gyroAvailabilityTimeoutJob?.cancel()
        gpsNeverFixedTimeoutJob?.cancel()
        sensorManager.unregisterListener(this)
        displayManager?.unregisterDisplayListener(displayListener)
        locationRepository.stop()
        speedModel?.close()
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
        if (shouldIgnoreCoarseFix(fix.accuracy, lastAccurateFixTimeMs, fix.timeMs)) {
            applyNetworkFix(fix)
            return
        }
        if (accurate) {
            latestRealFix = LatLon(fix.lat, fix.lon)
            lastAccurateFixTimeMs = fix.timeMs
        }

        lastGpsFixTimeMs = fix.timeMs

        var effectiveGpsSpeed = fix.speedMs
        var courseDistM: Double? = null
        var courseDtSec: Double? = null
        // A stale (cached) fix is neither a course source itself nor a valid
        // "previous" point: the jump from it to the first real fix would
        // read as fast motion in an arbitrary direction.
        val prev = if (fix.courseUsable) prevGpsFix else null
        if (prev != null) {
            val (prevLat, prevLon, prevTimeMs) = prev
            val dtSec = (fix.timeMs - prevTimeMs) / 1000.0
            if (dtSec > 0.2 && dtSec < 6.0) {
                val distM = haversineDistanceM(prevLat, prevLon, fix.lat, fix.lon)
                courseDistM = distM
                courseDtSec = dtSec
                effectiveGpsSpeed = effectiveGpsSpeedMs(fix.speedMs, distM, dtSec, fix.accuracy, prevGpsFixAccuracyM)
                if (distM > 0.8) {
                    latestGpsHeadingDeg = calculateBearing(prevLat, prevLon, fix.lat, fix.lon)
                }
            }
        }
        prevGpsFix = if (fix.courseUsable) Triple(fix.lat, fix.lon, fix.timeMs) else null
        prevGpsFixAccuracyM = if (fix.courseUsable) fix.accuracy else null

        // Fallback to device-provided heading if displacement didn't update it.
        fix.headingDeg?.let { heading ->
            if (heading.isFinite() && heading >= 0) {
                if (latestGpsHeadingDeg == null || ((effectiveGpsSpeed ?: 0.0) > 0.8)) {
                    latestGpsHeadingDeg = heading
                }
            }
        }

        latestGpsSpeedMs = effectiveGpsSpeed
        latestGpsSpeedIsMeasured = fix.speedMs != null
        latestGpsCourseReliable = isGpsCourseReliable(
            dopplerSpeedMs = fix.speedMs,
            hasBearing = fix.headingDeg?.let { it.isFinite() && it >= 0 } == true,
            displacementM = courseDistM,
            dtSec = courseDtSec,
            accuracyM = fix.accuracy,
        )

        _state.value = _state.value.copy(gpsStatus = "live")

        // Live GPS position — moves immediately with every fix, zero lag.
        targetLatLon = LatLon(fix.lat, fix.lon)
        smoothLatLon = LatLon(fix.lat, fix.lon)
        _state.value = _state.value.copy(fusedLatLon = LatLon(fix.lat, fix.lon))

        if (originLatLon == null) {
            originLatLon = LatLon(fix.lat, fix.lon)
            fusionFilter.resetPosition(0.0, 0.0)
            _state.value = _state.value.copy(uncertaintyM = max(fix.accuracy, 3.0))
            return
        }

        val (x, y) = latLonToLocalXY(fix.lat, fix.lon, originLatLon!!.lat, originLatLon!!.lon)
        fusionFilter.updateGpsPosition(x, y, gpsAccuracyToNoiseVariance(fix.accuracy))
    }

    // --- The fusion tick loop ---

    private fun tick() {
        tickFusion()
        val rec = recorder ?: return
        val now = System.currentTimeMillis()
        val blackoutEnd = blackoutEndsAtMs
        if (blackoutEnd == 0L) {
            val gnssAge = if (lastGpsFixTimeMs != 0L) (now - lastGpsFixTimeMs) / 1000.0 else null
            val driving = gnssAge != null && gnssAge < FRESH_GPS_FIX_S &&
                (latestGpsSpeedMs ?: 0.0) > BLACKOUT_MIN_START_SPEED_MS && latestRealFix != null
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
                "model_kmh" to lastModelPredictionMs?.let { it * 3.6 },
                "model_offset_kmh" to modelOffsetMs * 3.6,
                "compass_err_deg" to latestCompassErrorDeg, "mag_acc" to magneticAccuracy,
                "has_gps_course" to hasGpsCourse, "heading_trusted" to s.headingTrusted,
            ),
        )
    }

    private fun tickFusion() {
        val now = System.currentTimeMillis()
        // Clamped: if the coroutine scheduler stalls, an unclamped dt
        // would integrate one huge position jump. Under-integrating a
        // stalled interval beats teleporting.
        val rawDt = lastTickMs?.let { (now - it) / 1000.0 } ?: (UPDATE_INTERVAL_MS / 1000.0)
        val dt = min(rawDt, 0.5)
        lastTickMs = now

        val accel = latestAccel ?: return // no sensor data yet

        // GNSS freshness with debounced hysteresis — 14s threshold
        // prevents flapping between "GPS on"/"GPS off" across ordinary
        // 4-8s satellite-geometry/scheduling pauses.
        val hasEverHadFix = lastGpsFixTimeMs != 0L
        val gnssAge = if (hasEverHadFix) (now - lastGpsFixTimeMs) / 1000.0 else null
        val gnssIsLive = gnssAge != null && gnssAge < 14

        val euler: EulerAngles = orientationFilter.update(latestGyro, accel, latestMag, dt)
        val rawHeading = euler.headingDeg
        // Prefer the OS rotation-vector heading (steadier in the hand);
        // fall back to the accel+mag azimuth if the sensor is missing/stale.
        val rotationVectorHeading = latestRotationVectorHeadingDeg
            ?.takeIf { now - latestRotationVectorTimeMs < 1000 }
        val rawCompassHeading = ((rotationVectorHeading ?: rawHeading) - compassOffsetDeg + 360.0) % 360.0

        // Continuously integrate gyro Z into fused heading.
        val fusedHeading = fusedHeadingDeg
        if (fusedHeading == null) {
            fusedHeadingDeg = rawCompassHeading
        } else {
            // Rotation about true vertical, not the phone's z axis: z is
            // only vertical when the phone lies flat, so in an upright car
            // mount heading stopped following turns during a GPS blackout.
            val gyroYawDeltaDeg = verticalYawRateRadS(latestGyro, latestGrav) * dt * 180.0 / PI
            fusedHeadingDeg = (fusedHeading - gyroYawDeltaDeg + 360.0) % 360.0
        }

        val currentSpeedMs = latestGpsSpeedMs ?: 0.0
        // Heading pulls use only a fresh fix. gnssIsLive keeps its 14 s
        // hysteresis for status, but pulling toward the last (stale) GPS
        // heading for 14 s into a tunnel erased any turn made there
        // (ml/pipeline_eval.py: median drift 53% -> 37% over 14 windows).
        val gpsFixIsFresh = gnssAge != null && gnssAge < FRESH_GPS_FIX_S
        val hasGpsMotion = gpsFixIsFresh && currentSpeedMs > 0.6 && latestGpsCourseReliable

        // "No estimate" is now null (LocationRepository maps !hasSpeed()), so a
        // receiver-reported speed — including 0 — is a real measurement and is
        // trusted straight away. Before, only a speed > 0.6 m/s made GPS speed
        // "trustworthy", so indoors (Doppler honestly 0) the app fell back to
        // the speed model, whose first prediction after start was ~30 km/h.
        if (currentSpeedMs > 0.6) {
            hasSeenRealGpsSpeed = true
        }
        val gpsSpeedIsTrustworthy = hasSeenRealGpsSpeed || (gpsFixIsFresh && latestGpsSpeedIsMeasured)

        val gpsHeading = latestGpsHeadingDeg
        if (hasGpsMotion && gpsHeading != null) {
            val diff = angleDiffDeg(gpsHeading, fusedHeadingDeg!!)
            fusedHeadingDeg = (fusedHeadingDeg!! + 0.35 * diff + 360.0) % 360.0
            hasGpsCourse = true
        } else if (!hasGpsCourse && !hasGpsMotion &&
            magneticAccuracy != SensorManager.SENSOR_STATUS_UNRELIABLE
        ) {
            // No GPS course yet: the compass is the only absolute direction.
            // Applied even with no/stale GPS (indoors, before the first fix)
            // — requiring a fresh fix left the arrow on pure gyro there, and
            // gyro bias made it slowly rotate on its own. Once a GPS course
            // exists (driving), this never runs, so blackout accuracy is
            // unaffected.
            // Compass only until the first GPS course: inside a car it is
            // badly distorted (IO-VNBD: ~163 deg +/- 56 deg off the real
            // course), so pulling toward it at every red light corrupted a
            // good GPS-derived heading (ml/drift_benchmark.py, 341 test
            // blackouts: p90 drift 83% -> 71%).
            val diff = angleDiffDeg(rawCompassHeading, fusedHeadingDeg!!)
            if (abs(diff) > 2) {
                fusedHeadingDeg = (fusedHeadingDeg!! + 0.08 * diff + 360.0) % 360.0
            }
        }
        // GPS off: fusedHeadingDeg continues integrating gyro Z as-is,
        // pulled toward the matched road's direction when there is one.
        val roadConstraint = pendingRoadConstraint?.takeIf { !gpsFixIsFresh && now - it.atMs < 500 }
        pendingRoadConstraint = null
        if (roadConstraint != null) {
            val target = roadAlignedHeadingDeg(fusedHeadingDeg!!, roadConstraint.bearingDeg)
            fusedHeadingDeg = (fusedHeadingDeg!! + ROAD_HEADING_GAIN * angleDiffDeg(target, fusedHeadingDeg!!) + 360.0) % 360.0
        }

        var currentHeadingDeg = fusedHeadingDeg!!

        val origin = originLatLon
        if (origin == null) {
            // Waiting for first GPS fix — hold clean initial uncertainty
            // rather than dead-reckon into an imaginary frame.
            _state.value = _state.value.copy(
                headingDeg = currentHeadingDeg,
                uncertaintyM = 5.0,
                compassNeedsCalibration = magneticAccuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW,
                headingTrusted = isHeadingTrusted(hasGpsCourse, magneticAccuracy, latestCompassErrorDeg),
            )
            return
        }

        // Tier 3 gyro-less fallback: with no gyroscope, fusedHeadingDeg
        // above never actually integrated yaw (gyroYawDeltaDeg is always
        // 0 from an all-zero reading) — silently frozen at whatever GPS
        // course-over-ground last set it. Substitute the active route's
        // own bearing during a blackout instead of dead-reckoning on a
        // stale heading; hold frozen (never hallucinate) with no route.
        val route = activeRoutePolyline
        if (hasGyroscope == false && !gnssIsLive && route != null) {
            val priorState = fusionFilter.getState()
            val priorLatLon = localXYToLatLon(priorState.x, priorState.y, origin.lat, origin.lon)
            val routeHeading = routeHeadingNear(priorLatLon, route, 35.0, routeHeadingSegmentHint)
            if (routeHeading != null) {
                routeHeadingSegmentHint = routeHeading.segmentIndex
                currentHeadingDeg = routeHeading.headingDeg
                fusedHeadingDeg = routeHeading.headingDeg
            }
        }
        val headingRad = currentHeadingDeg * PI / 180.0

        // Push a sample into the speed model's rolling window.
        val model = speedModel
        val grav = latestGrav
        if (model != null && grav != null) {
            model.pushSample(
                SpeedModelSample(
                    accelX = accel.x, accelY = accel.y, accelZ = accel.z,
                    gravX = grav.x, gravY = grav.y, gravZ = grav.z,
                    gyroX = latestGyro.x, gyroY = latestGyro.y, gyroZ = latestGyro.z,
                ),
            )
        }

        // Single unified stationary determination, applied once before
        // predict() — downstream branches reuse this same flag rather
        // than recomputing/reapplying their own zero-velocity update,
        // which would double-count the same observation and over-shrink
        // covariance (the 2026-09-07 crash's failure class).
        val modelIndicatesStationary = model?.isLikelyStationary() ?: true
        outageStationaryTicks = if (modelIndicatesStationary) outageStationaryTicks + 1 else 0
        if (gpsFixIsFresh && gpsSpeedIsTrustworthy) {
            recentGpsSpeeds.add(now, currentSpeedMs)
            heldGpsSpeedMs = holdSpeedMs(currentSpeedMs, recentGpsSpeeds.mean(now) ?: currentSpeedMs)
        }
        val isStationaryNow = if (gnssIsLive) {
            if (gpsSpeedIsTrustworthy) currentSpeedMs < 0.25 else modelIndicatesStationary
        } else {
            outageStationaryTicks >= OUTAGE_STOP_CONFIRM_TICKS
        }
        if (isStationaryNow) {
            fusionFilter.updateVelocityObservation(0.0, if (gnssIsLive) 0.3 else 1.0)
        }
        fusionFilter.predict(headingRad, dt)

        if (gnssIsLive) {
            val isStationary = isStationaryNow
            val modelPredictionMs = model?.predictVelocityMs()
            lastModelPredictionMs = modelPredictionMs
            // Learn the model's per-phone offset against real GPS speed while
            // moving (a stopped window short-circuits the model to 0).
            if (modelPredictionMs != null && gpsFixIsFresh && gpsSpeedIsTrustworthy && currentSpeedMs > 2.0) {
                modelOffsetMs = updatedModelOffsetMs(modelOffsetMs, modelPredictionMs, currentSpeedMs, dt)
                modelOffsetLearnedS += dt
            }
            val modelFallbackMs = modelPredictionMs ?: 0.0
            val effectiveSpeedMs = if (isStationary) {
                0.0
            } else if (gpsSpeedIsTrustworthy) {
                currentSpeedMs
            } else {
                max(currentSpeedMs, modelFallbackMs)
            }
            val statusText = if (isStationary) "stationary (0 km/h)" else "GPS live (${"%.1f".format(effectiveSpeedMs * 3.6)} km/h)"
            _state.value = _state.value.copy(modelStatus = statusText, modelVelocityKmh = effectiveSpeedMs * 3.6)

            if (!isStationary) {
                fusionFilter.updateVelocityObservation(effectiveSpeedMs, 0.8)
                // Bias calibration (see UnscentedFusionFilter's doc
                // comment): with v now pinned above, this attributes most
                // of the residual to the bias state instead.
                if (modelPredictionMs != null && modelPredictionMs > 0) {
                    fusionFilter.updateModelVelocityObservation(modelPredictionMs, SPEED_MODEL_MEASUREMENT_NOISE)
                }
            }
        } else {
            // Dead reckoning (GPS off): hold the last GPS speed, zero only
            // on a confirmed stop — see outageSpeedMs for why not the model.
            // The model still runs so its output is logged for retraining.
            // ML fusion: half the held GPS speed, half the mount-augmented
            // model's speed with this phone's offset removed (see
            // MODEL_BLEND_SHARE for the evidence).
            lastModelPredictionMs = model?.predictVelocityMs()
            val stopped = isStationaryNow
            val effectiveSpeedMs = blendedOutageSpeedMs(
                heldGpsSpeedMs, lastModelPredictionMs, modelOffsetMs, outageStationaryTicks, modelOffsetLearnedS,
            )
            val source = if (modelOffsetLearnedS >= MODEL_OFFSET_MIN_LEARNED_S) "GPS+ML" else "held"
            val statusText = if (stopped) "dead-reckoning stationary" else "dead-reckoning (${"%.1f".format(effectiveSpeedMs * 3.6)} km/h, $source)"
            _state.value = _state.value.copy(modelStatus = statusText, modelVelocityKmh = effectiveSpeedMs * 3.6)
            if (!stopped) {
                fusionFilter.updateVelocityObservation(effectiveSpeedMs, 0.8)
            }
            // Stopped: the pre-predict zero-velocity update covered it.
        }

        var fusionState = fusionFilter.getState()
        if (roadConstraint != null && wasInertial) {
            // Sideways correction: the matched point is the dead-reckoned
            // position projected onto the road, so this closes cross-track
            // error and leaves along-track progress alone.
            val (rx, ry) = latLonToLocalXY(roadConstraint.point.lat, roadConstraint.point.lon, origin.lat, origin.lon)
            crossTrackOffsetM(rx - fusionState.x, ry - fusionState.y, roadConstraint.bearingDeg)?.let { (cx, cy) ->
                fusionFilter.setPosition(fusionState.x + ROAD_POSITION_GAIN * cx, fusionState.y + ROAD_POSITION_GAIN * cy)
                fusionState = fusionFilter.getState()
            }
        }

        outageDistanceM = if (gpsFixIsFresh) 0.0 else outageDistanceM + fusionState.v * dt
        val stableRadius = if (gpsFixIsFresh) 5.0 else outageRadiusM(outageDistanceM)

        val uptimeSec = (now - mountedAtMs) / 1000.0
        val inertialOnly = gnssAge?.let { it > 14 } ?: (uptimeSec > 12)

        _state.value = _state.value.copy(
            headingDeg = currentHeadingDeg,
            fused = fusionState,
            uncertaintyM = stableRadius,
            gnssAgeSec = gnssAge,
            isInertialOnly = inertialOnly,
            compassNeedsCalibration = magneticAccuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW,
            headingTrusted = isHeadingTrusted(hasGpsCourse, magneticAccuracy, latestCompassErrorDeg),
        )

        // GPS <-> dead-reckoning hand-over, as soon as the fix goes stale
        // (FRESH_GPS_FIX_S), not after the 14 s "GNSS lost" status delay:
        // for those 14 s the marker used to sit frozen on the last fix
        // (~200 m behind at 50 km/h), and dead reckoning then restarted
        // from there. Re-anchor at the filter's own estimate instead, which
        // has kept moving since the last fix.
        if (!gpsFixIsFresh && !wasInertial) {
            originLatLon?.let { o ->
                val here = localXYToLatLon(fusionState.x, fusionState.y, o.lat, o.lon)
                if (here.lat.isFinite() && here.lon.isFinite()) {
                    originLatLon = here
                    fusionFilter.setPosition(0.0, 0.0) // keeps the speed
                    fusionState = fusionFilter.getState()
                }
            }
            wasInertial = true
        } else if (gpsFixIsFresh && wasInertial) {
            wasInertial = false
        }

        val anchoredOrigin = originLatLon ?: return
        if (gpsFixIsFresh && targetLatLon != null) {
            // GPS live: direct 1:1 sync with the fix, zero lag.
            smoothLatLon = targetLatLon
            _state.value = _state.value.copy(fusedLatLon = targetLatLon)
        } else {
            // GPS off: suppress drift while stationary during the outage.
            val isStationaryDeadReckon = fusionState.v < 0.25
            if (isStationaryDeadReckon && smoothLatLon != null) {
                _state.value = _state.value.copy(fusedLatLon = smoothLatLon)
                return
            }

            val projected = localXYToLatLon(fusionState.x, fusionState.y, anchoredOrigin.lat, anchoredOrigin.lon)
            val valid = projected.lat.isFinite() && projected.lon.isFinite() &&
                abs(projected.lat) <= 90 && abs(projected.lon) <= 180
            if (valid) {
                val currentSmooth = smoothLatLon
                smoothLatLon = if (currentSmooth == null) {
                    projected
                } else {
                    val alpha = 0.80
                    LatLon(
                        lat = currentSmooth.lat + alpha * (projected.lat - currentSmooth.lat),
                        lon = currentSmooth.lon + alpha * (projected.lon - currentSmooth.lon),
                    )
                }
                _state.value = _state.value.copy(fusedLatLon = smoothLatLon)
            } else if (smoothLatLon != null) {
                // Defense in depth: never let the marker disappear if
                // projected coordinates ever drift out of [-90,90]/[-180,180].
                _state.value = _state.value.copy(fusedLatLon = smoothLatLon)
            }
        }
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "DHRUVA tracking", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DHRUVA")
            .setContentText("Tracking position")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "dhruva_tracking"
        private const val NOTIFICATION_ID = 1
    }
}
