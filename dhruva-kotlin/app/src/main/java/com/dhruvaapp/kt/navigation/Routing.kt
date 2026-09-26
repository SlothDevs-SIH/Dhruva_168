package com.dhruvaapp.kt.navigation

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Kotlin port of app/src/navigation/routing.ts — destination search
 * (Nominatim + Overpass nearby-places fallback), route fetch (OSRM, with
 * a sine-curve/haversine fallback if unreachable), and route/road snapping
 * math (windowed nearest-segment search, used both for display snapping
 * and, via routeHeadingNear, for Track A's Tier-3 gyro-less fallback).
 * Uses org.json (built into Android) for these external APIs' loosely
 * typed/optional-field JSON shapes rather than strict serializable data
 * classes — simpler for irregular, uncontrolled response shapes.
 */

private const val TAG = "Routing"
private const val EARTH_RADIUS_M = 6371000.0

internal fun toLocalXY(lat: Double, lon: Double, originLat: Double, originLon: Double): Pair<Double, Double> {
    val lat0 = originLat * PI / 180
    val lon0 = originLon * PI / 180
    val latR = lat * PI / 180
    val lonR = lon * PI / 180
    val x = EARTH_RADIUS_M * (lonR - lon0) * cos(lat0)
    val y = EARTH_RADIUS_M * (latR - lat0)
    return x to y
}

internal fun toLatLon(x: Double, y: Double, originLat: Double, originLon: Double): LatLon {
    val lat0 = originLat * PI / 180
    val lat = originLat + (y / EARTH_RADIUS_M) * (180 / PI)
    val lon = originLon + (x / (EARTH_RADIUS_M * cos(lat0))) * (180 / PI)
    return LatLon(lat, lon)
}

internal fun haversineM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = (lat2 - lat1) * PI / 180
    val dLon = (lon2 - lon1) * PI / 180
    val a = sin(dLat / 2).let { it * it } +
        cos(lat1 * PI / 180) * cos(lat2 * PI / 180) * sin(dLon / 2).let { it * it }
    return EARTH_RADIUS_M * 2 * atan2(sqrt(a), sqrt(1 - a))
}

private data class BBox(val south: Double, val north: Double, val west: Double, val east: Double) {
    override fun toString() = "$south,$west,$north,$east"
}

private fun bboxAround(lat: Double, lon: Double, radiusM: Double): BBox {
    val dLat = radiusM / 111320
    val dLon = radiusM / (111320 * cos(lat * PI / 180))
    return BBox(south = lat - dLat, north = lat + dLat, west = lon - dLon, east = lon + dLon)
}

data class LatLon(val lat: Double, val lon: Double)

data class Destination(
    val id: String,
    val name: String,
    val address: String,
    val lat: Double,
    val lon: Double,
    /** POI type from the search provider (drives the result icon). */
    val category: String? = null,
)

/** Travel modes offered in the route preview (public transport deliberately
 * excluded). [fallbackKmh] is only used for the offline straight-line
 * fallback route's ETA. */
enum class TravelMode(val tomTomValue: String, val fallbackKmh: Double) {
    CAR("car", 22.0),
    TWO_WHEELER("motorcycle", 34.0),
    WALK("pedestrian", 4.5),
}

data class RouteData(
    val destination: Destination,
    val mode: TravelMode = TravelMode.CAR,
    val distanceKm: Double,
    val durationMin: Int,
    val coordinates: List<Pair<Double, Double>>, // (lon, lat)
    val steps: List<RouteStep> = emptyList(),
    /** True when this is the offline straight-line estimate, not a real road route. */
    val isFallback: Boolean = false,
)

/**
 * One turn-by-turn maneuver from OSRM's `steps=true` response — backs
 * VoiceGuidance's tunnel/underpass-proof announcements (the DHRUVA_MASTER
 * "uninterrupted voice guidance" USP from finalppt.pptx). `location` is
 * the maneuver's point on the route; VoiceGuidance triggers off the
 * fused/dead-reckoned position, not raw GPS, which is the actual
 * differentiator — a normal nav app's voice guidance stalls or jumps in a
 * GNSS blackout because its position does, DHRUVA's doesn't.
 */
data class RouteStep(
    val type: String, // OSRM maneuver.type: "depart"/"turn"/"continue"/"arrive"/"merge"/"roundabout"/"fork"/"end of road"/"new name"/etc.
    val modifier: String?, // "left"/"right"/"slight left"/"sharp right"/"straight"/"uturn"/null
    val streetName: String,
    val location: LatLon,
)

/**
 * TomTom `guidance.instructions[].maneuver` codes -> the OSRM-style
 * (type, modifier) pair VoiceGuidance.instructionForStep speaks. Without
 * this every TomTom maneuver fell through to "Continue towards ...".
 */
