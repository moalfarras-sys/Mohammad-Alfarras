package com.moalfarras.moplayer.ui.player

/**
 * Counts separate interruptions, never progress events from one long wait. The owner
 * scopes this to a single live request in automatic mode, after its first frame.
 */
internal class LiveStability {
    private var firstStall: Long? = null
    var limited = false
        private set

    fun sustainedStall(nowMs: Long) {
        val first = firstStall
        if (first != null && nowMs - first in 0L..45_000L) limited = true
        firstStall = nowMs
    }

    fun recovered() {
        limited = false
        firstStall = null
    }
}

/** One change of container, never a blind rewrite of an arbitrary CDN URL. */
internal fun shouldTryHlsAfterStalls(
    request: StreamRequest,
    mode: LiveQualityMode,
    alreadySwapped: Boolean,
): Boolean = !alreadySwapped && (mode == LiveQualityMode.AUTO || mode == LiveQualityMode.STABLE) &&
    !request.isManifest() && request.uri.hasLiveTsHint() && alternateLiveFormatRequest(request) != null

internal fun StreamRequest.transportLabel(): String = when {
    mimeType == androidx.media3.common.MimeTypes.APPLICATION_M3U8 -> "HLS"
    mimeType == androidx.media3.common.MimeTypes.APPLICATION_MPD -> "DASH"
    mimeType == androidx.media3.common.MimeTypes.VIDEO_MP2T -> "TS"
    else -> ""
}
