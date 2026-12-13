package com.moalfarras.moplayer.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFrameProgressTest {
    @Test
    fun onlyContinuousPlaybackWithoutFramesTriggersRecovery() {
        val progress = LiveFrameProgress()
        for (tick in 0..20) assertFalse(progress.stalled(tick, tick * 1000L, true))
        for (tick in 21..29) assertFalse(progress.stalled(20, tick * 1000L, true))
        assertTrue(progress.stalled(20, 30000L, true))
        assertFalse(progress.stalled(21, 31000L, true))
    }

    @Test
    fun pauseOrLongSchedulingGapResetsTheWindow() {
        val progress = LiveFrameProgress()
        for (tick in 0..18) assertFalse(progress.stalled(10, tick * 1000L, tick != 9))
        assertFalse(progress.stalled(10, 30000L, true))
        for (tick in 31..50) assertFalse(progress.stalled(0, tick * 1000L, true))
    }
}
