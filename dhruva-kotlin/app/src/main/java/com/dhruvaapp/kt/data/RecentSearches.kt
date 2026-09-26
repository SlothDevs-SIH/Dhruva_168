package com.dhruvaapp.kt.data

import android.content.Context
import com.dhruvaapp.kt.navigation.Destination
import org.json.JSONArray
import org.json.JSONObject

private const val PREFS_NAME = "recent_searches"
private const val KEY_RECENTS = "recents_json"
private const val MAX_RECENTS = 10

class RecentSearches(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): List<Destination> {
        val raw = prefs.getString(KEY_RECENTS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val list = mutableListOf<Destination>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    Destination(
                        id = obj.optString("id", ""),
                        name = obj.optString("name", ""),
                        address = obj.optString("address", ""),
                        lat = obj.optDouble("lat", 0.0),
                        lon = obj.optDouble("lon", 0.0),
                        category = if (obj.has("category")) obj.getString("category") else null,
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun save(destination: Destination) {
        val existing = load().filter { it.id != destination.id && it.name != destination.name }.toMutableList()
        existing.add(0, destination)
        val capped = existing.take(MAX_RECENTS)
        val array = JSONArray()
        for (item in capped) {
            val obj = JSONObject().apply {
                put("id", item.id)
                put("name", item.name)
                put("address", item.address)
                put("lat", item.lat)
                put("lon", item.lon)
                item.category?.let { put("category", it) }
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_RECENTS, array.toString()).apply()
    }
}
