package com.dhruvaapp.kt.auto

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.util.Log
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination as CarDestination
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.dhruvaapp.kt.R
import com.dhruvaapp.kt.navigation.RouteData
import com.dhruvaapp.kt.navigation.haversineM
import com.dhruvaapp.kt.tracking.TrackingService
import com.dhruvaapp.kt.voice.ManeuverGuidance
import com.dhruvaapp.kt.voice.VoiceGuidance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.TimeZone

private const val TAG = "DhruvaCarSession"

/**
 * Official Android for Cars App Library entry point for projected Android Auto.
 *
 * Hosts:
 * - [CarHardwareSpeedMonitor] for continuous raw vehicle-speed readings (`CarInfo`).
 * - [CarMapRenderer] for live MapLibre rendering on the car screen surface.
 * - [DhruvaCarScreen] & [CarSearchScreen] for Google-Maps-style navigation templates.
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
    private var mapRenderer: CarMapRenderer? = null
    private var navigationManager: NavigationManager? = null
    private var voiceGuidance: VoiceGuidance? = null
    private var sessionScope: CoroutineScope? = null
    private var navStartedOnHost = false
    private var lastRouteForVoice: RouteData? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                VehicleSpeedHub.startConnectionMonitoring(carContext)
                VehicleSpeedHub.onCarSessionStarted(carContext.carAppApiLevel)

                val monitor = CarHardwareSpeedMonitor(carContext)
                speedMonitor = monitor
                monitor.startIfPermitted()

                ensureTrackingServiceStarted()

                val renderer = CarMapRenderer(carContext)
                mapRenderer = renderer
                runCatching {
                    carContext.getCarService(AppManager::class.java).setSurfaceCallback(renderer)
                }.onFailure {
                    Log.w(TAG, "Unable to attach car SurfaceCallback", it)
                }

                val navMgr = runCatching {
                    carContext.getCarService(NavigationManager::class.java)
                }.getOrNull()
                navigationManager = navMgr
                navMgr?.setNavigationManagerCallback(object : NavigationManagerCallback {
                    override fun onStopNavigation() {
                        CarNavigationHub.setActiveRoute(null)
                    }
                })

                voiceGuidance = VoiceGuidance(carContext)
                startNavigationSync()
            }

            override fun onResume(owner: LifecycleOwner) {
                speedMonitor?.startIfPermitted()
                mapRenderer?.refreshStyleIfNeeded()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                if (navStartedOnHost) {
                    runCatching { navigationManager?.navigationEnded() }
                    navStartedOnHost = false
                }
                sessionScope?.cancel()
                sessionScope = null
                voiceGuidance?.shutdown()
                voiceGuidance = null
                mapRenderer?.release()
                mapRenderer = null
                speedMonitor?.stop()
                speedMonitor = null
                VehicleSpeedHub.onCarSessionStopped()
                VehicleSpeedHub.stopConnectionMonitoring()
            }
        })
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        super.onCarConfigurationChanged(newConfiguration)
        mapRenderer?.refreshStyleIfNeeded()
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val monitor = speedMonitor ?: CarHardwareSpeedMonitor(carContext).also { speedMonitor = it }
        val renderer = mapRenderer ?: CarMapRenderer(carContext).also { mapRenderer = it }
        return DhruvaCarScreen(carContext, monitor, renderer)
    }

    private fun ensureTrackingServiceStarted() {
        val fine = ContextCompat.checkSelfPermission(carContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(carContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (fine || coarse) {
            runCatching {
                ContextCompat.startForegroundService(carContext, Intent(carContext, TrackingService::class.java))
            }.onFailure {
                Log.w(TAG, "Could not start TrackingService from CarSession", it)
            }
        } else {
            Log.w(TAG, "Location permission not yet granted; open DHRUVA on phone to grant")
        }
    }

    private fun startNavigationSync() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        sessionScope = scope
        scope.launch {
            var lastTripUpdateMs = 0L
            combine(
                CarNavigationHub.activeRoute,
                CarNavigationHub.fusionState,
                CarNavigationHub.phoneUiVisible,
            ) { route, state, phoneVisible ->
                Triple(route, state, phoneVisible)
            }.collect { (route, state, phoneVisible) ->
                if (route == null) {
                    if (navStartedOnHost) {
                        runCatching { navigationManager?.navigationEnded() }
                        navStartedOnHost = false
                    }
                    if (lastRouteForVoice != null) {
                        voiceGuidance?.stopRoute()
                        lastRouteForVoice = null
                    }
                    return@collect
                }

                if (!navStartedOnHost) {
                    runCatching { navigationManager?.navigationStarted() }
                    navStartedOnHost = true
                }

                // Drive VoiceGuidance + hub updates here ONLY while the phone UI is hidden,
                // preventing duplicate spoken prompts when both phone and car are open.
                if (!phoneVisible) {
                    if (lastRouteForVoice !== route) {
                        voiceGuidance?.startRoute(route.steps, route.destination.name)
                        lastRouteForVoice = route
                    }
                    val latLon = state.fusedLatLon
                    if (latLon != null) {
                        val remM = haversineM(latLon.lat, latLon.lon, route.destination.lat, route.destination.lon)
                        val g = voiceGuidance?.onPositionUpdate(latLon, remM)
                        val remSec = CarNavigationMapper.estimateRemainingDurationSec(route, remM)
                        CarNavigationHub.updateGuidance(g, remM, remSec)
                    }
                } else {
                    lastRouteForVoice = route
                }

                val now = System.currentTimeMillis()
                if (now - lastTripUpdateMs >= CarNavigationMapper.MIN_TEMPLATE_INVALIDATE_INTERVAL_MS) {
                    lastTripUpdateMs = now
                    pushTripToHost(route, CarNavigationHub.guidance.value, CarNavigationHub.remainingDistanceM.value, CarNavigationHub.remainingDurationSec.value)
                }
            }
        }
    }

    private fun pushTripToHost(
        route: RouteData,
        guidance: ManeuverGuidance?,
        remainingM: Double?,
        remainingSec: Long?,
    ) {
        val navMgr = navigationManager ?: return
        runCatching {
            val destDistM = remainingM ?: (route.distanceKm * 1000.0)
            val destSec = remainingSec ?: (route.durationMin * 60L)
            val carDest = CarDestination.Builder()
                .setName(route.destination.name)
                .setAddress(route.destination.address.ifBlank { route.destination.name })
                .build()
            val destEstimate = buildTravelEstimate(destDistM, destSec)
            val tripBuilder = Trip.Builder()
                .addDestination(carDest, destEstimate)
            if (guidance != null) {
                val step = buildCarStep(carContext, guidance)
                val stepEst = buildTravelEstimate(guidance.distanceM, maxOf(0L, (guidance.distanceM / 10.0).toLong()))
                tripBuilder.addStep(step, stepEst)
                if (guidance.step.streetName.isNotBlank()) {
                    tripBuilder.setCurrentRoad(guidance.step.streetName)
                }
            }
            navMgr.updateTrip(tripBuilder.build())
        }
    }
}

/**
 * Google-Maps-style projected Android Auto navigation screen backed by [CarMapRenderer].
 * Throttles template invalidations (~1 Hz) while the underlying MapLibre surface updates at 10 Hz.
 */
