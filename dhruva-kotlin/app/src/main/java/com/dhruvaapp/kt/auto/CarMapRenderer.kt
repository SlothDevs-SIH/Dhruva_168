package com.dhruvaapp.kt.auto

import android.app.Presentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ContextThemeWrapper
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.core.content.ContextCompat
import com.dhruvaapp.kt.R
import com.dhruvaapp.kt.navigation.Destination
import com.dhruvaapp.kt.navigation.LatLon
import com.dhruvaapp.kt.navigation.RouteData
import com.dhruvaapp.kt.tracking.DhruvaFusionState
import com.dhruvaapp.kt.tracking.localXYToLatLon
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

private const val TAG = "CarMapRenderer"
private const val CAR_ROUTE_SOURCE_ID = "dhruva-car-route-source"
private const val CAR_ROUTE_LAYER_ID = "dhruva-car-route-layer"
private const val CAR_DESTINATION_SOURCE_ID = "dhruva-car-destination-source"
private const val CAR_DESTINATION_LAYER_ID = "dhruva-car-destination-layer"
private const val CAR_CONFIDENCE_SOURCE_ID = "dhruva-car-confidence-source"
private const val CAR_CONFIDENCE_LAYER_ID = "dhruva-car-confidence-layer"
private const val CAR_POSITION_SOURCE_ID = "dhruva-car-position-source"
private const val CAR_POSITION_HALO_LAYER_ID = "dhruva-car-position-halo-layer"
private const val CAR_POSITION_ARROW_LAYER_ID = "dhruva-car-position-arrow-layer"
private const val CAR_ARROW_IMAGE_ID = "dhruva-car-direction-arrow"
private const val CAR_DEST_IMAGE_ID = "dhruva-car-destination-pin"
private const val CAR_DOT_RADIUS = 8f
private const val CAR_DEFAULT_ZOOM = 17.0
private const val CAR_DEFAULT_TILT = 45.0
private const val CAR_STYLE_DARK = "https://tiles.openfreemap.org/styles/dark"
private const val CAR_STYLE_LIGHT = "https://tiles.openfreemap.org/styles/positron"

/**
 * Renders the live MapLibre map onto Android Auto's projected [SurfaceContainer]
 * using a [VirtualDisplay] + [Presentation], reusing the same vector styles, route
 * styling, confidence circle, and blue-circle + white-triangle location marker as
 * [com.dhruvaapp.kt.MainActivity].
 */
class CarMapRenderer(private val carContext: CarContext) : SurfaceCallback {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var scope: CoroutineScope? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var mapView: MapView? = null
    private var mapLibreMap: MapLibreMap? = null
    private var styleReady = false
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var lastVisibleArea: Rect? = null
    private var currentStyleIsDark: Boolean? = null

    private var followingUser = true
    private var inPanMode = false
    private var hasCentered = false
    private var displayHeadingDeg: Double? = null
    private var collectJob: Job? = null
    private var routeCollectJob: Job? = null

    fun setPanMode(panMode: Boolean) {
        inPanMode = panMode
        if (panMode) {
            followingUser = false
        }
    }

