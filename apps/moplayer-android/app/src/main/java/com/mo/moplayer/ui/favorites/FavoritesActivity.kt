package com.mo.moplayer.ui.favorites

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import com.mo.moplayer.ui.common.AutoFitGridLayoutManager
import android.view.View
import android.widget.Toast
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.mo.moplayer.R
import com.mo.moplayer.data.local.entity.FavoriteEntity
import com.mo.moplayer.data.repository.IptvRepository
import com.mo.moplayer.databinding.ActivityFavoritesBinding
import com.mo.moplayer.ui.common.BaseTvActivity
import com.mo.moplayer.ui.common.ContentMenuDetails
import com.mo.moplayer.ui.common.ContentMenuHelper
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.ui.livetv.LiveTvActivity
import com.mo.moplayer.ui.player.PlayerActivity
import com.mo.moplayer.ui.series.SeriesDetailActivity
import com.mo.moplayer.util.FocusStyleHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class FavoritesActivity : BaseTvActivity() {
    
    override val screenId: String = "favorites"

    private lateinit var binding: ActivityFavoritesBinding
    private val viewModel: FavoritesViewModel by viewModels()

    @Inject
    lateinit var repository: IptvRepository

    @Inject
    lateinit var recyclerViewOptimizer: com.mo.moplayer.util.RecyclerViewOptimizer

    private lateinit var favoritesAdapter: com.mo.moplayer.ui.favorites.adapters.FavoriteAdapter
    private var allFavorites: List<FavoriteEntity> = emptyList()
    private var selectedFilter: String? = null
    private var initialFocusDone = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFavoritesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // The list must exist before the default filter is applied, or opening Favorites crashes.
        setupRecyclerView()
        setupHeaderAndFilters()
        observeViewModel()

        binding.animatedBackground.pauseAnimation()
        binding.root.postDelayed({ binding.animatedBackground.resumeAnimation() }, 260L)
    }

    private fun setupHeaderAndFilters() {
        binding.btnBack.setOnClickListener { finish() }
        binding.chipFavAll.setOnClickListener { selectFavoritesFilter(null) }
        binding.chipFavChannels.setOnClickListener { selectFavoritesFilter("channel") }
        binding.chipFavMovies.setOnClickListener { selectFavoritesFilter("movie") }
        binding.chipFavSeries.setOnClickListener { selectFavoritesFilter("series") }
        selectFavoritesFilter(null)
    }

    private fun selectFavoritesFilter(filter: String?) {
        selectedFilter = filter
        updateFilterChipStyles(getAccentColor(), themeManager.appearance.value)
        applyFavoritesFilter(shouldAutoFocus = false)
    }

    private fun updateFilterChipStyles(color: Int, appearance: ClassicAppearance) {
        if (!::binding.isInitialized) return
        val chips = listOf(
            binding.chipFavAll to null,
            binding.chipFavChannels to "channel",
            binding.chipFavMovies to "movie",
            binding.chipFavSeries to "series"
        )
        chips.forEach { (chip, tag) ->
            val selected = selectedFilter == tag
            chip.isSelected = selected
            if (color != 0) {
                val padL = chip.paddingLeft
                val padT = chip.paddingTop
                val padR = chip.paddingRight
                val padB = chip.paddingBottom
                chip.background = FocusStyleHelper.createChipBackground(this, color, appearance)
                chip.setPadding(padL, padT, padR, padB)
                chip.setTextColor(
                    if (selected) FocusStyleHelper.readableForegroundColor(color)
                    else ContextCompat.getColor(this, R.color.htc_text_primary)
                )
            }
        }
        if (color != 0) {
            val padL = binding.tvFavoritesCount.paddingLeft
            val padT = binding.tvFavoritesCount.paddingTop
            val padR = binding.tvFavoritesCount.paddingRight
            val padB = binding.tvFavoritesCount.paddingBottom
            binding.tvFavoritesCount.background = FocusStyleHelper.createBadgePill(
                accentColor = color,
                fillAlpha = 32,
                strokeAlpha = 96,
                cornerRadiusDp = 999f,
                density = resources.displayMetrics.density
            )
            binding.tvFavoritesCount.setPadding(padL, padT, padR, padB)
        }
    }

    override fun getAnimatedBackground() = binding.animatedBackground

    private fun setupRecyclerView() {
        favoritesAdapter = com.mo.moplayer.ui.favorites.adapters.FavoriteAdapter(
            onItemClick = { favorite ->
                handleFavoriteClick(favorite)
            },
            onItemLongClick = { favorite ->
                showFavoriteContextMenu(favorite)
            },
            onItemLongPress = { favorite ->
                showFavoriteContextMenu(favorite)
            },
            onFavoriteShortcut = { favorite ->
                viewModel.removeFavorite(favorite)
            },
            themeManager = themeManager
        )

        binding.rvFavorites.apply {
            // Columns follow the grid's real width; each card fills its cell at poster ratio.
            val density = resources.displayMetrics.density
            val columnWidth = (FAVORITE_POSTER_WIDTH_DP * density).toInt() +
                resources.getDimensionPixelSize(com.mo.moplayer.R.dimen.card_margin) * 2
            layoutManager = AutoFitGridLayoutManager(
                this@FavoritesActivity, columnWidth, minColumns = 3, maxColumns = 10
            )
            adapter = favoritesAdapter
            recyclerViewOptimizer.optimizeChannelList(this)
            clipToPadding = false
            clipChildren = false
        }
    }

    private fun observeViewModel() {
        viewModel.favorites.observe(this) { favorites ->
            allFavorites = favorites
            applyFavoritesFilter(shouldAutoFocus = !initialFocusDone)
            initialFocusDone = true
        }

        viewModel.isLoading.observe(this) { isLoading ->
            binding.loadingOverlay.visibility = if (isLoading) View.VISIBLE else View.GONE
        }
    }

    private fun applyFavoritesFilter(shouldAutoFocus: Boolean) {
        if (!::favoritesAdapter.isInitialized) return
        val filter = selectedFilter
        val filtered = if (filter == null) {
            allFavorites
        } else {
            allFavorites.filter { it.contentType.equals(filter, ignoreCase = true) }
        }
        favoritesAdapter.submitList(filtered)
        binding.tvFavoritesCount.isVisible = filtered.isNotEmpty()
        binding.tvFavoritesCount.text = resources.getQuantityString(R.plurals.favorite_items, filtered.size, filtered.size)

        if (filtered.isEmpty()) {
            binding.emptyState.visibility = View.VISIBLE
            binding.rvFavorites.visibility = View.GONE
        } else {
            binding.emptyState.visibility = View.GONE
            binding.rvFavorites.visibility = View.VISIBLE
            if (shouldAutoFocus) {
                focusFirstFavorite()
            }
        }
    }

    private fun focusFirstFavorite() {
        if (binding.rvFavorites.hasFocus()) return

        binding.rvFavorites.post {
            binding.rvFavorites.scrollToPosition(0)
            binding.rvFavorites.postDelayed({
                binding.rvFavorites.getChildAt(0)?.requestFocus()
            }, 120L)
        }
    }

    private fun handleFavoriteClick(favorite: FavoriteEntity) {
        when (favorite.contentType.lowercase()) {
            "channel", "live" -> {
                startActivity(Intent(this, LiveTvActivity::class.java).apply {
                    putExtra(LiveTvActivity.EXTRA_CHANNEL_ID, favorite.contentId)
                })
            }
            "movie" -> {
                lifecycleScope.launch {
                    val playable = repository.resolvePlayableByFavorite(favorite.id)
                    if (playable == null) {
                        Toast.makeText(
                            this@FavoritesActivity,
                            getString(com.mo.moplayer.R.string.error_stream_failed),
                            Toast.LENGTH_SHORT
                        ).show()
                        return@launch
                    }
                    val intent = Intent(this@FavoritesActivity, PlayerActivity::class.java).apply {
                        putExtra(PlayerActivity.EXTRA_STREAM_URL, playable.streamUrl)
                        putExtra(PlayerActivity.EXTRA_TITLE, playable.title)
                        putExtra(PlayerActivity.EXTRA_TYPE, playable.type.name)
                        putExtra(PlayerActivity.EXTRA_CONTENT_ID, playable.contentId)
                        putExtra(PlayerActivity.EXTRA_POSTER_URL, playable.posterUrl)
                    }
                    startActivity(intent)
                }
            }
            "series" -> {
                val intent = Intent(this, SeriesDetailActivity::class.java).apply {
                    putExtra(SeriesDetailActivity.EXTRA_SERIES_ID, favorite.contentId)
                }
                startActivity(intent)
            }
        }
    }

    private fun showFavoriteContextMenu(favorite: FavoriteEntity) {
        lifecycleScope.launch {
            val details = when (favorite.contentType.lowercase()) {
                "movie" -> repository.getMovieById(favorite.contentId)?.let {
                    ContentMenuDetails(
                        description = it.plot,
                        duration = it.duration ?: ContentMenuDetails.formatDuration(this@FavoritesActivity, it.durationSeconds),
                        rating = it.rating,
                        year = it.year ?: it.releaseDate,
                        genre = it.genre
                    )
                }
                "series" -> repository.getSeriesById(favorite.contentId)?.let {
                    ContentMenuDetails(
                        description = it.plot,
                        rating = it.rating,
                        year = it.releaseDate,
                        genre = it.genre
                    )
                }
                else -> null
            }
            ContentMenuHelper(this@FavoritesActivity).showContentMenu(
                title = favorite.name,
                thumbnailUrl = favorite.iconUrl,
                isFavorite = true,
                details = details,
                onPlay = { handleFavoriteClick(favorite) },
                onToggleFavorite = { viewModel.removeFavorite(favorite) },
                onInfo = { handleFavoriteClick(favorite) }
            )
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                startActivity(Intent(this, com.mo.moplayer.ui.settings.SettingsActivity::class.java))
                return true
            }
            KeyEvent.KEYCODE_SEARCH -> {
                startActivity(Intent(this, com.mo.moplayer.ui.search.SearchActivity::class.java))
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        binding.animatedBackground.resumeAnimation()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val grid = binding.rvFavorites
            val layout = grid.layoutManager as? AutoFitGridLayoutManager
            if (layout?.handleLibraryKey(grid, null, event.keyCode) == true) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            (binding.rvFavorites.layoutManager as? AutoFitGridLayoutManager)?.releaseLibraryFocus()
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onPause() {
        (binding.rvFavorites.layoutManager as? AutoFitGridLayoutManager)?.releaseLibraryFocus()
        super.onPause()
        binding.animatedBackground.pauseAnimation()
    }

    override fun applyThemeToViews(color: Int) {
        super.applyThemeToViews(color)
        // Update adapter colors for focused items
        if (::favoritesAdapter.isInitialized) {
            favoritesAdapter.updateThemeColor(color)
        }
        updateFilterChipStyles(color, themeManager.appearance.value)
    }

    override fun onAppearanceChanged(appearance: ClassicAppearance) {
        super.onAppearanceChanged(appearance)
        updateFilterChipStyles(getAccentColor(), appearance)
    }

    private companion object {
        const val FAVORITE_POSTER_WIDTH_DP = 104
    }
}
