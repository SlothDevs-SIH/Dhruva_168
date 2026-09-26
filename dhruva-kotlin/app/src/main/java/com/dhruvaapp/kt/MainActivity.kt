package com.dhruvaapp.kt

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.dhruvaapp.kt.config.TOMTOM_API_KEY
import com.dhruvaapp.kt.data.OfflineMapPackRepository
import com.dhruvaapp.kt.data.OfflinePackUiState
import com.dhruvaapp.kt.data.RecentSearches
import com.dhruvaapp.kt.databinding.ActivityMainBinding
import com.dhruvaapp.kt.fusion.HmmMapMatcher
import com.dhruvaapp.kt.fusion.snapToRoute
import com.dhruvaapp.kt.navigation.Destination
import com.dhruvaapp.kt.navigation.LatLon
import com.dhruvaapp.kt.navigation.RouteData
import com.dhruvaapp.kt.navigation.TravelMode
import com.dhruvaapp.kt.navigation.fetchRoute
import com.dhruvaapp.kt.navigation.haversineM
import com.dhruvaapp.kt.navigation.searchDestinations
import com.dhruvaapp.kt.tracking.DhruvaFusionState
import com.dhruvaapp.kt.tracking.TrackingService
import com.dhruvaapp.kt.ui.SearchResultsAdapter
import com.dhruvaapp.kt.voice.VoiceGuidance
import com.google.android.material.bottomsheet.BottomSheetBehavior
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point

private const val MAP_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
private const val POSITION_SOURCE_ID = "dhruva-position-source"
private const val POSITION_LAYER_ID = "dhruva-position-layer"
private const val POSITION_CIRCLE_LAYER_ID = "dhruva-position-circle-layer"
private const val ROUTE_SOURCE_ID = "dhruva-route-source"
private const val ROUTE_LAYER_ID = "dhruva-route-layer"
private const val DESTINATION_SOURCE_ID = "dhruva-destination-source"
private const val DESTINATION_LAYER_ID = "dhruva-destination-layer"
private const val CONFIDENCE_SOURCE_ID = "dhruva-confidence-source"
private const val CONFIDENCE_LAYER_ID = "dhruva-confidence-layer"
private const val SEARCH_DEBOUNCE_MS = 180L
private const val POSITION_DOT_RADIUS = 8f
private const val DEFAULT_ZOOM = 17.0
private const val ROAD_QUERY_INTERVAL_MS = 3000L
private val ROAD_LAYER_IDS = arrayOf("road", "highway", "transportation")

// Online raster tile sources
private const val SATELLITE_TILE_URL =
    "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"
private const val TERRAIN_TILE_URL =
    "https://server.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer/tile/{z}/{y}/{x}"
private const val TRAFFIC_TILE_URL =
    "https://api.tomtom.com/traffic/map/4/tile/flow/relative/{z}/{x}/{y}.png?key=$TOMTOM_API_KEY&thickness=10"