class DhruvaCarScreen(
    carContext: CarContext,
    private val speedMonitor: CarHardwareSpeedMonitor,
    private val mapRenderer: CarMapRenderer,
) : Screen(carContext) {

    private var screenScope: CoroutineScope? = null
    private var collectJob: Job? = null
    private var lastInvalidateMs = 0L
    private var lastContentKey: String? = null
    private var isPanMode = false

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                screenScope = scope
                collectJob = scope.launch {
                    combine(
                        CarNavigationHub.fusionState,
                        CarNavigationHub.activeRoute,
                        CarNavigationHub.guidance,
                    ) { state, route, guidance ->
                        Triple(state, route, guidance)
                    }.collect { (state, route, guidance) ->
                        val hasPerm = speedMonitor.hasSpeedPermission()
                        val key = if (route != null && guidance != null) {
                            val d = CarNavigationMapper.formatDistance(guidance.distanceM)
                            "nav|${route.destination.name}|${guidance.instruction}|${d.value}${d.isKilometers}|${state.navigationMode}|$hasPerm|$isPanMode"
                        } else {
                            val title = CarNavigationMapper.formatFreeRoamTitle(
                                mode = state.navigationMode,
                                speedKmh = state.modelVelocityKmh ?: state.fused?.v?.let { it * 3.6 },
                                hasOrigin = state.fusedLatLon != null,
                                hasCarSpeed = state.rawVehicleSpeedKmh != null,
                            )
                            "idle|$title|$hasPerm|$isPanMode"
                        }
                        val now = System.currentTimeMillis()
                        if (CarNavigationMapper.shouldInvalidateTemplate(now, lastInvalidateMs, lastContentKey, key)) {
                            lastInvalidateMs = now
                            lastContentKey = key
                            invalidate()
                        }
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                collectJob?.cancel()
                collectJob = null
                screenScope?.cancel()
                screenScope = null
            }
        })
    }

    override fun onGetTemplate(): Template {
        val state = CarNavigationHub.fusionState.value
        val route = CarNavigationHub.activeRoute.value
        val guidance = CarNavigationHub.guidance.value
        val hasPerm = speedMonitor.hasSpeedPermission()

        val actionStripBuilder = ActionStrip.Builder()
        if (!hasPerm) {
            actionStripBuilder.addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_speed_permission_grant))
                    .setOnClickListener {
                        speedMonitor.requestSpeedPermission {
                            lastContentKey = null
                            invalidate()
                        }
                    }
                    .build(),
            )
        }
        actionStripBuilder.addAction(
            Action.Builder()
                .setIcon(carIcon(carContext, R.drawable.ic_search))
                .setOnClickListener { screenManager.push(CarSearchScreen(carContext)) }
                .build(),
        )
        if (route != null) {
            actionStripBuilder.addAction(
                Action.Builder()
                    .setIcon(carIcon(carContext, R.drawable.ic_close))
                    .setOnClickListener {
                        CarNavigationHub.setActiveRoute(null)
                        lastContentKey = null
                        invalidate()
                    }
                    .build(),
            )
        } else if (hasPerm) {
            actionStripBuilder.addAction(
                Action.Builder()
                    .setIcon(carIcon(carContext, R.drawable.ic_refresh))
                    .setOnClickListener {
                        speedMonitor.startIfPermitted()
                        lastContentKey = null
                        invalidate()
                    }
                    .build(),
            )
        }

        val mapActionStrip = ActionStrip.Builder()
            .addAction(Action.PAN)
            .addAction(
                Action.Builder()
                    .setIcon(carIcon(carContext, R.drawable.ic_zoom_in))
                    .setOnClickListener { mapRenderer.zoomIn() }
                    .build(),
            )
            .addAction(
                Action.Builder()
                    .setIcon(carIcon(carContext, R.drawable.ic_zoom_out))
                    .setOnClickListener { mapRenderer.zoomOut() }
                    .build(),
            )
            .addAction(
                Action.Builder()
                    .setIcon(carIcon(carContext, R.drawable.ic_recenter))
                    .setOnClickListener { mapRenderer.recenter() }
                    .build(),
            )
            .build()

        val builder = NavigationTemplate.Builder()
            .setActionStrip(actionStripBuilder.build())
            .setMapActionStrip(mapActionStrip)
            .setPanModeListener { panning ->
                isPanMode = panning
                mapRenderer.setPanMode(panning)
                lastContentKey = null
                invalidate()
            }

        if (route != null) {
            val info = if (guidance != null) {
                RoutingInfo.Builder()
                    .setCurrentStep(buildCarStep(carContext, guidance), toCarDistance(guidance.distanceM))
                    .build()
            } else {
                RoutingInfo.Builder().setLoading(true).build()
            }
            builder.setNavigationInfo(info)
            val remM = CarNavigationHub.remainingDistanceM.value ?: (route.distanceKm * 1000.0)
            val remSec = CarNavigationHub.remainingDurationSec.value ?: (route.durationMin * 60L)
            builder.setDestinationTravelEstimate(buildTravelEstimate(remM, remSec))
        } else {
            val title = CarNavigationMapper.formatFreeRoamTitle(
                mode = state.navigationMode,
                speedKmh = state.modelVelocityKmh ?: state.fused?.v?.let { it * 3.6 },
                hasOrigin = state.fusedLatLon != null,
                hasCarSpeed = state.rawVehicleSpeedKmh != null,
            )
            builder.setNavigationInfo(
                MessageInfo.Builder(title)
                    .setText(if (hasPerm) "DHRUVA · Offline-ready navigation" else "Tap Enable speed for vehicle speed")
                    .build(),
            )
            builder.setBackgroundColor(CarColor.PRIMARY)
        }

        return builder.build()
    }
}

