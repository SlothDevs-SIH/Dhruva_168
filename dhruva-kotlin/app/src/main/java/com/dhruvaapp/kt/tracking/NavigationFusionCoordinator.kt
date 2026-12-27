package com.dhruvaapp.kt.tracking

import com.dhruvaapp.kt.auto.AndroidAutoConnectionState
import com.dhruvaapp.kt.auto.CarSpeedPermissionState
import com.dhruvaapp.kt.auto.VEHICLE_SPEED_STALE_MS
import com.dhruvaapp.kt.auto.VehicleSpeedAvailability
import com.dhruvaapp.kt.auto.VehicleSpeedSnapshot
import com.dhruvaapp.kt.auto.metersPerSecondToKmh
import com.dhruvaapp.kt.auto.sampleAgeMs
import com.dhruvaapp.kt.auto.vehicleSpeedMeasurementVariance
import com.dhruvaapp.kt.fusion.EulerAngles
import com.dhruvaapp.kt.fusion.FusionState
import com.dhruvaapp.kt.fusion.NavigationMode
import com.dhruvaapp.kt.fusion.NavigationModeController
import com.dhruvaapp.kt.fusion.OrientationFilter
import com.dhruvaapp.kt.fusion.PhoneInertialVelocityPropagator
import com.dhruvaapp.kt.fusion.UnscentedFusionFilter
import com.dhruvaapp.kt.fusion.Vector3
import com.dhruvaapp.kt.fusion.VelocitySource
import com.dhruvaapp.kt.fusion.verticalYawRateRadS
import com.dhruvaapp.kt.navigation.LatLon
import com.dhruvaapp.kt.navigation.routeHeadingNear
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Measurement noise (variance, (m/s)^2) for the speed model's biased velocity observation. */
internal const val COORDINATOR_SPEED_MODEL_NOISE = 2.0

/** Heading-driven outage radius growth (m/m) when raw vehicle speed is available (~3 deg drift). */
internal const val VEHICLE_SPEED_OUTAGE_RADIUS_PER_M = 0.05

/** Typical smartphone MEMS gyro drift rate (deg/s) for honest heading-uncertainty growth. */
internal const val GYRO_DRIFT_STD_DEG_PER_S = 0.15

/** Max GPS fix age considered reliable/fresh for GNSS_PRIMARY mode. */
internal const val COORDINATOR_FRESH_GPS_FIX_S = 3.0

/** Compass error threshold (deg) and magnetic accuracy constant (matches SensorManager values). */
private const val STATUS_ACCURACY_UNRELIABLE = 0
private const val STATUS_ACCURACY_LOW = 1
private const val EARTH_RADIUS_M = 6371000.0

/** Agreement check: reject vehicle speed == 0 in GNSS_PRIMARY if GNSS reports clear motion above this. */
internal const val VEHICLE_ZERO_DISAGREEMENT_GNSS_MS = 2.0

private fun localXY(lat: Double, lon: Double, originLat: Double, originLon: Double): Pair<Double, Double> {
    val lat0 = originLat * PI / 180
    val lon0 = originLon * PI / 180
    val latR = lat * PI / 180
    val lonR = lon * PI / 180
    return (EARTH_RADIUS_M * (lonR - lon0) * cos(lat0)) to (EARTH_RADIUS_M * (latR - lat0))
}

internal fun coordGpsAccuracyToNoiseVariance(accuracyMetres: Double): Double {
    val effectiveStd = min(max(accuracyMetres * 0.2, 1.2), 3.0)
    return effectiveStd * effectiveStd
}

data class RoadConstraintInput(
    val point: LatLon,
    val bearingDeg: Double,
    val atMs: Long,
)

data class FusionTickInput(
    val nowMs: Long,
    val nowElapsedMs: Long,
    val accel: Vector3,
    val gyro: Vector3,
    val mag: Vector3?,
    val grav: Vector3?,
    val rotationVectorHeadingDeg: Double?,
    val rotationVectorTimeMs: Long,
    val compassErrorDeg: Double?,
    val magneticAccuracy: Int,
    val hasGyroscope: Boolean?,
    val modelIndicatesStationary: Boolean,
    val modelPredictionMs: Double?,
    val activeRoutePolyline: List<Pair<Double, Double>>?,
    val roadConstraint: RoadConstraintInput?,
    val vehicleSpeedSnapshot: VehicleSpeedSnapshot,
)

