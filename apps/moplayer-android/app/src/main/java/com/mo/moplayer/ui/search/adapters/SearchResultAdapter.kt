package com.mo.moplayer.ui.search.adapters

import android.view.KeyEvent
import com.mo.moplayer.ui.common.design.ClassicPosterStyle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.mo.moplayer.R
import com.mo.moplayer.databinding.ItemSearchResultBinding
import com.mo.moplayer.ui.common.RemoteShortcutManager
import com.mo.moplayer.ui.common.design.TvCinematicTokens
import com.mo.moplayer.ui.search.SearchViewModel.SearchResult
import com.mo.moplayer.ui.common.PosterImageBinder

class SearchResultAdapter(
    private val onItemClick: (SearchResult) -> Unit,
    private val onItemFocused: (SearchResult) -> Unit,
    private val onItemLongPress: ((SearchResult) -> Unit)? = null,
    private val onFavoriteShortcut: ((SearchResult) -> Unit)? = null,
    private val themeManager: com.mo.moplayer.util.ThemeManager
) : ListAdapter<SearchResult, SearchResultAdapter.SearchResultViewHolder>(SearchResultDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SearchResultViewHolder {
        val binding = ItemSearchResultBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        com.mo.moplayer.ui.common.PosterCardSizing.fitGridCell(binding.root, parent)
        return SearchResultViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SearchResultViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewRecycled(holder: SearchResultViewHolder) {
        holder.recycle()
        super.onViewRecycled(holder)
    }

    inner class SearchResultViewHolder(
        private val binding: ItemSearchResultBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        private val posterStyle = ClassicPosterStyle(binding.root, binding.root, binding.tvTitle, themeManager)

        private val poster = PosterImageBinder(binding.ivPoster)
        private var showingLogo = false
        private var remoteShortcutManager: RemoteShortcutManager? = null

        fun bind(result: SearchResult) {
            posterStyle.refresh()
            when (result) {
                is SearchResult.Channel -> bindChannel(result)
                is SearchResult.Movie -> bindMovie(result)
                is SearchResult.Series -> bindSeries(result)
            }

            binding.root.setOnClickListener { onItemClick(result) }

            remoteShortcutManager?.reset()
            remoteShortcutManager = RemoteShortcutManager(
                onShortOk = { onItemClick(result) },
                onTripleOk = { onFavoriteShortcut?.invoke(result) },
                onLongOk = { onItemLongPress?.invoke(result) }
            )

            // Add key listener for D-Pad with proper long press detection
            binding.root.setOnKeyListener { _, keyCode, event ->
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (keyCode == KeyEvent.KEYCODE_MENU) {
                            onItemLongPress?.invoke(result)
                            return@setOnKeyListener true
                        }
                        // Consume DPAD_CENTER/ENTER to prevent automatic click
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

            binding.root.setOnFocusChangeListener { v, hasFocus ->
                if (hasFocus) onItemFocused(result)
                animateFocus(v, hasFocus)
            }
        }

        private fun bindChannel(result: SearchResult.Channel) {
            val channel = result.channel
            binding.tvTitle.text = channel.name
            binding.tvType.setText(R.string.nav_live)
            binding.tvType.setTextColor(0xFFFFB6AC.toInt())
            binding.ratingBadge.visibility = View.GONE

            bindLogo(channel.streamIcon)
        }

        private fun bindMovie(result: SearchResult.Movie) {
            val movie = result.movie
            binding.tvTitle.text = movie.name
            binding.tvType.setText(R.string.spotlight_type_movie)
            binding.tvType.setTextColor(0xFFADF4EF.toInt())

            if (movie.rating != null && movie.rating > 0) {
                binding.tvRating.text = String.format("%.1f", movie.rating)
                binding.ratingBadge.visibility = View.VISIBLE
            } else {
                binding.ratingBadge.visibility = View.GONE
            }

            bindCover("movie:" + movie.movieId, movie.streamIcon, movie.name)
        }

        private fun bindSeries(result: SearchResult.Series) {
            val series = result.series
            binding.tvTitle.text = series.name
            binding.tvType.setText(R.string.spotlight_type_series)
            binding.tvType.setTextColor(0xFFDDCEFF.toInt())

            if (series.rating != null && series.rating > 0) {
                binding.tvRating.text = String.format("%.1f", series.rating)
                binding.ratingBadge.visibility = View.VISIBLE
            } else {
                binding.ratingBadge.visibility = View.GONE
            }

            bindCover("series:" + series.seriesId, series.cover, series.name)
        }

        private fun clearLogo() {
            if (!showingLogo) return
            val image = binding.ivPoster
            Glide.with(image.context.applicationContext).clear(image)
            image.setPadding(0, 0, 0, 0)
            image.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            image.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            showingLogo = false
        }

        private fun bindCover(id: String, url: String?, title: String) {
            clearLogo()
            poster.bind(id, url, title)
        }

        private fun bindLogo(url: String?) {
            // A recycled holder must never let a late logo replace a film, or vice versa.
            clearLogo()
            poster.clear()
            showingLogo = true
            val image = binding.ivPoster
            val pad = (image.resources.displayMetrics.density * 14).toInt()
            image.setPadding(pad, pad, pad, pad)
            image.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            image.setBackgroundColor(0xFF0E1A2E.toInt())
            image.setImageResource(R.drawable.ic_placeholder_channel)
            if (!url.isNullOrBlank() && com.mo.moplayer.util.GlideHelper.isValidContextForGlide(image.context)) {
                Glide.with(image.context).load(url).override(240, 360).fitCenter().dontAnimate()
                    .placeholder(R.drawable.ic_placeholder_channel)
                    .error(R.drawable.ic_placeholder_channel)
                    .into(image)
            }
        }

        fun recycle() {
            remoteShortcutManager?.reset()
            clearLogo()
            poster.clear()
        }

        private fun animateFocus(view: View, hasFocus: Boolean) {
            val scale = if (hasFocus) TvCinematicTokens.FOCUS_SCALE else 1.0f
            val elevation = if (hasFocus) TvCinematicTokens.CARD_ELEVATION_FOCUSED else TvCinematicTokens.CARD_ELEVATION_REST

            if (com.mo.moplayer.util.DevicePerformance.isLow(view.context)) return
            view.animate()
                .scaleX(scale)
                .scaleY(scale)
                .setDuration(TvCinematicTokens.FOCUS_IN_DURATION_MS)
                .setInterpolator(TvCinematicTokens.FOCUS_INTERPOLATOR)
                .start()

            view.elevation = elevation
        }
    }

    class SearchResultDiffCallback : DiffUtil.ItemCallback<SearchResult>() {
        override fun areItemsTheSame(oldItem: SearchResult, newItem: SearchResult): Boolean {
            return when {
                oldItem is SearchResult.Channel && newItem is SearchResult.Channel ->
                    oldItem.channel.channelId == newItem.channel.channelId
                oldItem is SearchResult.Movie && newItem is SearchResult.Movie ->
                    oldItem.movie.movieId == newItem.movie.movieId
                oldItem is SearchResult.Series && newItem is SearchResult.Series ->
                    oldItem.series.seriesId == newItem.series.seriesId
                else -> false
            }
        }

        override fun areContentsTheSame(oldItem: SearchResult, newItem: SearchResult): Boolean {
            return oldItem == newItem
        }
    }
}
