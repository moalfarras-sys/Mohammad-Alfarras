package com.mo.moplayer.ui.livetv

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.widget.FrameLayout
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import com.mo.moplayer.ui.player.PlayerActivity
import com.mo.moplayer.ui.player.engine.LiveStreamRouting
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.mo.moplayer.R
import com.mo.moplayer.data.local.entity.CategoryEntity
import com.mo.moplayer.data.local.entity.ChannelEntity
import com.mo.moplayer.data.local.entity.EpgEntity
import com.mo.moplayer.databinding.ActivityLiveTvBinding
import com.mo.moplayer.ui.common.BaseTvActivity
import com.mo.moplayer.ui.common.ContentMenuDetails
import com.mo.moplayer.ui.common.ContentMenuHelper
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.util.DevicePerformance
import com.mo.moplayer.util.FocusStyleHelper
import com.mo.moplayer.util.PlayerLauncher
import com.mo.moplayer.ui.livetv.adapters.ChannelTiviMateAdapter
import com.mo.moplayer.ui.livetv.adapters.GroupAdapter
import com.mo.moplayer.util.LivePlaybackRetryPolicy
import com.mo.moplayer.util.NativeVlcLoader
import com.mo.moplayer.util.PlayerPreferences
import com.mo.moplayer.util.VlcTeardownExecutor
import dagger.hilt.android.AndroidEntryPoint
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

@AndroidEntryPoint
class LiveTvActivity : BaseTvActivity() {
    override fun getAnimatedBackground(): com.mo.moplayer.ui.widgets.AnimatedBackground? =
        if (::binding.isInitialized) binding.animatedBackground else null


    override val screenId: String = "livetv"
    // Live TV places focus itself (current channel first). Restoring the last focused id
    // reopened the screen on the guide button, where OK did nothing.
    override val restoreFocusOnResume = false

    companion object {
        const val EXTRA_CHANNEL_ID = "channel_id"
        private const val ZAP_DEBOUNCE_MS = 180L
    }

    private lateinit var binding: ActivityLiveTvBinding
    private val viewModel: LiveTvViewModel by viewModels()

    private var libVLC: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null

    // Preview player for audio-only preview when browsing channels
    private var previewLibVLC: LibVLC? = null
    private var previewPlayer: MediaPlayer? = null
    private var previewChannel: ChannelEntity? = null
    private var isPreviewEnabled = true
    /** Live output formats the active provider allows; see LiveStreamRouting. */
    private var liveAllowedFormats: Set<String>? = null
    private var preferMedia3 = false
    private var useExternalPlayer = false
    private var liveSourceIsXtream = false
    /** Set when the overlay opens; cleared once a channel could take the first focus. */
    private var openingFocusPending = false
    private var openingFocusAttempts = 0

    private lateinit var channelAdapter: ChannelTiviMateAdapter
    private lateinit var groupAdapter: GroupAdapter
    private val handler = Handler(Looper.getMainLooper())

    // Cached settings (loaded from PlayerPreferences early)
    private var vlcBufferMs: Int = PlayerPreferences.BUFFER_MEDIUM
    private var vlcHardwareAccelerationEnabled: Boolean = true
    private var vlcPlaybackProfile: Int = PlayerPreferences.PLAYBACK_PROFILE_BALANCED
    private val api24SafePlayerMode: Boolean
        get() = Build.VERSION.SDK_INT <= Build.VERSION_CODES.N

    // Throttle UI updates from VLC buffering callbacks
    private val BUFFERING_UI_THROTTLE_MS = 250L
    private var lastBufferingUiVisible: Boolean? = null
    private var lastBufferingUiUpdateAtMs: Long = 0L
    private var hasStartedPlayback = false

    // Mid-stream rebuffering indicator. The initial channel load shows the spinner immediately,
    // but once the first frame has rendered we DEBOUNCE the spinner so brief network stalls don't
    // flash it, while a real stall still gives the user clear feedback instead of a frozen frame.
    private val REBUFFER_DEBOUNCE_MS = 700L
    private val rebufferShowRunnable = Runnable {
        if (!isDestroying && hasStartedPlayback &&
            activePlaybackToken == activePlayRequestToken) {
            setLoadingOverlayVisible(true)
        }
    }

    private var continuity = LiveContinuity()
    private var midStreamBuffering = false
    private var monitor: Runnable? = null

    private fun stopContinuityCheck() {
        monitor?.let(handler::removeCallbacks)
        monitor = null
        midStreamBuffering = false
        handler.removeCallbacks(rebufferShowRunnable)
    }

    private fun monitorPlayback(player: MediaPlayer) {
        if (monitor != null || !isSurfaceReadyForMain) return
        val owner = activePlaybackToken
        val startedAt = SystemClock.uptimeMillis()
        continuity = LiveContinuity()
        monitor = object : Runnable {
            override fun run() {
                if (monitor !== this || mediaPlayer !== player || owner != activePlaybackToken ||
                    !isSurfaceReadyForMain || isFinishing || isDestroying || fullPlayerOpen) return
                val now = SystemClock.uptimeMillis()
                if (continuity.stalled(player.time, now)) {
                    android.util.Log.w("LiveTvPerf", "live_clock_stalled")
                    stopMainPlayerAsync()
                    hasStartedPlayback = false
                    setLoadingOverlayVisible(false)
                    handleStreamError()
                    return
                }
                // A short Playing event followed by EndReached is not a successful retry.
                if (retryCount > 0 && !midStreamBuffering && now - startedAt >= 20_000L) {
                    retryCount = 0
                    LivePlaybackRetryPolicy.onSuccess()
                }
                handler.postDelayed(this, 3_000L)
            }
        }.also { handler.postDelayed(it, 3_000L) }
    }

    private fun setLiveRebufferingState(buffering: Boolean) {
        if (!hasStartedPlayback) {
            setLoadingOverlayVisible(buffering)
            return
        }
        // Progress callbacks arrive continuously. Do not restart the debounce for each one.
        if (midStreamBuffering == buffering) return
        midStreamBuffering = buffering
        continuity.buffering(buffering, SystemClock.uptimeMillis())
        handler.removeCallbacks(rebufferShowRunnable)
        if (buffering) handler.postDelayed(rebufferShowRunnable, REBUFFER_DEBOUNCE_MS)
        else setLoadingOverlayVisible(false)
    }

    @Inject lateinit var playerPreferences: com.mo.moplayer.util.PlayerPreferences

    @Inject lateinit var recyclerViewOptimizer: com.mo.moplayer.util.RecyclerViewOptimizer

    @Inject lateinit var networkErrorHandler: com.mo.moplayer.util.NetworkErrorHandler

    @Inject lateinit var repository: com.mo.moplayer.data.repository.IptvRepository

    // Preview delay handler to avoid loading preview immediately on focus
    private val previewDelayHandler = Handler(Looper.getMainLooper())
    private val PREVIEW_DELAY =
            800L // 800ms delay before starting preview (increased for performance)

    // Adapter update handler for debouncing
    private val adapterUpdateHandler = Handler(Looper.getMainLooper())
    private var pendingAdapterUpdate: Runnable? = null
    private val ADAPTER_UPDATE_DELAY = 100L // 100ms debounce for adapter updates

    private var overlayVisible = false
    private var channelInputBuffer = StringBuilder()
    private var channelInputTimeout: Runnable? = null

