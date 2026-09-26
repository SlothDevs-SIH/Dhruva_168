package com.dhruvaapp.kt.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.DrawableRes
import androidx.recyclerview.widget.RecyclerView
import com.dhruvaapp.kt.R
import com.dhruvaapp.kt.databinding.ItemSearchResultBinding
import com.dhruvaapp.kt.navigation.Destination
import com.dhruvaapp.kt.navigation.LatLon
import com.dhruvaapp.kt.navigation.haversineM

/** Google-Maps-style search rows: round leading icon (pin for results,
 * clock for recents), name, address, and distance from the user. Colors
 * come from values/values-night, which follow the app's own theme toggle
 * via AppCompatDelegate.setDefaultNightMode. */
class SearchResultsAdapter(private val onSelect: (Destination) -> Unit) :
    RecyclerView.Adapter<SearchResultsAdapter.ViewHolder>() {

    private var items: List<Destination> = emptyList()
    @DrawableRes private var iconRes: Int = R.drawable.ic_place
    private var origin: LatLon? = null

    fun submitList(newItems: List<Destination>, @DrawableRes icon: Int = R.drawable.ic_place, from: LatLon? = null) {
        items = newItems
        iconRes = icon
        origin = from
        notifyDataSetChanged()
    }

    class ViewHolder(val binding: ItemSearchResultBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemSearchResultBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        holder.binding.resultIcon.setImageResource(resolveIcon(item, iconRes))
        holder.binding.resultName.text = item.name
        holder.binding.resultAddress.text = item.address
        val from = origin
        if (from != null) {
            val estimatedRoadMeters = haversineM(from.lat, from.lon, item.lat, item.lon) * URBAN_ROAD_CIRCUITY_FACTOR
            holder.binding.resultDistance.text = formatDistance(estimatedRoadMeters)
            holder.binding.resultDistance.visibility = View.VISIBLE
        } else {
            holder.binding.resultDistance.visibility = View.GONE
        }
        holder.binding.root.setOnClickListener { onSelect(item) }
    }

    /** Category-aware leading icon; recents always keep the clock. */
    private fun resolveIcon(item: Destination, fallbackIcon: Int): Int {
        if (fallbackIcon == R.drawable.ic_history) return R.drawable.ic_history
        val cat = (item.category ?: "").lowercase()
        val name = item.name.lowercase()
        return when {
            cat.contains("monument") || cat.contains("attraction") || cat.contains("landmark") ||
                cat.contains("historic") || cat.contains("tourism") || cat.contains("fort") ||
                cat.contains("palace") || cat.contains("memorial") || cat.contains("temple") ||
                name.contains("fort") || name.contains("wada") || name.contains("palace") ||
                name.contains("mahal") || name.contains("monument") || name.contains("gate") -> R.drawable.ic_monument

            cat.contains("train") || cat.contains("railway") || cat.contains("metro") ||
                cat.contains("subway") || cat.contains("transit") || cat.contains("station") ||
                name.contains("station") || name.contains("metro") || name.contains("junction") -> R.drawable.ic_train

            cat.contains("flight") || cat.contains("airport") || cat.contains("aerodrome") ||
                name.contains("airport") -> R.drawable.ic_flight

            cat.contains("hospital") || cat.contains("health") || cat.contains("clinic") ||
                name.contains("hospital") -> R.drawable.ic_hospital

            cat.contains("restaurant") || cat.contains("cafe") || cat.contains("food") ||
                cat.contains("dining") -> R.drawable.ic_restaurant

            else -> fallbackIcon
        }
    }

    override fun getItemCount(): Int = items.size
}

/** Road distance in cities is typically ~1.35-1.42x the straight-line
 * distance; search rows show this estimate so it lines up with the route
 * distance shown once a destination is picked. */
internal const val URBAN_ROAD_CIRCUITY_FACTOR = 1.41

internal fun formatDistance(metres: Double): String =
    if (metres < 1000) "${(Math.round(metres / 10.0) * 10)} m"
    else "%.1f km".format(metres / 1000.0)
