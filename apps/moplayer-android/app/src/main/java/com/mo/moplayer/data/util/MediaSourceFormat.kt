package com.mo.moplayer.data.util

import java.util.Locale

/** Container or transport hints available in a source URL before the player opens it. */
enum class MediaSourceFormat {
    HLS, DASH, SMOOTH_STREAMING, MPEG_TS, RTSP, NATIVE_LIVE, VIDEO_FILE, UNKNOWN;

    val isAdaptive: Boolean
        get() = this == HLS || this == DASH || this == SMOOTH_STREAMING

    companion object {
        private const val HLS_FRAGMENT = "moplayer-hls"
        private val HLS_QUERY = Regex("""(?:[?&])(?:output|format)=m3u8(?:[&#]|$)""")
        private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "flv", "wmv", "mpg", "mpeg", "3gp")
        private val HLS_TAGS = listOf(
            "#EXT-X-STREAM-INF:", "#EXT-X-I-FRAME-STREAM-INF:", "#EXT-X-TARGETDURATION:",
            "#EXT-X-MEDIA-SEQUENCE:", "#EXT-X-PART-INF:"
        )

        fun detect(url: String): MediaSourceFormat {
            val clean = url.trim().lowercase(Locale.ROOT)
            val path = clean.substringBefore('#').substringBefore('?')
            val extension = path.substringAfterLast('/').substringAfterLast('.', "")
            return when {
                path.startsWith("rtsp://") || path.startsWith("rtsps://") -> RTSP
                path.startsWith("udp://") || path.startsWith("rtp://") ||
                    path.startsWith("rtmp://") || path.startsWith("rtmps://") -> NATIVE_LIVE
                extension == "m3u8" || clean.substringAfter('#', "") == HLS_FRAGMENT ||
                    HLS_QUERY.containsMatchIn(clean) -> HLS
                extension == "mpd" -> DASH
                extension == "ism" || path.contains(".ism/manifest") || path.contains(".isml/manifest") -> SMOOTH_STREAMING
                extension == "ts" || extension == "mpegts" || extension == "m2ts" -> MPEG_TS
                extension in VIDEO_EXTENSIONS -> VIDEO_FILE
                else -> UNKNOWN
            }
        }

        fun isHlsManifest(prefix: String): Boolean =
            prefix.lineSequence().any { line -> HLS_TAGS.any { line.startsWith(it, ignoreCase = true) } }

        /** URI fragments are local and do not change the provider's HTTP request or signed query. */
        fun markHlsUrl(url: String): String =
            if (detect(url) == HLS) url else url.substringBefore('#') + "#" + HLS_FRAGMENT
    }
}
