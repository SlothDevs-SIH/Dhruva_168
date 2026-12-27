package com.dhruvaapp.kt.auto

import kotlin.math.abs

/** Maximum age before the last raw vehicle-speed reading is considered stale. */
const val VEHICLE_SPEED_STALE_MS = 2_000L

/** Allowable forward clock skew when comparing a host timestamp against the local clock. */
internal const val MAX_FUTURE_TIMESTAMP_SKEW_MS = 500L

/** Physical plausibility bounds for raw vehicle speed (no minimum forward-speed threshold). */
internal const val MAX_PLAUSIBLE_VEHICLE_SPEED_MS = 120.0 // 432 km/h
internal const val MAX_PLAUSIBLE_REVERSE_SPEED_MS = 15.0 // 54 km/h in reverse
internal const val MAX_PLAUSIBLE_VEHICLE_ACCEL_MS2 = 15.0 // ~1.53 g; accepts hard braking/accel, rejects spikes

/** Base raw wheel-speed noise variance ((m/s)^2) and dynamic growth while a sample ages. */
internal const val VEHICLE_SPEED_BASE_VAR = 0.25 // std = 0.5 m/s (~1.8 km/h)
internal const val VEHICLE_SPEED_ACCEL_STD_MS2 = 1.5 // uncertainty growth per second between updates

/** Epoch threshold (2001-09-09 UTC) distinguishing Unix wall-clock ms from elapsedRealtime ms. */
private const val EPOCH_MS_THRESHOLD = 1_000_000_000_000L
private const val MAX_ELAPSED_PLAUSIBLE_DIFF_MS = 86_400_000L // 24 h

/** Outcome of validating a single raw CarValue<Float> speed update. */
data class VehicleSpeedValidationResult(
    val sample: RawVehicleSpeedSample,
    val availability: VehicleSpeedAvailability,
)

/**
 * Normalizes a CarValue timestamp to a monotonic elapsedRealtime reference and computes
 * its age in milliseconds.
 *
 * Uses max(sourceAge, arrivalAge) when the host supplies a recognizable elapsedRealtime
 * or Unix-epoch timestamp so BOTH stalled listeners AND re-sent cached values age out.
 */
fun normalizeCarValueTimestamp(
    rawTimestampMillis: Long,
    nowElapsedMs: Long,
    nowWallMs: Long,
): Pair<Long, Long> {
    val sourceAgeMs: Long? = when {
        rawTimestampMillis <= 0L -> null
        rawTimestampMillis >= EPOCH_MS_THRESHOLD -> nowWallMs - rawTimestampMillis
        abs(nowElapsedMs - rawTimestampMillis) <= MAX_ELAPSED_PLAUSIBLE_DIFF_MS -> nowElapsedMs - rawTimestampMillis
        else -> null
    }
    if (sourceAgeMs == null) {
        return nowElapsedMs to 0L
    }
    val clampedAgeMs = if (sourceAgeMs < -MAX_FUTURE_TIMESTAMP_SKEW_MS) {
        sourceAgeMs // preserved as negative so validator rejects far-future timestamps
    } else {
        sourceAgeMs.coerceAtLeast(0L)
    }
    val normalizedElapsedMs = nowElapsedMs - clampedAgeMs
    return normalizedElapsedMs to clampedAgeMs
}

/** Age in ms of a previously validated sample relative to monotonic [nowElapsedMs]. */
fun sampleAgeMs(sample: RawVehicleSpeedSample, nowElapsedMs: Long): Long {
    val bySource = nowElapsedMs - sample.normalizedElapsedMs
    val byArrival = nowElapsedMs - sample.receivedElapsedMs
    return maxOf(bySource, byArrival)
}

/**
 * Uncertainty-aware measurement variance ((m/s)^2) for a validated raw vehicle speed.
 * Treated as a high-quality measurement (not zero-noise ground truth), with variance
 * growing physically with measurement age.
 */
fun vehicleSpeedMeasurementVariance(ageMs: Long): Double {
    val ageSec = (ageMs.coerceAtLeast(0L)) / 1000.0
    val ageTerm = VEHICLE_SPEED_ACCEL_STD_MS2 * ageSec
    return VEHICLE_SPEED_BASE_VAR + ageTerm * ageTerm
}

/** Converts m/s to km/h. */
fun metersPerSecondToKmh(speedMs: Double): Double = speedMs * 3.6

/**
 * Pure validator for CarInfo.getRawSpeedMetersPerSecond() updates.
 *
 * Strict policy:
 * - Only CarValue.STATUS_SUCCESS is accepted.
 * - Never substitutes dashboard display speed.
 * - Accepts exact 0.0 m/s (and normalizes -0.0 to 0.0).
 * - Introduces NO minimum-speed threshold.
 * - Preserves negative reverse readings in diagnostics while flagging them invalid for
 *   forward-only scalar UKF injection.
 * - Rejects non-finite, stale, future-skewed, or physically implausible readings/spikes.
 */
