package com.dhruvaapp.kt

import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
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
import com.dhruvaapp.kt.navigation.HmmMapMatcher
import com.dhruvaapp.kt.navigation.MatchContext
import com.dhruvaapp.kt.navigation.RoadClass
import com.dhruvaapp.kt.navigation.RoadLine
import com.dhruvaapp.kt.navigation.headingToRoadDeg
import com.dhruvaapp.kt.navigation.LatLon
import com.dhruvaapp.kt.navigation.RouteData
import com.dhruvaapp.kt.navigation.PlaceCategory
import com.dhruvaapp.kt.navigation.TravelMode
import com.dhruvaapp.kt.navigation.searchNearbyPois
import com.dhruvaapp.kt.navigation.fetchRoute
import com.dhruvaapp.kt.navigation.searchDestinations
import com.dhruvaapp.kt.navigation.snapToRoute
import com.dhruvaapp.kt.tracking.DhruvaFusionState
import com.dhruvaapp.kt.tracking.DriveUpload
import com.dhruvaapp.kt.tracking.ScreenRecordService
import com.dhruvaapp.kt.auto.CarNavigationHub
import com.dhruvaapp.kt.auto.CarNavigationMapper
import com.dhruvaapp.kt.auto.VehicleSpeedHub
import com.dhruvaapp.kt.tracking.TrackingLifecyclePolicy
import com.dhruvaapp.kt.tracking.TrackingService
import com.dhruvaapp.kt.tracking.calculateBearing
import com.dhruvaapp.kt.tracking.defaultRecordingName
import com.dhruvaapp.kt.tracking.localXYToLatLon
import com.dhruvaapp.kt.tracking.recordingsDir
import com.dhruvaapp.kt.tracking.sanitizeRecordingName
import com.dhruvaapp.kt.tracking.uniqueRecordingBase
import com.dhruvaapp.kt.ui.SearchResultsAdapter
import com.dhruvaapp.kt.voice.VoiceGuidance
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.gson.JsonObject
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
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val MAP_STYLE_URL ="https://tiles.openfreemap.org/styles/liberty" // same style as the RN app
private const val POSITION_SOURCE_ID = "dhruva-position-source"
private const val POSITION_HALO_LAYER_ID = "dhruva-position-halo-layer"
private const val POSITION_LAYER_ID = "dhruva-position-layer"
private const val POSITION_ARROW_LAYER_ID = "dhruva-position-arrow-layer"
private const val DIRECTION_ARROW_IMAGE_ID = "dhruva-direction-arrow"
private const val ROUTE_SOURCE_ID = "dhruva-route-source"
private const val ROUTE_LAYER_ID = "dhruva-route-layer"
private const val CONFIDENCE_SOURCE_ID = "dhruva-confidence-source"
private const val CONFIDENCE_LAYER_ID = "dhruva-confidence-layer"
private const val SEARCH_DEBOUNCE_MS = 180L
private const val DISPLAY_STOPPED_BELOW_MS = 0.7
private const val FREE_ROAM_SNAP_MIN_SPEED_MS = 3.0 // ~11 km/h
private const val BUILDINGS_3D_LAYER_ID = "dhruva-3d-buildings"
private const val POSITION_DOT_RADIUS = 8f
private const val DEFAULT_ZOOM = 17.0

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
private const val DESTINATION_SOURCE_ID = "dhruva-destination-source"
private const val DESTINATION_LAYER_ID = "dhruva-destination-layer"

// How often on-screen road geometry is re-read for road snapping
// (startRoadQueryLoop picks the road layers from the loaded style).
private const val ROAD_QUERY_INTERVAL_MS = 3000L

