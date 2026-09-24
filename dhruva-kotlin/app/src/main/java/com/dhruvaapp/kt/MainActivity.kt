package com.dhruvaapp.kt

import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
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
import com.dhruvaapp.kt.tracking.localXYToLatLon
import com.dhruvaapp.kt.ui.SearchResultsAdapter
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.gson.JsonObject
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val MAP_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty" // same style as the RN app
private const val POSITION_SOURCE_ID = "dhruva-position-source"
private const val POSITION_PULSE_LAYER_ID = "dhruva-position-pulse-layer"
private const val POSITION_LAYER_ID = "dhruva-position-layer"
private const val POSITION_ARROW_LAYER_ID = "dhruva-position-arrow-layer"
private const val DIRECTION_ARROW_IMAGE_ID = "dhruva-direction-arrow"
private const val ROUTE_SOURCE_ID = "dhruva-route-source"
private const val ROUTE_LAYER_ID = "dhruva-route-layer"
private const val CONFIDENCE_SOURCE_ID = "dhruva-confidence-source"
private const val CONFIDENCE_LAYER_ID = "dhruva-confidence-layer"
private const val SEARCH_DEBOUNCE_MS = 300L
private const val POSITION_DOT_RADIUS = 8f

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
    private var pulseAnimator: ValueAnimator? = null
    private lateinit var routeSheetBehavior: BottomSheetBehavior<*>
    private val offlinePackRepository by lazy { OfflineMapPackRepository(applicationContext, MAP_STYLE_URL) }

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
            setUpManualOriginBootstrap(map)
        }

        setUpDrawer()
        setUpSearch()
        setUpRouteSheet()
        setUpOfflinePackButton()
        requestLocationPermissionsAndStart()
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
        val current = trackingService?.state?.value?.fusedLatLon
        lifecycleScope.launch {
            val results = searchDestinations(query, current?.lat, current?.lon)
            searchAdapter.submitList(results)
            binding.searchResultsCard.visibility = if (results.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        }
    }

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
        routeSheetBehavior.peekHeight = 220
        binding.exitRouteButton.setOnClickListener {
            activeRoute = null
            trackingService?.activeRoutePolyline = null
            binding.routeSheet.visibility = android.view.View.GONE
            binding.offlinePackButton.visibility = android.view.View.VISIBLE
            maplibreMap?.style?.getSourceAs<GeoJsonSource>(ROUTE_SOURCE_ID)
                ?.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(emptyList())))
        }
    }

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
            android.util.Log.i("MenuButton", "clicked")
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
                // Keep the theme toggle group in sync with the persisted
                // preference on cold start too, not just interactive taps —
                // same class of gap as the mapModeToggleGroup sync below,
                // caught by PersistenceTest's cold-restart (not recreate())
                // simulation.
                val expectedThemeButtonId = if (state.isDarkMode) drawer.themeDarkButton.id else drawer.themeLightButton.id
                if (drawer.themeToggleGroup.checkedButtonId != expectedThemeButtonId) {
                    drawer.themeToggleGroup.check(expectedThemeButtonId)
                }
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

        // Confidence radius — a real geographic circle (GeoJSON polygon)
        // sized directly from the UKF's own covariance (uncertaintyM), not
        // a fixed-pixel icon. Port of App.tsx's makeConfidenceCirclePolygon
        // + dhruvaConfidenceFill layer — this is one of the app's
        // highest-judge-visibility features per DHRUVA_MASTER.md §9, and
        // was missing entirely from the Kotlin rewrite until this pass.
        style.addSource(GeoJsonSource(CONFIDENCE_SOURCE_ID))
        style.addLayer(
            FillLayer(CONFIDENCE_LAYER_ID, CONFIDENCE_SOURCE_ID).withProperties(
                PropertyFactory.fillColor("#00D9FF"),
                PropertyFactory.fillOpacity(0.15f),
            ),
        )

        style.addSource(GeoJsonSource(POSITION_SOURCE_ID))
        // Pulse ring first (renders underneath), then the solid dot, then
        // the heading arrow on top — port of DhruvaMarker.tsx's layered
        // pulseRing/markerCenter/arrow View stack. The pulse ring's
        // radius/opacity are animated in code (startPulsingPositionRing())
        // since MapLibre style layers have no built-in looping-animation
        // primitive the way Animated.loop does.
        style.addLayer(
            CircleLayer(POSITION_PULSE_LAYER_ID, POSITION_SOURCE_ID).withProperties(
                PropertyFactory.circleRadius(POSITION_DOT_RADIUS),
                PropertyFactory.circleColor("#00D9FF"), // COLORS.brandCyan
                PropertyFactory.circleOpacity(0f),
            ),
        )
        style.addLayer(
            CircleLayer(POSITION_LAYER_ID, POSITION_SOURCE_ID).withProperties(
                PropertyFactory.circleRadius(POSITION_DOT_RADIUS),
                PropertyFactory.circleColor("#1565C0"),
                PropertyFactory.circleStrokeWidth(2f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
            ),
        )
        style.addImage(DIRECTION_ARROW_IMAGE_ID, drawableToBitmap(ContextCompat.getDrawable(this, R.drawable.ic_direction_arrow)!!))
        style.addLayer(
            SymbolLayer(POSITION_ARROW_LAYER_ID, POSITION_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(DIRECTION_ARROW_IMAGE_ID),
                // "map" alignment means icon-rotate is a compass bearing
                // that the map itself keeps oriented correctly as the
                // camera rotates -- equivalent to (but simpler than)
                // DhruvaMarker.tsx's manual `headingDeg - mapBearing`.
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconRotate(Expression.get("heading")),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconSize(0.7f),
            ),
        )
        startPulsingPositionRing(style)
    }

    /** Port of App.tsx's makeConfidenceCirclePolygon: a real geographic
     * circle (GeoJSON Polygon, not a fixed-pixel icon) of radiusMetres
     * around center, using the same small-area equirectangular
     * approximation as localXYToLatLon. Good enough for confidence radii
     * of tens to low-hundreds of metres; not geodesically exact for
     * anything larger. */
    private fun buildConfidenceCirclePolygon(center: LatLon, radiusMetres: Double, numPoints: Int = 48): Polygon {
        val coords = (0..numPoints).map { i ->
            val angle = (i.toDouble() / numPoints) * 2 * PI
            val dx = radiusMetres * cos(angle)
            val dy = radiusMetres * sin(angle)
            val point = localXYToLatLon(dx, dy, center.lat, center.lon)
            Point.fromLngLat(point.lon, point.lat)
        }
        return Polygon.fromLngLats(listOf(coords))
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        val bitmap = Bitmap.createBitmap(drawable.intrinsicWidth, drawable.intrinsicHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    /** Port of DhruvaMarker.tsx's 2s Animated.loop: scale 1->2.5, opacity
     * 0.6->0.1->0 (keyframes at t=0/0.7/1). */
    private fun startPulsingPositionRing(style: Style) {
        pulseAnimator?.cancel()
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2000
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { animator ->
                val t = animator.animatedValue as Float
                val radius = POSITION_DOT_RADIUS * (1f + t * 1.5f) // scale 1 -> 2.5
                val opacity = if (t <= 0.7f) {
                    0.6f - (0.6f - 0.1f) * (t / 0.7f)
                } else {
                    0.1f - 0.1f * ((t - 0.7f) / 0.3f)
                }
                style.getLayerAs<CircleLayer>(POSITION_PULSE_LAYER_ID)?.setProperties(
                    PropertyFactory.circleRadius(radius),
                    PropertyFactory.circleOpacity(opacity.coerceIn(0f, 1f)),
                )
            }
            start()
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
                renderNoGpsPrompt(s)
            }
        }
    }

    private fun renderNoGpsPrompt(s: DhruvaFusionState) {
        binding.noGpsPromptCard.visibility =
            if (s.gpsNeverFixedTimeout && s.fusedLatLon == null) android.view.View.VISIBLE else android.view.View.GONE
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

        val source = style.getSourceAs<GeoJsonSource>(POSITION_SOURCE_ID)
        val properties = JsonObject().apply { addProperty("heading", s.headingDeg ?: 0.0) }
        source?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(latLon.lon, latLon.lat), properties))

        val confidenceSource = style.getSourceAs<GeoJsonSource>(CONFIDENCE_SOURCE_ID)
        confidenceSource?.setGeoJson(
            Feature.fromGeometry(buildConfidenceCirclePolygon(latLon, s.uncertaintyM ?: 5.0)),
        )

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
        pulseAnimator?.cancel()
        binding.mapView.onDestroy()
        if (bound) {
            unbindService(connection)
            bound = false
        }
    }
}
