package com.dhruvaapp.kt.data

import android.content.Context
import com.dhruvaapp.kt.navigation.Destination
import org.json.JSONArray
import org.json.JSONObject

private const val PREFS_NAME = "dhruva_recent_searches"
private const val KEY_RECENTS = "recents"
internal const val MAX_RECENTS = 10

/** Destinations the user picked, newest first — the "Recent" list in the
 * full-screen search panel. Small and read on the main thread only when
 * the panel opens, so plain SharedPreferences is enough. */
class RecentSearches(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): List<Destination> = decodeRecents(prefs.getString(KEY_RECENTS, null))

    fun add(destination: Destination) {
        prefs.edit().putString(KEY_RECENTS, encodeRecents(withRecent(load(), destination))).apply()
    }

    fun save(destination: Destination) = add(destination)
}

internal fun withRecent(current: List<Destination>, picked: Destination): List<Destination> =
    (listOf(picked) + current.filterNot { it.isSamePlace(picked) }).take(MAX_RECENTS)

private fun Destination.isSamePlace(other: Destination): Boolean =
    name == other.name && Math.abs(lat - other.lat) < 1e-5 && Math.abs(lon - other.lon) < 1e-5

internal fun encodeRecents(items: List<Destination>): String = JSONArray().apply {
    items.forEach { d ->
        put(
            JSONObject().put("id", d.id).put("name", d.name).put("address", d.address).put("lat", d.lat).put("lon", d.lon)
                .apply { d.category?.let { put("category", it) } },
        )
    }
}.toString()

internal fun decodeRecents(json: String?): List<Destination> {
    if (json.isNullOrBlank()) return emptyList()
    return try {
        val arr = JSONArray(json)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Destination(
                o.getString("id"), o.getString("name"), o.optString("address"), o.getDouble("lat"), o.getDouble("lon"),
                category = o.optString("category").takeIf { it.isNotBlank() },
            )
        }
    } catch (e: org.json.JSONException) {
        emptyList()
    }
}
