package com.mo.moplayer

import com.mo.moplayer.ui.player.engine.PlayerEngine
import com.mo.moplayer.ui.player.engine.PlayerEngineManager
import com.mo.moplayer.ui.player.engine.isPlatformAccessChallenge
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.*
import org.junit.Test

class PlayerEngineManagerTest {
    private val exo = mockk<PlayerEngine>(relaxed = true)
    private val vlc = mockk<PlayerEngine>(relaxed = true)
    private val exoCallbacks = mutableListOf<PlayerEngine.Callback>()
    private val vlcCallbacks = mutableListOf<PlayerEngine.Callback>()
    private var exoCreated = 0
    private var vlcCreated = 0
    private val manager = PlayerEngineManager({ exoCreated++; exo }, { vlcCreated++; vlc })

    init {
        every { exo.supports(any()) } answers { firstArg<String>().startsWith("https:") }
        every { exo.addCallback(any()) } answers { exoCallbacks += firstArg<PlayerEngine.Callback>(); Unit }
        every { vlc.addCallback(any()) } answers { vlcCallbacks += firstArg<PlayerEngine.Callback>(); Unit }
    }

    @Test fun vlcOnlyDoesNotCreateAnUnusedExoPlayer() {
        manager.setPrimaryEngine(false)
        manager.play("udp://127.0.0.1:1234", "TV", 0)
        manager.release()
        assertEquals(0, exoCreated)
        assertEquals(1, vlcCreated)
        verify(exactly = 1) { vlc.release() }
    }

    @Test fun onlyKnownPlatformChallengesAreClassifiedAs407() {
        assertTrue(isPlatformAccessChallenge(java.net.ProtocolException(
            "Received HTTP_PROXY_AUTH (407) code while not using proxy"
        )))
        assertFalse(isPlatformAccessChallenge(java.net.ProtocolException("Unexpected end of stream 407")))
        val missingRoute = NullPointerException("java.net.Proxy.type() on a null object reference")
        assertFalse(isPlatformAccessChallenge(missingRoute))
        missingRoute.stackTrace = arrayOf(StackTraceElement(
            "com.android.okhttp.internal.http.HttpEngine", "followUpRequest", null, 914
        ))
        assertTrue(isPlatformAccessChallenge(missingRoute))
    }

    @Test fun accessChallengeReachesViewerWithoutOpeningAnotherStream() {
        val ui = mockk<PlayerEngine.Callback>(relaxed = true)
        manager.addCallback(ui)
        manager.play("https://example.test/stream", "TV", 0)
        val challenge = PlayerEngine.PlaybackError.AccessChallenge
        exoCallbacks.last().onPlaybackError(challenge)
        verify(exactly = 1) { ui.onPlaybackError(challenge) }
        assertEquals(0, vlcCreated)
        manager.release()
    }

    @Test fun fallbackReleasesBothEnginesExactlyOnce() {
        manager.play("https://example.test/movie", "Movie", 100)
        exoCallbacks.last().onPlaybackError(PlayerEngine.PlaybackError.Codec())
        manager.release()
        manager.release()
        verify(exactly = 1) { exo.release() }
        verify(exactly = 1) { vlc.release() }
    }

    @Test fun fallbackKeepsTheCurrentVodPosition() {
        manager.play("https://example.test/movie", "Movie", 100)
        every { exo.currentPositionMs } returns 90_000
        exoCallbacks.last().onPlaybackError(PlayerEngine.PlaybackError.Codec())
        verify { vlc.play("https://example.test/movie", "Movie", 90_000) }
    }

    @Test fun switchingToAnotherEngineStopsAndDetachesTheOldOne() {
        manager.play("https://example.test/live", "TV", 0)
        manager.play("udp://127.0.0.1:1234", "TV 2", 0)
        verify(exactly = 2) { exo.stop() }
        verify { exo.detachView() }
    }

    @Test fun recoveryAfterVlcTimeoutDoesNotLoopAndNextLoadCanStillUseVlc() {
        val ui = mockk<PlayerEngine.Callback>(relaxed = true)
        manager.addCallback(ui)
        manager.play("https://example.test/one", "One", 1234, allowVlcFallback = false)
        verify { exo.play("https://example.test/one", "One", 1234) }
        val failure = PlayerEngine.PlaybackError.Source()
        exoCallbacks.last().onPlaybackError(failure)
        verify(exactly = 1) { ui.onPlaybackError(failure) }
        verify(exactly = 0) { vlc.play(any(), any(), any()) }
        manager.play("https://example.test/two", "Two", 0)
        exoCallbacks.last().onPlaybackError(failure)
        verify(exactly = 1) { vlc.play("https://example.test/two", "Two", any()) }
    }

