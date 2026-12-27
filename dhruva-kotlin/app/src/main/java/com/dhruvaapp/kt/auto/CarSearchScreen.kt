package com.dhruvaapp.kt.auto

import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.dhruvaapp.kt.navigation.Destination
import com.dhruvaapp.kt.navigation.TravelMode
import com.dhruvaapp.kt.navigation.fetchRoute
import com.dhruvaapp.kt.navigation.searchDestinations
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "CarSearchScreen"

/**
 * Android Auto destination search screen reusing Dhruva's existing
 * [searchDestinations] and [fetchRoute] helpers. Picking a result starts the
 * route in [CarNavigationHub] so both the car screen and phone update together.
 */
class CarSearchScreen(carContext: CarContext) : Screen(carContext), SearchTemplate.SearchCallback {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var searchJob: Job? = null
    private var routeJob: Job? = null
    private var results: List<Destination> = emptyList()
    private var isLoading = false
    private var statusMessage: String = "Type a destination (requires internet)"

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                searchJob?.cancel()
                routeJob?.cancel()
                scope.cancel()
            }
        })
    }

    override fun onSearchTextChanged(searchText: String) {
        searchJob?.cancel()
        val query = searchText.trim()
        if (query.length < 2) {
            results = emptyList()
            isLoading = false
            statusMessage = "Type a destination (requires internet)"
            invalidate()
            return
        }
        searchJob = scope.launch {
            delay(300)
            runSearch(query)
        }
    }

    override fun onSearchSubmitted(searchText: String) {
        searchJob?.cancel()
        val query = searchText.trim()
        if (query.isEmpty()) return
        searchJob = scope.launch { runSearch(query) }
    }

    private suspend fun runSearch(query: String) {
        isLoading = true
        invalidate()
        val origin = CarNavigationHub.fusionState.value.fusedLatLon
        val found = runCatching {
            searchDestinations(query, origin?.lat, origin?.lon)
        }.onFailure {
            Log.w(TAG, "Car search failed", it)
        }.getOrDefault(emptyList())
        results = found.take(6)
        isLoading = false
        statusMessage = if (results.isEmpty()) "No results (check internet connection)" else ""
        invalidate()
    }

    private fun selectDestination(dest: Destination) {
        val origin = CarNavigationHub.fusionState.value.fusedLatLon
        if (origin == null) {
            CarToast.makeText(carContext, "Waiting for GPS location first", CarToast.LENGTH_SHORT).show()
            return
        }
        routeJob?.cancel()
        isLoading = true
        invalidate()
        routeJob = scope.launch {
            val route = runCatching {
                fetchRoute(origin.lat, origin.lon, dest, TravelMode.CAR)
            }.onFailure {
                Log.w(TAG, "Car route fetch failed", it)
            }.getOrNull()
            isLoading = false
            if (route != null) {
                CarNavigationHub.setActiveRoute(route)
                screenManager.pop()
            } else {
                CarToast.makeText(carContext, "Could not calculate route", CarToast.LENGTH_SHORT).show()
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val listBuilder = ItemList.Builder()
        if (results.isEmpty()) {
            listBuilder.setNoItemsMessage(statusMessage.ifEmpty { "No results" })
        } else {
            for (dest in results) {
                val row = Row.Builder()
                    .setTitle(dest.name)
                    .apply {
                        if (dest.address.isNotBlank()) addText(dest.address)
                    }
                    .setOnClickListener { selectDestination(dest) }
                    .build()
                listBuilder.addItem(row)
            }
        }

        return SearchTemplate.Builder(this)
            .setHeaderAction(Action.BACK)
            .setSearchHint("Search destination")
            .setLoading(isLoading)
            .setItemList(listBuilder.build())
            .setShowKeyboardByDefault(true)
            .build()
    }
}
