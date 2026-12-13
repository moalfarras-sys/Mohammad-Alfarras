@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.moalfarras.moplayer.ui.player

import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moalfarras.moplayer.core.Adaptive
import com.moalfarras.moplayer.domain.model.AppSettings
import com.moalfarras.moplayer.domain.model.ContentType
import com.moalfarras.moplayer.domain.model.MediaItem
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Uses a generated local PCM fixture: no provider credentials or external network dependency. */
@RunWith(AndroidJUnit4::class)
class Media3SessionInstrumentedTest {
    @Test
    fun rendersFirstFrameAcrossTsAndHlsZapsIncludingLocalManifest() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val video = instrument.context.assets.open("vlc-streams/first-frame.ts").use { it.readBytes() }
        val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:3\n#EXTINF:3,\nclip.ts\n#EXT-X-ENDLIST\n"
        val files = mapOf("/clip.ts" to video, "/live.m3u8" to manifest.toByteArray())
        val folder = File.createTempFile("pro-hls", "", context.cacheDir)
        check(folder.delete() && folder.mkdir())
        var engine: Media3Engine? = null
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        try {
            files.forEach { (name, bytes) -> File(folder, name.removePrefix("/")).writeBytes(bytes) }
            val policy = Adaptive.performancePolicy(AppSettings(), Adaptive.performanceInfo(context))
            runBlocking { FfmpegAudio.prepare() }
            var frame = CountDownLatch(1)
            val errors = CopyOnWriteArrayList<String>()
            val callbacks = Media3Callbacks({}, {}, { frame.countDown() }, { errors += it.errorCodeName; frame.countDown() },
                {}, { _, _ -> }, {}, { _, _, _ -> })
            instrument.runOnMainSync {
                engine = Media3Engine.create(context, true, policy) { callbacks }
                requireNotNull(engine).player.setVideoSurface(surface)
            }
            LibVlcCodecsInstrumentedTest.FixtureServer(files).use { server ->
                val ts = server.baseUrl + "/clip.ts"
                val hls = server.baseUrl + "/live.m3u8"
                val local = File(folder, "live.m3u8").toURI().toString()
                for (url in listOf(ts, hls, hls, ts, ts, hls, local)) {
                    frame = CountDownLatch(1)
                    val mime = if (url.endsWith(".ts")) "video/mp2t" else "application/x-mpegURL"
                    val item = MediaItem(url, 1, ContentType.LIVE, "qa", title = "Fixture", streamUrl = url)
                    val started = SystemClock.elapsedRealtime()
                    instrument.runOnMainSync {
                        requireNotNull(engine).load(context, StreamRequest(url, emptyMap(), mime), item, true, policy, C.TIME_UNSET)
                        requireNotNull(engine).player.prepare()
                    }
                    assertTrue("No video frame for $url", frame.await(15, TimeUnit.SECONDS))
                    assertTrue("Playback errors: $errors", errors.isEmpty())
                    Log.i("ProFirstFrameQA", "${url.substringAfterLast('/')} ${SystemClock.elapsedRealtime() - started} ms")
                }
            }
        } finally {
            instrument.runOnMainSync { engine?.release() }
            surface.release()
            texture.release()
            folder.deleteRecursively()
        }
    }

    @Test
    fun realEngineReusesPlayerAcrossZapsAndResumesAfterStop() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val audio = File.createTempFile("player-qa", ".wav", context.cacheDir)
        val sampleBytes = 16_000 * 2 * 20
        val wave = ByteBuffer.allocate(44 + sampleBytes).order(ByteOrder.LITTLE_ENDIAN)
        wave.put("RIFF".toByteArray()).putInt(36 + sampleBytes).put("WAVEfmt ".toByteArray())
        wave.putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000)
        wave.putShort(2).putShort(16).put("data".toByteArray()).putInt(sampleBytes)
        audio.writeBytes(wave.array())
        var engine: Media3Engine? = null
        val errors = CopyOnWriteArrayList<String>()
        var ready = CountDownLatch(1)
        val callbacks = Media3Callbacks(
            onIsPlayingChanged = {},
            onPlaybackStateChanged = { if (it == Player.STATE_READY) ready.countDown() },
            onRenderedFirstFrame = {},
            onPlayerError = { errors.add(it.errorCodeName); ready.countDown() },
            onDurationChanged = {}, onTracksResolved = { _, _ -> },
            onAudioUnsupported = { errors.add("unsupported audio: $it") },
            onLoadFailure = { _, _, error -> errors.add(error.javaClass.simpleName) },
        )
        try {
            val policy = Adaptive.performancePolicy(AppSettings(), Adaptive.performanceInfo(context))
            runBlocking { FfmpegAudio.prepare() }
            instrumentation.runOnMainSync { engine = Media3Engine.create(context, false, policy) { callbacks } }
            val session = requireNotNull(engine)
            val originalPlayer = session.player
            repeat(3) { zap ->
                ready = CountDownLatch(1)
                instrumentation.runOnMainSync {
                    val item = MediaItem("qa-$zap", 1, ContentType.MOVIE, "qa", title = "QA", streamUrl = audio.toURI().toString())
                    session.load(context, StreamRequest(item.streamUrl, emptyMap(), "audio/wav"), item, false, policy, C.TIME_UNSET)
                    session.player.prepare()
                }
                assertTrue("player did not become ready after zap $zap", ready.await(20, TimeUnit.SECONDS))
                assertTrue("playback errors: $errors", errors.isEmpty())
                instrumentation.runOnMainSync {
                    assertSame(originalPlayer, session.player)
                    assertEquals(Player.STATE_READY, session.player.playbackState)
                    assertTrue(session.player.duration >= 19_000)
                }
            }
            ready = CountDownLatch(1)
            instrumentation.runOnMainSync {
                session.player.seekTo(5_000)
                session.player.stop()
                assertEquals(Player.STATE_IDLE, session.player.playbackState)
                session.player.prepare()
            }
            assertTrue("stopped player did not resume", ready.await(20, TimeUnit.SECONDS))
            instrumentation.runOnMainSync { assertTrue(session.player.currentPosition >= 5_000) }
            assertTrue("playback errors: $errors", errors.isEmpty())
        } finally {
            instrumentation.runOnMainSync { engine?.release() }
            audio.delete()
        }
    }
}
