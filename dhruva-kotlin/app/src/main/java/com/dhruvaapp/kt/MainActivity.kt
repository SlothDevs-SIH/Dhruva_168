package com.dhruvaapp.kt

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.core.os.LocaleListCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.dhruvaapp.kt.config.TOMTOM_API_KEY
import com.dhruvaapp.kt.data.OfflineMapPackRepository
import com.dhruvaapp.kt.data.OfflinePackUiState
import com.dhruvaapp.kt.databinding.ActivityMainBinding
import com.dhruvaapp.kt.navigation.Destination
import com.dhruvaapp.kt.navigation.LatLon
import com.dhruvaapp.kt.navigation.RouteData
import com.dhruvaapp.kt.navigation.fetchRoute
import com.dhruvaapp.kt.navigation.searchDestinations
import com.dhruvaapp.kt.tracking.DhruvaFusionState
import com.dhruvaapp.kt.tracking.TrackingService
import com.dhruvaapp.kt.ui.SearchResultsAdapter
import com.google.android.material.bottomsheet.BottomSheetBehavior
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

private const val MAP_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty" // same style as the RN app
private const val POSITION_SOURCE_ID = "dhruva-position-source"
private const val POSITION_LAYER_ID = "dhruva-position-layer"
private const val ROUTE_SOURCE_ID = "dhruva-route-source"
private const val ROUTE_LAYER_ID = "dhruva-route-layer"
<<<<<<< Updated upstream
private const val SEARCH_DEBOUNCE_MS = 300L
=======
private const val CONFIDENCE_SOURCE_ID = "dhruva-confidence-source"
private const val CONFIDENCE_LAYER_ID = "dhruva-confidence-layer"
private const val SEARCH_DEBOUNCE_MS = 180L
private const val POSITION_DOT_RADIUS = 8f
private const val DEFAULT_ZOOM = 17.0
>>>>>>> Stashed changes

// Free, no-API-key raster tile sources — same Esri public endpoints the
// RN app used (App.tsx), online-only (gated behind isOnline).
private const val SATELLITE_TILE_URL =
    "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"
private const val TERRAIN_TILE_URL =
    "https://server.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer/tile/{z}/{y}/{x}"
private const val SATELLITE_SOURCE_ID = "dhruva-satellite-source"
private const val SATELLITE_LAYER_ID = "dhruva-satellite-layer"
private const val TERRAIN_SOURCE_ID = "dhruva-terrain-source"
private const val TERRAIN_LAYER_ID = "dhruva-terrain-layer"
private const val TRAFFIC_SOURCE_ID = "dhruva-traffic-source"
private const val TRAFFIC_LAYER_ID = "dhruva-traffic-layer"