object VehicleSpeedValidator {
    fun validate(
        rawSpeedMetersPerSecond: Float?,
        rawTimestampMillis: Long,
        status: Int,
        nowElapsedMs: Long,
        nowWallMs: Long,
        previousValidSample: RawVehicleSpeedSample?,
    ): VehicleSpeedValidationResult {
        val (normalizedElapsedMs, sourceAgeMs) = normalizeCarValueTimestamp(
            rawTimestampMillis = rawTimestampMillis,
            nowElapsedMs = nowElapsedMs,
            nowWallMs = nowWallMs,
        )
        val rawDouble = rawSpeedMetersPerSecond?.toDouble()

        fun rejected(
            reason: String,
            availability: VehicleSpeedAvailability,
            isReverse: Boolean = false,
        ) = VehicleSpeedValidationResult(
            sample = RawVehicleSpeedSample(
                rawSignedMetersPerSecond = rawDouble,
                speedMetersPerSecond = null,
                rawTimestampMillis = rawTimestampMillis,
                normalizedElapsedMs = normalizedElapsedMs,
                receivedElapsedMs = nowElapsedMs,
                receivedWallTimeMs = nowWallMs,
                status = status,
                isReverse = isReverse,
                isValid = false,
                rejectionReason = reason,
            ),
            availability = availability,
        )

        if (status != CarValueStatus.SUCCESS) {
            val avail = when (status) {
                CarValueStatus.UNIMPLEMENTED -> VehicleSpeedAvailability.UNIMPLEMENTED
                CarValueStatus.UNAVAILABLE -> VehicleSpeedAvailability.HARDWARE_UNAVAILABLE
                else -> VehicleSpeedAvailability.HARDWARE_ERROR
            }
            return rejected(reason = "car_value_status_$status", availability = avail)
        }

        if (rawDouble == null || !rawDouble.isFinite()) {
            return rejected(reason = "non_finite_or_null_raw_speed", availability = VehicleSpeedAvailability.HARDWARE_ERROR)
        }

        if (sourceAgeMs < -MAX_FUTURE_TIMESTAMP_SKEW_MS) {
            return rejected(reason = "future_timestamp", availability = VehicleSpeedAvailability.HARDWARE_ERROR)
        }

        if (sourceAgeMs > VEHICLE_SPEED_STALE_MS) {
            return rejected(reason = "stale_timestamp_${sourceAgeMs}ms", availability = VehicleSpeedAvailability.STALE)
        }

        // Normalize -0.0 to +0.0 before sign checks.
        val normalizedRaw = if (rawDouble == 0.0) 0.0 else rawDouble

        if (normalizedRaw > MAX_PLAUSIBLE_VEHICLE_SPEED_MS) {
            return rejected(reason = "implausible_high_speed", availability = VehicleSpeedAvailability.HARDWARE_ERROR)
        }

        if (normalizedRaw < -MAX_PLAUSIBLE_REVERSE_SPEED_MS) {
            return rejected(reason = "implausible_reverse_speed", availability = VehicleSpeedAvailability.HARDWARE_ERROR, isReverse = true)
        }

        if (normalizedRaw < 0.0) {
            // Preserve the signed reverse value for diagnostics, but do not feed a negative
            // reading as forward speed into the non-negative scalar UKF.
            return rejected(reason = "reverse_speed", availability = VehicleSpeedAvailability.AVAILABLE, isReverse = true)
        }

        // Reject physically impossible single-step spikes only when comparing against a
        // recent valid sample (never penalize the first fresh sample after a gap/staleness).
        val prevSpeed = previousValidSample?.speedMetersPerSecond
        if (previousValidSample != null && prevSpeed != null) {
            val dtMs = normalizedElapsedMs - previousValidSample.normalizedElapsedMs
            if (dtMs in 20L..VEHICLE_SPEED_STALE_MS) {
                val dvMs = abs(normalizedRaw - prevSpeed)
                val accelMs2 = dvMs / (dtMs / 1000.0)
                if (accelMs2 > MAX_PLAUSIBLE_VEHICLE_ACCEL_MS2) {
                    return rejected(reason = "implausible_accel_spike", availability = VehicleSpeedAvailability.HARDWARE_ERROR)
                }
            }
        }

        return VehicleSpeedValidationResult(
            sample = RawVehicleSpeedSample(
                rawSignedMetersPerSecond = normalizedRaw,
                speedMetersPerSecond = normalizedRaw,
                rawTimestampMillis = rawTimestampMillis,
                normalizedElapsedMs = normalizedElapsedMs,
                receivedElapsedMs = nowElapsedMs,
                receivedWallTimeMs = nowWallMs,
                status = status,
                isReverse = false,
                isValid = true,
                rejectionReason = null,
            ),
            availability = VehicleSpeedAvailability.AVAILABLE,
        )
    }
}