private const val SATELLITE_SOURCE_ID = "dhruva-satellite-source"
private const val SATELLITE_LAYER_ID = "dhruva-satellite-layer"
private const val TERRAIN_SOURCE_ID = "dhruva-terrain-source"
private const val TERRAIN_LAYER_ID = "dhruva-terrain-layer"
private const val TRAFFIC_SOURCE_ID = "dhruva-traffic-source"
private const val TRAFFIC_LAYER_ID = "dhruva-traffic-layer"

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
    private val voiceGuidance by lazy { VoiceGuidance(applicationContext) }

    // Road-snapping and map matching
    private var nearbyRoadLines: List<List<Pair<Double, Double>>> = emptyList()
    private var lastRouteSegmentHint: Int? = null
    private var wasSnappedToRoute = false
    private val hmmMapMatcher = HmmMapMatcher()
    private val roadQueryHandler = Handler(Looper.getMainLooper())
    private var roadQueryRunnable: Runnable? = null

    // Camera follow state
    private var isFollowingUser = true
    private var showDiagnostics = false

    // Route preview
    private var previewDestination: Destination? = null
    private var selectedMode = TravelMode.CAR
    private val previewRoutes = mutableMapOf<TravelMode, RouteData>()
    private var previewJob: Job? = null

    // Back callbacks
    private val previewBackCallback = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = exitRoutePreview()
    }
    private val navigationBackCallback = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            stopActiveNavigation()
            setSearchTextSilently("")
        }
    }
    private val searchBackCallback = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            exitSearchMode()
            setSearchTextSilently(activeRoute?.destination?.name ?: "")
        }
    }

    // Voice search launcher
    private val voiceSearchLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val text = matches?.firstOrNull() ?: ""
            if (text.isNotBlank()) {
                binding.searchInput.setText(text)
                binding.searchInput.setSelection(text.length)
                runSearch(text)
            }
        }
    }

    private var inSearchMode = false
    private val recentSearches by lazy { RecentSearches(applicationContext) }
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
            return current
        }
        val smoothed = (current + 0.2 * diffDeg + 360.0) % 360.0
        displayHeadingDeg = smoothed
        return smoothed
    }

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
            binding.statusText.text = "Location permission denied"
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
                setUp3DBuildings(style)
                setUpCameraFollowTracking(map)
                startRoadQueryLoop(map)
                setUpManualOriginBootstrap(map)
                styleReady = true
                repositionCompass()
            }
        }

        setUpDrawer()
        setUpSearch()
        setUpRouteSheet()
        setUpOfflinePackButton()
        setUpRecenterButton()
        setUpDriverCardActions()
        setUpOfflineStatusPill()
        setUpCompassTracking()
        requestLocationPermissionsAndStart()
        playSplashAnimation()
    }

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
                            if (activeRoute == null && previewDestination == null && !inSearchMode) {
                                binding.offlinePackButtonCard.visibility = android.view.View.VISIBLE
                            }
                        }
                        .start()
                }, 1800)
            }
            .start()
    }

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
            recenterOnUser()
        }
        updateRecenterButtonAppearance()
    }

    private fun updateRecenterButtonAppearance() {
        applyThemeColors(viewModel.uiState.value.isDarkMode, viewModel.uiState.value.isOnline)
    }

    private fun setUpDriverCardActions() {
        binding.languageQuickButton.setOnClickListener { showLanguagePicker() }
        val toggle = {
            showDiagnostics = !showDiagnostics
            binding.diagnosticsPanel.visibility = if (showDiagnostics) android.view.View.VISIBLE else android.view.View.GONE
            binding.diagnosticsToggleButton.text = "⚙ ${getString(if (showDiagnostics) R.string.hide else R.string.info)}"
        }
        binding.diagnosticsToggleButton.setOnClickListener { toggle() }
        binding.headingText.setOnClickListener { toggle() }
        binding.diagnosticsToggleButton.text = "⚙ ${getString(R.string.info)}"
        binding.shareLocationButton.setOnClickListener { shareCurrentLocation() }
    }

    private fun setUpOfflineStatusPill() {
        binding.offlineStatusPill.setOnClickListener {
            if (binding.offlinePackButtonCard.visibility == android.view.View.VISIBLE) {
                binding.offlinePackButtonCard.visibility = android.view.View.GONE
            } else {
                binding.offlinePackButtonCard.visibility = android.view.View.VISIBLE
            }
            val msg = if (viewModel.uiState.value.isOnline) {
                getString(R.string.online)
            } else {
                getString(R.string.offline_mode)
            }
            android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun setUpCompassTracking() {
        binding.topBarContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            repositionCompass()
        }
    }

    private fun repositionCompass() {
        binding.topBarContainer.post {
            val topMargin = binding.topBarContainer.bottom + (12 * resources.displayMetrics.density).toInt()
            val sideMargin = (16 * resources.displayMetrics.density).toInt()
            maplibreMap?.uiSettings?.setCompassMargins(
                sideMargin,
                topMargin,
                sideMargin,
                sideMargin
            )
        }
    }

    private fun applyThemeColors(isDark: Boolean, isOnline: Boolean) {
        val cardBg = if (isDark) 0xFF1E293B.toInt() else 0xFFF1F5F9.toInt()
        val primaryText = if (isDark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        val secondaryText = if (isDark) 0xFF94A3B8.toInt() else 0xFF64748B.toInt()

        binding.speedBox.backgroundTintList = ColorStateList.valueOf(cardBg)
        binding.speedNumber.setTextColor(primaryText)
        binding.speedUnitText.setTextColor(secondaryText)

        binding.menuButton.backgroundTintList = ColorStateList.valueOf(cardBg)
        binding.menuButton.imageTintList = ColorStateList.valueOf(primaryText)

        if (isOnline) {
            binding.offlineStatusPill.backgroundTintList = ColorStateList.valueOf(cardBg)
        }

        val recenterBg = if (isFollowingUser) 0xFF2563EB.toInt() else cardBg
        val recenterTint = if (isFollowingUser) 0xFFFFFFFF.toInt() else primaryText
        binding.recenterButton.backgroundTintList = ColorStateList.valueOf(recenterBg)
        binding.recenterButton.imageTintList = ColorStateList.valueOf(recenterTint)

        maplibreMap?.style?.getLayer("3d-buildings")?.setProperties(
            PropertyFactory.fillExtrusionColor(if (isDark) "#2D3748" else "#D1D5DB")
        )
    }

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
    }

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

    private fun setUpSearch() {
        binding.searchResultsList.layoutManager = LinearLayoutManager(this)
        binding.searchResultsList.adapter = searchAdapter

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

    private fun startVoiceSearch() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.search_hint))
        }
        try {
            voiceSearchLauncher.launch(intent)
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "Voice search is not supported on this device", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun runSearch(query: String) {
        if (!inSearchMode) return
        if (!viewModel.uiState.value.isOnline) {
            binding.searchSectionLabel.visibility = android.view.View.VISIBLE
            binding.searchSectionLabel.setText(R.string.search_offline_title)
            searchAdapter.submitList(emptyList())
            return
        }
        val current = trackingService?.state?.value?.fusedLatLon
        lifecycleScope.launch {
            val results = searchDestinations(query, current?.lat, current?.lon)
            searchAdapter.submitList(results)
            binding.searchResultsCard.visibility = if (results.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        }
    }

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
        binding.searchSectionLabel.visibility = android.view.View.GONE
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
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(binding.searchInput, InputMethodManager.SHOW_IMPLICIT)
        val text = currentSearchText()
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

    private fun currentSearchText(): String = binding.searchInput.text.toString().trim()

    private fun setSearchTextSilently(text: String) {
        binding.searchInput.setText(text)
        searchDebounceRunnable?.let { searchDebounceHandler.removeCallbacks(it) }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.searchInput.windowToken, 0)
        binding.searchInput.clearFocus()
    }

    private fun onDestinationSelected(destination: Destination) {
        recentSearches.save(destination)
        binding.searchResultsCard.visibility = android.view.View.GONE
        setSearchTextSilently(destination.name)
        if (inSearchMode) {
            exitSearchMode()
        }
        enterRoutePreview(destination)
    }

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

        binding.modeCarChip.setOnClickListener {
            selectedMode = TravelMode.CAR
            previewRoutes[TravelMode.CAR]?.let { showPreviewRoute(it) }
        }
        binding.modeTwoWheelerChip.setOnClickListener {
            selectedMode = TravelMode.TWO_WHEELER
            previewRoutes[TravelMode.TWO_WHEELER]?.let { showPreviewRoute(it) }
        }
        binding.modeWalkChip.setOnClickListener {
            selectedMode = TravelMode.WALK
            previewRoutes[TravelMode.WALK]?.let { showPreviewRoute(it) }
        }
        binding.startNavigationButton.setOnClickListener {
            startNavigation()
        }
    }

    private fun showPreviewRoute(route: RouteData) {
        drawRoute(route)
        renderPreviewSheet()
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
        lastRouteSegmentHint = null
        wasSnappedToRoute = false
        hmmMapMatcher.reset()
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
        repositionCompass()
    }

    private fun stopActiveNavigation() {
        activeRoute = null
        lastRouteSegmentHint = null
        wasSnappedToRoute = false
        navigationBackCallback.isEnabled = false
        binding.menuButton.setImageResource(R.drawable.ic_menu)
        binding.menuButton.contentDescription = getString(R.string.menu)
        hmmMapMatcher.reset()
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
        repositionCompass()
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

    private fun drawDestinationPin(destination: Destination) {
        val style = maplibreMap?.style ?: return
        val source = style.getSourceAs<GeoJsonSource>(DESTINATION_SOURCE_ID)
        source?.setGeoJson(FeatureCollection.fromFeatures(arrayOf(
            Feature.fromGeometry(Point.fromLngLat(destination.lon, destination.lat))
        )))
    }

    private fun clearDestinationPin() {
        maplibreMap?.style?.getSourceAs<GeoJsonSource>(DESTINATION_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    }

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
        // Automatically expand sheet to show full destination & prominent exit navigation button
        routeSheetBehavior.state = BottomSheetBehavior.STATE_EXPANDED
        binding.offlinePackButton.visibility = android.view.View.GONE
    }

    private fun setUpRouteSheet() {
        routeSheetBehavior = BottomSheetBehavior.from(binding.routeSheet)
        routeSheetBehavior.peekHeight = BottomSheetBehavior.PEEK_HEIGHT_AUTO
        onBackPressedDispatcher.addCallback(this, navigationBackCallback)
        binding.exitRouteButton.setOnClickListener {
            stopActiveNavigation()
            setSearchTextSilently("")
        }
        binding.navBannerExitButton.setOnClickListener {
            stopActiveNavigation()
            setSearchTextSilently("")
        }
    }

    private fun setUpDrawer() {
        val drawer = binding.navDrawerContent

        binding.menuButton.setOnClickListener {
            if (activeRoute != null) {
                stopActiveNavigation()
                setSearchTextSilently("")
                return@setOnClickListener
            }
            if (inSearchMode) {
                exitSearchMode()
                setSearchTextSilently(activeRoute?.destination?.name ?: "")
            } else {
                binding.drawerLayout.openDrawer(GravityCompat.START)
            }
        }

        binding.layersButton.setOnClickListener {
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

        drawer.trafficRow.setOnClickListener {
            if (drawer.trafficSwitch.isEnabled) {
                drawer.trafficSwitch.toggle()
            }
        }
        drawer.trafficSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != viewModel.uiState.value.showTraffic) {
                viewModel.toggleTraffic()
            }
        }
        drawer.languageRow.setOnClickListener { showLanguagePicker() }

        lifecycleScope.launch {
            var lastAppliedLanguage: String? = null
            viewModel.uiState.collect { state ->
                AppCompatDelegate.setDefaultNightMode(
                    if (state.isDarkMode) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO,
                )
                if (drawer.trafficSwitch.isChecked != state.showTraffic) {
                    drawer.trafficSwitch.isChecked = state.showTraffic
                }
                drawer.trafficStatus.text = getString(if (state.showTraffic) R.string.on else R.string.off)
                val trafficAvailable = state.isOnline && TOMTOM_API_KEY.isNotEmpty()
                drawer.trafficSwitch.isEnabled = trafficAvailable
                drawer.trafficRow.isEnabled = trafficAvailable
                drawer.languageValue.text = state.languageCode.uppercase()

                binding.languageQuickButton.text = "🌐 ${state.languageCode.uppercase()}"
                binding.offlineStatusIcon.text = if (state.isOnline) "🌐" else "📡"
                binding.offlineStatusText.text = getString(if (state.isOnline) R.string.online else R.string.offline_mode)
                binding.offlineStatusText.visibility = if (state.isOnline) android.view.View.GONE else android.view.View.VISIBLE
                binding.offlineStatusIcon.updateLayoutParams<android.view.ViewGroup.MarginLayoutParams> {
                    marginEnd = if (state.isOnline) 0 else (4 * resources.displayMetrics.density).toInt()
                }
                binding.offlineStatusText.setTextColor(
                    ContextCompat.getColor(this@MainActivity, if (state.isOnline) R.color.brand_cyan else R.color.status_warning),
                )
                binding.offlineStatusPill.setBackgroundResource(
                    if (state.isOnline) 0 else R.drawable.bg_offline_pill_warn,
                )
                binding.searchInput.hint = getString(if (state.isOnline) R.string.search_hint else R.string.search_offline_hint)
                binding.voiceSearchButton.alpha = if (state.isOnline) 1.0f else 0.4f
                if (!state.isOnline && inSearchMode) {
                    exitSearchMode()
                }

                val expectedThemeButtonId = if (state.isDarkMode) drawer.themeDarkButton.id else drawer.themeLightButton.id
                if (drawer.themeToggleGroup.checkedButtonId != expectedThemeButtonId) {
                    drawer.themeToggleGroup.check(expectedThemeButtonId)
                }

                drawer.mapModeToggleGroup.isEnabled = state.isOnline
                for (i in 0 until drawer.mapModeToggleGroup.childCount) {
                    drawer.mapModeToggleGroup.getChildAt(i).isEnabled = state.isOnline
                }

                val expectedButtonId = when (state.mapViewMode) {
                    MapViewMode.SATELLITE -> drawer.mapModeSatelliteButton.id
                    MapViewMode.TERRAIN -> drawer.mapModeTerrainButton.id
                    MapViewMode.DEFAULT -> drawer.mapModeDefaultButton.id
                }
                if (drawer.mapModeToggleGroup.checkedButtonId != expectedButtonId) {
                    drawer.mapModeToggleGroup.check(expectedButtonId)
                }

                if (state.languageCode != lastAppliedLanguage) {
                    lastAppliedLanguage = state.languageCode
                    voiceGuidance.setLanguage(state.languageCode)
                    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(state.languageCode))
                }

                applyThemeColors(state.isDarkMode, state.isOnline)
                applyMapImagery(state)
            }
        }
    }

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

    private fun applyStatusBarInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.drawerLayout) { _, insets ->
            val statusBarHeight = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            binding.menuButton.updateLayoutParams<android.view.ViewGroup.MarginLayoutParams> {
                topMargin = statusBarHeight + resources.getDimensionPixelSize(R.dimen.top_overlay_margin)
            }
            binding.topBarContainer.updateLayoutParams<android.view.ViewGroup.MarginLayoutParams> {
                topMargin = statusBarHeight + resources.getDimensionPixelSize(R.dimen.top_overlay_margin)
            }
            repositionCompass()
            insets
        }
    }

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
                viewModel.setLanguageCode(languages[which].first)
                dialog.dismiss()
            }
            .show()
    }

    private fun setUpPositionLayer(style: Style) {
        // Satellite layer: overzooms cleanly past level 18
        val satelliteTileSet = TileSet("2.1.0", SATELLITE_TILE_URL).apply {
            minZoom = 0f
            maxZoom = 18f
        }
        style.addSource(RasterSource(SATELLITE_SOURCE_ID, satelliteTileSet, 256))
        style.addLayer(
            RasterLayer(SATELLITE_LAYER_ID, SATELLITE_SOURCE_ID).withProperties(
                PropertyFactory.visibility("none"),
                PropertyFactory.rasterResampling(Property.RASTER_RESAMPLING_LINEAR),
            ),
        )

        // Terrain layer: clamp maxZoom to 14 so MapLibre overzooms tiles rather than querying server beyond level 14
        val terrainTileSet = TileSet("2.1.0", TERRAIN_TILE_URL).apply {
            minZoom = 0f
            maxZoom = 14f
        }
        style.addSource(RasterSource(TERRAIN_SOURCE_ID, terrainTileSet, 256))
        style.addLayer(
            RasterLayer(TERRAIN_LAYER_ID, TERRAIN_SOURCE_ID).withProperties(
                PropertyFactory.visibility("none"),
                PropertyFactory.rasterResampling(Property.RASTER_RESAMPLING_LINEAR),
            ),
        )

        // Live traffic layer: TomTom flow overlay with thickness=10
        val trafficTileSet = TileSet("2.1.0", TRAFFIC_TILE_URL).apply {
            minZoom = 0f
            maxZoom = 22f
        }
        style.addSource(RasterSource(TRAFFIC_SOURCE_ID, trafficTileSet, 256))
        style.addLayer(
            RasterLayer(TRAFFIC_LAYER_ID, TRAFFIC_SOURCE_ID).withProperties(
                PropertyFactory.visibility("none"),
                PropertyFactory.rasterOpacity(0.85f),
            ),
        )

        // Destination pin
        style.addSource(GeoJsonSource(DESTINATION_SOURCE_ID))
        style.addLayer(
            CircleLayer(DESTINATION_LAYER_ID, DESTINATION_SOURCE_ID).withProperties(
                PropertyFactory.circleRadius(9f),
                PropertyFactory.circleColor("#EF4444"),
                PropertyFactory.circleStrokeWidth(3f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
            ),
        )

        // Route line
        style.addSource(GeoJsonSource(ROUTE_SOURCE_ID))
        style.addLayer(
            LineLayer(ROUTE_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor("#00D9FF"),
                PropertyFactory.lineWidth(5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )

        // Position arrow bitmap for the user puck indicator
        val bitmap = Bitmap.createBitmap(56, 56, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1565C0")
            this.style = Paint.Style.FILL
        }
        val path = Path().apply {
            moveTo(28f, 6f)
            lineTo(46f, 48f)
            lineTo(28f, 38f)
            lineTo(10f, 48f)
            close()
        }
        canvas.drawPath(path, paint)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.style = Paint.Style.STROKE
            strokeWidth = 3.5f
        }
        canvas.drawPath(path, strokePaint)
        style.addImage("user-puck-icon", bitmap)

        // Position sources & layers: Circle underneath + Symbol pointer puck on top with free-rotation
        style.addSource(GeoJsonSource(POSITION_SOURCE_ID))
        style.addLayer(
            CircleLayer(POSITION_CIRCLE_LAYER_ID, POSITION_SOURCE_ID).withProperties(
                PropertyFactory.circleRadius(POSITION_DOT_RADIUS),
                PropertyFactory.circleColor("#2563EB"),
                PropertyFactory.circleOpacity(0.35f),
                PropertyFactory.circleStrokeWidth(1.5f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
            ),
        )

        style.addLayer(
            SymbolLayer(POSITION_LAYER_ID, POSITION_SOURCE_ID).withProperties(
                PropertyFactory.iconImage("user-puck-icon"),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconRotate(Expression.get("heading")),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
    }

    private fun setUp3DBuildings(style: Style) {
        try {
            if (style.getLayer("3d-buildings") == null) {
                val fillExtrusionLayer = FillExtrusionLayer("3d-buildings", "openmaptiles")
                fillExtrusionLayer.sourceLayer = "building"
                fillExtrusionLayer.minZoom = 15.0f
                fillExtrusionLayer.setProperties(
                    PropertyFactory.fillExtrusionColor(if (viewModel.uiState.value.isDarkMode) "#2D3748" else "#D1D5DB"),
                    PropertyFactory.fillExtrusionHeight(
                        Expression.coalesce(
                            Expression.get("render_height"),
                            Expression.literal(15f),
                        ),
                    ),
                    PropertyFactory.fillExtrusionBase(
                        Expression.coalesce(
                            Expression.get("render_min_height"),
                            Expression.literal(0f),
                        ),
                    ),
                    PropertyFactory.fillExtrusionOpacity(0.85f),
                )
                style.addLayer(fillExtrusionLayer)
            }
        } catch (e: Exception) {
            android.util.Log.w("MainActivity", "3D buildings layer setup error: ${e.message}")
        }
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

    private fun formatHeading(deg: Double?): String {
        if (deg == null) return "N · 0°"
        val normalized = (deg % 360.0 + 360.0) % 360.0
        val cardinal = when ((normalized / 45.0 + 0.5).toInt() % 8) {
            0 -> "N"
            1 -> "NE"
            2 -> "E"
            3 -> "SE"
            4 -> "S"
            5 -> "SW"
            6 -> "W"
            else -> "NW"
        }
        return "$cardinal · ${normalized.toInt()}°"
    }

    private fun renderMapPosition(s: DhruvaFusionState) {
        val map = maplibreMap ?: return
        if (!styleReady) return
        val latLon = s.fusedLatLon ?: return
        val style = map.style ?: return

        val displayLatLon = computeDisplayLatLon(latLon)
        val displayHeading = smoothedDisplayHeading(s.headingDeg)

        // Update driver top card speed and heading
        val speedKmh = (s.modelVelocityKmh ?: (s.fused?.v?.times(3.6)))?.toInt()?.coerceAtLeast(0) ?: 0
        binding.speedNumber.text = speedKmh.toString()
        binding.headingText.text = formatHeading(displayHeading)

        activeRoute?.let { route ->
            val distToDestM = haversineM(
                latLon.lat, latLon.lon, route.destination.lat, route.destination.lon,
            )
            val guidance = voiceGuidance.onPositionUpdate(latLon, distToDestM)
            if (guidance != null) {
                binding.navManeuverBanner.visibility = android.view.View.VISIBLE
                binding.floatingSearchBar.visibility = android.view.View.GONE
                binding.navManeuverIcon.setImageResource(guidance.iconRes)
                binding.navManeuverDistance.text = guidance.distanceText
                binding.navManeuverInstruction.text = guidance.instruction
                binding.routeInstruction.text = "${guidance.distanceText} · ${guidance.instruction}"
            }
        }

        // Update position GeoJSON feature with smoothed heading for free indicator rotation
        val source = style.getSourceAs<GeoJsonSource>(POSITION_SOURCE_ID)
        val feature = Feature.fromGeometry(Point.fromLngLat(displayLatLon.lon, displayLatLon.lat))
        feature.addNumberProperty("heading", displayHeading ?: 0.0)
        source?.setGeoJson(feature)

        if (isFollowingUser) {
            if (!hasCenteredCamera) {
                hasCenteredCamera = true
                map.cameraPosition = CameraPosition.Builder()
                    .target(LatLng(displayLatLon.lat, displayLatLon.lon))
                    .zoom(DEFAULT_ZOOM)
                    .build()
            } else {
                map.cameraPosition = CameraPosition.Builder()
                    .target(LatLng(displayLatLon.lat, displayLatLon.lon))
                    .zoom(map.cameraPosition.zoom)
                    .bearing(map.cameraPosition.bearing)
                    .tilt(map.cameraPosition.tilt)
                    .build()
            }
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
        super.onStop()
        binding.mapView.onStop()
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