    private val OVERLAY_TIMEOUT = 15000L // Extended timeout for TiviMate style (15 seconds)
    private val CHANNEL_INPUT_TIMEOUT = 2000L
    private var overlayAutoHideEnabled = true // Can be disabled by user
    private var browseAfterBack = false
    private var fullPlayerOpen = false
    private var directTuneJob: Job? = null
    private val fullPlayer = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        fullPlayerOpen = false
        val channelId = result.data?.getStringExtra(PlayerActivity.EXTRA_CONTENT_ID)
        val returnedChannel = viewModel.filteredChannels.value?.firstOrNull { it.channelId == channelId }
        returnedChannel?.let { viewModel.selectChannel(it, immediateEpg = false) }
        showOverlay(fromBack = true)
    }

    // Animations
    private lateinit var slideInAnimation: Animation
    private lateinit var slideOutAnimation: Animation
    private lateinit var fadeInAnimation: Animation
    private lateinit var fadeOutAnimation: Animation

    /** A late logo from the previous station must not overwrite this station's fallback. */
    private fun clearChannelLogo(image: android.widget.ImageView) {
        Glide.with(applicationContext).clear(image)
        image.setImageResource(R.drawable.ic_placeholder_channel)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        performanceTier = DevicePerformance.tier(this)
        binding = ActivityLiveTvBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.miniPreviewContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (overlayVisible && currentChannel != null) placeLiveVideo()
        }
        binding.liveIdleBackdrop.visibility = View.VISIBLE

        initAnimations()
        setupGroupList()
        setupChannelList()
        setupTouchSupport()
        setupSearchAndQuickActions()

        // Show hint briefly
        showHint()

        // Load player settings first, then initialize VLC and observers
        lifecycleScope.launch {
            loadPlayerSettings()
            observeViewModel()
            val channelId = intent.getStringExtra(EXTRA_CHANNEL_ID)
            if (channelId == null) showOverlay() else tuneDirectly(channelId)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_CHANNEL_ID)?.let(::tuneDirectly)
    }

    private fun tuneDirectly(channelId: String) {
        directTuneJob?.cancel()
        directTuneJob = lifecycleScope.launch {
            val channel = viewModel.selectChannelById(channelId)
            if (channel == null) showOverlay() else tune(channel)
        }
    }

    private suspend fun loadPlayerSettings() = withContext(Dispatchers.IO) {
        vlcBufferMs = playerPreferences.bufferSize.first()
        vlcHardwareAccelerationEnabled = playerPreferences.hardwareAcceleration.first()
        vlcPlaybackProfile = playerPreferences.playbackProfile.first()
        isPreviewEnabled = playerPreferences.livePreviewEnabled.first() &&
            !api24SafePlayerMode &&
            performanceTier != DevicePerformance.Tier.LOW
        val activeServer = runCatching { repository.getActiveServerSync() }.getOrNull()
        liveAllowedFormats = LiveStreamRouting.allowedFormats(activeServer?.serverInfo)
        liveSourceIsXtream = activeServer?.serverType.equals("xtream", ignoreCase = true)
        val playerType = playerPreferences.getPlayerType()
        preferMedia3 = playerType == PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER
        useExternalPlayer = !playerPreferences.shouldUseInternalPlayer()
    }

    private fun initAnimations() {
        slideInAnimation = AnimationUtils.loadAnimation(this, R.anim.overlay_slide_in)
        slideOutAnimation = AnimationUtils.loadAnimation(this, R.anim.overlay_slide_out)
        fadeInAnimation = AnimationUtils.loadAnimation(this, R.anim.fade_in)
        fadeOutAnimation = AnimationUtils.loadAnimation(this, R.anim.fade_out)

        slideOutAnimation.setAnimationListener(
                object : Animation.AnimationListener {
                    override fun onAnimationStart(animation: Animation?) {}
                    override fun onAnimationRepeat(animation: Animation?) {}
                    override fun onAnimationEnd(animation: Animation?) {
                        if (!overlayVisible) {
                            binding.fullScreenOverlay.visibility = View.GONE
                            binding.darkOverlay.visibility = View.GONE
                        }
                    }
                }
        )
    }

    private fun isRunningOnEmulator(): Boolean {
        return Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
                Build.MODEL.contains("Emulator", ignoreCase = true) ||
                Build.MODEL.contains("Android SDK built for", ignoreCase = true) ||
                Build.HARDWARE.contains("goldfish", ignoreCase = true) ||
                Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
                Build.PRODUCT.contains("sdk", ignoreCase = true)
    }

    private fun attachMainViewsIfNeeded() {
        if (mainViewsAttached || mediaPlayer == null || !isSurfaceReadyForMain) return
        try {
            mediaPlayer?.attachViews(binding.vlcVideoLayout, null, false, false)
            mainViewsAttached = true
        } catch (e: Exception) {
            android.util.Log.w("LiveTvActivity", "attachMainViewsIfNeeded failed: ${e.message}")
        }
    }

    private fun detachMainViewsIfNeeded() {
        if (!mainViewsAttached || mediaPlayer == null) return
        try {
            mediaPlayer?.detachViews()
        } catch (e: Exception) {
            android.util.Log.w("LiveTvActivity", "detachMainViewsIfNeeded failed: ${e.message}")
        } finally {
            mainViewsAttached = false
        }
    }

    private fun attachPreviewViewsIfNeeded() {
        if (previewViewsAttached || previewPlayer == null || !overlayVisible) return
        try {
            previewPlayer?.attachViews(binding.miniPreviewVlcLayout, null, false, false)
            previewViewsAttached = true
        } catch (e: Exception) {
            android.util.Log.w("LiveTvActivity", "attachPreviewViewsIfNeeded failed: ${e.message}")
        }
    }

    private fun detachPreviewViewsIfNeeded() {
        if (!previewViewsAttached || previewPlayer == null) return
        try {
            previewPlayer?.detachViews()
        } catch (e: Exception) {
            android.util.Log.w("LiveTvActivity", "detachPreviewViewsIfNeeded failed: ${e.message}")
        } finally {
            previewViewsAttached = false
        }
    }

    private var retryCount = 0
    private val MAX_RETRIES = LivePlaybackRetryPolicy.DEFAULT_MAX_RETRIES
    private val RETRY_BACKOFF_MS = LivePlaybackRetryPolicy.DEFAULT_BASE_DELAY_MS
    private var retryScheduled = false
    private var currentChannel: ChannelEntity? = null
    private var focusedOrCurrentChannel: ChannelEntity? = null
    private var activePlayRequestToken = 0L
    private var activePlaybackToken = 0L
    private var lastChannelSwitchStartedAtMs = 0L
    private var decoderFallbackCount = 0
    private var channelSwitchCount = 0
    private lateinit var performanceTier: DevicePerformance.Tier

    private var mainViewsAttached = false
    private var previewViewsAttached = false
    private var isDestroying = false
    private var isSurfaceReadyForMain = true
    private var resumeChannelOnForeground = false
    private var openTimeoutRunnable: Runnable? = null
    private var pendingZapPlay: Runnable? = null

    private fun cancelPendingZapPlay() {
        pendingZapPlay?.let(handler::removeCallbacks)
        pendingZapPlay = null
    }

    private fun scheduleZapPlay(channel: ChannelEntity) {
        cancelPendingZapPlay()
        val targetId = channel.channelId
        val runnable = Runnable {
            pendingZapPlay = null
            if (!isSurfaceReadyForMain || isDestroying || isFinishing || isDestroyed) return@Runnable
            if (viewModel.currentChannel.value?.channelId == targetId) {
                playChannel(channel)
            }
        }
        pendingZapPlay = runnable
        handler.postDelayed(runnable, ZAP_DEBOUNCE_MS)
    }

    private fun scheduleLiveOpenTimeout(requestToken: Long) {
        cancelLiveOpenTimeout()
        val timeoutMs = if (retryCount == 0) 15_000L else 10_000L
        openTimeoutRunnable = Runnable {
            if (
                requestToken != activePlaybackToken ||
                hasStartedPlayback ||
                isDestroying ||
                isFinishing ||
                isDestroyed
            ) {
                return@Runnable
            }
            android.util.Log.w("LiveTvActivity", "Live stream open timed out after ${timeoutMs}ms (retry=$retryCount)")
            stopMainPlayerAsync(releaseLibVlc = false)
            setLoadingOverlayVisible(false)
            handleStreamError()
        }.also { handler.postDelayed(it, timeoutMs) }
    }

    private fun cancelLiveOpenTimeout() {
        openTimeoutRunnable?.let(handler::removeCallbacks)
        openTimeoutRunnable = null
    }

    private fun initVLC() {
        try {
            val nativeVlc = NativeVlcLoader.ensureAvailable(this)
            if (!nativeVlc.available) {
                android.util.Log.e("LiveTvActivity", nativeVlc.message)
                showError(getString(R.string.error_player_init))
                return
            }

            val isEmulator = isRunningOnEmulator()
            // Keep startup fast enough while still stable.
            val cachingMs =
                    if (isEmulator) vlcBufferMs.coerceIn(1500, 4500)
                    else vlcBufferMs.coerceIn(2500, 12000)

            // Avoid aggressive thread counts on emulator.
            val cpuCores = Runtime.getRuntime().availableProcessors()
            val dynamicThreadCount = adaptiveDecoderThreads(cpuCores, isEmulator)

            val codecOption =
                    if (vlcHardwareAccelerationEnabled) {
                        "--codec=mediacodec_ndk,mediacodec_jni,all"
                    } else {
                        "--codec=all"
                    }

            data class Quad(val a: String, val b: String, val c: String, val d: String)

            val (dropLateFramesOpt, skipFramesOpt, avcodecSkipFrameOpt, avcodecSkipIdctOpt) =
                    when (vlcPlaybackProfile) {
                        PlayerPreferences.PLAYBACK_PROFILE_QUALITY ->
                                Quad(
                                        "--no-drop-late-frames",
                                        "--no-skip-frames",
                                        "--avcodec-skip-frame=-1",
                                        "--avcodec-skip-idct=-1"
                                )
                        PlayerPreferences.PLAYBACK_PROFILE_PERFORMANCE ->
                                Quad(
                                        "--drop-late-frames",
                                        "--skip-frames",
                                        "--avcodec-skip-frame=1",
                                        "--avcodec-skip-idct=1"
                                )
                        else ->
                                Quad(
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
                    add("--no-spu")
                    add("--text-renderer=dummy")
                    add("--aout=android_audiotrack")
                    add("--no-spdif")
                    add("--no-audio-time-stretch")
                    addAll(opts)
                }
            }

            // Multi-strategy initialization for compatibility with enhanced 4K and audio support
            val strategies =
                    listOf(
                            // Strategy 1: Minimal options (most compatible with x86)
                            Pair(
                                    "Minimal",
                                    optionsOf(
                                            "--aout=android_audiotrack",
                                            "--codec=all", // Support all audio codecs
                                            dropLateFramesOpt,
                                            skipFramesOpt,
                                            avcodecSkipFrameOpt,
                                            avcodecSkipIdctOpt
                                    )
                            ),
                            // Strategy 2: Basic with caching and audio codec support
                            Pair(
                                    "Basic",
                                    optionsOf(
                                            "--aout=android_audiotrack",
                                            "--no-audio-time-stretch",
                                            "--codec=all", // Support all audio codecs (AAC, AC3,
                                            // EAC3, MP3, etc.)
                                            dropLateFramesOpt,
                                            skipFramesOpt,
                                            avcodecSkipFrameOpt,
                                            avcodecSkipIdctOpt,
                                            "--network-caching=$cachingMs",
                                            "--live-caching=$cachingMs",
                                            "--file-caching=$cachingMs"
                                    )
                            ),
                            // Strategy 3: Enhanced 4K/8K support with hardware acceleration
                            Pair(
                                    "Enhanced4K",
                                    optionsOf(
                                            "--aout=android_audiotrack",
                                            "--no-audio-time-stretch",
                                            codecOption, // Hardware + software codecs (or software
                                            // only if HW disabled)
                                            dropLateFramesOpt,
                                            skipFramesOpt,
                                            avcodecSkipFrameOpt,
                                            avcodecSkipIdctOpt,
                                            "--network-caching=$cachingMs",
                                            "--live-caching=$cachingMs",
                                            "--file-caching=$cachingMs",
                                            "--avcodec-fast", // Fast processing
                                            "--avcodec-threads=$dynamicThreadCount", // Dynamic
                                            // multi-threaded decoding for 4K/8K
                                            "--no-spu",
                                            "--deinterlace=0",
                                            "--deinterlace-mode=blend",
                                            "--androidwindow-chroma=RV32"
                                    )
                            ),
                            // Strategy 4: Full options with maximum 4K/8K support (for real
                            // devices)
                            Pair(
                                    "Full",
                                    optionsOf(
                                            "--aout=android_audiotrack",
                                            "--no-audio-time-stretch",
                                            codecOption,
                                            dropLateFramesOpt,
                                            skipFramesOpt,
                                            avcodecSkipFrameOpt,
                                            avcodecSkipIdctOpt,
                                            "--network-caching=$cachingMs",
                                            "--live-caching=$cachingMs",
                                            "--file-caching=$cachingMs",
                                            "--avcodec-fast",
                                            "--avcodec-threads=$dynamicThreadCount", // Dynamic
                                            // multi-threaded decoding for 4K/8K
                                            "--no-spu",
                                            "--deinterlace=0",
                                            "--deinterlace-mode=blend",
                                            "--androidwindow-chroma=RV32"
                                    )
                            )
                    )

            var lastException: Throwable? = null

            for ((strategyName, options) in strategies) {
                try {
                    android.util.Log.d(
                            "LiveTvActivity",
                            "Trying VLC initialization strategy: $strategyName"
                    )
                    val vlc = LibVLC(this, options)
                    libVLC = vlc
                    createAndBindMainPlayer(vlc)

                    android.util.Log.i(
                            "LiveTvActivity",
                            "VLC initialized successfully with strategy: $strategyName"
                    )
                    return // Success! Exit function
                } catch (e: Throwable) {
                    android.util.Log.w(
                            "LiveTvActivity",
                            "VLC initialization failed with strategy $strategyName: ${e.message}"
                    )
                    lastException = e
                    stopMainPlayerAsync(releaseLibVlc = true)
                }
            }

            // All strategies failed
            android.util.Log.e(
                    "LiveTvActivity",
                    "All VLC initialization strategies failed",
                    lastException
            )
            runOnUiThread {
                android.widget.Toast.makeText(
                                this,
                                getString(R.string.player_unavailable_use_external),
                                android.widget.Toast.LENGTH_LONG
                        )
                        .show()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            showError(getString(R.string.error_player_init))
        }
    }

    private fun createAndBindMainPlayer(vlc: LibVLC): MediaPlayer {
        val player = MediaPlayer(vlc)
        mediaPlayer = player
        mainViewsAttached = false
        attachMainViewsIfNeeded()
        player.setEventListener { event ->
            runOnUiThread {
                if (isDestroying || mediaPlayer !== player) return@runOnUiThread
                val isActivePlayback = activePlaybackToken == activePlayRequestToken
                if (!isActivePlayback) return@runOnUiThread
                when (event.type) {
                    MediaPlayer.Event.Playing -> {
                        hasStartedPlayback = true
                        cancelLiveOpenTimeout()
                        if (overlayVisible) resetOverlayTimeout()
                        handler.removeCallbacks(rebufferShowRunnable)
                        placeLiveVideo()
                        binding.liveIdleBackdrop.visibility = View.GONE
                        setLoadingOverlayVisible(false)
                        binding.networkErrorView.hide()
                        retryScheduled = false
                        setLiveRebufferingState(false)
                        monitorPlayback(player)
                        val startupMs = SystemClock.uptimeMillis() - lastChannelSwitchStartedAtMs
                        android.util.Log.i(
                            "LiveTvPerf",
                            "first_frame_ms=$startupMs switches=$channelSwitchCount decoder_fallbacks=$decoderFallbackCount"
                        )
                        updateQualityIndicator()
                    }
                    MediaPlayer.Event.Buffering -> {
                        setLiveRebufferingState(event.buffering < 100f)
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        cancelLiveOpenTimeout()
                        setLoadingOverlayVisible(false)
                        handleStreamError()
                    }
                    MediaPlayer.Event.EndReached -> {
                        cancelLiveOpenTimeout()
                        handleStreamError()
                    }
                    MediaPlayer.Event.Vout -> {
                        updateQualityIndicator()
                    }
                }
            }
        }
        return player
    }

    private fun stopMainPlayerAsync(releaseLibVlc: Boolean = false) {
        stopContinuityCheck()
        val oldPlayer = mediaPlayer
        val oldVlc = if (releaseLibVlc) libVLC else null
        runCatching { oldPlayer?.setEventListener(null) }
        detachMainViewsIfNeeded()
        mediaPlayer = null
        if (releaseLibVlc) libVLC = null
        VlcTeardownExecutor.stopAndReleaseAsync(oldPlayer, oldVlc)
    }

    private fun stopPreviewPlayerAsync(releaseLibVlc: Boolean = false) {
        val oldPlayer = previewPlayer
        val oldVlc = if (releaseLibVlc) previewLibVLC else null
        runCatching { oldPlayer?.setEventListener(null) }
        detachPreviewViewsIfNeeded()
        previewPlayer = null
        if (releaseLibVlc) previewLibVLC = null
        VlcTeardownExecutor.stopAndReleaseAsync(oldPlayer, oldVlc)
    }

    private var accountCheckInFlight = false

    /**
     * On the first failure of a channel, asks the provider whether the account itself is the
     * problem. A rejected or expired account (or a full one-connection line) cannot be fixed by
     * retrying, so the retries stop and the viewer is told what to do.
     */
    private fun checkAccountAfterFailure(failedToken: Long) {
        if (accountCheckInFlight) return
        accountCheckInFlight = true
        lifecycleScope.launch {
            val result = runCatching { repository.checkActiveAccount() }
                .getOrDefault(com.mo.moplayer.data.repository.IptvRepository.AccountCheck.UNREACHABLE)
            accountCheckInFlight = false
            if (failedToken != activePlaybackToken || isFinishing || isDestroying || hasStartedPlayback) return@launch
            val message = when (result) {
                com.mo.moplayer.data.repository.IptvRepository.AccountCheck.REJECTED ->
                    getString(R.string.live_error_account_rejected)
                com.mo.moplayer.data.repository.IptvRepository.AccountCheck.EXPIRED ->
                    getString(R.string.live_error_account_expired)
                com.mo.moplayer.data.repository.IptvRepository.AccountCheck.LIMIT_REACHED ->
                    getString(R.string.live_error_connection_limit)
                else -> null
            } ?: return@launch
            // Invalidate the pending retry and any late player events for this attempt.
            activePlaybackToken++
            cancelLiveOpenTimeout()
            retryScheduled = false
            retryCount = 0
            stopMainPlayerAsync(releaseLibVlc = false)
            setLoadingOverlayVisible(false)
            showError(message)
        }
    }

    private fun handleStreamError() {
        if (retryScheduled || pendingZapPlay != null || fullPlayerOpen) return
        stopContinuityCheck()

        val failedToken = activePlaybackToken
        if (retryCount == 0) checkAccountAfterFailure(failedToken)
        // Give a transient transport failure one retry, then try the provider's alternate
        // live format. The full player owns HLS recovery once the channel has handed over.
        if (retryCount > 0 && !hasStartedPlayback && !overlayVisible &&
            isSurfaceReadyForMain && liveSourceIsXtream) {
            val channel = currentChannel
            val hls = channel?.let { LiveStreamRouting.hlsAfterTransportFailure(it.streamUrl, liveAllowedFormats) }
            if (channel != null && hls != null) {
                openInFullPlayer(channel, url = hls, forceMedia3 = true)
                return
            }
        }
        if (LivePlaybackRetryPolicy.canRetry(retryCount, MAX_RETRIES) && currentChannel != null) {
            retryCount++
            retryScheduled = true
            LivePlaybackRetryPolicy.onFailure(MAX_RETRIES)
            decoderFallbackCount++

            val delay = LivePlaybackRetryPolicy.nextDelayMs(retryCount, RETRY_BACKOFF_MS)

            android.util.Log.d(
                    "LiveTvActivity",
                    "Retry attempt $retryCount/$MAX_RETRIES after ${delay}ms"
            )

            handler.postDelayed(
                    {
                        if (failedToken != activePlaybackToken || !retryScheduled ||
                            isFinishing || isDestroying || fullPlayerOpen) return@postDelayed
                        retryScheduled = false
                        if (!isSurfaceReadyForMain) {
                            resumeChannelOnForeground = currentChannel != null
                            return@postDelayed
                        }
                        // Check network before retrying
                        if (isNetworkAvailable()) {
                            currentChannel?.let { playChannel(it) }
                        } else {
                            setLoadingOverlayVisible(false)
                            showError(getString(R.string.error_no_network_check_internet))
                        }
                    },
                    delay
            )
        } else {
            val message = if (LivePlaybackRetryPolicy.isCircuitOpen) {
                getString(
                        R.string.live_retry_blocked_seconds,
                        LivePlaybackRetryPolicy.circuitBlockRemainingSeconds().coerceAtLeast(0L)
                )
            } else {
                getString(R.string.error_stream_failed)
            }
            showError(message)
            retryScheduled = false
            retryCount = 0 // Reset for next channel
        }
    }

    /** Check if network is available before retrying */
    private fun isNetworkAvailable(): Boolean {
        val connectivityManager =
                getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork
        val capabilities = connectivityManager.getNetworkCapabilities(network)
        return capabilities != null &&
                (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    }

    /**
     * تهيئة مشغل معاينة الفيديو (مع دعم الصوت ولكن مكتوم افتراضياً) Initialize the video preview
     * player (with audio support but muted by default)
     */
    private fun initPreviewPlayer() {
        try {
            val nativeVlc = NativeVlcLoader.ensureAvailable(this)
            if (!nativeVlc.available) {
                android.util.Log.w("LiveTvActivity", "Preview disabled: ${nativeVlc.message}")
                isPreviewEnabled = false
                return
            }

            // Lightweight preview options: video-only, no stats, small buffer
            val previewCachingMs = minOf(vlcBufferMs, 1000).coerceAtLeast(300)
            val options =
                    arrayListOf(
                            "--quiet",
                            "--no-audio",
                            "--no-stats",
                            "--no-video-title-show",
                            "--no-osd",
                            "--no-sub-autodetect-file",
                            "--text-renderer=dummy",
                            "--network-caching=$previewCachingMs",
                            "--live-caching=$previewCachingMs",
                            "--no-spu",
                            "--avcodec-fast"
                    )

            try {
                val vlc = LibVLC(this, options)
                previewLibVLC = vlc
                createAndBindPreviewPlayer(vlc)
            } catch (e: Exception) {
                e.printStackTrace()
                // Failed to create preview player - disable preview
                stopPreviewPlayerAsync(releaseLibVlc = true)
                return
            }
        } catch (e: Exception) {
            android.util.Log.w("LiveTvActivity", "Preview player init skipped: ${e.message}")
            releasePreviewPlayer()
            isPreviewEnabled = false
        }
    }

    private fun createAndBindPreviewPlayer(vlc: LibVLC): MediaPlayer {
        val player = MediaPlayer(vlc)
        previewPlayer = player
        previewViewsAttached = false
        attachPreviewViewsIfNeeded()
        player.setEventListener { event ->
            runOnUiThread {
                when (event.type) {
                    MediaPlayer.Event.Playing -> {
                        binding.previewLoading.visibility = View.GONE
                        binding.noPreviewPlaceholder.visibility = View.GONE
                        binding.tvLiveBadge.isVisible = true
                    }
                    MediaPlayer.Event.Buffering -> {
                        if (event.buffering < 100f) {
                            binding.previewLoading.visibility = View.VISIBLE
                        } else {
                            binding.previewLoading.visibility = View.GONE
                        }
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        binding.previewLoading.visibility = View.GONE
                        binding.noPreviewPlaceholder.visibility = View.VISIBLE
                    }
                }
            }
        }
        player.setVolume(0)
        return player
    }

    /**
     * بدء معاينة الفيديو لقناة (عند التركيز عليها في القائمة) - مع دعم الصوت (مكتوم افتراضياً)
     * Start video preview for a channel (when focused in the list) - with audio support (muted by
     * default)
     */
    private fun startVideoPreview(channel: ChannelEntity) {
        // The dock always shows the audible stream. Moving the cursor only requests guide data.
        if (currentChannel != null || !isPreviewEnabled || performanceTier == DevicePerformance.Tier.LOW) {
            stopVideoPreview()
            return
        }

        // Ensure overlay is visible for preview
        if (!overlayVisible) {
            return
        }

        // Ensure preview container is visible
        binding.miniPreviewContainer.visibility = View.VISIBLE
        binding.miniPreviewVlcLayout.visibility = View.VISIBLE

        // Live HLS that cannot become MPEG-TS must not reach LibVLC, not even for a preview.
        if (channelNeedsMedia3(channel)) {
            stopVideoPreview()
            return
        }

        // Don't restart if same channel
        if (channel.channelId == previewChannel?.channelId && previewPlayer?.isPlaying == true) {
            return
        }

        // Cancel any pending preview
        previewDelayHandler.removeCallbacksAndMessages(null)

        // Delay preview start to avoid loading on quick scrolling
        previewDelayHandler.postDelayed(
                {
                    if (!isPreviewEnabled || currentChannel != null || !canFocusBrowser()) return@postDelayed
                    try {
                        previewChannel = channel

                        if (previewLibVLC == null) {
                            initPreviewPlayer()
                        }

                        // Check if preview player initialized successfully
                        val pVlc = previewLibVLC
                        if (pVlc == null) {
                            binding.previewLoading.visibility = View.GONE
                            binding.noPreviewPlaceholder.visibility = View.VISIBLE
                            return@postDelayed
                        }

                        stopPreviewPlayerAsync(releaseLibVlc = false)
                        val player = createAndBindPreviewPlayer(pVlc)
                        binding.previewLoading.visibility = View.VISIBLE
                        binding.noPreviewPlaceholder.visibility = View.GONE

                        val media = Media(pVlc, Uri.parse(primaryLivePlaybackUrl(channel)))
                        media.addOption(":network-caching=500")
                        media.addOption(":live-caching=500")
                        media.addOption(":codec=all") // دعم جميع قوانين الصوت

                        player.media = media
                        media.release()

                        // Ensure views are attached before playing
                        attachPreviewViewsIfNeeded()

                        player.play()

                        // كتم الصوت بعد بدء التشغيل (لتجنب التضارب مع المشغل الرئيسي)
                        // يمكن تفعيل الصوت لاحقاً إذا رغب المستخدم
                        player.setVolume(0)
                    } catch (e: Exception) {
                        android.util.Log.e("LiveTvActivity", "Preview playback error: ${e.message}")
                        binding.previewLoading.visibility = View.GONE
                        binding.noPreviewPlaceholder.visibility = View.VISIBLE

                        // Retry mechanism for preview
                        handler.postDelayed(
                                {
                                    if (isPreviewEnabled &&
                                                    previewChannel?.channelId == channel.channelId &&
                                                    overlayVisible
                                    ) {
                                        android.util.Log.d(
                                                "LiveTvActivity",
                                                "Retrying preview for channel: ${channel.name}"
                                        )
                                        startVideoPreview(channel)
                                    }
                                },
                                2000
                        ) // Retry after 2 seconds
                    }
                },
                PREVIEW_DELAY
        )
    }

    /** Stop the video preview and properly clean up */
    private fun stopVideoPreview() {
        previewDelayHandler.removeCallbacksAndMessages(null)
        try {
            stopPreviewPlayerAsync(releaseLibVlc = false)

            // Clear reference
            previewChannel = null

            binding.tvLiveBadge.isVisible = false
            // Hide preview UI elements
            binding.previewLoading.visibility = View.GONE
            binding.noPreviewPlaceholder.visibility = View.VISIBLE

            // The 16:9 frame stays in place with the channel logo; only the video stops.
        } catch (e: Exception) {
            android.util.Log.e("LiveTvActivity", "Error stopping preview", e)
        }
    }

    /**
     * Clear and reset the preview surface completely Called when hiding overlay or changing
     * channels to prevent stuck preview
     */
    private fun clearPreviewSurface() {
        try {
            // Stop and detach preview player
            stopVideoPreview()

            // Re-attach views after a short delay to reset the surface (only if overlay is visible)
            if (overlayVisible) {
                handler.postDelayed(
                        {
                            try {
                                if (previewLibVLC != null && previewPlayer != null && overlayVisible
                                ) {
                                    attachPreviewViewsIfNeeded()
                                    previewPlayer?.setVolume(0) // Ensure muted
                                }
                            } catch (e: Exception) {
                                android.util.Log.e(
                                        "LiveTvActivity",
                                        "Error re-attaching preview",
                                        e
                                )
                            }
                        },
                        100
                )
            }
        } catch (e: Exception) {
            android.util.Log.e("LiveTvActivity", "Error clearing preview surface", e)
        }
    }

    // Keep backward compatibility aliases
    private fun startAudioPreview(channel: ChannelEntity) = startVideoPreview(channel)

    private fun showError(message: String) {
        setLoadingOverlayVisible(false)
        binding.networkErrorView.setListener(
                object : com.mo.moplayer.ui.common.LoadingStateView.LoadingStateListener {
                    override fun onRetryClicked() {
                        currentChannel?.let {
                            retryCount = 0
                            retryScheduled = false
                            LivePlaybackRetryPolicy.reset()
                            playChannel(it)
                        } ?: viewModel.retry()
                    }
                }
        )
        binding.networkErrorView.showError(
                title = getString(R.string.error_stream_failed),
                message = message,
                showRetry = true
        )
        binding.networkErrorView.showSecondaryAction(getString(R.string.stream_diagnostics)) {
            showLiveStreamDiagnostics()
        }
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun setLoadingOverlayVisible(visible: Boolean) {
        val now = SystemClock.uptimeMillis()
        val changed = lastBufferingUiVisible == null || lastBufferingUiVisible != visible
        if (changed || now - lastBufferingUiUpdateAtMs >= BUFFERING_UI_THROTTLE_MS) {
            binding.loadingOverlay.visibility = if (visible) View.VISIBLE else View.GONE
            lastBufferingUiVisible = visible
            lastBufferingUiUpdateAtMs = now
        }
    }

    /**
     * Get adaptive buffer size based on network connection type. WiFi/Ethernet: use configured
     * buffer Mobile: use 1.5x buffer for stability Unknown/Slow: use 2x buffer for maximum
     * stability
     */
    private fun getAdaptiveBufferMs(): Int {
        val connectivityManager =
                getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork
        val capabilities = connectivityManager.getNetworkCapabilities(network)

        val tierAdjustedBase = (vlcBufferMs * DevicePerformance.bufferMultiplier(this)).toInt()
        return when {
            capabilities == null -> tierAdjustedBase * 2 // No connection info, use maximum buffer
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                    tierAdjustedBase // Best connection
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                    tierAdjustedBase // Good connection
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                // Check for metered connection (mobile data)
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
                    (tierAdjustedBase * 1.25).toInt() // Unlimited mobile, slight increase
                } else {
                    (tierAdjustedBase * 1.5).toInt() // Metered mobile, increase buffer
                }
            }
            else -> tierAdjustedBase * 2 // Unknown connection, use maximum buffer
        }
    }

    private fun adaptiveDecoderThreads(cpuCores: Int, isEmulator: Boolean): Int {
        return when {
            isEmulator -> cpuCores.coerceIn(2, 4)
            performanceTier == DevicePerformance.Tier.LOW -> cpuCores.coerceIn(2, 4)
            performanceTier == DevicePerformance.Tier.MEDIUM -> (cpuCores + 2).coerceIn(4, 8)
            else -> (cpuCores * 2).coerceIn(8, 16)
        }
    }

    private fun stableLiveCachingMs(baseMs: Int, isEmulator: Boolean): Int {
        return when {
            isEmulator -> baseMs.coerceIn(1_500, 4_500)
            api24SafePlayerMode -> baseMs.coerceIn(5_500, 10_000)
            performanceTier == DevicePerformance.Tier.LOW -> baseMs.coerceIn(4_500, 9_000)
            performanceTier == DevicePerformance.Tier.MEDIUM -> baseMs.coerceIn(3_500, 8_000)
            else -> baseMs.coerceIn(2_500, 7_000)
        }
    }

    private fun playbackSkipOptions(): Pair<Int, Int> {
        return when {
            performanceTier == DevicePerformance.Tier.LOW -> 1 to 1
            vlcPlaybackProfile == PlayerPreferences.PLAYBACK_PROFILE_QUALITY -> -1 to -1
            vlcPlaybackProfile == PlayerPreferences.PLAYBACK_PROFILE_PERFORMANCE -> 1 to 1
            else -> 0 to 0
        }
    }

    private fun prefetchBufferBytes(isEmulator: Boolean): Int {
        return when {
            isEmulator || performanceTier == DevicePerformance.Tier.LOW -> 2_097_152
            performanceTier == DevicePerformance.Tier.MEDIUM -> 4_194_304
            else -> 6_291_456
        }
    }

    private fun updateQualityIndicator() {
        val height = mediaPlayer?.currentVideoTrack?.height ?: 0
        val label = when {
            height >= 2160 -> "4K"
            height >= 1440 -> "2K"
            height >= 1080 -> "FHD"
            height >= 720 -> "HD"
            height >= 480 -> "SD"
            else -> null
        }
        binding.tvInfoBarQuality.isVisible = label != null
        binding.tvInfoBarQuality.text = label
        binding.tvQuality.text = label
        showFocusedQuality()
    }

    // Only the playing station has a measured resolution. Names may advertise a different one.
    private fun showFocusedQuality() {
        binding.tvQuality.isVisible = hasStartedPlayback && binding.tvInfoBarQuality.isVisible &&
            currentChannel != null && currentChannel?.channelId == focusedOrCurrentChannel?.channelId
    }

    private fun setupGroupList() {
        groupAdapter =
                GroupAdapter(
                        onGroupClick = { category ->
                            openingFocusPending = true
                            openingFocusAttempts = 0
                            viewModel.selectCategory(category?.categoryId)
                            resetOverlayTimeout()
                        },
                        onGroupFocused = { resetOverlayTimeout() }
                )

        binding.rvGroups.apply {
            // Use SafeLinearLayoutManager to handle view hierarchy errors gracefully
            layoutManager = SafeLinearLayoutManager(this@LiveTvActivity)
            adapter = groupAdapter
            // These rows retain callbacks to this Live TV screen.
            recyclerViewOptimizer.optimizeVerticalList(this, shareRecycledViews = false)

            // Disable animations to prevent conflicts during rapid updates
            itemAnimator = null

            // Performance optimizations for TV
            isNestedScrollingEnabled = false // Disable nested scrolling for better performance
            overScrollMode = View.OVER_SCROLL_NEVER // Disable overscroll effect

            // Standard configuration
            isFocusable = true
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            clipToPadding = false
            clipChildren = false
            setHasFixedSize(true)
        }
    }

    private fun setupChannelList() {
        channelAdapter =
                ChannelTiviMateAdapter(
                        onChannelClick = { channel ->
                            tune(viewModel.selectChannel(channel))
                        },
                        onChannelFocused = { channel ->
                            if (canFocusBrowser()) {
                                updatePreviewPanel(channel)
                                resetOverlayTimeout()
                            }
                        },
                        onFavoriteClick = { channel ->
                            viewModel.toggleFavorite(channel)
                            resetOverlayTimeout()
                        },
                        onChannelLongClick = { channel ->
                            showContextMenu(channel)
                            resetOverlayTimeout()
                        },
                        themeManager = themeManager
                )

        binding.rvChannels.apply {
            // Use SafeLinearLayoutManager to handle view hierarchy errors gracefully
            layoutManager = SafeLinearLayoutManager(this@LiveTvActivity)
            adapter = channelAdapter
            recyclerViewOptimizer.optimizeChannelList(this, shareRecycledViews = false)

            // Disable animations to prevent conflicts during rapid updates
            itemAnimator = null

            // Performance optimizations for TV
            isNestedScrollingEnabled = false // Disable nested scrolling for better performance
            overScrollMode = View.OVER_SCROLL_NEVER // Disable overscroll effect

            // Standard configuration
            isFocusable = true
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            clipToPadding = false
            clipChildren = false
            setHasFixedSize(true)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                    val lastVisible = manager.findLastVisibleItemPosition()
                    if (lastVisible >= manager.itemCount - 24) {
                        viewModel.loadMoreChannels()
                    }
                }
            })
        }
    }

    private fun setupTouchSupport() {
        // Add click listener to video layout to toggle overlay when screen is tapped
        // This allows touch-enabled TVs and tablets to show the menu without a remote
        binding.vlcVideoLayout.setOnClickListener {
            if (overlayVisible) hideOverlay() else showOverlay()
        }
        binding.liveIdleBackdrop.setOnClickListener {
            if (!overlayVisible) showOverlay()
        }
        binding.vlcVideoLayout.isFocusable = false
        binding.vlcVideoLayout.isFocusableInTouchMode = false

        // Click on dark overlay to hide the menu
        // This provides an intuitive way to dismiss the overlay by tapping outside the panels
        binding.darkOverlay.setOnClickListener {
            if (overlayVisible) {
                hideOverlay()
            }
        }
        binding.darkOverlay.isFocusable = false
        binding.darkOverlay.isFocusableInTouchMode = false

        // Prevent clicks on the overlay panels from closing the overlay
        // This allows interaction with channel and group lists
        binding.fullScreenOverlay.setOnClickListener {
            // Consume click to prevent it from propagating to darkOverlay
            // Keep overlay visible when clicking inside the panels
            resetOverlayTimeout()
        }
        binding.fullScreenOverlay.isFocusable = false
        binding.fullScreenOverlay.isFocusableInTouchMode = false
    }

    private fun updatePreviewPanel(channel: ChannelEntity) {
        if (!canFocusBrowser()) return
        // Update channel logo in preview with optimizations
        if (!channel.streamIcon.isNullOrEmpty()) {
            Glide.with(this)
                    .load(channel.streamIcon)
                    .thumbnail(0.1f)
                    .override(240, 136)
                    .fitCenter()
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .dontAnimate()
                    .placeholder(R.drawable.ic_placeholder_channel)
                    .error(R.drawable.ic_placeholder_channel)
                    .into(binding.ivPreviewLogo)

            Glide.with(this)
                    .load(channel.streamIcon)
                    .thumbnail(0.1f)
                    .override(60, 45)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .dontAnimate()
                    .placeholder(R.drawable.ic_placeholder_channel)
                    .error(R.drawable.ic_placeholder_channel)
                    .into(binding.ivChannelLogo)
        } else {
            clearChannelLogo(binding.ivPreviewLogo)
            clearChannelLogo(binding.ivChannelLogo)
        }

        // Update channel number and name
        // Match by id: the focused row and the list can hold different instances of the channel.
        val channelIndex = viewModel.filteredChannels.value
            ?.indexOfFirst { it.channelId == channel.channelId }
            ?.takeIf { it >= 0 }
            ?.plus(1)
        binding.tvChannelNumber.visibility = if (channelIndex != null) View.VISIBLE else View.GONE
        binding.tvChannelNumber.text = channelIndex?.toString().orEmpty()
        binding.tvChannelName.text = channel.name
        focusedOrCurrentChannel = channel
        showFocusedQuality()
        updateQuickActionsState(channel)

        // Load EPG for focused channel
        viewModel.loadEpgForChannel(channel)

        // Ensure preview container is visible
        if (overlayVisible) {
            binding.miniPreviewContainer.visibility = View.VISIBLE
        }

        // Start video preview for this channel with debouncing
        startVideoPreview(channel)
    }

    /**
     * Safely update the adapter with a new list and current channel ID. Waits if RecyclerView is
     * computing layout to prevent view hierarchy crashes. Uses debouncing to avoid rapid updates.
     */
    private fun safelyUpdateAdapter(list: List<ChannelEntity>?, channelId: String?) {
        // Cancel any pending update
        pendingAdapterUpdate?.let { adapterUpdateHandler.removeCallbacks(it) }

        // Create new update runnable
        pendingAdapterUpdate = Runnable {
            // Wait if RecyclerView is computing layout
            val onCommitted = { if (openingFocusPending) postOpeningFocus() }
            if (binding.rvChannels.isComputingLayout) {
                binding.rvChannels.post {
                    if (!isDestroying && !isDestroyed && !isFinishing) {
                        channelAdapter.submitListWithCurrentChannel(list, channelId, onCommitted)
                    }
                }
            } else {
                channelAdapter.submitListWithCurrentChannel(list, channelId, onCommitted)
            }
            pendingAdapterUpdate = null
        }

        // Post with debounce delay
        pendingAdapterUpdate?.let { adapterUpdateHandler.postDelayed(it, ADAPTER_UPDATE_DELAY) }
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            viewModel.networkError.collect { error ->
                binding.networkErrorView.let { errorView ->
                    if (error != null) {
                        setLoadingOverlayVisible(false)
                        errorView.setListener(
                                object :
                                        com.mo.moplayer.ui.common.LoadingStateView.LoadingStateListener {
                                    override fun onRetryClicked() {
                                        viewModel.retry()
                                    }
                                }
                        )
                        errorView.hideSecondaryAction()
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

        viewModel.favoriteChannelIds.observe(this) { favoriteIds ->
            channelAdapter.setFavorites(favoriteIds)
            updateQuickActionsState(focusedOrCurrentChannel ?: currentChannel)
        }

        viewModel.channelNowEpg.observe(this) { epgMap ->
            channelAdapter.setEpgPrograms(epgMap)
        }

        viewModel.favoritesOnly.observe(this) { enabled ->
            updateFavoritesFilterUi(enabled == true)
        }

        viewModel.categories.observe(this) { categories ->
            groupAdapter.submitGroupList(categories, viewModel.categoryCounts.value.orEmpty())
        }

        viewModel.categoryChannelTotal.observe(this) { total ->
            binding.tvChannelCount.text = resources.getQuantityString(R.plurals.live_channel_count, total, total)
        }

        viewModel.categoryCounts.observe(this) { counts ->
            groupAdapter.submitGroupList(viewModel.categories.value.orEmpty(), counts)
        }

        viewModel.filteredChannels.observe(this) { channels ->
            // Use safe wrapper to prevent view hierarchy crashes during rapid updates
            safelyUpdateAdapter(channels, currentChannel?.channelId)

            val isFiltering = viewModel.favoritesOnly.value == true || !viewModel.searchQuery.value.isNullOrBlank()

            val showInlineFilterEmpty = viewModel.isLoading.value != true && channels.isEmpty() && isFiltering
            binding.tvChannelsFilterEmpty.visibility = if (showInlineFilterEmpty) View.VISIBLE else View.GONE
            binding.rvChannels.visibility = if (showInlineFilterEmpty) View.GONE else View.VISIBLE

            if (viewModel.isLoading.value != true && channels.isEmpty() && !isFiltering) {
                binding.networkErrorView.showEmpty(
                        title = getString(R.string.live_tv_empty_title),
                        message = getString(R.string.live_tv_empty_subtitle),
                        iconRes = R.drawable.ic_live_tv
                )
            } else if (binding.networkErrorView.getCurrentState() == com.mo.moplayer.ui.common.LoadingStateView.State.EMPTY) {
                binding.networkErrorView.hide()
            }

        }

        viewModel.currentChannel.observe(this) { channel ->
            if (currentChannel == null) channel?.let(::updateChannelInfo)
            safelyUpdateAdapter(viewModel.filteredChannels.value, currentChannel?.channelId)
        }

        viewModel.selectedCategory.observe(this) { categoryId ->
            groupAdapter.setSelectedGroupId(categoryId)

            val categoryName =
                    viewModel.categories.value?.find { it.categoryId == categoryId }?.name
                            ?: getString(R.string.all_categories)
            binding.tvCurrentCategory.text = categoryName
        }

        viewModel.isLoading.observe(this) { isLoading ->
            setLoadingOverlayVisible(isLoading)
        }

        // Observe EPG changes
        viewModel.currentEpg.observe(this) { epg -> updateEpgDisplay(epg, viewModel.nextEpg.value) }

        viewModel.nextEpg.observe(this) { nextEpg ->
            updateEpgDisplay(viewModel.currentEpg.value, nextEpg)
        }
    }

    private fun updateEpgDisplay(currentEpg: EpgEntity?, nextEpg: EpgEntity?) {
        // No guide data for this channel: hide the card instead of an empty "Now / Next" box.
        binding.epgCard.visibility = if (currentEpg == null && nextEpg == null) View.GONE else View.VISIBLE
        if (currentEpg != null) {
            // Update overlay panel
            binding.tvNowPlaying.text = currentEpg.title
            binding.tvNowTime.text = currentEpg.getTimeRangeString()
            binding.epgProgressBar.visibility = View.VISIBLE
            binding.epgProgressBar.progress = currentEpg.getProgressPercentage()

            // Update info bar
            binding.tvInfoBarNowPlaying.text = currentEpg.title
        } else {
            binding.tvNowPlaying.text = getString(R.string.live_tv_no_epg)
            binding.tvNowTime.text = ""
            binding.epgProgressBar.visibility = View.GONE
            binding.tvInfoBarNowPlaying.text = ""
        }

        binding.nextDivider.isVisible = currentEpg != null && nextEpg != null
        binding.nextHeader.isVisible = nextEpg != null
        binding.nextLine.isVisible = nextEpg != null
        if (nextEpg != null) {
            binding.tvNextProgram.text = nextEpg.title
            binding.tvNextTime.text = nextEpg.getStartTimeFormatted()
        } else {
            binding.tvNextProgram.text = ""
            binding.tvNextTime.text = ""
        }
    }

    private fun playChannel(channel: ChannelEntity) {
        if (isFinishing || isDestroying || isDestroyed || fullPlayerOpen) return
        val selectedMedia3 = preferMedia3 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            (channel.streamUrl.startsWith("http://", true) || channel.streamUrl.startsWith("https://", true) ||
                channel.streamUrl.startsWith("rtsp://", true))
        if (useExternalPlayer || channelNeedsMedia3(channel) || selectedMedia3) {
            openInFullPlayer(channel)
            return
        }
        try {
            if (channel.channelId != currentChannel?.channelId) {
                retryCount = 0
                retryScheduled = false
                LivePlaybackRetryPolicy.reset()
            }
            retryScheduled = false
            val requestToken = ++activePlayRequestToken
            activePlaybackToken = requestToken
            channelSwitchCount++
            lastChannelSwitchStartedAtMs = SystemClock.uptimeMillis()
            currentChannel = channel
            binding.tvInfoBarQuality.isVisible = false
            updateChannelInfo(channel)
            safelyUpdateAdapter(viewModel.filteredChannels.value, channel.channelId)
            setLoadingOverlayVisible(true)
            // The idle card ("Press OK to open the channel browser") is only for an empty screen;
            // while a channel opens the loading spinner is shown instead.
            binding.liveIdleBackdrop.visibility = View.GONE
            hasStartedPlayback = false
            binding.networkErrorView.hide()

            // Stop and clear preview to avoid conflicts
            clearPreviewSurface()

            // Stop any existing playback off the main thread
            cancelPendingZapPlay()
            stopMainPlayerAsync(releaseLibVlc = false)

            if (libVLC == null) {
                initVLC()
            }

            // Check if LibVLC is still null after init (failed to initialize)
            val activeVlc = libVLC
            if (activeVlc == null) {
                setLoadingOverlayVisible(false)
                android.widget.Toast.makeText(
                                this,
                                getString(R.string.player_not_available_restart),
                                android.widget.Toast.LENGTH_LONG
                        )
                        .show()
                return
            }

            val player = mediaPlayer ?: createAndBindMainPlayer(activeVlc)
            val media = Media(activeVlc, Uri.parse(livePlaybackUrlForAttempt(channel)))

            // Enable hardware decoding for 4K/8K support with fallback
            media.setHWDecoderEnabled(vlcHardwareAccelerationEnabled, false)

            val isEmulator = isRunningOnEmulator()
            // Dynamic thread count for 4K/8K performance
            val cpuCores = Runtime.getRuntime().availableProcessors()
            val dynamicThreads = adaptiveDecoderThreads(cpuCores, isEmulator)

            // Use adaptive buffering based on network type for smooth 4K/8K streaming
            val adaptiveBuffer = getAdaptiveBufferMs()
            val cachingMs = stableLiveCachingMs(adaptiveBuffer, isEmulator)
            media.addOption(":network-caching=$cachingMs")
            media.addOption(":live-caching=$cachingMs")
            media.addOption(":file-caching=$cachingMs")

            media.addOption(":avcodec-fast")
            if (vlcHardwareAccelerationEnabled) {
                media.addOption(":avcodec-hw=any") // Use hardware decoder when available
            }
            media.addOption(":avcodec-threads=$dynamicThreads")

            val (skipFrame, skipIdct) = playbackSkipOptions()
            media.addOption(":avcodec-skip-frame=$skipFrame")
            media.addOption(":avcodec-skip-idct=$skipIdct")

            // Enhanced live stream options for smoother 4K/8K playback
            media.addOption(":clock-jitter=0") // Tolerant clock jitter
            media.addOption(":clock-synchro=0") // Tolerant sync for IPTV
            media.addOption(":no-audio-time-stretch") // Avoid audio pitch issues
            media.addOption(":http-reconnect") // Auto reconnect on HTTP streams
            media.addOption(":prefetch-buffer-size=${prefetchBufferBytes(isEmulator)}")

            attachMainViewsIfNeeded()
            if (requestToken != activePlayRequestToken) {
                media.release()
                return
            }
            player.media = media
            media.release()
            placeLiveVideo()
            player.play()
            scheduleLiveOpenTimeout(requestToken)
        } catch (e: Exception) {
            e.printStackTrace()
            setLoadingOverlayVisible(false)
            showError(getString(R.string.error_stream_failed))
        }
    }

    private fun primaryLivePlaybackUrl(channel: ChannelEntity): String =
            livePlaybackUrl(channel.streamUrl, attempt = 0)

    private fun livePlaybackUrlForAttempt(channel: ChannelEntity): String =
            livePlaybackUrl(channel.streamUrl, attempt = retryCount)

    /**
     * Live TV plays through LibVLC, which gets channels as MPEG-TS and never retries them as
     * HLS: its HLS module aborts the app on playlist refresh gaps (see LiveStreamRouting).
     */
    @Suppress("UNUSED_PARAMETER")
    private fun livePlaybackUrl(url: String, attempt: Int): String =
            LiveStreamRouting.forLibVlc(url, liveAllowedFormats)

    /** Live HLS that cannot become MPEG-TS; it plays in the full player on Media3 instead. */
    private fun channelNeedsMedia3(channel: ChannelEntity): Boolean =
        LiveStreamRouting.needsMedia3(channel.streamUrl, liveAllowedFormats)

    private fun openInFullPlayer(
        channel: ChannelEntity,
        url: String = channel.streamUrl,
        forceMedia3: Boolean = false
    ) {
        if (fullPlayerOpen) return
        fullPlayerOpen = true
        // Invalidate native callbacks before handing the stream to the full-screen player.
        activePlaybackToken = ++activePlayRequestToken
        cancelLiveOpenTimeout()
        handler.removeCallbacks(rebufferShowRunnable)
        hasStartedPlayback = false
        currentChannel = null
        showFocusedQuality()
        binding.liveVideoFrame.isVisible = false
        stopMainPlayerAsync(releaseLibVlc = false)
        setLoadingOverlayVisible(false)
        fullPlayer.launch(Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_STREAM_URL, url)
            putExtra(PlayerActivity.EXTRA_LIVE_HLS_FALLBACK, forceMedia3)
            putExtra(PlayerActivity.EXTRA_TITLE, channel.name)
            putExtra(PlayerActivity.EXTRA_TYPE, "CHANNEL")
            putExtra(PlayerActivity.EXTRA_CONTENT_ID, channel.channelId)
            putExtra(PlayerActivity.EXTRA_POSTER_URL, channel.streamIcon)
        })
    }

    private fun updateChannelInfo(channel: ChannelEntity) {
        val channelIndex = viewModel.currentChannelIndex.value?.plus(1) ?: 1
        focusedOrCurrentChannel = channel
        showFocusedQuality()
        updateQuickActionsState(channel)

        // Update overlay panel info
        binding.tvChannelNumber.text = channelIndex.toString()
        binding.tvChannelName.text = channel.name
        binding.tvNowPlaying.text = "" // EPG info would go here

        // Update info bar (when overlay is hidden)
        binding.tvInfoBarNumber.text = channelIndex.toString()
        binding.tvInfoBarName.text = channel.name
        binding.tvInfoBarNowPlaying.text = "" // EPG info would go here

        // Load channel logo for both overlay and info bar with optimizations
        if (!channel.streamIcon.isNullOrEmpty()) {
            Glide.with(this)
                    .load(channel.streamIcon)
                    .thumbnail(0.1f)
                    .override(60, 45)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .dontAnimate()
                    .placeholder(R.drawable.ic_placeholder_channel)
                    .error(R.drawable.ic_placeholder_channel)
                    .into(binding.ivChannelLogo)

            Glide.with(this)
                    .load(channel.streamIcon)
                    .thumbnail(0.1f)
                    .override(90, 70)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .dontAnimate()
                    .placeholder(R.drawable.ic_placeholder_channel)
                    .error(R.drawable.ic_placeholder_channel)
                    .into(binding.ivInfoBarLogo)

            Glide.with(this)
                    .load(channel.streamIcon)
                    .thumbnail(0.1f)
                    .override(240, 136)
                    .fitCenter()
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .dontAnimate()
                    .placeholder(R.drawable.ic_placeholder_channel)
                    .error(R.drawable.ic_placeholder_channel)
                    .into(binding.ivPreviewLogo)
        } else {
            clearChannelLogo(binding.ivChannelLogo)
            clearChannelLogo(binding.ivInfoBarLogo)
            clearChannelLogo(binding.ivPreviewLogo)
        }
    }

    private fun showHint() {
        binding.tvHint.visibility = View.VISIBLE
        handler.postDelayed({ binding.tvHint.visibility = View.GONE }, 3000)
    }

    private fun showContextMenu(channel: ChannelEntity) {
        lifecycleScope.launch {
            val server = repository.getActiveServerSync() ?: return@launch
            val isFav = repository.isFavorite(server.id, channel.channelId).first()
            val (current, next) = viewModel.getEpgForChannel(channel)
            val details = buildLiveChannelMenuDetails(current, next)

            val extras =
                    Bundle().apply {
                        putString(
                                com.mo.moplayer.ui.player.PlayerActivity.EXTRA_TYPE,
                                "CHANNEL"
                        )
                        putString(
                                com.mo.moplayer.ui.player.PlayerActivity.EXTRA_CONTENT_ID,
                                channel.channelId
                        )
                        putString(
                                com.mo.moplayer.ui.player.PlayerActivity.EXTRA_POSTER_URL,
                                channel.streamIcon
                        )
                    }

            ContentMenuHelper(this@LiveTvActivity)
                    .showContentMenu(
                            title = channel.name,
                            thumbnailUrl = channel.streamIcon,
                            isFavorite = isFav,
                            details = details,
                            onPlay = {
                                tune(viewModel.selectChannel(channel))
                            },
                            onToggleFavorite = {
                                lifecycleScope.launch {
                                    repository.toggleFavorite(
                                            serverId = server.id,
                                            contentId = channel.channelId,
                                            contentType = "channel",
                                            name = channel.name,
                                            iconUrl = channel.streamIcon
                                    )
                                }
                            },
                            onInfo = {
                                val msg =
                                        buildString {
                                            append(channel.name)
                                            current?.let {
                                                append("\n\n")
                                                append(it.title)
                                                append("\n")
                                                append(it.getTimeRangeString())
                                            }
                                        }
                                Toast.makeText(this@LiveTvActivity, msg, Toast.LENGTH_LONG).show()
                            },
                            onChoosePlayer = {
                                PlayerLauncher.showPlayerSelectionDialog(
                                        this@LiveTvActivity,
                                        playerPreferences,
                                        channel.streamUrl,
                                        channel.name,
                                        extras
                                )
                            }
                    )
        }
    }

    private fun buildLiveChannelMenuDetails(
            current: EpgEntity?,
            next: EpgEntity?
    ): ContentMenuDetails? {
        if (current == null && next == null) return null
        val sb = StringBuilder()
        current?.let {
            sb.appendLine(it.title)
            sb.appendLine(it.getTimeRangeString())
            val desc = it.description?.trim().orEmpty()
            if (desc.isNotEmpty()) {
                sb.appendLine(if (desc.length > 280) desc.take(277) + "…" else desc)
            }
        }
        next?.let {
            if (sb.isNotEmpty()) sb.appendLine()
            sb.appendLine("→ ${it.title}")
            sb.append(it.getStartTimeFormatted())
        }
        val text = sb.toString().trim()
        return if (text.isEmpty()) null else ContentMenuDetails(description = text)
    }

    private fun toggleOverlay() {
        if (overlayVisible) {
            hideOverlay()
        } else {
            showOverlay()
        }
    }

    private fun isOverlayInteractive(): Boolean =
            overlayVisible || binding.fullScreenOverlay.visibility == View.VISIBLE

    private fun canFocusBrowser(): Boolean =
        overlayVisible && isSurfaceReadyForMain && !fullPlayerOpen && !isFinishing && !isDestroying && !isDestroyed

    private val openingFocusRunnable = Runnable { focusOpeningTarget() }

    private fun postOpeningFocus(delayMs: Long = 0) {
        handler.removeCallbacks(openingFocusRunnable)
        handler.postDelayed(openingFocusRunnable, delayMs)
    }

    /** Resize the original surface in root coordinates, without detaching VLC or re-opening the URL. */
    private fun placeLiveVideo() {
        val frame = binding.liveVideoFrame
        val channel = currentChannel ?: return
        val rect = Rect()
        if (overlayVisible) {
            val dock = binding.miniPreviewContainer
            if (dock.width == 0 || dock.height == 0 || !dock.isShown) return
            dock.getDrawingRect(rect)
            binding.root.offsetDescendantRectToMyCoords(dock, rect)
        }
        val lp = frame.layoutParams as FrameLayout.LayoutParams
        val width = if (overlayVisible) rect.width() else ViewGroup.LayoutParams.MATCH_PARENT
        val height = if (overlayVisible) rect.height() else ViewGroup.LayoutParams.MATCH_PARENT
        if (lp.width != width || lp.height != height || lp.leftMargin != rect.left || lp.topMargin != rect.top) {
            lp.width = width
            lp.height = height
            // The rect is in physical root coordinates, also on Arabic layouts.
            lp.gravity = Gravity.TOP or Gravity.LEFT
            lp.setMargins(rect.left, rect.top, 0, 0)
            frame.layoutParams = lp
        }
        binding.dockedChannelName.isVisible = overlayVisible && hasStartedPlayback
        if (overlayVisible) binding.dockedChannelName.text = getString(R.string.badge_live) + "  ·  " + channel.name
        frame.isVisible = true
    }

    private fun showOverlay(fromBack: Boolean = false) {
        if (isFinishing || isDestroying || isDestroyed) return
        browseAfterBack = fromBack
        overlayVisible = true
        binding.fullScreenOverlay.clearAnimation()
        binding.darkOverlay.clearAnimation()
        binding.tvHint.visibility = View.GONE
        // The glass panels are translucent; never let the idle card show through them.
        binding.liveIdleBackdrop.visibility = View.GONE
        binding.channelInfoBar.visibility = View.GONE

        binding.darkOverlay.visibility = View.VISIBLE
        binding.fullScreenOverlay.visibility = View.VISIBLE
        if (currentChannel != null) {
            binding.fullScreenOverlay.doOnPreDraw { if (overlayVisible) placeLiveVideo() }
        } else if (performanceTier != DevicePerformance.Tier.LOW) {
            binding.darkOverlay.startAnimation(fadeInAnimation)
            binding.fullScreenOverlay.startAnimation(slideInAnimation)
        }

        // The preview frame is always shown (video when allowed, otherwise the channel logo).
        binding.miniPreviewContainer.visibility = View.VISIBLE
        binding.miniPreviewVlcLayout.visibility = if (isPreviewEnabled) View.VISIBLE else View.GONE

        // OK must start the highlighted channel, so the current (or first) channel takes focus;
        // Left opens the categories. Focusing an empty, not yet laid out list sent focus to the
        // header's layout button, where OK did nothing.
        openingFocusPending = true
        openingFocusAttempts = 0
        postOpeningFocus()

        resetOverlayTimeout()
    }

    /** Retried after each list commit until a channel row really holds focus. */
    private fun focusOpeningTarget() {
        if (!canFocusBrowser() || !openingFocusPending) return
        val count = channelAdapter.itemCount
        if (count == 0) {
            if (viewModel.isLoading.value != true && binding.rvGroups.adapter?.itemCount != 0) {
                focusSelectedGroup()
            }
            return
        }
        val targetId = viewModel.currentChannel.value?.channelId
        val index = channelAdapter.currentList.indexOfFirst { it.channel.channelId == targetId }.coerceAtLeast(0)
        binding.rvChannels.scrollToPosition(index)
        if (binding.rvChannels.isInTouchMode || focusRecyclerChild(binding.rvChannels, index, R.id.channelContainer)) {
            openingFocusPending = false
        } else if (++openingFocusAttempts < 24) {
            postOpeningFocus(delayMs = 48)
        }
    }

    private fun hideOverlay() {
        if (!overlayVisible) return
        overlayVisible = false
        browseAfterBack = false
        openingFocusPending = false
        handler.removeCallbacks(openingFocusRunnable)
        handler.removeCallbacks(hideOverlayRunnable)

        // Stop and clear preview completely to prevent stuck preview
        clearPreviewSurface()

        // Ensure preview container is hidden immediately
        binding.miniPreviewContainer.visibility = View.GONE

        if (currentChannel != null) placeLiveVideo()
        if (currentChannel != null || performanceTier == DevicePerformance.Tier.LOW) {
            binding.fullScreenOverlay.clearAnimation()
            binding.darkOverlay.clearAnimation()
            binding.fullScreenOverlay.visibility = View.GONE
            binding.darkOverlay.visibility = View.GONE
        } else {
            binding.fullScreenOverlay.startAnimation(slideOutAnimation)
            binding.darkOverlay.startAnimation(fadeOutAnimation)
        }
        if (!hasStartedPlayback && binding.loadingOverlay.visibility != View.VISIBLE) {
            binding.liveIdleBackdrop.visibility = View.VISIBLE
        }
        binding.root.requestFocus()
    }

    private fun focusRecyclerChild(
        recyclerView: androidx.recyclerview.widget.RecyclerView,
        position: Int,
        focusableChildId: Int
    ): Boolean {
        if (!canFocusBrowser()) return false
        val holder = recyclerView.findViewHolderForAdapterPosition(position)
        val target = holder?.itemView?.findViewById<View>(focusableChildId) ?: holder?.itemView
        return if (target != null && target.isShown && target.isFocusable) {
            target.requestFocus()
        } else {
            recyclerView.requestFocus()
            false
        }
    }

    private fun returnToChannelList(): Boolean {
        val rows = channelAdapter.currentList
        val last = focusedOrCurrentChannel?.channelId
        val current = viewModel.currentChannel.value?.channelId
        val position = rows.indexOfFirst { it.channel.channelId == last }.takeIf { it >= 0 }
            ?: rows.indexOfFirst { it.channel.channelId == current }.takeIf { it >= 0 }
            ?: rows.indexOfFirst { !isChannelDivider(it.channel.name) }.coerceAtLeast(0)
        return focusChannelAt(position)
    }

    private fun focusChannelAt(position: Int): Boolean {
        if (channelAdapter.itemCount <= 0) return false
        val safePosition = position.coerceIn(0, channelAdapter.itemCount - 1)

        binding.rvChannels.scrollToPosition(safePosition)
        if (focusRecyclerChild(binding.rvChannels, safePosition, R.id.channelContainer)) {
            return true
        }

        binding.rvChannels.post {
            if (!focusRecyclerChild(binding.rvChannels, safePosition, R.id.channelContainer)) {
                binding.rvChannels.postDelayed(
                        { focusRecyclerChild(binding.rvChannels, safePosition, R.id.channelContainer) },
                        80
                )
            }
        }
        return true
    }

    private fun focusSelectedGroup(): Boolean {
        if (!canFocusBrowser() || groupAdapter.itemCount == 0) return false
        val selectedCategoryId = viewModel.selectedCategory.value
        val categoryIndex =
                if (selectedCategoryId == null) {
                    0
                } else {
                    viewModel.categories.value
                            ?.indexOfFirst { it.categoryId == selectedCategoryId }
                            ?.takeIf { it >= 0 }
                            ?: 0
                }

        binding.rvGroups.scrollToPosition(categoryIndex)
        if (focusRecyclerChild(binding.rvGroups, categoryIndex, R.id.groupContainer)) {
            return true
        }

        binding.rvGroups.post {
            focusRecyclerChild(binding.rvGroups, categoryIndex, R.id.groupContainer)
        }
        return true
    }

    private fun isFocusInside(parent: ViewGroup): Boolean {
        var view: View? = currentFocus ?: return false
        while (view != null) {
            if (view == parent) return true
            view = view.parent as? View
        }
        return false
    }

    private fun focusedChannelPosition(): Int {
        val focused = currentFocus ?: return androidx.recyclerview.widget.RecyclerView.NO_POSITION
        return binding.rvChannels.findContainingViewHolder(focused)?.bindingAdapterPosition
                ?: androidx.recyclerview.widget.RecyclerView.NO_POSITION
    }

    private fun selectChannelAt(position: Int): Boolean {
        val channel = channelAdapter.currentList.getOrNull(position)?.channel ?: return false

        tune(viewModel.selectChannel(channel))
        return true
    }

    private fun tune(channel: ChannelEntity, debounce: Boolean = false) {
        val resumeDock = overlayVisible && hasStartedPlayback && channel.channelId == currentChannel?.channelId &&
            mediaPlayer?.isPlaying == true && !retryScheduled
        hideOverlay()
        cancelPendingZapPlay()
        if (resumeDock) {
            updateChannelInfo(channel)
            return
        }
        retryScheduled = false
        if (debounce) scheduleZapPlay(channel) else playChannel(channel)
    }

    private fun selectFocusedChannel(): Boolean {
        if (!isFocusInside(binding.rvChannels)) return false
        val channels = viewModel.filteredChannels.value.orEmpty()
        if (channels.isEmpty()) return false

        val position =
                focusedChannelPosition()
                        .takeIf { it in channels.indices }
                        ?: (viewModel.filteredChannelIndex.value ?: 0).coerceIn(0, channels.lastIndex)
        return selectChannelAt(position)
    }

    private fun resetOverlayTimeout() {
        handler.removeCallbacks(hideOverlayRunnable)
        // Only hide the browser over a playing channel; with nothing playing, hiding it would
        // leave the viewer on an empty screen in the middle of choosing a channel.
        if (overlayVisible && !browseAfterBack && overlayAutoHideEnabled && hasStartedPlayback) {
            handler.postDelayed(hideOverlayRunnable, OVERLAY_TIMEOUT)
        }
    }

    /** Toggle auto-hide for the overlay (can be called from settings or menu) */
    fun setOverlayAutoHide(enabled: Boolean) {
        overlayAutoHideEnabled = enabled
        if (!enabled) {
            handler.removeCallbacks(hideOverlayRunnable)
        } else if (overlayVisible) {
            resetOverlayTimeout()
        }
    }

    private val hideOverlayRunnable = Runnable { hideOverlay() }

    private fun startClockUpdate() {
        handler.removeCallbacks(clockRunnable)
        handler.post(clockRunnable)
    }

    private fun stopClockUpdate() {
        handler.removeCallbacks(clockRunnable)
    }

    private val clockRunnable =
            object : Runnable {
                override fun run() {
                    val time = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date())
                    binding.tvClock.text = time
                    binding.tvInfoBarClock.text = time
                    // No seconds shown; update less frequently to reduce UI churn on TV devices.
                    handler.postDelayed(this, 30000)
                }
            }

    private fun handleChannelNumberInput(digit: Int) {
        channelInputBuffer.append(digit)
        binding.tvChannelInput.text = channelInputBuffer.toString()
        binding.channelInputContainer.visibility = View.VISIBLE

        // Cancel previous timeout
        channelInputTimeout?.let { handler.removeCallbacks(it) }

        // Set new timeout
        channelInputTimeout = Runnable {
            val channelNumber = channelInputBuffer.toString().toIntOrNull()
            if (channelNumber != null) {
                viewModel.selectChannelByNumber(channelNumber)?.let { tune(it) }
            }
            channelInputBuffer.clear()
            binding.channelInputContainer.visibility = View.GONE
        }
        channelInputTimeout?.let { handler.postDelayed(it, CHANNEL_INPUT_TIMEOUT) }
    }

    private fun launchGuide() {
        startActivity(Intent(this, com.mo.moplayer.ui.epg.EpgGuideActivity::class.java))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_PROG_GREEN -> {
                launchGuide()
                return true
            }
            KeyEvent.KEYCODE_SEARCH -> {
                if (isOverlayInteractive()) {
                    toggleChannelSearchBar()
                    return true
                }
            }
            KeyEvent.KEYCODE_MENU -> {
                if (isOverlayInteractive() && currentChannel != null) {
                    currentChannel?.let { channel -> showContextMenu(channel) }
                    return true
                } else {
                    startActivity(
                            Intent(this, com.mo.moplayer.ui.settings.SettingsActivity::class.java)
                    )
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (!isOverlayInteractive()) {
                    toggleOverlay()
                    return true
                }
                resetOverlayTimeout()
                if (selectFocusedChannel()) return true
                // When overlay is visible, let the focused item handle the click
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (!isOverlayInteractive()) {
                    viewModel.adjacentChannel(-1)?.let { tune(it, debounce = true) }
                    showChannelInfoBriefly()
                    return true
                } else {
                    resetOverlayTimeout()
                    // Don't consume - let RecyclerView handle navigation
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!isOverlayInteractive()) {
                    viewModel.adjacentChannel(1)?.let { tune(it, debounce = true) }
                    showChannelInfoBriefly()
                    return true
                } else {
                    resetOverlayTimeout()
                    // Don't consume - let RecyclerView handle navigation
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (isOverlayInteractive()) {
                    resetOverlayTimeout()
                    val isRtl = binding.root.layoutDirection == View.LAYOUT_DIRECTION_RTL
                    val towardChannels = if (isRtl) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
                    val towardGroups = if (isRtl) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                    when {
                        keyCode == towardGroups && isFocusInside(binding.rvChannels) -> {
                            return focusSelectedGroup()
                        }
                        keyCode == towardGroups && isFocusInside(binding.channelActionsCard) -> {
                            val idx = focusedOrCurrentChannel?.let { ch ->
                                viewModel.filteredChannels.value?.indexOfFirst { it.channelId == ch.channelId }
                            }?.takeIf { it >= 0 } ?: 0
                            return focusChannelAt(idx)
                        }
                        keyCode == towardChannels && (isFocusInside(binding.rvGroups) || currentFocus?.id == R.id.btnOpenGuide) -> {
                            return returnToChannelList()
                        }
                        keyCode == towardChannels && isFocusInside(binding.rvChannels) -> {
                            return binding.btnQuickFavorite.requestFocus()
                        }
                    }
                    // Don't consume - let focus system handle panel navigation
                }
            }
            KeyEvent.KEYCODE_CHANNEL_UP -> {
                viewModel.adjacentChannel(-1)?.let { tune(it, debounce = true) }
                showChannelInfoBriefly()
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                viewModel.adjacentChannel(1)?.let { tune(it, debounce = true) }
                showChannelInfoBriefly()
                return true
            }
            // Number keys for direct channel input
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                if (binding.etChannelSearch.hasFocus()) {
                    resetOverlayTimeout()
                    return super.onKeyDown(keyCode, event)
                }
                val digit = keyCode - KeyEvent.KEYCODE_0
                handleChannelNumberInput(digit)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun handleBackNavigation() {
        if (!overlayVisible && (currentChannel != null || pendingZapPlay != null)) {
            cancelPendingZapPlay()
            showOverlay(fromBack = true)
            return
        }
        if (overlayVisible) {
            if (binding.searchBarContainer.visibility == View.VISIBLE) {
                clearOrCloseChannelSearch()
                return
            }
            if (binding.rvChannels.hasFocus() && focusSelectedGroup()) {
                openingFocusPending = false
                handler.removeCallbacks(openingFocusRunnable)
                return
            }
            if (!browseAfterBack && currentChannel != null) {
                hideOverlay()
                return
            }
        }
        super.handleBackNavigation()
    }

    private fun showChannelInfoBriefly() {
        binding.channelInfoBar.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfoBarRunnable)
        handler.postDelayed(hideInfoBarRunnable, 3000)
    }

    private val hideInfoBarRunnable = Runnable {
        if (!overlayVisible) {
            binding.channelInfoBar.visibility = View.GONE
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && isOverlayInteractive()) {
            if (event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) {
                openingFocusPending = false
                handler.removeCallbacks(openingFocusRunnable)
                // Switching from a pointer to a remote should land on a station, not the guide icon.
                if (binding.rvChannels.isInTouchMode && currentFocus == null && channelAdapter.itemCount > 0) {
                    binding.rvChannels.requestFocusFromTouch()
                    return returnToChannelList()
                }
            }
            val isRtl = binding.root.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val towardChannels = if (isRtl) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            val towardGroups = if (isRtl) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
            when (event.keyCode) {
                towardChannels -> {
                    if (isFocusInside(binding.rvGroups) || currentFocus?.id == R.id.btnOpenGuide) {
                        resetOverlayTimeout()
                        return returnToChannelList()
                    }
                    if (isFocusInside(binding.rvChannels)) {
                        resetOverlayTimeout()
                        return binding.btnQuickFavorite.requestFocus()
                    }
                }
                towardGroups -> {
                    if (isFocusInside(binding.rvChannels)) {
                        resetOverlayTimeout()
                        return focusSelectedGroup()
                    }
                    if (currentFocus?.id == R.id.btnQuickFavorite) {
                        resetOverlayTimeout()
                        val idx = focusedOrCurrentChannel?.let { ch ->
                            viewModel.filteredChannels.value?.indexOfFirst { it.channelId == ch.channelId }
                        }?.takeIf { it >= 0 } ?: 0
                        return focusChannelAt(idx)
                    }
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (currentFocus == null && channelAdapter.itemCount > 0) {
                        resetOverlayTimeout()
                        return selectChannelAt(
                                (viewModel.filteredChannelIndex.value ?: 0)
                                        .coerceAtLeast(0)
                        )
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        isSurfaceReadyForMain = true
        attachMainViewsIfNeeded()
        startClockUpdate()
        if (openingFocusPending) postOpeningFocus()
        if (resumeChannelOnForeground) {
            resumeChannelOnForeground = false
            currentChannel?.let { playChannel(it) }
        } else if (hasStartedPlayback && !retryScheduled) {
            mediaPlayer?.let(::monitorPlayback)
        }
    }

    override fun onPause() {
        super.onPause()
        isSurfaceReadyForMain = false
        handler.removeCallbacks(openingFocusRunnable)
        handler.removeCallbacks(hideOverlayRunnable)
        stopClockUpdate()
        stopContinuityCheck()
        stopVideoPreview()
        if (isFinishing) {
            mediaPlayer?.pause()
        }
    }

    override fun onStop() {
        super.onStop()
        stopVideoPreview()
        cancelLiveOpenTimeout()
        cancelPendingZapPlay()
        if (isFinishing) {
            resumeChannelOnForeground = false
            activePlaybackToken++
            stopMainPlayerAsync(releaseLibVlc = false)
        } else {
            resumeChannelOnForeground = currentChannel != null && !fullPlayerOpen
            if (resumeChannelOnForeground) {
                activePlaybackToken++
                hasStartedPlayback = false
                stopMainPlayerAsync(releaseLibVlc = false)
            }
        }
    }

    private fun releasePreviewPlayer() {
        stopPreviewPlayerAsync(releaseLibVlc = true)
        previewChannel = null
    }

    override fun onDestroy() {
        isDestroying = true
        openingFocusPending = false
        cancelLiveOpenTimeout()
        cancelPendingZapPlay()
        handler.removeCallbacksAndMessages(null)
        previewDelayHandler.removeCallbacksAndMessages(null)
        adapterUpdateHandler.removeCallbacksAndMessages(null)
        channelInputTimeout?.let { handler.removeCallbacks(it) }

        stopMainPlayerAsync(releaseLibVlc = true)
        stopPreviewPlayerAsync(releaseLibVlc = true)
        previewChannel = null
        binding.rvChannels.adapter = null
        binding.rvGroups.adapter = null
        super.onDestroy()

        android.util.Log.i(
                "LiveTvPerf",
                "session_end switches=$channelSwitchCount decoder_fallbacks=$decoderFallbackCount"
        )
    }

    private fun setupSearchAndQuickActions() {
        binding.btnOpenGuide.setOnClickListener { launchGuide() }
        binding.btnFilterFavorites.setOnClickListener {
            viewModel.toggleFavoritesOnly()
            resetOverlayTimeout()
        }
        binding.btnSearchChannels.setOnClickListener {
            toggleChannelSearchBar()
        }
        binding.btnClearChannelSearch.setOnClickListener {
            clearOrCloseChannelSearch()
        }
        binding.etChannelSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                viewModel.searchChannels(s?.toString().orEmpty())
                resetOverlayTimeout()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.etChannelSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                hideSoftKeyboard()
                if (channelAdapter.itemCount > 0) {
                    focusChannelAt(0)
                }
                true
            } else {
                false
            }
        }

        binding.btnQuickFavorite.setOnClickListener {
            val target = focusedOrCurrentChannel ?: currentChannel
            viewModel.toggleFavorite(target)
            resetOverlayTimeout()
        }
        binding.btnQuickCatchup.setOnClickListener {
            openArchiveForChannel(focusedOrCurrentChannel ?: currentChannel)
        }
        binding.btnQuickGuide.setOnClickListener { launchGuide() }
        binding.btnQuickOptions.setOnClickListener {
            (focusedOrCurrentChannel ?: currentChannel)?.let(::showContextMenu)
        }
        updateQuickActionsFocusIds(catchupVisible = false)
    }

    private fun toggleChannelSearchBar() {
        val opening = binding.searchBarContainer.visibility != View.VISIBLE
        if (opening) {
            binding.searchBarContainer.visibility = View.VISIBLE
            binding.etChannelSearch.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(binding.etChannelSearch, InputMethodManager.SHOW_IMPLICIT)
        } else {
            clearOrCloseChannelSearch()
        }
        resetOverlayTimeout()
    }

    private fun clearOrCloseChannelSearch() {
        if (!binding.etChannelSearch.text.isNullOrEmpty()) {
            binding.etChannelSearch.setText("")
        } else {
            binding.searchBarContainer.visibility = View.GONE
            hideSoftKeyboard()
            if (channelAdapter.itemCount > 0) {
                focusChannelAt(0)
            } else {
                binding.btnSearchChannels.requestFocus()
            }
        }
        resetOverlayTimeout()
    }

    private fun hideSoftKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.etChannelSearch.windowToken, 0)
    }

    private fun updateFavoritesFilterUi(favoritesOnly: Boolean) {
        val accent = themeManager.currentAccentColor.value
        val appearance = themeManager.appearance.value
        binding.btnFilterFavorites.setImageResource(
            if (favoritesOnly) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_border
        )
        val tintColor = if (favoritesOnly) {
            accent
        } else {
            ContextCompat.getColor(this, R.color.liquid_text_secondary)
        }
        ImageViewCompat.setImageTintList(binding.btnFilterFavorites, ColorStateList.valueOf(tintColor))
        binding.btnFilterFavorites.background = FocusStyleHelper.createLivingControl(this, accent, appearance)
    }

    private fun updateQuickActionsState(channel: ChannelEntity?) {
        val accent = themeManager.currentAccentColor.value
        val isFav = channel != null && viewModel.favoriteChannelIds.value.orEmpty().contains(channel.channelId)
        binding.ivQuickFavoriteIcon.setImageResource(
            if (isFav) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_border
        )
        val favTint = if (isFav) accent else ContextCompat.getColor(this, R.color.liquid_text_primary)
        ImageViewCompat.setImageTintList(binding.ivQuickFavoriteIcon, ColorStateList.valueOf(favTint))
        binding.tvQuickFavoriteLabel.setText(
            if (isFav) R.string.live_tv_action_favorited else R.string.live_tv_action_favorite
        )

        val archiveDays = channel?.tvArchiveDuration ?: 0
        val hasArchive = channel?.tvArchive == true && archiveDays > 0
        binding.btnQuickCatchup.visibility = if (hasArchive) View.VISIBLE else View.GONE
        binding.tvArchiveBadge.visibility = if (hasArchive) View.VISIBLE else View.GONE
        if (hasArchive) {
            binding.tvArchiveBadge.text = getString(R.string.live_tv_catchup_supported, archiveDays)
            binding.tvArchiveBadge.background = FocusStyleHelper.createBadgePill(
                accentColor = accent,
                fillAlpha = 42,
                strokeAlpha = 140,
                cornerRadiusDp = 8f,
                density = resources.displayMetrics.density
            )
            binding.tvArchiveBadge.setTextColor(accent)
        }
        updateQuickActionsFocusIds(hasArchive)
    }

    private fun updateQuickActionsFocusIds(catchupVisible: Boolean) {
        val rtl = binding.root.layoutDirection == View.LAYOUT_DIRECTION_RTL
        if (rtl) {
            binding.btnQuickFavorite.nextFocusLeftId = if (catchupVisible) R.id.btnQuickCatchup else R.id.btnQuickGuide
            binding.btnQuickFavorite.nextFocusRightId = R.id.btnSearchChannels
            binding.btnQuickGuide.nextFocusRightId = if (catchupVisible) R.id.btnQuickCatchup else R.id.btnQuickFavorite
            binding.btnQuickGuide.nextFocusLeftId = R.id.btnQuickOptions
        } else {
            binding.btnQuickFavorite.nextFocusLeftId = R.id.btnSearchChannels
            binding.btnQuickFavorite.nextFocusRightId = if (catchupVisible) R.id.btnQuickCatchup else R.id.btnQuickGuide
            binding.btnQuickGuide.nextFocusLeftId = if (catchupVisible) R.id.btnQuickCatchup else R.id.btnQuickFavorite
            binding.btnQuickGuide.nextFocusRightId = R.id.btnQuickOptions
        }
    }

    private fun openArchiveForChannel(channel: ChannelEntity?) {
        if (channel == null || !channel.tvArchive || channel.tvArchiveDuration <= 0) {
            Toast.makeText(this, R.string.live_tv_archive_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(
            Intent(this, ArchiveActivity::class.java).apply {
                putExtra(ArchiveActivity.EXTRA_CHANNEL_ID, channel.channelId)
                putExtra(ArchiveActivity.EXTRA_CHANNEL_NAME, channel.name)
                putExtra(ArchiveActivity.EXTRA_CHANNEL_LOGO, channel.streamIcon)
                putExtra(ArchiveActivity.EXTRA_STREAM_ID, channel.streamId)
                putExtra(ArchiveActivity.EXTRA_ARCHIVE_DURATION, channel.tvArchiveDuration)
            }
        )
    }

    private fun showLiveStreamDiagnostics() {
        val network = getString(
            if (isNetworkAvailable()) R.string.stream_network_connected else R.string.stream_network_offline
        )
        val engine = if (libVLC != null) "LibVLC" else getString(R.string.stream_engine_not_started)
        val stream = getString(R.string.stream_kind_live)
        val message = buildList {
            add(getString(R.string.stream_diagnostic_network, network))
            add(getString(R.string.stream_diagnostic_engine, engine))
            add(getString(R.string.stream_diagnostic_source, stream))
            add(getString(R.string.stream_diagnostic_retries, retryCount))
            add(getString(R.string.stream_diagnostic_buffer, vlcBufferMs))
        }.joinToString("\n")
        android.app.AlertDialog.Builder(this, R.style.AlertDialogTheme)
            .setTitle(R.string.stream_diagnostics)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    override fun onAppearanceChanged(appearance: ClassicAppearance) {
        super.onAppearanceChanged(appearance)
        applyLivePanelsTheme(themeManager.currentAccentColor.value, appearance)
    }

    override fun applyThemeToViews(color: Int) {
        super.applyThemeToViews(color)
        applyLivePanelsTheme(color, themeManager.appearance.value)
    }

    private fun applyLivePanelsTheme(color: Int, appearance: ClassicAppearance) {
        val panelBg = FocusStyleHelper.createPanelSurface(this, color, appearance)
        binding.leftPanel.background = panelBg
        binding.centerPanel.background = FocusStyleHelper.createPanelSurface(this, color, appearance)
        binding.previewPanel.background = FocusStyleHelper.createPanelSurface(this, color, appearance)
        binding.channelInfoBar.background = FocusStyleHelper.createPanelSurface(this, color, appearance, 14f)
        binding.searchBarContainer.background = FocusStyleHelper.createCardSurface(this, color, appearance, 10f)

        listOf(binding.channelInfoCard, binding.epgCard, binding.channelActionsCard).forEach { card ->
            card.setCardBackgroundColor(Color.TRANSPARENT)
            card.cardElevation = 0f
            card.getChildAt(0)?.background = FocusStyleHelper.createCardSurface(this, color, appearance, 12f)
        }

        binding.centerAccentBar.setBackgroundColor(color)
        binding.tvChannelCount.background = FocusStyleHelper.createBadgePill(
            accentColor = color,
            fillAlpha = 38,
            strokeAlpha = 110,
            cornerRadiusDp = 8f,
            density = resources.displayMetrics.density
        )
        binding.tvChannelCount.setTextColor(ColorUtils.blendARGB(Color.WHITE, color, 0.35f))

        updateFavoritesFilterUi(viewModel.favoritesOnly.value == true)
        updateQuickActionsState(focusedOrCurrentChannel ?: currentChannel)

        if (::groupAdapter.isInitialized) {
            groupAdapter.updateTheme(color, appearance)
        }
        if (::channelAdapter.isInitialized) {
            channelAdapter.updateAppearance(appearance)
            channelAdapter.updateThemeColor(color)
        }
    }
}
