package com.mo.moplayer.ui.series

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.mo.moplayer.R
import com.mo.moplayer.databinding.ActivitySeriesDetailBinding
import com.mo.moplayer.databinding.ActivitySeriesDetailTvBinding
import com.mo.moplayer.ui.common.BaseTvActivity
import com.mo.moplayer.ui.common.PosterPlaceholderDrawable
import com.mo.moplayer.ui.player.PlayerActivity
import com.mo.moplayer.ui.series.adapters.EpisodeAdapter
import com.mo.moplayer.ui.series.adapters.SeasonAdapter
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.launch

@AndroidEntryPoint
class SeriesDetailActivity : BaseTvActivity() {

    override val screenId: String = "series_detail"

    companion object {
        const val EXTRA_SERIES_ID = "series_id"
    }

    private var normalBinding: ActivitySeriesDetailBinding? = null
    private var tvBinding: ActivitySeriesDetailTvBinding? = null
    private val viewModel: SeriesDetailViewModel by viewModels()

    @Inject lateinit var playerPreferences: com.mo.moplayer.util.PlayerPreferences

    private lateinit var episodeAdapter: EpisodeAdapter
    private lateinit var seasonAdapter: SeasonAdapter
    private var videoPreviewManager: VideoPreviewManager? = null
    private var isTvMode = false
    private val videoPreviewEnabled: Boolean
        get() = isTvMode && Build.VERSION.SDK_INT > Build.VERSION_CODES.N
    private var refreshProgressOnResume = false

    private var longPressDetectorPlay: com.mo.moplayer.ui.common.LongPressDetector? = null
    private var longPressDetectorPreview: com.mo.moplayer.ui.common.LongPressDetector? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Detect TV mode
        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        isTvMode = uiModeManager.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION

        // Inflate appropriate layout
        if (isTvMode) {
            tvBinding = ActivitySeriesDetailTvBinding.inflate(layoutInflater)
            setContentView(tvBinding?.root)
            if (videoPreviewEnabled) {
                videoPreviewManager = VideoPreviewManager(this)
                setupVideoPreviewListener()
            }
        } else {
            normalBinding = ActivitySeriesDetailBinding.inflate(layoutInflater)
            setContentView(normalBinding?.root)
        }

        val seriesId = intent.getStringExtra(EXTRA_SERIES_ID)
        if (seriesId.isNullOrEmpty()) {
            finish()
            return
        }

        viewModel.loadSeriesDetails(seriesId)

