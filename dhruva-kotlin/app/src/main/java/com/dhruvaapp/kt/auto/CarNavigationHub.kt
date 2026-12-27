package com.dhruvaapp.kt.auto

import com.dhruvaapp.kt.navigation.RouteData
import com.dhruvaapp.kt.tracking.DhruvaFusionState
import com.dhruvaapp.kt.voice.ManeuverGuidance
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared process-wide navigation bridge between [com.dhruvaapp.kt.tracking.TrackingService],
 * [com.dhruvaapp.kt.MainActivity], and the projected Android Auto [DhruvaCarSession].
 *
 * Keeps the phone UI and car screen synchronized in both directions so starting or
 * stopping a route on either screen updates both displays immediately.
 */
object CarNavigationHub {
    private val _fusionState = MutableStateFlow(DhruvaFusionState())
    val fusionState: StateFlow<DhruvaFusionState> = _fusionState.asStateFlow()

    private val _activeRoute = MutableStateFlow<RouteData?>(null)
    val activeRoute: StateFlow<RouteData?> = _activeRoute.asStateFlow()

    private val _guidance = MutableStateFlow<ManeuverGuidance?>(null)
    val guidance: StateFlow<ManeuverGuidance?> = _guidance.asStateFlow()

    private val _remainingDistanceM = MutableStateFlow<Double?>(null)
    val remainingDistanceM: StateFlow<Double?> = _remainingDistanceM.asStateFlow()

    private val _remainingDurationSec = MutableStateFlow<Long?>(null)
    val remainingDurationSec: StateFlow<Long?> = _remainingDurationSec.asStateFlow()

    private val _phoneUiVisible = MutableStateFlow(false)
    val phoneUiVisible: StateFlow<Boolean> = _phoneUiVisible.asStateFlow()

    fun updateFusionState(state: DhruvaFusionState) {
        _fusionState.value = state
    }

    fun setPhoneUiVisible(visible: Boolean) {
        _phoneUiVisible.value = visible
    }

    fun setActiveRoute(route: RouteData?) {
        _activeRoute.value = route
        if (route == null) {
            _guidance.value = null
            _remainingDistanceM.value = null
            _remainingDurationSec.value = null
        } else {
            _remainingDistanceM.value = route.distanceKm * 1000.0
            _remainingDurationSec.value = route.durationMin * 60L
        }
    }

    fun updateGuidance(
        guidance: ManeuverGuidance?,
        remainingDistanceM: Double?,
        remainingDurationSec: Long?,
    ) {
        _guidance.value = guidance
        _remainingDistanceM.value = remainingDistanceM
        _remainingDurationSec.value = remainingDurationSec
    }
}
