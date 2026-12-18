package com.mo.moplayer.ui.player.engine

import android.content.Context
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaItem.LiveConfiguration
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.PlayerView
import com.mo.moplayer.R
import com.mo.moplayer.data.util.MediaSourceFormat
import com.mo.moplayer.util.DevicePerformance
import com.mo.moplayer.util.DisplayScale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Media3 ExoPlayer engine — primary playback engine for MoPlayer.
 *
 * Benefits over VLC:
 * - Faster startup time (especially HLS/DASH).
 * - Native Android [MediaSession] / [AudioFocus] integration.
 * - Better hardware decoder reuse on modern chipsets.
 * - Built-in track selection UI helpers.
 *
 * Configuration:
 * - Live TV: tiny buffer (low latency, fast zapping).
 * - VOD: generous buffer (smooth seeking, 4K/8K stability).
 */
@UnstableApi
class ExoPlayerEngine(
    context: Context,
    private val isLive: Boolean
) : PlayerEngine {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private val trackSelector = DefaultTrackSelector(appContext).apply {
        setParameters(buildUponParameters().setAllowVideoMixedDecoderSupportAdaptiveness(true))
    }

    private val performanceTier = DevicePerformance.tier(appContext)

    private val loadControl: LoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            if (isLive) liveMinBufferMs() else vodMinBufferMs(),
            if (isLive) liveMaxBufferMs() else 50_000,
            if (isLive) livePlaybackBufferMs() else 2_500,
            if (isLive) liveRebufferMs() else 5_000
        )
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

    private val exoPlayer: ExoPlayer = ExoPlayer.Builder(appContext)
        .setTrackSelector(trackSelector)
        .setLoadControl(loadControl)
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(10_000)
        .build()
        .apply {
            if (isLive) {
                setPlaybackSpeed(1.0f)
            }
            addListener(PlayerListener())
        }

    private val callbacks = mutableListOf<PlayerEngine.Callback>()

    private var attachedView: View? = null
    private var released = false
    private var behindLiveWindowRetries = 0
    private var rtspTcpRetried = false
    private var videoSourceUrl: String? = null

    data class VideoResolution(val width: Int, val height: Int)

    var videoQualityLimit: VideoResolution? = null
        private set

    val availableVideoResolutions: List<VideoResolution>
        get() = exoPlayer.currentTracks.groups
            .filter { it.type == C.TRACK_TYPE_VIDEO && it.isSelected && it.isAdaptiveSupported }
            .flatMap { group ->
                (0 until group.length).mapNotNull { index ->
                    val format = group.getTrackFormat(index)
                    if (group.isTrackSupported(index) && format.width > 0 && format.height > 0) {
                        VideoResolution(format.width, format.height)
                    } else null
                }
            }.distinct().sortedWith(compareByDescending<VideoResolution> { it.height }.thenByDescending { it.width })

    fun applyVideoQualityLimit(limit: VideoResolution?) {
        if (videoQualityLimit == limit) return
        val mediaItem = exoPlayer.currentMediaItem ?: return
        val position = if (exoPlayer.isCurrentMediaItemDynamic) C.TIME_UNSET else exoPlayer.currentPosition
        // Release queued frames and the previous decoder configuration before reopening.
        // Replacing an item alone can reuse a decoder still configured for the old size.
        exoPlayer.stop()
        updateVideoQualityLimit(limit)
        exoPlayer.setMediaItem(mediaItem, position)
        exoPlayer.prepare()
    }

    private fun updateVideoQualityLimit(limit: VideoResolution?) {
        if (videoQualityLimit == limit) return
        videoQualityLimit = limit
        trackSelector.setParameters(
            trackSelector.buildUponParameters().setMaxVideoSize(
                limit?.width ?: Int.MAX_VALUE,
                limit?.height ?: Int.MAX_VALUE
            )
        )
    }

    private companion object {
        const val MAX_BEHIND_LIVE_WINDOW_RETRIES = 2
    }

    override val playbackState: Int
        get() = exoPlayer.playbackState

    override val playWhenReady: Boolean get() = exoPlayer.playWhenReady

    override val isPlaying: Boolean
        get() = exoPlayer.isPlaying

    override val currentPositionMs: Long
        get() = exoPlayer.currentPosition

    override val durationMs: Long
        get() = exoPlayer.duration.coerceAtLeast(0)

    override fun supports(url: String): Boolean {
        val lower = url.lowercase()
        return lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("rtsp://") ||
            lower.startsWith("file:") || lower.startsWith("content:")
    }

    override fun attachView(view: View) {
        attachedView = view
        when (view) {
            is PlayerView -> view.player = exoPlayer
            is SurfaceView -> exoPlayer.setVideoSurfaceView(view)
            is TextureView -> exoPlayer.setVideoTextureView(view)
        }
    }

    override fun detachView() {
        (attachedView as? PlayerView)?.player = null
        exoPlayer.clearVideoSurface()
        attachedView = null
    }

    override fun play(url: String, title: String, startPositionMs: Long) {
        if (videoSourceUrl != url) {
            videoSourceUrl = url
            updateVideoQualityLimit(null)
        }
        behindLiveWindowRetries = 0
        rtspTcpRetried = false
        val builder = MediaItem.Builder().setUri(url)
        when (MediaSourceFormat.detect(url)) {
            MediaSourceFormat.HLS -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            MediaSourceFormat.DASH -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
            MediaSourceFormat.SMOOTH_STREAMING -> builder.setMimeType(MimeTypes.APPLICATION_SS)
            MediaSourceFormat.RTSP -> builder.setMimeType(MimeTypes.APPLICATION_RTSP)
            MediaSourceFormat.MPEG_TS -> builder.setMimeType(MimeTypes.VIDEO_MP2T)
            else -> Unit
        }
        if (isLive) {
            builder.setLiveConfiguration(
                LiveConfiguration.Builder()
                    .setTargetOffsetMs(liveTargetOffsetMs())
                    .setMinOffsetMs(1_000)
                    .setMaxOffsetMs(liveMaxBufferMs().toLong())
                    .setMinPlaybackSpeed(0.97f)
                    .setMaxPlaybackSpeed(1.03f)
                    .build()
            )
        }
        val mediaItem = builder.build()
        exoPlayer.setMediaItem(mediaItem, startPositionMs.coerceAtLeast(0))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    override fun pause() {
        exoPlayer.playWhenReady = false
    }

    override fun resume() {
        exoPlayer.playWhenReady = true
    }

    override fun togglePlayPause() {
        exoPlayer.playWhenReady = !exoPlayer.playWhenReady
    }

    override fun seekTo(positionMs: Long) {
        exoPlayer.seekTo(positionMs.coerceAtLeast(0))
    }

    override fun seekBy(offsetMs: Long) {
        val target = (exoPlayer.currentPosition + offsetMs).coerceAtLeast(0)
        exoPlayer.seekTo(target)
    }

    override fun stop() {
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
    }

    override fun release() {
        if (released) return
        released = true
        scope.cancel()
        callbacks.clear()
        detachView()
        exoPlayer.release()
    }

    override fun setSpeed(speed: Float) {
        exoPlayer.playbackParameters = PlaybackParameters(speed.coerceIn(0.25f, 3.0f))
    }

    override fun setAudioTrack(index: Int) {
        val override = trackOverrideAt(exoPlayer.currentTracks, C.TRACK_TYPE_AUDIO, index) ?: return
        trackSelector.setParameters(
            trackSelector.buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .addOverride(override)
        )
    }

    override fun setSubtitleTrack(index: Int) {
        val parameters = trackSelector.buildUponParameters()
        if (index < 0) {
            trackSelector.setParameters(parameters.clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true))
            return
        }
        val override = trackOverrideAt(exoPlayer.currentTracks, C.TRACK_TYPE_TEXT, index) ?: return
        trackSelector.setParameters(parameters.clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).addOverride(override))
    }

    override fun setScaleMode(mode: PlayerEngine.ScaleMode) {
        val resizeMode = when (mode) {
            PlayerEngine.ScaleMode.FIT -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
            PlayerEngine.ScaleMode.FILL -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
            PlayerEngine.ScaleMode.CENTER_CROP -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            PlayerEngine.ScaleMode.RATIO_4_3 -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
            PlayerEngine.ScaleMode.ORIGINAL -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        (attachedView as? PlayerView)?.resizeMode = resizeMode
    }

    override val audioTracks: List<PlayerEngine.TrackInfo>
        get() = extractTracks(C.TRACK_TYPE_AUDIO)

    override val subtitleTracks: List<PlayerEngine.TrackInfo>
        get() = extractTracks(C.TRACK_TYPE_TEXT)

    /** "English · 5.1" instead of raw codes such as "und" or "eng". */
    private fun trackLabel(format: androidx.media3.common.Format, trackType: Int, number: Int): String {
        val localized = DisplayScale.localized(appContext)
        val code = format.language?.takeIf { it.isNotBlank() && it != "und" && it != "zxx" && it != "mul" }
        val locale = localized.resources.configuration.locales[0]
        val language = code?.let { java.util.Locale.forLanguageTag(it).getDisplayLanguage(locale).takeIf { name -> name.isNotBlank() && name != it } ?: it }
        val name = format.label?.takeIf { it.isNotBlank() && it != format.language } ?: language
            ?: localized.getString(if (trackType == C.TRACK_TYPE_TEXT) R.string.player_subtitle_number else R.string.player_track_number, number)
        val channels = if (trackType != C.TRACK_TYPE_AUDIO) null else when (format.channelCount) {
            1 -> "1.0"; 2 -> "2.0"; 6 -> "5.1"; 8 -> "7.1"; else -> null
        }
        return listOfNotNull(name, channels).joinToString(" · ")
    }

    private fun extractTracks(trackType: Int): List<PlayerEngine.TrackInfo> {
        val list = mutableListOf<PlayerEngine.TrackInfo>()
        val tracks = exoPlayer.currentTracks
        var index = 0
        for (group in tracks.groups) {
            if (group.type == trackType) {
                for (i in 0 until group.length) {
                    val format = group.getTrackFormat(i)
                    list.add(PlayerEngine.TrackInfo(
                        index, trackLabel(format, trackType, index + 1), format.language, group.isTrackSelected(i)
                    ))
                    index++
                }
            }
        }
        return list
    }

    private fun liveMinBufferMs(): Int = when (performanceTier) {
        DevicePerformance.Tier.LOW -> 2_500
        DevicePerformance.Tier.MEDIUM -> 2_000
        DevicePerformance.Tier.HIGH -> 1_500
    }

    private fun liveMaxBufferMs(): Int = when (performanceTier) {
        DevicePerformance.Tier.LOW -> 9_000
        DevicePerformance.Tier.MEDIUM -> 7_000
        DevicePerformance.Tier.HIGH -> 5_000
    }

    private fun livePlaybackBufferMs(): Int = when (performanceTier) {
        DevicePerformance.Tier.LOW -> 1_400
        DevicePerformance.Tier.MEDIUM -> 1_100
        DevicePerformance.Tier.HIGH -> 800
    }

    private fun liveRebufferMs(): Int = when (performanceTier) {
        DevicePerformance.Tier.LOW -> 2_500
        DevicePerformance.Tier.MEDIUM -> 2_000
        DevicePerformance.Tier.HIGH -> 1_500
    }

    private fun liveTargetOffsetMs(): Long = when (performanceTier) {
        DevicePerformance.Tier.LOW -> 4_500L
        DevicePerformance.Tier.MEDIUM -> 3_500L
        DevicePerformance.Tier.HIGH -> 2_500L
    }

    private fun vodMinBufferMs(): Int = when (performanceTier) {
        DevicePerformance.Tier.LOW -> 8_000
        DevicePerformance.Tier.MEDIUM -> 6_000
        DevicePerformance.Tier.HIGH -> 5_000
    }

    override fun addCallback(callback: PlayerEngine.Callback) {
        callbacks.add(callback)
    }

    override fun removeCallback(callback: PlayerEngine.Callback) {
        callbacks.remove(callback)
    }

    private inner class PlayerListener : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) {
                behindLiveWindowRetries = 0
            }
            callbacks.toList().forEach { it.onPlaybackStateChanged(state) }
            // STATE_BUFFERING is the canonical stall signal — far less noisy than isLoading.
            callbacks.toList().forEach { it.onBuffering(state == Player.STATE_BUFFERING) }
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            callbacks.toList().forEach { it.onIsPlayingChanged(playing) }
        }

        override fun onPlayerError(error: PlaybackException) {
            val mediaItem = exoPlayer.currentMediaItem
            if (!rtspTcpRetried && mediaItem?.localConfiguration?.mimeType == MimeTypes.APPLICATION_RTSP &&
                error.cause is RtspMediaSource.RtspUdpUnsupportedTransportException
            ) {
                // Some TCP-only servers reject SETUP on both tracks before Media3 switches transports.
                rtspTcpRetried = true
                val source = RtspMediaSource.Factory().setForceUseRtpTcp(true).createMediaSource(mediaItem)
                exoPlayer.setMediaSource(source, exoPlayer.currentPosition.coerceAtLeast(0))
                exoPlayer.prepare()
                return
            }
            if (isLive &&
                error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                behindLiveWindowRetries < MAX_BEHIND_LIVE_WINDOW_RETRIES
            ) {
                behindLiveWindowRetries++
                exoPlayer.seekToDefaultPosition()
                exoPlayer.prepare()
                return
            }
            // Android can wrap a 407 in ProtocolException before the HTTP data source
            // gets a response. Do not interpret arbitrary digits in a URL as a status.
            val accessChallenge = generateSequence<Throwable>(error) { it.cause }.take(8).any {
                (it is HttpDataSource.InvalidResponseCodeException && it.responseCode == 407) ||
                    isPlatformAccessChallenge(it)
            }
            val engineError = if (accessChallenge) PlayerEngine.PlaybackError.AccessChallenge else when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                PlaybackException.ERROR_CODE_TIMEOUT ->
                    PlayerEngine.PlaybackError.Network("", error)

                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ->
                    PlayerEngine.PlaybackError.Codec(error)

                else -> PlayerEngine.PlaybackError.Generic(error)
            }
            callbacks.toList().forEach { it.onPlaybackError(engineError) }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            callbacks.toList().forEach {
                it.onPositionChanged(exoPlayer.currentPosition, exoPlayer.duration.coerceAtLeast(0))
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            callbacks.toList().forEach {
                it.onTracksChanged(audioTracks, subtitleTracks)
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            callbacks.toList().forEach {
                it.onVideoSizeChanged(videoSize.width, videoSize.height)
            }
        }

        override fun onIsLoadingChanged(isLoading: Boolean) {
            // Buffering UI is driven by STATE_BUFFERING in onPlaybackStateChanged. isLoading is too
            // noisy (it fires for background preloading even while smoothly playing).
        }
    }
}
