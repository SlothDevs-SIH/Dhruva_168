package com.dhruvaapp.kt.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.dhruvaapp.kt.R
import com.dhruvaapp.kt.databinding.ItemSearchResultBinding
import com.dhruvaapp.kt.navigation.Destination

/** Backs the search-results dropdown, replacing SearchBar.tsx's results
 * FlatList. Owns its own light/dark styling (rather than leaving it to
 * item_search_result.xml's Theme.MaterialComponents.DayNight default,
 * which tracks the *device's* system setting, not the app's own isDarkMode
 * toggle state) — a real contrast bug found while porting
 * tech/UI-engineer's SearchBar.tsx light-mode colors: result text had no
 * explicit color at all, so it fell back to that mismatched default. */
class SearchResultsAdapter(private val onSelect: (Destination) -> Unit) :
    RecyclerView.Adapter<SearchResultsAdapter.ViewHolder>() {

    private var items: List<Destination> = emptyList()
    private var isDarkMode = true

    fun submitList(newItems: List<Destination>) {
        items = newItems
        notifyDataSetChanged()
    }

    fun setDarkMode(darkMode: Boolean) {
        if (isDarkMode == darkMode) return
        isDarkMode = darkMode
        notifyDataSetChanged()
    }

    class ViewHolder(val binding: ItemSearchResultBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemSearchResultBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val context = holder.binding.root.context
        holder.binding.resultName.text = item.name
        holder.binding.resultAddress.text = item.address
        holder.binding.resultName.setTextColor(
            ContextCompat.getColor(context, if (isDarkMode) R.color.text_primary else R.color.light_offline_text),
        )
        holder.binding.resultAddress.setTextColor(
            ContextCompat.getColor(context, if (isDarkMode) R.color.text_secondary else R.color.light_gps_text),
        )
        holder.binding.root.setOnClickListener { onSelect(item) }
    }

    override fun getItemCount(): Int = items.size
}
