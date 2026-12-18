package com.mo.moplayer.ui.series.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.mo.moplayer.R
import com.mo.moplayer.databinding.ItemSeasonBinding
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.ui.common.design.ClassicControlStyle
import com.mo.moplayer.util.FocusStyleHelper
import com.mo.moplayer.util.RecyclerViewOptimizer

/** Selection follows OK or tap. Merely exploring seasons keeps the current episode list. */
class SeasonAdapter(
    private val onSeasonClick: (Int) -> Unit,
    private val getEpisodeCount: (Int) -> Int,
    private var look: ClassicAppearance,
    private var accent: Int
) : ListAdapter<Int, SeasonAdapter.Holder>(object : DiffUtil.ItemCallback<Int>() {
    override fun areItemsTheSame(oldItem: Int, newItem: Int) = oldItem == newItem
    override fun areContentsTheSame(oldItem: Int, newItem: Int) = oldItem == newItem
}) {
    private var selectedSeason: Int? = null
    private var style = ClassicControlStyle(look, accent)

    fun updateTheme(appearance: ClassicAppearance, color: Int) {
        if (accent == color && look == appearance) return
        look = appearance
        accent = color
        style = ClassicControlStyle(appearance, color)
        notifyItemRangeChanged(0, itemCount, Unit)
    }

    fun setSelectedSeason(season: Int) {
        if (selectedSeason == season) return
        val previous = selectedSeason
        selectedSeason = season
        listOfNotNull(previous, season).forEach { number ->
            currentList.indexOf(number).takeIf { it >= 0 }?.let { notifyItemChanged(it, Unit) }
        }
    }

    override fun getItemViewType(position: Int) = RecyclerViewOptimizer.VIEW_TYPE_SEASON

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemSeasonBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    inner class Holder(private val binding: ItemSeasonBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(number: Int) {
            val root = binding.root
            val count = getEpisodeCount(number)
            val label = root.context.getString(R.string.series_season_format, number)
            val subtitle = root.resources.getQuantityString(R.plurals.series_episodes, count, count)
            binding.seasonContainer.tvSeasonLabel.text = label
            binding.seasonContainer.tvEpisodeCount.text = subtitle
            root.contentDescription = "$label, $subtitle"
            root.isSelected = selectedSeason == number
            style.applyRow(root)
            binding.selectionIndicator.background = FocusStyleHelper.createSelectionIndicator(accent)
            binding.selectionIndicator.isVisible = root.isSelected
            root.setOnClickListener { onSeasonClick(number) }
        }
    }
}