internal fun tomTomManeuverToStepType(maneuver: String): Pair<String, String?> = when (maneuver) {
    "DEPART" -> "depart" to null
    "ARRIVE", "ARRIVE_LEFT", "ARRIVE_RIGHT", "WAYPOINT_REACHED" -> "arrive" to null
    "TURN_LEFT" -> "turn" to "left"
    "TURN_RIGHT" -> "turn" to "right"
    "BEAR_LEFT", "MOTORWAY_EXIT_LEFT", "WAYPOINT_LEFT" -> "turn" to "slight left"
    "BEAR_RIGHT", "MOTORWAY_EXIT_RIGHT", "TAKE_EXIT", "WAYPOINT_RIGHT" -> "turn" to "slight right"
    "SHARP_LEFT" -> "turn" to "sharp left"
    "SHARP_RIGHT" -> "turn" to "sharp right"
    "KEEP_LEFT" -> "fork" to "slight left"
    "KEEP_RIGHT" -> "fork" to "slight right"
    "MAKE_UTURN", "TRY_MAKE_UTURN" -> "turn" to "uturn"
    "ROUNDABOUT_CROSS", "ROUNDABOUT_LEFT", "ROUNDABOUT_RIGHT", "ROUNDABOUT_BACK" -> "roundabout" to null
    "ENTER_MOTORWAY", "ENTER_FREEWAY", "ENTER_HIGHWAY", "ENTRANCE_RAMP" -> "merge" to null
    else -> "continue" to null // STRAIGHT, FOLLOW, SWITCH_PARALLEL_ROAD, SWITCH_MAIN_ROAD, TAKE_FERRY, ...
}

data class SnapResult(val lat: Double, val lon: Double, val segmentIndex: Int)
data class HeadingResult(val headingDeg: Double, val segmentIndex: Int)

private val httpClient = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(10, TimeUnit.SECONDS)
    .build()

private suspend fun Call.await(): okhttp3.Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: okhttp3.Response) {
            cont.resume(response)
        }
    })
    cont.invokeOnCancellation { cancel() }
}

// Tried in order. 2026-09-27: the kumi mirror stopped answering at all
// (20s+ with no response) while the main instance answered in ~1s, which
// left "Nearby" permanently empty.
private val OVERPASS_URLS = listOf(
    "https://overpass-api.de/api/interpreter",
    "https://overpass.kumi.systems/api/interpreter",
)

/**
 * One single-category Overpass query with its own timeout, returning an
 * empty list on any failure rather than throwing — a caller combining
 * several of these must not let one slow/failing category take the rest
 * down with it.
 */
private suspend fun fetchOverpassCategory(query: String, timeoutMs: Long): List<JSONObject> {
    val perServerTimeoutMs = timeoutMs / OVERPASS_URLS.size
    for (url in OVERPASS_URLS) {
        val elements = fetchOverpassFrom(url, query, perServerTimeoutMs)
        if (elements != null) return elements
    }
    return emptyList()
}

/** Null on failure (so the caller tries the next server), a list otherwise. */
private suspend fun fetchOverpassFrom(url: String, query: String, timeoutMs: Long): List<JSONObject>? {
    return try {
        withContext(Dispatchers.IO) {
            val body = "data=${URLEncoder.encode(query, "UTF-8")}".toRequestBody()
            val request = Request.Builder()
                .url(url)
                .header("Content-Type", "application/x-www-form-urlencoded")
                // Real root cause (2026-09-08, ported from the RN app's
                // fix): every request here came back HTTP 429 "Please
                // include a meaningful User-Agent" instantly, not from
                // real server load — this mirror requires one.
                .header("User-Agent", "DhruvaNavigation/1.0")
                .post(body)
                .build()
            val call = httpClient.newCall(request)
            val response = withTimeoutMs(timeoutMs) { call.await() }
            response.use { r ->
                if (!r.isSuccessful) return@withContext null
                val json = JSONObject(r.body?.string() ?: return@withContext null)
                val elements = json.optJSONArray("elements") ?: return@withContext null
                (0 until elements.length()).map { elements.getJSONObject(it) }
            }
        }
    } catch (e: Exception) {
        Log.i(TAG, "Overpass query failed on $url: ${e.message}")
        null
    }
}

private suspend fun <T> withTimeoutMs(timeoutMs: Long, block: suspend () -> T): T =
    kotlinx.coroutines.withTimeout(timeoutMs) { block() }

/**
 * Real, location-aware nearby-places lookup — real named railway
 * stations, airports, hospitals, colleges/universities and tourist
 * attractions from OpenStreetMap, centred on the user's live position,
 * sorted by distance, diversity-capped per fine-grained type so one
 * OSM-mapped campus (many nodes per building) can't flood the list.
 * Deliberately returns an empty list on failure rather than a fixed
 * list — see routing.ts's doc comment for the bug this replaces (a
 * hardcoded Delhi-area list shown to every user everywhere).
 */
