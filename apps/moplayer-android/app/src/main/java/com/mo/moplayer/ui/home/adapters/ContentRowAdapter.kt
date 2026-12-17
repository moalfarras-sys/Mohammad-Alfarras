package com.mo.moplayer.ui.home.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.View
import kotlin.math.roundToInt
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.mo.moplayer.databinding.ItemContentRowBinding
import com.mo.moplayer.ui.home.ContentItem
import com.mo.moplayer.ui.home.ContentRow

class ContentRowAdapter(
    private val onItemClick: (ContentItem) -> Unit,
    private val onItemFocused: (ContentItem) -> Unit,
    private val onItemLongPress: ((ContentItem) -> Unit)? = null,
    private val onFavoriteShortcut: ((ContentItem) -> Unit)? = null,
    private val themeManager: com.mo.moplayer.util.ThemeManager,
    private val tvUiPreferences: com.mo.moplayer.util.TvUiPreferences,
    private val recyclerViewOptimizer: com.mo.moplayer.util.RecyclerViewOptimizer? = null
) : ListAdapter<ContentRow, ContentRowAdapter.RowViewHolder>(RowDiffCallback()) {

    init {
        setHasStableIds(true)
    }

    private var recyclerView: RecyclerView? = null
    private var posterSize = com.mo.moplayer.util.TvUiPreferences.PosterSize.MEDIUM
    private var animationsEnabled = true
    private val viewportListener = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
        if (bottom - top != oldBottom - oldTop) fitVisibleRows()
    }

    private fun fitVisibleRows() {
        recyclerView?.let { view ->
            for (index in 0 until view.childCount) {
                (view.getChildViewHolder(view.getChildAt(index)) as? RowViewHolder)?.fitInViewport()
            }
        }
    }

    override fun onCurrentListChanged(previousList: MutableList<ContentRow>, currentList: MutableList<ContentRow>) {
        super.onCurrentListChanged(previousList, currentList)
        fitVisibleRows()
    }

    override fun getItemId(position: Int): Long {
        return getItem(position).id.hashCode().toLong()
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        this.recyclerView = recyclerView
        recyclerView.addOnLayoutChangeListener(viewportListener)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        recyclerView.removeOnLayoutChangeListener(viewportListener)
        this.recyclerView = null
    }

    /**
     * Update theme colors for nested adapters when theme changes
     */
    fun updateThemeColor(color: Int) {
        recyclerView?.let { rv ->
            for (i in 0 until rv.childCount) {
                val child = rv.getChildAt(i)
                val viewHolder = rv.getChildViewHolder(child)
                if (viewHolder is RowViewHolder) {
                    viewHolder.updateHeading(color)
                    viewHolder.itemAdapter.updateThemeColor(color)
                }
            }
        }
    }

    fun updateAppearance() {
        recyclerView?.let { rv ->
            for (i in 0 until rv.childCount) {
                (rv.getChildViewHolder(rv.getChildAt(i)) as? RowViewHolder)?.let { holder ->
                    holder.itemAdapter.updateAppearance()
                    holder.refit()
                }
            }
        }
    }

    fun updateUiPreferences(
        posterSize: com.mo.moplayer.util.TvUiPreferences.PosterSize,
        animationsEnabled: Boolean
    ) {
        if (this.posterSize == posterSize && this.animationsEnabled == animationsEnabled) return
        this.posterSize = posterSize
        this.animationsEnabled = animationsEnabled
        recyclerView?.let { rv ->
            for (i in 0 until rv.childCount) {
                (rv.getChildViewHolder(rv.getChildAt(i)) as? RowViewHolder)
                    ?.itemAdapter?.updateUiPreferences(posterSize, animationsEnabled)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowViewHolder {
        val binding = ItemContentRowBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return RowViewHolder(binding)
    }

    override fun onBindViewHolder(holder: RowViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class RowViewHolder(
        private val binding: ItemContentRowBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        val itemAdapter = ContentItemAdapter(
            onItemClick = onItemClick,
            onItemFocused = onItemFocused,
            onItemLongPress = onItemLongPress,
            onFavoriteShortcut = onFavoriteShortcut,
            themeManager = themeManager,
            tvUiPreferences = tvUiPreferences
        )

        init {
            binding.rvRowItems.apply {
                layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
                adapter = itemAdapter
                setHasFixedSize(true)
                recyclerViewOptimizer?.optimizeHorizontalList(this)
                // Library refreshes update existing cards without fading entire rows.
                itemAnimator = null
                preserveFocusAfterLayout = true
                // Focus stays on cards only - rvRowItems must not steal focus
            }
        }

        private var lastViewportWidth = -1
        private var lastViewportHeight = -1
        private var lastFittedItemCount = -1
        private var lastMeasuredTitle: CharSequence? = null
        private var lastMeasuredTitleHeight = 0
        private var lastTall: Boolean? = null

        /** Forces the next fit, e.g. after the look switched between tall and compact cards. */
        fun refit() {
            lastViewportWidth = -1
            fitInViewport()
        }

        /** Budget against the real viewport and font metrics, including older phone insets. */
        fun fitInViewport() {
            val viewport = recyclerView ?: return
            val available = viewport.height - viewport.paddingTop - viewport.paddingBottom
            if (available <= 0 || itemCount == 0) return
            val viewportWidth = viewport.width
            val titleText = binding.tvRowTitle.text
            val tall = themeManager.appearance.value.homeStyle.tallCards
            if (
                viewportWidth == lastViewportWidth &&
                available == lastViewportHeight &&
                itemCount == lastFittedItemCount &&
                titleText == lastMeasuredTitle &&
                tall == lastTall
            ) {
                return
            }
            lastTall = tall
            val density = binding.root.resources.displayMetrics.density
            val titleMargins = binding.tvRowTitle.layoutParams as ViewGroup.MarginLayoutParams
            if (viewportWidth != lastViewportWidth || titleText != lastMeasuredTitle) {
                binding.tvRowTitle.measure(
                    View.MeasureSpec.makeMeasureSpec((viewportWidth - titleMargins.leftMargin - titleMargins.rightMargin).coerceAtLeast(1), View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                lastMeasuredTitleHeight = binding.tvRowTitle.measuredHeight
                lastMeasuredTitle = titleText
            }
            lastViewportWidth = viewportWidth
            lastViewportHeight = available
            lastFittedItemCount = itemCount
            val heading = lastMeasuredTitleHeight + titleMargins.topMargin + titleMargins.bottomMargin
            val padding = binding.root.paddingTop + binding.root.paddingBottom
            val railPadding = binding.rvRowItems.paddingTop + binding.rvRowItems.paddingBottom
            // Every shelf in a lens shares the viewport, including the resume row above the dock.
            val preferred = (if (tall) 214 else if (itemCount <= 2) 176 else 80).times(density).roundToInt()
            val minimum = (28 * density).roundToInt() + railPadding
            val fit = available / itemCount - heading - padding
            val rail = fit.coerceIn(minimum.coerceAtMost(preferred), preferred)
            if (binding.rvRowItems.layoutParams.height != rail) {
                binding.rvRowItems.layoutParams = binding.rvRowItems.layoutParams.apply { height = rail }
            }
            itemAdapter.updateCardHeight(rail - railPadding)
        }

        private var headingColor: Int? = null

        fun updateHeading(color: Int) {
            if (headingColor == color) return
            headingColor = color
            val density = itemView.resources.displayMetrics.density
            val marker = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(androidx.core.graphics.ColorUtils.blendARGB(color, android.graphics.Color.WHITE, 0.42f), color)
            ).apply {
                cornerRadius = 2f * density
                setSize((3 * density).roundToInt(), (13 * density).roundToInt())
            }
            binding.tvRowTitle.compoundDrawablePadding = (8 * density).roundToInt()
            binding.tvRowTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(marker, null, null, null)
        }

        fun bind(row: ContentRow) {
            updateHeading(themeManager.currentAccentColor.value)
            itemAdapter.updateUiPreferences(posterSize, animationsEnabled)
            binding.tvRowTitle.text = row.title
            fitInViewport()
            itemAdapter.submitList(ArrayList(row.items))
        }
    }

    class RowDiffCallback : DiffUtil.ItemCallback<ContentRow>() {
        override fun areItemsTheSame(oldItem: ContentRow, newItem: ContentRow): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: ContentRow, newItem: ContentRow): Boolean {
            return oldItem == newItem
        }
    }
}
