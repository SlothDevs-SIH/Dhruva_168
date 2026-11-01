package com.dhruvaapp.kt.fusion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Kotlin port of app/src/fusion/orientation.ts. Heading comes from an
 * exact tilt-compensated compass computation (computeAndroidCompassAzimuth,
 * a line-for-line port of Android's own SensorManager.getRotationMatrix/
 * getOrientation algorithm — appropriately, since this is now a native
 * Android app, that's the same algorithm the OS itself uses) — not a
 * Madgwick AHRS filter, which drifts from true north without a
 * well-tuned magnetometer correction.
 *
 * Deliberate simplification vs. the TS source: the TS file also
 * constructs (but never reads heading from) a Madgwick AHRS instance via
 * the `ahrs` npm package, kept there per a "don't strip mid-deadline"
 * note from an earlier, less time-pressured session. That object has zero
 * effect on any output — update()/getHeadingRad() never touch it — so
 * porting it here would be dead weight with no fidelity benefit. Omitted.
 */

data class Vector3(val x: Double, val y: Double, val z: Double)

data class EulerAngles(val headingDeg: Double, val pitchDeg: Double, val rollDeg: Double)

private const val RAD2DEG = 180.0 / PI

private fun isFiniteVector3(v: Vector3): Boolean = v.x.isFinite() && v.y.isFinite() && v.z.isFinite()

private fun magnitude3(v: Vector3): Double = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)

/**
 * Exact tilt-compensated compass azimuth, line-for-line port of Android's
 * native implementation: H = E x A (East vector), M = A x H (North
 * vector), azimuth = atan2(Hy, My).
 */
fun computeAndroidCompassAzimuth(accel: Vector3, mag: Vector3): Double {
    val ax = accel.x
    val ay = accel.y
    val az = accel.z
    val ex = mag.x
    val ey = mag.y
    val ez = mag.z

    // H = E x A (East horizontal vector)
    var hx = ey * az - ez * ay
    var hy = ez * ax - ex * az
    val hz = ex * ay - ey * ax

    val normH = sqrt(hx * hx + hy * hy + hz * hz)
    if (normH < 0.1 || !normH.isFinite()) {
        return Double.NaN // free-fall, magnetic singularity, or unreadable
    }

    val invH = 1.0 / normH
    hx *= invH
    hy *= invH

    val invA = 1.0 / sqrt(ax * ax + ay * ay + az * az)
    val normAx = ax * invA
    val normAz = az * invA

    // M = A x H (North vector in phone frame) — only My is needed.
    val my = normAz * hx - normAx * hz

    // Azimuth: phone forward axis (+Y) relative to North, clockwise (0=N, 90=E).
    val azimuthRad = atan2(hy, my)
    var azimuthDeg = azimuthRad * 180.0 / PI
    if (azimuthDeg < 0) {
        azimuthDeg += 360.0
    }
    return azimuthDeg
}

/**
 * Rotation rate about the vertical axis (rad/s, counter-clockwise seen from
 * above), independent of how the phone is mounted: the gyro vector
 * projected onto the gravity direction. Android's TYPE_GRAVITY points "up"
 * out of a phone lying screen-up, so when flat this is exactly gyro.z; in an
 * upright car mount it is mostly gyro.y. Compass heading (clockwise) changes
 * at minus this rate. Falls back to gyro.z with no usable gravity reading.
 *
 * Verified on IO-VNBD S-M.csv: integrating this over GPS-course turns
 * matches the course change with the physical rad->deg factor.
 */
fun verticalYawRateRadS(gyro: Vector3, gravity: Vector3?): Double {
    if (gravity == null) return gyro.z
    val g = magnitude3(gravity)
    if (g < 1.0 || !g.isFinite()) return gyro.z
    return (gyro.x * gravity.x + gyro.y * gravity.y + gyro.z * gravity.z) / g
}

/**
 * Compass heading (deg, clockwise from north) from Android's
 * TYPE_ROTATION_VECTOR rotation matrix `r` (row-major 3x3 from
 * SensorManager.getRotationMatrixFromVector; rows = world East, North, Up).
 * That sensor is the OS's own gyro+accel+mag fusion — steadier in the hand
 * than a raw accel+mag azimuth, which picks up hand-shake as tilt error.
 *
 * Uses whichever phone direction is closer to horizontal: the top edge (+Y)
 * when the phone is held flat, the back-camera direction (-Z) when it is
 * held upright. Both lie in the same vertical plane as the phone tilts, so
 * the switch is continuous; it avoids the +Y projection degenerating into
 * noise near vertical.
 *
 * "Top edge" means the top of the *screen as displayed*: displayRotation is
 * Display.getRotation() (0..3 = Surface.ROTATION_0..270). Found 2026-09-27:
 * with auto-rotate on, a landscape screen kept using the phone's portrait top
 * edge, so the arrow was 90 deg off. The back camera direction does not
 * depend on screen rotation.
 */