suspend fun fetchNearbyPlaces(lat: Double, lon: Double): List<Destination> {
    val city = bboxAround(lat, lon, 20000.0)
    val wide = bboxAround(lat, lon, 60000.0) // airports are sparse; 20km often has none
    val requestTimeoutMs = 10_000L

    val (transitEls, civicEls, tourismEls) = withContext(Dispatchers.IO) {
        val transit = async {
            fetchOverpassCategory(
                "[out:json][timeout:10];(node[\"railway\"=\"station\"][\"name\"]($city);" +
                    "node[\"aeroway\"=\"aerodrome\"][\"name\"]($wide););out body 30;",
                requestTimeoutMs,
            )
        }
        val civic = async {
            fetchOverpassCategory(
                "[out:json][timeout:10];node[\"amenity\"~\"^(hospital|college|university)$\"][\"name\"]($city);out body 40;",
                requestTimeoutMs,
            )
        }
        val tourism = async {
            fetchOverpassCategory(
                "[out:json][timeout:10];node[\"tourism\"=\"attraction\"][\"name\"]($city);out body 20;",
                requestTimeoutMs,
            )
        }
        listOf(transit, civic, tourism).awaitAll()
    }

    data class Classified(val type: String, val label: String)

    fun classify(tags: JSONObject): Classified? {
        val railway = tags.optString("railway")
        val aeroway = tags.optString("aeroway")
        val amenity = tags.optString("amenity")
        val tourism = tags.optString("tourism")
        return when {
            railway == "station" -> if (tags.optString("station") == "subway") {
                Classified("metro", "Metro Station")
            } else {
                Classified("railway", "Railway Station")
            }
            aeroway == "aerodrome" -> Classified("airport", "Airport")
            amenity == "hospital" -> Classified("hospital", "Hospital")
            amenity == "college" -> Classified("college", "College")
            amenity == "university" -> Classified("university", "University")
            tourism == "attraction" -> Classified("tourism", "Tourist Attraction")
            else -> null
        }
    }

    val typeCaps = mapOf(
        "railway" to 3, "metro" to 3, "airport" to 2, "hospital" to 3,
        "college" to 3, "university" to 3, "tourism" to 2,
    )

    return try {
        data class Scored(val dest: Destination, val distanceM: Double)

        val byType = LinkedHashMap<String, MutableList<Scored>>()
        val globalSeen = HashSet<String>()

        for (el in transitEls + civicEls + tourismEls) {
            val tags = el.optJSONObject("tags") ?: continue
            val name = tags.optString("name").takeIf { it.isNotEmpty() } ?: continue
            if (!el.has("lat") || !el.has("lon")) continue
            val classified = classify(tags) ?: continue
            val key = name.lowercase()
            if (!globalSeen.add(key)) continue

            val addressCity = tags.optString("addr:city").takeIf { it.isNotEmpty() }
            val address = if (addressCity != null) "${classified.label} · $addressCity" else classified.label
            val elLat = el.getDouble("lat")
            val elLon = el.getDouble("lon")
            val list = byType.getOrPut(classified.type) { mutableListOf() }
            list.add(
                Scored(
                    dest = Destination(id = "osm-${el.optLong("id")}", name = name, address = address, lat = elLat, lon = elLon, category = classified.type),
                    distanceM = haversineM(lat, lon, elLat, elLon),
                ),
            )
        }

        val merged = mutableListOf<Scored>()
        for ((type, list) in byType) {
            list.sortBy { it.distanceM }
            merged.addAll(list.take(typeCaps[type] ?: 2))
        }
        merged.sortBy { it.distanceM }
        merged.take(10).map { it.dest }
    } catch (e: Exception) {
        Log.i(TAG, "fetchNearbyPlaces failed: ${e.message}")
        emptyList()
    }
}

/**
 * ETA from a TomTom route summary. Car: TomTom's live-traffic time.
 * Two-wheeler: TomTom returns the same time as car for Indian roads, so this
 * applies an ASSUMED adjustment (0.9x free-flow time + 35% of the traffic
 * delay, i.e. lane-filtering past most congestion) — a heuristic, not a
 * measured figure. Walk: 4.5 km/h over the route length.
 */
internal fun etaSecondsForMode(summary: JSONObject, mode: TravelMode): Double {
    val travelTimeSec = summary.getDouble("travelTimeInSeconds")
    val trafficDelaySec = summary.optDouble("trafficDelayInSeconds", 0.0)
    val noTrafficSec = summary.optDouble("noTrafficTravelTimeInSeconds", travelTimeSec - trafficDelaySec)
    return when (mode) {
        TravelMode.CAR -> travelTimeSec
        TravelMode.TWO_WHEELER -> {
            val baseSec = if (noTrafficSec > 0) noTrafficSec * 0.90 else travelTimeSec * 0.75
            baseSec + trafficDelaySec * 0.35
        }
        TravelMode.WALK -> summary.getDouble("lengthInMeters") / 1.25
    }
}

