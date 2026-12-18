@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.mo.moplayer

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mo.moplayer.data.local.MoPlayerDatabase
import com.mo.moplayer.data.local.entity.EpgEntity
import com.mo.moplayer.data.repository.IptvRepository
import com.mo.moplayer.ui.player.PlayerActivity
import com.mo.moplayer.ui.player.engine.ExoPlayerEngine
import com.mo.moplayer.ui.player.engine.PlayerEngineManager
import com.mo.moplayer.util.DisplayScale
import com.mo.moplayer.util.PlayerPreferences
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import org.junit.Assert.assertEquals

/**
 * Visual QA for the Classic player chrome over real decoded video. The fixture is a local,
 * credential-free clip pushed to /data/local/tmp/classic-player-fixture.mp4 before the run.
 */
@RunWith(AndroidJUnit4::class)
class ClassicPlayerVisualTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()

    @Test fun adaptiveQualityUsesSourceVariantsAndReturnsFocusToTheDock() {
        val port = args.getString("adaptivePort") ?: run {
            assumeTrue("Set adaptivePort to a multi-resolution HLS fixture", false)
            return
        }
        val preferences = PlayerPreferences(context)
        val previousEngine = runBlocking { preferences.getPlayerType() }
        val previousLanguage = DisplayScale.language(context)
        val language = args.getString("language") ?: "en"
        DisplayScale.setLanguage(context, language)
        instrumentation.setInTouchMode(false)
        try {
            runBlocking { preferences.setPlayerType(PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER) }
            val intent = Intent(context, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_STREAM_URL, "http://127.0.0.1:$port/player-quality/master.m3u8")
                .putExtra(PlayerActivity.EXTRA_TITLE, "Quality fixture")
                .putExtra(PlayerActivity.EXTRA_TYPE, "MOVIE")
                .putExtra(PlayerActivity.EXTRA_CONTENT_ID, "classic-visual-quality")
                .putExtra(PlayerActivity.EXTRA_START_FROM_BEGINNING, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ActivityScenario.launch<PlayerActivity>(intent).use { scenario ->
                waitForVideo(scenario)
                awaitResolution(scenario, 720)
                revealControls(scenario)
                scenario.onActivity { activity ->
                    val play = activity.findViewById<View>(R.id.btnPlayPause)
                    val dock = activity.findViewById<View>(R.id.bottomControlsBar)
                    val playBounds = Rect().also { play.getGlobalVisibleRect(it) }
                    val dockBounds = Rect().also { dock.getGlobalVisibleRect(it) }
                    assertTrue("Play stays centered in the dock", kotlin.math.abs(playBounds.centerX() - dockBounds.centerX()) <= 2)
                    assertEquals(R.id.btnPlayPause, activity.currentFocus?.id)
                }
                ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_RIGHT)
                ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_RIGHT)
                scenario.onActivity { assertEquals(R.id.btnPlayerOptions, it.currentFocus?.id) }
                ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_CENTER)
                capture("$language-playback-settings", 400)
                scenario.onActivity { activity ->
                    assertEquals(activity.getString(R.string.player_playback_settings),
                        activity.findViewById<TextView>(R.id.tvOptionSheetTitle).text.toString())
                }
                ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_CENTER)
                capture("$language-video-quality", 400)
                var previousPosition = 0L
                scenario.onActivity { activity ->
                    val content = activity.findViewById<android.view.ViewGroup>(R.id.optionSheetContent)
                    assertEquals(3, content.childCount)
                    val lower = (0 until content.childCount).map { content.getChildAt(it) as TextView }
                        .single { it.text == activity.getString(R.string.player_quality_up_to, "\u2066480 × 270\u2069") }
                    previousPosition = activeExoEngine(activity).currentPositionMs
                    lower.performClick()
                    assertEquals(270, activeExoEngine(activity).videoQualityLimit?.height)
                    assertEquals(content.getChildAt(0), activity.currentFocus)
                }
                awaitResolution(scenario, 270)
                scenario.onActivity { activity ->
                    val engine = activeExoEngine(activity)
                    assertTrue("Quality change preserves the current VOD position", engine.currentPositionMs >= previousPosition - 500)
                    assertTrue("Quality change preserves playback intent", engine.playWhenReady)
                }
                ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_CENTER)
                scenario.onActivity { activity ->
                    val engine = activeExoEngine(activity)
                    val content = activity.findViewById<android.view.ViewGroup>(R.id.optionSheetContent)
                    content.getChildAt(0).performClick()
                    assertEquals(null, engine.videoQualityLimit)
                }
                awaitResolution(scenario, 720)
                ClassicRemoteInput.press(KeyEvent.KEYCODE_BACK)
                scenario.onActivity { assertEquals(R.id.btnPlayerOptions, it.currentFocus?.id) }
            }
        } finally {
            runBlocking {
                preferences.setPlayerType(previousEngine)
                val repo = (context.applicationContext as MoPlayerApp).iptvRepository
                val field = IptvRepository::class.java.getDeclaredField("database").apply { isAccessible = true }
                (field.get(repo) as MoPlayerDatabase).watchHistoryDao().deleteByContentId("classic-visual-quality")
            }
            DisplayScale.setLanguage(context, previousLanguage)
        }
    }

    private fun activeExoEngine(activity: PlayerActivity): ExoPlayerEngine {
        val field = PlayerActivity::class.java.getDeclaredField("engineManager").apply { isAccessible = true }
        return (field.get(activity) as PlayerEngineManager).engine as ExoPlayerEngine
    }

    private fun awaitResolution(scenario: ActivityScenario<PlayerActivity>, height: Int) {
        val deadline = SystemClock.uptimeMillis() + 18_000L
        var observed = ""
        while (SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { activity ->
                observed = activity.findViewById<TextView>(R.id.btnEngineBadge).text.toString()
            }
            if (observed.endsWith(" ${height}p")) return
            SystemClock.sleep(120)
        }
        assertTrue("Expected ${height}p during playback, found $observed", observed.endsWith(" ${height}p"))
    }

    @Test fun playerChromeOverVideoForMovieLiveAndError() {
        val source = File("/data/local/tmp/classic-player-fixture.mp4")
        assumeTrue("Push a fixture video to ${source.path} to run player visual QA", source.canRead())
        val language = args.getString("language") ?: "en"
        val previousLanguage = DisplayScale.language(context)
        DisplayScale.setLanguage(context, language)
        val video = File(context.cacheDir, "classic-player-fixture.mp4")
        source.copyTo(video, overwrite = true)
        val preferences = PlayerPreferences(context)
        val previousEngine = runBlocking { preferences.getPlayerType() }
        val repository = (context.applicationContext as MoPlayerApp).iptvRepository
        val database = IptvRepository::class.java.getDeclaredField("database").run {
            isAccessible = true
            get(repository) as MoPlayerDatabase
        }
        val previousServer = runBlocking { repository.getActiveServerSync()?.id }
        var fixtureServer: Long? = null
        instrumentation.setInTouchMode(false)
        try {
            runBlocking { preferences.setPlayerType(args.getString("engine")?.toIntOrNull() ?: PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER) }
            launch(video, "MOVIE", "Blue Horizon", "Chapter 3 · The long night").use { scenario ->
                waitForVideo(scenario)
                revealControls(scenario)
                capture("$language-movie-controls", 900)
                scenario.onActivity { it.findViewById<View>(R.id.btnPlayPause).performClick() }
                capture("$language-movie-pause", 500)
                scenario.onActivity {
                    assertTrue(it.findViewById<View>(R.id.pauseSummary).isShown)
                    it.findViewById<View>(R.id.btnPlayPause).performClick()
                    assertFalse(it.findViewById<View>(R.id.pauseSummary).isShown)
                }
                scenario.onActivity { it.findViewById<View>(R.id.btnAudio).performClick() }
                capture("$language-movie-audio-sheet", 900)
                ClassicRemoteInput.press(KeyEvent.KEYCODE_BACK)
                SystemClock.sleep(7_000)
                capture("$language-movie-clean", 200)
            }
            val channel = runBlocking {
                val server = requireNotNull(repository.importM3uPlaylist(
                    "#EXTM3U\n#EXTINF:-1,MoPlayer Live 1\nhttp://127.0.0.1:18820/live/1.m3u8",
                    "Player guide fixture"
                ).data)
                fixtureServer = server
                repository.setActiveServer(server)
                repository.getAllChannelsLimited(server, 1).first().single().also { row ->
                    val now = System.currentTimeMillis()
                    val current = EpgEntity(
                        "${row.channelId}-now", row.channelId, row.streamId, server,
                        title = "The Long Coast", startTime = now - 60_000, endTime = now + 60_000
                    )
                    database.epgDao().insertAll(listOf(
                        current,
                        current.copy(id = "${row.channelId}-next", title = "Northern Glow",
                            startTime = current.endTime, endTime = current.endTime + 120_000)
                    ))
                }
            }
            launch(video, "CHANNEL", channel.name, null, channel.channelId).use { scenario ->
                waitForVideo(scenario)
                revealControls(scenario)
                scenario.onActivity { activity ->
                    assertEquals(activity.getString(R.string.player_epg_now_format, "The Long Coast"),
                        activity.findViewById<TextView>(R.id.tvPlaybackMeta).text.toString())
                    assertEquals(activity.getString(R.string.player_epg_next_format, "Northern Glow"),
                        activity.findViewById<TextView>(R.id.tvUpcomingProgram).text.toString())
                    val progress = activity.findViewById<ProgressBar>(R.id.liveProgramProgress)
                    assertTrue("On-air program progress is visible and time-based", progress.isShown && progress.progress in 1..99)
                }
                capture("$language-live-controls", 900)
            }
            launch(File(context.cacheDir, "missing-classic-fixture.mp4"), "MOVIE", "Missing stream", null).use {
                SystemClock.sleep(9_000)
                capture("$language-error", 300)
            }
        } finally {
            // The player saves progress for these fixture titles; never leave them in Continue watching.
            runBlocking {
                database.watchHistoryDao().deleteByContentId("classic-visual-MOVIE")
                fixtureServer?.let { repository.deleteServer(it) }
                previousServer?.let { repository.setActiveServer(it) }
            }
            runBlocking { preferences.setPlayerType(previousEngine) }
            DisplayScale.setLanguage(context, previousLanguage)
            video.delete()
        }
    }

    private fun launch(file: File, type: String, title: String, subtitle: String?, contentId: String = "classic-visual-$type"): ActivityScenario<PlayerActivity> {
        val intent = Intent(context, PlayerActivity::class.java)
            .putExtra(PlayerActivity.EXTRA_STREAM_URL, android.net.Uri.fromFile(file).toString())
            .putExtra(PlayerActivity.EXTRA_TITLE, title)
            .putExtra(PlayerActivity.EXTRA_START_FROM_BEGINNING, true)
            .putExtra(PlayerActivity.EXTRA_TYPE, type)
            .putExtra(PlayerActivity.EXTRA_CONTENT_ID, contentId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (subtitle != null) intent.putExtra(PlayerActivity.EXTRA_SERIES_NAME, subtitle)
        return ActivityScenario.launch(intent)
    }

    /**
     * Shows the chrome the way an OK/menu press does. D-pad Down is not used because on live
     * channels it zaps to the next channel while the chrome is hidden.
     */
    private fun revealControls(scenario: ActivityScenario<PlayerActivity>) {
        scenario.onActivity { activity ->
            PlayerActivity::class.java.getDeclaredMethod("showControls").apply { isAccessible = true }.invoke(activity)
        }
        instrumentation.waitForIdleSync()
        scenario.onActivity { assertTrue("Player chrome did not appear", it.findViewById<View>(R.id.topControlsBar).isShown) }
    }

    private fun waitForVideo(scenario: ActivityScenario<PlayerActivity>) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        var ready = false
        while (!ready && SystemClock.elapsedRealtime() < deadline) {
            scenario.onActivity { activity ->
                val playing = PlayerActivity::class.java.getDeclaredMethod("isPlaybackActive")
                playing.isAccessible = true
                ready = playing.invoke(activity) == true && activity.hasWindowFocus() &&
                    !activity.findViewById<View>(R.id.errorOverlay).isShown &&
                    !activity.findViewById<View>(R.id.loadingOverlay).isShown
            }
            if (!ready) SystemClock.sleep(200)
        }
        assertTrue("Fixture video did not start", ready)
        SystemClock.sleep(2_500)
    }

    private fun capture(name: String, settleMs: Long) {
        SystemClock.sleep(settleMs)
        if (args.getString("screenshots") != "true") return
        val frame = instrumentation.uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), "player-$name.png").outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 100, it) }
        frame.recycle()
    }
}
