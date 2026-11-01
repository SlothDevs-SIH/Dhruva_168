package com.dhruvaapp.kt

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dhruvaapp.kt.data.PrefsRepository
import com.dhruvaapp.kt.data.observeIsOnline
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class MapViewMode { DEFAULT, SATELLITE, TERRAIN }

data class UiState(
    val isDarkMode: Boolean = true,
    val mapViewMode: MapViewMode = MapViewMode.DEFAULT,
    val showTraffic: Boolean = false,
    val isOnline: Boolean = true,
    val languageCode: String = "en",
)

/**
 * Kotlin port of the UI-state slice of App.tsx's top-level useState calls
 * (dark/light mode, map view mode, traffic toggle) that Sidebar.tsx reads
 * and mutates — moved into a real ViewModel instead of one 1677-line
 * component's local state, per the migration plan's note that App.tsx's
 * monolithic structure is itself a problem to fix, not something to
 * faithfully replicate.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = PrefsRepository(application)
    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    // Declared before init: the collectors started there write these.
    private var preferredMapMode = MapViewMode.DEFAULT
    private var preferredTraffic = false

    init {
        // Load persisted theme/language on startup — see PrefsRepository's
        // doc comment for why this exists (the RN app has no persistence
        // at all; this is a deliberate improvement, not a port).
        viewModelScope.launch {
            val dark = prefs.isDarkMode
            val lang = prefs.languageCode
            kotlinx.coroutines.flow.combine(dark, lang) { d, l -> d to l }.collect { (d, l) ->
                _uiState.update { it.copy(isDarkMode = d, languageCode = l) }
            }
        }
        // Port of useNetworkStatus.ts — gates satellite/terrain imagery
        // and live traffic, same as the RN app. Snap back to the default
        // map mode and hide traffic the instant connectivity drops so
        // there's never a dead/blank online-only layer left on screen —
        // same behavior App.tsx's own effect implements.
        // The user's chosen imagery/traffic is persisted separately from what
        // is shown: offline always shows the plain vector map, and coming
        // back online restores the choice instead of losing it.
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(prefs.mapMode, prefs.showTraffic) { m, t -> m to t }.collect { (m, t) ->
                preferredMapMode = MapViewMode.values().firstOrNull { it.name == m } ?: MapViewMode.DEFAULT
                preferredTraffic = t
                applyImageryForConnectivity()
            }
        }
        viewModelScope.launch {
            observeIsOnline(application).collect { online ->
                _uiState.update { it.copy(isOnline = online) }
                applyImageryForConnectivity()
            }
        }
    }


    private fun applyImageryForConnectivity() {
        _uiState.update {
            if (it.isOnline) {
                it.copy(mapViewMode = preferredMapMode, showTraffic = preferredTraffic)
            } else {
                it.copy(mapViewMode = MapViewMode.DEFAULT, showTraffic = false)
            }
        }
    }

    fun toggleDarkMode() {
        val newValue = !_uiState.value.isDarkMode
        _uiState.update { it.copy(isDarkMode = newValue) }
        viewModelScope.launch { prefs.setDarkMode(newValue) }
    }

    fun setMapViewMode(mode: MapViewMode) {
        preferredMapMode = mode
        applyImageryForConnectivity()
        viewModelScope.launch { prefs.setMapMode(mode.name) }
    }

    fun toggleTraffic() = setShowTraffic(!preferredTraffic)

    fun setShowTraffic(show: Boolean) {
        preferredTraffic = show
        applyImageryForConnectivity()
        viewModelScope.launch { prefs.setShowTraffic(show) }
    }

    fun setLanguageCode(code: String) {
        _uiState.update { it.copy(languageCode = code) }
        viewModelScope.launch { prefs.setLanguageCode(code) }
    }
}
