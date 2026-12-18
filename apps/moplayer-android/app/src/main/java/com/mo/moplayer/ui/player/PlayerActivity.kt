package com.mo.moplayer.ui.player

import com.mo.moplayer.ui.common.design.ClassicControlStyle
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Rational
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import com.bumptech.glide.Glide
import com.mo.moplayer.BuildConfig
import com.mo.moplayer.R
import com.mo.moplayer.data.local.entity.ChannelEntity
import com.mo.moplayer.data.local.entity.EpgEntity
import com.mo.moplayer.data.local.entity.EpisodeEntity
import com.mo.moplayer.data.repository.IptvRepository
import com.mo.moplayer.data.repository.WatchHistoryRepository
import com.mo.moplayer.databinding.ActivityPlayerBinding
import com.mo.moplayer.service.PlaybackService
import com.mo.moplayer.ui.common.BaseTvActivity
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.ui.player.engine.ExoPlayerEngine
import com.mo.moplayer.ui.player.engine.LiveStreamRouting
import com.mo.moplayer.ui.player.engine.PlayerEngine
import com.mo.moplayer.ui.player.engine.PlayerEngineManager
import com.mo.moplayer.util.DevicePerformance
import com.mo.moplayer.util.FocusStyleHelper
import com.mo.moplayer.util.LivePlaybackRetryPolicy
import com.mo.moplayer.util.NativeVlcLoader
import com.mo.moplayer.util.TvRecommendationHelper
import com.mo.moplayer.util.VlcTeardownExecutor
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject

@AndroidEntryPoint
class PlayerActivity : BaseTvActivity() {

    companion object {
        const val EXTRA_STREAM_URL = "stream_url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TYPE = "type"
        const val EXTRA_CONTENT_ID = "content_id"
        const val EXTRA_POSTER_URL = "poster_url"
        const val EXTRA_RESUME_POSITION = "resume_position"
        const val EXTRA_START_FROM_BEGINNING = "start_from_beginning"
        const val EXTRA_LIVE_HLS_FALLBACK = "live_hls_fallback"
        // For series episodes
        const val EXTRA_SERIES_ID = "series_id"
        const val EXTRA_SERIES_NAME = "series_name"
        const val EXTRA_SEASON_NUMBER = "season_number"
        const val EXTRA_EPISODE_NUMBER = "episode_number"
        
        private const val PROGRESS_SAVE_INTERVAL = 10000L // Save every 10 seconds

        /** The player that holds the stream; a newer player takes it over. */
        private var playbackOwner: WeakReference<PlayerActivity>? = null
    }

    /** Set once a newer player took over; the newer one owns the playback service. */
    private var handedOff = false

    @Inject
    lateinit var watchHistoryRepository: WatchHistoryRepository
    
    @Inject
    lateinit var playerPreferences: com.mo.moplayer.util.PlayerPreferences

    @Inject
    lateinit var repository: IptvRepository

    @Inject
    lateinit var tvUiPreferences: com.mo.moplayer.util.TvUiPreferences
    
    private val activityScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private lateinit var binding: ActivityPlayerBinding

    private var libVLC: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null

    private val handler = Handler(Looper.getMainLooper())
    private var controlsVisible = false
    private var seeking = false
    private var lastFocusedViewId: Int = View.NO_ID

    private val SEEK_AMOUNT = 30000L // 30 seconds base; accelerates on consecutive seeks
    private var controlsTimeoutMs = 8000L
    // Consecutive-seek accelerator: hammering FF/RW or holding D-pad doubles the jump
    // each step (30s -> 60s -> 120s -> 240s, then caps). Streak resets after 700ms of idle.
    private var seekStreak = 0
    private var lastSeekAt = 0L
    private var lastSeekForward = true

    private var streamUrl: String = ""
    private var title: String = ""
    private var contentType: String = ""
    private var contentId: String = ""
    private var posterUrl: String? = null
    private var resumePosition: Long = 0
    private var startFromBeginning: Boolean = false
    
    // For series episodes
    private var seriesId: String? = null
    private var seriesName: String? = null
    private var seasonNumber: Int? = null
    private var episodeNumber: Int? = null
    
    // Cached settings (loaded from PlayerPreferences early)
    private var vlcBufferMs: Int = com.mo.moplayer.util.PlayerPreferences.BUFFER_MEDIUM
    private var vlcHardwareAccelerationEnabled: Boolean = true
    private var vlcPlaybackProfile: Int = com.mo.moplayer.util.PlayerPreferences.PLAYBACK_PROFILE_BALANCED
    private var pipModeEnabled: Boolean = false  // Default OFF for TV compatibility
    private val api24SafePlayerMode: Boolean
        get() = Build.VERSION.SDK_INT <= Build.VERSION_CODES.N
    
    // Throttle UI updates from VLC buffering callbacks
    private val BUFFERING_UI_THROTTLE_MS = 250L
    private var lastBufferingUiVisible: Boolean? = null
    private var lastBufferingUiUpdateAtMs: Long = 0L
    private var hasStartedPlayback = false

    // Mid-stream rebuffering indicator: once playback has started we DEBOUNCE the spinner so brief
    // network stalls don't flash it, while a real stall still gives the user clear feedback
    // instead of a silently frozen frame. Works for both the VLC and ExoPlayer paths.
    private val REBUFFER_DEBOUNCE_MS = 700L
    private val rebufferShowRunnable = Runnable {
        if (!isDestroying && !isFinishing && !isDestroyed && hasStartedPlayback) {
            setLoadingOverlayVisible(true)
        }
    }

    private fun setRebufferingState(buffering: Boolean) {
        if (!hasStartedPlayback) {
            // Initial load: immediate spinner (preserves existing behavior).
            setLoadingOverlayVisible(buffering)
            return
        }
        handler.removeCallbacks(rebufferShowRunnable)
        if (buffering) {
            handler.postDelayed(rebufferShowRunnable, REBUFFER_DEBOUNCE_MS)
        } else {
            setLoadingOverlayVisible(false)
        }
    }

    private val isLiveStream: Boolean
        get() = contentType.equals("CHANNEL", ignoreCase = true) ||
            contentType.equals("LIVE", ignoreCase = true)

    private var liveRetryCount = 0
    /** Live output formats the active provider allows; see LiveStreamRouting. */
    private var liveAllowedFormats: Set<String>? = null
    private val LIVE_MAX_RETRIES = 3
    private var lastRetryTime = 0L
    private val RETRY_BACKOFF_MS = LivePlaybackRetryPolicy.DEFAULT_BASE_DELAY_MS
    private var liveRetryScheduled = false
    private var activePlaybackToken = 0L
    private var isDestroying = false
    private var openTimeoutRunnable: Runnable? = null

    private fun schedulePlaybackOpenTimeout(requestToken: Long) {
        cancelPlaybackOpenTimeout()
        val timeoutMs = if (liveRetryCount == 0) 15_000L else 10_000L
        openTimeoutRunnable = Runnable {
            if (
                requestToken != activePlaybackToken ||
                hasStartedPlayback ||
                handedOff ||
                isDestroying ||
                isFinishing ||
                isDestroyed
            ) {
                return@Runnable
            }

            android.util.Log.w(
                "PlayerActivity",
                "Playback open timed out after ${timeoutMs}ms (attempt=$liveRetryCount)"
            )
            // A cold VLC start can stall while probing a remote movie. Try Media3
            // once for this title, keeping the saved position and engine preference.
            if (!isLiveStream && engineManager == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                (streamUrl.startsWith("https://", true) || streamUrl.startsWith("http://", true)) &&
                playbackRequested && !pausedForLifecycle
            ) {
                stopLegacyVlcPlayerAsync(releaseLibVlc = true)
                useExoPlayerPrimary = true
                initPlaybackEngine(allowVlcFallback = false)
                updateEngineBadgeText()
                return@Runnable
            }
            if (engineManager != null) {
                runCatching { engineManager?.stop() }
            } else {
                stopLegacyVlcPlayerAsync(releaseLibVlc = false)
            }
            setLoadingOverlayVisible(false)
            if (isLiveStream) {
                handleLiveStreamError()
            } else {
                showPlaybackError(getString(R.string.player_stream_error_with_external_hint))
            }
        }.also { handler.postDelayed(it, timeoutMs) }
    }

    private fun cancelPlaybackOpenTimeout() {
        openTimeoutRunnable?.let(handler::removeCallbacks)
        openTimeoutRunnable = null
    }
    
    // PIP (Picture-in-Picture) support
    private var isInPipMode = false
    private var optionSheetVisible = false
    private var optionSheetAnchorId = View.NO_ID
    private var settingsParentIndex: Int? = null
    private var channelDrawerVisible = false
    private var channelList: List<ChannelEntity> = emptyList()
    private var currentChannelIndex = -1

    // Modern dual-engine playback manager (ExoPlayer + VLC fallback)
    private var engineManager: PlayerEngineManager? = null
    private var broadcastBridge: PlayerBroadcastBridge? = null
    private var useExoPlayerPrimary = false
    private var resumeVodOnForeground = false
    private var controlGeneration = SystemClock.elapsedRealtimeNanos()
    private var playbackRequested = true
    private var pausedForLifecycle = false
    private var liveSupportJob: Job? = null
    private var airingProgram: EpgEntity? = null
    private var upcomingProgram: EpgEntity? = null
    private lateinit var performanceTier: DevicePerformance.Tier

    // Live UI polish, touch lock, sleep timer & up-next episode state
    private var videoWidth = 0
    private var videoHeight = 0
    private var isScreenLocked = false
    private var sleepTimerEndAtMs = 0L
    private var sleepTimerMinutes = 0
    private var nextEpisodeEntity: EpisodeEntity? = null
    private var nextEpisodeShown = false
    private var nextEpisodeDismissed = false
    private var nextEpisodeCountdownRemaining = 0
    private var lastSeekBarAccentColor: Int = 0
    private lateinit var touchGestureDetector: GestureDetector

    // Keep TV awake while a stream is on screen. FLAG_KEEP_SCREEN_ON alone is not enough
    // on some TV boxes that aggressively idle the SoC; pair it with a PARTIAL_WAKE_LOCK
    // for the playback lifecycle.
    private var playbackWakeLock: PowerManager.WakeLock? = null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Requests delivered to the player already on top start a new playback session.
        // Recreate the session with the new request, using the normal release/restore path.
        setIntent(intent)
        recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // singleTop lets a request stack a second player over an older one, for example one in
        // PiP. Only one may hold the stream: single-connection accounts reject a second one.
        playbackOwner?.get()?.takeIf { it !== this }?.handOffPlayback()
        playbackOwner = WeakReference(this)
        // TV must never sleep while a movie/series/channel is on screen. Set this BEFORE
        // setContentView so the flag is honored from the first frame.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        acquirePlaybackWakeLock()
        performanceTier = DevicePerformance.tier(this)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Handle deep-link intents (e.g. from Android TV home "Continue Watching")
        val deepLinkData = intent.data
        if (deepLinkData != null && deepLinkData.scheme == "moplayer" && deepLinkData.host == "play") {
            streamUrl = deepLinkData.getQueryParameter("url") ?: ""
            title = deepLinkData.getQueryParameter("title") ?: ""
            contentType = deepLinkData.getQueryParameter("type") ?: "MOVIE"
            contentId = deepLinkData.getQueryParameter("content_id") ?: streamUrl
            posterUrl = deepLinkData.getQueryParameter("poster_url")
            resumePosition = deepLinkData.getQueryParameter("resume")?.toLongOrNull() ?: 0L
        } else {
            // Normal launch via extras
            streamUrl = intent.getStringExtra(EXTRA_STREAM_URL) ?: ""
            title = intent.getStringExtra(EXTRA_TITLE) ?: ""
            contentType = intent.getStringExtra(EXTRA_TYPE) ?: "MOVIE"
            contentId = intent.getStringExtra(EXTRA_CONTENT_ID) ?: streamUrl
            posterUrl = intent.getStringExtra(EXTRA_POSTER_URL)
            resumePosition = intent.getLongExtra(EXTRA_RESUME_POSITION, 0)
            startFromBeginning = intent.getBooleanExtra(EXTRA_START_FROM_BEGINNING, false)
        }
        
        if (isLiveStream) setResult(RESULT_OK, Intent().putExtra(EXTRA_CONTENT_ID, contentId))

        // Series episode extras
        seriesId = intent.getStringExtra(EXTRA_SERIES_ID)
        seriesName = intent.getStringExtra(EXTRA_SERIES_NAME)
        seasonNumber = intent.getIntExtra(EXTRA_SEASON_NUMBER, -1).takeIf { it >= 0 }
        episodeNumber = intent.getIntExtra(EXTRA_EPISODE_NUMBER, -1).takeIf { it >= 0 }

