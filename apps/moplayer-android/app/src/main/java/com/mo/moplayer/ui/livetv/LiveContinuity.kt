package com.mo.moplayer.ui.livetv

/** One instance per tune. Some TS providers never expose a usable presentation clock. */
internal class LiveContinuity {
    private var lastTime: Long? = null
    private var movingClock = false
    private var unchangedSince: Long? = null
    private var bufferingSince: Long? = null

    fun buffering(active: Boolean, nowMs: Long) {
        bufferingSince = if (active) bufferingSince ?: nowMs else null
    }

    /** Never treat a single sample, missing timestamps, or a discontinuity as a stall. */
    fun stalled(timeMs: Long, nowMs: Long): Boolean {
        if (timeMs >= 0) {
            val previous = lastTime
            if (previous != timeMs) {
                if (previous != null) {
                    movingClock = true
                    bufferingSince = null
                }
                unchangedSince = nowMs
            }
            lastTime = timeMs
        } else {
            lastTime = null
            movingClock = false
        }
        val frozen = movingClock && unchangedSince?.let { nowMs - it >= 18_000L } == true
        return frozen || bufferingSince?.let { nowMs - it >= 18_000L } == true
    }
}

/** Some providers prefix a category with a non-stream title such as "#### SPORT ####".
 * Leave it visible and selectable, but default to a channel when the user enters the list. */
internal fun isChannelDivider(name: String): Boolean {
    val label = name.trim()
    return label.length >= 6 && (label.startsWith("###") && label.endsWith("###") ||
        label.startsWith("===") && label.endsWith("==="))
}