/**
 * Day 2-3: MapLibre map (plain View, not Compose — per the migration
 * plan) with a live position marker driven by TrackingService's
 * StateFlow, plus a debug text overlay of the raw fused state. Search
 * bar / sidebar / bottom sheet land later (Track B, Day 3-4) — this is
 * the vertical slice that proves live tracking end-to-end first.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private var trackingService: TrackingService? = null
    private var bound = false
    private var maplibreMap: MapLibreMap? = null
    private var styleReady = false
    private var hasCenteredCamera = false
    private val searchAdapter = SearchResultsAdapter(onSelect = { onDestinationSelected(it) })
    private val searchDebounceHandler = Handler(Looper.getMainLooper())
    private var searchDebounceRunnable: Runnable? = null
    private var activeRoute: RouteData? = null
    private lateinit var routeSheetBehavior: BottomSheetBehavior<*>
    private val offlinePackRepository by lazy { OfflineMapPackRepository(applicationContext, MAP_STYLE_URL) }
<<<<<<< Updated upstream
=======
    private val voiceGuidance by lazy { VoiceGuidance(applicationContext) }

    // Display-only road-snapping state (port of App.tsx's nearbyRoadLines/
    // lastRouteSegmentRef/wasSnappedRef/wasSnappedToRoadRef) — never
    // mutates the actual fusion filter, only what's rendered.
    private var nearbyRoadLines: List<List<Pair<Double, Double>>> = emptyList()
    private var lastRouteSegmentHint: Int? = null
    private var wasSnappedToRoute = false
    private val hmmMapMatcher = HmmMapMatcher()
    private val roadQueryHandler = Handler(Looper.getMainLooper())
    private var roadQueryRunnable: Runnable? = null

    // Camera-follow state — port of App.tsx's isFollowingUser: disabled by
    // any manual map touch, re-enabled by the recenter button.
    private var isFollowingUser = true
    private var showDiagnostics = false

    // Route preview (destination picked, travel mode being chosen, not yet
    // navigating) — Google Maps' directions screen.
    private var previewDestination: Destination? = null
    private var selectedMode = TravelMode.CAR
    private val previewRoutes = mutableMapOf<TravelMode, RouteData>()
    private var previewJob: Job? = null
    private val previewBackCallback = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = exitRoutePreview()
    }
    private val navigationBackCallback = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            stopActiveNavigation()
            setSearchTextSilently("")
        }
    }

    // Full-screen search panel state (Google Maps' focused search).
    private var inSearchMode = false
    private val recentSearches by lazy { com.dhruvaapp.kt.data.RecentSearches(applicationContext) }
    private val searchBackCallback = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            exitSearchMode()
            setSearchTextSilently(activeRoute?.destination?.name ?: "")
        }
    }

    // Display-only heading smoothing for the course-up camera bearing and
    // the position-arrow rotation — separate from (and never feeding back
    // into) fusion/OrientationFilter's own smoothing. That filter's output
    // is still reasonably noisy tick-to-tick (fine for the numeric compass
    // readout), but here it drives an *instant, non-animated* map bearing
    // and icon-rotate update every ~100ms with zero interpolation, so any
    // residual noise shows up as visible on-screen shake. A deadband plus a
    // slower circular low-pass here fixes that without touching the shared,
    // tested fusion filter other consumers (diagnostics panel) depend on.
    private var displayHeadingDeg: Double? = null

    private fun smoothedDisplayHeading(rawHeadingDeg: Double?): Double? {
        val raw = rawHeadingDeg ?: return displayHeadingDeg
        val current = displayHeadingDeg
        if (current == null) {
            displayHeadingDeg = raw
            return raw
        }
        val diffRad = Math.atan2(
            Math.sin((raw - current) * (Math.PI / 180.0)),
            Math.cos((raw - current) * (Math.PI / 180.0)),
        )
        val diffDeg = diffRad * (180.0 / Math.PI)
        if (Math.abs(diffDeg) < 1.5) {
            return current // deadband — ignore sub-1.5-degree sensor noise
        }
        val smoothed = (current + 0.2 * diffDeg + 360.0) % 360.0
        displayHeadingDeg = smoothed
        return smoothed
    }
>>>>>>> Stashed changes

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as TrackingService.LocalBinder
            trackingService = binder.getService()
            bound = true
            observeState()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            trackingService = null
            bound = false
        }
    }

    private val requestPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val fineOrCoarseGranted = results[android.Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[android.Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fineOrCoarseGranted) {
            startAndBindTrackingService()
        } else {
            binding.statusText.text = "location permission denied"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyStatusBarInsets()

        binding.mapView.onCreate(savedInstanceState)
        binding.mapView.getMapAsync { map ->
            maplibreMap = map
            map.setStyle(Style.Builder().fromUri(MAP_STYLE_URL)) { style ->
                setUpPositionLayer(style)
                styleReady = true
            }
        }

        setUpDrawer()
        setUpSearch()
        setUpRouteSheet()
        setUpOfflinePackButton()
        requestLocationPermissionsAndStart()
<<<<<<< Updated upstream
=======
        playSplashAnimation()
    }

    /** Port of SplashScreen.tsx: logo fades/scales in (800ms), holds
     * (2000ms), then fades out (500ms) into the map underneath. Runs
     * concurrently with map/tracking setup above rather than gating it —
     * the RN version blocked on onFinish() before mounting the rest of the
     * app, but here the overlay already draws on top of everything
     * (last child in activity_main.xml), so there's nothing to gain by
     * delaying setup, and real device startup (permission dialogs, GPS
     * fix acquisition) comfortably outlasts the animation anyway. */
    private fun playSplashAnimation() {
        val overlay = binding.splashOverlay
        val logo = binding.splashLogo
        overlay.visibility = android.view.View.VISIBLE
        overlay.alpha = 1f
        logo.alpha = 0f
        logo.scaleX = 0.85f
        logo.scaleY = 0.85f
        logo.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(700)
            .withEndAction {
                Handler(Looper.getMainLooper()).postDelayed({
                    overlay.animate()
                        .alpha(0f)
                        .setDuration(500)
                        .withEndAction {
                            overlay.visibility = android.view.View.GONE
                            // Reveal offline map pack button only once the splash loading screen has fully completed
                            if (activeRoute == null && previewDestination == null && !inSearchMode) {
                                binding.offlinePackButtonCard.visibility = android.view.View.VISIBLE
                            }
                        }
                        .start()
                }, 1800)
            }
            .start()
    }

    /** Port of App.tsx's onTouchStart -> setIsFollowingUser(false): any
     * manual map gesture disengages camera-follow until the user taps
     * recenter again. */
    private fun setUpCameraFollowTracking(map: MapLibreMap) {
        map.addOnCameraMoveStartedListener { reason ->
            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                isFollowingUser = false
                updateRecenterButtonAppearance()
            }
        }
    }

    private fun setUpRecenterButton() {
        binding.recenterButton.setOnClickListener {
            isFollowingUser = true
            updateRecenterButtonAppearance()
            val latLon = trackingService?.state?.value?.fusedLatLon ?: return@setOnClickListener
            maplibreMap?.let { map ->
                map.cameraPosition = CameraPosition.Builder()
                    .target(LatLng(latLon.lat, latLon.lon))
                    .zoom(DEFAULT_ZOOM)
                    .tilt(map.cameraPosition.tilt)
                    .build()
            }
        }
        updateRecenterButtonAppearance()
    }

    /** Recenter button styling depends on both isFollowingUser (this file's
     * own state) and isDarkMode (MainViewModel's) — route both changes
     * through the same applyThemeColors() so the two never fight over the
     * view's background/tint. */
    private fun updateRecenterButtonAppearance() {
        applyThemeColors(viewModel.uiState.value.isDarkMode, viewModel.uiState.value.isOnline)
    }

    /** Language quick-toggle + diagnostics toggle in the driver card — port
     * of DriverTopCard's onOpenLanguage/onToggleDiagnostics actions. */
    private fun setUpDriverCardActions() {
        binding.languageQuickButton.setOnClickListener { showLanguagePicker() }
        val toggle = {
            showDiagnostics = !showDiagnostics
            binding.diagnosticsPanel.visibility = if (showDiagnostics) android.view.View.VISIBLE else android.view.View.GONE
            binding.diagnosticsToggleButton.text = "⚙ ${getString(if (showDiagnostics) R.string.hide else R.string.info)}"
            binding.diagnosticsToggleButton.setBackgroundResource(
                if (showDiagnostics) R.drawable.bg_diag_toggle_active else R.drawable.bg_diag_toggle,
            )
        }
        binding.diagnosticsToggleButton.setOnClickListener { toggle() }
        binding.headingText.setOnClickListener { toggle() }
        // Set the real initial label -- the layout XML's tools:text is a
        // design-time-only placeholder (Android doesn't resolve @string/
        // refs embedded inline within other literal text; the actual
        // string was showing as literal "@string/info" on-device until
        // this was set programmatically).
        binding.diagnosticsToggleButton.text = "⚙ ${getString(R.string.info)}"
        binding.shareLocationButton.setOnClickListener { shareCurrentLocation() }
    }

    /** Honest, buildable substitute for finalppt.pptx's "live location
     * visibility for family/emergency contacts" USP: a one-tap manual
     * share of the current fused position via Android's native share
     * sheet (SMS/WhatsApp/email/etc.), not continuous live tracking —
     * that would need a backend that has never existed in either the RN
     * or Kotlin app (see DHRUVA_MASTER_KOTLIN.md's backend audit). This
     * is a real, working feature standing in for one that can't honestly
     * be built by tonight. */
    private fun shareCurrentLocation() {
        val latLon = trackingService?.state?.value?.fusedLatLon
        if (latLon == null) {
            android.widget.Toast.makeText(this, R.string.share_location_unavailable, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val timestamp = java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.getDefault()).format(java.util.Date())
        val shareText = getString(R.string.share_location_text, timestamp, latLon.lat, latLon.lon)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share_location_title)))
    }

    /** Port of App.tsx's periodic queryRenderedFeatures({ layers: ROAD_LAYER_IDS })
     * effect (every 3s): pulls real on-screen road geometry so the marker
     * can be display-snapped to it even with no active route (see
     * computeDisplayLatLon). Works offline too since it reads the
     * already-rendered vector tiles, not a live request. */
    private fun startRoadQueryLoop(map: MapLibreMap) {
        val runnable = object : Runnable {
            override fun run() {
                val style = map.style
                if (style != null) {
                    val viewport = RectF(0f, 0f, binding.mapView.width.toFloat(), binding.mapView.height.toFloat())
                    val features = runCatching { map.queryRenderedFeatures(viewport, *ROAD_LAYER_IDS) }.getOrDefault(emptyList())
                    nearbyRoadLines = features.mapNotNull { feature ->
                        when (val geometry = feature.geometry()) {
                            is LineString -> listOf(geometry.coordinates().map { it.longitude() to it.latitude() })
                            is MultiLineString -> geometry.lineStrings().map { line -> line.coordinates().map { it.longitude() to it.latitude() } }
                            else -> null
                        }
                    }.flatten()
                }
                roadQueryHandler.postDelayed(this, ROAD_QUERY_INTERVAL_MS)
            }
        }
        roadQueryRunnable = runnable
        roadQueryHandler.post(runnable)
    }

    /** Port of App.tsx's displayLatLon computation, upgraded from
     * nearest-point-on-segment snapping to real HMM map matching for the
     * no-active-route case (DHRUVA_MASTER_KOTLIN.md §10 item 10 / §7.4 — "Current
     * implementation: nearest-point-on-segment... Full design: HMM over
     * OSM road graph... finds the most likely *sequence* of road segments,
     * not the most likely individual snap"). Nearest-point snapping had no
     * memory between ticks, so ordinary GPS jitter could flip the marker
     * between unrelated nearby roads (parallel service road, flyover over
     * a surface street); the HMM matcher's Viterbi recursion instead finds
     * the most likely current road given the *sequence* of recent fixes,
     * penalizing implausible candidate-to-candidate jumps — see
     * HmmMapMatcher.kt for the full algorithm and its scoping notes.
     *
     * The active-route case still uses snapToRoute()'s windowed-hint
     * search (hysteresis 35/60m) rather than the general-purpose HMM
     * matcher — it already has strong temporal continuity from the hint
     * index, and is anchored to a single known polyline (the chosen
     * route) rather than an ambiguous set of nearby roads, so the
     * ambiguity problem HMM matching solves doesn't really apply there.
     *
     * Falls back to the raw fused position if nothing is within range —
     * this only affects what's *rendered*, the confidence circle still
     * uses the raw fusedLatLon so uncertainty stays honest. */
    private fun computeDisplayLatLon(fusedLatLon: LatLon): LatLon {
        val route = activeRoute
        if (route != null) {
            val threshold = if (wasSnappedToRoute) 60.0 else 35.0
            val snapped = snapToRoute(fusedLatLon, route.coordinates, threshold, lastRouteSegmentHint)
            return if (snapped != null) {
                lastRouteSegmentHint = snapped.segmentIndex
                wasSnappedToRoute = true
                LatLon(snapped.lat, snapped.lon)
            } else {
                wasSnappedToRoute = false
                fusedLatLon
            }
        }
        return hmmMapMatcher.match(fusedLatLon, nearbyRoadLines) ?: fusedLatLon
    }

    /** Port of App.tsx's manual-location bootstrap: when GPS never gets a
     * fix (TrackingService's 15s gpsNeverFixedTimeout) and no fused
     * position exists yet, tapping the map sets a manual origin so the
     * app isn't stuck on "waiting for GPS" forever with no way forward. */
    private fun setUpManualOriginBootstrap(map: MapLibreMap) {
        map.addOnMapClickListener { point ->
            val state = trackingService?.state?.value
            if (state?.gpsNeverFixedTimeout == true && state.fusedLatLon == null) {
                trackingService?.setManualOrigin(point.latitude, point.longitude)
                true
            } else {
                false
            }
        }
>>>>>>> Stashed changes
    }

    /** Port of App.tsx's OfflinePackButton — downloads map tiles for the
     * area around the current fused position via
     * OfflineMapPackRepository, hidden while a route is active (same as
     * the RN source). */
    private fun setUpOfflinePackButton() {
        binding.offlinePackButton.setOnClickListener {
            val center = trackingService?.state?.value?.fusedLatLon
            android.util.Log.i("OfflinePackButton", "clicked, center=$center")
            if (center != null) {
                offlinePackRepository.download(center)
            }
        }
        lifecycleScope.launch {
            offlinePackRepository.state.collect { packState ->
                binding.offlinePackButton.text = when (packState) {
                    is OfflinePackUiState.Idle -> getString(R.string.download_offline_map)
                    is OfflinePackUiState.Downloading -> getString(
                        R.string.downloading,
                    ) + " ${packState.percentage.toInt()}% (${packState.tileCount} ${getString(R.string.tiles)})"
                    is OfflinePackUiState.Complete -> getString(
                        R.string.offline_ready,
                    ) + " (${packState.tileCount} ${getString(R.string.tiles)}) — ${getString(R.string.tap_to_redownload)}"
                    is OfflinePackUiState.Error -> "${getString(R.string.download_failed)} — ${getString(R.string.tap_to_retry)}"
                }
            }
        }
    }

    /** Port of SearchBar.tsx: debounced destination search wired to
     * routing.kt's searchDestinations, results shown in a dropdown. */
    private fun setUpSearch() {
        binding.searchResultsList.layoutManager = LinearLayoutManager(this)
        binding.searchResultsList.adapter = searchAdapter
<<<<<<< Updated upstream
=======
        binding.voiceSearchButton.setOnClickListener {
            if (!viewModel.uiState.value.isOnline) {
                android.widget.Toast.makeText(this, R.string.search_offline_toast, android.widget.Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!inSearchMode) enterSearchMode()
            startVoiceSearch()
        }
        onBackPressedDispatcher.addCallback(this, searchBackCallback)

        binding.searchInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus && !inSearchMode) {
                if (!viewModel.uiState.value.isOnline) {
                    binding.searchInput.clearFocus()
                    hideKeyboard()
                    android.widget.Toast.makeText(this, R.string.search_offline_toast, android.widget.Toast.LENGTH_SHORT).show()
                    return@setOnFocusChangeListener
                }
                enterSearchMode()
            }
        }
        binding.searchInput.setOnClickListener {
            if (!inSearchMode) {
                if (!viewModel.uiState.value.isOnline) {
                    binding.searchInput.clearFocus()
                    hideKeyboard()
                    android.widget.Toast.makeText(this, R.string.search_offline_toast, android.widget.Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                enterSearchMode()
            }
        }
>>>>>>> Stashed changes

        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchDebounceRunnable?.let { searchDebounceHandler.removeCallbacks(it) }
                val query = s?.toString() ?: ""
                val runnable = Runnable { runSearch(query) }
                searchDebounceRunnable = runnable
                searchDebounceHandler.postDelayed(runnable, SEARCH_DEBOUNCE_MS)
            }

            override fun afterTextChanged(s: Editable?) {}
        })

        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch(binding.searchInput.text.toString())
                true
            } else {
                false
            }
        }
    }

    private fun runSearch(query: String) {
<<<<<<< Updated upstream
=======
        if (!inSearchMode) return
        if (!viewModel.uiState.value.isOnline) {
            binding.searchSectionLabel.visibility = android.view.View.VISIBLE
            binding.searchSectionLabel.setText(R.string.search_offline_title)
            searchAdapter.submitList(emptyList())
            return
        }
>>>>>>> Stashed changes
        val current = trackingService?.state?.value?.fusedLatLon
        lifecycleScope.launch {
            val results = searchDestinations(query, current?.lat, current?.lon)
            searchAdapter.submitList(results)
            binding.searchResultsCard.visibility = if (results.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        }
    }

<<<<<<< Updated upstream
=======
    /** Empty query: recent picks first (like Google Maps); with no history
     * yet, real nearby places instead of hard-coded suggestions. */
    private fun showRecentsOrNearby() {
        if (!inSearchMode) return
        if (!viewModel.uiState.value.isOnline) {
            binding.searchSectionLabel.visibility = android.view.View.VISIBLE
            binding.searchSectionLabel.setText(R.string.search_offline_title)
            searchAdapter.submitList(emptyList())
            return
        }
        val current = trackingService?.state?.value?.fusedLatLon
        val recents = recentSearches.load()
        binding.searchSectionLabel.visibility = android.view.View.VISIBLE
        if (recents.isNotEmpty()) {
            binding.searchSectionLabel.setText(R.string.recent)
            searchAdapter.submitList(recents, R.drawable.ic_history, current)
            return
        }
        binding.searchSectionLabel.setText(R.string.nearby)
        binding.searchSectionLabel.visibility = android.view.View.GONE // until something loads
        searchAdapter.submitList(emptyList())
        if (current == null) return
        lifecycleScope.launch {
            val nearby = searchDestinations("", current.lat, current.lon)
            if (!inSearchMode || currentSearchText().isNotBlank()) return@launch
            binding.searchSectionLabel.visibility = if (nearby.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
            searchAdapter.submitList(nearby, R.drawable.ic_place, current)
        }
    }

    private fun enterSearchMode() {
        if (!viewModel.uiState.value.isOnline) {
            android.widget.Toast.makeText(this, R.string.search_offline_toast, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        inSearchMode = true
        searchBackCallback.isEnabled = true
        binding.searchPanel.visibility = android.view.View.VISIBLE
        binding.driverCard.visibility = android.view.View.GONE
        binding.diagnosticsPanel.visibility = android.view.View.GONE
        binding.mapFabColumn.visibility = android.view.View.GONE
        binding.offlinePackButtonCard.visibility = android.view.View.GONE
        binding.routeSheet.visibility = android.view.View.GONE
        binding.menuButton.setImageResource(R.drawable.ic_arrow_back)
        binding.menuButton.contentDescription = getString(R.string.back)
        if (!binding.searchInput.hasFocus()) binding.searchInput.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.showSoftInput(binding.searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        val text = currentSearchText()
        // While navigating, the bar shows the destination name — start from
        // a clean slate rather than re-searching it.
        if (activeRoute != null && text == activeRoute?.destination?.name) setSearchTextSilently("")
        if (currentSearchText().isBlank()) showRecentsOrNearby() else runSearch(currentSearchText())
    }

    private fun exitSearchMode() {
        inSearchMode = false
        searchBackCallback.isEnabled = false
        searchDebounceRunnable?.let { searchDebounceHandler.removeCallbacks(it) }
        hideKeyboard()
        binding.searchPanel.visibility = android.view.View.GONE
        binding.driverCard.visibility = android.view.View.VISIBLE
        binding.diagnosticsPanel.visibility = if (showDiagnostics) android.view.View.VISIBLE else android.view.View.GONE
        binding.mapFabColumn.visibility = android.view.View.VISIBLE
        if (activeRoute != null) {
            binding.routeSheet.visibility = android.view.View.VISIBLE
        } else if (binding.splashOverlay.visibility != android.view.View.VISIBLE) {
            binding.offlinePackButtonCard.visibility = android.view.View.VISIBLE
        }
        binding.menuButton.setImageResource(R.drawable.ic_menu)
        binding.menuButton.contentDescription = getString(R.string.menu)
    }

    /** setText() fires the search TextWatcher like a manual edit would,
     * scheduling a debounced search that re-opens the results card, so the
     * pending search is cancelled *after* setting the text. */
    private fun setSearchTextSilently(text: String) {
        binding.searchInput.setText(text)
        searchDebounceRunnable?.let { searchDebounceHandler.removeCallbacks(it) }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(binding.searchInput.windowToken, 0)
        binding.searchInput.clearFocus()
    }

>>>>>>> Stashed changes
    private fun onDestinationSelected(destination: Destination) {
        binding.searchResultsCard.visibility = android.view.View.GONE
        binding.searchInput.setText(destination.name)
        val origin = trackingService?.state?.value?.fusedLatLon ?: return
        lifecycleScope.launch {
            val route = fetchRoute(origin.lat, origin.lon, destination)
            activeRoute = route
            trackingService?.activeRoutePolyline = route.coordinates
            drawRoute(route)
            showRouteSheet(route)
        }
    }

<<<<<<< Updated upstream
=======
    /** Destination picked: show Google-Maps-style directions (mode chips,
     * ETA per mode, route line, Start) instead of starting navigation. */
    private fun enterRoutePreview(destination: Destination) {
        val origin = trackingService?.state?.value?.fusedLatLon
        if (origin == null) {
            android.widget.Toast.makeText(this, R.string.aligning, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (activeRoute != null) stopActiveNavigation()

        previewDestination = destination
        previewRoutes.clear()
        binding.directionsDestinationField.text = destination.name
        binding.topBarContainer.visibility = android.view.View.GONE
        binding.offlinePackButtonCard.visibility = android.view.View.GONE
        binding.directionsPanel.visibility = android.view.View.VISIBLE
        binding.routePreviewSheet.visibility = android.view.View.VISIBLE
        binding.mapFabColumn.visibility = android.view.View.GONE
        previewBackCallback.isEnabled = true
        isFollowingUser = false
        updateRecenterButtonAppearance()
        clearRouteLine()
        drawDestinationPin(destination)
        updateModeChipLabels()
        renderPreviewSheet()

        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            val pending = TravelMode.values().map { mode ->
                async { mode to fetchRoute(origin.lat, origin.lon, destination, mode) }
            }
            for (deferred in pending) {
                val (mode, route) = deferred.await()
                previewRoutes[mode] = route
                updateModeChipLabels()
                if (mode == selectedMode) showPreviewRoute(route)
            }
        }
    }

    private fun showPreviewRoute(route: RouteData) {
        drawRoute(route)
        renderPreviewSheet()
        // Panels may not be measured yet on the first route — wait a frame.
        binding.routePreviewSheet.post { fitCameraToRoute(route) }
    }

    private fun fitCameraToRoute(route: RouteData) {
        val map = maplibreMap ?: return
        val points = route.coordinates.map { (lon, lat) -> LatLng(lat, lon) }.distinct()
        if (points.size < 2) return
        val bounds = LatLngBounds.Builder().includes(points).build()
        val side = (32 * resources.displayMetrics.density).toInt()
        val top = binding.directionsPanel.height + side
        val bottom = binding.routePreviewSheet.height + side
        map.easeCamera(CameraUpdateFactory.newLatLngBounds(bounds, 0.0, 0.0, side, top, side, bottom), 600)
    }

    private fun formatDuration(minutes: Int): String =
        if (minutes < 60) getString(R.string.duration_min, minutes)
        else getString(R.string.duration_hr_min, minutes / 60, minutes % 60)

    private fun updateModeChipLabels() {
        val chips = mapOf(
            TravelMode.CAR to binding.modeCarChip,
            TravelMode.TWO_WHEELER to binding.modeTwoWheelerChip,
            TravelMode.WALK to binding.modeWalkChip,
        )
        chips.forEach { (mode, chip) ->
            chip.text = previewRoutes[mode]?.let { formatDuration(it.durationMin) } ?: "…"
        }
    }

    private fun renderPreviewSheet() {
        val route = previewRoutes[selectedMode]
        if (route == null) {
            binding.previewDuration.text = getString(R.string.route_loading)
            binding.previewDistance.text = ""
            binding.previewSubtitle.text = ""
            binding.startNavigationButton.isEnabled = false
            return
        }
        binding.previewDuration.text = formatDuration(route.durationMin)
        binding.previewDistance.text = getString(R.string.distance_km, route.distanceKm)
        binding.previewSubtitle.text = getString(
            if (route.isFallback) R.string.route_offline_estimate else R.string.route_best,
        )
        binding.startNavigationButton.isEnabled = true
    }

    private fun hideRoutePreviewUi() {
        previewJob?.cancel()
        previewJob = null
        previewDestination = null
        previewBackCallback.isEnabled = false
        binding.directionsPanel.visibility = android.view.View.GONE
        binding.routePreviewSheet.visibility = android.view.View.GONE
        binding.topBarContainer.visibility = android.view.View.VISIBLE
        binding.mapFabColumn.visibility = android.view.View.VISIBLE
    }

    private fun exitRoutePreview() {
        hideRoutePreviewUi()
        previewRoutes.clear()
        clearRouteLine()
        clearDestinationPin()
        setSearchTextSilently("")
        if (binding.splashOverlay.visibility != android.view.View.VISIBLE) {
            binding.offlinePackButtonCard.visibility = android.view.View.VISIBLE
        }
        recenterOnUser()
    }

    private fun startNavigation() {
        val route = previewRoutes[selectedMode] ?: return
        hideRoutePreviewUi()
        previewRoutes.clear()
        activeRoute = route
        // Reset route-snap continuity — port of App.tsx's effect that
        // clears lastRouteSegmentRef/wasSnappedRef whenever activeRoute
        // changes, so a stale hint from a previous route never leaks
        // into the next one.
        lastRouteSegmentHint = null
        wasSnappedToRoute = false
        hmmMapMatcher.reset() // switching to route-snapping; free-roam trellis is now stale
        trackingService?.activeRoutePolyline = route.coordinates
        voiceGuidance.startRoute(route.steps, route.destination.name)
        drawRoute(route)
        drawDestinationPin(route.destination)
        showRouteSheet(route)
        navigationBackCallback.isEnabled = true
        binding.menuButton.setImageResource(R.drawable.ic_close)
        binding.menuButton.contentDescription = getString(R.string.exit_navigation)
        binding.floatingSearchBar.visibility = android.view.View.GONE
        binding.navManeuverBanner.visibility = android.view.View.VISIBLE
        recenterOnUser()
    }

    private fun recenterOnUser() {
        isFollowingUser = true
        updateRecenterButtonAppearance()
        val latLon = trackingService?.state?.value?.fusedLatLon ?: return
        maplibreMap?.cameraPosition = CameraPosition.Builder()
            .target(LatLng(latLon.lat, latLon.lon))
            .zoom(DEFAULT_ZOOM)
            .tilt(40.0)
            .build()
    }

    private fun clearRouteLine() {
        maplibreMap?.style?.getSourceAs<GeoJsonSource>(ROUTE_SOURCE_ID)
            ?.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(emptyList())))
    }

    private fun clearDestinationPin() {
        maplibreMap?.style?.getSourceAs<GeoJsonSource>(DESTINATION_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    }

>>>>>>> Stashed changes
    private fun drawRoute(route: RouteData) {
        val style = maplibreMap?.style ?: return
        val source = style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE_ID)
        val points = route.coordinates.map { (lon, lat) -> Point.fromLngLat(lon, lat) }
        source?.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(points)))
    }

    private fun showRouteSheet(route: RouteData) {
        binding.routeSheet.visibility = android.view.View.VISIBLE
        binding.routeDestinationName.text = route.destination.name
        binding.routeSummary.text = getString(R.string.route_summary_format, route.distanceKm, route.durationMin)
        routeSheetBehavior.state = BottomSheetBehavior.STATE_COLLAPSED
        binding.offlinePackButton.visibility = android.view.View.GONE
    }

    private fun setUpRouteSheet() {
        routeSheetBehavior = BottomSheetBehavior.from(binding.routeSheet)
        routeSheetBehavior.peekHeight = (180 * resources.displayMetrics.density).toInt()
        onBackPressedDispatcher.addCallback(this, navigationBackCallback)
        binding.exitRouteButton.setOnClickListener {
            activeRoute = null
            trackingService?.activeRoutePolyline = null
            binding.routeSheet.visibility = android.view.View.GONE
            binding.offlinePackButton.visibility = android.view.View.VISIBLE
            maplibreMap?.style?.getSourceAs<GeoJsonSource>(ROUTE_SOURCE_ID)
                ?.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(emptyList())))
        }
        binding.navBannerExitButton.setOnClickListener {
            stopActiveNavigation()
            setSearchTextSilently("")
        }
    }

