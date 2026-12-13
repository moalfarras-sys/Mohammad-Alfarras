@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.moalfarras.moplayer.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay

/** Count decoded output, never screen pixels. A static shot can still be healthy. */
internal class LiveFrameProgress {
    private var lastFrames = -1
    private var baseline = 0L
    private var lastSample = -1L

    fun stalled(frames: Int, nowMs: Long, eligible: Boolean): Boolean {
        if (!eligible || frames <= 0 || lastFrames != frames || nowMs <= lastSample ||
            nowMs - lastSample > 3_000L
        ) {
            lastFrames = if (eligible) frames else -1
            baseline = nowMs
        }
        lastSample = nowMs
        return eligible && frames > 0 && nowMs - baseline >= 10_000L
    }
}

@Composable
internal fun MonitorLiveFrames(
    player: ExoPlayer,
    attempt: PlaybackAttemptState,
    session: PlayerSessionState,
    onStall: () -> Unit,
) {
    val recover by rememberUpdatedState(onStall)
    LaunchedEffect(player, attempt, attempt.media3ReloadNonce, attempt.reconnectNonce) {
        val progress = LiveFrameProgress()
        var load: String? = null
        var samples = 0
        while (true) {
            delay(1_000)
            val counters = player.videoDecoderCounters
            counters?.ensureUpdated()
            val frames = counters?.renderedOutputBufferCount ?: 0
            val mediaId = player.currentMediaItem?.mediaId
            val eligible = mediaId != null && mediaId == load && player.isPlaying &&
                attempt.liveFirstFrameRendered && !attempt.audioOnly && !attempt.userPaused &&
                !attempt.isBuffering && attempt.playbackError == null && attempt.reconnectingSince == 0L &&
                session.networkAvailable && !session.zapSettling && !session.userZapInFlight &&
                session.pendingZapItem == null && player.videoFormat != null
            load = mediaId
            if (com.moalfarras.moplayerpro.BuildConfig.DEBUG && ++samples % 10 == 0) {
                android.util.Log.d("ProFrames", "pos=${player.currentPosition} frames=$frames drop=${counters?.droppedBufferCount} queued=${counters?.queuedInputBufferCount} eligible=$eligible")
            }
            if (progress.stalled(frames, android.os.SystemClock.elapsedRealtime(), eligible)) {
                recover()
                return@LaunchedEffect
            }
        }
    }
}