data class FusionTickOutput(
    val fused: FusionState?,
    val headingDeg: Double?,
    val headingUncertaintyDeg: Double?,
    val uncertaintyM: Double?,
    val ukfPositionUncertaintyM: Double?,
    val gnssAgeSec: Double?,
    val gnssReliable: Boolean,
    val isInertialOnly: Boolean,
    val modelStatus: String,
    val modelVelocityKmh: Double?,
    val fusedLatLon: LatLon?,
    val compassNeedsCalibration: Boolean,
    val headingTrusted: Boolean,
    val navigationMode: NavigationMode,
    val activeVelocitySource: VelocitySource,
    val fallbackReason: String,
    val androidAutoConnectionState: AndroidAutoConnectionState,
    val carAppSessionActive: Boolean,
    val carSpeedPermissionState: CarSpeedPermissionState,
    val vehicleSpeedAvailability: VehicleSpeedAvailability,
    val rawVehicleSpeedKmh: Double?,
    val rawVehicleSignedSpeedKmh: Double?,
    val vehicleSpeedAgeMs: Long?,
    val vehicleSpeedError: String?,
    val gnssSpeedKmh: Double?,
    val phoneEstimatedSpeedKmh: Double?,
    val modelOffsetKmh: Double,
    val hasGpsCourse: Boolean,
    val modeChangedFrom: NavigationMode? = null,
)

/**
 * Pure-Kotlin sensor-fusion & mode-switching coordinator used directly by
 * [TrackingService] and exercised identically by JVM unit tests.
 *
 * Strictly preserves:
 * - The existing 4-state [UnscentedFusionFilter] (never replaced; never reset on mode switch).
 * - Existing [OrientationFilter], [verticalYawRateRadS], stationary gate, and map-matching contract.
 * - Existing ML model (unmodified; calibrated bias `b` and `modelOffsetMs` learned online).
 * - Zero new minimum-speed thresholds (valid 0.0 m/s raw vehicle speed is accepted immediately).
 */
