package com.mo.moplayer

import com.mo.moplayer.data.football.FootballData
import com.mo.moplayer.data.football.LiveMatchData
import com.mo.moplayer.data.football.homeFixture
import org.junit.Assert.*
import org.junit.Test

class HomeFixtureTest {
    private val now = 1_800_000_000L
    private val game = LiveMatchData("Cup", null, "A", "", "B", "", 0, 0, "LIVE", elapsed = 45, timestamp = now - 3600)

    @Test fun expiredLiveScoreNeverMasksTheCurrentSchedule() {
        val stale = game.copy(timestamp = now - 180 * 86400)
        val next = game.copy(statusShort = "NS", timestamp = now + 2400)
        val feed = FootballData(listOf(stale), today = listOf(next))
        assertEquals(next, feed.homeFixture(now))
        assertEquals(game, feed.copy(matches = listOf(stale, game)).homeFixture(now))
        assertNull(FootballData(listOf(stale)).homeFixture(now))
    }
}
