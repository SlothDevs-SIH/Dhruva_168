package com.dhruvaapp.kt.fusion

import com.dhruvaapp.kt.auto.AndroidAutoConnectionState
import com.dhruvaapp.kt.auto.CarSpeedPermissionState
import com.dhruvaapp.kt.auto.VehicleSpeedAvailability

/** Explicit navigation modes for dynamic sensor-source prioritization. */
enum class NavigationMode {
    GNSS_PRIMARY,
    VEHICLE_SPEED_ASSISTED,
    PHONE_INERTIAL_FALLBACK,
}

/** Active velocity source feeding the UKF on the current tick. */
enum class VelocitySource {
    GNSS_DOPPLER,
    GNSS_DISPLACEMENT,
    GNSS_AND_VEHICLE_SPEED,
    VEHICLE_RAW_SPEED,
    VEHICLE_SPEED_ZERO,
    STATIONARY_ZUPT,
    PHONE_ACCEL_AND_ML,
    PHONE_ACCEL,
    ML_MODEL_CALIBRATED,
    INITIALIZED_PRIOR_HOLD,
}

data class NavigationModeDecision(
    val mode: NavigationMode,
    val gnssReliable: Boolean,
    val activeVelocitySource: VelocitySource,
    val fallbackReason: String,
)

/**
 * Pure dynamic sensor-source selector.
 *
 * Priority:
 * 1. [NavigationMode.GNSS_PRIMARY] — reliable GNSS available (raw vehicle speed
 *    is additionally fused when valid & fresh).
 * 2. [NavigationMode.VEHICLE_SPEED_ASSISTED] — GNSS lost/unreliable, valid fresh
 *    raw Android Auto vehicle speed available (phone gyro handles heading).
 * 3. [NavigationMode.PHONE_INERTIAL_FALLBACK] — GNSS lost/unreliable and valid raw
 *    vehicle speed unavailable (phone accel propagation + gyro + existing ML model).
 */
object NavigationModeController {
    fun selectMode(
        gnssReliable: Boolean,
        hasEverHadGnssFix: Boolean,
        connectionState: AndroidAutoConnectionState,
        permissionState: CarSpeedPermissionState,
        vehicleSpeedAvailability: VehicleSpeedAvailability,
        hasFreshValidVehicleSpeed: Boolean,
        vehicleSpeedDisagreement: Boolean = false,
    ): NavigationModeDecision {
        if (gnssReliable) {
            val usableCarSpeed = hasFreshValidVehicleSpeed && !vehicleSpeedDisagreement
            val reason = when {
                usableCarSpeed -> "gnss_live_with_vehicle_speed"
                vehicleSpeedDisagreement -> "gnss_live_vehicle_speed_disagreement"
                else -> "gnss_live"
            }
            return NavigationModeDecision(
                mode = NavigationMode.GNSS_PRIMARY,
                gnssReliable = true,
                activeVelocitySource = if (usableCarSpeed) VelocitySource.GNSS_AND_VEHICLE_SPEED else VelocitySource.GNSS_DOPPLER,
                fallbackReason = reason,
            )
        }

        if (hasFreshValidVehicleSpeed) {
            val reason = if (hasEverHadGnssFix) {
                "gnss_stale_using_vehicle_speed"
            } else {
                "gnss_never_fixed_using_vehicle_speed"
            }
            return NavigationModeDecision(
                mode = NavigationMode.VEHICLE_SPEED_ASSISTED,
                gnssReliable = false,
                activeVelocitySource = VelocitySource.VEHICLE_RAW_SPEED,
                fallbackReason = reason,
            )
        }

        val prefix = if (hasEverHadGnssFix) "gnss_stale" else "gnss_no_fix"
        val carReason = when {
            connectionState == AndroidAutoConnectionState.DISCONNECTED -> "aa_disconnected"
            connectionState == AndroidAutoConnectionState.CONNECTED_NON_PROJECTED -> "aa_non_projected"
            permissionState == CarSpeedPermissionState.DENIED -> "car_speed_permission_denied"
            vehicleSpeedAvailability == VehicleSpeedAvailability.PERMISSION_DENIED -> "car_speed_permission_denied"
            vehicleSpeedAvailability == VehicleSpeedAvailability.UNSUPPORTED_API_LEVEL -> "car_api_level_unsupported"
            vehicleSpeedAvailability == VehicleSpeedAvailability.UNIMPLEMENTED -> "raw_speed_unimplemented"
            vehicleSpeedAvailability == VehicleSpeedAvailability.HARDWARE_UNAVAILABLE -> "raw_speed_unavailable"
            vehicleSpeedAvailability == VehicleSpeedAvailability.HARDWARE_ERROR -> "raw_speed_hardware_error"
            vehicleSpeedAvailability == VehicleSpeedAvailability.STALE -> "raw_speed_stale"
            vehicleSpeedAvailability == VehicleSpeedAvailability.WAITING_FOR_DATA -> "waiting_for_raw_speed"
            else -> "raw_speed_unavailable"
        }

        return NavigationModeDecision(
            mode = NavigationMode.PHONE_INERTIAL_FALLBACK,
            gnssReliable = false,
            activeVelocitySource = VelocitySource.INITIALIZED_PRIOR_HOLD,
            fallbackReason = "${prefix}_$carReason",
        )
    }
}
