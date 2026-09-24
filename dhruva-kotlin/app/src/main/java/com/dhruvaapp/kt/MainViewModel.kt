package com.dhruvaapp.kt

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class MapViewMode { DEFAULT, SATELLITE, TERRAIN }

data class UiState(
    val isDarkMode: Boolean = true,
    val mapViewMode: MapViewMode = MapViewMode.DEFAULT,
    val showTraffic: Boolean = false,
    val isOnline: Boolean = true, // wired to real connectivity once NetworkStatus lands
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
class MainViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    fun toggleDarkMode() {
        _uiState.update { it.copy(isDarkMode = !it.isDarkMode) }
    }

    fun setMapViewMode(mode: MapViewMode) {
        _uiState.update { it.copy(mapViewMode = mode) }
    }

    fun toggleTraffic() {
        _uiState.update { it.copy(showTraffic = !it.showTraffic) }
    }

    fun setLanguageCode(code: String) {
        _uiState.update { it.copy(languageCode = code) }
    }
}