<<<<<<< Updated upstream
=======
    private fun stopActiveNavigation() {
        activeRoute = null
        lastRouteSegmentHint = null
        wasSnappedToRoute = false
        navigationBackCallback.isEnabled = false
        binding.menuButton.setImageResource(R.drawable.ic_menu)
        binding.menuButton.contentDescription = getString(R.string.menu)
        hmmMapMatcher.reset() // returning to free-roam HMM matching with a clean trellis
        trackingService?.activeRoutePolyline = null
        voiceGuidance.stopRoute()
        binding.navManeuverBanner.visibility = android.view.View.GONE
        binding.floatingSearchBar.visibility = android.view.View.VISIBLE
        binding.routeSheet.visibility = android.view.View.GONE
        if (binding.splashOverlay.visibility != android.view.View.VISIBLE) {
            binding.offlinePackButtonCard.visibility = android.view.View.VISIBLE
        }
        clearRouteLine()
        clearDestinationPin()
    }

>>>>>>> Stashed changes
    /** Native DrawerLayout + Material toggle groups, replacing Sidebar.tsx
     * — same feature set (language, theme, map-view mode, traffic toggle)
     * with idiomatic Android widgets rather than hand-rolled RN styling.
     * Map-mode/traffic switches update MainViewModel's state now; wiring
     * them to actually swap map imagery (satellite/terrain raster
     * sources, TomTom traffic overlay) is deferred per the migration
     * plan's scope table — lower priority than live tracking. */
    private fun setUpDrawer() {
        val drawer = binding.navDrawerContent

        binding.menuButton.setOnClickListener {
<<<<<<< Updated upstream
            android.util.Log.i("MenuButton", "clicked")
=======
            if (activeRoute != null) {
                stopActiveNavigation()
                setSearchTextSilently("")
                return@setOnClickListener
            }
            // Doubles as the search panel's back arrow while searching.
            if (inSearchMode) {
                exitSearchMode()
                setSearchTextSilently(activeRoute?.destination?.name ?: "")
            } else {
                binding.drawerLayout.openDrawer(GravityCompat.START)
            }
        }
        
        binding.layersButton.setOnClickListener {
>>>>>>> Stashed changes
            binding.drawerLayout.openDrawer(GravityCompat.START)
        }

        drawer.themeToggleGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val wantsDark = checkedId == drawer.themeDarkButton.id
            if (wantsDark != viewModel.uiState.value.isDarkMode) {
                viewModel.toggleDarkMode()
            }
        }

        drawer.mapModeToggleGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val mode = when (checkedId) {
                drawer.mapModeSatelliteButton.id -> MapViewMode.SATELLITE
                drawer.mapModeTerrainButton.id -> MapViewMode.TERRAIN
                else -> MapViewMode.DEFAULT
            }
            viewModel.setMapViewMode(mode)
        }

        drawer.trafficSwitch.setOnCheckedChangeListener { _, _ -> viewModel.toggleTraffic() }

        drawer.languageRow.setOnClickListener { showLanguagePicker() }

        lifecycleScope.launch {
            var lastAppliedLanguage: String? = null
            viewModel.uiState.collect { state ->
                AppCompatDelegate.setDefaultNightMode(
                    if (state.isDarkMode) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO,
                )
                drawer.trafficStatus.text = getString(if (state.showTraffic) R.string.on else R.string.off)
                drawer.languageValue.text = state.languageCode.uppercase()
<<<<<<< Updated upstream
=======
                binding.languageQuickButton.text = "🌐 ${state.languageCode.uppercase()}"
                // Offline status pill — port of App.tsx's headerRow pill
                // (🌐 Online / 📡 Offline Mode, warn-tinted when offline).
                binding.offlineStatusIcon.text = if (state.isOnline) "🌐" else "📡"
                binding.offlineStatusText.text = getString(if (state.isOnline) R.string.online else R.string.offline_mode)
                // Icon-only while online keeps the search bar roomy; the
                // "Offline Mode" label only appears when it matters.
                binding.offlineStatusText.visibility = if (state.isOnline) android.view.View.GONE else android.view.View.VISIBLE
                binding.offlineStatusIcon.updateLayoutParams<android.view.ViewGroup.MarginLayoutParams> {
                    marginEnd = if (state.isOnline) 0 else (4 * resources.displayMetrics.density).toInt()
                }
                binding.offlineStatusText.setTextColor(
                    ContextCompat.getColor(this@MainActivity, if (state.isOnline) R.color.brand_cyan else R.color.status_warning),
                )
                // Inside the search-bar card: no background while online
                // (just the globe icon), amber warn pill when offline.
                binding.offlineStatusPill.setBackgroundResource(
                    if (state.isOnline) 0 else R.drawable.bg_offline_pill_warn,
                )
                binding.searchInput.hint = getString(if (state.isOnline) R.string.search_hint else R.string.search_offline_hint)
                binding.voiceSearchButton.alpha = if (state.isOnline) 1.0f else 0.4f
                if (!state.isOnline && inSearchMode) {
                    exitSearchMode()
                }
                // Keep the theme toggle group in sync with the persisted
                // preference on cold start too, not just interactive taps —
                // same class of gap as the mapModeToggleGroup sync below,
                // caught by PersistenceTest's cold-restart (not recreate())
                // simulation.
                val expectedThemeButtonId = if (state.isDarkMode) drawer.themeDarkButton.id else drawer.themeLightButton.id
                if (drawer.themeToggleGroup.checkedButtonId != expectedThemeButtonId) {
                    drawer.themeToggleGroup.check(expectedThemeButtonId)
                }
>>>>>>> Stashed changes
                drawer.mapModeToggleGroup.isEnabled = state.isOnline
                for (i in 0 until drawer.mapModeToggleGroup.childCount) {
                    drawer.mapModeToggleGroup.getChildAt(i).isEnabled = state.isOnline
                }
                drawer.trafficSwitch.isEnabled = state.isOnline && TOMTOM_API_KEY.isNotEmpty()
                // Keep the toggle group's checked button in sync when
                // mapViewMode changes from elsewhere (e.g. MainViewModel
                // force-resetting it to DEFAULT the instant connectivity
                // drops), not just when the user taps it directly.
                val expectedButtonId = when (state.mapViewMode) {
                    MapViewMode.SATELLITE -> drawer.mapModeSatelliteButton.id
                    MapViewMode.TERRAIN -> drawer.mapModeTerrainButton.id
                    MapViewMode.DEFAULT -> drawer.mapModeDefaultButton.id
                }
                if (drawer.mapModeToggleGroup.checkedButtonId != expectedButtonId) {
                    drawer.mapModeToggleGroup.check(expectedButtonId)
                }
                // Applies the persisted language on cold start too, not
                // just interactive picks -- guarded so it only fires on
                // an actual change, since setApplicationLocales is not
                // free to call redundantly.
                if (state.languageCode != lastAppliedLanguage) {
                    lastAppliedLanguage = state.languageCode
                    voiceGuidance.setLanguage(state.languageCode)
                    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(state.languageCode))
                }
                applyMapImagery(state)
            }
        }
    }

    /** Port of App.tsx's online-only RasterSource overlays (satellite,
     * terrain, live traffic) — Esri's free public World_Imagery/
     * World_Topo_Map tile endpoints for satellite/terrain (no API key,
     * same URLs the RN app used), TomTom Traffic Flow for live traffic
     * (gated on TOMTOM_API_KEY being non-blank). All gated on
     * state.isOnline, which MainViewModel already snaps back to
     * default/off the instant connectivity drops (see observeIsOnline),
     * so there's never a dead/blank online-only layer left on screen. */
    private fun applyMapImagery(state: UiState) {
        val style = maplibreMap?.style ?: return
        if (!styleReady) return

        style.getLayer(SATELLITE_LAYER_ID)?.setProperties(
            PropertyFactory.visibility(
                if (state.isOnline && state.mapViewMode == MapViewMode.SATELLITE) "visible" else "none",
            ),
        )
        style.getLayer(TERRAIN_LAYER_ID)?.setProperties(
            PropertyFactory.visibility(
                if (state.isOnline && state.mapViewMode == MapViewMode.TERRAIN) "visible" else "none",
            ),
        )
        style.getLayer(TRAFFIC_LAYER_ID)?.setProperties(
            PropertyFactory.visibility(
                if (state.isOnline && state.showTraffic && TOMTOM_API_KEY.isNotEmpty()) "visible" else "none",
            ),
        )
    }

    /** Real bug found during live testing (2026-09-24): the app renders
     * edge-to-edge (map extends full screen, which is what we want), but
     * the menu FAB and search bar's fixed 16dp top margin put their
     * clickable bounds partly inside the status bar's reserved touch
     * region on this device -- confirmed by instrumenting
     * dispatchTouchEvent: it never fired at all for taps in that top
     * strip (a full-width, OS-owned dead zone, not app-specific), while
     * taps elsewhere on screen worked immediately. Pads the top overlay
     * row by the actual status bar inset instead of a fixed guess, so
     * this can't regress on a different status bar height/device. */
    private fun applyStatusBarInsets() {
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.drawerLayout) { _, insets ->
            val statusBarHeight = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
            binding.menuButton.updateLayoutParams<android.view.ViewGroup.MarginLayoutParams> {
                topMargin = statusBarHeight + resources.getDimensionPixelSize(R.dimen.top_overlay_margin)
            }
            binding.topBarContainer.updateLayoutParams<android.view.ViewGroup.MarginLayoutParams> {
                topMargin = statusBarHeight + resources.getDimensionPixelSize(R.dimen.top_overlay_margin)
            }
            insets
        }
    }

    /** Native language picker — Android's own per-app locale mechanism
     * (AppCompatDelegate.setApplicationLocales, backed by values-<lang>/
     * strings.xml resource sets) rather than a custom modal replicating
     * LanguageSelectorModal.tsx's grid UI, per the migration plan's
     * guidance ("replaces the RN app's flat translation map entirely
     * with less code"). Only en/hi have real translated resources right
     * now (see values-hi/strings.xml) -- the rest is pure mechanical
     * strings.xml work, explicitly lowest priority per the plan's scope
     * table. The full 9-language list is still shown here so the
     * picker UI itself is complete; untranslated languages just fall
     * back to the English default strings until their resource sets
     * are added.
     */
    private fun showLanguagePicker() {
        val languages = listOf(
            "en" to "English",
            "hi" to "हिन्दी",
            "mr" to "मराठी",
            "gu" to "ગુજરાતી",
            "ta" to "தமிழ்",
            "te" to "తెలుగు",
            "kn" to "ಕನ್ನಡ",
            "bn" to "বাংলা",
            "pa" to "ਪੰਜਾਬੀ",
        )
        val labels = languages.map { it.second }.toTypedArray()
        val currentCode = viewModel.uiState.value.languageCode
        val currentIndex = languages.indexOfFirst { it.first == currentCode }.coerceAtLeast(0)

        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.language)
            .setSingleChoiceItems(labels, currentIndex) { dialog, which ->
                // setApplicationLocales itself happens in the uiState
                // collector below (applies on cold start too, not just
                // interactive picks) -- just persist/update state here.
                viewModel.setLanguageCode(languages[which].first)
                dialog.dismiss()
            }
            .show()
    }

    private fun setUpPositionLayer(style: Style) {
        // Online-only imagery overlays first (base vector style stays
        // underneath; satellite/terrain replace what's visible on top of
        // it, traffic goes above those but below the route/position so
        // the route line and marker are never hidden under it). Created
        // once here with visibility=none; applyMapImagery() toggles
        // visibility per uiState rather than adding/removing the
        // source/layer repeatedly.
        style.addSource(RasterSource(SATELLITE_SOURCE_ID, TileSet("2.1.0", SATELLITE_TILE_URL), 256))
        style.addLayer(RasterLayer(SATELLITE_LAYER_ID, SATELLITE_SOURCE_ID).withProperties(PropertyFactory.visibility("none")))

        style.addSource(RasterSource(TERRAIN_SOURCE_ID, TileSet("2.1.0", TERRAIN_TILE_URL), 256))
        style.addLayer(RasterLayer(TERRAIN_LAYER_ID, TERRAIN_SOURCE_ID).withProperties(PropertyFactory.visibility("none")))

        val trafficTileUrl = "https://api.tomtom.com/traffic/map/4/tile/flow/relative0/{z}/{x}/{y}.png?key=$TOMTOM_API_KEY"
        style.addSource(RasterSource(TRAFFIC_SOURCE_ID, TileSet("2.1.0", trafficTileUrl), 256))
        style.addLayer(
            RasterLayer(TRAFFIC_LAYER_ID, TRAFFIC_SOURCE_ID).withProperties(
                PropertyFactory.visibility("none"),
                PropertyFactory.rasterOpacity(0.75f),
            ),
        )

        // Route polyline first so the position marker draws on top of it.
        style.addSource(GeoJsonSource(ROUTE_SOURCE_ID))
        style.addLayer(
            LineLayer(ROUTE_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor("#00D9FF"),
                PropertyFactory.lineWidth(4f),
            ),
        )

        style.addSource(GeoJsonSource(POSITION_SOURCE_ID))
        style.addLayer(
            CircleLayer(POSITION_LAYER_ID, POSITION_SOURCE_ID).withProperties(
                PropertyFactory.circleRadius(8f),
                PropertyFactory.circleColor("#1565C0"),
                PropertyFactory.circleStrokeWidth(2f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
            ),
        )
    }

    private fun requestLocationPermissionsAndStart() {
        val fineGranted = ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (fineGranted) {
            startAndBindTrackingService()
        } else {
            val permissions = mutableListOf(
                android.Manifest.permission.ACCESS_FINE_LOCATION,
                android.Manifest.permission.ACCESS_COARSE_LOCATION,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissions.add(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            requestPermissions.launch(permissions.toTypedArray())
        }
    }

    private fun startAndBindTrackingService() {
        val intent = Intent(this, TrackingService::class.java)
        ContextCompat.startForegroundService(this, intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    private fun observeState() {
        lifecycleScope.launch {
            trackingService?.state?.collect { s ->
                renderDebugText(s)
                renderMapPosition(s)
            }
        }
    }

    private fun renderDebugText(s: DhruvaFusionState) {
        val fused = s.fused
        binding.statusText.text = buildString {
            appendLine("gpsStatus: ${s.gpsStatus}")
            appendLine("hasGyroscope: ${s.hasGyroscope}")
            appendLine("headingDeg: ${s.headingDeg?.let { "%.1f".format(it) }}")
            appendLine("uncertaintyM: ${s.uncertaintyM?.let { "%.1f".format(it) }}")
            appendLine("gnssAgeSec: ${s.gnssAgeSec?.let { "%.1f".format(it) }}")
            appendLine("isInertialOnly: ${s.isInertialOnly}")
            appendLine("modelStatus: ${s.modelStatus}")
            appendLine("modelVelocityKmh: ${s.modelVelocityKmh?.let { "%.1f".format(it) }}")
            appendLine("fusedLatLon: ${s.fusedLatLon?.let { "%.6f, %.6f".format(it.lat, it.lon) }}")
            appendLine("fused(x,y,v,b): ${fused?.let { "%.1f, %.1f, %.1f, %.1f".format(it.x, it.y, it.v, it.b) }}")
        }
    }

    private fun renderMapPosition(s: DhruvaFusionState) {
        val map = maplibreMap ?: return
        if (!styleReady) return
        val latLon = s.fusedLatLon ?: return
        val style = map.style ?: return

<<<<<<< Updated upstream
=======
        // Display-only road snapping (App.tsx's displayLatLon) — the
        // confidence circle still uses the raw fusedLatLon below so
        // uncertainty stays honest; only the marker/camera are snapped.
        val displayLatLon = computeDisplayLatLon(fusedLatLon)

        activeRoute?.let { route ->
            val distToDestM = com.dhruvaapp.kt.navigation.haversineM(
                fusedLatLon.lat, fusedLatLon.lon, route.destination.lat, route.destination.lon,
            )
            val guidance = voiceGuidance.onPositionUpdate(fusedLatLon, distToDestM)
            if (guidance != null) {
                binding.navManeuverBanner.visibility = android.view.View.VISIBLE
                binding.floatingSearchBar.visibility = android.view.View.GONE
                binding.navManeuverIcon.setImageResource(guidance.iconRes)
                binding.navManeuverDistance.text = guidance.distanceText
                binding.navManeuverInstruction.text = guidance.instruction
                binding.routeInstruction.text = "${guidance.distanceText} · ${guidance.instruction}"
            }
        }

        val displayHeading = smoothedDisplayHeading(s.headingDeg)

>>>>>>> Stashed changes
        val source = style.getSourceAs<GeoJsonSource>(POSITION_SOURCE_ID)
        source?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(latLon.lon, latLon.lat)))

        if (!hasCenteredCamera) {
            hasCenteredCamera = true
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(latLon.lat, latLon.lon))
                .zoom(16.0)
                .build()
        } else {
            // Real bug found live (2026-09-24): easeCamera(..., 300) was
            // called on every state emission from a 10Hz tick loop -- a
            // new 300ms animation started every 100ms, so the camera was
            // perpetually mid-animation and MapLibre's gesture detector
            // never got a settled moment to recognize taps/swipes at all
            // (confirmed: even the hamburger menu button and a plain map
            // swipe stopped responding entirely). A direct, non-animated
            // position set has no such "always animating" state and
            // still looks smooth at 10Hz since the position deltas
            // between ticks are small.
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(latLon.lat, latLon.lon))
                .zoom(map.cameraPosition.zoom)
                .bearing(map.cameraPosition.bearing)
                .tilt(map.cameraPosition.tilt)
                .build()
        }
    }

    override fun onStart() {
        super.onStart()
        binding.mapView.onStart()
    }

    override fun onResume() {
        super.onResume()
        binding.mapView.onResume()
    }

    override fun onPause() {
        binding.mapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        binding.mapView.onStop()
        super.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        binding.mapView.onLowMemory()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.mapView.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        super.onDestroy()
        binding.mapView.onDestroy()
        if (bound) {
            unbindService(connection)
            bound = false
        }
    }
}
