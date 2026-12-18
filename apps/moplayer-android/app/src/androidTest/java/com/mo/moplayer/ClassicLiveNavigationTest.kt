package com.mo.moplayer

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.mo.moplayer.ui.home.HomeActivity
import com.mo.moplayer.ui.livetv.LiveTvActivity
import com.mo.moplayer.ui.login.LoginActivity
import com.mo.moplayer.ui.player.PlayerActivity
import com.mo.moplayer.util.DisplayScale
import com.mo.moplayer.util.PlayerPreferences
import com.mo.moplayer.util.TvUiPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.videolan.libvlc.MediaPlayer

/**
 * Run against scripts/qa/mock_xtream_server.py with adb reverse for the fixture port.
 * The catalogue fixture must use --catalog-by-category and --formats m3u8 for HLS.
 */
@RunWith(AndroidJUnit4::class)
class ClassicLiveNavigationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val repository = (context.applicationContext as MoPlayerApp).iptvRepository
    private val preferences = PlayerPreferences(context)

    @Test
    fun largeProviderLoginAndHlsBackRestoreTheTunedChannel() {
        val port = args.getString("hlsPort") ?: run {
            assumeTrue("Set hlsPort to run the Xtream login fixture", false)
            return
        }
        val url = "http://127.0.0.1:$port"
        withFixtureState(url) {
            startScreen(Intent(context, LoginActivity::class.java).putExtra("add_new_server", true))
            waitUntil("Xtream sign-in screen", timeoutMs = 45_000) {
                withResumed<LoginActivity> { activity ->
                    val choice = activity.findViewById<View>(R.id.btnChooseXtream)
                    choice?.isShown == true && choice.performClick()
                }
            }
            waitUntil("Xtream sign-in form") {
                withResumed<LoginActivity> { activity ->
                    val connect = activity.findViewById<View>(R.id.btnConnectClean)
                    if (connect?.isShown != true || !connect.isEnabled) return@withResumed false
                    activity.findViewById<EditText>(R.id.etServerUrlClean).setText(url)
                    activity.findViewById<EditText>(R.id.etUsernameClean).setText("qa")
                    activity.findViewById<EditText>(R.id.etPasswordClean).setText("qa")
                    connect.performClick()
                }
            }
            waitUntil("catalogue synced after sign-in", timeoutMs = 180_000) {
                runBlocking {
                    val server = repository.getActiveServerSync()?.takeIf { it.serverUrl == url } ?: return@runBlocking false
                    repository.getChannelCount(server.id) == (args.getString("liveCount")?.toInt() ?: 13_500) &&
                        repository.getMovieCount(server.id) == (args.getString("vodCount")?.toInt() ?: 21_000) &&
                        repository.getSeriesCount(server.id) == (args.getString("seriesCount")?.toInt() ?: 11_000)
                }
            }

            openLiveFromHome()
            val playing = chooseSecondChannel()
            waitUntil("Media3 playing HLS", timeoutMs = 35_000) {
                withResumed<PlayerActivity> { player ->
                    val active = player.javaClass.getDeclaredMethod("isPlaybackActive").apply { isAccessible = true }
                    active.invoke(player) == true && !player.findViewById<View>(R.id.errorOverlay).isShown
                }
            }
            press(KeyEvent.KEYCODE_BACK)
            waitForChannelFocus(playing)
            leaveGuide()
        }
    }

    @Test
    fun nativeLiveBackKeepsPlaybackAndReturnsToTheChannelRail() {
        val port = args.getString("tsPort") ?: run {
            assumeTrue("Set tsPort to run the MPEG-TS fixture", false)
            return
        }
        withFixtureState {
            val source = runBlocking {
                val playlist = (10_001..10_003).joinToString("\n", prefix = "#EXTM3U\n") { id ->
                    "#EXTINF:-1 tvg-logo=\"http://127.0.0.1:$port/img/logo/1.png\" group-title=\"QA\",QA $id\n" +
                        "http://127.0.0.1:$port/live/qa/qa/$id.ts"
                }
                requireNotNull(repository.importM3uPlaylist(playlist, "Temporary MPEG-TS test").data)
            }
            try {
                openLiveFromHome()
                val playing = chooseSecondChannel()
                waitForNativePlayback()
                press(KeyEvent.KEYCODE_BACK)
                waitForChannelFocus(playing)
                waitForNativePlayback()
                var original: MediaPlayer? = null
                waitUntil("the original stream is docked in the preview") {
                    withResumed<LiveTvActivity> { live ->
                        val dock = live.findViewById<View>(R.id.miniPreviewContainer)
                        val frame = live.findViewById<View>(R.id.liveVideoFrame)
                        val label = live.findViewById<TextView>(R.id.dockedChannelName)
                        original = live.javaClass.getDeclaredField("mediaPlayer").apply { isAccessible = true }.get(live) as? MediaPlayer
                        frame.isShown && dock.width > 0 && frame.width == dock.width && frame.height == dock.height &&
                            label.isShown && label.text.contains(playing)
                    }
                }
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                waitForChannelFocus("QA 10003")
                SystemClock.sleep(900)
                waitForNativePlayback(playing)
                waitUntil("the focused station has no borrowed video quality") {
                    withResumed<LiveTvActivity> { !it.findViewById<View>(R.id.tvQuality).isShown }
                }
                press(KeyEvent.KEYCODE_DPAD_UP)
                waitForChannelFocus(playing)
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitUntil("OK expands the same player without reopening the stream") {
                    withResumed<LiveTvActivity> { live ->
                        val frame = live.findViewById<View>(R.id.liveVideoFrame)
                        val player = live.javaClass.getDeclaredField("mediaPlayer").apply { isAccessible = true }.get(live)
                        val preview = live.javaClass.getDeclaredField("previewPlayer").apply { isAccessible = true }.get(live)
                        original != null && original === player && preview == null && frame.width == frame.rootView.width &&
                            !live.findViewById<View>(R.id.fullScreenOverlay).isShown
                    }
                }
                press(KeyEvent.KEYCODE_CHANNEL_DOWN)
                waitForNativePlayback("QA 10003")
                press(KeyEvent.KEYCODE_BACK)
                waitForChannelFocus("QA 10003")
                leaveGuide()
            } finally {
                runBlocking { repository.deleteServer(source) }
            }
        }
    }

    @Test
    fun liveSearchAndFavoritesFindChannelsBeyondTheFirstPage() {
        withFixtureState {
            val source = runBlocking {
                val playlist = buildString {
                    appendLine("#EXTM3U")
                    for (id in 1..430) {
                        val title = if (id == 430) "Late Channel %" else "QA Channel $id"
                        appendLine("#EXTINF:-1 group-title=\"QA\",$title")
                        appendLine("http://127.0.0.1:19011/live/$id.ts")
                    }
                }
                requireNotNull(repository.importM3uPlaylist(playlist, "Temporary Live filter test").data)
            }
            try {
                runBlocking {
                    val target = repository.searchChannelsLimited(source, "Late Channel", limit = 2).single()
                    val tail = repository.getLiveChannelWindow(source, target.channelId)
                    assertEquals(21, tail.size)
                    assertEquals("QA Channel 410", tail.first().name)
                    assertEquals(target.channelId, tail.last().channelId)
                    val window = repository.getLiveChannelWindow(source, tail.first().channelId)
                    assertEquals(41, window.size)
                    assertEquals("QA Channel 390", window.first().name)
                    assertEquals(target.channelId, window.last().channelId)
                    repository.toggleFavorite(source, target.channelId, "channel", target.name, target.streamIcon)
                }
                openLiveFromHome()
                waitUntil("the bounded first channel page") {
                    withResumed<LiveTvActivity> { activity ->
                        activity.findViewById<RecyclerView>(R.id.rvChannels).adapter?.itemCount == 400
                    }
                }
                withResumed<LiveTvActivity> { activity ->
                    activity.findViewById<View>(R.id.btnSearchChannels).performClick()
                    activity.findViewById<EditText>(R.id.etChannelSearch).setText("channel %")
                    true
                }
                waitForOnlyChannel("Late Channel %")
                withResumed<LiveTvActivity> { activity ->
                    activity.findViewById<EditText>(R.id.etChannelSearch).setText("")
                    activity.findViewById<View>(R.id.btnFilterFavorites).performClick()
                }
                waitForOnlyChannel("Late Channel %")
            } finally {
                runBlocking { repository.deleteServer(source) }
            }
        }
    }

    private fun waitForOnlyChannel(title: String) {
        waitUntil("one channel matching $title") {
            withResumed<LiveTvActivity> { activity ->
                val list = activity.findViewById<RecyclerView>(R.id.rvChannels)
                list.adapter?.itemCount == 1 &&
                    list.getChildAt(0)?.findViewById<TextView>(R.id.tvChannelName)?.text?.toString() == title
            }
        }
    }

    private fun startScreen(intent: Intent) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    private fun openLiveFromHome() {
        startScreen(Intent(context, HomeActivity::class.java))
        waitUntil("Home live destination") {
            withResumed<HomeActivity> {
                val live = it.findViewById<View>(R.id.dockLive)
                live?.isShown == true && live.performClick()
            }
        }
        waitForChannelFocus()
    }

    private fun chooseSecondChannel(): String {
        val first = focusedChannel()
        assertNotNull(first)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        waitUntil("next channel has focus") { focusedChannel()?.let { it != first } == true }
        val second = requireNotNull(focusedChannel())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        return second
    }

    private fun press(keyCode: Int) = ClassicRemoteInput.press(keyCode, waitForIdle = false)

    private fun leaveGuide() {
        press(KeyEvent.KEYCODE_BACK)
        waitUntil("focus on the category rail") {
            withResumed<LiveTvActivity> { it.findViewById<View>(R.id.rvGroups).hasFocus() }
        }
        press(KeyEvent.KEYCODE_BACK)
        waitUntil("Home after leaving the guide") { withResumed<HomeActivity> { true } }
    }

    private fun waitForNativePlayback(expected: String? = null) {
        waitUntil("LibVLC playing MPEG-TS", timeoutMs = 35_000) {
            withResumed<LiveTvActivity> { live ->
                val field = live.javaClass.getDeclaredField("mediaPlayer").apply { isAccessible = true }
                val player = field.get(live) as? MediaPlayer
                player?.isPlaying == true && !live.findViewById<View>(R.id.loadingOverlay).isShown &&
                    (expected == null || live.findViewById<TextView>(R.id.tvInfoBarName).text.toString() == expected)
            }
        }
    }

    private fun waitForChannelFocus(expected: String? = null) {
        waitUntil("focused channel ${expected.orEmpty()}") {
            val channel = focusedChannel()
            channel != null && (expected == null || channel == expected)
        }
    }

    private fun focusedChannel(): String? {
        var title: String? = null
        withResumed<LiveTvActivity> { activity ->
            if (activity.findViewById<View>(R.id.fullScreenOverlay).isShown) {
                val row = activity.currentFocus?.takeIf { it.id == R.id.channelContainer }
                title = row?.findViewById<TextView>(R.id.tvChannelName)?.text?.toString()
            }
            title != null
        }
        return title
    }

    private fun withFixtureState(url: String? = null, block: () -> Unit) {
        val previousServer = runBlocking { repository.getActiveServerSync()?.id }
        val previousEngine = runBlocking { preferences.getPlayerType() }
        val previousPip = runBlocking { preferences.pipModeEnabled.first() }
        val tvPreferences = TvUiPreferences(context)
        val animationsEnabled = runBlocking { tvPreferences.animationsEnabled.first() }
        val previousLanguage = DisplayScale.language(context)
        // The network fixture validates account creation and the sync triggered by the real form.
        if (url != null) {
            assertTrue(runBlocking { repository.getAllServers().first().none { it.serverUrl == url } })
        }
        try {
            DisplayScale.setLanguage(context, args.getString("language") ?: "en")
            runBlocking {
                preferences.setPlayerType(PlayerPreferences.PLAYER_INTERNAL_VLC)
                preferences.setPipModeEnabled(true)
                tvPreferences.setAnimationsEnabled(false)
            }
            instrumentation.setInTouchMode(false)
            block()
        } finally {
            DisplayScale.setLanguage(context, previousLanguage)
            runBlocking {
                if (url != null) {
                    repository.getAllServers().first().filter { it.serverUrl == url }.forEach { repository.deleteServer(it.id) }
                }
                previousServer?.let { repository.setActiveServer(it) }
                preferences.setPlayerType(previousEngine)
                preferences.setPipModeEnabled(previousPip)
                tvPreferences.setAnimationsEnabled(animationsEnabled)
            }
        }
    }

    private inline fun <reified T : Activity> withResumed(crossinline condition: (T) -> Boolean): Boolean {
        var matched = false
        instrumentation.runOnMainSync {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<T>().firstOrNull()
            matched = activity != null && activity.hasWindowFocus() && condition(activity)
        }
        return matched
    }

    private fun waitUntil(description: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(120)
        }
        assertTrue("Timed out waiting for $description", condition())
    }
}
