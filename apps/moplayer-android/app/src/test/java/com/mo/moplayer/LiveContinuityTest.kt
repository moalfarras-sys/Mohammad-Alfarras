package com.mo.moplayer

import com.mo.moplayer.ui.livetv.LiveContinuity
import com.mo.moplayer.ui.livetv.isChannelDivider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveContinuityTest {
    @Test fun untimedStreamsAndJumpsAreNotStalls() {
        val c = LiveContinuity()
        assertFalse(c.stalled(-1, 0))
        assertFalse(c.stalled(0, 3_000))
        assertFalse(c.stalled(0, 35_000))
        assertFalse(c.stalled(99_000, 38_000))
        assertFalse(c.stalled(2_000, 41_000))
        assertFalse(c.stalled(2_000, 58_999))
        assertTrue(c.stalled(2_000, 59_000))
    }

    @Test fun repeatedBufferingEventsDoNotExtendTimeoutAndProgressRecovers() {
        val c = LiveContinuity()
        c.buffering(true, 0)
        c.buffering(true, 15_000)
        assertTrue(c.stalled(-1, 18_000))
        c.buffering(false, 19_000)
        assertFalse(c.stalled(-1, 20_000))
        assertFalse(c.stalled(100, 21_000))
        c.buffering(true, 22_000)
        assertFalse(c.stalled(1_000, 43_000))
    }

    @Test fun dividerRecognitionRequiresPairedMarkers() {
        assertTrue(isChannelDivider("  #### DE #### "))
        assertTrue(isChannelDivider("=== Sports ==="))
        assertFalse(isChannelDivider("Channel #1 HD"))
        assertFalse(isChannelDivider("### Music Live"))
    }
}
