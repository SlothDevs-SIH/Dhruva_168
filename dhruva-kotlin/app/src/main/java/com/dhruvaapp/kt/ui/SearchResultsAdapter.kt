package com.dhruvaapp.kt.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.dhruvaapp.kt.databinding.ItemSearchResultBinding
import com.dhruvaapp.kt.navigation.Destination

/** Backs the search-results dropdown, replacing SearchBar.tsx's results
 * FlatList. */
class SearchResultsAdapter(private val onSelect: (Destination) -> Unit) :
    RecyclerView.Adapter<SearchResultsAdapter.ViewHolder>() {

    private var items: List<Destination> = emptyList()

    fun submitList(newItems: List<Destination>) {
        items = newItems
        notifyDataSetChanged()
    }

    class ViewHolder(val binding: ItemSearchResultBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemSearchResultBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        holder.binding.resultName.text = item.name
        holder.binding.resultAddress.text = item.address
        holder.binding.root.setOnClickListener { onSelect(item) }
    }

    override fun getItemCount(): Int = items.size
}