/** Category chips under the search bar, as TomTom POI category IDs
 * (verified 2026-09-27 to return real Pune results; the text query "atm"
 * returns nothing, the ID does). */
enum class PlaceCategory(val tomTomCategorySet: String) {
    PETROL("7311"),
    RESTAURANT("7315"),
    HOSPITAL("7321"),
    ATM("7397"),
}

/**
 * TomTom Nearby Search: POIs around the user, nearest first, optionally
 * limited to one category. Null on any failure so callers can fall back.
 * Replaces Overpass as the primary "Nearby" source — from the phone both
 * Overpass servers were timing out (2026-09-27) while this answers in ~0.5s.
 */
suspend fun searchNearbyPois(
    lat: Double,
    lon: Double,
    category: PlaceCategory? = null,
    radiusM: Int = 3000,
    limit: Int = 12,
): List<Destination>? {
    val url = "https://api.tomtom.com/search/2/nearbySearch/.json?lat=$lat&lon=$lon&radius=$radiusM&limit=$limit&language=en-GB" +
        (category?.let { "&categorySet=${it.tomTomCategorySet}" } ?: "") +
        "&key=" + com.dhruvaapp.kt.config.TOMTOM_API_KEY
    return try {
        val response = withContext(Dispatchers.IO) { httpClient.newCall(Request.Builder().url(url).build()).await() }
        response.use { r ->
            if (!r.isSuccessful) return null
            parseTomTomPois(r.body?.string() ?: return null)
        }
    } catch (e: Exception) {
        Log.i(TAG, "TomTom nearby search failed: ${e.message}")
        null
    }
}

internal fun parseTomTomPois(json: String): List<Destination> {
    val results = JSONObject(json).optJSONArray("results") ?: return emptyList()
    return (0 until results.length()).mapNotNull { i ->
        val item = results.getJSONObject(i)
        val poi = item.optJSONObject("poi")
        val name = poi?.optString("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val position = item.optJSONObject("position") ?: return@mapNotNull null
        val address = item.optJSONObject("address")
        val category = poi.optJSONArray("categories")?.optString(0)
            ?: poi.optJSONArray("classifications")?.optJSONObject(0)?.optString("code")
            ?: item.optString("type")
        Destination(
            id = "tomtom-" + item.optString("id"),
            name = name,
            address = address?.optString("freeformAddress")?.takeIf { it.isNotBlank() }
                ?: address?.optString("municipality").orEmpty(),
            lat = position.getDouble("lat"),
            lon = position.getDouble("lon"),
            category = category,
        )
    }
}

/**
 * TomTom Fuzzy Search with typeahead=true: Google Maps-style real-time
 * autocomplete biased to the user's current GPS position.
 */
suspend fun searchTomTomTypeahead(
    query: String,
    userLat: Double?,
    userLon: Double?,
    limit: Int = 10,
): List<Destination> {
    if (com.dhruvaapp.kt.config.TOMTOM_API_KEY.isBlank()) return emptyList()
    val encoded = URLEncoder.encode(query, "UTF-8")
    val locationBias = if (userLat != null && userLon != null) {
        "&lat=$userLat&lon=$userLon&radius=50000"
    } else {
        ""
    }
    val url = "https://api.tomtom.com/search/2/search/$encoded.json?" +
        "limit=$limit&language=en-GB&typeahead=true&idxSet=POI,PAD,Str,Geo$locationBias" +
        "&key=" + com.dhruvaapp.kt.config.TOMTOM_API_KEY

    return try {
        val response = withContext(Dispatchers.IO) { httpClient.newCall(Request.Builder().url(url).build()).await() }
        response.use { r ->
            if (!r.isSuccessful) return emptyList()
            parseTomTomSearchResults(r.body?.string() ?: return emptyList())
        }
    } catch (e: Exception) {
        Log.i(TAG, "TomTom typeahead failed: ${e.message}")
        emptyList()
    }
}

internal fun parseTomTomSearchResults(json: String): List<Destination> {
    val results = JSONObject(json).optJSONArray("results") ?: return emptyList()
    return (0 until results.length()).mapNotNull { i ->
        val item = results.getJSONObject(i)
        val poi = item.optJSONObject("poi")
        val address = item.optJSONObject("address")
        val position = item.optJSONObject("position") ?: return@mapNotNull null

        val name = poi?.optString("name")?.takeIf { it.isNotBlank() }
            ?: address?.optString("freeformAddress")?.substringBefore(',')
            ?: return@mapNotNull null

        val category = poi?.optJSONArray("categories")?.optString(0)
            ?: poi?.optJSONArray("classifications")?.optJSONObject(0)?.optString("code")
            ?: item.optString("type")

        val freeform = address?.optString("freeformAddress")
        val municipality = address?.optString("municipality")
        val countrySub = address?.optString("countrySubdivision")
        val fullAddress = when {
            !freeform.isNullOrBlank() -> freeform
            !municipality.isNullOrBlank() && !countrySub.isNullOrBlank() -> "$municipality, $countrySub"
            !municipality.isNullOrBlank() -> municipality
            else -> name
        }

        Destination(
            id = "tomtom-" + item.optString("id", i.toString()),
            name = name,
            address = fullAddress,
            lat = position.getDouble("lat"),
            lon = position.getDouble("lon"),
            category = category,
        )
    }
}

/**
 * Photon (Komoot OSM) instant typeahead autocomplete geocoder.
 */
suspend fun searchPhotonTypeahead(
    query: String,
    userLat: Double?,
    userLon: Double?,
    limit: Int = 10,
): List<Destination> {
    val encoded = URLEncoder.encode(query, "UTF-8")
    val locationBias = if (userLat != null && userLon != null) {
        "&lat=$userLat&lon=$userLon"
    } else {
        ""
    }
    val url = "https://photon.komoot.io/api/?q=$encoded&limit=$limit$locationBias"
    return try {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "DhruvaNavigation/1.0")
            .build()
        val response = withContext(Dispatchers.IO) { httpClient.newCall(request).await() }
        response.use { r ->
            if (!r.isSuccessful) return emptyList()
            parsePhotonResults(r.body?.string() ?: return emptyList())
        }
    } catch (e: Exception) {
        Log.i(TAG, "Photon typeahead failed: ${e.message}")
        emptyList()
    }
}

