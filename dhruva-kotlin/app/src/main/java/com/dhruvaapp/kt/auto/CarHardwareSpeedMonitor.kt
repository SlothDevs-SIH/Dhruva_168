package com.dhruvaapp.kt.auto

import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.CarInfo
import androidx.car.app.hardware.info.Speed
import androidx.car.app.versioning.CarAppApiLevels
import androidx.core.content.ContextCompat

private const val TAG = "CarSpeedMonitor"

/**
 * Manages the official projected Android Auto [CarHardwareManager] / [CarInfo]
 * speed subscription inside an active [androidx.car.app.Session].
 *
 * Reads ONLY [Speed.getRawSpeedMetersPerSecond]. Never reads or substitutes
 * dashboard display speed. Safe on vehicles that do not support raw speed.
 */
class CarHardwareSpeedMonitor(private val carContext: CarContext) {
    private var carInfo: CarInfo? = null
    private var subscribed = false

    private val speedListener = OnCarDataAvailableListener<Speed> { speedData ->
        try {
            val rawValue: CarValue<Float> = speedData.rawSpeedMetersPerSecond
            VehicleSpeedHub.onRawSpeedUpdate(
                rawSpeedMetersPerSecond = rawValue.value,
                rawTimestampMillis = rawValue.timestampMillis,
                status = rawValue.status,
                nowElapsedMs = SystemClock.elapsedRealtime(),
                nowWallMs = System.currentTimeMillis(),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Error handling raw vehicle speed callback", t)
            VehicleSpeedHub.onHardwareStatus(
                VehicleSpeedAvailability.HARDWARE_ERROR,
                error = t.message ?: t::class.java.simpleName,
            )
        }
    }

    fun hasSpeedPermission(): Boolean =
        ContextCompat.checkSelfPermission(carContext, CAR_SPEED_PERMISSION) == PackageManager.PERMISSION_GRANTED

    /**
     * Checks permission and Car App API level, then subscribes to continuous raw
     * vehicle speed updates if supported. Safe to call repeatedly (idempotent).
     */
    fun startIfPermitted(): Boolean {
        if (!hasSpeedPermission()) {
            VehicleSpeedHub.onPermissionStateChanged(CarSpeedPermissionState.DENIED)
            return false
        }
        VehicleSpeedHub.onPermissionStateChanged(CarSpeedPermissionState.GRANTED)

        if (subscribed) return true

        val apiLevel = carContext.carAppApiLevel
        if (apiLevel < CarAppApiLevels.LEVEL_3) {
            VehicleSpeedHub.onHardwareStatus(
                VehicleSpeedAvailability.UNSUPPORTED_API_LEVEL,
                error = "Car App API level $apiLevel < 3",
            )
            return false
        }

        return try {
            val manager = carContext.getCarService(CarHardwareManager::class.java)
            val info = manager.carInfo
            VehicleSpeedHub.onHardwareStatus(VehicleSpeedAvailability.WAITING_FOR_DATA)
            info.addSpeedListener(ContextCompat.getMainExecutor(carContext), speedListener)
            carInfo = info
            subscribed = true
            Log.i(TAG, "Subscribed to raw vehicle speed via CarHardwareManager/CarInfo")
            true
        } catch (se: SecurityException) {
            Log.w(TAG, "CAR_SPEED denied by host", se)
            VehicleSpeedHub.onPermissionStateChanged(CarSpeedPermissionState.DENIED)
            VehicleSpeedHub.onHardwareStatus(
                VehicleSpeedAvailability.PERMISSION_DENIED,
                error = se.message ?: "SecurityException",
            )
            false
        } catch (e: UnsupportedOperationException) {
            Log.w(TAG, "CarHardwareManager speed unsupported on host", e)
            VehicleSpeedHub.onHardwareStatus(
                VehicleSpeedAvailability.UNIMPLEMENTED,
                error = e.message ?: "UnsupportedOperationException",
            )
            false
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to subscribe to raw vehicle speed", t)
            VehicleSpeedHub.onHardwareStatus(
                VehicleSpeedAvailability.HARDWARE_ERROR,
                error = t.message ?: t::class.java.simpleName,
            )
            false
        }
    }

    /**
     * Prompts the user for [CAR_SPEED_PERMISSION] through [CarContext.requestPermissions].
     * On Android Auto, the prompt appears on the connected phone screen.
     */
    fun requestSpeedPermission(onResult: (granted: Boolean) -> Unit) {
        if (hasSpeedPermission()) {
            startIfPermitted()
            onResult(true)
            return
        }
        try {
            carContext.requestPermissions(listOf(CAR_SPEED_PERMISSION)) { granted, _ ->
                val ok = granted.contains(CAR_SPEED_PERMISSION)
                if (ok) {
                    VehicleSpeedHub.onPermissionStateChanged(CarSpeedPermissionState.GRANTED)
                    startIfPermitted()
                } else {
                    VehicleSpeedHub.onPermissionStateChanged(CarSpeedPermissionState.DENIED)
                }
                onResult(ok)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to request CAR_SPEED permission", t)
            VehicleSpeedHub.onHardwareStatus(
                VehicleSpeedAvailability.HARDWARE_ERROR,
                error = t.message ?: t::class.java.simpleName,
            )
            onResult(false)
        }
    }

    /** Idempotently unregisters the speed listener and releases CarInfo reference. */
    fun stop() {
        val info = carInfo
        carInfo = null
        if (subscribed && info != null) {
            runCatching { info.removeSpeedListener(speedListener) }
                .onFailure { Log.w(TAG, "Error removing speed listener", it) }
        }
        subscribed = false
    }
}