        setupSeasonList()
        setupEpisodeList()
        setupActions()
        setupTvNavigation()
        observeViewModel()
    }

    private fun setupVideoPreviewListener() {
        videoPreviewManager?.setListener(
                object : VideoPreviewManager.PreviewListener {
                    override fun onPreviewStarted() {
                        tvBinding?.previewPanel?.previewLoadingIndicator?.visibility = View.GONE
                        tvBinding?.previewPanel?.videoPreviewSurface?.visibility = View.VISIBLE
                    }

                    override fun onPreviewStopped() {
                        tvBinding?.previewPanel?.videoPreviewSurface?.visibility = View.GONE
                    }

                    override fun onPreviewError(error: String) {
                        // Handle error silently, preview is optional
                    }
                }
        )
    }

    private fun setupSeasonList() {
        seasonAdapter =
                SeasonAdapter(
                        onSeasonClick = { seasonNum -> viewModel.selectSeason(seasonNum) },
                        getEpisodeCount = viewModel::episodeCountForSeason,
                        look = themeManager.appearance.value,
                        accent = themeManager.currentAccentColor.value
                )

        if (isTvMode) {
            tvBinding?.rvSeasons?.apply {
                layoutManager = LinearLayoutManager(this@SeriesDetailActivity)
                adapter = seasonAdapter
            }
        } else {
            normalBinding?.rvSeasons?.apply {
                layoutManager = LinearLayoutManager(this@SeriesDetailActivity)
                adapter = seasonAdapter
            }
        }
    }

    private fun setupEpisodeList() {
        episodeAdapter =
                EpisodeAdapter(
                        isTvMode = isTvMode,
                        onEpisodeClick = { episode -> playEpisode(episode) },
                        onEpisodeFocused = { episode ->
                            viewModel.setFocusedEpisode(episode)

                            // Start video preview on TV mode
                            if (isTvMode) {
                                updatePreviewPanel(episode)

                                // Keep Android 7 lightweight: thumbnail preview only. Video preview
                                // starts a second VLC instance and can stall low-end TV boxes.
                                if (videoPreviewEnabled) {
                                    episode.previewUrl?.let { previewUrl ->
                                        tvBinding?.previewPanel?.videoPreviewSurface?.let { surface ->
                                            videoPreviewManager?.schedulePreview(previewUrl, surface)
                                        }
                                    }
                                }
                            }
                        },
                        getEpisodeProgress = { episodeId ->
                            viewModel.getEpisodeProgress(episodeId)
                        }
                )

        if (isTvMode) {
            tvBinding?.rvEpisodes?.apply {
                layoutManager = LinearLayoutManager(this@SeriesDetailActivity)
                adapter = episodeAdapter
            }
        } else {
            normalBinding?.rvEpisodes?.apply {
                layoutManager = LinearLayoutManager(this@SeriesDetailActivity)
                adapter = episodeAdapter
            }
        }
    }

    private fun episodeAction(episode: SeriesDetailViewModel.Episode): String {
        val progress = viewModel.getEpisodeProgress(episode.id)
        val label = if (progress in 1..94) getString(R.string.spotlight_cta_resume, progress)
            else getString(R.string.movie_play)
        return label + "  ·  " + getString(R.string.series_season_episode_short_format, episode.seasonNumber, episode.episodeNumber)
    }

    private fun updateEpisodeAction() {
        val suggested = viewModel.suggestedInSeason()
        val target = if (isTvMode) viewModel.focusedEpisode.value ?: suggested else suggested
        val button = if (isTvMode) tvBinding?.previewPanel?.btnPlayPreview else normalBinding?.btnPlay
        button?.isEnabled = target != null
        if (target != null) button?.text = episodeAction(target)
    }

    private fun updatePreviewPanel(episode: SeriesDetailViewModel.Episode) {
        tvBinding?.previewPanel?.apply {
            // Update episode info
            tvEpisodeNumber.text = getString(R.string.series_season_episode_short_format, episode.seasonNumber, episode.episodeNumber)
            tvEpisodeTitle.text = episode.title
            tvEpisodeTitle.visibility = if (episode.title.trim().equals(viewModel.series.value?.name?.trim(), true)) View.GONE else View.VISIBLE
            btnPlayPreview.text = episodeAction(episode)
            tvEpisodePlot.text = episode.plot ?: ""
            tvDuration.text = episode.duration.orEmpty()
            tvDuration.visibility = if (episode.duration.isNullOrBlank()) View.GONE else View.VISIBLE

            // Update series info
            viewModel.series.value?.let { series ->
                tvSeriesTitle.text = series.name
                tvYear.text = series.releaseDate ?: ""
                bindRating(tvRating, series.rating)

                // Without artwork Glide shows the branded cover (a null model uses error()).
                if (com.mo.moplayer.util.GlideHelper.isValidContextForGlide(this@SeriesDetailActivity)) {
                    val cover = PosterPlaceholderDrawable(series.name)
                    Glide.with(this@SeriesDetailActivity)
                            .load(series.cover?.takeIf { it.isNotEmpty() })
                            .placeholder(cover)
                            .error(cover)
                            .into(ivSeriesPoster)
                    Glide.with(this@SeriesDetailActivity)
                            .load((episode.thumbnail ?: series.cover)?.takeIf { it.isNotEmpty() })
                            .placeholder(cover)
                            .error(cover)
                            .into(ivPreviewThumbnail)
                }
            }
        }
    }

    private fun setupActions() {
        if (isTvMode) {
            tvBinding?.previewPanel?.apply {
                // Setup long press detector for Preview Play button
                longPressDetectorPreview =
                        com.mo.moplayer.ui.common.LongPressDetector(
                                onLongPress = { showContextMenu() },
                                onShortPress = {
                                    val episode =
                                            viewModel.focusedEpisode.value
                                                    ?: viewModel.suggestedInSeason()
                                    episode?.let { playEpisode(it) }
                                }
                        )

                btnPlayPreview.setOnClickListener {
                    val episode =
                            viewModel.focusedEpisode.value
                                    ?: viewModel.suggestedInSeason()
                    episode?.let { playEpisode(it) }
                }

                btnPlayPreview.setOnKeyListener { v, keyCode, event ->
                    when (event.action) {
                        KeyEvent.ACTION_DOWN -> {
                            longPressDetectorPreview?.onKeyDown(keyCode)
                            false
                        }
                        KeyEvent.ACTION_UP -> {
                            longPressDetectorPreview?.onKeyUp(keyCode) ?: false
                        }
                        else -> false
                    }
                }

                btnAddToFavorites.setOnClickListener { viewModel.toggleFavorite() }

                btnTrailerPreview.setOnClickListener { playTrailer() }
            }
        } else {
            normalBinding?.apply {
                btnBack.setOnClickListener { finish() }
                // Setup long press detector for Play button
                longPressDetectorPlay =
                        com.mo.moplayer.ui.common.LongPressDetector(
                                onLongPress = { showContextMenu() },
                                onShortPress = {
                                    val firstEpisode = viewModel.suggestedInSeason()
                                    firstEpisode?.let { playEpisode(it) }
                                }
                        )

                btnPlay.setOnClickListener {
                    val firstEpisode = viewModel.suggestedInSeason()
                    firstEpisode?.let { playEpisode(it) }
                }

                btnPlay.setOnKeyListener { v, keyCode, event ->
                    when (event.action) {
                        KeyEvent.ACTION_DOWN -> {
                            longPressDetectorPlay?.onKeyDown(keyCode)
                            false
                        }
                        KeyEvent.ACTION_UP -> {
                            longPressDetectorPlay?.onKeyUp(keyCode) ?: false
                        }
                        else -> false
                    }
                }

                btnFavorite.setOnClickListener { viewModel.toggleFavorite() }

                btnTrailer.setOnClickListener { playTrailer() }
            }
        }
    }

    private fun playTrailer() {
        viewModel.series.value?.let { series ->
            val trailerUrl = series.youtubeTrailer
            if (!trailerUrl.isNullOrEmpty()) {
                try {
                    // Try to open YouTube app or browser
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trailerUrl))
                    startActivity(intent)
                } catch (e: Exception) {
                    Toast.makeText(
                                    this,
                                    getString(R.string.error_trailer_not_available),
                                    Toast.LENGTH_SHORT
                            )
                            .show()
                }
            } else {
                Toast.makeText(
                                this,
                                getString(R.string.error_trailer_not_available),
                                Toast.LENGTH_SHORT
                        )
                        .show()
            }
        }
    }

    private fun showContextMenu() {
        val series = viewModel.series.value ?: return
        val isFav = viewModel.isFavorite.value ?: false

        com.mo.moplayer.ui.common.ContentMenuHelper(this)
                .showContentMenu(
                        title = series.name,
                        thumbnailUrl = series.cover,
                        isFavorite = isFav,
                        details = com.mo.moplayer.ui.common.ContentMenuDetails(
                                description = series.plot,
                                rating = series.rating,
                                year = series.releaseDate,
                                genre = series.genre
                        ),
                        onPlay = {
                            val episode =
                                    if (isTvMode) {
                                        viewModel.focusedEpisode.value
                                                ?: viewModel.suggestedInSeason()
                                    } else {
                                        viewModel.suggestedInSeason()
                                    }
                            episode?.let { playEpisode(it) }
                        },
                        onToggleFavorite = { viewModel.toggleFavorite() },
                        onInfo = {
                            // Info is already displayed on this screen
                            Toast.makeText(
                                            this,
                                            getString(R.string.series_title),
                                            Toast.LENGTH_SHORT
                                    )
                                    .show()
                        }
                )
    }

    private fun observeViewModel() {
        viewModel.series.observe(this) { series ->
            series?.let {
                if (isTvMode) {
                    // Load backdrop
                    val backdropUrl = it.backdrop ?: it.cover
                    if (!backdropUrl.isNullOrEmpty()) {
                        tvBinding?.ivBackdrop?.let { view ->
                            if (com.mo.moplayer.util.GlideHelper.isValidContextForGlide(this@SeriesDetailActivity)) {
                            Glide.with(this@SeriesDetailActivity).load(backdropUrl).into(view)
                        }
                        }
                    }

                    // Show/hide trailer button
                    tvBinding?.previewPanel?.btnTrailerPreview?.visibility =
                            if (!it.youtubeTrailer.isNullOrEmpty()) View.VISIBLE else View.GONE
                } else {
                    normalBinding?.apply {
                        tvSeriesTitle.text = it.name
                        bindRating(tvRating, it.rating)
                        tvYear.text = it.releaseDate ?: ""
                        tvGenre.text = it.genre ?: ""
                        tvPlot.text = it.plot ?: ""

                        if (!it.cast.isNullOrEmpty()) {
                            tvCast.text = getString(R.string.preview_cast, it.cast)
                            tvCast.visibility = View.VISIBLE
                        } else {
                            tvCast.visibility = View.GONE
                        }

                        // Load poster; without artwork Glide shows the branded cover.
                        if (com.mo.moplayer.util.GlideHelper.isValidContextForGlide(this@SeriesDetailActivity)) {
                            val cover = PosterPlaceholderDrawable(it.name)
                            Glide.with(this@SeriesDetailActivity)
                                    .load(it.cover?.takeIf { url -> url.isNotEmpty() })
                                    .placeholder(cover)
                                    .error(cover)
                                    .into(ivPoster)
                        }

                        // Load backdrop
                        val backdropUrl = it.backdrop ?: it.cover
                        if (!backdropUrl.isNullOrEmpty() && com.mo.moplayer.util.GlideHelper.isValidContextForGlide(this@SeriesDetailActivity)) {
                            Glide.with(this@SeriesDetailActivity).load(backdropUrl).into(ivBackdrop)
                        }

                        // Show trailer button if trailer URL is available
                        btnTrailer.visibility =
                                if (!it.youtubeTrailer.isNullOrEmpty()) View.VISIBLE else View.GONE
                    }
                }
            }
        }

        viewModel.seasons.observe(this) { seasons ->
            seasonAdapter.submitList(seasons)

            // Auto-hide seasons panel if only one season (cleaner UI)
            val shouldShowSeasons = seasons.size > 1
            if (isTvMode) {
                tvBinding?.llSeasonsPanel?.visibility =
                        if (shouldShowSeasons) View.VISIBLE else View.GONE
            } else {
                normalBinding?.llSeasonsPanel?.visibility =
                        if (shouldShowSeasons) View.VISIBLE else View.GONE
            }
        }

        viewModel.currentSeason.observe(this) { seasonNum ->
            seasonAdapter.setSelectedSeason(seasonNum)
        }

        viewModel.episodes.observe(this) { episodes ->
            episodeAdapter.submitList(episodes) {
                val list = tvBinding?.rvEpisodes ?: normalBinding?.rvEpisodes
                val suggested = viewModel.suggestedInSeason()
                val position = episodes.indexOfFirst { it.id == suggested?.id }
                if (position >= 0 && list?.hasFocus() == false) list.scrollToPosition(position)
            }
            updateEpisodeAction()

            val seasonNum = viewModel.currentSeason.value ?: 1
            val headerText = getString(R.string.series_season_format, seasonNum)
            val countText = resources.getQuantityString(R.plurals.series_episodes, episodes.size, episodes.size)

            if (isTvMode) {
                tvBinding?.tvEpisodeHeader?.text = headerText
                tvBinding?.tvEpisodeCount?.text = countText

                // Update preview panel with first episode if focused episode is null
                if (viewModel.focusedEpisode.value == null && episodes.isNotEmpty()) {
                    viewModel.suggestedInSeason()?.let(::updatePreviewPanel)
                }
            } else {
                normalBinding?.tvEpisodeHeader?.text = headerText
                normalBinding?.tvEpisodeCount?.text = countText
            }
        }

        viewModel.isFavorite.observe(this) { isFavorite ->
            val iconRes =
                    if (isFavorite) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_border
            val contentDesc =
                    if (isFavorite) {
                        getString(R.string.movie_remove_favorite)
                    } else {
                        getString(R.string.movie_add_favorite)
                    }

            if (isTvMode) {
                tvBinding?.previewPanel?.btnAddToFavorites?.apply {
                    setImageResource(iconRes)
                    contentDescription = contentDesc
                }
            } else {
                normalBinding?.btnFavorite?.apply {
                    setImageResource(iconRes)
                    contentDescription = contentDesc
                }
            }
        }

        viewModel.isLoading.observe(this) { isLoading ->
            if (isTvMode) {
                tvBinding?.loadingOverlay?.visibility = if (isLoading) View.VISIBLE else View.GONE
            } else {
                normalBinding?.loadingOverlay?.visibility =
                        if (isLoading) View.VISIBLE else View.GONE
            }
        }

        // Observe focused episode changes
        viewModel.focusedEpisode.observe(this) { episode ->
            episode?.let {
                if (isTvMode) {
                    updatePreviewPanel(it)
                }
            }
        }

        viewModel.episodeProgress.observe(this) {
            updateEpisodeAction()
            if (episodeAdapter.itemCount > 0) {
                episodeAdapter.notifyItemRangeChanged(0, episodeAdapter.itemCount)
            }
        }
    }

    private fun playEpisode(episode: SeriesDetailViewModel.Episode) {
        val streamUrl = episode.streamUrl
        if (streamUrl.isNullOrEmpty()) {
            Toast.makeText(this, R.string.error_stream_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        // Close the focus preview first: one-connection accounts would refuse the episode while
        // the preview stream is still open.
        videoPreviewManager?.stopPreview()
        refreshProgressOnResume = true

        lifecycleScope.launch {
            val extraData =
                    Bundle().apply {
                        putString(PlayerActivity.EXTRA_TYPE, "SERIES")
                        putString(PlayerActivity.EXTRA_CONTENT_ID, episode.id)
                        putString(PlayerActivity.EXTRA_POSTER_URL, episode.thumbnail ?: viewModel.series.value?.cover)
                        putString(PlayerActivity.EXTRA_SERIES_ID, viewModel.series.value?.seriesId)
                        putString(PlayerActivity.EXTRA_SERIES_NAME, viewModel.series.value?.name)
                        putInt(
                                PlayerActivity.EXTRA_SEASON_NUMBER,
                                viewModel.currentSeason.value ?: 1
                        )
                        putInt(PlayerActivity.EXTRA_EPISODE_NUMBER, episode.episodeNumber)
                    }

            com.mo.moplayer.util.PlayerLauncher.launchWithSelectedPlayer(
                    this@SeriesDetailActivity,
                    playerPreferences,
                    streamUrl,
                    "${viewModel.series.value?.name} - ${episode.title}",
                    extraData
            )
        }
    }

    private fun setupTvNavigation() {
        if (!isTvMode) return

        tvBinding?.let { binding ->
            // Setup focus memory for RecyclerViews
            TvFocusHelper.setupFocusMemory(binding.rvEpisodes)
            TvFocusHelper.setupFocusMemory(binding.rvSeasons)

            // Setup smooth scrolling
            TvFocusHelper.setupSmoothScrollOnFocus(binding.rvEpisodes)
            TvFocusHelper.setupSmoothScrollOnFocus(binding.rvSeasons)

            // Request initial focus on episodes list
            binding.rvEpisodes.post { binding.rvEpisodes.requestFocus() }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                if (isTvMode) {
                    showContextMenu()
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        if (refreshProgressOnResume) {
            refreshProgressOnResume = false
            viewModel.refreshEpisodeProgress()
        }
    }

    override fun onPause() {
        super.onPause()
        videoPreviewManager?.stopPreview()
    }

    override fun onStop() {
        super.onStop()
        videoPreviewManager?.cancelScheduledPreview()
    }

    override fun applyThemeToViews(color: Int) {
        super.applyThemeToViews(color)
        if (::seasonAdapter.isInitialized) {
            seasonAdapter.updateTheme(themeManager.appearance.value, color)
        }
        tvBinding?.previewPanel?.tvEpisodeNumber?.apply {
            val l = paddingLeft
            val t = paddingTop
            val r = paddingRight
            val b = paddingBottom
            background = com.mo.moplayer.util.FocusStyleHelper.createBadgePill(
                accentColor = color,
                density = resources.displayMetrics.density
            )
            setPadding(l, t, r, b)
        }
    }

    /** Providers send 0 when they have no rating; hide the star badge instead of "★ 0.0". */
    private fun bindRating(view: android.widget.TextView, rating: Double?) {
        val value = rating?.takeIf { it > 0 }
        (view.parent as? View)?.visibility = if (value != null) View.VISIBLE else View.GONE
        value?.let { view.text = String.format(Locale.ROOT, "%.1f", it) }
    }

    override fun onDestroy() {
        videoPreviewManager?.release()
        videoPreviewManager = null
        super.onDestroy()
        normalBinding = null
        tvBinding = null
    }
}