internal fun parsePhotonResults(json: String): List<Destination> {
    val root = JSONObject(json)
    val features = root.optJSONArray("features") ?: return emptyList()
    return (0 until features.length()).mapNotNull { i ->
        val feature = features.getJSONObject(i)
        val properties = feature.optJSONObject("properties") ?: return@mapNotNull null
        val geometry = feature.optJSONObject("geometry") ?: return@mapNotNull null
        val coords = geometry.optJSONArray("coordinates") ?: return@mapNotNull null
        if (coords.length() < 2) return@mapNotNull null
        val lon = coords.getDouble(0)
        val lat = coords.getDouble(1)

        val name = properties.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val category = properties.optString("osm_value").takeIf { it.isNotBlank() }
            ?: properties.optString("osm_key")

        val street = properties.optString("street").takeIf { it.isNotBlank() }
        val city = properties.optString("city").takeIf { it.isNotBlank() }
            ?: properties.optString("district").takeIf { it.isNotBlank() }
        val state = properties.optString("state").takeIf { it.isNotBlank() }
        val parts = listOfNotNull(street, city, state)
        val address = if (parts.isNotEmpty()) parts.joinToString(", ") else name

        Destination(
            id = "photon-" + properties.optString("osm_id", i.toString()),
            name = name,
            address = address,
            lat = lat,
            lon = lon,
            category = category,
        )
    }
}

private suspend fun searchNominatim(query: String, userLat: Double?, userLon: Double?): List<Destination> {
    try {
        val viewboxParam = if (userLat != null && userLon != null) {
            "&viewbox=${userLon - 0.5},${userLat + 0.5},${userLon + 0.5},${userLat - 0.5}&bounded=0"
        } else {
            ""
        }
        val url = "https://nominatim.openstreetmap.org/search?format=json&q=" +
            URLEncoder.encode(query, "UTF-8") + "&limit=5&addressdetails=1$viewboxParam"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "DhruvaNavigation/1.0")
            .header("Accept-Language", "en")
            .build()

        val response = withContext(Dispatchers.IO) { httpClient.newCall(request).await() }
        response.use { r ->
            if (r.isSuccessful) {
                val bodyStr = r.body?.string()
                if (bodyStr != null) {
                    val data = JSONArray(bodyStr)
                    if (data.length() > 0) {
                        return (0 until data.length()).map { i ->
                            val item = data.getJSONObject(i)
                            val displayName = item.optString("display_name")
                            val type = item.optString("type")
                            Destination(
                                id = item.opt("place_id")?.toString() ?: Math.random().toString(),
                                name = item.optString("name").takeIf { it.isNotEmpty() }
                                    ?: displayName.substringBefore(','),
                                address = displayName,
                                lat = item.getString("lat").toDouble(),
                                lon = item.getString("lon").toDouble(),
                                category = type,
                            )
                        }
                    }
                }
            }
        }
    } catch (e: Exception) {
        Log.i(TAG, "Nominatim search failed: ${e.message}")
    }
    return emptyList()
}