    @Test fun previousLoadCallbacksCannotSwitchTheNewLoadToVlc() {
        manager.play("https://example.test/one", "One", 0)
        val stale = exoCallbacks.last()
        manager.play("https://example.test/two", "Two", 0)
        stale.onPlaybackError(PlayerEngine.PlaybackError.Codec())
        assertFalse(manager.isFallbackActive)
        verify(exactly = 0) { vlc.play(any(), any(), any()) }
    }

    @Test fun stoppedSessionCannotRestartOnALateError() {
        manager.play("https://example.test/movie", "Movie", 0)
        val late = exoCallbacks.last()
        manager.stop()
        late.onPlaybackError(PlayerEngine.PlaybackError.Codec())
        verify(exactly = 0) { vlc.play(any(), any(), any()) }
    }
    @Test fun currentFallbackEventsStillReachTheUi() {
        val ui = mockk<PlayerEngine.Callback>(relaxed = true)
        manager.addCallback(ui)
        manager.play("https://example.test/one", "One", 0)
        exoCallbacks.last().onPlaybackStateChanged(3)
        exoCallbacks.last().onPlaybackError(PlayerEngine.PlaybackError.Codec())
        val failure = PlayerEngine.PlaybackError.Source()
        vlcCallbacks.last().onPlaybackError(failure)
        verify(exactly = 1) { ui.onPlaybackStateChanged(3) }
        verify(exactly = 1) { ui.onPlaybackError(failure) }
        val late = vlcCallbacks.last()
        manager.release()
        late.onPlaybackStateChanged(3)
        verify(exactly = 1) { ui.onPlaybackStateChanged(3) }
    }

    @Test fun liveFallbackStartsAtLiveEdgeRatherThanVodPosition() {
        val live = PlayerEngineManager({ exo }, { vlc }, isLive = true)
        live.play("https://example.test/live", "TV", 50_000)
        every { exo.currentPositionMs } returns 90_000
        exoCallbacks.last().onPlaybackError(PlayerEngine.PlaybackError.Codec())
        verify { vlc.play("https://example.test/live", "TV", 0) }
        live.release()
    }

    @Test fun surfaceChangeIsAnnouncedBeforeFallbackStarts() {
        var surfaceReady = false
        manager.addCallback(object : PlayerEngine.Callback {
            override fun onEngineChanged() { surfaceReady = manager.isUsingVlc }
        })
        every { vlc.play(any(), any(), any()) } answers { assertTrue(surfaceReady) }
        manager.play("https://example.test/movie", "Movie", 0)
        exoCallbacks.last().onPlaybackError(PlayerEngine.PlaybackError.Codec())
        verify(exactly = 1) { vlc.play(any(), any(), any()) }
    }

    // LibVLC 3.6+ aborts the app on live HLS refresh gaps; see LiveStreamRouting.

    private fun liveManager() = PlayerEngineManager({ exoCreated++; exo }, { vlcCreated++; vlc }, isLive = true)

    @Test fun vlcPlaysXtreamLiveAsTransportStream() {
        val live = liveManager()
        live.setPrimaryEngine(false)
        live.play("http://h/live/u/p/9.m3u8", "TV", 0)
        verify { vlc.play("http://h/live/u/p/9.ts", "TV", 0) }
        verify(exactly = 0) { exo.play(any(), any(), any()) }
    }

    @Test fun liveHlsThatCannotBecomeTransportStreamUsesMedia3EvenWhenVlcIsPreferred() {
        every { exo.supports(any()) } returns true
        val live = liveManager()
        live.liveAllowedFormats = setOf("m3u8")
        live.setPrimaryEngine(false)
        live.play("http://h/live/u/p/9.m3u8", "TV", 0)
        verify { exo.play("http://h/live/u/p/9.m3u8", "TV", 0) }
        verify(exactly = 0) { vlc.play(any(), any(), any()) }
    }

    @Test fun media3FailureOnLiveHlsNeverFallsBackToVlc() {
        every { exo.supports(any()) } returns true
        val ui = mockk<PlayerEngine.Callback>(relaxed = true)
        val live = liveManager()
        live.addCallback(ui)
        live.play("https://cdn.example.com/live/news/index.m3u8", "News", 0)
        exoCallbacks.last().onPlaybackError(PlayerEngine.PlaybackError.Source())
        verify(exactly = 0) { vlc.play(any(), any(), any()) }
        verify { ui.onPlaybackError(any()) }
    }

    @Test fun media3FallbackToVlcGetsTheTransportStream() {
        every { exo.supports(any()) } returns true
        val live = liveManager()
        live.play("http://h/live/u/p/9.m3u8", "TV", 0)
        exoCallbacks.last().onPlaybackError(PlayerEngine.PlaybackError.Codec())
        verify { vlc.play("http://h/live/u/p/9.ts", "TV", 0) }
    }
}
