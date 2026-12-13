package com.mo.moplayer.ui.player.engine

import android.content.Context
import android.net.Uri
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import com.mo.moplayer.R
import com.mo.moplayer.util.DevicePerformance
import com.mo.moplayer.util.DisplayScale
import com.mo.moplayer.util.VlcTeardownExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

/**
 * LibVLC engine — fallback for exotic streams that ExoPlayer cannot handle.
 *
 * Preserves the existing multi-strategy init, retry, and HW-acceleration logic
 * from the original PlayerActivity so nothing is lost.
 */
class VlcPlayerEngine(
    context: Context,
    private val isLive: Boolean,
    private val hardwareAccelerationEnabled: Boolean = true,
    private val bufferMs: Int = 2000,
    private val playbackProfile: Int = 0 // 0=balanced, 1=quality, 2=performance
) : PlayerEngine {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private val callbacks = mutableListOf<PlayerEngine.Callback>()
    private val performanceTier = DevicePerformance.tier(appContext)

    private var libVLC: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null
    private var attachedView: View? = null
    private var playbackGeneration = 0L
    private val eventHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var released = false
    private var wantsPlayback = false
    override val playWhenReady: Boolean get() = wantsPlayback

    private var currentUrl: String = ""
    private var currentTitle: String = ""
    private var startPosition: Long = 0

    private var hasStartedPlayback = false
    private val api24Safe = android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.N

    // Cached track info (VLC provides these via MediaPlayer.TrackDescription)
    private var _audioTracks: List<PlayerEngine.TrackInfo> = emptyList()
    private var _subtitleTracks: List<PlayerEngine.TrackInfo> = emptyList()

    init {
        initVlc()
    }

    private var engineState = androidx.media3.common.Player.STATE_IDLE
    override val playbackState: Int get() = engineState

    override val isPlaying: Boolean
        get() = mediaPlayer?.isPlaying == true

    override val currentPositionMs: Long
        get() = mediaPlayer?.time ?: 0

    override val durationMs: Long
        get() = mediaPlayer?.length ?: 0

    override fun supports(url: String): Boolean {
        val lower = url.lowercase()
        return lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("rtmp://") ||
            lower.startsWith("udp://") ||
            lower.startsWith("rtp://") ||
            lower.startsWith("file:") ||
            lower.startsWith("mmsh://") ||
            lower.startsWith("mms://")
    }

    override fun attachView(view: View) {
        if (released) return
        val player = mediaPlayer ?: return
        if (attachedView === view && player.vlcVout.areViewsAttached()) return
        if (player.vlcVout.areViewsAttached()) player.detachViews()
        attachedView = view
        when (view) {
            is org.videolan.libvlc.util.VLCVideoLayout ->
                player.attachViews(view, null, false, false)
            else -> {
                // If caller passes a SurfaceView/TextureView directly, we can't attach
                // to VLCVideoLayout; this is a limitation. The caller should use
                // VLCVideoLayout in XML when VLC fallback is active.
            }
        }
    }

    override fun detachView() {
        mediaPlayer?.detachViews()
        attachedView = null
    }

    override fun play(url: String, title: String, startPositionMs: Long) {
        if (released) return
        wantsPlayback = true
        engineState = androidx.media3.common.Player.STATE_BUFFERING
        callbacks.toList().forEach { it.onPlaybackStateChanged(engineState) }
        currentUrl = url
        currentTitle = title
        startPosition = startPositionMs
        hasStartedPlayback = false

        val vlc = libVLC ?: run { initVlc(); libVLC } ?: return
        val player = mediaPlayer ?: MediaPlayer(vlc).also { mediaPlayer = it }
        bindEvents(player, ++playbackGeneration)

        attachedView?.let { attachView(it) }

        val uri = Uri.parse(url)
        val media = Media(vlc, uri)
        media.setHWDecoderEnabled(hardwareAccelerationEnabled, false)

        val adaptiveBuffer = getAdaptiveBufferMs()
        val cachingMs = stableCachingMs(adaptiveBuffer)
        media.addOption(":network-caching=$cachingMs")
        media.addOption(":aout=android_audiotrack")
        media.addOption(":no-spdif")
        media.addOption(":no-audio-time-stretch")

        if (startPositionMs > 0) {
            media.addOption(":start-time=${startPositionMs / 1000}")
        }

        player.media = media
        media.release()
        player.play()
    }

    override fun pause() {
        wantsPlayback = false
        mediaPlayer?.pause()
    }

    override fun resume() {
        if (released) return
        wantsPlayback = true
        mediaPlayer?.play()
    }

    override fun togglePlayPause() {
        if (mediaPlayer == null) return
        if (wantsPlayback) pause() else resume()
    }

    override fun seekTo(positionMs: Long) {
        mediaPlayer?.time = positionMs.coerceAtLeast(0)
    }

    override fun seekBy(offsetMs: Long) {
        val current = mediaPlayer?.time ?: 0
        mediaPlayer?.time = (current + offsetMs).coerceAtLeast(0)
    }

    override fun stop() {
        engineState = androidx.media3.common.Player.STATE_IDLE
        playbackGeneration++
        wantsPlayback = false
        val player = mediaPlayer ?: return
        player.setEventListener(null)
        detachView()
        mediaPlayer = null
        VlcTeardownExecutor.stopAndReleaseAsync(player)
    }

    override fun release() {
        if (released) return
        released = true
        engineState = androidx.media3.common.Player.STATE_IDLE
        playbackGeneration++
        eventHandler.removeCallbacksAndMessages(null)
        wantsPlayback = false
        scope.cancel()
        callbacks.clear()
        val player = mediaPlayer
        val vlc = libVLC
        player?.setEventListener(null)
        detachView()
        mediaPlayer = null
        libVLC = null
        // Native thread joins can block; views are detached above on the UI thread.
        VlcTeardownExecutor.stopAndReleaseAsync(player, vlc)
    }

    override fun setSpeed(speed: Float) {
        mediaPlayer?.rate = speed.coerceIn(0.25f, 4.0f)
    }

    override fun setAudioTrack(index: Int) {
        mediaPlayer?.let { player ->
            val tracks = player.audioTracks
            tracks.getOrNull(index)?.let {
                player.audioTrack = it.id
            }
        }
    }

    override fun setSubtitleTrack(index: Int) {
        mediaPlayer?.let { player ->
            if (index < 0) {
                player.spuTrack = -1
                return
            }
            val tracks = player.spuTracks
            tracks.getOrNull(index)?.let {
                player.spuTrack = it.id
            }
        }
    }

    override fun setScaleMode(mode: PlayerEngine.ScaleMode) {
        val scaleType = when (mode) {
            PlayerEngine.ScaleMode.FIT -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
            PlayerEngine.ScaleMode.FILL -> MediaPlayer.ScaleType.SURFACE_FILL
            PlayerEngine.ScaleMode.CENTER_CROP -> MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
            PlayerEngine.ScaleMode.RATIO_4_3 -> MediaPlayer.ScaleType.SURFACE_4_3
            PlayerEngine.ScaleMode.ORIGINAL -> MediaPlayer.ScaleType.SURFACE_ORIGINAL
        }
        mediaPlayer?.videoScale = scaleType
    }

    override val audioTracks: List<PlayerEngine.TrackInfo>
        get() {
            val player = mediaPlayer ?: return emptyList()
            val selectedId = player.audioTrack
            val selectedIndex = player.audioTracks?.indexOfFirst { it.id == selectedId }
            return _audioTracks.map { it.copy(selected = it.index == selectedIndex) }
        }

    override val subtitleTracks: List<PlayerEngine.TrackInfo>
        get() {
            val player = mediaPlayer ?: return emptyList()
            val selectedId = player.spuTrack
            val selectedIndex = player.spuTracks?.indexOfFirst { it.id == selectedId }
            return _subtitleTracks.map { it.copy(selected = it.index == selectedIndex) }
        }

    override fun addCallback(callback: PlayerEngine.Callback) {
        callbacks.add(callback)
    }

    override fun removeCallback(callback: PlayerEngine.Callback) {
        callbacks.remove(callback)
    }

    private fun initVlc() {
        val cachingMs = stableCachingMs(bufferMs)
        val cpuCores = Runtime.getRuntime().availableProcessors()
        val threadCount = when (performanceTier) {
            DevicePerformance.Tier.LOW -> cpuCores.coerceIn(2, 4)
            DevicePerformance.Tier.MEDIUM -> (cpuCores + 2).coerceIn(4, 8)
            DevicePerformance.Tier.HIGH -> (cpuCores * 2).coerceIn(8, 16)
        }
        val codecOpt = if (hardwareAccelerationEnabled) {
            if (api24Safe) "--codec=mediacodec_jni,all" else "--codec=mediacodec_ndk,mediacodec_jni,all"
        } else "--codec=all"

        data class Quad(val a: String, val b: String, val c: String, val d: String)
        val (drop, skip, skipFrame, skipIdct) = when (playbackProfile) {
            1 -> Quad("--no-drop-late-frames", "--no-skip-frames", "--avcodec-skip-frame=-1", "--avcodec-skip-idct=-1")
            2 -> Quad("--drop-late-frames", "--skip-frames", "--avcodec-skip-frame=1", "--avcodec-skip-idct=1")
            else -> Quad("--drop-late-frames", "--skip-frames", "--avcodec-skip-frame=0", "--avcodec-skip-idct=0")
        }

        fun opts(vararg o: String) = arrayListOf<String>().apply {
            add("--quiet")
            add("--no-stats")
            add("--no-video-title-show")
            add("--no-osd")
            add("--no-sub-autodetect-file")
            if (isLive) {
                add("--no-spu")
                add("--text-renderer=dummy")
            }
            add("--aout=android_audiotrack")
            add("--no-spdif")
            add("--no-audio-time-stretch")
            addAll(o)
        }

        val strategies = listOf(
            Pair("API24Safe", opts(
                "--network-caching=$cachingMs",
                "--live-caching=$cachingMs",
                "--file-caching=$cachingMs",
                drop, skip, skipFrame, skipIdct
            )),
            Pair("Basic", opts(
                drop, skip, skipFrame, skipIdct,
                "--network-caching=$cachingMs",
                "--live-caching=$cachingMs",
                "--file-caching=$cachingMs"
            )),
            Pair("Full", opts(
                "--network-caching=$cachingMs",
                "--live-caching=$cachingMs",
                "--file-caching=$cachingMs",
                codecOpt, drop, skip, skipFrame, skipIdct,
                "--avcodec-fast",
                "--avcodec-threads=$threadCount",
                "--androidwindow-chroma=RV32"
            ))
        )

        var lastEx: Throwable? = null
        for ((name, options) in strategies) {
            try {
                val vlc = LibVLC(appContext, options)
                libVLC = vlc
                mediaPlayer = MediaPlayer(vlc)
                return
            } catch (e: Throwable) {
                lastEx = e
                libVLC?.release()
                libVLC = null
            }
        }
        callbacks.toList().forEach {
            it.onPlaybackError(PlayerEngine.PlaybackError.Generic(lastEx))
        }
    }

    private fun bindEvents(player: MediaPlayer, token: Long) {
        player.setEventListener { event ->
            eventHandler.post {
                if (!released && token == playbackGeneration) handleEvent(event)
            }
        }
    }

    private fun handleEvent(event: MediaPlayer.Event) {
        when (event.type) {
            MediaPlayer.Event.Playing -> {
                hasStartedPlayback = true
                engineState = androidx.media3.common.Player.STATE_READY
                callbacks.toList().forEach { it.onPlaybackStateChanged(engineState) }
                callbacks.toList().forEach { it.onBuffering(false) }
                notifyVideoSizeIfAvailable()
                callbacks.toList().forEach { it.onIsPlayingChanged(true) }
                refreshTracks()
            }
            MediaPlayer.Event.Vout -> {
                notifyVideoSizeIfAvailable()
            }
            MediaPlayer.Event.Paused -> {
                engineState = androidx.media3.common.Player.STATE_READY
                callbacks.toList().forEach { it.onIsPlayingChanged(false) }
            }
            MediaPlayer.Event.Buffering -> {
                callbacks.toList().forEach { it.onBuffering(event.buffering < 100f && !hasStartedPlayback) }
            }
            MediaPlayer.Event.EndReached -> {
                engineState = androidx.media3.common.Player.STATE_ENDED
                wantsPlayback = false
                callbacks.toList().forEach { it.onPlaybackStateChanged(androidx.media3.common.Player.STATE_ENDED) }
            }
            MediaPlayer.Event.EncounteredError -> {
                engineState = androidx.media3.common.Player.STATE_IDLE
                wantsPlayback = false
                callbacks.toList().forEach {
                    it.onPlaybackError(PlayerEngine.PlaybackError.Generic())
                }
            }
            MediaPlayer.Event.TimeChanged -> {
                callbacks.toList().forEach {
                    it.onPositionChanged(currentPositionMs, durationMs)
                }
            }
            MediaPlayer.Event.LengthChanged -> {
                callbacks.toList().forEach {
                    it.onPositionChanged(currentPositionMs, durationMs)
                }
            }
        }
    }

    private fun notifyVideoSizeIfAvailable() {
        val track = mediaPlayer?.currentVideoTrack
        val w = track?.width ?: 0
        val h = track?.height ?: 0
        if (w > 0 && h > 0) {
            callbacks.toList().forEach { it.onVideoSizeChanged(w, h) }
        }
    }

    private fun refreshTracks() {
        val player = mediaPlayer ?: return
        val strings = DisplayScale.localized(appContext)
        _audioTracks = player.audioTracks
            ?.mapIndexed { idx, td -> PlayerEngine.TrackInfo(idx, td.name ?: strings.getString(R.string.player_track_number, idx + 1), null) }
            ?: emptyList()
        _subtitleTracks = player.spuTracks
            ?.mapIndexed { idx, td -> PlayerEngine.TrackInfo(idx, td.name ?: strings.getString(R.string.player_subtitle_number, idx + 1), null) }
            ?: emptyList()
        callbacks.toList().forEach { it.onTracksChanged(_audioTracks, _subtitleTracks) }
    }

    private fun getAdaptiveBufferMs(): Int {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val nw = cm.activeNetwork ?: return bufferMs
        val caps = cm.getNetworkCapabilities(nw) ?: return bufferMs
        return when {
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> bufferMs
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> bufferMs
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> (bufferMs * 1.5).toInt()
            else -> bufferMs * 2
        }
    }

    private fun stableCachingMs(baseMs: Int): Int {
        return if (isLive) {
            when {
                api24Safe -> baseMs.coerceIn(5_500, 10_000)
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
}