/**
 * Google Maps-style location-biased destination search.
 * When the user types (even 1-2 letters):
 * 1. Checks nearby monuments, attractions, and transit places matching prefix -> instant local hit.
 * 2. Queries TomTom Search API with typeahead=true biased to user GPS position.
 * 3. Queries Photon OSM autocomplete geocoder.
 * 4. Deduplicates and ranks results by prefix match on name and distance to user.
 */
suspend fun searchDestinations(query: String, userLat: Double?, userLon: Double?): List<Destination> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) {
        if (userLat == null || userLon == null) return emptyList()
        return searchNearbyPois(userLat, userLon)?.takeIf { it.isNotEmpty() } ?: fetchNearbyPlaces(userLat, userLon)
    }

    val results = mutableListOf<Destination>()
    val seenKeys = mutableSetOf<String>()

    fun addResult(dest: Destination) {
        val key = "${dest.name.lowercase().trim()}_${(dest.lat * 100).toInt()}_${(dest.lon * 100).toInt()}"
        if (seenKeys.add(key)) {
            results.add(dest)
        }
    }

    val qLower = trimmed.lowercase()

    // 1. Instant prefix match on nearby places around user (monuments, attractions, stations)
    if (userLat != null && userLon != null) {
        val nearbyCandidates = searchNearbyPois(userLat, userLon, radiusM = 25000, limit = 20) ?: emptyList()
        val localMatches = nearbyCandidates.filter { place ->
            val nameLower = place.name.lowercase()
            nameLower.startsWith(qLower) ||
                nameLower.split(" ", "-", "'").any { it.startsWith(qLower) }
        }
        for (item in localMatches) addResult(item)
    }

    // 2. TomTom location-biased fuzzy typeahead (Google Maps behavior)
    val tomtomMatches = searchTomTomTypeahead(trimmed, userLat, userLon, limit = 10)
    for (item in tomtomMatches) addResult(item)

    // 3. Photon OSM typeahead autocomplete
    if (results.size < 6) {
        val photonMatches = searchPhotonTypeahead(trimmed, userLat, userLon, limit = 8)
        for (item in photonMatches) addResult(item)
    }

    // 4. Fallback to Nominatim if still empty
    if (results.isEmpty()) {
        val nomMatches = searchNominatim(trimmed, userLat, userLon)
        for (item in nomMatches) addResult(item)
    }

    // 5. Rank: exact prefix matches first, then sorted by distance from user
    if (userLat != null && userLon != null) {
        return results.sortedWith(
            compareBy<Destination> { dest ->
                val nameLower = dest.name.lowercase()
                when {
                    nameLower.startsWith(qLower) -> 0
                    nameLower.split(" ", "-", "'").any { it.startsWith(qLower) } -> 1
                    nameLower.contains(qLower) -> 2
                    else -> 3
                }
            }.thenBy { dest ->
                haversineM(userLat, userLon, dest.lat, dest.lon)
            }
        ).take(12)
    }

    return results.take(12)
}

/**
 * Fetch driving route from user coordinates to destination using public
 * OSRM. If unreachable, generates a smooth interpolated waypoint
 * trajectory instead (a sine-curve nudge to loosely simulate a road,
 * haversine distance, duration estimated at 35km/h average city speed).
 */