        // Check stream URL and external player preference
        activityScope.launch {
            if (streamUrl.isEmpty()) {
                Toast.makeText(this@PlayerActivity, getString(R.string.player_no_stream_url), Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }

            if (!playerPreferences.shouldUseInternalPlayer()) {
                if (launchExternalPlayer()) {
                    finish()
                    return@launch
                }
            }

            val playerType = playerPreferences.getPlayerType()
            useExoPlayerPrimary = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                (playerType == com.mo.moplayer.util.PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER || isForcedLiveHls())

            loadPlayerSettings()
            if (isLiveStream) {
                liveAllowedFormats = LiveStreamRouting.allowedFormats(repository.getActiveServerSync()?.serverInfo)
            }

            binding.tvTitle.text = title
            binding.tvSubtitle.text = contentTypeLabel()
            updatePlaybackChrome()

            if (!startFromBeginning && resumePosition == 0L && contentId.isNotEmpty()) {
                resumePosition = loadSavedPositionSuspend()
            }

            setupControls()
            applyPlayerTheme(themeManager.currentAccentColor.value, themeManager.appearance.value)
            updateEngineBadgeText()
            binding.loadingOverlay.visibility = View.VISIBLE
            if (isLiveStream) {
                loadLiveSupportData()
            } else {
                loadNextEpisodeIfSeries()
            }

            // A dead subscription would otherwise spin through buffering + retries before
            // failing. Surface the clear "subscription expired" message immediately instead.
            if (isActiveSubscriptionExpired()) {
                setLoadingOverlayVisible(false)
                showSubscriptionExpiredError()
                return@launch
            }

            binding.root.post {
                // View posts outlive the activity handler: never start a stream for a player
                // that is already closing or was replaced.
                if (handedOff || isDestroying || isFinishing) return@post
                if (useExoPlayerPrimary || liveNeedsMedia3()) {
                    initPlaybackEngine()
                } else {
                    // Legacy VLC path (default): preserve all existing behavior
                    initVLC()
                    playStream()
                }
                startClockUpdate()
                startProgressSaving()
                showControls()

                // Register broadcast bridge for PlaybackService to Activity remote control.
                val bridge = PlayerBroadcastBridge(this@PlayerActivity, object : PlayerBroadcastBridge.PlayerControlListener {
                    override fun onPlayRequested() {
                        if (pausedForLifecycle && !isLiveStream) {
                            playbackRequested = true
                            resumeVodOnForeground = true
                            syncPlaybackServiceState()
                        } else requestPlayback(true)
                    }
                    override fun onPauseRequested() {
                        requestPlayback(false)
                    }
                    override fun onSystemPauseRequested() {
                        // Android TV can pause the media session between onPause and onStop.
                        // Preserve the viewer's intention across that automatic transition;
                        // explicit remote/notification commands still use onPauseRequested.
                        if (!isLiveStream && !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                            resumeVodOnForeground = playbackRequested
                            pausedForLifecycle = true
                            engineManager?.pause() ?: mediaPlayer?.pause()
                            syncPlaybackServiceState()
                        } else requestPlayback(false)
                    }
                    override fun onPlayPauseRequested() { togglePlayPause() }
                    override fun onStopRequested() {
                        if (engineManager != null) {
                            engineManager?.stop()
                        } else {
                            stopLegacyVlcPlayerAsync(releaseLibVlc = false)
                        }
                        saveCurrentProgress()
                        finish()
                    }
                    override fun onSeekRequested(forward: Boolean, amountMs: Long) {
                        seekBy(if (forward) amountMs else -amountMs)
                    }
                    override fun onSeekToRequested(positionMs: Long) { seekToPosition(positionMs) }
                    override fun onNextChannelRequested() { playAdjacentChannel(1) }
                    override fun onPreviousChannelRequested() { playAdjacentChannel(-1) }
                    override fun onShowControlsRequested() { showControls() }
                }, isCurrentCommand = { it == controlGeneration })
                bridge.register()
                broadcastBridge = bridge

                // Keep playback alive via the foreground service.
                PlaybackService.start(this@PlayerActivity, title, isLiveStream, controlGeneration)
            }
        }
    }

    private suspend fun launchExternalPlayer(): Boolean {
        return try {
            val intent = playerPreferences.createExternalPlayerIntent(streamUrl, title)
            if (intent != null) {
                // Add resume position if available
                if (resumePosition > 0) {
                    intent.putExtra("position", resumePosition.toInt())
                }
                startActivity(intent)
                true
            } else {
                Toast.makeText(
                    this@PlayerActivity,
                    getString(R.string.player_external_not_available),
                    Toast.LENGTH_SHORT
                ).show()
                false
            }
        } catch (e: Exception) {
            Toast.makeText(
                this@PlayerActivity,
                getString(R.string.player_external_launch_failed, e.message ?: ""),
                Toast.LENGTH_SHORT
            ).show()
            false
        }
    }
    
    /**
     * Load saved watch position from Room. Returns the position in ms, or 0 if none.
     * This is a suspend function so it completes before initVLC() is called.
     */
    private suspend fun loadSavedPositionSuspend(): Long {
        return try {
            val history = watchHistoryRepository.getWatchHistory(contentId)
            if (history != null && !history.completed) history.positionMs else 0L
        } catch (e: Exception) {
            0L
        }
    }

    private suspend fun loadPlayerSettings() {
        vlcBufferMs = playerPreferences.bufferSize.first()
        vlcHardwareAccelerationEnabled = playerPreferences.hardwareAcceleration.first()
        vlcPlaybackProfile = playerPreferences.playbackProfile.first()
        pipModeEnabled = playerPreferences.pipModeEnabled.first()
        controlsTimeoutMs = tvUiPreferences.playerAutoHideSeconds.first() * 1000L
    }
    
    private fun startProgressSaving() {
        handler.removeCallbacks(saveProgressRunnable)
        handler.post(saveProgressRunnable)
    }
    
    private val saveProgressRunnable = object : Runnable {
        override fun run() {
            saveCurrentProgress()
            handler.postDelayed(this, PROGRESS_SAVE_INTERVAL)
        }
    }
    
