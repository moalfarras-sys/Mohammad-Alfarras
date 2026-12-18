package com.mo.moplayer.ui.movies

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.activity.viewModels
import androidx.core.view.isVisible
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.mo.moplayer.R
import com.mo.moplayer.ui.common.BaseTvActivity
import com.mo.moplayer.ui.common.PosterPlaceholderDrawable
import com.mo.moplayer.data.local.entity.MovieEntity
import com.mo.moplayer.databinding.ActivityMovieDetailBinding
import com.mo.moplayer.ui.player.PlayerActivity
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale

@AndroidEntryPoint
class MovieDetailActivity : BaseTvActivity() {
    
    override val screenId: String = "movie_detail"

    companion object {
        const val EXTRA_MOVIE_ID = "movie_id"
    }

    private lateinit var binding: ActivityMovieDetailBinding
    private val viewModel: MovieDetailViewModel by viewModels()

    private var isFavorite = false
    private var watchProgress: Int = 0
    private var currentMovieId: String? = null
    private var refreshProgressOnResume = false
    
    private lateinit var longPressDetector: com.mo.moplayer.ui.common.LongPressDetector

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMovieDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val movieId = intent.getStringExtra(EXTRA_MOVIE_ID)
        if (movieId == null) {
            finish()
            return
        }
        currentMovieId = movieId