suspend fun fetchRoute(
    startLat: Double,
    startLon: Double,
    dest: Destination,
    mode: TravelMode = TravelMode.CAR,
): RouteData {
    try {
        // instructionsType=text is required -- without it TomTom omits the
        // "guidance" object entirely, so `steps` below silently ends up
        // empty (verified against a live response) and turn-by-turn/voice
        // guidance has nothing to announce.
        val tomtomUrl = "https://api.tomtom.com/routing/1/calculateRoute/$startLat,$startLon:${dest.lat},${dest.lon}/json" +
            "?instructionsType=text&traffic=true&routeType=fastest&computeTravelTimeFor=all" +
            "&travelMode=${mode.tomTomValue}&key=" + com.dhruvaapp.kt.config.TOMTOM_API_KEY
        val request = Request.Builder().url(tomtomUrl).build()
        val response = withContext(Dispatchers.IO) { httpClient.newCall(request).await() }
        response.use { r ->
            if (r.isSuccessful) {
                val bodyStr = r.body?.string()
                if (bodyStr != null) {
                    val json = JSONObject(bodyStr)
                    val routes = json.optJSONArray("routes")
                    if (routes != null && routes.length() > 0) {
                        val route = routes.getJSONObject(0)
                        val summary = route.getJSONObject("summary")
                        val legs = route.getJSONArray("legs")
                        val points = legs.getJSONObject(0).getJSONArray("points")
                        
                        val coordinates = (0 until points.length()).map { i ->
                            val pt = points.getJSONObject(i)
                            pt.getDouble("longitude") to pt.getDouble("latitude")
                        }
                        
                        val steps = mutableListOf<RouteStep>()
                        // TomTom returns instructions under 'guidance.instructions'
                        val guidance = route.optJSONObject("guidance")
                        val instructions = guidance?.optJSONArray("instructions")
                        if (instructions != null) {
                            for (i in 0 until instructions.length()) {
                                val inst = instructions.getJSONObject(i)
                                val pt = inst.getJSONObject("point")
                                val (stepType, stepModifier) = tomTomManeuverToStepType(inst.optString("maneuver"))
                                steps.add(
                                    RouteStep(
                                        type = stepType,
                                        modifier = stepModifier,
                                        streetName = inst.optString("street"),
                                        location = LatLon(lat = pt.getDouble("latitude"), lon = pt.getDouble("longitude"))
                                    )
                                )
                            }
                        }
                        
                        return RouteData(
                            destination = dest,
                            mode = mode,
                            distanceKm = round(summary.getDouble("lengthInMeters") / 100) / 10,
                            durationMin = max(1, round(etaSecondsForMode(summary, mode) / 60).toInt()),
                            coordinates = coordinates,
                            steps = steps,
                        )
                    }
                }
            }
        }
    } catch (e: Exception) {
        Log.i(TAG, "TomTom route fetch failed, using direct waypoint route: ${e.message}")
    }

    // Fallback: interpolated waypoints connecting start and destination.
    val steps = 15
    val coordinates = (0..steps).map { i ->
        val t = i.toDouble() / steps
        val curvature = sin(t * PI) * 0.003
        val lat = startLat + (dest.lat - startLat) * t + curvature
        val lon = startLon + (dest.lon - startLon) * t
        lon to lat
    }

    val dLat = (dest.lat - startLat) * (PI / 180)
    val dLon = (dest.lon - startLon) * (PI / 180)
    val a = sin(dLat / 2) * sin(dLat / 2) +
        cos(startLat * (PI / 180)) * cos(dest.lat * (PI / 180)) * sin(dLon / 2) * sin(dLon / 2)
    val straightDistKm = 6371 * 2 * atan2(sqrt(a), sqrt(1 - a))
    // Urban road circuity factor: road distance is typically ~1.4x straight-line.
    val distKm = round(straightDistKm * 1.41 * 10) / 10

    return RouteData(
        destination = dest,
        mode = mode,
        distanceKm = distKm,
        durationMin = max(1, round((distKm / mode.fallbackKmh) * 60).toInt()),
        coordinates = coordinates,
        isFallback = true,
    )
}

private data class SegmentSearchResult(val bestDistSq: Double, val bestX: Double, val bestY: Double, val bestIndex: Int)

private fun nearestPointOnSegments(
    p: Pair<Double, Double>,
    routeCoordinates: List<Pair<Double, Double>>, // (lon, lat)
    origin: LatLon,
    lo: Int,
    hi: Int,
): SegmentSearchResult {
    var bestDistSq = Double.POSITIVE_INFINITY
    var bestX = 0.0
    var bestY = 0.0
    var bestIndex = -1

    for (i in lo..hi) {
        val (lon1, lat1) = routeCoordinates[i]
        val (lon2, lat2) = routeCoordinates[i + 1]
        val (ax, ay) = toLocalXY(lat1, lon1, origin.lat, origin.lon)
        val (bx, by) = toLocalXY(lat2, lon2, origin.lat, origin.lon)

        val abx = bx - ax
        val aby = by - ay
        val lenSq = abx * abx + aby * aby
        var t = if (lenSq > 1e-9) ((p.first - ax) * abx + (p.second - ay) * aby) / lenSq else 0.0
        t = max(0.0, min(1.0, t))

        val projX = ax + t * abx
        val projY = ay + t * aby
        val dx = p.first - projX
        val dy = p.second - projY
        val distSq = dx * dx + dy * dy

        if (distSq < bestDistSq) {
            bestDistSq = distSq
            bestX = projX
            bestY = projY
            bestIndex = i
        }
    }

    return SegmentSearchResult(bestDistSq, bestX, bestY, bestIndex)
}

// How many segments on either side of the last match to search first —
// see routing.ts's comment: comfortably covers a GPS-tick's worth of
// travel even at highway speed, without re-scanning the whole route.
private const val SNAP_SEARCH_WINDOW = 12

/**
 * Snaps a raw fused position onto the nearest point of the active route's
 * polyline — display only, never mutates the actual fusion filter state.
 * `hintIndex` anchors the search to a window around the last match so a
 * route passing close to itself (parallel service road, flyover, loop)
 * doesn't let ordinary position noise jump the match to an unrelated
 * part of the route. Falls back to a full-route search if no hint, or if
 * the windowed search misses. Returns null past maxSnapDistanceM (a
 * genuine detour isn't forced back).
 */
