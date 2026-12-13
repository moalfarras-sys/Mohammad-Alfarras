package com.mo.moplayer.ui.player.engine

import com.google.gson.JsonParser
import com.mo.moplayer.data.util.MediaSourceFormat

/**
 * Decides which URL and engine a live stream may use.
 *
 * Upstream LibVLC 3.6 and later (Maven `libvlc-all`, which Classic ships) is built with
 * assertions. Its HLS module asserts in `SegmentList::updateWith` (`assert(duration)`) when a
 * refreshed live playlist skips media-sequence numbers, which happens whenever a refresh comes
 * late: on a slow TV, a busy network or a short provider window. The assertion aborts the whole
 * app. LibVLC 3.5.1 (MoPlayer 2.5.1) had no such assertion, which is why Live broke in 3.0.
 *
 * Xtream panels always serve live channels as MPEG-TS; HLS is an optional output. MPEG-TS over
 * HTTP never touches LibVLC's adaptive module and is lighter on weak TVs (no playlist polling),
 * so LibVLC gets TS whenever the provider allows it. Live HLS that cannot become TS is played
 * with Media3, which handles moving live windows safely.
 */
object LiveStreamRouting {

    // http(s)://host[:port][/prefix]/live/<user>/<pass>/<streamId>.m3u8[?query]
    private val XTREAM_LIVE_HLS = Regex("""^(https?://[^?#]+/live/[^/?#]+/[^/?#]+/\d+)\.m3u8([?#].*)?$""", RegexOption.IGNORE_CASE)
    private val XTREAM_LIVE_TS = Regex("""^(https?://[^?#]+/live/[^/?#]+/[^/?#]+/\d+)\.ts([?#].*)?$""", RegexOption.IGNORE_CASE)

    /** Live output formats the provider allows, from the stored server metadata; null when unknown. */
    fun allowedFormats(serverInfoJson: String?): Set<String>? {
        if (serverInfoJson.isNullOrBlank()) return null
        val array = runCatching {
            JsonParser.parseString(serverInfoJson).asJsonObject.getAsJsonArray("allowed_output_formats")
        }.getOrNull() ?: return null
        return array.mapNotNull { element ->
            runCatching { element.asString }.getOrNull()?.trim()?.lowercase()?.let { if (it == "mpegts") "ts" else it }
        }.filter { it.isNotEmpty() }.toSet().ifEmpty { null }
    }

    /** The URL LibVLC should open for this live stream. */
    fun forLibVlc(url: String, allowedFormats: Set<String>?): String {
        val trimmed = url.trim()
        val match = XTREAM_LIVE_HLS.matchEntire(trimmed) ?: return trimmed
        if (!allowsTransportStream(allowedFormats)) return trimmed
        return match.groupValues[1] + ".ts" + match.groupValues[2]
    }

    /** True when LibVLC would have to play live HLS; such streams belong to Media3. */
    fun needsMedia3(url: String, allowedFormats: Set<String>?): Boolean =
        MediaSourceFormat.detect(forLibVlc(url, allowedFormats)).isAdaptive

    /** Alternate only known Xtream endpoints, preserving signed query parameters. */
    fun hlsAfterTransportFailure(url: String, allowedFormats: Set<String>?): String? {
        val trimmed = url.trim()
        if (allowedFormats != null && "m3u8" !in allowedFormats) return null
        if (XTREAM_LIVE_HLS.matches(trimmed) && forLibVlc(trimmed, allowedFormats) != trimmed) return trimmed
        val match = XTREAM_LIVE_TS.matchEntire(trimmed) ?: return null
        return match.groupValues[1] + ".m3u8" + match.groupValues[2]
    }

    fun isHls(url: String): Boolean = MediaSourceFormat.detect(url) == MediaSourceFormat.HLS

    private fun allowsTransportStream(allowed: Set<String>?): Boolean =
        allowed.isNullOrEmpty() || "ts" in allowed || "mpegts" in allowed
}
