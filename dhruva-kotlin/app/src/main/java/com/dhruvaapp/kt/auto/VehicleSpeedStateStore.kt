package com.dhruvaapp.kt.auto

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Pure-Kotlin state container for Android Auto connection status and raw vehicle-speed
 * readings (zero Android framework dependencies so JVM unit tests exercise it directly).
 *
 * Keeps connection state strictly separate from raw vehicle-speed availability.
 */
class VehicleSpeedStateStore {
    private val _state = MutableStateFlow(VehicleSpeedSnapshot())
    val state: StateFlow<VehicleSpeedSnapshot> = _state.asStateFlow()

    fun onConnectionStateChanged(mapped: AndroidAutoConnectionState) {
        _state.update { prev ->
            if (mapped == AndroidAutoConnectionState.DISCONNECTED) {
                prev.copy(
                    connectionState = mapped,
                    carAppSessionActive = false,
                    availability = VehicleSpeedAvailability.UNAVAILABLE,
                    latestValidSample = null,
                    lastError = null,
                )
            } else if (mapped == AndroidAutoConnectionState.CONNECTED_NON_PROJECTED) {
                // Dhruva targets projected Android Auto only, not AAOS-specific APIs.
                prev.copy(
                    connectionState = mapped,
                    availability = if (prev.carAppSessionActive) prev.availability else VehicleSpeedAvailability.UNAVAILABLE,
                )
            } else {
                prev.copy(connectionState = mapped)
            }
        }
    }

    fun onCarSessionStarted(apiLevel: Int) {
        _state.update {
            it.copy(
                carAppSessionActive = true,
                carAppApiLevel = apiLevel,
                lastError = null,
            )
        }
    }

    fun onCarSessionStopped() {
        _state.update {
            it.copy(
                carAppSessionActive = false,
                availability = VehicleSpeedAvailability.UNAVAILABLE,
                latestValidSample = null,
            )
        }
    }

    fun onPermissionStateChanged(permissionState: CarSpeedPermissionState) {
        _state.update { prev ->
            val avail = if (permissionState == CarSpeedPermissionState.DENIED) {
                VehicleSpeedAvailability.PERMISSION_DENIED
            } else {
                prev.availability
            }
            prev.copy(
                permissionState = permissionState,
                availability = avail,
                latestValidSample = if (permissionState == CarSpeedPermissionState.DENIED) null else prev.latestValidSample,
            )
        }
    }

    fun onHardwareStatus(availability: VehicleSpeedAvailability, error: String? = null) {
        _state.update { prev ->
            val clearValid = availability == VehicleSpeedAvailability.UNAVAILABLE ||
                availability == VehicleSpeedAvailability.PERMISSION_DENIED ||
                availability == VehicleSpeedAvailability.UNSUPPORTED_API_LEVEL ||
                availability == VehicleSpeedAvailability.UNIMPLEMENTED ||
                availability == VehicleSpeedAvailability.HARDWARE_UNAVAILABLE ||
                availability == VehicleSpeedAvailability.HARDWARE_ERROR
            prev.copy(
                availability = availability,
                latestValidSample = if (clearValid) null else prev.latestValidSample,
                lastError = error,
            )
        }
    }

    fun onRawSpeedUpdate(
        rawSpeedMetersPerSecond: Float?,
        rawTimestampMillis: Long,
        status: Int,
        nowElapsedMs: Long,
        nowWallMs: Long,
    ): VehicleSpeedValidationResult {
        var result: VehicleSpeedValidationResult? = null
        _state.update { prev ->
            val validation = VehicleSpeedValidator.validate(
                rawSpeedMetersPerSecond = rawSpeedMetersPerSecond,
                rawTimestampMillis = rawTimestampMillis,
                status = status,
                nowElapsedMs = nowElapsedMs,
                nowWallMs = nowWallMs,
                previousValidSample = prev.latestValidSample,
            )
            result = validation
            val sample = validation.sample
            val clearPrior = sample.isReverse ||
                validation.availability == VehicleSpeedAvailability.UNIMPLEMENTED ||
                validation.availability == VehicleSpeedAvailability.HARDWARE_UNAVAILABLE ||
                validation.availability == VehicleSpeedAvailability.STALE
            val priorValid = if (clearPrior) null else prev.latestValidSample
            val priorStillFresh = priorValid != null && sampleAgeMs(priorValid, nowElapsedMs) <= VEHICLE_SPEED_STALE_MS
            val updatedValid = when {
                sample.isValid -> sample
                priorStillFresh -> priorValid
                else -> null
            }
            val effectiveAvailability = when {
                sample.isValid -> VehicleSpeedAvailability.AVAILABLE
                priorStillFresh -> VehicleSpeedAvailability.AVAILABLE
                else -> validation.availability
            }
            prev.copy(
                availability = effectiveAvailability,
                latestValidSample = updatedValid,
                lastReceivedSample = sample,
                lastRejectedReason = sample.rejectionReason,
                lastError = if (validation.availability == VehicleSpeedAvailability.HARDWARE_ERROR) sample.rejectionReason else null,
                lastUpdatedElapsedMs = nowElapsedMs,
            )
        }
        return result!!
    }

    /**
     * Evaluates freshness at [nowElapsedMs] without waiting for another callback.
     * If the latest valid sample exceeds [VEHICLE_SPEED_STALE_MS], marks availability STALE.
     */
    fun snapshotAt(nowElapsedMs: Long): VehicleSpeedSnapshot {
        val current = _state.value
        val sample = current.latestValidSample ?: return current
        val ageMs = sampleAgeMs(sample, nowElapsedMs)
        return if (ageMs > VEHICLE_SPEED_STALE_MS) {
            val stale = current.copy(availability = VehicleSpeedAvailability.STALE)
            _state.compareAndSet(current, stale)
            stale
        } else {
            current
        }
    }

    fun reset() {
        _state.value = VehicleSpeedSnapshot()
    }
}