fun snapToRoute(
    point: LatLon,
    routeCoordinates: List<Pair<Double, Double>>,
    maxSnapDistanceM: Double = 35.0,
    hintIndex: Int? = null,
): SnapResult? {
    if (routeCoordinates.size < 2) return null
    val origin = point
    val p = toLocalXY(point.lat, point.lon, origin.lat, origin.lon)
    val lastSegmentIndex = routeCoordinates.size - 2

    var result: SegmentSearchResult? = null
    if (hintIndex != null) {
        val lo = max(0, hintIndex - SNAP_SEARCH_WINDOW)
        val hi = min(lastSegmentIndex, hintIndex + SNAP_SEARCH_WINDOW)
        result = nearestPointOnSegments(p, routeCoordinates, origin, lo, hi)
    }
    if (result == null || sqrt(result.bestDistSq) > maxSnapDistanceM) {
        result = nearestPointOnSegments(p, routeCoordinates, origin, 0, lastSegmentIndex)
    }
    if (sqrt(result.bestDistSq) > maxSnapDistanceM) return null

    val snapped = toLatLon(result.bestX, result.bestY, origin.lat, origin.lon)
    return SnapResult(snapped.lat, snapped.lon, result.bestIndex)
}

/**
 * Compass bearing (0=North clockwise) of the route segment nearest
 * `point` — "heading inherited from the road": on a gyro-less device
 * during a GNSS blackout with an active route, this substitutes the
 * road's own direction of travel for the missing gyro-derived heading
 * (Track A's Tier-3 fallback). Reuses the same windowed search as
 * snapToRoute for the same temporal-stability reason.
 */
fun routeHeadingNear(
    point: LatLon,
    routeCoordinates: List<Pair<Double, Double>>,
    maxSnapDistanceM: Double = 35.0,
    hintIndex: Int? = null,
): HeadingResult? {
    if (routeCoordinates.size < 2) return null
    val origin = point
    val p = toLocalXY(point.lat, point.lon, origin.lat, origin.lon)
    val lastSegmentIndex = routeCoordinates.size - 2

    var result: SegmentSearchResult? = null
    if (hintIndex != null) {
        val lo = max(0, hintIndex - SNAP_SEARCH_WINDOW)
        val hi = min(lastSegmentIndex, hintIndex + SNAP_SEARCH_WINDOW)
        result = nearestPointOnSegments(p, routeCoordinates, origin, lo, hi)
    }
    if (result == null || sqrt(result.bestDistSq) > maxSnapDistanceM) {
        result = nearestPointOnSegments(p, routeCoordinates, origin, 0, lastSegmentIndex)
    }
    if (sqrt(result.bestDistSq) > maxSnapDistanceM) return null

    val (lon1, lat1) = routeCoordinates[result.bestIndex]
    val (lon2, lat2) = routeCoordinates[result.bestIndex + 1]
    val (ax, ay) = toLocalXY(lat1, lon1, origin.lat, origin.lon)
    val (bx, by) = toLocalXY(lat2, lon2, origin.lat, origin.lon)
    // Compass bearing: atan2(east, north), not the math-angle atan2(y, x)
    // convention — matches UnscentedFusionFilter/OrientationFilter's
    // heading convention (0=North, clockwise).
    val headingDeg = atan2(bx - ax, by - ay) * 180 / PI
    return HeadingResult((headingDeg + 360) % 360, result.bestIndex)
}

/**
 * Snaps onto the nearest of a set of arbitrary road lines — the
 * no-active-route "always show me on the road" case. No hint/hysteresis
 * (the candidate set is re-queried from the map periodically, so indices
 * aren't stable across calls); the candidate set is small (roads on
 * screen), so a full scan per call is cheap.
 */
fun snapToNearestRoad(
    point: LatLon,
    roadLines: List<List<Pair<Double, Double>>>,
    maxSnapDistanceM: Double = 25.0,
): LatLon? {
    if (roadLines.isEmpty()) return null
    val origin = point
    val p = toLocalXY(point.lat, point.lon, origin.lat, origin.lon)

    var bestDistSq = Double.POSITIVE_INFINITY
    var bestX = 0.0
    var bestY = 0.0

    for (line in roadLines) {
        if (line.size < 2) continue
        val result = nearestPointOnSegments(p, line, origin, 0, line.size - 2)
        if (result.bestDistSq < bestDistSq) {
            bestDistSq = result.bestDistSq
            bestX = result.bestX
            bestY = result.bestY
        }
    }

    if (!bestDistSq.isFinite() || sqrt(bestDistSq) > maxSnapDistanceM) return null
    return toLatLon(bestX, bestY, origin.lat, origin.lon)
}
