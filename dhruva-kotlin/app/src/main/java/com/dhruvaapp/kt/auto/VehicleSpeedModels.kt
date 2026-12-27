package com.dhruvaapp.kt.auto

/**
 * Official projected Android Auto permission for CarInfo vehicle speed.
 * Deliberately NOT android.car.permission.CAR_SPEED (Android Automotive OS).
 */
const val CAR_SPEED_PERMISSION = "com.google.android.gms.permission.CAR_SPEED"

/** Mirrors androidx.car.app.hardware.common.CarValue status codes for pure-JVM testing. */
object CarValueStatus {
    const val UNKNOWN = 0
    const val SUCCESS = 1
    const val UNIMPLEMENTED = 2
    const val UNAVAILABLE = 3
}

/** Connection state reported by androidx.car.app.connection.CarConnection. */
enum class AndroidAutoConnectionState {
    DISCONNECTED,
    CONNECTED_PROJECTED,
    CONNECTED_NON_PROJECTED,
}

/** Runtime permission state for com.google.android.gms.permission.CAR_SPEED. */
enum class CarSpeedPermissionState {
    UNKNOWN,
    GRANTED,
    DENIED,
}

/** Availability of raw vehicle speed, tracked separately from Android Auto connection state. */
enum class VehicleSpeedAvailability {
    UNAVAILABLE,
    PERMISSION_DENIED,
    UNSUPPORTED_API_LEVEL,
    UNIMPLEMENTED,
    HARDWARE_UNAVAILABLE,
    HARDWARE_ERROR,
    WAITING_FOR_DATA,
    AVAILABLE,
    STALE,
}

/**
 * Validated (or rejected) raw vehicle speed reading from CarInfo.getRawSpeedMetersPerSecond().
 *
 * [rawSignedMetersPerSecond] preserves the exact signed value reported by the host
 * (negative indicates reverse on vehicles that report signed speed).
 * [speedMetersPerSecond] is populated only for valid non-negative forward readings
 * (including exact 0.0 m/s) and is never substituted with dashboard display speed.
 */
data class RawVehicleSpeedSample(
    val rawSignedMetersPerSecond: Double?,
    val speedMetersPerSecond: Double?,
    val rawTimestampMillis: Long,
    val normalizedElapsedMs: Long,
    val receivedElapsedMs: Long,
    val receivedWallTimeMs: Long,
    val status: Int,
    val isReverse: Boolean,
    val isValid: Boolean,
    val rejectionReason: String? = null,
)

/**
 * Combined Android Auto connection and raw vehicle-speed state.
 * Connection state and raw vehicle-speed availability are intentionally independent:
 * a phone may be projected to Android Auto while speed is denied, unimplemented,
 * stale, or errored.
 */
data class VehicleSpeedSnapshot(
    val connectionState: AndroidAutoConnectionState = AndroidAutoConnectionState.DISCONNECTED,
    val carAppSessionActive: Boolean = false,
    val permissionState: CarSpeedPermissionState = CarSpeedPermissionState.UNKNOWN,
    val availability: VehicleSpeedAvailability = VehicleSpeedAvailability.UNAVAILABLE,
    val carAppApiLevel: Int? = null,
    val latestValidSample: RawVehicleSpeedSample? = null,
    val lastReceivedSample: RawVehicleSpeedSample? = null,
    val lastRejectedReason: String? = null,
    val lastError: String? = null,
    val lastUpdatedElapsedMs: Long = 0L,
)