    private fun saveCurrentProgress() {
        val currentPosition = currentPlaybackPositionMs()
        val duration = currentPlaybackDurationMs()
        syncPlaybackServiceState(currentPosition, duration)
        
        // Only save if we have valid content and have played for at least 5 seconds
        if (contentId.isNotEmpty() && currentPosition > 5000 && duration > 0) {
            activityScope.launch {
                try {
                    watchHistoryRepository.updateWatchProgress(
                        contentId = contentId,
                        type = contentType,
                        name = title,
                        posterUrl = posterUrl,
                        positionMs = currentPosition,
                        durationMs = duration,
                        seasonNumber = seasonNumber,
                        episodeNumber = episodeNumber,
                        seriesId = seriesId,
                        seriesName = seriesName
                    )
                    // Publish to Android TV home "Continue Watching" row
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isLiveStream) {
                        TvRecommendationHelper(this@PlayerActivity).publishWatchNext(
                            contentId = contentId,
                            title = title,
                            subtitle = seasonNumber?.let { season ->
                                episodeNumber?.let { episode ->
                                    getString(R.string.series_season_episode_short_format, season, episode)
                                }
                            },
                            posterUrl = posterUrl,
                            type = if (contentType.equals("MOVIE", ignoreCase = true)) "movie" else "series",
                            progressMs = currentPosition,
                            durationMs = duration,
                            resumeUrl = streamUrl
                        )
                    }
                } catch (e: Exception) {
                    // Ignore errors
                }
            }
        }
    }

    private fun syncPlaybackServiceState(
        positionMs: Long = currentPlaybackPositionMs(),
        durationMs: Long = currentPlaybackDurationMs()
    ) {
        // onStop gives a closing player a newer generation; after a handoff that would make
        // the service take it for the owner and route system media commands to a dead player.
        if (handedOff) return
        PlaybackService.updateState(
            context = this,
            title = title,
            isLive = isLiveStream,
            isPlaying = playbackRequested && !pausedForLifecycle,
            positionMs = positionMs,
            durationMs = durationMs,
            controlGeneration = controlGeneration,
        )
    }

    /**
     * Initialize the modern dual-engine playback system.
     * Uses ExoPlayer if user selected it in settings; otherwise VLC.
     */
    private fun initPlaybackEngine(allowVlcFallback: Boolean = true) {
        if (streamUrl.isEmpty()) return
        playbackRequested = true
        pausedForLifecycle = false

        engineManager = PlayerEngineManager(this, isLiveStream).also { manager ->
            manager.liveAllowedFormats = if (isForcedLiveHls()) setOf("m3u8") else liveAllowedFormats
            // Media3-only live HLS must not even create LibVLC (native init on the main thread).
            manager.setPrimaryEngine(useExoPlayerPrimary || liveNeedsMedia3())
            manager.attachViews(binding.exoPlayerView, binding.vlcVideoLayout)
        }

        if (useExoPlayerPrimary || liveNeedsMedia3()) {
            // Switch to ExoPlayer surface
            binding.vlcVideoLayout.visibility = View.GONE
            binding.exoPlayerView.visibility = View.VISIBLE
        } else {
            // VLC mode: keep legacy layout
            binding.exoPlayerView.visibility = View.GONE
            binding.vlcVideoLayout.visibility = View.VISIBLE
        }

        // Fallback callback: if ExoPlayer fails and VLC takes over, switch surface
        engineManager?.addCallback(object : PlayerEngine.Callback {
            override fun onEngineChanged() { attachPlaybackEngineView() }
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    androidx.media3.common.Player.STATE_READY -> {
                        hasStartedPlayback = true
                        cancelPlaybackOpenTimeout()
                        handler.removeCallbacks(rebufferShowRunnable)
                        setLoadingOverlayVisible(false)
                        binding.errorOverlay.visibility = View.GONE
                        liveRetryCount = 0
                        liveRetryScheduled = false
                        LivePlaybackRetryPolicy.onSuccess()
                        startProgressUpdate()
                        updateDuration()
                    }
                    androidx.media3.common.Player.STATE_ENDED -> {
                        if (isLiveStream) {
                            handleLiveStreamEnded()
                        } else {
                            handleVodEnded()
                        }
                    }
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                renderPlayPause(isPlaying)
                if (isPlaying) startProgressUpdate()
            }
            override fun onPlaybackError(error: PlayerEngine.PlaybackError) {
                android.util.Log.w("PlayerActivity", "Playback engine error: ${error.javaClass.simpleName}")
                cancelPlaybackOpenTimeout()
                setLoadingOverlayVisible(false)
                if (error === PlayerEngine.PlaybackError.AccessChallenge) {
                    // Invalidate pending attempts. Retry remains an explicit viewer action.
                    activePlaybackToken++
                    liveRetryScheduled = false
                    showPlaybackError(getString(R.string.player_access_challenge))
                } else if (isLiveStream) {
                    handleLiveStreamError()
                } else {
                    showPlaybackError(getString(R.string.player_stream_error_with_external_hint))
                }
            }
            override fun onPositionChanged(positionMs: Long, durationMs: Long) {
                if (!seeking) updateProgress()
                updateDuration()
            }
            override fun onVideoSizeChanged(width: Int, height: Int) {
                if (width > 0 && height > 0) {
                    videoWidth = width
                    videoHeight = height
                    updateEngineBadgeText()
                }
                if (engineManager?.isFallbackActive == true && binding.vlcVideoLayout.visibility != View.VISIBLE) {
                    // Switched to VLC fallback; swap surfaces.
                    binding.exoPlayerView.visibility = View.GONE
                    binding.vlcVideoLayout.visibility = View.VISIBLE
                }
            }
            override fun onTracksChanged(audio: List<PlayerEngine.TrackInfo>, subtitles: List<PlayerEngine.TrackInfo>) {}
            override fun onBuffering(buffering: Boolean) {
                runOnUiThread { setRebufferingState(buffering) }
            }
        })

        val requestToken = ++activePlaybackToken
        engineManager?.play(streamUrl, title, resumePosition, allowVlcFallback)
        schedulePlaybackOpenTimeout(requestToken)
    }

    private fun attachPlaybackEngineView() {
        val manager = engineManager ?: return
        if (manager.isUsingVlc) {
            binding.exoPlayerView.visibility = View.GONE
            binding.vlcVideoLayout.visibility = View.VISIBLE
        } else {
            binding.vlcVideoLayout.visibility = View.GONE
            binding.exoPlayerView.visibility = View.VISIBLE
        }
        manager.attachViews(binding.exoPlayerView, binding.vlcVideoLayout)
    }

    private fun initVLC() {
        val nativeVlc = NativeVlcLoader.ensureAvailable(this)
        if (!nativeVlc.available) {
            android.util.Log.e("PlayerActivity", nativeVlc.message)
            setLoadingOverlayVisible(false)
            showPlaybackError(getString(R.string.player_unavailable_use_external))
            return
        }

        // Multi-strategy initialization for x86 emulator compatibility
        val cachingMs = if (api24SafePlayerMode) {
            vlcBufferMs.coerceAtLeast(if (isLiveStream) 3500 else 3000)
        } else {
            vlcBufferMs.coerceAtLeast(500)
        }
        
        val cpuCores = Runtime.getRuntime().availableProcessors()
        val dynamicThreadCount = adaptiveDecoderThreads(cpuCores)
        
        val hardwareEnabledForThisDevice = vlcHardwareAccelerationEnabled
        val codecOption = if (hardwareEnabledForThisDevice) {
            if (api24SafePlayerMode) "--codec=mediacodec_jni,all" else "--codec=mediacodec_ndk,mediacodec_jni,all"
        } else {
            "--codec=all"
        }

        data class Quad(val a: String, val b: String, val c: String, val d: String)
        val (dropLateFramesOpt, skipFramesOpt, avcodecSkipFrameOpt, avcodecSkipIdctOpt) = when (vlcPlaybackProfile) {
            com.mo.moplayer.util.PlayerPreferences.PLAYBACK_PROFILE_QUALITY -> Quad(
                "--no-drop-late-frames",
                "--no-skip-frames",
                "--avcodec-skip-frame=-1",
                "--avcodec-skip-idct=-1"
            )
            com.mo.moplayer.util.PlayerPreferences.PLAYBACK_PROFILE_PERFORMANCE -> Quad(
                "--drop-late-frames",
                "--skip-frames",
                "--avcodec-skip-frame=1",
                "--avcodec-skip-idct=1"
            )
            else -> Quad(
                "--drop-late-frames",
                "--skip-frames",
                "--avcodec-skip-frame=0",
                "--avcodec-skip-idct=0"
            )
        }

        fun optionsOf(vararg opts: String): ArrayList<String> {
            return arrayListOf<String>().apply {
                add("--quiet")
                add("--no-stats")
                add("--no-video-title-show")
                add("--no-osd")
                add("--no-sub-autodetect-file")
                if (isLiveStream) {
                    add("--no-spu")
                    add("--text-renderer=dummy")
                }
                add("--aout=android_audiotrack")
                add("--no-spdif")
                add("--no-audio-time-stretch")
                addAll(opts)
            }
        }

        val strategies = listOf(
            // Strategy 1: API 24 safe. Avoid OpenSLES; it crashes AudioTrackShared on
            // some Android TV 7 emulators and low-end boxes.
            Pair("API24Safe", optionsOf(
                "--network-caching=$cachingMs",
                "--live-caching=$cachingMs",
                "--file-caching=$cachingMs",
                dropLateFramesOpt,
                skipFramesOpt,
                avcodecSkipFrameOpt,
                avcodecSkipIdctOpt
            )),
            // Strategy 2: Basic with caching
            Pair("Basic", optionsOf(
                dropLateFramesOpt,
                skipFramesOpt,
                avcodecSkipFrameOpt,
                avcodecSkipIdctOpt,
                "--network-caching=$cachingMs",
                "--live-caching=$cachingMs",
                "--file-caching=$cachingMs"
            )),
            // Strategy 3: Full options with 4K/8K support (for real devices)
            Pair("Full", optionsOf(
                "--network-caching=$cachingMs",
                "--live-caching=$cachingMs",
                "--file-caching=$cachingMs",
                codecOption,
                dropLateFramesOpt,
                skipFramesOpt,
                avcodecSkipFrameOpt,
                avcodecSkipIdctOpt,
                "--avcodec-fast",
                "--avcodec-threads=$dynamicThreadCount",
                "--androidwindow-chroma=RV32"
            ))
        )

        var lastException: Throwable? = null
        
        for ((strategyName, options) in strategies) {
            try {
                android.util.Log.d("PlayerActivity", "Trying VLC initialization strategy: $strategyName")
                val vlc = LibVLC(this, options)
                libVLC = vlc
                bindLegacyVlcPlayer(vlc)
                
                android.util.Log.i("PlayerActivity", "VLC initialized successfully with strategy: $strategyName")
                return // Success! Exit function
                
            } catch (e: Throwable) {
                android.util.Log.w("PlayerActivity", "VLC initialization failed with strategy $strategyName: ${e.message}")
                lastException = e
                val failedPlayer = mediaPlayer
                val failedVlc = libVLC
                mediaPlayer = null
                libVLC = null
                VlcTeardownExecutor.stopAndReleaseAsync(failedPlayer, failedVlc)
            }
        }
        
        // All strategies failed
        android.util.Log.e("PlayerActivity", "All VLC initialization strategies failed", lastException)
        runOnUiThread {
            Toast.makeText(this, getString(R.string.player_unavailable_use_external), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun bindLegacyVlcPlayer(vlc: LibVLC): MediaPlayer {
        val player = MediaPlayer(vlc)
        mediaPlayer = player
        if (binding.vlcVideoLayout.visibility == View.VISIBLE) {
            runCatching { player.attachViews(binding.vlcVideoLayout, null, false, false) }
        }
        player.setEventListener { event ->
            runOnUiThread {
                if (isDestroying || isFinishing || isDestroyed || mediaPlayer !== player) return@runOnUiThread
                when (event.type) {
                    MediaPlayer.Event.Playing -> {
                        if (BuildConfig.DEBUG) android.util.Log.d("ClassicPlayback", "VLC playing requested=$playbackRequested lifecycle=$pausedForLifecycle")
                        hasStartedPlayback = true
                        cancelPlaybackOpenTimeout()
                        handler.removeCallbacks(rebufferShowRunnable)
                        setLoadingOverlayVisible(false)
                        binding.errorOverlay.visibility = View.GONE
                        renderPlayPause(true)
                        startProgressUpdate()
                        liveRetryCount = 0
                        liveRetryScheduled = false
                        LivePlaybackRetryPolicy.onSuccess()
                        updateVlcVideoDimensions()
                    }
                    MediaPlayer.Event.Vout -> {
                        updateVlcVideoDimensions()
                    }
                    MediaPlayer.Event.Paused -> {
                        if (BuildConfig.DEBUG) android.util.Log.d("ClassicPlayback", "VLC paused requested=$playbackRequested lifecycle=$pausedForLifecycle")
                        renderPlayPause(false)
                    }
                    MediaPlayer.Event.Buffering -> {
                        setRebufferingState(event.buffering < 100f)
                    }
                    MediaPlayer.Event.EndReached -> {
                        if (isLiveStream) {
                            handleLiveStreamEnded()
                        } else {
                            handleVodEnded()
                        }
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        cancelPlaybackOpenTimeout()
                        setLoadingOverlayVisible(false)
                        if (isLiveStream) {
                            handleLiveStreamError()
                        } else {
                            showPlaybackError(getString(R.string.player_stream_error_with_external_hint))
                        }
                    }
                    MediaPlayer.Event.TimeChanged -> {
                        if (!seeking) {
                            updateProgress()
                        }
                    }
                    MediaPlayer.Event.LengthChanged -> {
                        updateDuration()
                    }
                }
            }
        }
        return player
    }

    private fun stopLegacyVlcPlayerAsync(releaseLibVlc: Boolean = false) {
        val oldPlayer = mediaPlayer
        val oldVlc = if (releaseLibVlc) libVLC else null
        mediaPlayer = null
        if (releaseLibVlc) libVLC = null
        runCatching {
            oldPlayer?.setEventListener(null)
            oldPlayer?.detachViews()
        }
        VlcTeardownExecutor.stopAndReleaseAsync(oldPlayer, oldVlc)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupControls() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnErrorBack.setOnClickListener { finish() }

        binding.btnPreviousChannel.setOnClickListener { playAdjacentChannel(-1) }
        binding.btnNextChannel.setOnClickListener { playAdjacentChannel(1) }
        binding.btnPlayPause.setOnClickListener { togglePlayPause() }
        binding.btnRewind.setOnClickListener { seekBackward() }
        binding.btnForward.setOnClickListener { seekForward() }

        binding.btnGuide.setOnClickListener { toggleChannelDrawer() }
        binding.btnAudio.setOnClickListener { showAudioTrackSheet() }
        binding.btnSubtitles.setOnClickListener { showSubtitleSheet() }
        binding.btnPlayerOptions.setOnClickListener { showPlaybackSettings() }
        binding.btnEngineBadge.setOnClickListener { showEngineSwitchSheet() }
        binding.btnSleepTimer.setOnClickListener { showSleepTimerSheet() }
        binding.btnLockScreen.setOnClickListener { setScreenLocked(true) }
        binding.btnUnlockScreen.setOnClickListener { setScreenLocked(false) }
        binding.btnPlayNextEpisode.setOnClickListener { playNextEpisode() }
        binding.btnDismissNextEpisode.setOnClickListener { dismissNextEpisodeCard() }

        touchGestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isScreenLocked) {
                    flashUnlockButton()
                } else {
                    toggleControls()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (isScreenLocked || isLiveStream) return false
                val width = binding.playerTouchLayer.width.takeIf { it > 0 } ?: return false
                if (e.x < width * 0.5f) {
                    seekBy(-10_000L)
                } else {
                    seekBy(10_000L)
                }
                return true
            }
        })
        binding.playerTouchLayer.setOnTouchListener { _, event ->
            touchGestureDetector.onTouchEvent(event)
        }

        binding.btnRetry.setOnClickListener {
            if (subscriptionExpiredMode) {
                openLoginForNewSourceFromPlayer()
                return@setOnClickListener
            }
            liveRetryCount = 0
            liveRetryScheduled = false
            LivePlaybackRetryPolicy.reset()
            restartCurrentStream()
        }
        binding.btnStreamDiagnostics.setOnClickListener { showStreamDiagnostics() }
        binding.optionSheet.setOnClickListener { hideOptionSheet() }
        binding.channelDrawer.setOnClickListener { hideChannelDrawer() }

        // SeekBar
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val duration = currentPlaybackDurationMs()
                    val position = (progress / 100f * duration).toLong()
                    binding.tvPosition.text = formatTime(position)
                    val current = currentPlaybackPositionMs()
                    showSeekHud(position - current, position, duration)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                seeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val progress = seekBar?.progress ?: 0
                val duration = currentPlaybackDurationMs()
                val position = (progress / 100f * duration).toLong()
                engineManager?.seekTo(position) ?: run { mediaPlayer?.time = position }
                seeking = false
                resetControlsTimeout()
            }
        })

        // External player dialog buttons
        binding.btnMxPlayer.setOnClickListener { openInExternalPlayer("mx") }
        binding.btnVlcExternal.setOnClickListener { openInExternalPlayer("vlc") }
        binding.btnOtherPlayer.setOnClickListener { openInExternalPlayer("other") }
        binding.btnCancelExternal.setOnClickListener { hideExternalPlayerDialog() }

        listOf(
            binding.btnBack,
            binding.btnEngineBadge,
            binding.btnSleepTimer,
            binding.btnLockScreen,
            binding.btnErrorBack,
            binding.btnPreviousChannel,
            binding.btnRewind,
            binding.btnPlayPause,
            binding.btnForward,
            binding.btnNextChannel,
            binding.btnGuide,
            binding.btnAudio,
            binding.btnSubtitles,
            binding.btnPlayerOptions,
            binding.seekBar
        ).forEach { view ->
            view.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    binding.tvTransportAction.text = view.contentDescription ?: ""
                    resetControlsTimeout()
                }
            }
        }
    }

    override fun onAppearanceChanged(appearance: ClassicAppearance) {
        if (::binding.isInitialized) {
            applyPlayerTheme(getAccentColor().takeIf { it != 0 } ?: themeManager.currentAccentColor.value, appearance)
        }
    }

    override fun applyThemeToViews(color: Int) {
        if (::binding.isInitialized) {
            applyPlayerTheme(color, themeManager.appearance.value)
        }
    }

    private fun setBackgroundPreservingPadding(view: View, drawable: android.graphics.drawable.Drawable) {
        val l = view.paddingLeft
        val t = view.paddingTop
        val r = view.paddingRight
        val b = view.paddingBottom
        view.background = drawable
        view.backgroundTintList = null
        view.setPadding(l, t, r, b)
    }

    private fun applyPlayerTheme(accentColor: Int, appearance: ClassicAppearance) {
        val panelCorner22 = 22f
        setBackgroundPreservingPadding(
            binding.errorOverlay,
            FocusStyleHelper.createPanelSurface(this, accentColor, appearance, cornerRadiusDp = panelCorner22)
        )
        setBackgroundPreservingPadding(
            binding.optionSheetCard,
            FocusStyleHelper.createPanelSurface(this, accentColor, appearance)
        )
        setBackgroundPreservingPadding(
            binding.channelDrawerPanel,
            FocusStyleHelper.createPanelSurface(this, accentColor, appearance)
        )
        setBackgroundPreservingPadding(
            binding.externalPlayerCard,
            FocusStyleHelper.createPanelSurface(this, accentColor, appearance)
        )
        setBackgroundPreservingPadding(
            binding.nextEpisodeCard,
            FocusStyleHelper.createPanelSurface(this, accentColor, appearance)
        )
        setBackgroundPreservingPadding(
            binding.seekHudPill,
            FocusStyleHelper.createPanelSurface(this, accentColor, appearance, cornerRadiusDp = 16f)
        )

        val fgOnAccent = FocusStyleHelper.readableForegroundColor(accentColor)
        binding.btnPlayPause.background = FocusStyleHelper.createCirclePlayButton(this, accentColor)
        binding.btnPlayPause.imageTintList = ColorStateList.valueOf(fgOnAccent)

        val iconButtons = listOf(
            binding.btnBack,
            binding.btnSleepTimer,
            binding.btnLockScreen,
            binding.btnPreviousChannel,
            binding.btnRewind,
            binding.btnForward,
            binding.btnNextChannel,
            binding.btnGuide,
            binding.btnSubtitles,
            binding.btnAudio,
            binding.btnPlayerOptions
        )
        val controls = ClassicControlStyle(appearance, accentColor)
        iconButtons.forEach { controls.applyTo(it, pill = true) }

        setBackgroundPreservingPadding(
            binding.btnEngineBadge,
            FocusStyleHelper.createChipBackground(this, accentColor, appearance)
        )
        setBackgroundPreservingPadding(
            binding.btnUnlockScreen,
            FocusStyleHelper.createChipBackground(this, accentColor, appearance)
        )

        if (lastSeekBarAccentColor != accentColor) {
            lastSeekBarAccentColor = accentColor
            binding.seekBar.progressDrawable = FocusStyleHelper.createSeekBarProgressDrawable(this, accentColor)
            binding.seekBar.thumb = FocusStyleHelper.createSeekBarThumbDrawable(this, accentColor)
        }

        binding.playerLoadingProgress.indeterminateTintList = ColorStateList.valueOf(accentColor)
        binding.tvNextEpisodeEyebrow.setTextColor(accentColor)
        binding.tvSleepTimerBadge.setTextColor(accentColor)
        binding.ivSeekHudIcon.imageTintList = ColorStateList.valueOf(accentColor)
        binding.ivUnlockIcon.imageTintList = ColorStateList.valueOf(accentColor)

        // One action language across player dialogs: filled accent pill for the primary
        // action, living controls for the rest, all with the same radius and focus ring.
        val primaryInk = FocusStyleHelper.readableForegroundColor(accentColor)
        listOf(binding.btnRetry, binding.btnPlayNextEpisode).forEach { btn ->
            setBackgroundPreservingPadding(btn, FocusStyleHelper.createPrimaryPill(this, accentColor))
            btn.setTextColor(primaryInk)
        }
        listOf(
            binding.btnErrorBack,
            binding.btnStreamDiagnostics,
            binding.btnDismissNextEpisode,
            binding.btnMxPlayer,
            binding.btnVlcExternal,
            binding.btnOtherPlayer,
            binding.btnCancelExternal
        ).forEach { btn ->
            setBackgroundPreservingPadding(btn, FocusStyleHelper.createLivingControl(this, accentColor, appearance))
            btn.setTextColor(getColor(R.color.cinematic_text_primary))
        }
    }

    private fun playStream() {
        if (liveNeedsMedia3()) {
            // Zapped from a TS channel to live HLS that LibVLC must not play: hand over to Media3.
            stopLegacyVlcPlayerAsync()
            initPlaybackEngine()
            return
        }
        try {
            val requestToken = ++activePlaybackToken
            playbackRequested = true
            pausedForLifecycle = false
            liveRetryScheduled = false
            setLoadingOverlayVisible(true)
            hasStartedPlayback = false
            binding.errorOverlay.visibility = View.GONE

            // Check if LibVLC is available
            if (libVLC == null) {
                setLoadingOverlayVisible(false)
                showPlaybackError(getString(R.string.player_not_available_restart))
                Toast.makeText(
                    this,
                    getString(R.string.player_not_available_restart),
                    Toast.LENGTH_LONG
                ).show()
                return
            }

            if (!isSupportedStreamScheme(streamUrl)) {
                setLoadingOverlayVisible(false)
                showPlaybackError(getString(R.string.player_unsupported_stream_format))
                return
            }

            val playbackUrl = if (isLiveStream) livePlaybackUrl(streamUrl, liveRetryCount) else streamUrl
            val uri = Uri.parse(playbackUrl)
            val media = Media(libVLC, uri)
            val hardwareEnabledForThisDevice = vlcHardwareAccelerationEnabled
            media.setHWDecoderEnabled(hardwareEnabledForThisDevice, false)
            
            // Dynamic thread count for 4K/8K performance
            val cpuCores = Runtime.getRuntime().availableProcessors()
            val dynamicThreads = adaptiveDecoderThreads(cpuCores)
            
            // Use adaptive buffering based on network type
            val adaptiveBuffer = getAdaptiveBufferMs()
            // Increased minimum buffer for 4K/8K streams
            val cachingMs = if (uri.scheme == "file" || uri.scheme == "content") 300 else stableVlcCachingMs(adaptiveBuffer)
            media.addOption(":network-caching=$cachingMs")
            media.addOption(":aout=android_audiotrack")
            media.addOption(":no-spdif")
            media.addOption(":no-audio-time-stretch")
            media.addOption(":http-user-agent=Mozilla/5.0 (Linux; Android TV 7.0) MoPlayer/1.0 VLC")
            media.addOption(":http-referrer=")

            // Live streams need extra buffering stability and optimized settings for 4K/8K
            if (isLiveStream) {
                media.addOption(":live-caching=$cachingMs")
                media.addOption(":file-caching=$cachingMs")
                media.addOption(":avcodec-fast")
                media.addOption(":avcodec-threads=$dynamicThreads")
                if (hardwareEnabledForThisDevice) {
                    media.addOption(":avcodec-hw=any")  // Use hardware decoder when available
                }
                // Keep it tolerant; some devices misbehave with strict sync on IPTV
                media.addOption(":clock-jitter=0")
                media.addOption(":clock-synchro=0")
                // Enhanced live stream options for smoother 4K/8K playback
                media.addOption(":no-audio-time-stretch") // Avoid audio pitch issues
                media.addOption(":sout-mux-caching=${if (performanceTier == DevicePerformance.Tier.LOW) 2500 else 5000}")
                media.addOption(":prefetch-buffer-size=${if (performanceTier == DevicePerformance.Tier.LOW) 2097152 else 8388608}")
                media.addOption(":http-reconnect") // Auto reconnect on HTTP streams
            } else {
                // VOD content options with 4K/8K support
                media.addOption(":file-caching=$cachingMs")
                media.addOption(":avcodec-threads=$dynamicThreads")
            }
            
            // Set start position if resuming
            if (resumePosition > 0) {
                media.addOption(":start-time=${resumePosition / 1000}")
            }

            if (mediaPlayer?.isPlaying == true || liveRetryCount > 0) {
                stopLegacyVlcPlayerAsync(releaseLibVlc = false)
            }
            if (requestToken != activePlaybackToken) {
                media.release()
                return
            }
            val activeVlc = libVLC
            val player = mediaPlayer ?: activeVlc?.let { bindLegacyVlcPlayer(it) }
            if (player == null) {
                media.release()
                setLoadingOverlayVisible(false)
                showPlaybackError(getString(R.string.player_not_available_restart))
                return
            }
            player.media = media
            media.release()
            player.play()
            schedulePlaybackOpenTimeout(requestToken)
            
            // Also seek to position after playback starts (more reliable)
            if (resumePosition > 0) {
                handler.postDelayed({
                    if (requestToken == activePlaybackToken && mediaPlayer?.isPlaying == true) {
                        mediaPlayer?.time = resumePosition
                    }
                }, 1000)
            }

        } catch (e: Exception) {
            setLoadingOverlayVisible(false)
            showPlaybackError(getString(R.string.player_stream_error_with_external_hint))
        }
    }

    private fun isSupportedStreamScheme(url: String): Boolean {
        val scheme = runCatching { Uri.parse(url).scheme?.lowercase(Locale.ROOT) }.getOrNull()
        return scheme in setOf("http", "https", "rtmp", "rtsp", "udp", "rtp", "file", "content")
    }

    /**
     * URL for the legacy LibVLC path. LibVLC gets live channels as MPEG-TS and never switches back
     * to HLS on a retry: its HLS module aborts the app on playlist refresh gaps (LiveStreamRouting).
     */
    @Suppress("UNUSED_PARAMETER")
    private fun livePlaybackUrl(url: String, attempt: Int): String =
        LiveStreamRouting.forLibVlc(url, liveAllowedFormats)

    /** Keep live HLS away from the native adaptive demuxer after TS startup fails. */
    private fun isForcedLiveHls(): Boolean =
        isLiveStream && intent.getBooleanExtra(EXTRA_LIVE_HLS_FALLBACK, false) && LiveStreamRouting.isHls(streamUrl)

    private fun liveNeedsMedia3(): Boolean =
        isLiveStream && (isForcedLiveHls() || LiveStreamRouting.needsMedia3(streamUrl, liveAllowedFormats))

    private fun showStreamDiagnostics() {
        val network = getString(if (isNetworkAvailable()) R.string.stream_network_connected else R.string.stream_network_offline)
        val engine = when {
            engineManager?.isUsingVlc == true || mediaPlayer != null -> "LibVLC"
            engineManager != null -> "Media3"
            else -> getString(R.string.stream_engine_not_started)
        }
        val stream = getString(if (isLiveStream) R.string.stream_kind_live else R.string.stream_kind_video)
        val message = buildList {
            add(getString(R.string.stream_diagnostic_network, network))
            add(getString(R.string.stream_diagnostic_engine, engine))
            add(getString(R.string.stream_diagnostic_source, stream))
            if (videoWidth > 0 && videoHeight > 0) {
                add(getString(R.string.player_quality_now, videoDimensionsLabel(videoWidth, videoHeight)))
            }
            if (isLiveStream) add(getString(R.string.stream_diagnostic_retries, liveRetryCount))
            if (engine == "LibVLC") add(getString(R.string.stream_diagnostic_buffer, vlcBufferMs))
        }.joinToString("\n")
        android.app.AlertDialog.Builder(this, R.style.AlertDialogTheme)
            .setTitle(R.string.stream_diagnostics)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .create().apply {
                setOnDismissListener {
                    if (binding.errorOverlay.isVisible) binding.btnStreamDiagnostics.requestFocus()
                }
                show()
            }
    }

    private fun showPlaybackError(message: String) {
        // Reset any prior "subscription expired" framing so the retry button behaves normally.
        subscriptionExpiredMode = false
        binding.btnRetry.setText(R.string.retry)
        binding.tvErrorMessage.text = message
        binding.tvErrorSource.text = getString(
            if (isLiveStream) R.string.player_error_source_live else R.string.player_error_source_video,
            title.ifBlank { getString(R.string.app_name) }
        )
        binding.errorOverlay.visibility = View.VISIBLE
        binding.bottomControlsBar.visibility = View.GONE
        binding.bottomScrim.visibility = View.GONE
        binding.btnRetry.requestFocus()
    }

    // True while the error overlay is showing the subscription-expired message; flips the
    // retry button into a "sign in again" action.
    private var subscriptionExpiredMode = false

    /** Active Xtream source is out of days / reported dead by the panel. Offline-safe check. */
    private suspend fun isActiveSubscriptionExpired(): Boolean {
        return try {
            val server = repository.getActiveServerSync() ?: return false
            if (!server.serverType.equals("xtream", ignoreCase = true)) return false
            com.mo.moplayer.util.ProviderSubscription.isExpired(server)
        } catch (e: Exception) {
            false
        }
    }

    private fun showSubscriptionExpiredError() {
        subscriptionExpiredMode = true
        binding.tvErrorMessage.text = getString(R.string.player_subscription_expired)
        binding.tvErrorSource.text = getString(
            R.string.player_error_source_live,
            title.ifBlank { getString(R.string.app_name) }
        )
        binding.btnRetry.setText(R.string.subscription_expired_new_signin)
        binding.errorOverlay.visibility = View.VISIBLE
        binding.bottomControlsBar.visibility = View.GONE
        binding.bottomScrim.visibility = View.GONE
        binding.btnRetry.requestFocus()
    }

    private fun openLoginForNewSourceFromPlayer() {
        val intent = Intent(this, com.mo.moplayer.ui.login.LoginActivity::class.java).apply {
            putExtra("add_new_server", true)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
        finish()
    }

    private fun handleLiveStreamEnded() {
        // IPTV sometimes reports EndReached when the segment list stalls briefly.
        handleLiveStreamError()
    }

    private fun handleLiveStreamError() {
        if (liveRetryScheduled) return

        if (LivePlaybackRetryPolicy.canRetry(liveRetryCount, LIVE_MAX_RETRIES)) {
            liveRetryCount++
            liveRetryScheduled = true
            LivePlaybackRetryPolicy.onFailure(LIVE_MAX_RETRIES)
            setLoadingOverlayVisible(true)
            binding.errorOverlay.visibility = View.GONE

            val delay = LivePlaybackRetryPolicy.nextDelayMs(liveRetryCount, RETRY_BACKOFF_MS)
            
            android.util.Log.d("PlayerActivity", "Retry attempt $liveRetryCount/$LIVE_MAX_RETRIES after ${delay}ms")
            
            val retryToken = activePlaybackToken
            handler.postDelayed({
                liveRetryScheduled = false
                if (retryToken != activePlaybackToken || isFinishing || isDestroyed) {
                    return@postDelayed
                }
                // Check network before retrying
                if (isNetworkAvailable()) {
                    restartCurrentStream(startPositionMs = if (isLiveStream) 0 else resumePosition)
                } else {
                    setLoadingOverlayVisible(false)
                    showPlaybackError(getString(R.string.player_no_network_retry))
                    Toast.makeText(this, getString(R.string.player_no_network_retry), Toast.LENGTH_LONG).show()
                }
            }, delay)
        } else {
            liveRetryScheduled = false
            setLoadingOverlayVisible(false)
            val message = getString(R.string.player_stream_error_after_retries, LIVE_MAX_RETRIES)
            showPlaybackError(message)
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            liveRetryCount = 0 // Reset for manual retry
        }
    }
    
    /**
     * Check if network is available before retrying
     */
    private fun isNetworkAvailable(): Boolean {
        val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork
        val capabilities = connectivityManager.getNetworkCapabilities(network)
        return capabilities != null && (
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        )
    }

    private fun setLoadingOverlayVisible(visible: Boolean) {
        if (visible) {
            binding.tvLoadingMessage.text = if (hasStartedPlayback) {
                getString(R.string.player_buffering)
            } else if (title.isNotBlank()) {
                getString(R.string.player_opening_named_stream, title)
            } else {
                getString(R.string.player_opening_stream)
            }
        }
        val now = SystemClock.uptimeMillis()
        val changed = lastBufferingUiVisible == null || lastBufferingUiVisible != visible
        if (changed || now - lastBufferingUiUpdateAtMs >= BUFFERING_UI_THROTTLE_MS) {
            binding.loadingOverlay.visibility = if (visible) View.VISIBLE else View.GONE
            if (!playbackRequested || binding.pauseSummary.isVisible) updatePauseSummary()
            lastBufferingUiVisible = visible
            lastBufferingUiUpdateAtMs = now
        }
    }

    private fun currentPlaybackPositionMs(): Long = engineManager?.currentPositionMs ?: (mediaPlayer?.time ?: 0)

    private fun currentPlaybackDurationMs(): Long = engineManager?.durationMs ?: (mediaPlayer?.length ?: 0)

    private fun isPlaybackActive(): Boolean = engineManager?.isPlaying ?: (mediaPlayer?.isPlaying == true)

    private fun togglePlayPause() = requestPlayback(!playbackRequested)

    private fun requestPlayback(playing: Boolean) {
        val change = playbackRequested != playing || pausedForLifecycle
        playbackRequested = playing
        pausedForLifecycle = false
        if (!playing) {
            resumeVodOnForeground = false
            if (!controlsVisible && !isLiveStream && !isInPipMode && !isScreenLocked) showControls()
        }
        updatePauseSummary()
        if (BuildConfig.DEBUG) android.util.Log.d("ClassicPlayback", "request playing=$playing change=$change")
        if (change) {
            if (playing) engineManager?.resume() ?: mediaPlayer?.play()
            else engineManager?.pause() ?: mediaPlayer?.pause()
        }
        syncPlaybackServiceState()
        resetControlsTimeout()
    }

    private fun nextSeekAmount(forward: Boolean): Long {
        val now = SystemClock.uptimeMillis()
        seekStreak = if (forward == lastSeekForward && now - lastSeekAt < 700L) {
            (seekStreak + 1).coerceAtMost(3)
        } else {
            0
        }
        lastSeekAt = now
        lastSeekForward = forward
        val multiplier = 1L shl seekStreak  // 1, 2, 4, 8
        return SEEK_AMOUNT * multiplier
    }

    private fun seekBy(amount: Long) {
        val manager = engineManager
        val before = currentPlaybackPositionMs()
        val duration = currentPlaybackDurationMs()
        val target = if (duration > 0) (before + amount).coerceIn(0, duration) else (before + amount).coerceAtLeast(0)
        if (manager != null) {
            manager.seekBy(amount)
        } else {
            mediaPlayer?.time = target
        }
        if (!isLiveStream) {
            showSeekHud(amount, target, duration)
        }
        syncPlaybackServiceState(target, duration)
        resetControlsTimeout()
    }

    private fun showSeekHud(deltaMs: Long, targetPositionMs: Long, durationMs: Long) {
        val absSec = kotlin.math.abs(deltaMs) / 1000L
        val formattedDelta = if (absSec >= 60) formatTime(absSec * 1000L) else "${absSec}s"
        binding.ivSeekHudIcon.setImageResource(
            if (deltaMs >= 0) R.drawable.ic_forward_10 else R.drawable.ic_replay_10
        )
        binding.tvSeekHudDelta.text = getString(
            if (deltaMs >= 0) R.string.player_seek_delta_forward else R.string.player_seek_delta_backward,
            formattedDelta
        )
        binding.tvSeekHudTarget.text = if (durationMs > 0) {
            "${formatTime(targetPositionMs)} / ${formatTime(durationMs)}"
        } else {
            formatTime(targetPositionMs)
        }
        binding.seekHudPill.visibility = View.VISIBLE
        handler.removeCallbacks(hideSeekHudRunnable)
        handler.postDelayed(hideSeekHudRunnable, 900L)
    }

    private val hideSeekHudRunnable = Runnable {
        if (::binding.isInitialized) {
            binding.seekHudPill.visibility = View.GONE
        }
    }

    private fun seekToPosition(positionMs: Long) {
        val duration = currentPlaybackDurationMs()
        val target = if (duration > 0) positionMs.coerceIn(0, duration) else positionMs.coerceAtLeast(0)
        engineManager?.seekTo(target) ?: run { mediaPlayer?.time = target }
        syncPlaybackServiceState(target, duration)
        resetControlsTimeout()
    }

    private fun seekForward() {
        seekBy(nextSeekAmount(forward = true))
    }

    private fun seekBackward() {
        seekBy(-nextSeekAmount(forward = false))
    }

    private fun showAudioTrackSheet() {
        engineManager?.let { manager ->
            val tracks = manager.audioTracks
            if (tracks.isEmpty()) {
                Toast.makeText(this, getString(R.string.player_audio_track_format, getString(R.string.player_track_default)), Toast.LENGTH_SHORT).show()
                return
            }
            showOptionSheet(getString(R.string.player_audio_tracks), tracks.map { track ->
                OptionItem(
                    label = track.label,
                    selected = track.selected
                ) {
                    manager.setAudioTrack(track.index)
                    hideOptionSheet()
                    resetControlsTimeout()
                }
            })
            return
        }
        val tracks = mediaPlayer?.audioTracks.orEmpty()
        if (tracks.isEmpty()) {
            Toast.makeText(this, getString(R.string.player_audio_track_format, getString(R.string.player_track_default)), Toast.LENGTH_SHORT).show()
            return
        }
        showOptionSheet(getString(R.string.player_audio_tracks), tracks.mapIndexed { index, track ->
            OptionItem(
                label = track.name ?: getString(R.string.player_track_number, index + 1),
                selected = mediaPlayer?.audioTrack == track.id
            ) {
                mediaPlayer?.audioTrack = track.id
                hideOptionSheet()
                resetControlsTimeout()
            }
        })
    }

    private fun showSubtitleSheet() {
        engineManager?.let { manager ->
            val tracks = manager.subtitleTracks
            val subtitleItems = mutableListOf(
                OptionItem(
                    label = getString(R.string.player_subtitles_off),
                    selected = tracks.none { it.selected }
                ) {
                    manager.setSubtitleTrack(-1)
                    hideOptionSheet()
                    resetControlsTimeout()
                }
            )
            subtitleItems += tracks.map { track ->
                OptionItem(
                    label = track.label,
                    selected = track.selected
                ) {
                    manager.setSubtitleTrack(track.index)
                    hideOptionSheet()
                    resetControlsTimeout()
                }
            }
            showOptionSheet(getString(R.string.player_subtitles), subtitleItems)
            return
        }
        val tracks = mediaPlayer?.spuTracks.orEmpty()
        val subtitleItems = mutableListOf(
            OptionItem(
                label = getString(R.string.player_subtitles_off),
                selected = mediaPlayer?.spuTrack == -1
            ) {
                mediaPlayer?.spuTrack = -1
                hideOptionSheet()
                resetControlsTimeout()
            }
        )
        subtitleItems += tracks.mapIndexed { index, track ->
            OptionItem(
                label = track.name ?: getString(R.string.player_subtitle_number, index + 1),
                selected = mediaPlayer?.spuTrack == track.id
            ) {
                mediaPlayer?.spuTrack = track.id
                hideOptionSheet()
                resetControlsTimeout()
            }
        }
        showOptionSheet(getString(R.string.player_subtitles), subtitleItems)
    }

    private var aspectRatioIndex = 0
    private val vlcScaleTypes = arrayOf(
        MediaPlayer.ScaleType.SURFACE_BEST_FIT,
        MediaPlayer.ScaleType.SURFACE_FILL,
        MediaPlayer.ScaleType.SURFACE_FIT_SCREEN,
        MediaPlayer.ScaleType.SURFACE_4_3,
        MediaPlayer.ScaleType.SURFACE_ORIGINAL
    )
    private val scaleModes = arrayOf(
        PlayerEngine.ScaleMode.FIT,
        PlayerEngine.ScaleMode.FILL,
        PlayerEngine.ScaleMode.CENTER_CROP,
        PlayerEngine.ScaleMode.RATIO_4_3,
        PlayerEngine.ScaleMode.ORIGINAL
    )

    private fun showAspectRatioSheet() {
        val labels = listOf(
            getString(R.string.player_video_scale_fit),
            getString(R.string.player_video_scale_fill),
            getString(R.string.player_video_scale_crop),
            getString(R.string.player_video_scale_ratio_4_3),
            getString(R.string.player_video_scale_original)
        ).let { if (isCurrentlyUsingVlc()) it else it.take(3) }
        showOptionSheet(
            getString(R.string.player_picture_size),
            labels.mapIndexed { index, label ->
                OptionItem(label = label, selected = index == aspectRatioIndex) {
                    aspectRatioIndex = index
                    engineManager?.engine?.setScaleMode(scaleModes[index]) ?: run {
                        mediaPlayer?.videoScale = vlcScaleTypes[index]
                    }
                    hideOptionSheet()
                    resetControlsTimeout()
                }
            }
        )
    }

    private val playbackSpeeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    private val playbackSpeedLabels = arrayOf("0.5x", "0.75x", "1x", "1.25x", "1.5x", "1.75x", "2x")
    private var currentSpeedIndex = 2 // Default 1x

    private fun showSpeedSheet() {
        showOptionSheet(
            getString(R.string.player_speed),
            playbackSpeedLabels.mapIndexed { index, label ->
                OptionItem(label = label, selected = index == currentSpeedIndex) {
                    currentSpeedIndex = index
                    val speed = playbackSpeeds[index]
                    engineManager?.setSpeed(speed) ?: run { mediaPlayer?.rate = speed }
                    hideOptionSheet()
                    resetControlsTimeout()
                }
            }
        )
    }

    private fun updateVlcVideoDimensions() {
        val track = mediaPlayer?.currentVideoTrack ?: return
        if (track.width > 0 && track.height > 0 && (track.width != videoWidth || track.height != videoHeight)) {
            videoWidth = track.width
            videoHeight = track.height
            updateEngineBadgeText()
        }
    }

    private fun isCurrentlyUsingVlc(): Boolean {
        return engineManager?.isUsingVlc ?: !useExoPlayerPrimary
    }

    private fun updateEngineBadgeText() {
        if (!::binding.isInitialized) return
        val engineLabel = getString(
            if (isCurrentlyUsingVlc()) R.string.player_engine_vlc_short else R.string.player_engine_media3_short
        )
        val resLabel = resolutionLabel(videoWidth, videoHeight)
        binding.btnEngineBadge.text = listOfNotNull(engineLabel, resLabel).joinToString(" · ")
        binding.btnEngineBadge.contentDescription = getString(
            R.string.player_engine_badge_description, binding.btnEngineBadge.text
        )
    }

    private fun resolutionLabel(width: Int, height: Int): String? = when {
        width >= 7680 && height >= 4320 -> "8K"
        width >= 3840 && height >= 2160 -> "4K"
        height > 0 -> "${height}p"
        else -> null
    }

    private fun videoDimensionsLabel(width: Int, height: Int): String =
        "\u2066$width × $height\u2069"

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun showVideoQualitySheet() {
        val engine = engineManager?.engine as? ExoPlayerEngine
        val resolutions = engine?.availableVideoResolutions.orEmpty()
        val current = resolutionLabel(videoWidth, videoHeight)
        val summary = buildList {
            current?.let { add(getString(R.string.player_quality_now, videoDimensionsLabel(videoWidth, videoHeight))) }
            if (resolutions.size < 2) {
                add(getString(if (current == null) R.string.player_quality_unavailable else R.string.player_quality_source))
            }
        }.joinToString("\n")
        val options = if (engine != null && resolutions.size > 1) {
            buildList {
                add(OptionItem(getString(R.string.player_quality_auto), engine.videoQualityLimit == null) {
                    engine.applyVideoQualityLimit(null)
                    hideOptionSheet()
                })
                resolutions.forEach { resolution ->
                    val label = getString(
                        R.string.player_quality_up_to, videoDimensionsLabel(resolution.width, resolution.height)
                    )
                    add(OptionItem(label, engine.videoQualityLimit == resolution) {
                        engine.applyVideoQualityLimit(resolution)
                        hideOptionSheet()
                    })
                }
            }
        } else {
            listOf(OptionItem(getString(R.string.ok), false) { hideOptionSheet() })
        }
        showOptionSheet(getString(R.string.quality), options, summary = summary)
    }

    private fun showEngineSwitchSheet() {
        val usingVlc = isCurrentlyUsingVlc()
        showOptionSheet(
            getString(R.string.player_engine_switch),
            listOf(
                OptionItem(
                    label = getString(R.string.player_engine_media3),
                    selected = !usingVlc
                ) {
                    hideOptionSheet()
                    if (usingVlc) switchPlaybackEngine(useExo = true)
                },
                OptionItem(
                    label = getString(R.string.player_engine_vlc),
                    selected = usingVlc
                ) {
                    hideOptionSheet()
                    if (!usingVlc) switchPlaybackEngine(useExo = false)
                }
            )
        )
    }

    private fun switchPlaybackEngine(useExo: Boolean) {
        val preservedPosition = if (isLiveStream) 0L else currentPlaybackPositionMs().coerceAtLeast(0L)
        resumePosition = preservedPosition
        useExoPlayerPrimary = useExo
        if (useExo && aspectRatioIndex >= 3) aspectRatioIndex = 0
        videoWidth = 0
        videoHeight = 0
        hasStartedPlayback = false
        liveRetryCount = 0
        liveRetryScheduled = false
        setLoadingOverlayVisible(true)

        activityScope.launch {
            playerPreferences.setPlayerType(
                if (useExo) com.mo.moplayer.util.PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER
                else com.mo.moplayer.util.PlayerPreferences.PLAYER_INTERNAL_VLC
            )
        }

        val manager = engineManager
        if (manager == null) {
            stopLegacyVlcPlayerAsync(releaseLibVlc = true)
            initPlaybackEngine()
        } else {
            manager.setPrimaryEngine(useExo)
            restartCurrentStream(startPositionMs = preservedPosition)
        }
        updateEngineBadgeText()
        Toast.makeText(
            this,
            getString(
                R.string.player_switched_engine,
                getString(if (useExo) R.string.player_engine_media3_short else R.string.player_engine_vlc_short)
            ),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun showSleepTimerSheet() {
        val durations = listOf(0, 15, 30, 45, 60, 90)
        showOptionSheet(
            getString(R.string.player_sleep_timer),
            durations.map { minutes ->
                val label = if (minutes == 0) {
                    getString(R.string.player_sleep_off)
                } else {
                    getString(R.string.player_sleep_minutes, minutes)
                }
                OptionItem(label = label, selected = sleepTimerMinutes == minutes) {
                    setSleepTimer(minutes)
                    hideOptionSheet()
                }
            }
        )
    }

    private fun setSleepTimer(minutes: Int) {
        sleepTimerMinutes = minutes
        handler.removeCallbacks(sleepTimerTickRunnable)
        if (minutes <= 0) {
            sleepTimerEndAtMs = 0L
            binding.tvSleepTimerBadge.isVisible = false
            Toast.makeText(this, getString(R.string.player_sleep_cancelled_toast), Toast.LENGTH_SHORT).show()
            return
        }
        sleepTimerEndAtMs = SystemClock.elapsedRealtime() + minutes * 60_000L
        updateSleepTimerBadge()
        handler.postDelayed(sleepTimerTickRunnable, 15_000L)
        Toast.makeText(this, getString(R.string.player_sleep_set_toast, minutes), Toast.LENGTH_SHORT).show()
    }

    private fun updateSleepTimerBadge() {
        if (sleepTimerEndAtMs <= 0L) {
            binding.tvSleepTimerBadge.isVisible = false
            return
        }
        val remainingMs = sleepTimerEndAtMs - SystemClock.elapsedRealtime()
        if (remainingMs <= 0L) {
            binding.tvSleepTimerBadge.isVisible = false
            saveCurrentProgress()
            if (engineManager != null) {
                engineManager?.stop()
            } else {
                stopLegacyVlcPlayerAsync(releaseLibVlc = false)
            }
            finish()
            return
        }
        val remainingMin = ((remainingMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
        binding.tvSleepTimerBadge.text = getString(R.string.player_sleep_remaining, remainingMin)
        binding.tvSleepTimerBadge.isVisible = true
    }

    private val sleepTimerTickRunnable = object : Runnable {
        override fun run() {
            if (isDestroying || isFinishing || isDestroyed || sleepTimerEndAtMs <= 0L) return
            updateSleepTimerBadge()
            if (sleepTimerEndAtMs > 0L && !isFinishing) {
                handler.postDelayed(this, 15_000L)
            }
        }
    }

    private fun setScreenLocked(locked: Boolean) {
        isScreenLocked = locked
        handler.removeCallbacks(hideUnlockButtonRunnable)
        if (locked) {
            hideControls()
            flashUnlockButton()
            Toast.makeText(this, getString(R.string.player_screen_locked), Toast.LENGTH_SHORT).show()
        } else {
            binding.btnUnlockScreen.visibility = View.GONE
            showControls()
        }
    }

    private fun flashUnlockButton() {
        binding.btnUnlockScreen.visibility = View.VISIBLE
        binding.btnUnlockScreen.requestFocus()
        handler.removeCallbacks(hideUnlockButtonRunnable)
        handler.postDelayed(hideUnlockButtonRunnable, 3000L)
    }

    private val hideUnlockButtonRunnable = Runnable {
        if (::binding.isInitialized && isScreenLocked) {
            binding.btnUnlockScreen.visibility = View.GONE
        }
    }

    private fun loadNextEpisodeIfSeries() {
        val sId = seriesId?.takeIf { it.isNotBlank() } ?: return
        nextEpisodeEntity = null
        nextEpisodeShown = false
        nextEpisodeDismissed = false
        activityScope.launch {
            val episodes = runCatching { repository.getEpisodes(sId).first() }.getOrNull().orEmpty()
            if (episodes.isEmpty()) return@launch
            val sorted = episodes.sortedWith(compareBy({ it.seasonNumber }, { it.episodeNumber }, { it.episodeId }))
            val currentIdx = sorted.indexOfFirst { it.episodeId == contentId }.takeIf { it >= 0 }
                ?: sorted.indexOfFirst {
                    seasonNumber != null && episodeNumber != null &&
                        it.seasonNumber == seasonNumber && it.episodeNumber == episodeNumber
                }
            if (currentIdx >= 0 && currentIdx + 1 < sorted.size) {
                nextEpisodeEntity = sorted[currentIdx + 1]
            }
        }
    }

    private fun showNextEpisodeCard(countdownSeconds: Int) {
        val next = nextEpisodeEntity ?: return
        if (nextEpisodeDismissed || nextEpisodeShown) return
        nextEpisodeShown = true
        nextEpisodeCountdownRemaining = countdownSeconds.coerceAtLeast(3)

        val epLabel = getString(R.string.series_season_episode_short_format, next.seasonNumber, next.episodeNumber)
        val epTitle = next.title?.takeIf { it.isNotBlank() }?.let { "$epLabel • $it" } ?: epLabel
        binding.tvNextEpisodeTitle.text = epTitle
        binding.tvNextEpisodeCountdown.text = getString(R.string.player_starting_in, nextEpisodeCountdownRemaining)

        val thumbUrl = next.cover?.takeIf { it.isNotBlank() } ?: posterUrl
        if (!thumbUrl.isNullOrBlank()) {
            Glide.with(this)
                .load(thumbUrl)
                .placeholder(R.drawable.ic_movie_placeholder_icon)
                .error(R.drawable.ic_movie_placeholder_icon)
                .into(binding.ivNextEpisodeThumb)
        } else {
            binding.ivNextEpisodeThumb.setImageResource(R.drawable.ic_movie_placeholder_icon)
        }

        binding.nextEpisodeCard.visibility = View.VISIBLE
        binding.btnPlayNextEpisode.requestFocus()
        handler.removeCallbacks(nextEpisodeCountdownRunnable)
        handler.postDelayed(nextEpisodeCountdownRunnable, 1000L)
    }

    private fun dismissNextEpisodeCard() {
        nextEpisodeDismissed = true
        handler.removeCallbacks(nextEpisodeCountdownRunnable)
        binding.nextEpisodeCard.visibility = View.GONE
    }

    private val nextEpisodeCountdownRunnable = object : Runnable {
        override fun run() {
            if (!binding.nextEpisodeCard.isVisible || isDestroying || isFinishing) return
            nextEpisodeCountdownRemaining--
            if (nextEpisodeCountdownRemaining <= 0) {
                playNextEpisode()
            } else {
                binding.tvNextEpisodeCountdown.text = getString(R.string.player_starting_in, nextEpisodeCountdownRemaining)
                handler.postDelayed(this, 1000L)
            }
        }
    }

    private fun markCurrentVodCompleted() {
        if (contentId.isBlank() || isLiveStream) return
        val duration = currentPlaybackDurationMs().coerceAtLeast(1L)
        activityScope.launch {
            runCatching {
                watchHistoryRepository.updateWatchProgress(
                    contentId = contentId,
                    type = contentType,
                    name = title,
                    posterUrl = posterUrl,
                    positionMs = duration,
                    durationMs = duration,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    seriesId = seriesId,
                    seriesName = seriesName
                )
            }
        }
    }

    private fun handleVodEnded() {
        markCurrentVodCompleted()
        val next = nextEpisodeEntity
        if (next != null && !nextEpisodeDismissed) {
            if (!binding.nextEpisodeCard.isVisible) {
                showNextEpisodeCard(countdownSeconds = 6)
            }
        } else {
            finish()
        }
    }

    private fun playNextEpisode() {
        val next = nextEpisodeEntity ?: return
        handler.removeCallbacks(nextEpisodeCountdownRunnable)
        markCurrentVodCompleted()

        binding.nextEpisodeCard.visibility = View.GONE
        nextEpisodeEntity = null
        nextEpisodeShown = false
        nextEpisodeDismissed = false

        val epTitle = next.title?.takeIf { it.isNotBlank() }
            ?: getString(R.string.series_season_episode_short_format, next.seasonNumber, next.episodeNumber)
        val fullTitle = seriesName?.takeIf { it.isNotBlank() }?.let { "$it - $epTitle" } ?: epTitle

        contentId = next.episodeId
        streamUrl = next.streamUrl
        title = fullTitle
        posterUrl = next.cover?.takeIf { it.isNotBlank() } ?: posterUrl
        seasonNumber = next.seasonNumber
        episodeNumber = next.episodeNumber
        resumePosition = 0L
        videoWidth = 0
        videoHeight = 0

        binding.tvTitle.text = fullTitle
        binding.tvSubtitle.text = contentTypeLabel()
        updateEngineBadgeText()
        restartCurrentStream(startPositionMs = 0L)
        syncPlaybackServiceState(0L, 0L)
        loadNextEpisodeIfSeries()
    }

    private fun showExternalPlayerDialog() {
        binding.externalPlayerDialog.visibility = View.VISIBLE
        setPlayerChromeFocusBlocked(true)
        binding.btnMxPlayer.requestFocus()
    }

    private fun hideExternalPlayerDialog() {
        binding.externalPlayerDialog.visibility = View.GONE
        setPlayerChromeFocusBlocked(false)
        binding.btnPlayerOptions.takeIf { it.isShown }?.requestFocus()
    }

    private fun showPlaybackSettings(focusedIndex: Int? = null) {
        val items = listOf(
            R.string.quality to ::showVideoQualitySheet,
            R.string.player_picture_size to ::showAspectRatioSheet,
            R.string.player_speed to ::showSpeedSheet,
            R.string.player_engine_switch to ::showEngineSwitchSheet
        ).mapIndexed { index, (label, open) ->
            OptionItem(getString(label), false) {
                settingsParentIndex = index
                open()
            }
        } + listOf(
            OptionItem(getString(R.string.stream_diagnostics), false) { showStreamDiagnostics() },
            OptionItem(getString(R.string.player_external), false) {
                hideOptionSheet()
                showExternalPlayerDialog()
            }
        )
        showOptionSheet(getString(R.string.player_playback_settings), items, focusedIndex = focusedIndex)
    }

    private fun setPlayerChromeFocusBlocked(blocked: Boolean) {
        val mode = if (blocked) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
        binding.topControlsBar.descendantFocusability = mode
        binding.bottomControlsBar.descendantFocusability = mode
    }

    private fun showOptionSheet(title: String, items: List<OptionItem>, summary: String = "", focusedIndex: Int? = null) {
        if (!optionSheetVisible) optionSheetAnchorId = currentFocus?.id ?: View.NO_ID
        optionSheetVisible = true
        updatePauseSummary()
        handler.removeCallbacks(hideControlsRunnable)
        binding.tvOptionSheetTitle.text = title
        binding.tvOptionSheetSummary.text = summary
        binding.tvOptionSheetSummary.isVisible = summary.isNotEmpty()
        binding.optionSheetContent.removeAllViews()
        val accent = themeManager.currentAccentColor.value
        val appearance = themeManager.appearance.value
        val dp = resources.displayMetrics.density
        var initialFocusView: View? = null
        items.forEachIndexed { index, item ->
            val button = Button(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).also { lp ->
                    lp.topMargin = if (index == 0) 0 else (6 * dp).toInt()
                }
                // Living rows: selection is an accent wash, focus adds the ring, so both stay readable.
                com.mo.moplayer.ui.common.design.ClassicControlStyle(appearance, accent).applyTo(this)
                isSelected = item.selected
                stateListAnimator = null
                text = if (item.selected) "✓  ${item.label}" else item.label
                minHeight = (48 * dp).toInt()
                gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                setPadding((16 * dp).toInt(), (11 * dp).toInt(), (16 * dp).toInt(), (11 * dp).toInt())
                isAllCaps = false
                setOnClickListener { item.onClick.invoke() }
            }
            binding.optionSheetContent.addView(button)
            if (index == focusedIndex || (focusedIndex == null && item.selected && initialFocusView == null)) {
                initialFocusView = button
            }
        }
        binding.optionSheet.visibility = View.VISIBLE
        setPlayerChromeFocusBlocked(true)
        (initialFocusView ?: binding.optionSheetContent.getChildAt(0))?.requestFocus()
    }

    private fun hideOptionSheet() {
        settingsParentIndex?.let { index ->
            settingsParentIndex = null
            showPlaybackSettings(focusedIndex = index)
            return
        }
        optionSheetVisible = false
        binding.optionSheet.visibility = View.GONE
        setPlayerChromeFocusBlocked(false)
        if (optionSheetAnchorId != View.NO_ID) lastFocusedViewId = optionSheetAnchorId
        optionSheetAnchorId = View.NO_ID
        showControls()
    }

    private fun openInExternalPlayer(player: String) {
        hideExternalPlayerDialog()
        engineManager?.pause() ?: mediaPlayer?.pause()

        val intent = Intent(Intent.ACTION_VIEW)
        intent.setDataAndType(Uri.parse(streamUrl), "video/*")
        intent.putExtra("title", title)

        when (player) {
            "mx" -> {
                try {
                    intent.component = ComponentName(
                        "com.mxtech.videoplayer.ad",
                        "com.mxtech.videoplayer.ActivityScreen"
                    )
                    startActivity(intent)
                } catch (e: ActivityNotFoundException) {
                    try {
                        intent.component = ComponentName(
                            "com.mxtech.videoplayer.pro",
                            "com.mxtech.videoplayer.ActivityScreen"
                        )
                        startActivity(intent)
                    } catch (e2: ActivityNotFoundException) {
                        engineManager?.resume() ?: mediaPlayer?.play()
                        showInstallPlayerDialog("MX Player", "com.mxtech.videoplayer.ad")
                    }
                }
            }
            "vlc" -> {
                try {
                    intent.component = ComponentName(
                        "org.videolan.vlc",
                        "org.videolan.vlc.gui.video.VideoPlayerActivity"
                    )
                    startActivity(intent)
                } catch (e: ActivityNotFoundException) {
                    engineManager?.resume() ?: mediaPlayer?.play()
                    showInstallPlayerDialog("VLC", "org.videolan.vlc")
                }
            }
            "other" -> {
                try {
                    val chooser = Intent.createChooser(intent, getString(R.string.player_open_with))
                    startActivity(chooser)
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(this, getString(R.string.player_no_video_player_found), Toast.LENGTH_SHORT).show()
                    engineManager?.resume() ?: mediaPlayer?.play()
                }
            }
        }
    }

    /**
     * Show a dialog offering to install the missing external player from the Play Store.
     */
    private fun showInstallPlayerDialog(playerName: String, packageName: String) {
        android.app.AlertDialog.Builder(this, R.style.AlertDialogTheme)
            .setTitle(getString(R.string.player_install_external, playerName))
            .setMessage(getString(R.string.player_install_prompt, playerName))
            .setPositiveButton(getString(R.string.ok)) { _, _ -> openPlayStore(packageName) }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    /**
     * Open the Play Store listing for the given package.
     * Falls back to browser if Play Store app is not available.
     */
    private fun openPlayStore(packageName: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")))
        } catch (e: ActivityNotFoundException) {
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$packageName")
                )
            )
        }
    }

    private data class OptionItem(
        val label: String,
        val selected: Boolean,
        val onClick: () -> Unit
    )

    private fun updatePlaybackChrome() {
        binding.liveBadge.isVisible = isLiveStream
        binding.tvSubtitle.isVisible = !isLiveStream
        binding.tvPlaybackMeta.isVisible = false
        binding.btnGuide.isVisible = isLiveStream
        binding.btnPreviousChannel.isVisible = isLiveStream
        binding.btnNextChannel.isVisible = isLiveStream
        binding.btnRewind.isVisible = !isLiveStream
        binding.btnForward.isVisible = !isLiveStream
        binding.seekBar.isVisible = !isLiveStream
        binding.tvPosition.isVisible = !isLiveStream
        binding.tvDuration.isVisible = !isLiveStream
        val transportEntry = if (isLiveStream) R.id.btnPlayPause else R.id.seekBar
        val header = listOf(binding.btnBack, binding.btnEngineBadge, binding.btnSleepTimer, binding.btnLockScreen)
        val physicalHeader = if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) header.reversed() else header
        physicalHeader.forEachIndexed { index, view ->
            view.nextFocusLeftId = physicalHeader.getOrNull(index - 1)?.id ?: view.id
            view.nextFocusRightId = physicalHeader.getOrNull(index + 1)?.id ?: view.id
            view.nextFocusDownId = transportEntry
        }
        val dock = listOf(
            binding.btnAudio, binding.btnSubtitles,
            if (isLiveStream) binding.btnPreviousChannel else binding.btnRewind,
            binding.btnPlayPause,
            if (isLiveStream) binding.btnNextChannel else binding.btnForward,
        ) + listOfNotNull(binding.btnGuide.takeIf { isLiveStream }, binding.btnPlayerOptions)
        dock.forEachIndexed { index, view ->
            view.nextFocusLeftId = dock.getOrNull(index - 1)?.id ?: view.id
            view.nextFocusRightId = dock.getOrNull(index + 1)?.id ?: view.id
            view.nextFocusUpId = if (isLiveStream) R.id.btnEngineBadge else R.id.seekBar
        }
        binding.seekBar.nextFocusUpId = R.id.btnEngineBadge
        updateEngineBadgeText()
    }

    private fun loadLiveSupportData() {
        liveSupportJob?.cancel()
        val requestedContentId = contentId
        bindLiveProgram(null, null)
        liveSupportJob = activityScope.launch {
            val activeServer = repository.getActiveServerSync() ?: return@launch
            val loadedChannels = repository.getLiveChannelWindow(activeServer.id, requestedContentId).ifEmpty {
                repository.getAllChannelsLimited(activeServer.id, 41).first()
            }
            if (contentId != requestedContentId || isDestroying) return@launch
            val loadedIndex = loadedChannels.indexOfFirst { it.channelId == requestedContentId }
            channelList = loadedChannels
            currentChannelIndex = loadedIndex
            if (channelDrawerVisible) populateChannelDrawer()

            val streamId = loadedChannels.getOrNull(loadedIndex)?.streamId
            val currentProgram = streamId?.let { repository.getCurrentProgram(it, activeServer.id) }
            val nextProgram = streamId?.let { repository.getNextProgram(it, activeServer.id) }
            if (contentId != requestedContentId || isDestroying) return@launch
            bindLiveProgram(currentProgram, nextProgram)
        }
    }

    private fun bindLiveProgram(current: EpgEntity?, next: EpgEntity?) {
        airingProgram = current
        upcomingProgram = next
        val nowTitle = current?.title?.takeIf(String::isNotBlank)
        val nextTitle = next?.title?.takeIf(String::isNotBlank)
        binding.tvCurrentProgram.text = getString(R.string.player_epg_now_format, nowTitle ?: title)
        binding.tvNextProgram.text =
            getString(R.string.player_epg_next_format, nextTitle ?: getString(R.string.player_epg_no_upcoming))
        binding.tvPlaybackMeta.text = if (nowTitle == null) "" else binding.tvCurrentProgram.text
        binding.tvPlaybackMeta.isVisible = nowTitle != null
        binding.liveProgramProgress.isVisible = nowTitle != null && current?.isCurrentlyAiring() == true
        binding.liveProgramProgress.progress = current?.getProgressPercentage() ?: 0
        binding.tvUpcomingProgram.text = if (nextTitle == null) "" else binding.tvNextProgram.text
        binding.tvUpcomingProgram.isVisible = nextTitle != null
    }

    private fun updateLiveProgramProgress() {
        val now = System.currentTimeMillis()
        val current = airingProgram
        if ((current != null && now >= current.endTime) || upcomingProgram?.let { now >= it.startTime } == true) {
            loadLiveSupportData()
        } else if (controlsVisible && binding.liveProgramProgress.isVisible) {
            binding.liveProgramProgress.progress = current?.getProgressPercentage() ?: 0
        }
    }

    private fun populateChannelDrawer() {
        val rows = binding.channelListContainer
        val focusedChannelId = currentFocus?.takeIf { it.parent === rows }?.tag
        rows.removeAllViews()
        if (channelList.isEmpty()) {
            rows.addView(createChannelRow(title = getString(R.string.player_no_channels_available), selected = false, onClick = {}))
            rows.getChildAt(0).requestFocus()
            return
        }

        val anchor = currentChannelIndex.takeIf { it >= 0 } ?: 0
        val start = (anchor - 5).coerceAtLeast(0)
        val end = (start + 14).coerceAtMost(channelList.size)
        var selectedRow: View? = null
        channelList.subList(start, end).forEach { channel ->
            val selected = channel.channelId == contentId
            val row =
                createChannelRow(
                    title = channel.name,
                    selected = selected,
                    onClick = {
                        switchToChannel(channel)
                        hideChannelDrawer()
                    }
                )
            row.tag = channel.channelId
            if (selected) selectedRow = row
            rows.addView(row)
        }
        val restoredRow = focusedChannelId?.let { rows.findViewWithTag<View>(it) }
        (restoredRow ?: selectedRow ?: rows.getChildAt(0))?.requestFocus()
    }

    private fun createChannelRow(title: String, selected: Boolean, onClick: () -> Unit): View {
        val dp = resources.displayMetrics.density
        return Button(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).also { it.bottomMargin = (6 * dp).toInt() }
            background = FocusStyleHelper.createLivingControl(this@PlayerActivity, themeManager.currentAccentColor.value, themeManager.appearance.value)
            backgroundTintList = null
            isSelected = selected
            stateListAnimator = null
            text = if (selected) "▶  $title" else title
            gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            isAllCaps = false
            setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
            setTextColor(getColor(R.color.cinematic_text_primary))
            setOnClickListener { onClick() }
        }
    }

    private fun toggleChannelDrawer() {
        if (channelDrawerVisible) hideChannelDrawer() else showChannelDrawer()
    }

    private fun showChannelDrawer() {
        if (!isLiveStream) return
        channelDrawerVisible = true
        binding.channelDrawer.visibility = View.VISIBLE
        populateChannelDrawer()
    }

    private fun hideChannelDrawer() {
        channelDrawerVisible = false
        binding.channelDrawer.visibility = View.GONE
        showControls()
    }

    private fun playAdjacentChannel(direction: Int) {
        if (channelList.isEmpty()) return
        val baseIndex = currentChannelIndex.takeIf { it >= 0 } ?: channelList.indexOfFirst { it.channelId == contentId }
        if (baseIndex < 0) return
        val nextIndex = (baseIndex + direction).coerceIn(0, channelList.lastIndex)
        if (nextIndex != baseIndex) {
            switchToChannel(channelList[nextIndex])
        }
    }

    private fun switchToChannel(channel: ChannelEntity) {
        LivePlaybackRetryPolicy.reset()
        liveRetryCount = 0
        liveRetryScheduled = false
        contentId = channel.channelId
        setResult(RESULT_OK, Intent().putExtra(EXTRA_CONTENT_ID, contentId))
        streamUrl = channel.streamUrl
        title = channel.name
        videoWidth = 0
        videoHeight = 0
        binding.tvTitle.text = title
        binding.tvSubtitle.text = getString(R.string.nav_live)
        updateEngineBadgeText()
        currentChannelIndex = channelList.indexOfFirst { it.channelId == channel.channelId }
        restartCurrentStream(startPositionMs = 0)
        loadLiveSupportData()
    }

    private fun restartCurrentStream(startPositionMs: Long = resumePosition) {
        binding.errorOverlay.visibility = View.GONE
        setLoadingOverlayVisible(true)
        val manager = engineManager
        if (manager != null) {
            val requestToken = ++activePlaybackToken
            manager.play(streamUrl, title, startPositionMs)
            schedulePlaybackOpenTimeout(requestToken)
        } else {
            playStream()
        }
    }

    private fun showControls() {
        if (isScreenLocked) {
            flashUnlockButton()
            return
        }
        controlsVisible = true
        updatePauseSummary()
        if (isLiveStream) updateLiveProgramProgress()
        binding.topScrim.visibility = View.VISIBLE
        binding.bottomScrim.visibility = View.VISIBLE
        binding.topControlsBar.visibility = View.VISIBLE
        // The error card owns the screen; transport controls would sit under it.
        val dockAllowed = !binding.errorOverlay.isVisible
        binding.bottomScrim.visibility = if (dockAllowed) View.VISIBLE else View.GONE
        binding.bottomControlsBar.visibility = if (dockAllowed) View.VISIBLE else View.GONE
        
        // Restore last focused view or default to play/pause
        if (lastFocusedViewId != View.NO_ID) {
            val lastView = findViewById<View>(lastFocusedViewId)
            if (lastView != null && lastView.isShown) {
                lastView.requestFocus()
            } else {
                binding.btnPlayPause.requestFocus()
            }
        } else {
            binding.btnPlayPause.requestFocus()
        }
        
        resetControlsTimeout()
    }

    private fun hideControls() {
        if (optionSheetVisible || channelDrawerVisible || binding.externalPlayerDialog.isVisible) return
        // Save currently focused view
        val currentFocus = currentFocus
        if (currentFocus != null && currentFocus.id != View.NO_ID) {
            lastFocusedViewId = currentFocus.id
        }
        
        controlsVisible = false
        binding.topScrim.visibility = View.GONE
        binding.bottomScrim.visibility = View.GONE
        binding.topControlsBar.visibility = View.GONE
        binding.bottomControlsBar.visibility = View.GONE
    }

    private fun toggleControls() {
        if (controlsVisible) {
            hideControls()
        } else {
            showControls()
        }
    }

    private fun resetControlsTimeout() {
        handler.removeCallbacks(hideControlsRunnable)
        handler.postDelayed(hideControlsRunnable, controlsTimeoutMs)
    }

    private val hideControlsRunnable = Runnable {
        if (isPlaybackActive()) {
            hideControls()
        }
    }

    private var pausePlotId: String? = null
    private var pausePlot: String? = null

    /** This is an explicit pause, never an engine buffering or lifecycle event. */
    private fun updatePauseSummary() {
        val show = !playbackRequested && hasStartedPlayback && controlsVisible && !pausedForLifecycle &&
            !isLiveStream && !isInPipMode && !isScreenLocked && !optionSheetVisible &&
            !binding.errorOverlay.isVisible && !binding.loadingOverlay.isVisible &&
            !binding.externalPlayerDialog.isVisible && !binding.nextEpisodeCard.isVisible
        binding.pauseSummary.isVisible = show
        binding.tvSubtitle.isVisible = !isLiveStream && !show
        if (!show) return
        val id = contentId
        if (pausePlotId != id) {
            pausePlotId = id
            pausePlot = null
            val episode = seriesId != null
            if (id.isNotBlank() && id != streamUrl) activityScope.launch {
                val plot = runCatching {
                    if (episode) repository.getEpisodeById(id)?.plot else repository.getMovieById(id)?.plot
                }.getOrNull()
                if (contentId != id || isFinishing || isDestroying || pausePlotId != id) return@launch
                pausePlot = plot?.trim()?.take(320)?.takeIf { it.isNotBlank() && !it.contains("://") }
                updatePauseSummary()
            }
        }
        val remaining = currentPlaybackDurationMs() - currentPlaybackPositionMs()
        val speed = playbackSpeeds.getOrElse(currentSpeedIndex) { 1f }.coerceAtLeast(0.25f)
        val label = if (remaining > 0) getString(R.string.player_paused_remaining, formatTime((remaining / speed).toLong()))
            else getString(R.string.transport_pause)
        binding.pauseSummary.text = listOfNotNull(label, pausePlot).joinToString("\n")
    }

    private fun renderPlayPause(playing: Boolean) {
        updatePauseSummary()
        binding.btnPlayPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        val action = getString(if (playing) R.string.transport_pause else R.string.transport_play)
        binding.btnPlayPause.contentDescription = action
        if (binding.btnPlayPause.hasFocus()) binding.tvTransportAction.text = action
    }

    private fun updateProgress() {
        val currentTime = currentPlaybackPositionMs()
        val duration = currentPlaybackDurationMs()

        binding.tvPosition.text = formatTime(currentTime)

        if (duration > 0) {
            val progress = ((currentTime.toFloat() / duration) * 100).toInt()
            binding.seekBar.progress = progress
            binding.seekBar.secondaryProgress = binding.exoPlayerView.player?.bufferedPercentage
                ?.takeUnless { isCurrentlyUsingVlc() }?.coerceIn(0, 100) ?: 0
        }
        updateEndsAt(currentTime, duration)
        if (!playbackRequested) updatePauseSummary()
    }

    /** "Ends at 23:41" for movies and episodes, adjusted for the current playback speed. */
    private fun updateEndsAt(position: Long, duration: Long) {
        val remaining = duration - position
        if (isLiveStream || duration <= 0 || remaining <= 0) {
            binding.tvEndsAt.visibility = View.GONE
            return
        }
        val speed = playbackSpeeds.getOrElse(currentSpeedIndex) { 1f }.coerceAtLeast(0.25f)
        val end = java.util.Date(System.currentTimeMillis() + (remaining / speed).toLong())
        binding.tvEndsAt.text = getString(R.string.player_ends_at, android.text.format.DateFormat.getTimeFormat(this).format(end))
        binding.tvEndsAt.visibility = View.VISIBLE
    }

    private fun updateDuration() {
        val duration = currentPlaybackDurationMs()
        binding.tvDuration.text = formatTime(duration)
    }

    private fun startProgressUpdate() {
        handler.removeCallbacks(progressRunnable)
        handler.post(progressRunnable)
    }

    private fun stopProgressUpdate() {
        handler.removeCallbacks(progressRunnable)
    }

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (isLiveStream) {
                updateLiveProgramProgress()
            } else if (!seeking) {
                updateProgress()
                updateDuration()
            }
            if (!isLiveStream && nextEpisodeEntity != null && !nextEpisodeDismissed && !nextEpisodeShown) {
                val pos = currentPlaybackPositionMs()
                val dur = currentPlaybackDurationMs()
                if (dur > 30_000L && (dur - pos) in 1..15_000L) {
                    val sec = ((dur - pos) / 1000L).toInt().coerceIn(5, 15)
                    showNextEpisodeCard(sec)
                }
            }
            handler.postDelayed(this, 1000)
        }
    }

    private fun startClockUpdate() {
        handler.removeCallbacks(clockRunnable)
        handler.post(clockRunnable)
    }

    private fun stopClockUpdate() {
        handler.removeCallbacks(clockRunnable)
    }

    private val clockRunnable = object : Runnable {
        override fun run() {
            val time = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date())
            binding.tvCurrentTime.text = time
            // Reduced from 60000ms to 30000ms (still reasonable for clock)
            handler.postDelayed(this, 30000)
        }
    }

    private fun formatTime(timeMs: Long): String {
        val totalSeconds = timeMs / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60

        return if (hours > 0) {
            String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
        }
    }
    
    /**
     * Get adaptive buffer size based on network connection type.
     * WiFi/Ethernet: use configured buffer
     * Mobile: use 1.5x buffer for stability
     * Unknown/Slow: use 2x buffer for maximum stability
     */
    private fun getAdaptiveBufferMs(): Int {
        val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork
        val capabilities = connectivityManager.getNetworkCapabilities(network)
        
        return when {
            capabilities == null -> vlcBufferMs * 2 // No connection info, use maximum buffer
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> vlcBufferMs // Best connection
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> vlcBufferMs // Good connection
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                // Check for metered connection (mobile data)
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
                    (vlcBufferMs * 1.25).toInt() // Unlimited mobile, slight increase
                } else {
                    (vlcBufferMs * 1.5).toInt() // Metered mobile, increase buffer
                }
            }
            else -> vlcBufferMs * 2 // Unknown connection, use maximum buffer
        }
    }

    private fun isExoFriendlyStream(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        return lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.contains(".m3u8") || lower.contains("output=m3u8") ||
            lower.contains(".mpd") || lower.endsWith(".ts") || lower.contains("output=ts")
    }

    private fun adaptiveDecoderThreads(cpuCores: Int): Int {
        return when (performanceTier) {
            DevicePerformance.Tier.LOW -> cpuCores.coerceIn(2, 4)
            DevicePerformance.Tier.MEDIUM -> (cpuCores + 2).coerceIn(4, 8)
            DevicePerformance.Tier.HIGH -> (cpuCores * 2).coerceIn(8, 16)
        }
    }

    private fun stableVlcCachingMs(baseMs: Int): Int {
        return if (isLiveStream) {
            when {
                api24SafePlayerMode -> baseMs.coerceIn(5_500, 10_000)
                performanceTier == DevicePerformance.Tier.LOW -> baseMs.coerceIn(4_500, 9_000)
                performanceTier == DevicePerformance.Tier.MEDIUM -> baseMs.coerceIn(3_500, 8_000)
                else -> baseMs.coerceIn(2_500, 7_000)
            }
        } else {
            when (performanceTier) {
                DevicePerformance.Tier.LOW -> baseMs.coerceIn(5_000, 18_000)
                DevicePerformance.Tier.MEDIUM -> baseMs.coerceIn(3_500, 16_000)
                DevicePerformance.Tier.HIGH -> baseMs.coerceIn(2_000, 20_000)
            }
        }
    }
    
    /**
     * Check if connected to WiFi
     */
    private fun isWifiConnected(): Boolean {
        val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork
        val capabilities = connectivityManager.getNetworkCapabilities(network)
        return capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
               capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
    }
    
    // ==================== PIP (Picture-in-Picture) Support ====================
    
    /**
     * Enter Picture-in-Picture mode for background viewing
     */
    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val aspectRatio = Rational(16, 9) // Standard video aspect ratio
                val pipParams = PictureInPictureParams.Builder()
                    .setAspectRatio(aspectRatio)
                    .build()
                enterPictureInPictureMode(pipParams)
            } catch (e: Exception) {
                android.util.Log.e("PlayerActivity", "Failed to enter PIP mode: ${e.message}")
            }
        }
    }
    
    /**
     * Update PIP params when aspect ratio changes
     */
    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPipMode) {
            try {
                val videoTrack = mediaPlayer?.currentVideoTrack
                val aspectRatio = if (videoTrack != null && videoTrack.width > 0 && videoTrack.height > 0) {
                    Rational(videoTrack.width, videoTrack.height)
                } else {
                    Rational(16, 9)
                }
                val pipParams = PictureInPictureParams.Builder()
                    .setAspectRatio(aspectRatio)
                    .build()
                setPictureInPictureParams(pipParams)
            } catch (e: Exception) {
                // Ignore errors
            }
        }
    }
    
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipMode = isInPictureInPictureMode
        updatePauseSummary()
        
        if (isInPictureInPictureMode) {
            // Hide controls in PIP mode
            hideControls()
            binding.topControlsBar.visibility = View.GONE
            binding.bottomControlsBar.visibility = View.GONE
        } else {
            // Child bars were hidden explicitly on entry; restore them before showing controls.
            binding.topControlsBar.visibility = View.VISIBLE
            binding.bottomControlsBar.visibility = View.VISIBLE
            if (!isPlaybackActive()) {
                showControls()
            }
        }
    }
    
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Enter PIP mode when user presses home button while playing (only if PIP is enabled in settings)
        if (pipModeEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isPlaybackActive()) {
            enterPipMode()
        }
    }

    override fun handleBackNavigation() {
        if (binding.externalPlayerDialog.visibility == View.VISIBLE) {
            hideExternalPlayerDialog()
            return
        }
        if (optionSheetVisible) {
            hideOptionSheet()
            return
        }
        if (channelDrawerVisible) {
            hideChannelDrawer()
            return
        }
        if (binding.nextEpisodeCard.visibility == View.VISIBLE) {
            dismissNextEpisodeCard()
            return
        }
        if (isScreenLocked) {
            setScreenLocked(false)
            return
        }
        if (binding.errorOverlay.visibility == View.VISIBLE) {
            finish()
            return
        }
        if (isLiveStream) {
            finish()
            return
        }
        if (controlsVisible) {
            hideControls()
            return
        }
        if (pipModeEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isPlaybackActive()) {
            enterPipMode()
            return
        }
        super.handleBackNavigation()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // Handle external player dialog first
        if (binding.externalPlayerDialog.visibility == View.VISIBLE) {
            return super.onKeyDown(keyCode, event)
        }
        if (optionSheetVisible) {
            return super.onKeyDown(keyCode, event)
        }
        if (channelDrawerVisible) {
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                hideChannelDrawer()
                return true
            }
            return super.onKeyDown(keyCode, event)
        }
        if (isScreenLocked) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                if (binding.btnUnlockScreen.isVisible && binding.btnUnlockScreen.hasFocus()) {
                    setScreenLocked(false)
                } else {
                    flashUnlockButton()
                }
                return true
            }
            if (keyCode != KeyEvent.KEYCODE_BACK && keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN && keyCode != KeyEvent.KEYCODE_VOLUME_MUTE) {
                flashUnlockButton()
                return true
            }
        }
        
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (!controlsVisible) {
                    showControls()
                } else {
                    // Let the focused button handle the click
                    return super.onKeyDown(keyCode, event)
                }
                return true
            }
            
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                return handleLeftKey()
            }
            
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                return handleRightKey()
            }
            
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!controlsVisible) {
                    showControls()
                    return true
                }
                // Let default focus navigation handle up/down
                return super.onKeyDown(keyCode, event)
            }
            
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                togglePlayPause()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                requestPlayback(true)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (BuildConfig.DEBUG) android.util.Log.d("ClassicPlayback", "media pause key flags=${event?.flags} device=${event?.deviceId}")
                requestPlayback(false)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                seekForward()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                seekBackward()
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (binding.errorOverlay.isVisible) return super.onKeyDown(keyCode, event)
                if (isLiveStream) {
                    toggleChannelDrawer()
                } else {
                    showControls()
                    binding.btnPlayerOptions.requestFocus()
                    showPlaybackSettings()
                }
                return true
            }
            KeyEvent.KEYCODE_GUIDE -> if (isLiveStream) {
                toggleChannelDrawer()
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN -> if (isLiveStream) {
                playAdjacentChannel(if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP) 1 else -1)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                playAdjacentChannel(1)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                playAdjacentChannel(-1)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
    
    /**
     * Handle left key with dual mode:
     * - If SeekBar is focused: seek backward
     * - If controls not visible: show controls
     * - Otherwise: let default navigation handle it
     */
    private fun handleLeftKey(): Boolean {
        if (!controlsVisible) {
            showControls()
            seekBackward()
            return true
        }
        
        // Check if SeekBar has focus
        if (currentFocus == binding.seekBar) {
            seekBackward()
            return true
        }
        
        // Otherwise, let default focus navigation work
        return false
    }
    
    /**
     * Handle right key with dual mode:
     * - If SeekBar is focused: seek forward
     * - If controls not visible: show controls
     * - Otherwise: let default navigation handle it
     */
    private fun handleRightKey(): Boolean {
        if (!controlsVisible) {
            showControls()
            seekForward()
            return true
        }
        
        // Check if SeekBar has focus
        if (currentFocus == binding.seekBar) {
            seekForward()
            return true
        }
        
        // Otherwise, let default focus navigation work
        return false
    }

    override fun onResume() {
        super.onResume()
        controlGeneration = SystemClock.elapsedRealtimeNanos()
        // Re-assert screen-on guarantees in case the system or another component
        // cleared the flag while we were in the background.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        acquirePlaybackWakeLock()
        attachPlaybackEngineView()
        pausedForLifecycle = false
        if (resumeVodOnForeground && playbackRequested) {
            resumeVodOnForeground = false
            engineManager?.resume() ?: mediaPlayer?.play()
        }
        if (BuildConfig.DEBUG) android.util.Log.d("ClassicPlayback", "resume requested=$playbackRequested native=${isPlaybackActive()}")
        startClockUpdate()
        if (engineManager != null || mediaPlayer != null) {
            syncPlaybackServiceState()
            startProgressSaving()
            if (isPlaybackActive()) {
                startProgressUpdate()
            }
        }
        val legacyPlayer = mediaPlayer
        if (engineManager == null && legacyPlayer != null && !legacyPlayer.vlcVout.areViewsAttached() &&
            binding.vlcVideoLayout.isVisible
        ) {
            runCatching { legacyPlayer.attachViews(binding.vlcVideoLayout, null, false, false) }
        }
    }

    private fun acquirePlaybackWakeLock() {
        if (playbackWakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return@runCatching
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MoPlayer::Playback")
            lock.setReferenceCounted(false)
            lock.acquire(6 * 60 * 60 * 1000L) // safety cap: 6 hours per session
            playbackWakeLock = lock
        }
    }

    private fun releasePlaybackWakeLock() {
        runCatching { if (playbackWakeLock?.isHeld == true) playbackWakeLock?.release() }
        playbackWakeLock = null
    }

    override fun onPause() {
        super.onPause()
        saveCurrentProgress()

        // Background Audio Mode: if live TV, keep audio playing via ForegroundService
        // even when the user navigates away (Home, Guide, etc.).
        // Only pause if explicitly finishing or if user navigated Back.
        val allowBackgroundAudio = isLiveStream && !isFinishing
        if (allowBackgroundAudio) {
            if (engineManager != null) engineManager?.detachView() else mediaPlayer?.detachViews()
        }
        // A paused activity can still be visible (PiP/multi-window). VOD pauses in onStop.
    }

    override fun onStop() {
        super.onStop()
        controlGeneration = SystemClock.elapsedRealtimeNanos()
        if (!isLiveStream) {
            resumeVodOnForeground = !isFinishing && playbackRequested
            pausedForLifecycle = true
            if (BuildConfig.DEBUG) android.util.Log.d("ClassicPlayback", "stop requested=$playbackRequested native=${isPlaybackActive()}")
            engineManager?.pause() ?: mediaPlayer?.pause()
            syncPlaybackServiceState()
            releasePlaybackWakeLock()
        }
        cancelPlaybackOpenTimeout()
        stopClockUpdate()
        stopProgressUpdate()
        handler.removeCallbacks(saveProgressRunnable)
        if (isFinishing) {
            activePlaybackToken++
            handler.removeCallbacksAndMessages(null)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelPlaybackOpenTimeout()
        isDestroying = true
        releasePlaybackWakeLock()
        saveCurrentProgress()

        // Stop the foreground playback service so notification disappears. After a handoff the
        // service belongs to the newer player and must keep running.
        if (!handedOff) PlaybackService.stop(this)
        if (playbackOwner?.get() === this) playbackOwner = null

        activityScope.cancel()
        handler.removeCallbacksAndMessages(null)
        // Unregister broadcast bridge for remote playback controls
        try {
            broadcastBridge?.unregister()
        } catch (_: Exception) { }
        broadcastBridge = null

        // Release dual-engine manager if active
        engineManager?.release()
        engineManager = null
        stopLegacyVlcPlayerAsync(releaseLibVlc = true)
    }

    /** Release the stream at once and close, because a newer player is starting. */
    private fun handOffPlayback() {
        if (handedOff || isDestroying) return
        saveCurrentProgress()
        handedOff = true
        activePlaybackToken++
        cancelPlaybackOpenTimeout()
        handler.removeCallbacksAndMessages(null)
        runCatching { broadcastBridge?.unregister() }
        broadcastBridge = null
        engineManager?.release()
        engineManager = null
        stopLegacyVlcPlayerAsync(releaseLibVlc = true)
        releasePlaybackWakeLock()
        if (!isFinishing) finish()
    }

    /** Localised label for the header ("Movies", "Series", "Live") instead of the raw type code. */
    private fun contentTypeLabel(): String = when (contentType.uppercase(java.util.Locale.ROOT)) {
        "LIVE", "CHANNEL" -> getString(R.string.nav_live)
        "SERIES", "EPISODE" -> getString(R.string.nav_series)
        else -> getString(R.string.nav_movies)
    }
}
