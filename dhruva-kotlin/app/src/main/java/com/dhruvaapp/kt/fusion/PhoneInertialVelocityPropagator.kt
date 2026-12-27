package com.dhruvaapp.kt.fusion

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Minimum |dv/dt| (m/s^2) during reliable speed observation to learn the vehicle forward axis. */
private const val FORWARD_AXIS_MIN_DVDT_MS2 = 0.4

/** Maximum |a_horiz| (m/s^2) accepted as vehicle motion rather than phone drop/handling. */
private const val MAX_VEHICLE_LINEAR_ACCEL_MS2 = 12.0

/** Tilt change (cos angle) beyond ~15 deg invalidates the learned phone-frame forward axis. */
private const val MIN_GRAVITY_ALIGNMENT_COS = 0.965

/** Exponential smoothing weights for online bias and forward-axis learning. */
private const val BIAS_EMA_ALPHA = 0.05
private const val AXIS_EMA_ALPHA = 0.12

/** Minimum accumulated excitation before the learned forward axis is trusted for propagation. */
private const val MIN_AXIS_CONFIDENCE_SAMPLES = 3

/** Base variance growth ((m/s)^2 / s) and accel noise std (m/s^2) during inertial propagation. */
private const val INERTIAL_ACCEL_NOISE_STD_MS2 = 0.9
private const val INERTIAL_DRIFT_VAR_PER_SEC = 0.35
private const val INERTIAL_INITIAL_VAR = 1.5

private fun dot(a: Vector3, b: Vector3): Double = a.x * b.x + a.y * b.y + a.z * b.z
private fun norm(v: Vector3): Double = sqrt(dot(v, v))
private fun scale(v: Vector3, s: Double): Vector3 = Vector3(v.x * s, v.y * s, v.z * s)
private fun sub(a: Vector3, b: Vector3): Vector3 = Vector3(a.x - b.x, a.y - b.y, a.z - b.z)
private fun add(a: Vector3, b: Vector3): Vector3 = Vector3(a.x + b.x, a.y + b.y, a.z + b.z)

private fun horizontalComponent(v: Vector3, gravUnit: Vector3): Vector3 {
    val vert = dot(v, gravUnit)
    return sub(v, scale(gravUnit, vert))
}

data class PropagatedVelocityEstimate(
    val speedMs: Double,
    val variance: Double,
    val forwardAccelMs2: Double,
)

/**
 * Smartphone linear-accelerometer velocity propagator for [NavigationMode.PHONE_INERTIAL_FALLBACK].
 *
 * - Calibrates residual linear-accel bias while stationary and learns the vehicle's
 *   forward horizontal axis in the phone frame whenever reliable speed (GNSS or raw
 *   vehicle speed) accelerates or decelerates.
 * - Invalidates the learned forward axis if the phone is tilted/remounted (>15 deg).
 * - On fallback entry, initializes ONCE from the last reliable velocity estimate.
 * - During fallback, propagates forward acceleration/braking with growing uncertainty
 *   and NO cap at the last recorded GNSS speed.
 */
class PhoneInertialVelocityPropagator {
    private var accelBias = Vector3(0.0, 0.0, 0.0)
    private var referenceGravityUnit: Vector3? = null
    private var forwardAxisAccum = Vector3(0.0, 0.0, 0.0)
    private var forwardAxisUnit: Vector3? = null
    private var axisConfidenceSamples = 0

    private var prevReliableSpeedMs: Double? = null
    private var fallbackActive = false
    private var fallbackSpeedMs = 0.0
    private var fallbackVariance = INERTIAL_INITIAL_VAR
    private var lastEstimateMs: Double? = null

    fun isForwardAxisCalibrated(): Boolean = forwardAxisUnit != null && axisConfidenceSamples >= MIN_AXIS_CONFIDENCE_SAMPLES

    fun getLastEstimateMs(): Double? = lastEstimateMs

    fun getCurrentFallbackSpeedMs(): Double = fallbackSpeedMs

    /**
     * Observes a reliable speed measurement (Mode 1 GNSS or Mode 2 raw vehicle speed)
     * to keep bias and vehicle-forward-axis calibration warm for instant fallback readiness.
     */
    fun observeReliableSpeed(
        reliableSpeedMs: Double,
        accel: Vector3?,
        gravity: Vector3?,
        dtSec: Double,
        isStationary: Boolean,
    ) {
        fallbackActive = false
        lastEstimateMs = reliableSpeedMs.coerceAtLeast(0.0)

        if (accel != null && gravity != null && dtSec > 0.0 && dtSec <= 0.5) {
            val gNorm = norm(gravity)
            if (gNorm >= 1.0 && gNorm.isFinite()) {
                val gUnit = scale(gravity, 1.0 / gNorm)
                checkMountOrientation(gUnit)
                val linAccel = sub(accel, gravity)

                if (isStationary) {
                    // Track residual linear-accel bias at rest (slow EMA to ignore bumps).
                    if (norm(linAccel) < 2.0) {
                        accelBias = add(scale(accelBias, 1.0 - BIAS_EMA_ALPHA), scale(linAccel, BIAS_EMA_ALPHA))
                    }
                } else {
                    val prev = prevReliableSpeedMs
                    if (prev != null) {
                        val dvDt = (reliableSpeedMs - prev) / dtSec
                        if (abs(dvDt) in FORWARD_AXIS_MIN_DVDT_MS2..MAX_VEHICLE_LINEAR_ACCEL_MS2) {
                            val corrected = sub(linAccel, accelBias)
                            val horiz = horizontalComponent(corrected, gUnit)
                            val hNorm = norm(horiz)
                            if (hNorm in 0.25..MAX_VEHICLE_LINEAR_ACCEL_MS2) {
                                // Sign by dv/dt so both acceleration and braking reinforce the
                                // same forward-facing unit vector.
                                val signedDir = scale(horiz, (if (dvDt >= 0.0) 1.0 else -1.0) / hNorm)
                                if (forwardAxisUnit == null) {
                                    forwardAxisAccum = signedDir
                                } else {
                                    forwardAxisAccum = add(
                                        scale(forwardAxisAccum, 1.0 - AXIS_EMA_ALPHA),
                                        scale(signedDir, AXIS_EMA_ALPHA),
                                    )
                                }
                                val accumNorm = norm(forwardAxisAccum)
                                if (accumNorm > 0.2) {
                                    forwardAxisUnit = scale(forwardAxisAccum, 1.0 / accumNorm)
                                    axisConfidenceSamples++
                                }
                            }
                        }
                    }
                }
            }
        }
        prevReliableSpeedMs = reliableSpeedMs.coerceAtLeast(0.0)
    }