// Road constraint during dead reckoning (see constrainToRoad).
private const val GPS_FRESH_FOR_SNAP_S = 3.0 // TrackingService's FRESH_GPS_FIX_S
private const val ROAD_CONSTRAINT_MIN_SPEED_MS = 5.0
private const val ROAD_CONSTRAINT_MAX_ANGLE_DEG = 25.0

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
    private var bindingRequested = false
    private var trackingRequested = false
    private var observeJob: Job? = null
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

    // Display-only road-snapping state (port of App.tsx's nearbyRoadLines/
    // lastRouteSegmentRef/wasSnappedRef/wasSnappedToRoadRef) — never
    // mutates the actual fusion filter, only what's rendered.
    private var nearbyRoads: List<RoadLine> = emptyList()
    private var loggedRoadClasses = false
    private var lastRouteSegmentHint: Int? = null
    private var wasSnappedToRoute = false
    private var freeRoamSnapping = false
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
    private var calibrationHintShown = false // figure-8 hint once per session
    private var activeCategory: PlaceCategory? = null // category chip results showing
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

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as TrackingService.LocalBinder
            trackingService = binder.getService()
            bound = true
            trackingService?.setUiVisible(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
            observeState()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            observeJob?.cancel()
            observeJob = null
            trackingService = null
            bound = false
            bindingRequested = false
        }
    }

    private val requestPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val fineOrCoarseGranted = results[android.Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[android.Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fineOrCoarseGranted) {
            startAndBindTrackingService()
        } else {
            android.widget.Toast.makeText(this, "Location permission denied", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private val voiceSearchLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val spoken = result.data
            ?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: return@registerForActivityResult
        setSearchTextSilently(spoken)
        binding.searchInput.setSelection(spoken.length)
        runSearch(spoken)
    }

    /** Android's own speech recognizer (no RECORD_AUDIO permission needed —
     * the system UI does the recording), in the app's current language. */
    private fun startVoiceSearch() {
        val languageTag = when (val code = viewModel.uiState.value.languageCode) {
            "en" -> "en-IN"
            else -> "$code-IN"
        }
        val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_search_prompt))
        }
        try {
            voiceSearchLauncher.launch(intent)
        } catch (e: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(this, R.string.voice_unavailable, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Crash reporting (see CrashReport): two crashed launches in a row
        // open the report screen instead — no map, no tracking — so the
        // tester can share why.
        // Read on every onCreate (the screen is recreated right after start
        // to apply theme/language); only a real launch counts toward safe mode.
        val crashReport = CrashReport.pendingReport(this)
        if (savedInstanceState == null) {
            val safeMode = CrashReport.onLaunch(this)
            if (safeMode) {
                startActivity(
                    Intent(this, CrashReportActivity::class.java)
                        .putExtra(CrashReportActivity.EXTRA_REPORT, crashReport ?: "The app closed twice right after starting, but Android recorded no details."),
                )
                finish()
                return
            }
            android.os.Handler(mainLooper).postDelayed({ CrashReport.markCleanLaunch(this) }, CrashReport.CLEAN_AFTER_MS)
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Send any finished drive recordings that never reached the team Drive.
        DriveUpload.enqueuePending(applicationContext)
        // One earlier crash (app still starts): offer the report once.
        crashReport?.let { report ->
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.crash_title)
                .setMessage(R.string.crash_info)
                .setNegativeButton(android.R.string.cancel) { _, _ -> CrashReport.acknowledge(this) }
                .setPositiveButton(R.string.crash_share) { _, _ ->
                    CrashReport.acknowledge(this)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "DHRUVA crash report")
                        putExtra(Intent.EXTRA_TEXT, report.take(60_000))
                    }
                    startActivity(Intent.createChooser(send, getString(R.string.crash_share)))
                }
                .show()
        }
        applyStatusBarInsets()

        binding.mapView.onCreate(savedInstanceState)
        binding.mapView.getMapAsync { map ->
            maplibreMap = map
            map.uiSettings.compassGravity = android.view.Gravity.TOP or android.view.Gravity.END
            repositionCompass()

            val isDark = viewModel.uiState.value.isDarkMode
            val mapStyleUrl = if (isDark) "https://tiles.openfreemap.org/styles/dark" else "https://tiles.openfreemap.org/styles/positron"
            
            map.setStyle(Style.Builder().fromUri(mapStyleUrl)) { style ->
                if (isDark) {
                        val buildingsLayer = FillLayer("dhruva-2d-buildings-dark", "openmaptiles")
                            .withSourceLayer("building")
                            .withProperties(
                                PropertyFactory.fillColor("#334155"),
                                PropertyFactory.fillOpacity(0.9f)
                            )
                        buildingsLayer.minZoom = 13f
                        style.addLayer(buildingsLayer)
                }
                // Before setUpPositionLayer so the route line, imagery and
                // position arrow all draw above the extruded buildings.
                setUp3DBuildings(style, isDark)
                setUpPositionLayer(style)
                styleReady = true
                // The (persisted) map mode may have arrived before the style
                // finished loading, when applyMapImagery had nothing to show.
                applyMapImagery(viewModel.uiState.value)
            }
            setUpManualOriginBootstrap(map)
            setUpCameraFollowTracking(map)
            startRoadQueryLoop(map)
        }

        binding.topBarContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> repositionCompass() }
        setUpDrawer()
        setUpSearch()
        setUpRouteSheet()
        setUpRoutePreview()
        setUpOfflinePackButton()
        setUpDriverCardActions()
        setUpRecenterButton()
        requestLocationPermissionsAndStart()
        // Only on a real launch: switching theme/language recreates the
        // activity (savedInstanceState != null) and replayed the splash.
        if (savedInstanceState == null) {
            playSplashAnimation()
        } else {
            binding.splashOverlay.visibility = android.view.View.GONE
            showOfflinePackButtonIfIdle()
        }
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
        // Start fully opaque (fading the overlay in let the map flash
        // through first); only the logo animates in.
        overlay.visibility = android.view.View.VISIBLE
        overlay.alpha = 1f
        binding.offlinePackButtonCard.visibility = android.view.View.GONE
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
                            // Offline-pack button only once the splash is gone.
                            showOfflinePackButtonIfIdle()
                        }
                        .start()
                }, 1800)
            }
            .start()
    }

    /** Google-Maps-style 3D buildings from zoom 15, using the vector tiles'
     * own building heights (15 m where a building has none). */
    private fun setUp3DBuildings(style: Style, isDark: Boolean) {
        if (style.getLayer(BUILDINGS_3D_LAYER_ID) != null || style.getSource("openmaptiles") == null) return
        val layer = FillExtrusionLayer(BUILDINGS_3D_LAYER_ID, "openmaptiles")
        layer.sourceLayer = "building"
        layer.minZoom = 15f
        layer.setProperties(
            PropertyFactory.fillExtrusionColor(if (isDark) "#2D3748" else "#D1D5DB"),
            PropertyFactory.fillExtrusionHeight(Expression.coalesce(Expression.get("render_height"), Expression.literal(15f))),
            PropertyFactory.fillExtrusionBase(Expression.coalesce(Expression.get("render_min_height"), Expression.literal(0f))),
            PropertyFactory.fillExtrusionOpacity(0.85f),
        )
        style.addLayer(layer)
    }

    /** Keep the map compass just below whatever the top overlay currently
     * is (search bar + chips + driver card, or the turn banner while
     * navigating) instead of a fixed margin that goes stale. */
    private fun repositionCompass() {
        binding.topBarContainer.post {
            val density = resources.displayMetrics.density
            maplibreMap?.uiSettings?.setCompassMargins(
                0,
                binding.topBarContainer.bottom + (12 * density).toInt(),
                (20 * density).toInt(),
                0,
            )
        }
    }

    /** Offline-pack button: only on the plain map screen, never over the
     * splash, search, route preview or active navigation. */
    private fun showOfflinePackButtonIfIdle() {
        val idle = activeRoute == null && previewDestination == null && !inSearchMode &&
            binding.splashOverlay.visibility != android.view.View.VISIBLE
        if (idle) binding.offlinePackButtonCard.visibility = android.view.View.VISIBLE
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
        val toggle = {
            showDiagnostics = !showDiagnostics
            binding.diagnosticsPanel.visibility = if (showDiagnostics) android.view.View.VISIBLE else android.view.View.GONE
        }
        binding.headingText.setOnClickListener { toggle() }
        binding.shareLocationButton.setOnClickListener { shareCurrentLocation() }
    }

    /** Recording name chosen in the dialog, waiting for the screen-capture
     * consent result. */
    private var pendingRecordingBase: String? = null
    private var pendingAutoTests = true

    private val screenCaptureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val base = pendingRecordingBase ?: return@registerForActivityResult
        pendingRecordingBase = null
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val video = java.io.File(recordingsDir(this), "$base.mp4")
            val intent = Intent(this, ScreenRecordService::class.java)
                .setAction(ScreenRecordService.ACTION_START)
                .putExtra(ScreenRecordService.EXTRA_RESULT_CODE, result.resultCode)
                .putExtra(ScreenRecordService.EXTRA_RESULT_DATA, data)
                .putExtra(ScreenRecordService.EXTRA_OUTPUT_PATH, video.absolutePath)
            ContextCompat.startForegroundService(this, intent)
        } else {
            android.widget.Toast.makeText(this, R.string.screen_record_declined, android.widget.Toast.LENGTH_LONG).show()
        }
        beginDriveRecording(base, pendingAutoTests)
    }

    private fun toggleDriveRecording() {
        val service = trackingService ?: return
        if (service.state.value.recording) {
            stopDriveRecording(service)
        } else {
            showRecordingNameDialog()
        }
    }

    /** Asks for the recording's name (used for the CSV and the video) and
     * whether to also record the screen as proof. */
    private fun showRecordingNameDialog() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val input = android.widget.EditText(this).apply {
            setText(defaultRecordingName())
            setSelectAllOnFocus(true)
            isSingleLine = true
            hint = getString(R.string.recording_name_hint)
        }
        val withVideo = android.widget.CheckBox(this).apply {
            text = getString(R.string.record_screen_too)
            isChecked = true
        }
        val withTests = android.widget.CheckBox(this).apply {
            text = getString(R.string.auto_gps_tests)
            isChecked = true
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
            addView(withVideo)
            addView(withTests)
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recording_name_title)
            .setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.start_recording) { _, _ ->
                val base = uniqueRecordingBase(recordingsDir(this), sanitizeRecordingName(input.text?.toString()))
                if (withVideo.isChecked) {
                    pendingRecordingBase = base
                    pendingAutoTests = withTests.isChecked
                    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                    screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
                } else {
                    beginDriveRecording(base, withTests.isChecked)
                }
            }
            .show()
    }

    private fun beginDriveRecording(base: String, autoTests: Boolean) {
        val service = trackingService ?: return
        val name = service.startRecording(base, autoTests)
        val msg = if (name != null) getString(R.string.recording_started, name) else getString(R.string.recording_failed)
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
        // Keep the screen on while recording: a dozing phone throttles
        // sensors and GPS, which would spoil the test data.
        if (name != null) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun stopDriveRecording(service: TrackingService) {
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // The video service finishes the MP4 and queues its own upload.
        if (ScreenRecordService.isRecording) {
            startService(Intent(this, ScreenRecordService::class.java).setAction(ScreenRecordService.ACTION_STOP))
        }
        val file = service.stopRecording() ?: return
        if (DriveUpload.isConfigured()) {
            DriveUpload.enqueue(applicationContext, file, DriveUpload.KIND_CSV)
            android.widget.Toast.makeText(this, getString(R.string.recording_uploading, file.nameWithoutExtension), android.widget.Toast.LENGTH_LONG).show()
        } else {
            // No team upload address in this build. Deliberately NOT the Drive
            // app's own upload screen: that saved testers' drives into their
            // own Drive accounts instead of the team's. The files stay on the
            // phone and go up automatically once a team build is installed.
            android.widget.Toast.makeText(this, getString(R.string.recording_saved_no_upload, file.name), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private var shownBlackoutResults = 0
    private var lastTestRunning = false

    private fun renderRecordingStatus(s: DhruvaFusionState) {
        if (s.blackoutResults.size > shownBlackoutResults) {
            android.widget.Toast.makeText(this, s.blackoutResults.last(), android.widget.Toast.LENGTH_LONG).show()
        }
        shownBlackoutResults = s.blackoutResults.size
        if (!s.recording) {
            binding.recordingStatus.visibility = android.view.View.GONE
            return
        }
        val now = System.currentTimeMillis()
        fun mmss(ms: Long): String {
            val sec = (ms.coerceAtLeast(0) / 1000).toInt()
            return "%d:%02d".format(sec / 60, sec % 60)
        }
        binding.recordingStatus.visibility = android.view.View.VISIBLE
        binding.recordingStatus.text = buildString {
            append("● REC ").append(mmss(now - s.recordingStartedAtMs))
            when {
                s.testBlackoutEndsAtMs != 0L ->
                    append(" · GPS OFF test: ").append(mmss(s.testBlackoutEndsAtMs - now)).append(" left")
                s.nextTestBlackoutAtMs == Long.MAX_VALUE -> append(" · GPS tests off")
                s.nextTestBlackoutAtMs > now ->
                    append(" · next GPS test in ").append(mmss(s.nextTestBlackoutAtMs - now))
                else -> append(" · GPS test starts when driving")
            }
            s.blackoutResults.lastOrNull()?.let { append("\n").append(it) }
        }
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
                    // Road layers of whatever style is loaded: the ids differ per
                    // style (liberty "road_minor", positron/dark "highway_minor"), and a
                    // hard-coded liberty list matched nothing once the app switched
                    // to positron/dark — road snapping silently never ran.
                    val roadLayerIds = style.layers
                        .filterIsInstance<org.maplibre.android.style.layers.LineLayer>()
                        .filter { it.sourceLayer == "transportation" }
                        .map { it.id }
                        .toTypedArray()
                    val features = if (roadLayerIds.isEmpty()) {
                        emptyList()
                    } else {
                        runCatching { map.queryRenderedFeatures(viewport, *roadLayerIds) }
                            .onFailure { android.util.Log.w("RoadMatch", "road query failed", it) }
                            .getOrDefault(emptyList())
                    }
                    nearbyRoads = features.mapNotNull { feature ->
                        // Road class ("motorway", "service", ...) from the vector tile, so a
                        // car on a highway is not matched to the lane beside it.
                        val tileClass = runCatching { feature.getStringProperty("class") }.getOrNull()
                        if (RoadClass.isNotARoad(tileClass)) return@mapNotNull null // rail, ferry, ...
                        val roadClass = RoadClass.fromTileClass(tileClass)
                        when (val geometry = feature.geometry()) {
                            is LineString -> listOf(RoadLine(geometry.coordinates().map { it.longitude() to it.latitude() }, roadClass))
                            is MultiLineString -> geometry.lineStrings().map { line ->
                                RoadLine(line.coordinates().map { it.longitude() to it.latitude() }, roadClass)
                            }
                            else -> null
                        }
                    }.flatten()
                    if (!loggedRoadClasses && nearbyRoads.isNotEmpty()) {
                        loggedRoadClasses = true
                        android.util.Log.i("RoadMatch", "road classes on screen: " + nearbyRoads.groupingBy { it.roadClass }.eachCount())
                    }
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
    private fun computeDisplayLatLon(fusedLatLon: LatLon, s: DhruvaFusionState): LatLon {
        val speedMs = s.fused?.v
        // Without a fresh fix the position is dead-reckoned: its error is the
        // confidence radius, so the matcher must look (and forgive) that far.
        val deadReckoning = (s.gnssAgeSec ?: 0.0) >= GPS_FRESH_FOR_SNAP_S
        val sigmaM = max(15.0, s.uncertaintyM ?: 15.0)
        val route = activeRoute
        if (route != null) {
            val base = if (wasSnappedToRoute) 60.0 else 35.0
            val threshold = if (deadReckoning) max(base, min(3 * sigmaM, 150.0)) else base
            val snapped = snapToRoute(fusedLatLon, route.coordinates, threshold, lastRouteSegmentHint)
            return if (snapped != null) {
                lastRouteSegmentHint = snapped.segmentIndex
                wasSnappedToRoute = true
                val a = route.coordinates.getOrNull(snapped.segmentIndex)
                val b = route.coordinates.getOrNull(snapped.segmentIndex + 1)
                if (deadReckoning && a != null && b != null) {
                    constrainToRoad(LatLon(snapped.lat, snapped.lon), calculateBearing(a.second, a.first, b.second, b.first), s)
                }
                LatLon(snapped.lat, snapped.lon)
            } else {
                wasSnappedToRoute = false
                fusedLatLon
            }
        }
        // Free roam: only snap to a road while actually moving like a
        // vehicle. Standing or walking (e.g. indoors at home) it pulled the
        // marker off the building onto the nearest street.
        if ((speedMs ?: 0.0) < FREE_ROAM_SNAP_MIN_SPEED_MS) {
            if (freeRoamSnapping) {
                freeRoamSnapping = false
                hmmMapMatcher.reset() // stale trellis once we stop matching
            }
            return fusedLatLon
        }
        freeRoamSnapping = true
        val context = MatchContext(
            speedMs = speedMs ?: 0.0,
            headingDeg = s.headingDeg,
            searchRadiusM = if (deadReckoning) min(max(50.0, 3 * sigmaM), 150.0) else 50.0,
            positionSigmaM = sigmaM,
        )
        val match = hmmMapMatcher.matchRoad(fusedLatLon, nearbyRoads, context) ?: return fusedLatLon
        if (deadReckoning && match.roadClass.rank <= 2) constrainToRoad(match.point, match.bearingDeg, s)
        return match.point
    }

    /** Dead reckoning on a confidently matched major road (or the route):
     * tell the tracker, which pulls its sideways error and heading onto the
     * road — the vehicle cannot be beside a highway it is driving on. Only
     * when the road runs the way the vehicle is heading. */
    private fun constrainToRoad(point: LatLon, roadBearingDeg: Double, s: DhruvaFusionState) {
        val heading = s.headingDeg ?: return
        if ((s.fused?.v ?: 0.0) < ROAD_CONSTRAINT_MIN_SPEED_MS) return
        if (headingToRoadDeg(heading, roadBearingDeg) > ROAD_CONSTRAINT_MAX_ANGLE_DEG) return
        trackingService?.applyRoadConstraint(point, roadBearingDeg)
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
        binding.offlinePackButtonCard.setOnClickListener {
            val center = trackingService?.state?.value?.fusedLatLon
            android.util.Log.i("OfflinePackButton", "clicked, center=$center")
            if (center != null) {
                offlinePackRepository.download(center)
            }
        }
        lifecycleScope.launch {
            offlinePackRepository.state.collect { packState ->
                binding.offlinePackButton.text = when (packState) {
                    is OfflinePackUiState.Idle -> {
                        binding.offlinePackProgressFill.animate().scaleX(0f).setDuration(200).start()
                        getString(R.string.download_offline_map)
                    }
                    is OfflinePackUiState.Downloading -> {
                        binding.offlinePackProgressFill.animate().scaleX(packState.percentage.toFloat() / 100f).setDuration(200).start()
                        getString(R.string.downloading) + " ${packState.percentage.toInt()}% (${packState.tileCount} ${getString(R.string.tiles)})"
                    }
                    is OfflinePackUiState.Complete -> {
                        binding.offlinePackProgressFill.animate().scaleX(1f).setDuration(200).start()
                        getString(R.string.offline_ready) + " (${packState.tileCount} ${getString(R.string.tiles)}) — ${getString(R.string.tap_to_redownload)}"
                    }
                    is OfflinePackUiState.Error -> {
                        binding.offlinePackProgressFill.animate().scaleX(0f).setDuration(200).start()
                        "${getString(R.string.download_failed)} — ${getString(R.string.tap_to_retry)}"
                    }
                }
            }
        }
    }

    /** Debounced destination search (Nominatim via searchDestinations),
     * shown in the full-screen search panel. */
    private fun setUpSearch() {
        binding.searchResultsList.layoutManager = LinearLayoutManager(this)
        binding.searchResultsList.adapter = searchAdapter
        binding.voiceSearchButton.setOnClickListener {
            if (!searchAllowedOrWarn()) return@setOnClickListener
            if (!inSearchMode) enterSearchMode()
            startVoiceSearch()
        }
        onBackPressedDispatcher.addCallback(this, searchBackCallback)

        binding.searchInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus && !inSearchMode && searchAllowedOrWarn()) enterSearchMode()
        }
        binding.searchInput.setOnClickListener { if (!inSearchMode && searchAllowedOrWarn()) enterSearchMode() }

        binding.chipPetrol.setOnClickListener { runCategorySearch(PlaceCategory.PETROL, R.string.category_petrol, R.drawable.ic_gas_station) }
        binding.chipRestaurants.setOnClickListener { runCategorySearch(PlaceCategory.RESTAURANT, R.string.category_restaurants, R.drawable.ic_restaurant) }
        binding.chipHospitals.setOnClickListener { runCategorySearch(PlaceCategory.HOSPITAL, R.string.category_hospitals, R.drawable.ic_hospital) }
        binding.chipAtms.setOnClickListener { runCategorySearch(PlaceCategory.ATM, R.string.category_atms, R.drawable.ic_atm) }
        // Directions (Google Maps' teal button): choose a destination, which
        // then opens the route preview with travel modes.
        binding.directionsFab.setOnClickListener {
            if (searchAllowedOrWarn()) binding.searchInput.requestFocus()
        }

        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchDebounceRunnable?.let { searchDebounceHandler.removeCallbacks(it) }
                val query = s?.toString() ?: ""
                if (query.isNotBlank()) activeCategory = null // typing replaces chip results
                val runnable = Runnable {
                    if (query.isBlank()) { if (activeCategory == null) showRecentsOrNearby() } else runSearch(query)
                }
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

    private fun currentSearchText(): String = binding.searchInput.text?.toString() ?: ""

    /** Category chip tapped: open the search panel with the nearest places
     * of that type (TomTom category IDs, see PlaceCategory). */
    private fun runCategorySearch(category: PlaceCategory, labelRes: Int, iconRes: Int) {
        if (!searchAllowedOrWarn()) return
        activeCategory = category
        if (!inSearchMode) enterSearchMode(showDefaultList = false)
        hideKeyboard()
        binding.searchSectionLabel.visibility = android.view.View.VISIBLE
        binding.searchSectionLabel.setText(labelRes)
        searchAdapter.submitList(emptyList())
        val current = trackingService?.state?.value?.fusedLatLon ?: return
        lifecycleScope.launch {
            val places = searchNearbyPois(current.lat, current.lon, category, radiusM = 5000, limit = 15) ?: emptyList()
            if (!inSearchMode || activeCategory != category || currentSearchText().isNotBlank()) return@launch
            searchAdapter.submitList(places, iconRes, current)
        }
    }

    /** Search needs the network; when offline, explain instead of opening
     * an empty panel. */
    private fun searchAllowedOrWarn(): Boolean {
        if (viewModel.uiState.value.isOnline) return true
        binding.searchInput.clearFocus()
        hideKeyboard()
        android.widget.Toast.makeText(this, R.string.search_offline_toast, android.widget.Toast.LENGTH_SHORT).show()
        return false
    }

    private fun runSearch(query: String) {
        if (!inSearchMode) return
        val current = trackingService?.state?.value?.fusedLatLon
        lifecycleScope.launch {
            val results = searchDestinations(query, current?.lat, current?.lon)
            // Drop responses that arrive after the panel closed or the text moved on.
            if (!inSearchMode || currentSearchText().trim() != query.trim()) return@launch
            binding.searchSectionLabel.visibility = android.view.View.GONE
            searchAdapter.submitList(results, R.drawable.ic_place, current)
        }
    }

    /** Empty query: recent picks first (like Google Maps); with no history
     * yet, real nearby places instead of hard-coded suggestions. */
    private fun showRecentsOrNearby() {
        if (activeCategory != null) return
        if (!inSearchMode) return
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

    private fun enterSearchMode(showDefaultList: Boolean = true) {
        inSearchMode = true
        searchBackCallback.isEnabled = true
        binding.searchPanel.visibility = android.view.View.VISIBLE
        binding.categoryChipScroll.visibility = android.view.View.GONE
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
        if (!showDefaultList) return
        if (currentSearchText().isBlank()) showRecentsOrNearby() else runSearch(currentSearchText())
    }

    private fun exitSearchMode() {
        inSearchMode = false
        activeCategory = null
        searchBackCallback.isEnabled = false
        searchDebounceRunnable?.let { searchDebounceHandler.removeCallbacks(it) }
        hideKeyboard()
        binding.searchPanel.visibility = android.view.View.GONE
        if (activeRoute == null) binding.categoryChipScroll.visibility = android.view.View.VISIBLE
        binding.driverCard.visibility = android.view.View.VISIBLE
        binding.diagnosticsPanel.visibility = if (showDiagnostics) android.view.View.VISIBLE else android.view.View.GONE
        binding.mapFabColumn.visibility = android.view.View.VISIBLE
        if (activeRoute != null) {
            binding.routeSheet.visibility = android.view.View.VISIBLE
        } else {
            showOfflinePackButtonIfIdle()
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

    private fun onDestinationSelected(destination: Destination) {
        recentSearches.add(destination)
        exitSearchMode()
        setSearchTextSilently(destination.name)
        enterRoutePreview(destination)
    }

    private fun setUpRoutePreview() {
        onBackPressedDispatcher.addCallback(this, previewBackCallback)
        binding.directionsBackButton.setOnClickListener { exitRoutePreview() }
        binding.startNavigationButton.setOnClickListener { startNavigation() }
        binding.travelModeGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedMode = when (checkedIds.firstOrNull()) {
                R.id.modeTwoWheelerChip -> TravelMode.TWO_WHEELER
                R.id.modeWalkChip -> TravelMode.WALK
                else -> TravelMode.CAR
            }
            val route = previewRoutes[selectedMode]
            if (route != null) showPreviewRoute(route) else renderPreviewSheet()
        }
    }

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
        showOfflinePackButtonIfIdle()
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
        CarNavigationHub.setActiveRoute(route)
        voiceGuidance.startRoute(route.steps, route.destination.name)
        drawRoute(route)
        drawDestinationPin(route.destination)
        showRouteSheet(route)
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

    private fun drawRoute(route: RouteData) {
        val style = maplibreMap?.style ?: return
        val source = style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE_ID)
        val points = route.coordinates.map { (lon, lat) -> Point.fromLngLat(lon, lat) }
        source?.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(points)))
    }

    /** Port of App.tsx's destination pin Marker (🏁 bubble). */
    private fun drawDestinationPin(destination: Destination) {
        val style = maplibreMap?.style ?: return
        val source = style.getSourceAs<GeoJsonSource>(DESTINATION_SOURCE_ID)
        source?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(destination.lon, destination.lat)))
    }

    private fun showRouteSheet(route: RouteData) {
        binding.routeSheet.visibility = android.view.View.VISIBLE
        binding.routeDestinationName.text = route.destination.name
        binding.routeSummary.text = getString(R.string.distance_km, route.distanceKm) + " · " + formatDuration(route.durationMin)
        routeSheetBehavior.state = BottomSheetBehavior.STATE_COLLAPSED
        binding.offlinePackButtonCard.visibility = android.view.View.GONE
        // Navigation mode (Google Maps style): turn banner replaces the
        // search bar, the menu button becomes an exit, Back exits too.
        navigationBackCallback.isEnabled = true
        binding.menuButton.setImageResource(R.drawable.ic_close)
        binding.menuButton.contentDescription = getString(R.string.exit_navigation)
        binding.floatingSearchBar.visibility = android.view.View.GONE
        binding.categoryChipScroll.visibility = android.view.View.GONE
        binding.directionsFab.visibility = android.view.View.GONE
        binding.navManeuverBanner.visibility = android.view.View.VISIBLE
        binding.navManeuverDistance.text = ""
        binding.navManeuverInstruction.text = getString(R.string.proceed_to_route)
        binding.navManeuverIcon.setImageResource(R.drawable.ic_straight)
    }

    private fun setUpRouteSheet() {
        routeSheetBehavior = BottomSheetBehavior.from(binding.routeSheet)
        routeSheetBehavior.peekHeight = (180 * resources.displayMetrics.density).toInt()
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

    private fun stopActiveNavigation() {
        activeRoute = null
        lastRouteSegmentHint = null
        wasSnappedToRoute = false
        hmmMapMatcher.reset() // returning to free-roam HMM matching with a clean trellis
        trackingService?.activeRoutePolyline = null
        CarNavigationHub.setActiveRoute(null)
        voiceGuidance.stopRoute()
        binding.routeSheet.visibility = android.view.View.GONE
        navigationBackCallback.isEnabled = false
        binding.menuButton.setImageResource(R.drawable.ic_menu)
        binding.menuButton.contentDescription = getString(R.string.menu)
        binding.navManeuverBanner.visibility = android.view.View.GONE
        binding.floatingSearchBar.visibility = android.view.View.VISIBLE
        binding.categoryChipScroll.visibility = android.view.View.VISIBLE
        binding.directionsFab.visibility = android.view.View.VISIBLE
        showOfflinePackButtonIfIdle()
        clearRouteLine()
        clearDestinationPin()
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
            // Doubles as the search panel's back arrow while searching, and
            // as the exit (X) button while navigating.
            if (activeRoute != null && !inSearchMode) {
                stopActiveNavigation()
                setSearchTextSilently("")
            } else if (inSearchMode) {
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
            // Ignore the app syncing the toggle to the shown mode (e.g. forced
            // to Map while offline) — saving that would overwrite the user's
            // persisted Satellite/Terrain choice.
            if (mode != viewModel.uiState.value.mapViewMode) viewModel.setMapViewMode(mode)
        }

        // Explicit value, not a toggle: the switch is also set from state
        // (restored preference / offline), and a toggle would flip it back.
        drawer.trafficSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != viewModel.uiState.value.showTraffic) viewModel.setShowTraffic(isChecked)
        }

        drawer.languageRow.setOnClickListener { showLanguagePicker() }

        // Also sync route starts/stops triggered from the Android Auto car screen.
        lifecycleScope.launch {
            CarNavigationHub.activeRoute.collect { hubRoute ->
                if (hubRoute === activeRoute) return@collect
                if (hubRoute == null) {
                    if (activeRoute != null) {
                        stopActiveNavigation()
                        setSearchTextSilently("")
                    }
                } else {
                    hideRoutePreviewUi()
                    previewRoutes.clear()
                    activeRoute = hubRoute
                    lastRouteSegmentHint = null
                    wasSnappedToRoute = false
                    hmmMapMatcher.reset()
                    trackingService?.activeRoutePolyline = hubRoute.coordinates
                    voiceGuidance.startRoute(hubRoute.steps, hubRoute.destination.name)
                    drawRoute(hubRoute)
                    drawDestinationPin(hubRoute.destination)
                    showRouteSheet(hubRoute)
                    recenterOnUser()
                }
            }
        }

        lifecycleScope.launch {
            var lastAppliedLanguage: String? = null
            viewModel.uiState.collect { state ->
                AppCompatDelegate.setDefaultNightMode(
                    if (state.isDarkMode) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO,
                )
                drawer.trafficStatus.text = getString(if (state.showTraffic) R.string.on else R.string.off)
                // Keep the switch in sync with persisted/offline-forced state.
                if (drawer.trafficSwitch.isChecked != state.showTraffic) {
                    drawer.trafficSwitch.isChecked = state.showTraffic
                }
                drawer.languageValue.text = state.languageCode.uppercase()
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
                // Outside the change guard: TTS may not be ready on the first
                // emission, and setLanguage is a no-op until it is.
                voiceGuidance.setLanguage(state.languageCode)
                // Search needs the network (Nominatim/TomTom/Photon).
                binding.searchInput.hint = getString(if (state.isOnline) R.string.search_hint else R.string.search_offline_hint)
                binding.voiceSearchButton.alpha = if (state.isOnline) 1.0f else 0.4f
                if (!state.isOnline && inSearchMode) {
                    exitSearchMode()
                }
                applyMapImagery(state)
                applyThemeColors(state.isDarkMode, state.isOnline)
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

    /** Port of App.tsx's "LIGHT MODE OVERRIDES" style block — applied
     * programmatically rather than via Android's day/night resource
     * qualifiers, since these are custom-styled views, not standard
     * Material widgets that'd pick up a day/night theme automatically.
     * Real gap found live on a physical device: before this, toggling
     * "Light" in the sidebar changed the toggle's own checked state (and
     * AppCompatDelegate's night mode, which nothing here actually reads)
     * but left the header/driver card fully dark -- a visibly broken
     * toggle, not just an unimplemented one. */
    private fun applyThemeColors(isDarkMode: Boolean, isOnline: Boolean) {
        // No background here: menuButton sits inside the search-bar card and
        // keeps the ripple from activity_main.xml. The dark glass pill it
        // used to get was designed to float on the map and showed as a
        // dark blob on the (white, in light mode) search bar.
        binding.menuButton.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, R.color.text_primary),
        )

        binding.offlineStatusPill.setBackgroundResource(
            if (!isOnline) R.drawable.bg_offline_pill_warn else 0
        )
        binding.offlineStatusText.setTextColor(
            ContextCompat.getColor(
                this,
                if (!isOnline) R.color.status_warning else R.color.brand_cyan
            )
        )

        binding.driverCard.setCardBackgroundColor(
            ContextCompat.getColor(this, R.color.surface),
        )

        binding.speedBox.setBackgroundResource(R.drawable.bg_speed_box)
        // Contrasts with bg_speed_box in both themes (dark box + white text
        // in light mode, light box + dark text in dark mode).
        binding.speedNumber.setTextColor(
            ContextCompat.getColor(this, R.color.surface),
        )
        binding.statusBadgeText.setTextColor(
            ContextCompat.getColor(this, R.color.text_primary),
        )
        binding.headingText.setTextColor(
            ContextCompat.getColor(this, R.color.text_secondary),
        )

        val followingRecenter = isFollowingUser
        binding.recenterButton.setBackgroundResource(
            if (followingRecenter) R.drawable.bg_glass_pill_active else R.drawable.bg_glass_pill
        )
        binding.recenterButton.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(
                this,
                if (followingRecenter) R.color.brand_cyan else R.color.text_primary
            )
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
            val systemBars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            val statusBarHeight = systemBars.top
            val navBarHeight = systemBars.bottom
            // menuButton no longer gets its own inset here -- it's nested
            // inside topBarContainer's header row now (not a standalone
            // top-level FAB), so topBarContainer's own inset below already
            // covers it. A second topMargin applied directly to menuButton
            // while it's inside a 44dp-tall horizontal row pushed it well
            // below the row's visible bounds -- a real bug found live on
            // a physical device (the hamburger button was invisible).
            binding.topBarContainer.updateLayoutParams<android.view.ViewGroup.MarginLayoutParams> {
                topMargin = statusBarHeight + resources.getDimensionPixelSize(R.dimen.top_overlay_margin)
            }
            // The directions panel is edge-to-edge (its background fills
            // behind the status bar), so the inset goes on its content.
            binding.directionsPanelContent.setPadding(
                binding.directionsPanelContent.paddingLeft,
                statusBarHeight,
                binding.directionsPanelContent.paddingRight,
                binding.directionsPanelContent.paddingBottom,
            )
            binding.routePreviewSheet.setContentPadding(0, 0, 0, navBarHeight)
            // Keep the Exit button clear of the gesture/navigation bar.
            binding.routeSheet.setContentPadding(0, 0, 0, navBarHeight)
            // Search panel content starts below the floating search bar.
            val density = resources.displayMetrics.density
            binding.searchPanel.setPadding(
                0,
                statusBarHeight + resources.getDimensionPixelSize(R.dimen.top_overlay_margin) + (80 * density).toInt(),
                0,
                navBarHeight,
            )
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
            "en" to "🇬🇧/🇮🇳 English",
            "hi" to "🇮🇳 हिन्दी",
            "mr" to "🚩 मराठी",
            "gu" to "🇮🇳 ગુજરાતી",
            "ta" to "🇮🇳 தமிழ்",
            "te" to "🇮🇳 తెలుగు",
            "kn" to "🇮🇳 ಕನ್ನಡ",
            "bn" to "🇮🇳 বাংলা",
            "pa" to "🇮🇳 ਪੰਜਾਬੀ",
        )
        
        val bottomSheetDialog = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val context = this
        val gridLayout = android.widget.GridLayout(context).apply {
            columnCount = 2
            rowCount = (languages.size + 1) / 2
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(32, 32, 32, 32)
        }

        languages.forEach { (code, label) ->
            val card = com.google.android.material.card.MaterialCardView(context).apply {
                radius = 24f
                cardElevation = 4f
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.surface))
                layoutParams = android.widget.GridLayout.LayoutParams().apply {
                    width = 0
                    height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                    columnSpec = android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
                    setMargins(16, 16, 16, 16)
                }
                setOnClickListener {
                    viewModel.setLanguageCode(code)
                    bottomSheetDialog.dismiss()
                }
            }
            val textView = android.widget.TextView(context).apply {
                text = label
                textSize = 18f
                gravity = android.view.Gravity.CENTER
                setPadding(24, 32, 24, 32)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            }
            card.addView(textView)
            gridLayout.addView(card)
        }

        val container = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.background_primary))
            
            val title = android.widget.TextView(context).apply {
                text = getString(R.string.language)
                textSize = 22f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setPadding(48, 48, 48, 16)
            }
            addView(title)
            addView(gridLayout)
        }

        bottomSheetDialog.setContentView(container)
        bottomSheetDialog.show()
    }

    private fun setUpPositionLayer(style: Style) {
        // Online-only imagery overlays first (base vector style stays
        // underneath; satellite/terrain replace what's visible on top of
        // it, traffic goes above those but below the route/position so
        // the route line and marker are never hidden under it). Created
        // once here with visibility=none; applyMapImagery() toggles
        // visibility per uiState rather than adding/removing the
        // source/layer repeatedly.
        // Max zoom = last zoom with real Esri tiles (checked for Pune
        // 2026-09-27): beyond it Esri serves a grey "Map data not yet
        // available" placeholder, so MapLibre must over-zoom the last real
        // level instead of requesting those.
        style.addSource(
            RasterSource(SATELLITE_SOURCE_ID, TileSet("2.1.0", SATELLITE_TILE_URL).apply { maxZoom = 19f }, 256),
        )
        style.addLayer(RasterLayer(SATELLITE_LAYER_ID, SATELLITE_SOURCE_ID).withProperties(PropertyFactory.visibility("none")))

        style.addSource(
            RasterSource(TERRAIN_SOURCE_ID, TileSet("2.1.0", TERRAIN_TILE_URL).apply { maxZoom = 16f }, 256),
        )
        style.addLayer(RasterLayer(TERRAIN_LAYER_ID, TERRAIN_SOURCE_ID).withProperties(PropertyFactory.visibility("none")))

        val trafficTileUrl = "https://api.tomtom.com/traffic/map/4/tile/flow/relative0/{z}/{x}/{y}.png?key=$TOMTOM_API_KEY"
        style.addSource(RasterSource(TRAFFIC_SOURCE_ID, TileSet("2.1.0", trafficTileUrl), 256))
        style.addLayer(
            RasterLayer(TRAFFIC_LAYER_ID, TRAFFIC_SOURCE_ID).withProperties(
                PropertyFactory.visibility("none"),
                PropertyFactory.rasterOpacity(0.75f),
            ),
        )

        // Route outline (casing)
        style.addSource(GeoJsonSource(ROUTE_SOURCE_ID))
        style.addLayer(
            LineLayer(ROUTE_LAYER_ID + "_outline", ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor("#2A56C6"), // Darker blue outline
                PropertyFactory.lineWidth(8f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            ),
        )
        // Route inner line
        style.addLayer(
            LineLayer(ROUTE_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor("#4285F4"), // Google Maps Blue
                PropertyFactory.lineWidth(5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            ),
        )

        // Destination pin — port of App.tsx's destination Marker.
        style.addSource(GeoJsonSource(DESTINATION_SOURCE_ID))
        style.addImage(
            "dhruva-destination-pin",
            drawableToBitmap(ContextCompat.getDrawable(this, R.drawable.ic_destination_pin)!!),
        )
        style.addLayer(
            SymbolLayer(DESTINATION_LAYER_ID, DESTINATION_SOURCE_ID).withProperties(
                PropertyFactory.iconImage("dhruva-destination-pin"),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(true),
            ),
        )

        // Confidence radius — a real geographic circle (GeoJSON polygon)
        // sized directly from the UKF's own covariance (uncertaintyM), not
        // a fixed-pixel icon. Port of App.tsx's makeConfidenceCirclePolygon
        // + dhruvaConfidenceFill layer — this is one of the app's
        // highest-judge-visibility features per DHRUVA_MASTER_KOTLIN.md §9, and
        // was missing entirely from the Kotlin rewrite until this pass.
        style.addSource(GeoJsonSource(CONFIDENCE_SOURCE_ID))
        style.addLayer(
            FillLayer(CONFIDENCE_LAYER_ID, CONFIDENCE_SOURCE_ID).withProperties(
                PropertyFactory.fillColor("#00D9FF"),
                PropertyFactory.fillOpacity(0.15f),
            ),
        )

        style.addSource(GeoJsonSource(POSITION_SOURCE_ID))
        // Blue circle underneath the white location triangle
        style.addLayer(
            CircleLayer(POSITION_HALO_LAYER_ID, POSITION_SOURCE_ID).withProperties(
                PropertyFactory.circleRadius(POSITION_DOT_RADIUS * 2.5f),
                PropertyFactory.circleColor("#1A73E8"), // Blue
                PropertyFactory.circleOpacity(1.0f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(2f),
            ),
        )
        // User Location Indicator: Isosceles Triangle, rotated to true heading.
        // "map" alignment means icon-rotate is a compass bearing that
        // MapLibre itself keeps correctly oriented as the camera/course-up
        // bearing changes -- NOT "viewport" with no iconRotate, which was
        // tried here and silently freezes the arrow pointing straight up on
        // screen regardless of actual device heading the instant the camera
        // isn't perfectly course-up-following (manual pan, or before the
        // first fix) -- exactly the "compass looks wrong" symptom.
        style.addImage(DIRECTION_ARROW_IMAGE_ID, drawableToBitmap(ContextCompat.getDrawable(this, R.drawable.ic_isosceles_triangle)!!))
        style.addLayer(
            SymbolLayer(POSITION_ARROW_LAYER_ID, POSITION_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(DIRECTION_ARROW_IMAGE_ID),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconRotate(Expression.get("heading")),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconSize(0.7f),
                PropertyFactory.iconOpacity(1.0f), // Triangle is always solid
            )
        )
    }

    /** Port of App.tsx's makeConfidenceCirclePolygon: a real geographic
     * circle (GeoJSON Polygon, not a fixed-pixel icon) of radiusMetres
     * around center, using the same small-area equirectangular
     * approximation as localXYToLatLon. Good enough for confidence radii
     * of tens to low-hundreds of metres; not geodesically exact for
     * anything larger. */
    private fun buildConfidenceCirclePolygon(center: LatLon, radiusMetres: Double, numPoints: Int = 48): Polygon {
        val coords = (0..numPoints).map { i ->
            val angle = (i.toDouble() / numPoints) * 2 * Math.PI
            val dx = radiusMetres * Math.cos(angle)
            val dy = radiusMetres * Math.sin(angle)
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
        trackingRequested = true
        bindingRequested = true
        val intent = Intent(this, TrackingService::class.java)
        ContextCompat.startForegroundService(this, intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    private fun observeState() {
        observeJob?.cancel()
        observeJob = lifecycleScope.launch {
            trackingService?.state?.collect { s ->
                if (s.trackingStopped) {
                    if (bound) {
                        unbindService(connection)
                        bound = false
                    }
                    bindingRequested = false
                    trackingService = null
                    return@collect
                }
                renderDiagnosticsPanel(s)
                renderDriverCard(s)
                renderMapPosition(s)
                renderNoGpsPrompt(s)
                renderRecordingStatus(s)
            }
        }
    }

    private fun renderNoGpsPrompt(s: DhruvaFusionState) {
        binding.noGpsPromptCard.visibility =
            if (s.gpsNeverFixedTimeout && s.fusedLatLon == null) android.view.View.VISIBLE else android.view.View.GONE
    }

    /** Port of App.tsx's SensorHud — full raw diagnostics, only rendered
     * (and only visible) while showDiagnostics is toggled on. */
    private fun renderDiagnosticsPanel(s: DhruvaFusionState) {
        if (!showDiagnostics) return
        val fused = s.fused
        binding.diagnosticsPanel.text = buildString {
            appendLine(getString(R.string.diagnostics_title))
            appendLine("mode: ${s.navigationMode} | src: ${s.activeVelocitySource}")
            appendLine("gnss: ${s.gpsStatus} | reliable=${s.gnssReliable} | age=${s.gnssAgeSec?.let { "%.1f".format(it) }}s")
            appendLine("androidAuto: ${s.androidAutoConnectionState} | session=${s.carAppSessionActive}")
            appendLine("carSpeedPerm: ${s.carSpeedPermissionState} | avail=${s.vehicleSpeedAvailability}")
            appendLine("rawCarSpeed: ${s.rawVehicleSignedSpeedKmh?.let { "%.1f".format(it) } ?: "—"} km/h | age=${s.vehicleSpeedAgeMs?.let { "${it}ms" } ?: "—"}")
            appendLine("gnssSpeed: ${s.gnssSpeedKmh?.let { "%.1f".format(it) } ?: "—"} km/h | phoneEst: ${s.phoneEstimatedSpeedKmh?.let { "%.1f".format(it) } ?: "—"} km/h")
            appendLine("ukfV: ${fused?.v?.let { "%.2f".format(it) } ?: "—"} m/s (${fused?.v?.let { "%.1f".format(it * 3.6) } ?: "—"} km/h) | b=${fused?.b?.let { "%.2f".format(it) } ?: "—"}")
            appendLine("posUnc: ${s.uncertaintyM?.let { "%.1f".format(it) }}m (ukf=${s.ukfPositionUncertaintyM?.let { "%.1f".format(it) }}m) | hdgUnc: ${s.headingUncertaintyDeg?.let { "%.1f".format(it) }}°")
            appendLine("heading: ${s.headingDeg?.let { "%.1f".format(it) }}° | gyro=${s.hasGyroscope} | inertial=${s.isInertialOnly}")
            appendLine("reason: ${s.fallbackReason}${s.vehicleSpeedError?.let { " | err=$it" } ?: ""}")
            appendLine("modelStatus: ${s.modelStatus}")
            appendLine("fusedLatLon: ${s.fusedLatLon?.let { "%.6f, %.6f".format(it.lat, it.lon) }}")
        }
    }

    /** Compass bearing -> 8-point cardinal, port of LanguageContext.tsx's
     * cardinalDirection (index via `((x % n) + n) % n` for negative-safety,
     * though Kotlin's Double.mod already behaves that way). */
    private fun cardinalDirection(deg: Double?): String {
        if (deg == null) return "—"
        val cardinals = resources.getStringArray(R.array.cardinal_directions)
        val index = ((Math.round(deg / 45.0) % 8 + 8) % 8).toInt()
        return cardinals.getOrElse(index) { "—" }
    }

    /** Port of App.tsx's DriverTopCard — the persistent, always-visible
     * speed/status/heading summary (distinct from the toggleable
     * diagnostics panel above). */
    private fun renderDriverCard(s: DhruvaFusionState) {
        val fused = s.fused
        // Display only (the fusion filter is untouched): a still phone's
        // fused speed jitters around 0.3-0.8 m/s, which showed as
        // "Driving 1-3 km/h". Below 2.5 km/h (under walking pace) show 0.
        // The speed the tracker actually uses: the live GPS (Doppler) speed
        // while GPS works, the held speed without it. The filter's own
        // speed trails GPS by up to ~20% while accelerating (a tester's
        // bike at a GPS-measured 50 km/h showed ~40), so it is only the
        // fallback before the first reading.
        val speedMs = s.modelVelocityKmh?.let { it / 3.6 } ?: fused?.v
        val isStationary = speedMs == null || speedMs < DISPLAY_STOPPED_BELOW_MS
        val liveSpeedKmh = (speedMs ?: 0.0) * 3.6

        binding.speedNumber.text = if (isStationary) "0" else Math.round(liveSpeedKmh).toString()

        binding.statusIndicatorDot.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (isStationary) R.color.status_warning else R.color.status_success),
        )
        binding.statusBadgeText.text = getString(if (isStationary) R.string.stopped else R.string.driving)

        // "Calibrated" only when Android says so; near a laptop/magnet the
        // magnetometer reports low accuracy and the heading can be far off.
        val compassStatus = getString(if (s.compassNeedsCalibration) R.string.calibrate_compass else R.string.calibrated)
        binding.headingText.text = if (s.headingDeg != null) {
            "🧭 ${Math.round(s.headingDeg)}° ${cardinalDirection(s.headingDeg)} · $compassStatus"
        } else {
            "🧭 ${getString(R.string.aligning)}"
        }
        binding.headingText.setTextColor(
            ContextCompat.getColor(this, if (s.compassNeedsCalibration) R.color.status_warning else R.color.text_secondary),
        )
        if (s.compassNeedsCalibration && !calibrationHintShown) {
            calibrationHintShown = true
            android.widget.Toast.makeText(this, R.string.calibrate_compass_hint, android.widget.Toast.LENGTH_LONG).show()
        }

        val testRunning = s.testBlackoutEndsAtMs != 0L
        if (testRunning && !lastTestRunning) {
            android.widget.Toast.makeText(this, R.string.gps_test_started, android.widget.Toast.LENGTH_LONG).show()
        }
        lastTestRunning = testRunning
        binding.gnssStatusText.text = if (testRunning) {
            // Testers took the held speed during a GPS-off test for a bug
            // ("GPS is on but speed is stuck"): say plainly what is happening.
            val left = ((s.testBlackoutEndsAtMs - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
            getString(R.string.gps_test_status, left)
        } else if (s.navigationMode == com.dhruvaapp.kt.fusion.NavigationMode.VEHICLE_SPEED_ASSISTED) {
            buildString {
                append(getString(R.string.gnss_lost_vehicle_speed))
                s.gnssAgeSec?.let { append(" · ${Math.round(it)}s") }
                s.uncertaintyM?.let { append(" · ±${Math.round(it)}m") }
                if (s.hasGyroscope == false) {
                    append(if (activeRoute != null) " · NO GYRO · road-constrained heading" else " · NO GYRO · heading may be stale")
                }
            }
        } else if (s.isInertialOnly) {
            buildString {
                append(getString(R.string.gnss_lost_inertial))
                s.gnssAgeSec?.let { append(" · ${Math.round(it)}s") }
                s.uncertaintyM?.let { append(" · ±${Math.round(it)}m") }
                if (s.hasGyroscope == false) {
                    append(if (activeRoute != null) " · NO GYRO · road-constrained heading" else " · NO GYRO · heading may be stale")
                }
            }
        } else {
            // App.tsx uses the raw GPS fix's own accuracy here
            // (gps?.accuracy), which TrackingService doesn't currently
            // expose on DhruvaFusionState — uncertaintyM (the filter's own
            // covariance-derived confidence) is the closest available
            // substitute, and arguably more meaningful since it reflects
            // the actual filtered confidence rather than the raw fix alone.
            val accuracyM = s.uncertaintyM?.toInt() ?: 10
            "${getString(R.string.gnss_live)} · ${if (s.gpsStatus == "live") "±${accuracyM}m" else s.gpsStatus}"
        }
        val gnssDegraded = s.isInertialOnly || s.navigationMode != com.dhruvaapp.kt.fusion.NavigationMode.GNSS_PRIMARY
        binding.gnssStatusText.setTextColor(
            ContextCompat.getColor(this, if (gnssDegraded || testRunning) R.color.status_warning else R.color.text_muted),
        )
    }

    private fun renderMapPosition(s: DhruvaFusionState) {
        val map = maplibreMap ?: return
        if (!styleReady) return
        val fusedLatLon = s.fusedLatLon ?: return
        val style = map.style ?: return

        // Display-only road snapping (App.tsx's displayLatLon) — the
        // confidence circle still uses the raw fusedLatLon below so
        // uncertainty stays honest; only the marker/camera are snapped.
        val displayLatLon = computeDisplayLatLon(fusedLatLon, s)

        activeRoute?.let { route ->
            val distToDestM = com.dhruvaapp.kt.navigation.haversineM(
                fusedLatLon.lat, fusedLatLon.lon, route.destination.lat, route.destination.lon,
            )
            // Driven by the fused (dead-reckoned) position, so the banner and
            // voice keep advancing through GPS blackouts too.
            val guidance = voiceGuidance.onPositionUpdate(fusedLatLon, distToDestM)
            if (guidance != null) {
                binding.navManeuverIcon.setImageResource(guidance.iconRes)
                binding.navManeuverDistance.text = guidance.distanceText
                binding.navManeuverInstruction.text = guidance.instruction
                binding.routeInstruction.text = "${guidance.distanceText} · ${guidance.instruction}"
                val remSec = CarNavigationMapper.estimateRemainingDurationSec(route, distToDestM)
                CarNavigationHub.updateGuidance(guidance, distToDestM, remSec)
            }
        }

        val displayHeading = smoothedDisplayHeading(s.headingDeg)

        val source = style.getSourceAs<GeoJsonSource>(POSITION_SOURCE_ID)
        val properties = JsonObject().apply {
            addProperty("heading", displayHeading ?: 0.0)
            addProperty("trusted", s.headingTrusted)
        }
        source?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(displayLatLon.lon, displayLatLon.lat), properties))

        val confidenceSource = style.getSourceAs<GeoJsonSource>(CONFIDENCE_SOURCE_ID)
        confidenceSource?.setGeoJson(
            Feature.fromGeometry(buildConfidenceCirclePolygon(fusedLatLon, s.uncertaintyM ?: 5.0)),
        )

        if (!hasCenteredCamera) {
            hasCenteredCamera = true
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(displayLatLon.lat, displayLatLon.lon))
                .zoom(DEFAULT_ZOOM)
                .tilt(40.0)
                .bearing(displayHeading ?: 0.0)
                .build()
        } else if (isFollowingUser) {
            // Course-Up Navigation Camera: a direct (non-animated) position
            // set, not easeCamera/animateCamera. This state collector fires
            // at the tracking service's ~10Hz tick rate, and an animated
            // camera move re-started every ~100ms never lets MapLibre's
            // gesture detector see a settled frame -- taps/swipes on the
            // map stop registering entirely (regressed once already, see
            // git history). A direct set has no such "always animating"
            // state and still looks smooth at 10Hz since position/bearing
            // deltas between ticks are small.
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(displayLatLon.lat, displayLatLon.lon))
                .zoom(map.cameraPosition.zoom)
                .bearing(displayHeading ?: map.cameraPosition.bearing)
                .tilt(40.0)
                .build()
        }
    }

    override fun onStart() {
        super.onStart()
        CarNavigationHub.setPhoneUiVisible(true)
        if (::binding.isInitialized) binding.mapView.onStart()
        roadQueryRunnable?.let {
            roadQueryHandler.removeCallbacks(it)
            roadQueryHandler.post(it)
        }
        if (trackingRequested && !bound && !bindingRequested) {
            startAndBindTrackingService()
        } else {
            trackingService?.setUiVisible(true)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) binding.mapView.onResume()
    }

    override fun onPause() {
        if (::binding.isInitialized) binding.mapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        roadQueryRunnable?.let { roadQueryHandler.removeCallbacks(it) }
        if (!isChangingConfigurations) {
            CarNavigationHub.setPhoneUiVisible(false)
            trackingService?.setUiVisible(false)
        }
        if (::binding.isInitialized) binding.mapView.onStop()
        super.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (::binding.isInitialized) binding.mapView.onLowMemory()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::binding.isInitialized) binding.mapView.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        super.onDestroy()
        roadQueryHandler.removeCallbacksAndMessages(null)
        searchDebounceHandler.removeCallbacksAndMessages(null)
        observeJob?.cancel()
        observeJob = null
        if (::binding.isInitialized) binding.mapView.onDestroy()
        voiceGuidance.shutdown()
        if (bound) {
            unbindService(connection)
            bound = false
        }
        bindingRequested = false
        trackingService = null
        val carSessionActive = VehicleSpeedHub.state.value.carAppSessionActive
        if (TrackingLifecyclePolicy.shouldStopOnActivityFinish(isFinishing, isChangingConfigurations, carSessionActive)) {
            TrackingService.stop(this)
        }
    }
}
