package com.mo.moplayer.ui.movies

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.mo.moplayer.ui.common.AutoFitGridLayoutManager
import com.mo.moplayer.ui.common.LibraryReturnFocus
import com.mo.moplayer.R
import com.mo.moplayer.data.local.entity.MovieEntity
import com.mo.moplayer.databinding.ActivityMoviesBinding
import com.mo.moplayer.databinding.PanelMoviePreviewBinding
import com.mo.moplayer.ui.common.BaseTvActivity
import com.mo.moplayer.ui.common.ContentMenuDetails
import com.mo.moplayer.ui.common.ContentMenuHelper
import com.mo.moplayer.data.repository.IptvRepository
import com.mo.moplayer.ui.movies.adapters.CategoryAdapter
import com.mo.moplayer.ui.movies.adapters.MovieAdapter
import com.mo.moplayer.ui.player.PlayerActivity
import com.mo.moplayer.ui.widgets.AnimatedBackground
import com.mo.moplayer.ui.common.design.TvCinematicTokens
import androidx.lifecycle.lifecycleScope
import androidx.paging.LoadState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MoviesActivity : BaseTvActivity() {
    
    override val screenId: String = "movies"

    private lateinit var binding: ActivityMoviesBinding
    private val viewModel: MoviesViewModel by viewModels()
    
    @Inject
    lateinit var repository: IptvRepository
    
    @Inject
    lateinit var playerPreferences: com.mo.moplayer.util.PlayerPreferences

    @Inject
    lateinit var recyclerViewOptimizer: com.mo.moplayer.util.RecyclerViewOptimizer

    @Inject
    lateinit var networkErrorHandler: com.mo.moplayer.util.NetworkErrorHandler

    @Inject
    lateinit var tvUiPreferences: com.mo.moplayer.util.TvUiPreferences

    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var movieAdapter: MovieAdapter
    private val returnFocus = LibraryReturnFocus { movieAdapter.peek(it)?.movieId }
    
    // Preview panel
    private lateinit var previewBinding: PanelMoviePreviewBinding
    private var currentPreviewMovie: MovieEntity? = null
    private var isPreviewVisible = false
    private var serverId: Long = 0
    
    // Debouncing for preview updates
    private var previewUpdateJob: Job? = null
    
    override fun getAnimatedBackground(): AnimatedBackground? {
        return try { binding.animatedBackground } catch (e: Exception) { null }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep the grid width stable while Android restores the immersive system bars.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMoviesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Get server ID
        lifecycleScope.launch {
            repository.getActiveServerSync()?.let { server ->
                serverId = server.id
            }
        }

        setupPreviewPanel()
        setupCategoryList()
        setupMovieGrid()
        setupSearchButton()
        observeViewModel()

        previewBinding.previewPanel.clipToOutline = true
        // Narrow phones keep the grid and drop the side preview. Elsewhere its space is reserved
        // from the start, so the grid keeps its columns when the first card is focused.
        previewEnabled = resources.configuration.screenWidthDp >= MIN_PREVIEW_SCREEN_DP
        previewBinding.previewPanel.visibility = if (previewEnabled) View.INVISIBLE else View.GONE
        binding.animatedBackground.pauseAnimation()
        binding.root.postDelayed({ binding.animatedBackground.resumeAnimation() }, 320L)
    }
    
    private fun setupPreviewPanel() {
        previewBinding = PanelMoviePreviewBinding.bind(binding.root.findViewById(R.id.previewPanel))
        
        // Setup click listeners
        previewBinding.btnPreviewPlay.setOnClickListener {
            currentPreviewMovie?.let { playMovie(it) }
        }
        
        previewBinding.btnPreviewResume.setOnClickListener {
            currentPreviewMovie?.let { playMovie(it) }
        }
        
        previewBinding.btnPreviewFavorite.setOnClickListener {
            currentPreviewMovie?.let { 
                viewModel.toggleFavorite(it)
                updateFavoriteButton(it)
            }
        }
        
        previewBinding.btnPreviewTrailer.setOnClickListener {
            currentPreviewMovie?.let { movie ->
                if (!movie.youtubeTrailer.isNullOrEmpty()) {
                    playTrailer(movie.youtubeTrailer)
                } else {
                    Toast.makeText(this, R.string.error_trailer_not_available, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    
    private fun showPreviewPanel() {
        if (!previewEnabled) return
        if (!isPreviewVisible) {
            isPreviewVisible = true
            previewBinding.previewPanel.visibility = View.VISIBLE
            previewBinding.previewPanel.alpha = 0f
            previewBinding.previewPanel.translationX = 32f
            previewBinding.previewPanel.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(TvCinematicTokens.ENTER_EXIT_DURATION_MS)
                .setInterpolator(TvCinematicTokens.FOCUS_INTERPOLATOR)
                .start()
        }
    }
    
    private fun hidePreviewPanel() {
        if (isPreviewVisible) {
            isPreviewVisible = false
            previewBinding.previewPanel.animate()
                .alpha(0f)
                .translationX(32f)
                .setDuration(TvCinematicTokens.ENTER_EXIT_DURATION_MS)
                .setInterpolator(TvCinematicTokens.EXIT_INTERPOLATOR)
                .withEndAction {
                    previewBinding.previewPanel.visibility = View.GONE
                    previewBinding.previewPanel.translationX = 0f
                    previewBinding.previewPanel.alpha = 1f
                }
                .start()
        }
    }
    
    private var previewBackdropJob: Job? = null
    private var previewEnabled = true
    private var detailsJob: Job? = null
    /** Details fetched for the preview, kept in memory only (refreshMovieDetails(persist = false)). */
    private val previewDetails = android.util.LruCache<String, MovieEntity>(96)
    private val detailsRequested = HashSet<String>()
    private var ambientUrl: String? = null

    private fun updateMoviePreview(listed: MovieEntity) {
        val movie = previewDetails.get(listed.movieId) ?: listed
        currentPreviewMovie = movie
        showPreviewPanel()
        requestDetailsIfMissing(movie)

        val lowTier = com.mo.moplayer.util.DevicePerformance.isLow(this)
        val backdropW = if (lowTier) 640 else 960
        val backdropH = if (lowTier) 360 else 540
        val posterW = if (lowTier) 240 else 360
        val posterH = if (lowTier) 360 else 540

        // Load backdrop image with debounced lazy loading, bounded decode size, and disk caching
        previewBackdropJob?.cancel()
        previewBackdropJob = lifecycleScope.launch {
            delay(120)
            if (com.mo.moplayer.util.GlideHelper.isValidContextForGlide(this@MoviesActivity)) {
                val url = movie.backdrop?.takeIf { it.isNotEmpty() } ?: movie.streamIcon?.takeIf { it.isNotEmpty() }
                val cover = com.mo.moplayer.ui.common.PosterPlaceholderDrawable(movie.name)
                Glide.with(this@MoviesActivity)
                    .load(url)
                    .override(backdropW, backdropH)
                    .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL)
                    .placeholder(cover)
                    .error(cover)
                    .centerCrop()
                    .into(previewBinding.ivPreviewBackdrop)
                updateAmbientBackdrop(url)
            }
        }

        // Load large poster with bounded decode size and disk caching
        if (com.mo.moplayer.util.GlideHelper.isValidContextForGlide(this@MoviesActivity)) {
            val cover = com.mo.moplayer.ui.common.PosterPlaceholderDrawable(movie.name)
            Glide.with(this)
                .load(movie.streamIcon?.takeIf { it.isNotEmpty() })
                .override(posterW, posterH)
                .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL)
                .placeholder(cover)
                .error(cover)
                .centerCrop()
                .into(previewBinding.ivPreviewPoster)
        }
        
        // Set title
        previewBinding.previewSynopsis.scrollTo(0, 0)
        previewBinding.tvPreviewTitle.text = movie.name
        
        // Set rating
        if (movie.rating != null && movie.rating > 0) {
            previewBinding.ratingBadge.visibility = View.VISIBLE
            previewBinding.tvPreviewRating.text = String.format(java.util.Locale.US, "%.1f", movie.rating)
        } else {
            previewBinding.ratingBadge.visibility = View.GONE
        }
        
        // Set year
        if (!movie.year.isNullOrEmpty()) {
            previewBinding.tvPreviewYear.visibility = View.VISIBLE
            previewBinding.tvPreviewYear.text = movie.year
        } else {
            previewBinding.tvPreviewYear.visibility = View.GONE
        }
        
        val minutes = com.mo.moplayer.util.runtimeMinutes(movie.durationSeconds, movie.duration)
        previewBinding.tvPreviewDuration.visibility = if (minutes != null) View.VISIBLE else View.GONE
        if (minutes != null) previewBinding.tvPreviewDuration.text = com.mo.moplayer.util.formatRuntime(this, minutes)
        
        // Set genre
        if (!movie.genre.isNullOrEmpty()) {
            previewBinding.tvPreviewGenre.visibility = View.VISIBLE
            previewBinding.tvPreviewGenre.text = movie.genre.split(',', '/', '|').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" · ")
        } else {
            previewBinding.tvPreviewGenre.visibility = View.GONE
        }
        
        // Set plot/description
        when {
            !movie.plot.isNullOrEmpty() -> {
                previewBinding.tvPreviewPlot.visibility = View.VISIBLE
                previewBinding.tvPreviewPlot.text = movie.plot
            }
            // Details are on their way; an empty line is calmer than "no description" flashing.
            movie.movieId in detailsRequested && previewDetails.get(movie.movieId) == null ->
                previewBinding.tvPreviewPlot.visibility = View.GONE
            else -> {
                previewBinding.tvPreviewPlot.visibility = View.VISIBLE
                previewBinding.tvPreviewPlot.text = getString(R.string.preview_no_description)
            }
        }
        
        // Set director
        if (!movie.director.isNullOrEmpty()) {
            previewBinding.tvPreviewDirector.visibility = View.VISIBLE
            previewBinding.tvPreviewDirector.text = getString(R.string.preview_director, movie.director)
        } else {
            previewBinding.tvPreviewDirector.visibility = View.GONE
        }
        
        // Set cast
        if (!movie.cast.isNullOrEmpty()) {
            previewBinding.tvPreviewCast.visibility = View.VISIBLE
            previewBinding.tvPreviewCast.text = getString(R.string.preview_cast, movie.cast)
        } else {
            previewBinding.tvPreviewCast.visibility = View.GONE
        }
        
        // Set release date
        // The year chip already says when; the full date only helps when no year is known.
        if (!movie.releaseDate.isNullOrEmpty() && movie.year.isNullOrEmpty()) {
            previewBinding.tvPreviewReleaseDate.visibility = View.VISIBLE
            previewBinding.tvPreviewReleaseDate.text = getString(R.string.preview_release_date, movie.releaseDate)
        } else {
            previewBinding.tvPreviewReleaseDate.visibility = View.GONE
        }
        
        // Show/hide resume button
        if (movie.lastWatchedPosition > 0) {
            previewBinding.btnPreviewResume.visibility = View.VISIBLE
            previewBinding.progressOverlay.visibility = View.VISIBLE
            val progress = if (movie.durationSeconds != null && movie.durationSeconds > 0) {
                ((movie.lastWatchedPosition / 1000.0) / movie.durationSeconds * 100).toInt()
            } else {
                0
            }
            previewBinding.progressBar.progress = progress
        } else {
            previewBinding.btnPreviewResume.visibility = View.GONE
            previewBinding.progressOverlay.visibility = View.GONE
        }
        
        // Show/hide trailer button
        if (!movie.youtubeTrailer.isNullOrEmpty()) {
            previewBinding.btnPreviewTrailer.visibility = View.VISIBLE
        } else {
            previewBinding.btnPreviewTrailer.visibility = View.GONE
        }
        
        // Update favorite button
        updateFavoriteButton(movie)
    }
    
    /**
     * Provider lists carry no plot or runtime. When the viewer stays on a title, its details are
     * fetched once without touching the database (a write would reload the paged grid).
     */
    private fun requestDetailsIfMissing(movie: MovieEntity) {
        detailsJob?.cancel()
        val complete = !movie.plot.isNullOrBlank() &&
            com.mo.moplayer.util.runtimeMinutes(movie.durationSeconds, movie.duration) != null
        if (complete || movie.movieId in detailsRequested) return
        detailsJob = lifecycleScope.launch {
            delay(DETAILS_DELAY_MS)
            detailsRequested += movie.movieId
            val refreshed = repository.refreshMovieDetails(movie, persist = false)
            val details = (refreshed as? com.mo.moplayer.util.Resource.Success)?.data ?: run {
                if (currentPreviewMovie?.movieId == movie.movieId) updateMoviePreview(movie)
                return@launch
            }
            previewDetails.put(movie.movieId, details)
            if (currentPreviewMovie?.movieId == movie.movieId) updateMoviePreview(details)
        }
    }

    /** The focused title's art as soft ambience. A tiny decode, stretched, reads as a blur. */
    private fun updateAmbientBackdrop(url: String?) {
        if (com.mo.moplayer.util.DevicePerformance.isLow(this) || url.isNullOrEmpty() || url == ambientUrl) return
        if (!com.mo.moplayer.util.GlideHelper.isValidContextForGlide(this)) return
        ambientUrl = url
        Glide.with(this).load(url)
            .override(192, 108)
            .centerCrop()
            .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL)
            .transition(com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions.withCrossFade(260))
            .into(binding.ivAmbientBackdrop)
        if (binding.ivAmbientBackdrop.alpha < 1f) {
            binding.ambientScrim.visibility = View.VISIBLE
            binding.ivAmbientBackdrop.animate().alpha(1f).setDuration(320L).start()
        }
    }

    private fun updateHeaderCount() {
        val id = viewModel.selectedCategory.value?.categoryId ?: "all"
        val count = viewModel.categoryCounts.value?.get(id) ?: 0
        binding.tvItemCount.visibility = if (count > 0) View.VISIBLE else View.GONE
        if (count > 0) binding.tvItemCount.text = titleCount(count)
    }

    private fun titleCount(count: Int): String = resources.getQuantityString(
        R.plurals.browse_title_count, count, CategoryAdapter.formatCount(count)
    )

    private fun updateFavoriteButton(movie: MovieEntity) {
        lifecycleScope.launch {
            val isFavorite = repository.isFavorite(serverId, movie.movieId).first()
            previewBinding.btnPreviewFavorite.setImageResource(
                if (isFavorite) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_border
            )
        }
    }
    
    private fun playTrailer(youtubeTrailer: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(youtubeTrailer))
            startActivity(Intent.createChooser(intent, getString(R.string.trailer)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.error_trailer_not_available, Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupSearchButton() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnSearch.setOnClickListener {
            openSearch()
        }
    }

    private fun openSearch() {
        val intent = Intent(this, com.mo.moplayer.ui.search.SearchActivity::class.java).apply {
            putExtra("content_type", "movie")
        }
        startActivity(intent)
    }

    private fun setupCategoryList() {
        categoryAdapter = CategoryAdapter(
            onCategoryClick = { category ->
                viewModel.selectCategory(category)
            },
            onCategoryFocused = { category ->
                // Preview category content
            }
        )

        binding.rvCategories.apply {
            layoutManager = LinearLayoutManager(this@MoviesActivity)
            adapter = categoryAdapter
            recyclerViewOptimizer.optimizeVerticalList(this)
        }
    }

    private fun setupMovieGrid() {
        movieAdapter = MovieAdapter(
            onMovieClick = { movie ->
                playMovie(movie)
            },
            onMovieFocused = { movie ->
                // Debounce preview updates
                previewUpdateJob?.cancel()
                previewUpdateJob = lifecycleScope.launch {
                    delay(if (com.mo.moplayer.util.DevicePerformance.isLow(this@MoviesActivity)) 380L else 200L)
                    updateMoviePreview(movie)
                }
            },
            onMovieLongClick = { movie ->
                viewModel.toggleFavorite(movie)
            },
            onMovieLongPress = { movie ->
                showMovieContextMenu(movie)
            },
            onFavoriteShortcut = { movie ->
                viewModel.toggleFavorite(movie)
            },
            themeManager = themeManager
        )

        binding.rvMovies.apply {
            layoutManager = posterGridLayoutManager(tvUiPreferences.posterMetrics(com.mo.moplayer.util.TvUiPreferences.PosterSize.MEDIUM).widthDp)
            adapter = movieAdapter
            setHasFixedSize(true)
            recyclerViewOptimizer.optimizeChannelList(this)
            itemAnimator = null // Disable animations for smoother scrolling
            
            // Performance optimizations
            isNestedScrollingEnabled = false
            clipToPadding = false
            clipChildren = false
        }

        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(tvUiPreferences.layoutStyle, tvUiPreferences.posterSize) { layoutStyle, posterSize ->
                layoutStyle to posterSize
            }.distinctUntilChanged().collect { (layoutStyle, posterSize) ->
                movieAdapter.setLayoutStyle(layoutStyle)
                val metrics = tvUiPreferences.posterMetrics(posterSize)
                binding.rvMovies.layoutManager =
                    if (layoutStyle == com.mo.moplayer.util.TvUiPreferences.LayoutStyle.GRID) {
                        posterGridLayoutManager(metrics.widthDp)
                    } else {
                        AutoFitGridLayoutManager(this@MoviesActivity, 1, minColumns = 1, maxColumns = 1)
                    }
            }
        }
        
        // Add load state listener for paging
        movieAdapter.addLoadStateListener { loadState ->
            val isRefreshing = loadState.refresh is LoadState.Loading
            (binding.rvMovies.layoutManager as? AutoFitGridLayoutManager)?.updatePage(
                binding.rvMovies,
                canLoadMore = loadState.append !is LoadState.Error && !loadState.append.endOfPaginationReached,
                refreshing = isRefreshing
            )
            binding.loadingOverlay.visibility = if (isRefreshing && movieAdapter.itemCount == 0) View.VISIBLE else View.GONE

            if (loadState.refresh is LoadState.NotLoading) {
                val count = movieAdapter.itemCount
                updateHeaderCount()
                // Preview the category's first title until the viewer moves into the grid.
                if (count > 0 && !binding.rvMovies.hasFocus()) {
                    movieAdapter.peek(0)?.let { updateMoviePreview(it) }
                }
                if (count == 0) {
                    binding.networkErrorView.showEmpty(
                        title = getString(R.string.movies_empty_title),
                        message = getString(R.string.movies_empty_subtitle),
                        iconRes = R.drawable.ic_movie
                    )
                } else if (binding.networkErrorView.getCurrentState() == com.mo.moplayer.ui.common.LoadingStateView.State.EMPTY) {
                    binding.networkErrorView.hide()
                }
            }
        }
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            viewModel.networkError.collect { error ->
                binding.networkErrorView.let { errorView ->
                    if (error != null) {
                        errorView.setListener(object : com.mo.moplayer.ui.common.LoadingStateView.LoadingStateListener {
                            override fun onRetryClicked() {
                                viewModel.retry()
                            }
                        })
                        errorView.showError(
                            title = getString(R.string.error_connection),
                            message = networkErrorHandler.getLocalizedErrorMessage(error),
                            showRetry = error.isRetryable
                        )
                    } else {
                        errorView.hide()
                    }
                }
            }
        }

        viewModel.categories.observe(this) { categories ->
            val realCategories = categories.filter { it.name.isNotBlank() }
            categoryAdapter.submitList(realCategories)

            val selected = viewModel.selectedCategory.value
            val needsSelection = selected == null || realCategories.none { it.categoryId == selected.categoryId }
            if (realCategories.isNotEmpty() && needsSelection) {
                viewModel.selectCategory(realCategories.first())
            } else if (realCategories.isEmpty()) {
                binding.tvCategoryTitle.text = getString(R.string.movies_catalog)
                categoryAdapter.setSelectedCategory("")
                binding.rvMovies.post { binding.rvMovies.requestFocus() }
            }

            if (!binding.rvCategories.hasFocus() && !binding.rvMovies.hasFocus() && realCategories.isNotEmpty()) {
                binding.rvCategories.post {
                    if (currentFocus == null) binding.rvCategories.getChildAt(0)?.requestFocus()
                }
            }
        }

        // Collect paged movies
        lifecycleScope.launch {
            viewModel.moviesPaged.collectLatest { pagingData ->
                movieAdapter.submitData(pagingData)
            }
        }

        viewModel.selectedCategory.observe(this) { category ->
            binding.tvCategoryTitle.text = when {
                category == null -> getString(R.string.movies_catalog)
                category.categoryId == "all" -> getString(R.string.all_categories)
                else -> category.name
            }
            categoryAdapter.setSelectedCategory(category?.categoryId ?: "")
            updateHeaderCount()
        }

        viewModel.categoryCounts.observe(this) { counts ->
            categoryAdapter.setCounts(counts)
            val total = counts["all"] ?: 0
            binding.tvScreenCount.visibility = if (total > 0) View.VISIBLE else View.GONE
            if (total > 0) binding.tvScreenCount.text = titleCount(total)
            updateHeaderCount()
        }
    }

    private fun playMovie(movie: MovieEntity) {
        lifecycleScope.launch {
            val extraData = Bundle().apply {
                putString(PlayerActivity.EXTRA_TYPE, "MOVIE")
                putString(PlayerActivity.EXTRA_CONTENT_ID, movie.movieId)
                putString(PlayerActivity.EXTRA_POSTER_URL, movie.streamIcon)
            }
            
            com.mo.moplayer.util.PlayerLauncher.launchWithSelectedPlayer(
                this@MoviesActivity,
                playerPreferences,
                movie.streamUrl ?: "",
                movie.name,
                extraData
            )
        }
    }

    private fun showMovieContextMenu(movie: MovieEntity) {
        lifecycleScope.launch {
            val server = repository.getActiveServerSync() ?: return@launch
            val isFavorite = repository.isFavorite(server.id, movie.movieId).first()
            
            ContentMenuHelper(this@MoviesActivity).showContentMenu(
                title = movie.name,
                thumbnailUrl = movie.streamIcon,
                isFavorite = isFavorite,
                details = ContentMenuDetails(
                    description = movie.plot,
                    duration = movie.duration ?: ContentMenuDetails.formatDuration(this@MoviesActivity, movie.durationSeconds),
                    rating = movie.rating,
                    year = movie.year ?: movie.releaseDate,
                    genre = movie.genre
                ),
                onPlay = { playMovie(movie) },
                // Show resume option if there's watch progress
                onResume = if (movie.lastWatchedPosition > 0) { { playMovie(movie) } } else null,
                onToggleFavorite = {
                    lifecycleScope.launch {
                        repository.toggleFavorite(
                            serverId = server.id,
                            contentId = movie.movieId,
                            contentType = "movie",
                            name = movie.name,
                            iconUrl = movie.streamIcon
                        )
                    }
                },
                onInfo = {
                    // Open movie detail page
                    val intent = Intent(this@MoviesActivity, MovieDetailActivity::class.java).apply {
                        putExtra(MovieDetailActivity.EXTRA_MOVIE_ID, movie.movieId)
                    }
                    startActivity(intent)
                },
                // Show trailer option if available
                onTrailer = if (!movie.youtubeTrailer.isNullOrEmpty()) { { playTrailer(movie.youtubeTrailer!!) } } else null
            )
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            returnFocus.cancel()
            val grid = binding.rvMovies
            val layout = grid.layoutManager as? AutoFitGridLayoutManager
            if (layout?.handleLibraryKey(grid, binding.rvCategories, event.keyCode) == true) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            returnFocus.cancel()
            (binding.rvMovies.layoutManager as? AutoFitGridLayoutManager)?.releaseLibraryFocus()
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                startActivity(Intent(this, com.mo.moplayer.ui.settings.SettingsActivity::class.java))
                return true
            }
            KeyEvent.KEYCODE_SEARCH -> {
                openSearch()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        returnFocus.restore(binding.rvMovies)
        binding.animatedBackground.resumeAnimation()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::binding.isInitialized) returnFocus.restore(binding.rvMovies)
    }

    override fun onPause() {
        returnFocus.remember(binding.rvMovies)
        (binding.rvMovies.layoutManager as? AutoFitGridLayoutManager)?.releaseLibraryFocus()
        super.onPause()
        binding.animatedBackground.pauseAnimation()
    }

    override fun applyThemeToViews(color: Int) {
        super.applyThemeToViews(color)
        if (::categoryAdapter.isInitialized) {
            categoryAdapter.updateThemeColor(color)
        }
        // Update adapter colors for focused items
        if (::movieAdapter.isInitialized) {
            movieAdapter.updateThemeColor(color)
        }
    }

    /** Grid whose column count follows the space it really has (the preview panel takes part). */
    private fun posterGridLayoutManager(posterWidthDp: Int): AutoFitGridLayoutManager {
        val density = resources.displayMetrics.density
        val marginPx = resources.getDimensionPixelSize(R.dimen.card_margin)
        val columnWidth = (posterWidthDp * density).toInt() + marginPx * 2
        return AutoFitGridLayoutManager(this, columnWidth, minColumns = 3, maxColumns = 10)
    }

    companion object {
        /** Screens narrower than this (small phones in landscape) show the grid without the side preview. */
        private const val MIN_PREVIEW_SCREEN_DP = 680
        /** How long a title must stay focused before its details are fetched. */
        private const val DETAILS_DELAY_MS = 450L
    }
}