    /**
     * Initializes the fallback propagator ONCE when entering [NavigationMode.PHONE_INERTIAL_FALLBACK].
     * Does not act as a cap or repeated stale measurement.
     */
    fun initializeFallback(initialVelocityMs: Double, initialVariance: Double = INERTIAL_INITIAL_VAR) {
        fallbackActive = true
        fallbackSpeedMs = if (initialVelocityMs.isFinite()) max(0.0, initialVelocityMs) else 0.0
        fallbackVariance = if (initialVariance.isFinite() && initialVariance > 0.0) initialVariance else INERTIAL_INITIAL_VAR
        prevReliableSpeedMs = null
        lastEstimateMs = fallbackSpeedMs
    }

    fun onStationaryConfirmed() {
        fallbackSpeedMs = 0.0
        fallbackVariance = 0.5
        lastEstimateMs = 0.0
    }

    /**
     * Propagates velocity forward by [dtSec] using gravity-subtracted linear acceleration
     * projected onto the learned vehicle forward axis.
     *
     * Returns null when the forward axis is not yet calibrated (or gravity is missing),
     * so we never integrate unsigned acceleration magnitude as false speed.
     */
    fun propagate(accel: Vector3?, gravity: Vector3?, dtSec: Double): PropagatedVelocityEstimate? {
        if (!fallbackActive) return null
        if (accel == null || gravity == null || !dtSec.isFinite() || dtSec <= 0.0) return null

        val gNorm = norm(gravity)
        if (gNorm < 1.0 || !gNorm.isFinite()) return null
        val gUnit = scale(gravity, 1.0 / gNorm)
        checkMountOrientation(gUnit)

        val fwd = forwardAxisUnit
        if (fwd == null || axisConfidenceSamples < MIN_AXIS_CONFIDENCE_SAMPLES) {
            return null
        }

        val linAccel = sub(sub(accel, gravity), accelBias)
        val horiz = horizontalComponent(linAccel, gUnit)
        val rawFwdAccel = dot(horiz, fwd)
        if (!rawFwdAccel.isFinite()) return null

        val clampedFwdAccel = min(max(rawFwdAccel, -MAX_VEHICLE_LINEAR_ACCEL_MS2), MAX_VEHICLE_LINEAR_ACCEL_MS2)
        fallbackSpeedMs = max(0.0, fallbackSpeedMs + clampedFwdAccel * dtSec)
        val stepNoise = INERTIAL_ACCEL_NOISE_STD_MS2 * dtSec
        fallbackVariance += stepNoise * stepNoise + INERTIAL_DRIFT_VAR_PER_SEC * dtSec
        lastEstimateMs = fallbackSpeedMs

        return PropagatedVelocityEstimate(
            speedMs = fallbackSpeedMs,
            variance = fallbackVariance,
            forwardAccelMs2 = clampedFwdAccel,
        )
    }

    /**
     * Explicit forward-axis helper (e.g. when a mount calibration is known or in tests).
     * Never called blindly without physical evidence on real hardware.
     */
    fun setCalibratedForwardAxis(axis: Vector3, gravity: Vector3) {
        val gNorm = norm(gravity)
        if (gNorm < 1.0) return
        val gUnit = scale(gravity, 1.0 / gNorm)
        val horiz = horizontalComponent(axis, gUnit)
        val hNorm = norm(horiz)
        if (hNorm < 1e-3) return
        referenceGravityUnit = gUnit
        forwardAxisAccum = scale(horiz, 1.0 / hNorm)
        forwardAxisUnit = forwardAxisAccum
        axisConfidenceSamples = MIN_AXIS_CONFIDENCE_SAMPLES
    }

    private fun checkMountOrientation(gUnit: Vector3) {
        val ref = referenceGravityUnit
        if (ref == null) {
            referenceGravityUnit = gUnit
            return
        }
        if (dot(ref, gUnit) < MIN_GRAVITY_ALIGNMENT_COS) {
            // Phone was rotated/remounted relative to gravity; re-learn forward axis.
            referenceGravityUnit = gUnit
            forwardAxisAccum = Vector3(0.0, 0.0, 0.0)
            forwardAxisUnit = null
            axisConfidenceSamples = 0
        }
    }
}
