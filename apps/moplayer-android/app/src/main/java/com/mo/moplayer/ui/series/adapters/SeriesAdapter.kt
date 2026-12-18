package com.mo.moplayer.ui.series.adapters

import android.view.KeyEvent
import com.mo.moplayer.ui.common.design.ClassicPosterStyle
import android.view.View
import android.view.ViewGroup
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.mo.moplayer.R
import com.mo.moplayer.data.local.entity.SeriesEntity
import com.mo.moplayer.databinding.ItemContentCardBinding
import com.mo.moplayer.ui.common.PosterImageBinder
import com.mo.moplayer.ui.common.RemoteShortcutManager
import com.mo.moplayer.ui.common.design.TvCinematicTokens
import com.mo.moplayer.util.DevicePerformance
import com.mo.moplayer.util.FocusStyleHelper

class SeriesAdapter(
    private val onSeriesClick: (SeriesEntity) -> Unit,
    private val onSeriesFocused: (SeriesEntity) -> Unit,
    private val onSeriesLongClick: (SeriesEntity) -> Unit,
    private val onSeriesLongPress: ((SeriesEntity) -> Unit)? = null,
    private val onFavoriteShortcut: ((SeriesEntity) -> Unit)? = null,
    private val themeManager: com.mo.moplayer.util.ThemeManager
) : PagingDataAdapter<SeriesEntity, SeriesAdapter.SeriesViewHolder>(SeriesDiffCallback()) {

    private var recyclerView: RecyclerView? = null
    private var rowsMode = false

    fun setLayoutStyle(style: com.mo.moplayer.util.TvUiPreferences.LayoutStyle) {
        val rows = style == com.mo.moplayer.util.TvUiPreferences.LayoutStyle.ROWS
        if (rowsMode == rows) return
        rowsMode = rows
        // Explicit layout changes require different holders; metadata refreshes still use DiffUtil.
        notifyDataSetChanged()
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        this.recyclerView = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        this.recyclerView = null
    }

    /**
     * Update theme colors for focused items when theme changes
     */
    fun updateThemeColor(color: Int) {
        recyclerView?.let { rv ->
            for (i in 0 until rv.childCount) {
                val child = rv.getChildAt(i)
                val viewHolder = rv.getChildViewHolder(child)
                if (viewHolder is SeriesViewHolder && child.hasFocus()) {
                    viewHolder.updateFocusColors(color)
                }
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SeriesViewHolder {
        val wide = viewType == com.mo.moplayer.util.RecyclerViewOptimizer.VIEW_TYPE_SERIES_WIDE
        val binding = com.mo.moplayer.ui.common.PosterCardLayouts.inflate(parent, wide)
        return SeriesViewHolder(binding, wide)
    }

    override fun getItemViewType(position: Int): Int {
        return if (rowsMode) com.mo.moplayer.util.RecyclerViewOptimizer.VIEW_TYPE_SERIES_WIDE
            else com.mo.moplayer.util.RecyclerViewOptimizer.VIEW_TYPE_SERIES
    }

    override fun onBindViewHolder(holder: SeriesViewHolder, position: Int) {
        val series = getItem(position)
        holder.bind(series, position)
    }

    override fun onViewRecycled(holder: SeriesViewHolder) {
        holder.recycle()
        super.onViewRecycled(holder)
    }

    inner class SeriesViewHolder(
        private val binding: ItemContentCardBinding,
        private val wide: Boolean = false
    ) : RecyclerView.ViewHolder(binding.root) {
        private val posterStyle = ClassicPosterStyle(binding.root, binding.contentLayout, binding.tvTitle, themeManager)

        private var remoteShortcutManager: RemoteShortcutManager? = null
        private val poster = PosterImageBinder(binding.ivPoster)

        fun bind(series: SeriesEntity?, @Suppress("UNUSED_PARAMETER") position: Int) {
            posterStyle.refresh()
            // Reset all visible state so recycled views never show previous item data
            binding.tvTitle.text = series?.name?.takeIf { it.isNotBlank() } ?: binding.root.context.getString(R.string.unknown_title)
            binding.ratingBadge.visibility = View.GONE

            poster.bind(series?.seriesId, series?.cover, series?.name)
            if (series?.rating != null && series.rating > 0) {
                binding.tvRating.text = String.format("%.1f", series.rating)
                binding.ratingBadge.visibility = View.VISIBLE
            }

            binding.root.setOnClickListener {
                series?.let { onSeriesClick(it) }
            }

            // Keep long click listener for touch events
            binding.root.setOnLongClickListener {
                series?.let { onSeriesLongClick(it) }
                true
            }

            remoteShortcutManager?.reset()
            remoteShortcutManager = series?.let { safeSeries ->
                RemoteShortcutManager(
                    onShortOk = { onSeriesClick(safeSeries) },
                    onTripleOk = { onFavoriteShortcut?.invoke(safeSeries) },
                    onLongOk = { onSeriesLongPress?.invoke(safeSeries) }
                )
            }

            // Add key listener for D-Pad with proper long press detection
            binding.root.setOnKeyListener { _, keyCode, event ->
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (keyCode == KeyEvent.KEYCODE_MENU) {
                            series?.let { onSeriesLongPress?.invoke(it) }
                            return@setOnKeyListener true
                        }
                        // Consume DPAD_CENTER/ENTER to prevent automatic click
                        // This allows LongPressDetector to handle short/long press properly
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                            return@setOnKeyListener event?.let { ev ->
                                remoteShortcutManager?.onKeyEvent(keyCode, ev) ?: false
                            } ?: false
                        }
                        false
                    }
                    KeyEvent.ACTION_UP -> {
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                            return@setOnKeyListener event?.let { ev ->
                                remoteShortcutManager?.onKeyEvent(keyCode, ev) ?: false
                            } ?: false
                        }
                        false
                    }
                    else -> false
                }
            }

            binding.root.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    series?.let { onSeriesFocused(it) }
                }
                animateFocus(hasFocus)
            }
        }

        fun recycle() {
            remoteShortcutManager?.reset()
            remoteShortcutManager = null
            poster.clear()
        }

        private fun animateFocus(hasFocus: Boolean) {
            if (DevicePerformance.isLow(binding.root.context)) {
                if (hasFocus) {
                    val accent = themeManager.currentAccentColor.value
                    binding.focusBorder?.background =
                        FocusStyleHelper.createFocusBorder(accent, binding.root.resources.displayMetrics.density)
                }
                binding.posterCard?.elevation = 0f
                binding.focusGlow?.alpha = 0f
                binding.focusBorder?.alpha = if (hasFocus) 1f else 0f
                return
            }
            val scale = if (hasFocus && !wide) TvCinematicTokens.FOCUS_SCALE else 1.0f
            val elevation = if (hasFocus) TvCinematicTokens.CARD_ELEVATION_FOCUSED else TvCinematicTokens.CARD_ELEVATION_REST
            val glowAlpha = if (hasFocus && !wide) 1f else 0f
            val borderAlpha = if (hasFocus) 1f else 0f
            val duration = TvCinematicTokens.FOCUS_IN_DURATION_MS

            // Apply dynamic colors from ThemeManager
            if (hasFocus) {
                val accentColor = themeManager.currentAccentColor.value
                binding.focusBorder?.background = FocusStyleHelper.createFocusBorder(accentColor, binding.root.resources.displayMetrics.density)
                binding.focusGlow?.background = FocusStyleHelper.createFocusGlow(accentColor, binding.root.resources.displayMetrics.density)
            }

            binding.contentLayout.animate()
                .scaleX(scale)
                .scaleY(scale)
                .setDuration(duration)
                .setInterpolator(TvCinematicTokens.FOCUS_INTERPOLATOR)
                .start()

            // Elevation
            binding.posterCard?.elevation = elevation

            // Focus glow animation
            binding.focusGlow?.animate()
                ?.alpha(glowAlpha)
                ?.setDuration(duration)
                ?.start()

            // Focus border animation
            binding.focusBorder?.animate()
                ?.alpha(borderAlpha)
                ?.setDuration(duration)
                ?.start()

        }

        /**
         * Update focus colors when theme changes
         */
        fun updateFocusColors(color: Int) {
            posterStyle.refresh()
            if (binding.root.hasFocus()) {
                binding.focusBorder?.background = FocusStyleHelper.createFocusBorder(color, binding.root.resources.displayMetrics.density)
                binding.focusGlow?.background = FocusStyleHelper.createFocusGlow(color, binding.root.resources.displayMetrics.density)
            }
        }
    }

    class SeriesDiffCallback : DiffUtil.ItemCallback<SeriesEntity>() {
        override fun areItemsTheSame(oldItem: SeriesEntity, newItem: SeriesEntity): Boolean {
            return oldItem.seriesId == newItem.seriesId
        }

        override fun areContentsTheSame(oldItem: SeriesEntity, newItem: SeriesEntity): Boolean {
            return oldItem == newItem
        }
    }
}