private fun carIcon(carContext: CarContext, resId: Int): CarIcon =
    CarIcon.Builder(IconCompat.createWithResource(carContext, resId)).build()

private fun toCarDistance(distanceM: Double): Distance {
    val d = CarNavigationMapper.formatDistance(distanceM)
    return if (d.isKilometers) {
        Distance.create(d.value, Distance.UNIT_KILOMETERS)
    } else {
        Distance.create(d.value, Distance.UNIT_METERS)
    }
}

private fun buildTravelEstimate(remainingDistanceM: Double, remainingDurationSec: Long): TravelEstimate {
    val safeSec = maxOf(0L, remainingDurationSec)
    val arrival = DateTimeWithZone.create(
        System.currentTimeMillis() + safeSec * 1000L,
        TimeZone.getDefault(),
    )
    return TravelEstimate.Builder(toCarDistance(remainingDistanceM), arrival)
        .setRemainingTimeSeconds(safeSec)
        .build()
}

private fun buildCarStep(carContext: CarContext, guidance: ManeuverGuidance): Step {
    val kind = CarNavigationMapper.mapManeuver(guidance.step)
    val maneuverType = when (kind) {
        CarManeuverKind.DEPART -> Maneuver.TYPE_DEPART
        CarManeuverKind.ARRIVE -> Maneuver.TYPE_DESTINATION
        CarManeuverKind.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
        CarManeuverKind.TURN_LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
        CarManeuverKind.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
        CarManeuverKind.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
        CarManeuverKind.TURN_RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
        CarManeuverKind.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
        CarManeuverKind.UTURN -> Maneuver.TYPE_U_TURN_LEFT
        CarManeuverKind.ROUNDABOUT -> Maneuver.TYPE_ROUNDABOUT_ENTER_CW
        CarManeuverKind.MERGE -> Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED
        CarManeuverKind.FORK_LEFT -> Maneuver.TYPE_FORK_LEFT
        CarManeuverKind.FORK_RIGHT -> Maneuver.TYPE_FORK_RIGHT
        CarManeuverKind.STRAIGHT -> Maneuver.TYPE_STRAIGHT
    }
    val maneuver = Maneuver.Builder(maneuverType)
        .setIcon(carIcon(carContext, guidance.iconRes))
        .build()
    val cue = guidance.step.streetName.ifBlank { guidance.instruction }
    return Step.Builder(cue)
        .setManeuver(maneuver)
        .apply {
            if (guidance.step.streetName.isNotBlank()) setRoad(guidance.step.streetName)
        }
        .build()
}