fun azimuthFromRotationMatrix(r: FloatArray, displayRotation: Int = 0): Double {
    // Screen-up in device axes: ROTATION_90 (turned counter-clockwise) puts
    // the device's +X edge on top, ROTATION_270 its -X edge, 180 its -Y.
    val (upX, upY) = when (displayRotation and 3) {
        1 -> 1.0 to 0.0
        2 -> 0.0 to -1.0
        3 -> -1.0 to 0.0
        else -> 0.0 to 1.0
    }
    val upEast = r[0] * upX + r[1] * upY
    val upNorth = r[3] * upX + r[4] * upY
    val backEast = -r[2].toDouble()
    val backNorth = -r[5].toDouble()
    val useTopEdge = upEast * upEast + upNorth * upNorth >= backEast * backEast + backNorth * backNorth
    val az = if (useTopEdge) atan2(upEast, upNorth) else atan2(backEast, backNorth)
    return (az * RAD2DEG + 360.0) % 360.0
}

class OrientationFilter(private val sampleRateHz: Double = 10.0) {
    private var lastGood = EulerAngles(headingDeg = 0.0, pitchDeg = 0.0, rollDeg = 0.0)
    private var smoothedHeadingDeg: Double? = null

    /**
     * Computes exact tilt-compensated heading from accel+mag (matches the
     * phone's own system compass 1:1), falling back to gyro-integrated
     * heading only when no magnetometer reading is available. A circular
     * low-pass filter smooths the raw per-tick azimuth (adaptive alpha:
     * fast while turning, smooth while holding steady).
     *
     * Two-layer NaN defense (reject bad input before use; reset+fallback
     * on bad output) — guards against a real on-device failure class
     * where one bad sample could permanently corrupt filter state.
     */
    fun update(gyro: Vector3, accel: Vector3, mag: Vector3?, deltaTimeSec: Double?): EulerAngles {
        if (!isFiniteVector3(gyro) || !isFiniteVector3(accel) || (mag != null && !isFiniteVector3(mag))) {
            return lastGood
        }
        val dt = if (deltaTimeSec != null && deltaTimeSec.isFinite()) deltaTimeSec else 1.0 / sampleRateHz

        var targetHeadingDeg = lastGood.headingDeg
        if (mag != null) {
            // Reject near-vertical readings — the horizontal-projection
            // formulation degenerates into noise as pitch approaches 90°
            // (measured: ~0.8° error at flat, 8.7° at 88°, random at 90°).
            // Holding the last good heading beats steering by noise.
            val tiltFromHorizontalDeg =
                acos(min(1.0, abs(accel.y) / max(magnitude3(accel), 1e-6))) * RAD2DEG
            val nearVertical = tiltFromHorizontalDeg < 20 // i.e. |pitch| > ~70°
            val az = computeAndroidCompassAzimuth(accel, mag)
            if (az.isFinite() && !nearVertical) {
                targetHeadingDeg = az
            }
        } else {
            // Fallback only if device has no magnetometer.
            val gzDeg = gyro.z * dt * RAD2DEG
            targetHeadingDeg = (lastGood.headingDeg - gzDeg + 360.0) % 360.0
        }

        // Circular low-pass filter — smooths raw sensor noise, no gyro
        // bias drift term (heading is recomputed fresh from accel+mag
        // every tick, not integrated).
        val smoothed = smoothedHeadingDeg
        if (smoothed == null) {
            smoothedHeadingDeg = targetHeadingDeg
        } else {
            val radDiff = atan2(
                sin((targetHeadingDeg - smoothed) * (PI / 180.0)),
                cos((targetHeadingDeg - smoothed) * (PI / 180.0)),
            )
            val diffDeg = abs(radDiff * RAD2DEG)
            // Adaptive alpha: fast response when turning, smooth stability when still.
            val alpha = if (diffDeg > 25) 0.85 else if (diffDeg > 5) 0.5 else 0.25
            smoothedHeadingDeg = (smoothed + alpha * radDiff * RAD2DEG + 360.0) % 360.0
        }

        // Pitch & Roll from accelerometer.
        val normA = sqrt(accel.x * accel.x + accel.y * accel.y + accel.z * accel.z)
        val safeNorm = if (normA > 0.1) normA else 9.8
        val pitchDeg = asin(-max(min(accel.y / safeNorm, 1.0), -1.0)) * RAD2DEG
        val rollDeg = atan2(accel.x, accel.z) * RAD2DEG

        val result = EulerAngles(
            headingDeg = smoothedHeadingDeg ?: targetHeadingDeg,
            pitchDeg = pitchDeg,
            rollDeg = rollDeg,
        )

        if (!result.headingDeg.isFinite() || !result.pitchDeg.isFinite() || !result.rollDeg.isFinite()) {
            smoothedHeadingDeg = null
            return lastGood
        }

        lastGood = result
        return result
    }

    fun getHeadingRad(): Double = lastGood.headingDeg * PI / 180.0
}
