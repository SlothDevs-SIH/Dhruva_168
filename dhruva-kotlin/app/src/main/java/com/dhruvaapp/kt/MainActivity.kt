package com.dhruvaapp.kt

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.lifecycle.lifecycleScope
import com.dhruvaapp.kt.databinding.ActivityMainBinding
import com.dhruvaapp.kt.tracking.DhruvaFusionState
import com.dhruvaapp.kt.tracking.TrackingService
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point

private const val MAP_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty" // same style as the RN app
private const val POSITION_SOURCE_ID = "dhruva-position-source"
private const val POSITION_LAYER_ID = "dhruva-position-layer"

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

        binding.mapView.onCreate(savedInstanceState)
        binding.mapView.getMapAsync { map ->
            maplibreMap = map
            map.setStyle(Style.Builder().fromUri(MAP_STYLE_URL)) { style ->
                setUpPositionLayer(style)
                styleReady = true
            }
        }

        setUpDrawer()
        requestLocationPermissionsAndStart()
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

        lifecycleScope.launch {
            viewModel.uiState.collect { state ->
                AppCompatDelegate.setDefaultNightMode(
                    if (state.isDarkMode) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO,
                )
                drawer.trafficStatus.text = getString(if (state.showTraffic) R.string.on else R.string.off)
                drawer.languageValue.text = state.languageCode.uppercase()
            }
        }
    }

    private fun setUpPositionLayer(style: Style) {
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

        val source = style.getSourceAs<GeoJsonSource>(POSITION_SOURCE_ID)
        source?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(latLon.lon, latLon.lat)))

        if (!hasCenteredCamera) {
            hasCenteredCamera = true
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(latLon.lat, latLon.lon))
                .zoom(16.0)
                .build()
        } else {
            map.easeCamera(CameraUpdateFactory.newLatLng(LatLng(latLon.lat, latLon.lon)), 300)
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