    fun recenter() {
        mainHandler.post {
            followingUser = true
            val state = CarNavigationHub.fusionState.value
            val latLon = state.fusedLatLon ?: return@post
            val map = mapLibreMap ?: return@post
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(latLon.lat, latLon.lon))
                .zoom(CAR_DEFAULT_ZOOM)
                .tilt(CAR_DEFAULT_TILT)
                .bearing(displayHeadingDeg ?: state.headingDeg ?: 0.0)
                .build()
        }
    }

    fun zoomIn() {
        mainHandler.post {
            mapLibreMap?.moveCamera(CameraUpdateFactory.zoomBy(1.0))
        }
    }

    fun zoomOut() {
        mainHandler.post {
            mapLibreMap?.moveCamera(CameraUpdateFactory.zoomBy(-1.0))
        }
    }

    fun refreshStyleIfNeeded() {
        mainHandler.post {
            val darkNow = carContext.isDarkMode
            val map = mapLibreMap ?: return@post
            if (currentStyleIsDark != darkNow) {
                loadStyle(map, darkNow)
            }
        }
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        val surface = surfaceContainer.surface ?: return
        mainHandler.post {
            destroySurfaceInternal()
            try {
                surfaceWidth = surfaceContainer.width
                surfaceHeight = surfaceContainer.height
                val dm = carContext.getSystemService(DisplayManager::class.java)
                val vd = dm.createVirtualDisplay(
                    "dhruva-car-map",
                    surfaceContainer.width,
                    surfaceContainer.height,
                    surfaceContainer.dpi,
                    surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                )
                virtualDisplay = vd
                val display = vd.display ?: run {
                    Log.w(TAG, "VirtualDisplay created with null display")
                    destroySurfaceInternal()
                    return@post
                }

                val themedContext = ContextThemeWrapper(carContext, R.style.Theme_DhruvaKotlin)
                val pres = Presentation(themedContext, display)
                val mv = MapView(themedContext)
                mv.onCreate(null)
                mv.onStart()
                mv.onResume()
                pres.setContentView(mv)
                pres.show()

                presentation = pres
                mapView = mv

                mv.getMapAsync { map ->
                    mapLibreMap = map
                    map.uiSettings.isCompassEnabled = false
                    map.uiSettings.isLogoEnabled = false
                    map.uiSettings.isAttributionEnabled = false
                    applyVisibleAreaPadding()
                    loadStyle(map, carContext.isDarkMode)
                }
                startStateCollectors()
                Log.i(TAG, "Car MapLibre surface ready (${surfaceWidth}x${surfaceHeight}, ${surfaceContainer.dpi} dpi)")
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to initialize car MapLibre surface", t)
                destroySurfaceInternal()
            }
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        mainHandler.post {
            lastVisibleArea = Rect(visibleArea)
            applyVisibleAreaPadding()
        }
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        // Keep padding aligned with the active visible area from onVisibleAreaChanged.
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        mainHandler.post {
            val map = mapLibreMap ?: return@post
            followingUser = false
            val targetPx = map.projection.toScreenLocation(map.cameraPosition.target ?: return@post)
            val shifted = PointF(targetPx.x + distanceX, targetPx.y + distanceY)
            val newTarget = map.projection.fromScreenLocation(shifted)
            map.moveCamera(CameraUpdateFactory.newLatLng(newTarget))
        }
    }

    override fun onFling(velocityX: Float, velocityY: Float) {
        // Keep pan deterministic while driving without bouncy inertia drift.
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        if (!scaleFactor.isFinite() || scaleFactor <= 0f) return
        mainHandler.post {
            val map = mapLibreMap ?: return@post
            if (inPanMode) {
                followingUser = false
            }
            val zoomDelta = ln(scaleFactor.toDouble()) / ln(2.0)
            if (zoomDelta.isFinite() && abs(zoomDelta) > 0.001) {
                map.moveCamera(CameraUpdateFactory.zoomBy(zoomDelta))
            }
        }
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        mainHandler.post { destroySurfaceInternal() }
    }

    fun release() {
        mainHandler.post { destroySurfaceInternal() }
    }

    private fun loadStyle(map: MapLibreMap, isDark: Boolean) {
        styleReady = false
        currentStyleIsDark = isDark
        val styleUrl = if (isDark) CAR_STYLE_DARK else CAR_STYLE_LIGHT
        map.setStyle(Style.Builder().fromUri(styleUrl)) { style ->
            if (isDark) {
                val buildings = FillLayer("dhruva-car-buildings-dark", "openmaptiles")
                    .withSourceLayer("building")
                    .withProperties(
                        PropertyFactory.fillColor("#334155"),
                        PropertyFactory.fillOpacity(0.9f),
                    )
                buildings.minZoom = 13f
                runCatching { style.addLayer(buildings) }
            }
            setupLayers(style)
            styleReady = true
            CarNavigationHub.activeRoute.value?.let { drawRoute(style, it) }
            renderFusionState(CarNavigationHub.fusionState.value)
        }
    }

    private fun setupLayers(style: Style) {
        style.addSource(GeoJsonSource(CAR_ROUTE_SOURCE_ID))
        style.addLayer(
            LineLayer(CAR_ROUTE_LAYER_ID + "_outline", CAR_ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor("#2A56C6"),
                PropertyFactory.lineWidth(8f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
        style.addLayer(
            LineLayer(CAR_ROUTE_LAYER_ID, CAR_ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor("#4285F4"),
                PropertyFactory.lineWidth(5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )

        style.addSource(GeoJsonSource(CAR_DESTINATION_SOURCE_ID))
        ContextCompat.getDrawable(carContext, R.drawable.ic_destination_pin)?.let {
            style.addImage(CAR_DEST_IMAGE_ID, drawableToBitmap(it))
        }
        style.addLayer(
            SymbolLayer(CAR_DESTINATION_LAYER_ID, CAR_DESTINATION_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(CAR_DEST_IMAGE_ID),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(true),
            ),
        )

        style.addSource(GeoJsonSource(CAR_CONFIDENCE_SOURCE_ID))
        style.addLayer(
            FillLayer(CAR_CONFIDENCE_LAYER_ID, CAR_CONFIDENCE_SOURCE_ID).withProperties(
                PropertyFactory.fillColor("#00D9FF"),
                PropertyFactory.fillOpacity(0.15f),
            ),
        )

        style.addSource(GeoJsonSource(CAR_POSITION_SOURCE_ID))
        style.addLayer(
            CircleLayer(CAR_POSITION_HALO_LAYER_ID, CAR_POSITION_SOURCE_ID).withProperties(
                PropertyFactory.circleRadius(CAR_DOT_RADIUS * 2.5f),
                PropertyFactory.circleColor("#1A73E8"),
                PropertyFactory.circleOpacity(1.0f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(2f),
            ),
        )
        ContextCompat.getDrawable(carContext, R.drawable.ic_isosceles_triangle)?.let {
            style.addImage(CAR_ARROW_IMAGE_ID, drawableToBitmap(it))
        }
        style.addLayer(
            SymbolLayer(CAR_POSITION_ARROW_LAYER_ID, CAR_POSITION_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(CAR_ARROW_IMAGE_ID),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconRotate(Expression.get("heading")),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconSize(0.75f),
                PropertyFactory.iconOpacity(1.0f),
            ),
        )
    }

    private fun startStateCollectors() {
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = newScope
        collectJob = newScope.launch {
            CarNavigationHub.fusionState.collect { state -> renderFusionState(state) }
        }
        routeCollectJob = newScope.launch {
            CarNavigationHub.activeRoute.collect { route ->
                val style = mapLibreMap?.style ?: return@collect
                if (!styleReady) return@collect
                drawRoute(style, route)
            }
        }
    }

    private fun drawRoute(style: Style, route: RouteData?) {
        val routeSource = style.getSourceAs<GeoJsonSource>(CAR_ROUTE_SOURCE_ID)
        val destSource = style.getSourceAs<GeoJsonSource>(CAR_DESTINATION_SOURCE_ID)
        if (route == null) {
            routeSource?.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(emptyList())))
            destSource?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        } else {
            val pts = route.coordinates.map { (lon, lat) -> Point.fromLngLat(lon, lat) }
            routeSource?.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(pts)))
            drawDestination(destSource, route.destination)
        }
    }

    private fun drawDestination(destSource: GeoJsonSource?, destination: Destination) {
        destSource?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(destination.lon, destination.lat)))
    }

    private fun renderFusionState(state: DhruvaFusionState) {
        val map = mapLibreMap ?: return
        if (!styleReady) return
        val style = map.style ?: return
        val latLon = state.fusedLatLon ?: return

        val heading = smoothHeading(state.headingDeg)
        val props = JsonObject().apply {
            addProperty("heading", heading ?: 0.0)
            addProperty("trusted", state.headingTrusted)
        }
        style.getSourceAs<GeoJsonSource>(CAR_POSITION_SOURCE_ID)
            ?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(latLon.lon, latLon.lat), props))

        style.getSourceAs<GeoJsonSource>(CAR_CONFIDENCE_SOURCE_ID)
            ?.setGeoJson(Feature.fromGeometry(confidencePolygon(latLon, state.uncertaintyM ?: 5.0)))

        if (!hasCentered) {
            hasCentered = true
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(latLon.lat, latLon.lon))
                .zoom(CAR_DEFAULT_ZOOM)
                .tilt(CAR_DEFAULT_TILT)
                .bearing(heading ?: 0.0)
                .build()
        } else if (followingUser) {
            val currentZoom = map.cameraPosition.zoom
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(latLon.lat, latLon.lon))
                .zoom(if (currentZoom > 5.0) currentZoom else CAR_DEFAULT_ZOOM)
                .tilt(CAR_DEFAULT_TILT)
                .bearing(heading ?: map.cameraPosition.bearing)
                .build()
        }
    }

    private fun applyVisibleAreaPadding() {
        val map = mapLibreMap ?: return
        val area = lastVisibleArea ?: return
        if (surfaceWidth <= 0 || surfaceHeight <= 0) return
        val left = area.left.coerceIn(0, surfaceWidth / 2)
        val top = area.top.coerceIn(0, surfaceHeight / 2)
        val right = (surfaceWidth - area.right).coerceIn(0, surfaceWidth / 2)
        val bottom = (surfaceHeight - area.bottom).coerceIn(0, surfaceHeight / 2)
        map.setPadding(left, top, right, bottom)
    }

    private fun smoothHeading(rawDeg: Double?): Double? {
        if (rawDeg == null || !rawDeg.isFinite()) return displayHeadingDeg
        val current = displayHeadingDeg ?: rawDeg.also { displayHeadingDeg = it }
        var diff = (rawDeg - current) % 360.0
        if (diff > 180.0) diff -= 360.0
        if (diff < -180.0) diff += 360.0
        if (abs(diff) < 1.5) return current
        val next = (current + 0.2 * diff + 360.0) % 360.0
        displayHeadingDeg = next
        return next
    }

    private fun confidencePolygon(center: LatLon, radiusM: Double, numPoints: Int = 48): Polygon {
        val coords = (0..numPoints).map { i ->
            val angle = (i.toDouble() / numPoints) * 2.0 * PI
            val pt = localXYToLatLon(radiusM * cos(angle), radiusM * sin(angle), center.lat, center.lon)
            Point.fromLngLat(pt.lon, pt.lat)
        }
        return Polygon.fromLngLats(listOf(coords))
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        val w = drawable.intrinsicWidth.coerceAtLeast(1)
        val h = drawable.intrinsicHeight.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    private fun destroySurfaceInternal() {
        collectJob?.cancel()
        collectJob = null
        routeCollectJob?.cancel()
        routeCollectJob = null
        scope?.cancel()
        scope = null

        styleReady = false
        hasCentered = false
        mapLibreMap = null

        mapView?.let { mv ->
            runCatching {
                mv.onPause()
                mv.onStop()
                mv.onDestroy()
            }
        }
        mapView = null

        presentation?.let { p -> runCatching { p.dismiss() } }
        presentation = null

        virtualDisplay?.let { vd -> runCatching { vd.release() } }
        virtualDisplay = null
    }
}
