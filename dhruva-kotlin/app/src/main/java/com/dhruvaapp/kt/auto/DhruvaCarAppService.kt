package com.dhruvaapp.kt.auto

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.dhruvaapp.kt.R

/**
 * Official Android for Cars App Library entry point for projected Android Auto.
 *
 * Bridges projected head-unit sessions to [CarHardwareSpeedMonitor] so raw vehicle
 * speed flows into [VehicleSpeedHub] and [com.dhruvaapp.kt.tracking.TrackingService]
 * without internet, GPS, cellular, or OBD-II hardware.
 */
class DhruvaCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator {
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return if (isDebuggable) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }
    }

    override fun onCreateSession(): Session = DhruvaCarSession()
}

class DhruvaCarSession : Session() {
    private var speedMonitor: CarHardwareSpeedMonitor? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                VehicleSpeedHub.startConnectionMonitoring(carContext)
                VehicleSpeedHub.onCarSessionStarted(carContext.carAppApiLevel)
                val monitor = CarHardwareSpeedMonitor(carContext)
                speedMonitor = monitor
                monitor.startIfPermitted()
            }

            override fun onResume(owner: LifecycleOwner) {
                speedMonitor?.startIfPermitted()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                speedMonitor?.stop()
                speedMonitor = null
                VehicleSpeedHub.onCarSessionStopped()
                VehicleSpeedHub.stopConnectionMonitoring()
            }
        })
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val monitor = speedMonitor ?: CarHardwareSpeedMonitor(carContext).also { speedMonitor = it }
        return DhruvaCarScreen(carContext, monitor)
    }
}

/**
 * Minimal navigation-category screen required to keep the projected Android Auto
 * session alive and let the user grant [CAR_SPEED_PERMISSION] from the head unit.
 */
class DhruvaCarScreen(
    carContext: CarContext,
    private val speedMonitor: CarHardwareSpeedMonitor,
) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val hasPerm = speedMonitor.hasSpeedPermission()
        val primaryAction = if (!hasPerm) {
            Action.Builder()
                .setTitle(carContext.getString(R.string.car_speed_permission_grant))
                .setOnClickListener {
                    speedMonitor.requestSpeedPermission { invalidate() }
                }
                .build()
        } else {
            Action.Builder()
                .setTitle(carContext.getString(R.string.car_speed_refresh))
                .setOnClickListener {
                    speedMonitor.startIfPermitted()
                    invalidate()
                }
                .build()
        }

        val actionStrip = ActionStrip.Builder()
            .addAction(primaryAction)
            .build()

        return NavigationTemplate.Builder()
            .setActionStrip(actionStrip)
            .build()
    }
}
