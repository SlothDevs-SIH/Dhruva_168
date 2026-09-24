package com.dhruvaapp.kt.data

import android.content.Context
import android.util.Log
import com.dhruvaapp.kt.navigation.LatLon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import kotlin.math.PI
import kotlin.math.cos

private const val TAG = "OfflineMapPack"
private const val DEMO_AREA_PACK_ID = "dhruva-demo-area"
private const val DEFAULT_RADIUS_M = 1500.0
private const val DEFAULT_MIN_ZOOM = 12.0
private const val DEFAULT_MAX_ZOOM = 17.0
private const val EARTH_RADIUS_M = 6371000.0

/**
 * Kotlin port of app/src/offline/offlinePack.ts, using the native
 * org.maplibre.android.offline.OfflineManager API directly (the same one
 * @maplibre/maplibre-react-native's OfflineManager wraps under the hood
 * — see its MLRNOfflineModule.kt, used as the reference for the exact
 * API shapes: createOfflineRegion/OfflineTilePyramidRegionDefinition/
 * OfflineRegionObserver/delete).
 *
 * Scoped precisely like the TS source: covers map *tiles* only, not
 * search or routing (routing.kt still calls Overpass/Nominatim/OSRM
 * live). Deliberately un-cut from the migration plan's v1 scope table
 * after checking the specific upstream bug that motivated the original
 * cut (maplibre-native#4403, an invalid regex built from a style's
 * `glyphs` URL when hosted on demotiles.maplibre.org) — this app's style
 * (tiles.openfreemap.org/styles/liberty) serves glyphs from a different
 * host entirely, so that specific failure mode doesn't obviously apply
 * here. Not exhaustively fuzz-tested against every possible style URl,
 * but not blocked either.
 */

sealed class OfflinePackUiState {
    data object Idle : OfflinePackUiState()
    data class Downloading(val percentage: Double, val tileCount: Int) : OfflinePackUiState()
    data class Complete(val tileCount: Int) : OfflinePackUiState()
    data class Error(val message: String) : OfflinePackUiState()
}

private fun computeBoundsAroundPoint(center: LatLon, radiusMetres: Double): LatLngBounds {
    val dLat = radiusMetres / EARTH_RADIUS_M * (180 / PI)
    val dLon = radiusMetres / (EARTH_RADIUS_M * cos(center.lat * PI / 180)) * (180 / PI)
    return LatLngBounds.from(
        center.lat + dLat, // north
        center.lon + dLon, // east
        center.lat - dLat, // south
        center.lon - dLon, // west
    )
}

class OfflineMapPackRepository(private val context: Context, private val mapStyleUrl: String) {
    private val _state = MutableStateFlow<OfflinePackUiState>(OfflinePackUiState.Idle)
    val state: StateFlow<OfflinePackUiState> = _state.asStateFlow()

    @Volatile
    private var downloading = false
    private var activeRegion: OfflineRegion? = null

    fun download(center: LatLon, radiusMetres: Double = DEFAULT_RADIUS_M) {
        if (downloading) return // one download at a time, same guard as the TS source
        downloading = true
        _state.value = OfflinePackUiState.Downloading(0.0, 0)

        val offlineManager = OfflineManager.getInstance(context)
        offlineManager.listOfflineRegions(
            object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) {
                    val existing = offlineRegions?.firstOrNull { region ->
                        runCatching { JSONObject(String(region.metadata)).optString("id") }.getOrNull() == DEMO_AREA_PACK_ID
                    }
                    if (existing != null) {
                        // Replace the previous pack rather than leaving its
                        // tiles orphaned on disk — same real bug the TS
                        // source's comment documents (an earlier version
                        // looked up packs by metadata id directly instead
                        // of OfflineManager's own auto-generated region id,
                        // so the delete silently no-op'd every time).
                        existing.delete(
                            object : OfflineRegion.OfflineRegionDeleteCallback {
                                override fun onDelete() = createRegion(center, radiusMetres)
                                override fun onError(error: String) {
                                    Log.w(TAG, "failed to delete previous pack, creating anyway: $error")
                                    createRegion(center, radiusMetres)
                                }
                            },
                        )
                    } else {
                        createRegion(center, radiusMetres)
                    }
                }

                override fun onError(error: String) {
                    Log.w(TAG, "listOfflineRegions failed, creating anyway: $error")
                    createRegion(center, radiusMetres)
                }
            },
        )
    }

    private fun createRegion(center: LatLon, radiusMetres: Double) {
        val offlineManager = OfflineManager.getInstance(context)
        val bounds = computeBoundsAroundPoint(center, radiusMetres)
        val definition = OfflineTilePyramidRegionDefinition(
            mapStyleUrl,
            bounds,
            DEFAULT_MIN_ZOOM,
            DEFAULT_MAX_ZOOM,
            context.resources.displayMetrics.density,
        )
        val metadata = JSONObject().apply { put("id", DEMO_AREA_PACK_ID) }.toString().toByteArray(Charsets.UTF_8)

        offlineManager.createOfflineRegion(
            definition,
            metadata,
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    activeRegion = offlineRegion
                    offlineRegion.setObserver(
                        object : OfflineRegion.OfflineRegionObserver {
                            override fun onStatusChanged(status: OfflineRegionStatus) {
                                if (status.isComplete) {
                                    _state.value = OfflinePackUiState.Complete(status.completedResourceCount.toInt())
                                    downloading = false
                                } else {
                                    val percentage = if (status.requiredResourceCount > 0) {
                                        100.0 * status.completedResourceCount / status.requiredResourceCount
                                    } else {
                                        0.0
                                    }
                                    _state.value = OfflinePackUiState.Downloading(percentage, status.completedResourceCount.toInt())
                                }
                            }

                            override fun onError(error: OfflineRegionError) {
                                _state.value = OfflinePackUiState.Error(error.message)
                                downloading = false
                            }

                            override fun mapboxTileCountLimitExceeded(limit: Long) {
                                _state.value = OfflinePackUiState.Error("tile count limit exceeded ($limit)")
                                downloading = false
                            }
                        },
                    )
                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }

                override fun onError(error: String) {
                    _state.value = OfflinePackUiState.Error(error)
                    downloading = false
                }
            },
        )
    }
}
