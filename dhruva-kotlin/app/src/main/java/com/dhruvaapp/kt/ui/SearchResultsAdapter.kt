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
        holder.binding.resultIcon.setImageResource(iconRes)
        holder.binding.resultName.text = item.name
        holder.binding.resultAddress.text = item.address
        val from = origin
        if (from != null) {
            holder.binding.resultDistance.text = formatDistance(haversineM(from.lat, from.lon, item.lat, item.lon))
            holder.binding.resultDistance.visibility = View.VISIBLE
        } else {
            holder.binding.resultDistance.visibility = View.GONE
        }
        holder.binding.root.setOnClickListener { onSelect(item) }
    }

    override fun getItemCount(): Int = items.size
}

internal fun formatDistance(metres: Double): String =
    if (metres < 1000) "${(Math.round(metres / 10.0) * 10)} m"
    else "%.1f km".format(metres / 1000.0)