        setupClickListeners()
        observeViewModel()
        viewModel.loadMovie(movieId)
    }

    override fun onResume() {
        super.onResume()
        if (refreshProgressOnResume) {
            refreshProgressOnResume = false
            currentMovieId?.let { viewModel.refreshWatchProgress(it) }
        }
    }

    private fun setupClickListeners() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnPlay.setOnClickListener { playMovie() }
        binding.btnResume.setOnClickListener { resumeMovie() }
        binding.btnFavorite.setOnClickListener { toggleFavorite() }
        binding.btnTrailer.setOnClickListener { playTrailer() }

        // Setup long press detector for Play button
        longPressDetector = com.mo.moplayer.ui.common.LongPressDetector(
            onLongPress = {
                showContextMenu()
            },
            onShortPress = {
                playMovie()
            }
        )

        // D-Pad handling with long press support
        binding.btnPlay.setOnKeyListener { v, keyCode, event ->
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    longPressDetector.onKeyDown(keyCode)
                    false
                }
                KeyEvent.ACTION_UP -> {
                    if (longPressDetector.onKeyUp(keyCode)) {
                        animateButtonPress(v)
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }

        binding.btnResume.setOnKeyListener { v, keyCode, event ->
            if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) && event.action == KeyEvent.ACTION_UP) {
                animateButtonPress(v)
                resumeMovie()
                true
            } else false
        }

        binding.btnFavorite.setOnKeyListener { v, keyCode, event ->
            if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) && event.action == KeyEvent.ACTION_UP) {
                animateButtonPress(v)
                toggleFavorite()
                true
            } else false
        }
        
        binding.btnTrailer.setOnKeyListener { v, keyCode, event ->
            if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) && event.action == KeyEvent.ACTION_UP) {
                animateButtonPress(v)
                playTrailer()
                true
            } else false
        }

        // Initial focus
        binding.btnPlay.requestFocus()
    }

    private fun observeViewModel() {
        viewModel.movie.observe(this) { movie ->
            movie?.let { displayMovie(it) }
        }

        viewModel.isFavorite.observe(this) { favorite ->
            isFavorite = favorite
            updateFavoriteIcon()
        }

        viewModel.watchProgress.observe(this) { progress ->
            watchProgress = progress
            if (progress > 0) {
                binding.progressOverlay.visibility = View.VISIBLE
                binding.progressBar.progress = progress
                binding.btnResume.text = getString(R.string.spotlight_cta_resume, progress)
                binding.btnResume.visibility = View.VISIBLE
            } else {
                binding.progressOverlay.visibility = View.GONE
                binding.btnResume.visibility = View.GONE
            }
        }

        viewModel.isLoading.observe(this) { loading ->
            binding.loadingOverlay.visibility = if (loading) View.VISIBLE else View.GONE
        }
    }

    private fun displayMovie(movie: MovieEntity) {
        binding.tvTitle.text = movie.name

        val year = movie.releaseDate?.trim()?.take(4)?.takeIf(String::isNotBlank)
            ?: movie.year?.takeIf(String::isNotBlank)
        val duration = movie.durationSeconds?.takeIf { it > 0 }?.let { seconds ->
            val hours = seconds / 3600
            val minutes = (seconds % 3600) / 60
            if (hours > 0) getString(R.string.duration_hours_minutes_short, hours, minutes)
            else getString(R.string.duration_minutes_short, minutes)
        } ?: movie.duration?.takeIf(String::isNotBlank)
        val genre = movie.genre?.takeIf(String::isNotBlank)
        binding.tvYear.text = year
        binding.tvYear.isVisible = year != null
        binding.tvDuration.text = duration
        binding.tvDuration.isVisible = duration != null
        binding.tvGenre.text = genre
        binding.tvGenre.isVisible = genre != null
        binding.movieYearSeparator.isVisible = year != null && (duration != null || genre != null)
        binding.movieDurationSeparator.isVisible = duration != null && genre != null
        binding.movieMetadata.isVisible = year != null || duration != null || genre != null

        val plot = movie.plot?.takeIf(String::isNotBlank)
        val director = movie.director?.takeIf(String::isNotBlank)
        val cast = movie.cast?.takeIf(String::isNotBlank)
        binding.tvPlot.text = plot
        binding.tvPlot.isVisible = plot != null
        binding.tvDirector.text = director?.let { getString(R.string.preview_director, it) }
        binding.tvDirector.isVisible = director != null
        binding.tvCast.text = cast?.let { getString(R.string.preview_cast, it) }
        binding.tvCast.isVisible = cast != null
        binding.movieCredits.isVisible = director != null || cast != null
        binding.movieInfoScroll.isVisible = plot != null || binding.movieCredits.isVisible

        // Providers send 0 when they have no rating; hide the badge instead of an empty "★ /10".
        val rating = movie.rating?.takeIf { it > 0 }
        (binding.tvRating.parent as? View)?.visibility = if (rating != null) View.VISIBLE else View.GONE
        rating?.let { binding.tvRating.text = String.format(Locale.ROOT, "%.1f", it) }

        // Load poster; without artwork Glide shows the branded cover (a null model uses error()).
        if (com.mo.moplayer.util.GlideHelper.isValidContextForGlide(this)) {
            val cover = PosterPlaceholderDrawable(movie.name)
            Glide.with(this)
                .load(movie.streamIcon?.takeIf { it.isNotEmpty() })
                .placeholder(cover)
                .error(cover)
                .into(binding.ivPoster)
        }

        // Load backdrop (use poster as fallback)
        val backdropUrl = movie.backdrop ?: movie.streamIcon
        if (!backdropUrl.isNullOrEmpty() && com.mo.moplayer.util.GlideHelper.isValidContextForGlide(this)) {
            Glide.with(this)
                .load(backdropUrl)
                .transition(DrawableTransitionOptions.withCrossFade(500))
                .into(binding.ivBackdrop)
        }
        
        // Show trailer button if trailer URL is available
        if (!movie.youtubeTrailer.isNullOrEmpty()) {
            binding.btnTrailer.visibility = View.VISIBLE
        } else {
            binding.btnTrailer.visibility = View.GONE
        }
    }
    
    private fun playTrailer() {
        viewModel.movie.value?.let { movie ->
            val trailerUrl = movie.youtubeTrailer
            if (!trailerUrl.isNullOrEmpty()) {
                try {
                    // Try to open YouTube app or browser
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trailerUrl))
                    startActivity(intent)
                } catch (e: Exception) {
                    Toast.makeText(this, getString(R.string.error_trailer_not_available), Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, getString(R.string.error_trailer_not_available), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun playMovie() {
        viewModel.movie.value?.let { movie ->
            launchPlayer(movie, 0)
        }
    }

    private fun resumeMovie() {
        viewModel.movie.value?.let { movie ->
            viewModel.savedPosition.value?.let { position ->
                launchPlayer(movie, position)
            }
        }
    }

    private fun launchPlayer(movie: MovieEntity, startPosition: Long) {
        val streamUrl = movie.streamUrl
        if (streamUrl.isNullOrEmpty()) {
            Toast.makeText(this, R.string.error_stream_unavailable, Toast.LENGTH_SHORT).show()
            return
        }

        refreshProgressOnResume = true
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_STREAM_URL, streamUrl)
            putExtra(PlayerActivity.EXTRA_TITLE, movie.name)
            putExtra(PlayerActivity.EXTRA_TYPE, "MOVIE")
            putExtra(PlayerActivity.EXTRA_CONTENT_ID, movie.movieId)
            putExtra(PlayerActivity.EXTRA_POSTER_URL, movie.streamIcon)
            putExtra(PlayerActivity.EXTRA_RESUME_POSITION, startPosition)
            putExtra(PlayerActivity.EXTRA_START_FROM_BEGINNING, startPosition == 0L)
        }
        startActivity(intent)
    }

    private fun toggleFavorite() {
        viewModel.movie.value?.let { movie ->
            viewModel.toggleFavorite(movie)
            
            // Animate the heart
            binding.btnFavorite.animate()
                .scaleX(1.2f)
                .scaleY(1.2f)
                .setDuration(150)
                .withEndAction {
                    binding.btnFavorite.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150)
                        .start()
                }
                .start()
        }
    }

    private fun updateFavoriteIcon() {
        val iconRes = if (isFavorite) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_border
        binding.btnFavorite.setImageResource(iconRes)
    }
    
    private fun showContextMenu() {
        val movie = viewModel.movie.value ?: return
        
        com.mo.moplayer.ui.common.ContentMenuHelper(this).showContentMenu(
            title = movie.name,
            thumbnailUrl = movie.streamIcon,
            isFavorite = isFavorite,
            details = com.mo.moplayer.ui.common.ContentMenuDetails(
                description = movie.plot,
                duration = movie.duration ?: com.mo.moplayer.ui.common.ContentMenuDetails.formatDuration(this@MovieDetailActivity, movie.durationSeconds),
                rating = movie.rating,
                year = movie.year ?: movie.releaseDate,
                genre = movie.genre
            ),
            onPlay = { playMovie() },
            onToggleFavorite = { toggleFavorite() },
            onInfo = {
                // Info is already displayed on this screen
                Toast.makeText(this, getString(R.string.movie_info_rating), Toast.LENGTH_SHORT).show()
            }
        )
    }

    private fun animateButtonPress(view: View) {
        view.animate()
            .scaleX(0.95f)
            .scaleY(0.95f)
            .setDuration(100)
            .withEndAction {
                view.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(100)
                    .start()
            }
            .start()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                showContextMenu()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}
