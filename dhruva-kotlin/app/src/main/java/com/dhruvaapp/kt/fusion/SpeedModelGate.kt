package com.dhruvaapp.kt.fusion

import kotlin.math.sqrt

/**
 * Kotlin port of app/src/fusion/stationaryGate.ts — a zero-velocity
 * update (ZUPT) gate: when sensors show no evidence of motion, trust that
 * directly instead of the trained speed model's out-of-distribution guess
 * for the same window (IO-VNBD was recorded exclusively from phones
 * mounted in moving vehicles, so "stationary, held in a hand" was never
 * in the training distribution).
 *
 * Thresholds are exact values from the TS source, including the specific
 * history behind them — do NOT retighten 0.85/1.1 back toward 0.28/0.35.
 * That was tried once and reverted after a live bug: a phone that had
 * genuinely stopped (GPS off) kept reporting nonzero speed indefinitely,
 * because ordinary accelerometer/gravity-sensor noise sits at or above
 * the tighter thresholds even at true rest.
 */

const val STATIONARY_CHECK_SAMPLES = 8
const val STATIONARY_DYNAMIC_ACCEL_THRESHOLD = 0.85 // m/s^2
const val STATIONARY_ACCEL_STD_THRESHOLD = 1.1 // m/s^2
const val STATIONARY_GYRO_MEAN_THRESHOLD = 0.60 // rad/s (defined for parity; unused in the gate logic, matching the TS source)

/**
 * `rows` are in [accelX,Y,Z, gravX,Y,Z, gyroX,Y,Z] column order — the same
 * order SpeedModelInput builds them in.
 */
fun computeIsStationary(rows: List<DoubleArray>): Boolean {
    if (rows.size < STATIONARY_CHECK_SAMPLES) {
        return true // safe default while warming up
    }
    val recent = rows.takeLast(STATIONARY_CHECK_SAMPLES)

    // 1. Dynamic linear acceleration — subtracts the actual per-axis
    // gravity reading, not an assumed ~9.8 on one axis.
    val dynamicAccels = recent.map { r ->
        val linX = r[0] - r.getOrElse(3) { 0.0 }
        val linY = r[1] - r.getOrElse(4) { 0.0 }
        val linZ = r[2] - r.getOrElse(5) { 9.8 }
        sqrt(linX * linX + linY * linY + linZ * linZ)
    }
    val meanDynamicAccel = dynamicAccels.sum() / dynamicAccels.size

    // 2. Raw acceleration standard deviation (vibration profile).
    val accelMags = recent.map { r -> sqrt(r[0] * r[0] + r[1] * r[1] + r[2] * r[2]) }
    val meanAccelMag = accelMags.sum() / accelMags.size
    val accelVariance = accelMags.sumOf { (it - meanAccelMag) * (it - meanAccelMag) } / accelMags.size
    val accelStd = sqrt(accelVariance)

    // 3. If there's active dynamic acceleration or significant vibration, it's moving.
    if (meanDynamicAccel >= STATIONARY_DYNAMIC_ACCEL_THRESHOLD || accelStd >= STATIONARY_ACCEL_STD_THRESHOLD) {
        return false
    }

    return true
}
