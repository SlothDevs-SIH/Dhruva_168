package com.dhruvaapp.kt.auto

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Observer
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "DhruvaCarHub"

/**
 * Process-wide Android Auto bridge connecting [CarConnection] and
 * [DhruvaCarAppService] / [CarHardwareSpeedMonitor] to [com.dhruvaapp.kt.tracking.TrackingService].
 * Delegates all state transitions to the pure-Kotlin [VehicleSpeedStateStore].
 */
object VehicleSpeedHub {
    private val store = VehicleSpeedStateStore()
    val state: StateFlow<VehicleSpeedSnapshot> = store.state

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val monitorRefCount = AtomicInteger(0)
    private var carConnection: CarConnection? = null
    private val connectionObserver = Observer<Int> { type ->
        onCarConnectionTypeChanged(type ?: CarConnection.CONNECTION_TYPE_NOT_CONNECTED)
    }

    /**
     * Starts observing Android Auto connection type via the official [CarConnection] API.
     * Safe to call on devices without Android Auto or Play Services (never throws).
     * Works with zero internet, GPS, cellular, or OBD-II hardware.
     */
    fun startConnectionMonitoring(context: Context) {
        if (monitorRefCount.incrementAndGet() > 1) return
        val appContext = context.applicationContext
        mainHandler.post {
            runCatching {
                val conn = CarConnection(appContext)
                carConnection = conn
                conn.type.observeForever(connectionObserver)
                Log.i(TAG, "CarConnection monitoring started")
            }.onFailure { err ->
                Log.w(TAG, "CarConnection unavailable on this device: ${err.message}")
                monitorRefCount.decrementAndGet()
            }
        }
    }

    fun stopConnectionMonitoring() {
        val remaining = monitorRefCount.updateAndGet { c -> if (c > 0) c - 1 else 0 }
        if (remaining > 0) return
        mainHandler.post {
            runCatching {
                carConnection?.type?.removeObserver(connectionObserver)
            }
            carConnection = null
        }
    }

    internal fun onCarConnectionTypeChanged(type: Int) {
        val mapped = when (type) {
            CarConnection.CONNECTION_TYPE_PROJECTION -> AndroidAutoConnectionState.CONNECTED_PROJECTED
            CarConnection.CONNECTION_TYPE_NATIVE -> AndroidAutoConnectionState.CONNECTED_NON_PROJECTED
            else -> AndroidAutoConnectionState.DISCONNECTED
        }
        Log.i(TAG, "CarConnection state -> $mapped (raw=$type)")
        store.onConnectionStateChanged(mapped)
    }

    fun onCarSessionStarted(apiLevel: Int) {
        Log.i(TAG, "CarApp session started (carAppApiLevel=$apiLevel)")
        store.onCarSessionStarted(apiLevel)
    }

    fun onCarSessionStopped() {
        Log.i(TAG, "CarApp session stopped")
        store.onCarSessionStopped()
    }

    fun onPermissionStateChanged(permissionState: CarSpeedPermissionState) {
        Log.i(TAG, "CAR_SPEED permission -> $permissionState")
        store.onPermissionStateChanged(permissionState)
    }

    fun onHardwareStatus(availability: VehicleSpeedAvailability, error: String? = null) {
        Log.i(TAG, "Vehicle speed hardware status -> $availability${error?.let { " ($it)" } ?: ""}")
        store.onHardwareStatus(availability, error)
    }

    fun onRawSpeedUpdate(
        rawSpeedMetersPerSecond: Float?,
        rawTimestampMillis: Long,
        status: Int,
        nowElapsedMs: Long,
        nowWallMs: Long,
    ): VehicleSpeedValidationResult {
        val finalResult = store.onRawSpeedUpdate(
            rawSpeedMetersPerSecond = rawSpeedMetersPerSecond,
            rawTimestampMillis = rawTimestampMillis,
            status = status,
            nowElapsedMs = nowElapsedMs,
            nowWallMs = nowWallMs,
        )
        if (!finalResult.sample.isValid) {
            Log.d(
                TAG,
                "Rejected raw vehicle speed: reason=${finalResult.sample.rejectionReason}, status=$status, raw=$rawSpeedMetersPerSecond",
            )
        }
        return finalResult
    }

    fun snapshotAt(nowElapsedMs: Long): VehicleSpeedSnapshot = store.snapshotAt(nowElapsedMs)
}