class NavigationFusionCoordinator(
    private val targetUpdateHz: Int = TARGET_UPDATE_HZ,
    private val mountedAtMs: Long = 0L,
    val fusionFilter: UnscentedFusionFilter = UnscentedFusionFilter(),
    private val orientationFilter: OrientationFilter = OrientationFilter(targetUpdateHz.toDouble()),
    val inertialPropagator: PhoneInertialVelocityPropagator = PhoneInertialVelocityPropagator(),
) {
    private val updateIntervalSec = 1.0 / targetUpdateHz
    private val compassOffsetDeg = 2.0

    // --- GNSS state ---
    private var latestGpsHeadingDeg: Double? = null
    private var prevGpsFix: Triple<Double, Double, Long>? = null
    private var prevGpsFixAccuracyM: Double? = null
    private var latestGpsSpeedMs: Double? = null
    private var latestGpsAccuracyM: Double? = null
    private var lastGpsFixTimeMs = 0L
    private var lastAccurateFixTimeMs = 0L
    private var hasSeenRealGpsSpeed = false
    private var latestGpsSpeedIsMeasured = false
    private var latestGpsCourseReliable = false

    // --- Position & heading state ---
    private var hasGpsCourse = false
    private var fusedHeadingDeg: Double? = null
    private var headingUncertaintyDeg = 30.0
    private var originLatLon: LatLon? = null
    private var targetLatLon: LatLon? = null
    private var smoothLatLon: LatLon? = null
    private var wasInertial = false
    private var previousMode: NavigationMode? = null
    private var lastTickMs: Long? = null
    private var routeHeadingSegmentHint: Int? = null

    // --- Speed / outage / calibration state ---
    private var heldGpsSpeedMs = 0.0
    private val recentGpsSpeeds = RecentSpeedWindow(HOLD_AVERAGE_WINDOW_MS)
    private var outageStationaryTicks = 0
    private var outageUncertaintyM = 5.0
    private var lastModelPredictionMs: Double? = null
    private var modelOffsetMs = 0.0
    private var modelOffsetLearnedS = 0.0
    private var lastReliableVelocityMs = 0.0

    fun getLastAccurateFixTimeMs(): Long = lastAccurateFixTimeMs
    fun getLastGpsFixTimeMs(): Long = lastGpsFixTimeMs
    fun getOriginLatLon(): LatLon? = originLatLon
    fun getFusedLatLon(): LatLon? = smoothLatLon
    fun getModelOffsetMs(): Double = modelOffsetMs
    fun getLastModelPredictionMs(): Double? = lastModelPredictionMs
    fun getHasGpsCourse(): Boolean = hasGpsCourse
    fun getLatestGpsSpeedMs(): Double? = latestGpsSpeedMs
    fun getCurrentMode(): NavigationMode? = previousMode

    fun setManualOrigin(lat: Double, lon: Double) {
        originLatLon = LatLon(lat, lon)
        fusionFilter.resetPosition(0.0, 0.0)
        targetLatLon = LatLon(lat, lon)
        smoothLatLon = LatLon(lat, lon)
        outageUncertaintyM = 50.0
    }

    /**
     * Handles a non-blacked-out GPS fix. Coarse network fixes are routed to
     * [applyNetworkFix] without pretending GNSS is live.
     *
     * Returns true if the fix was accepted as GNSS (not ignored as coarse).
     */
    fun onGpsFix(fix: GpsFix): Boolean {
        if (shouldIgnoreCoarseFix(fix.accuracy, lastAccurateFixTimeMs, fix.timeMs)) {
            applyNetworkFix(fix)
            return false
        }
        val accurate = fix.accuracy <= ACCURATE_FIX_M
        if (accurate) {
            lastAccurateFixTimeMs = fix.timeMs
        }

        lastGpsFixTimeMs = fix.timeMs
        latestGpsAccuracyM = fix.accuracy

        var effectiveGpsSpeed = fix.speedMs
        var courseDistM: Double? = null
        var courseDtSec: Double? = null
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

        targetLatLon = LatLon(fix.lat, fix.lon)
        smoothLatLon = LatLon(fix.lat, fix.lon)

        if (originLatLon == null) {
            originLatLon = LatLon(fix.lat, fix.lon)
            fusionFilter.resetPosition(0.0, 0.0)
            outageUncertaintyM = max(fix.accuracy, 3.0)
            return true
        }

        val (x, y) = localXY(fix.lat, fix.lon, originLatLon!!.lat, originLatLon!!.lon)
        fusionFilter.updateGpsPosition(x, y, coordGpsAccuracyToNoiseVariance(fix.accuracy))
        return true
    }

    /** Weak position pull for coarse cell/Wi-Fi network fixes during dead reckoning. */
    private fun applyNetworkFix(fix: GpsFix) {
        val origin = originLatLon ?: return
        if (!wasInertial) return
        val k = networkFixGain(outageUncertaintyM, fix.accuracy)
        val s = fusionFilter.getState()
        val (fx, fy) = localXY(fix.lat, fix.lon, origin.lat, origin.lon)
        fusionFilter.setPosition(s.x + k * (fx - s.x), s.y + k * (fy - s.y))
        outageUncertaintyM = max(5.0, outageUncertaintyM * sqrt(1.0 - k))
    }

    fun tick(input: FusionTickInput): FusionTickOutput {
        val now = input.nowMs
        val rawDt = lastTickMs?.let { (now - it) / 1000.0 } ?: updateIntervalSec
        val dt = min(max(rawDt, 0.0), 0.5)
        lastTickMs = now

        val hasEverHadFix = lastGpsFixTimeMs != 0L
        val gnssAge = if (hasEverHadFix) (now - lastGpsFixTimeMs) / 1000.0 else null
        val gpsFixIsFresh = gnssAge != null && gnssAge < COORDINATOR_FRESH_GPS_FIX_S
        val gnssAccuracyOk = (latestGpsAccuracyM ?: Double.POSITIVE_INFINITY) <= COARSE_FIX_M
        val gnssReliable = gpsFixIsFresh && gnssAccuracyOk

        // Evaluate raw vehicle speed freshness dynamically at this tick's monotonic timestamp.
        val carSnap = input.vehicleSpeedSnapshot
        val latestValidCarSample = carSnap.latestValidSample
        val carAgeMs = latestValidCarSample?.let { sampleAgeMs(it, input.nowElapsedMs) }
        val hasFreshValidCarSpeed = latestValidCarSample != null &&
            latestValidCarSample.isValid &&
            latestValidCarSample.speedMetersPerSecond != null &&
            carAgeMs != null &&
            carAgeMs <= VEHICLE_SPEED_STALE_MS
        val effectiveCarAvailability = when {
            hasFreshValidCarSpeed -> VehicleSpeedAvailability.AVAILABLE
            latestValidCarSample != null && carAgeMs != null && carAgeMs > VEHICLE_SPEED_STALE_MS -> VehicleSpeedAvailability.STALE
            else -> carSnap.availability
        }
        val rawCarSpeedMs = if (hasFreshValidCarSpeed) latestValidCarSample!!.speedMetersPerSecond else null
        val rawCarSignedSpeedMs = carSnap.lastReceivedSample?.rawSignedMetersPerSecond
            ?.takeIf { carSnap.lastReceivedSample.isReverse }
            ?: rawCarSpeedMs

        val currentGpsSpeedMs = latestGpsSpeedMs ?: 0.0
        if (currentGpsSpeedMs > 0.6) {
            hasSeenRealGpsSpeed = true
        }
        val gpsSpeedIsTrustworthy = hasSeenRealGpsSpeed || (gnssReliable && latestGpsSpeedIsMeasured)
        val vehicleDisagreement = gnssReliable &&
            gpsSpeedIsTrustworthy &&
            currentGpsSpeedMs > VEHICLE_ZERO_DISAGREEMENT_GNSS_MS &&
            rawCarSpeedMs == 0.0
        val usableCarSpeedMs = if (vehicleDisagreement) null else rawCarSpeedMs

        val modeDecision = NavigationModeController.selectMode(
            gnssReliable = gnssReliable,
            hasEverHadGnssFix = hasEverHadFix,
            connectionState = carSnap.connectionState,
            permissionState = carSnap.permissionState,
            vehicleSpeedAvailability = effectiveCarAvailability,
            hasFreshValidVehicleSpeed = usableCarSpeedMs != null,
            vehicleSpeedDisagreement = vehicleDisagreement,
        )
        val mode = modeDecision.mode
        val modeChangedFrom = if (previousMode != null && previousMode != mode) previousMode else null

        // --- Orientation / Heading (phone gyro continuously integrated) ---
        val euler: EulerAngles = orientationFilter.update(input.gyro, input.accel, input.mag, dt)
        val rotationVectorHeading = input.rotationVectorHeadingDeg
            ?.takeIf { now - input.rotationVectorTimeMs < 1000 }
        val rawCompassHeading = ((rotationVectorHeading ?: euler.headingDeg) - compassOffsetDeg + 360.0) % 360.0

        val existingHeading = fusedHeadingDeg
        if (existingHeading == null) {
            fusedHeadingDeg = rawCompassHeading
        } else {
            val gyroYawDeltaDeg = verticalYawRateRadS(input.gyro, input.grav) * dt * 180.0 / PI
            fusedHeadingDeg = (existingHeading - gyroYawDeltaDeg + 360.0) % 360.0
        }

        val hasGpsMotion = gnssReliable && currentGpsSpeedMs > 0.6 && latestGpsCourseReliable
        val gpsHeading = latestGpsHeadingDeg
        if (hasGpsMotion && gpsHeading != null) {
            val diff = angleDiffDeg(gpsHeading, fusedHeadingDeg!!)
            fusedHeadingDeg = (fusedHeadingDeg!! + 0.35 * diff + 360.0) % 360.0
            hasGpsCourse = true
            headingUncertaintyDeg = 5.0
        } else if (!hasGpsCourse && !hasGpsMotion && input.magneticAccuracy != STATUS_ACCURACY_UNRELIABLE) {
            val diff = angleDiffDeg(rawCompassHeading, fusedHeadingDeg!!)
            if (abs(diff) > 2) {
                fusedHeadingDeg = (fusedHeadingDeg!! + 0.08 * diff + 360.0) % 360.0
            }
            headingUncertaintyDeg = input.compassErrorDeg?.takeIf { it.isFinite() && it >= 0.0 }
                ?: if (input.magneticAccuracy <= STATUS_ACCURACY_LOW) 45.0 else 15.0
        } else if (!gnssReliable) {
            // Honest heading-uncertainty growth during GNSS outage (continuous across Mode 2 <-> Mode 3).
            val drift = GYRO_DRIFT_STD_DEG_PER_S * dt
            headingUncertaintyDeg = min(180.0, sqrt(headingUncertaintyDeg * headingUncertaintyDeg + drift * drift))
        } else {
            headingUncertaintyDeg = input.compassErrorDeg?.takeIf { it.isFinite() && it >= 0.0 }
                ?: if (input.magneticAccuracy <= STATUS_ACCURACY_LOW) 45.0 else 15.0
        }

        val roadConstraint = input.roadConstraint?.takeIf { !gnssReliable && now - it.atMs < 500 }
        if (roadConstraint != null) {
            val target = roadAlignedHeadingDeg(fusedHeadingDeg!!, roadConstraint.bearingDeg)
            fusedHeadingDeg = (fusedHeadingDeg!! + ROAD_HEADING_GAIN * angleDiffDeg(target, fusedHeadingDeg!!) + 360.0) % 360.0
        }

        var currentHeadingDeg = fusedHeadingDeg!!
        val compassNeedsCalibration = input.magneticAccuracy <= STATUS_ACCURACY_LOW
        val headingTrusted = isHeadingTrusted(hasGpsCourse, input.magneticAccuracy, input.compassErrorDeg)

        val origin = originLatLon
        if (origin == null) {
            // Waiting for first GPS fix (or manual origin) — never hallucinate a lat/lon origin.
            previousMode = mode
            val rawCarKmh = rawCarSpeedMs?.let { metersPerSecondToKmh(it) }
            val fallbackReason = if (mode == NavigationMode.VEHICLE_SPEED_ASSISTED) {
                "awaiting_initial_origin_with_vehicle_speed"
            } else {
                modeDecision.fallbackReason
            }
            return FusionTickOutput(
                fused = null,
                headingDeg = currentHeadingDeg,
                headingUncertaintyDeg = headingUncertaintyDeg,
                uncertaintyM = 5.0,
                ukfPositionUncertaintyM = fusionFilter.getPositionUncertaintyMetres(),
                gnssAgeSec = gnssAge,
                gnssReliable = gnssReliable,
                isInertialOnly = mode == NavigationMode.PHONE_INERTIAL_FALLBACK,
                modelStatus = when (mode) {
                    NavigationMode.VEHICLE_SPEED_ASSISTED -> "car speed ready (${"%.1f".format(rawCarKmh ?: 0.0)} km/h), awaiting origin"
                    else -> "awaiting first fix…"
                },
                modelVelocityKmh = rawCarKmh,
                fusedLatLon = null,
                compassNeedsCalibration = compassNeedsCalibration,
                headingTrusted = headingTrusted,
                navigationMode = mode,
                activeVelocitySource = modeDecision.activeVelocitySource,
                fallbackReason = fallbackReason,
                androidAutoConnectionState = carSnap.connectionState,
                carAppSessionActive = carSnap.carAppSessionActive,
                carSpeedPermissionState = carSnap.permissionState,
                vehicleSpeedAvailability = effectiveCarAvailability,
                rawVehicleSpeedKmh = rawCarKmh,
                rawVehicleSignedSpeedKmh = rawCarSignedSpeedMs?.let { metersPerSecondToKmh(it) },
                vehicleSpeedAgeMs = carAgeMs,
                vehicleSpeedError = carSnap.lastError ?: carSnap.lastRejectedReason,
                gnssSpeedKmh = latestGpsSpeedMs?.let { metersPerSecondToKmh(it) },
                phoneEstimatedSpeedKmh = lastModelPredictionMs?.let { metersPerSecondToKmh(it) },
                modelOffsetKmh = metersPerSecondToKmh(modelOffsetMs),
                hasGpsCourse = hasGpsCourse,
                modeChangedFrom = modeChangedFrom,
            )
        }

        // Tier-3 gyro-less fallback: substitute active route bearing during GNSS outage.
        val route = input.activeRoutePolyline
        if (input.hasGyroscope == false && !gnssReliable && route != null) {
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

        val modelPredictionMs = input.modelPredictionMs
        lastModelPredictionMs = modelPredictionMs

        // Track stationary ticks for Mode 3 ZUPT (existing SpeedModelGate thresholds preserved).
        outageStationaryTicks = if (input.modelIndicatesStationary) outageStationaryTicks + 1 else 0
        if (gnssReliable && gpsSpeedIsTrustworthy) {
            recentGpsSpeeds.add(now, currentGpsSpeedMs)
            heldGpsSpeedMs = holdSpeedMs(currentGpsSpeedMs, recentGpsSpeeds.mean(now) ?: currentGpsSpeedMs)
        }

        // Seamless transition into PHONE_INERTIAL_FALLBACK: initialize ONCE from the last
        // reliable velocity estimate (never reset UKF state, position, heading, or route).
        if (mode == NavigationMode.PHONE_INERTIAL_FALLBACK && previousMode != NavigationMode.PHONE_INERTIAL_FALLBACK) {
            val currentUkfV = fusionFilter.getState().v
            val seedV = when {
                currentUkfV.isFinite() && currentUkfV > 0.0 -> currentUkfV
                lastReliableVelocityMs.isFinite() -> lastReliableVelocityMs
                else -> 0.0
            }
            inertialPropagator.initializeFallback(seedV)
        }

        // Single unified pre-predict stationary determination (never double-count ZUPT).
        val isStationaryNow = when (mode) {
            NavigationMode.GNSS_PRIMARY -> when {
                usableCarSpeedMs != null -> usableCarSpeedMs == 0.0
                gpsSpeedIsTrustworthy -> currentGpsSpeedMs < 0.25
                else -> input.modelIndicatesStationary
            }
            NavigationMode.VEHICLE_SPEED_ASSISTED -> usableCarSpeedMs == 0.0
            NavigationMode.PHONE_INERTIAL_FALLBACK -> outageStationaryTicks >= OUTAGE_STOP_CONFIRM_TICKS
        }

        if (isStationaryNow) {
            val zuptVariance = when (mode) {
                NavigationMode.GNSS_PRIMARY -> 0.3
                NavigationMode.VEHICLE_SPEED_ASSISTED -> vehicleSpeedMeasurementVariance(carAgeMs ?: 0L)
                NavigationMode.PHONE_INERTIAL_FALLBACK -> 1.0
            }
            fusionFilter.updateVelocityObservation(0.0, zuptVariance)
            if (mode == NavigationMode.PHONE_INERTIAL_FALLBACK) {
                inertialPropagator.onStationaryConfirmed()
            }
        }

        fusionFilter.predict(headingRad, dt)

        // Post-predict velocity updates & calibration per explicit navigation mode.
        var activeSource = modeDecision.activeVelocitySource
        var displaySpeedMs: Double
        var statusText: String
        var phoneEstMs: Double? = modelPredictionMs

        when (mode) {
            NavigationMode.GNSS_PRIMARY -> {
                val referenceSpeedMs = if (gpsSpeedIsTrustworthy) currentGpsSpeedMs else (usableCarSpeedMs ?: modelPredictionMs ?: 0.0)
                if (modelPredictionMs != null && referenceSpeedMs > 2.0 && (gpsSpeedIsTrustworthy || usableCarSpeedMs != null)) {
                    modelOffsetMs = updatedModelOffsetMs(modelOffsetMs, modelPredictionMs, referenceSpeedMs, dt)
                    modelOffsetLearnedS += dt
                }
                inertialPropagator.observeReliableSpeed(
                    reliableSpeedMs = if (isStationaryNow) 0.0 else referenceSpeedMs,
                    accel = input.accel,
                    gravity = input.grav,
                    dtSec = dt,
                    isStationary = isStationaryNow,
                )
                lastReliableVelocityMs = if (isStationaryNow) 0.0 else referenceSpeedMs

                if (isStationaryNow) {
                    activeSource = if (usableCarSpeedMs == 0.0) VelocitySource.VEHICLE_SPEED_ZERO else VelocitySource.STATIONARY_ZUPT
                    displaySpeedMs = 0.0
                    statusText = "stationary (0 km/h)"
                } else {
                    val primaryGnssMs = if (gpsSpeedIsTrustworthy) currentGpsSpeedMs else max(currentGpsSpeedMs, modelPredictionMs ?: 0.0)
                    fusionFilter.updateVelocityObservation(primaryGnssMs, 0.8)
                    activeSource = if (latestGpsSpeedIsMeasured) VelocitySource.GNSS_DOPPLER else VelocitySource.GNSS_DISPLACEMENT

                    if (usableCarSpeedMs != null) {
                        fusionFilter.updateVelocityObservation(usableCarSpeedMs, vehicleSpeedMeasurementVariance(carAgeMs ?: 0L))
                        activeSource = VelocitySource.GNSS_AND_VEHICLE_SPEED
                    }
                    if (modelPredictionMs != null && modelPredictionMs > 0.0) {
                        fusionFilter.updateModelVelocityObservation(modelPredictionMs, COORDINATOR_SPEED_MODEL_NOISE)
                    }
                    displaySpeedMs = primaryGnssMs
                    statusText = if (usableCarSpeedMs != null) {
                        "GPS+Car (${"%.1f".format(displaySpeedMs * 3.6)} km/h)"
                    } else {
                        "GPS live (${"%.1f".format(displaySpeedMs * 3.6)} km/h)"
                    }
                }
            }

            NavigationMode.VEHICLE_SPEED_ASSISTED -> {
                val carMs = usableCarSpeedMs!! // guaranteed non-null by NavigationModeController
                val carVar = vehicleSpeedMeasurementVariance(carAgeMs ?: 0L)
                if (modelPredictionMs != null && carMs > 2.0) {
                    modelOffsetMs = updatedModelOffsetMs(modelOffsetMs, modelPredictionMs, carMs, dt)
                    modelOffsetLearnedS += dt
                }
                // Keep smartphone accelerometer fallback calibrated and ready in case Android Auto drops.
                inertialPropagator.observeReliableSpeed(
                    reliableSpeedMs = carMs,
                    accel = input.accel,
                    gravity = input.grav,
                    dtSec = dt,
                    isStationary = isStationaryNow,
                )
                lastReliableVelocityMs = carMs

                if (isStationaryNow) {
                    activeSource = VelocitySource.VEHICLE_SPEED_ZERO
                    displaySpeedMs = 0.0
                    statusText = "vehicle speed stationary (0 km/h)"
                } else {
                    activeSource = VelocitySource.VEHICLE_RAW_SPEED
                    fusionFilter.updateVelocityObservation(carMs, carVar)
                    // Keep UKF bias state calibrated against raw vehicle speed while ML model stays ready.
                    if (modelPredictionMs != null && modelPredictionMs > 0.0) {
                        fusionFilter.updateModelVelocityObservation(modelPredictionMs, COORDINATOR_SPEED_MODEL_NOISE)
                    }
                    displaySpeedMs = carMs
                    statusText = "vehicle speed (${"%.1f".format(carMs * 3.6)} km/h)"
                }
            }

            NavigationMode.PHONE_INERTIAL_FALLBACK -> {
                if (isStationaryNow) {
                    activeSource = VelocitySource.STATIONARY_ZUPT
                    displaySpeedMs = 0.0
                    phoneEstMs = 0.0
                    statusText = "dead-reckoning stationary"
                } else {
                    // Propagate with phone accelerometer (no speed cap at last GNSS speed;
                    // never re-inject stale heldGpsSpeedMs as a repeated measurement).
                    val accelProp = inertialPropagator.propagate(input.accel, input.grav, dt)
                    val mlCalibrated = modelPredictionMs != null &&
                        modelPredictionMs > 0.0 &&
                        modelOffsetLearnedS >= MODEL_OFFSET_MIN_LEARNED_S

                    if (accelProp != null) {
                        fusionFilter.updateVelocityObservation(accelProp.speedMs, accelProp.variance)
                        phoneEstMs = accelProp.speedMs
                    }
                    if (mlCalibrated) {
                        fusionFilter.updateModelVelocityObservation(modelPredictionMs!!, COORDINATOR_SPEED_MODEL_NOISE)
                        if (accelProp == null) {
                            phoneEstMs = max(0.0, modelPredictionMs - modelOffsetMs)
                        }
                    }

                    activeSource = when {
                        accelProp != null && mlCalibrated -> VelocitySource.PHONE_ACCEL_AND_ML
                        accelProp != null -> VelocitySource.PHONE_ACCEL
                        mlCalibrated -> VelocitySource.ML_MODEL_CALIBRATED
                        else -> VelocitySource.INITIALIZED_PRIOR_HOLD
                    }
                    displaySpeedMs = fusionFilter.getState().v
                    val sourceLabel = when (activeSource) {
                        VelocitySource.PHONE_ACCEL_AND_ML -> "accel+ML"
                        VelocitySource.PHONE_ACCEL -> "accel"
                        VelocitySource.ML_MODEL_CALIBRATED -> "ML"
                        else -> "inertial prior"
                    }
                    statusText = "dead-reckoning (${"%.1f".format(displaySpeedMs * 3.6)} km/h, $sourceLabel)"
                }
            }
        }

        // Cross-track road constraint from offline map matching (unchanged contract).
        var fusionState = fusionFilter.getState()
        if (roadConstraint != null && wasInertial) {
            val (rx, ry) = localXY(roadConstraint.point.lat, roadConstraint.point.lon, origin.lat, origin.lon)
            crossTrackOffsetM(rx - fusionState.x, ry - fusionState.y, roadConstraint.bearingDeg)?.let { (cx, cy) ->
                fusionFilter.setPosition(fusionState.x + ROAD_POSITION_GAIN * cx, fusionState.y + ROAD_POSITION_GAIN * cy)
                fusionState = fusionFilter.getState()
            }
        }

        // Continuous outage uncertainty: grows gently with raw vehicle speed, faster without it,
        // never resets on Mode 2 <-> Mode 3 switching. Stored unrounded so small per-tick
        // increments accumulate honestly at 10 Hz even at low speeds.
        outageUncertaintyM = when (mode) {
            NavigationMode.GNSS_PRIMARY -> 5.0
            NavigationMode.VEHICLE_SPEED_ASSISTED ->
                outageUncertaintyM + VEHICLE_SPEED_OUTAGE_RADIUS_PER_M * fusionState.v * dt
            NavigationMode.PHONE_INERTIAL_FALLBACK ->
                outageUncertaintyM + OUTAGE_RADIUS_PER_M * fusionState.v * dt
        }

        // Seamless local-frame re-anchoring when leaving GNSS_PRIMARY (keeps v, b, P intact).
        if (!gnssReliable && !wasInertial) {
            originLatLon?.let { o ->
                val here = localXYToLatLon(fusionState.x, fusionState.y, o.lat, o.lon)
                if (here.lat.isFinite() && here.lon.isFinite()) {
                    originLatLon = here
                    fusionFilter.setPosition(0.0, 0.0)
                    fusionState = fusionFilter.getState()
                }
            }
            wasInertial = true
        } else if (gnssReliable && wasInertial) {
            wasInertial = false
        }

        val anchoredOrigin = originLatLon
        var outLatLon = smoothLatLon
        if (anchoredOrigin != null) {
            if (gnssReliable && targetLatLon != null) {
                smoothLatLon = targetLatLon
                outLatLon = targetLatLon
            } else {
                val isStationaryDeadReckon = fusionState.v < 0.25 && isStationaryNow
                if (isStationaryDeadReckon && smoothLatLon != null) {
                    outLatLon = smoothLatLon
                } else {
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
                        outLatLon = smoothLatLon
                    }
                }
            }
        }

        val uptimeSec = (now - mountedAtMs) / 1000.0
        val inertialOnly = if (hasEverHadFix) {
            mode == NavigationMode.PHONE_INERTIAL_FALLBACK
        } else {
            uptimeSec > 12 && mode != NavigationMode.VEHICLE_SPEED_ASSISTED
        }

        previousMode = mode

        return FusionTickOutput(
            fused = fusionState,
            headingDeg = currentHeadingDeg,
            headingUncertaintyDeg = headingUncertaintyDeg,
            uncertaintyM = round1(outageUncertaintyM),
            ukfPositionUncertaintyM = fusionFilter.getPositionUncertaintyMetres(),
            gnssAgeSec = gnssAge,
            gnssReliable = gnssReliable,
            isInertialOnly = inertialOnly,
            modelStatus = statusText,
            modelVelocityKmh = metersPerSecondToKmh(displaySpeedMs),
            fusedLatLon = outLatLon,
            compassNeedsCalibration = compassNeedsCalibration,
            headingTrusted = headingTrusted,
            navigationMode = mode,
            activeVelocitySource = activeSource,
            fallbackReason = modeDecision.fallbackReason,
            androidAutoConnectionState = carSnap.connectionState,
            carAppSessionActive = carSnap.carAppSessionActive,
            carSpeedPermissionState = carSnap.permissionState,
            vehicleSpeedAvailability = effectiveCarAvailability,
            rawVehicleSpeedKmh = rawCarSpeedMs?.let { metersPerSecondToKmh(it) },
            rawVehicleSignedSpeedKmh = rawCarSignedSpeedMs?.let { metersPerSecondToKmh(it) },
            vehicleSpeedAgeMs = carAgeMs,
            vehicleSpeedError = carSnap.lastError ?: carSnap.lastRejectedReason,
            gnssSpeedKmh = latestGpsSpeedMs?.let { metersPerSecondToKmh(it) },
            phoneEstimatedSpeedKmh = phoneEstMs?.let { metersPerSecondToKmh(it) },
            modelOffsetKmh = metersPerSecondToKmh(modelOffsetMs),
            hasGpsCourse = hasGpsCourse,
            modeChangedFrom = modeChangedFrom,
        )
    }

    private fun round1(v: Double): Double = (v * 10.0).roundToInt() / 10.0
}
