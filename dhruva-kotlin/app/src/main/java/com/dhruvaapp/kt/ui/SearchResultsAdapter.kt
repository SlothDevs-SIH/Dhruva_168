package com.dhruvaapp.kt.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.dhruvaapp.kt.databinding.ItemSearchResultBinding
import com.dhruvaapp.kt.navigation.Destination

<<<<<<< Updated upstream
/** Backs the search-results dropdown, replacing SearchBar.tsx's results
 * FlatList. */
=======
/** Google-Maps-style search rows: category-aware leading icon (monument,
 * transit, airport, hospital, food, pin for general, clock for recents),
 * bold title name, descriptive address/category subtitle, and live distance
 * from user position. */
>>>>>>> Stashed changes
class SearchResultsAdapter(private val onSelect: (Destination) -> Unit) :
    RecyclerView.Adapter<SearchResultsAdapter.ViewHolder>() {

    private var items: List<Destination> = emptyList()
<<<<<<< Updated upstream
=======
    @DrawableRes private var defaultIconRes: Int = R.drawable.ic_place
    private var origin: LatLon? = null
>>>>>>> Stashed changes

    fun submitList(newItems: List<Destination>) {
        items = newItems
<<<<<<< Updated upstream
=======
        defaultIconRes = icon
        origin = from
>>>>>>> Stashed changes
        notifyDataSetChanged()
    }

    class ViewHolder(val binding: ItemSearchResultBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemSearchResultBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
<<<<<<< Updated upstream
        holder.binding.resultName.text = item.name
        holder.binding.resultAddress.text = item.address
=======
        val icon = resolveIcon(item, defaultIconRes)
        holder.binding.resultIcon.setImageResource(icon)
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
>>>>>>> Stashed changes
        holder.binding.root.setOnClickListener { onSelect(item) }
    }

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
<<<<<<< Updated upstream
=======

/** Urban road circuity factor: real-world road networks in cities are ~1.35x-1.42x
 * longer than Euclidean "as-the-crow-flies" haversine distance.
 * Multiplying straight-line distance by 1.41 provides an accurate road driving distance
 * estimate (e.g. 1.6 km straight line -> 2.3 km driving distance) so search results
 * match the actual route distance when navigation begins. */
internal const val URBAN_ROAD_CIRCUITY_FACTOR = 1.41

internal fun formatDistance(metres: Double): String =
    if (metres < 1000) "${(Math.round(metres / 10.0) * 10)} m"
    else "%.1f km".format(metres / 1000.0)

>>>>>>> Stashed changes
