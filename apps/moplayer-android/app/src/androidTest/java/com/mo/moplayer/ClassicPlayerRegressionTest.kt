@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.mo.moplayer

import android.content.Intent
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.C
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mo.moplayer.ui.player.PlayerBroadcastBridge
import com.mo.moplayer.ui.player.PlayerActivity
import com.mo.moplayer.ui.player.engine.trackOverrideAt
import com.mo.moplayer.ui.player.engine.VlcPlayerEngine
import com.mo.moplayer.ui.player.engine.PlayerEngine
import com.mo.moplayer.ui.player.engine.ExoPlayerEngine
import com.mo.moplayer.ui.player.engine.PlayerEngineManager
import com.mo.moplayer.util.PlayerPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Real framework lifecycle and the dual-engine player with generated local PCM; no provider/source data. */
@RunWith(AndroidJUnit4::class)
class ClassicPlayerRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun disablingSubtitlesDisablesTextSelection() {
        var engine: ExoPlayerEngine? = null
        instrumentation.runOnMainSync {
            engine = ExoPlayerEngine(context, false)
            try {
                engine!!.setSubtitleTrack(-1)
                val field = ExoPlayerEngine::class.java.getDeclaredField("trackSelector").apply { isAccessible = true }
                val selector = field.get(engine) as DefaultTrackSelector
                assertTrue(selector.parameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT))
            } finally { engine!!.release() }
        }
    }

    @Test fun stoppedVodResumesButExplicitlyPausedVodStaysPaused() = withPlayer { scenario, player ->
        awaitPlaying(player)
        scenario.moveToState(Lifecycle.State.CREATED)
        awaitPaused(player)
        scenario.moveToState(Lifecycle.State.RESUMED)
        awaitPlaying(player)
        instrumentation.runOnMainSync { player.pause(); assertFalse(player.playWhenReady) }
        awaitPaused(player)
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        SystemClock.sleep(200)
        instrumentation.runOnMainSync {
            assertFalse("Explicit pause intent was lost", player.playWhenReady)
            assertFalse(player.isPlaying)
        }
    }

    @Test fun visiblePausedActivityDoesNotInterruptVod() = withPlayer { scenario, player ->
        awaitPlaying(player)
        scenario.moveToState(Lifecycle.State.STARTED)
        instrumentation.runOnMainSync { assertTrue("Visible activity paused its video", player.isPlaying) }
        scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @Test fun flattenedTrackIndicesResolveInsideEachMediaGroup() {
        val audio = TrackGroup("audio", Format.Builder().setSampleMimeType("audio/mp4a-latm").setLanguage("en").build(),
            Format.Builder().setSampleMimeType("audio/mp4a-latm").setLanguage("ar").build())
        val alternate = TrackGroup("other", Format.Builder().setSampleMimeType("audio/ac3").build())
        val text = TrackGroup("text", Format.Builder().setSampleMimeType("text/vtt").build())
        fun group(g: TrackGroup) = Tracks.Group(g, false, IntArray(g.length) { C.FORMAT_HANDLED }, BooleanArray(g.length))
        val tracks = Tracks(listOf(group(audio), group(text), group(alternate)))
        val second = requireNotNull(trackOverrideAt(tracks, C.TRACK_TYPE_AUDIO, 1))
        assertSame(audio, second.mediaTrackGroup)
        assertEquals(listOf(1), second.trackIndices)
        assertSame(alternate, trackOverrideAt(tracks, C.TRACK_TYPE_AUDIO, 2)!!.mediaTrackGroup)
        assertSame(text, trackOverrideAt(tracks, C.TRACK_TYPE_TEXT, 0)!!.mediaTrackGroup)
        assertNull(trackOverrideAt(tracks, C.TRACK_TYPE_AUDIO, 3))
        assertNull(trackOverrideAt(tracks, C.TRACK_TYPE_TEXT, -1))
    }

    @Test fun vlcViewCanBeAttachedRepeatedlyAndReleasedTwice() {
        instrumentation.runOnMainSync {
            val engine = VlcPlayerEngine(context, false)
            try {
                val view = org.videolan.libvlc.util.VLCVideoLayout(context)
                repeat(3) { engine.attachView(view) }
                engine.detachView()
                engine.attachView(org.videolan.libvlc.util.VLCVideoLayout(context))
            } finally { engine.release(); engine.release() }
        }
    }

    @Test fun realExoFailureFallsBackToVlcAndReportsErrorWithoutCrashing() {
        val failed = CountDownLatch(1)
        var manager: PlayerEngineManager? = null
        try {
            instrumentation.runOnMainSync {
                manager = PlayerEngineManager(context, false).apply {
                    addCallback(object : PlayerEngine.Callback {
                        override fun onPlaybackError(error: PlayerEngine.PlaybackError) { failed.countDown() }
                    })
                    val missing = File(context.cacheDir, "nonexistent-classic-fixture.wav")
                    play(android.net.Uri.fromFile(missing).toString(), "Missing local fixture", 0)
                }
            }
            assertTrue("Fallback error was not delivered", failed.await(20, TimeUnit.SECONDS))
            instrumentation.runOnMainSync { assertTrue(manager!!.isFallbackActive) }
        } finally { instrumentation.runOnMainSync { manager?.release() } }
    }

    @Test fun dpadRevealsHiddenControlsWhenNothingIsFocused() = withPlayer { scenario, _ ->
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        scenario.onActivity { activity ->
            PlayerActivity::class.java.getDeclaredMethod("hideControls").apply { isAccessible = true }.invoke(activity)
            activity.currentFocus?.clearFocus()
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        scenario.onActivity { assertFalse("Chrome should start hidden", it.findViewById<android.view.View>(R.id.topControlsBar).isShown) }
        ClassicRemoteInput.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        scenario.onActivity {
            assertTrue("D-pad Down must reveal the player controls on TV", it.findViewById<android.view.View>(R.id.topControlsBar).isShown)
        }
    }

    @Test fun pipExitRestoresBothControlBars() = withPlayer { scenario, player ->
        awaitPlaying(player)
        scenario.onActivity { activity ->
            val config = android.content.res.Configuration(activity.resources.configuration)
            activity.onPictureInPictureModeChanged(true, config)
            assertEquals(android.view.View.GONE, activity.findViewById<android.view.View>(R.id.topControlsBar).visibility)
            activity.onPictureInPictureModeChanged(false, config)
            assertEquals(android.view.View.VISIBLE, activity.findViewById<android.view.View>(R.id.topControlsBar).visibility)
            assertEquals(android.view.View.VISIBLE, activity.findViewById<android.view.View>(R.id.bottomControlsBar).visibility)
        }
    }

    @Test fun legacyVlcResumesAfterStopAndPreservesManualPause() = withPlayer(PlayerPreferences.PLAYER_INTERNAL_VLC) { scenario, player ->
        awaitPlaying(player)
        scenario.moveToState(Lifecycle.State.CREATED)
        awaitPaused(player)
        scenario.moveToState(Lifecycle.State.RESUMED)
        awaitPlaying(player)
        instrumentation.runOnMainSync { player.pause() }
        awaitPaused(player)
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        SystemClock.sleep(200)
        instrumentation.runOnMainSync { assertFalse(player.isPlaying) }
    }

    @Test fun visiblePausedLegacyVlcKeepsPlaying() = withPlayer(PlayerPreferences.PLAYER_INTERNAL_VLC) { scenario, player ->
        awaitPlaying(player)
        scenario.moveToState(Lifecycle.State.STARTED)
        instrumentation.runOnMainSync { assertTrue(player.isPlaying) }
        scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @Test fun privateServiceBroadcastStillControlsPlayback() = withPlayer { _, player ->
        awaitPlaying(player)
        context.sendBroadcast(Intent(PlayerBroadcastBridge.ACTION_MEDIA_CONTROL).setPackage(BuildConfig.APPLICATION_ID)
            .putExtra(PlayerBroadcastBridge.EXTRA_CONTROL_TYPE, PlayerBroadcastBridge.CONTROL_TYPE_PLAY_PAUSE))
        val deadline = SystemClock.elapsedRealtime() + 5_000
        var playing = true
        while (playing && SystemClock.elapsedRealtime() < deadline) {
            instrumentation.runOnMainSync { playing = player.isPlaying }
            if (playing) SystemClock.sleep(50)
        }
        assertFalse("Private receiver did not deliver the media command", playing)
    }

    @Test fun explicitPlayAndPauseCommandsAreIdempotent() = withPlayer { _, player ->
        awaitPlaying(player)
        fun send(type: Int) = context.sendBroadcast(Intent(PlayerBroadcastBridge.ACTION_MEDIA_CONTROL)
            .setPackage(BuildConfig.APPLICATION_ID).putExtra(PlayerBroadcastBridge.EXTRA_CONTROL_TYPE, type))
        repeat(2) { send(PlayerBroadcastBridge.CONTROL_TYPE_PAUSE) }
        awaitPaused(player)
        SystemClock.sleep(200)
        instrumentation.runOnMainSync { assertFalse(player.isPlaying) }
        repeat(2) { send(PlayerBroadcastBridge.CONTROL_TYPE_PLAY) }
        awaitPlaying(player)
        SystemClock.sleep(200)
        instrumentation.runOnMainSync { assertTrue(player.isPlaying) }
    }

    @Test fun explicitPauseWhileStoppedCancelsAutomaticResume() = withPlayer { scenario, player ->
        awaitPlaying(player)
        scenario.moveToState(Lifecycle.State.CREATED)
        awaitPaused(player)
        context.sendBroadcast(Intent(PlayerBroadcastBridge.ACTION_MEDIA_CONTROL)
            .setPackage(BuildConfig.APPLICATION_ID)
            .putExtra(PlayerBroadcastBridge.EXTRA_CONTROL_TYPE, PlayerBroadcastBridge.CONTROL_TYPE_PAUSE))
        instrumentation.waitForIdleSync()
        scenario.moveToState(Lifecycle.State.RESUMED)
        SystemClock.sleep(250)
        instrumentation.runOnMainSync { assertFalse("Explicit background pause was ignored", player.playWhenReady) }
        awaitPaused(player)
    }

    @Test fun mergedManifestHasTvLauncherAndOptionalHardwareAndFlavorUpdater() {
        val pm = context.packageManager
        val launcher = pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            .setPackage(BuildConfig.APPLICATION_ID), 0)
        assertNotNull(launcher)
        assertNotNull(pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(BuildConfig.APPLICATION_ID), 0))
        val info = pm.getPackageInfo(BuildConfig.APPLICATION_ID,
            android.content.pm.PackageManager.GET_CONFIGURATIONS or android.content.pm.PackageManager.GET_PERMISSIONS)
        for (name in listOf("android.software.leanback", "android.hardware.touchscreen")) {
            val feature = info.reqFeatures!!.first { it.name == name }
            assertEquals(0, feature.flags and android.content.pm.FeatureInfo.FLAG_REQUIRED)
        }
        assertEquals(BuildConfig.SIDELOAD_UPDATES, info.requestedPermissions.orEmpty().contains("android.permission.REQUEST_INSTALL_PACKAGES"))
        for (permission in listOf("READ_MEDIA_IMAGES", "READ_EXTERNAL_STORAGE", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION")) {
            assertFalse("Unnecessary sensitive permission: $permission", info.requestedPermissions.orEmpty().contains("android.permission.$permission"))
        }
        val providers = pm.getPackageInfo(BuildConfig.APPLICATION_ID, android.content.pm.PackageManager.GET_PROVIDERS).providers.orEmpty()
        assertEquals(BuildConfig.SIDELOAD_UPDATES, providers.any { it.authority == "${BuildConfig.APPLICATION_ID}.fileprovider" })
    }

    @Test fun liveChromeShowsOneBadgeAndHidesUnavailableGuideMetadata() = withPlayer(contentType = "CHANNEL") { scenario, player ->
        awaitPlaying(player)
        scenario.onActivity { activity ->
            assertEquals(android.view.View.VISIBLE, activity.findViewById<android.view.View>(R.id.liveBadge).visibility)
            val subtitle = activity.findViewById<android.widget.TextView>(R.id.tvSubtitle)
            assertEquals(activity.getString(R.string.nav_live), subtitle.text.toString())
            assertEquals(android.view.View.GONE, subtitle.visibility)
            assertEquals(android.view.View.GONE, activity.findViewById<android.view.View>(R.id.tvPlaybackMeta).visibility)
        }
    }

    @Test fun anotherPlayerIntentReplacesTheCurrentContent() = withPlayer { scenario, player ->
        awaitPlaying(player)
        scenario.onActivity { activity ->
            context.startActivity(Intent(activity.intent).apply {
                putExtra(PlayerActivity.EXTRA_TITLE, "Second requested item")
                putExtra(PlayerActivity.EXTRA_CONTENT_ID, "classic-qa-second-item")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        }
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var title = ""
        while (title != "Second requested item" && SystemClock.elapsedRealtime() < deadline) {
            scenario.onActivity { title = it.findViewById<android.widget.TextView>(R.id.tvTitle).text.toString() }
            if (title != "Second requested item") SystemClock.sleep(100)
        }
        assertEquals("Second requested item", title)
    }

    @Test fun systemBackDismissesPlayerToolsBeforeHidingControls() = withPlayer { scenario, player ->
        awaitPlaying(player)
        instrumentation.setInTouchMode(false)
        scenario.onActivity { activity ->
            activity.findViewById<android.view.View>(R.id.btnPlayerOptions).performClick()
            val options = activity.findViewById<android.view.ViewGroup>(R.id.optionSheetContent)
            (0 until options.childCount).map { options.getChildAt(it) }
                .filterIsInstance<android.widget.Button>()
                .single { it.text == activity.getString(R.string.player_external) }
                .performClick()
            assertEquals(android.view.View.VISIBLE, activity.findViewById<android.view.View>(R.id.externalPlayerDialog).visibility)
        }
        // The system dispatcher also exercises the Android 16 predictive-back bridge.
        ClassicRemoteInput.press(android.view.KeyEvent.KEYCODE_BACK)
        scenario.onActivity { activity ->
            assertFalse(activity.isFinishing)
            assertEquals(android.view.View.GONE, activity.findViewById<android.view.View>(R.id.externalPlayerDialog).visibility)
            activity.findViewById<android.view.View>(R.id.btnSubtitles).performClick()
            assertEquals(android.view.View.VISIBLE, activity.findViewById<android.view.View>(R.id.optionSheet).visibility)
        }
        ClassicRemoteInput.press(android.view.KeyEvent.KEYCODE_BACK)
        scenario.onActivity { activity ->
            assertFalse(activity.isFinishing)
            assertEquals(android.view.View.GONE, activity.findViewById<android.view.View>(R.id.optionSheet).visibility)
            assertEquals(android.view.View.VISIBLE, activity.findViewById<android.view.View>(R.id.bottomControlsBar).visibility)
        }
        ClassicRemoteInput.press(android.view.KeyEvent.KEYCODE_BACK)
        scenario.onActivity { activity ->
            assertFalse(activity.isFinishing)
            assertEquals(android.view.View.GONE, activity.findViewById<android.view.View>(R.id.bottomControlsBar).visibility)
        }
        awaitPlaying(player)
    }

    @Test fun streamDiagnosticsOpenFromPlaybackErrorAndReturnRemoteFocus() = withPlayer { scenario, player ->
        awaitPlaying(player)
        instrumentation.setInTouchMode(false)
        val activityClass = com.mo.moplayer.ui.player.PlayerActivity::class.java
        val showError = activityClass.getDeclaredMethod("showPlaybackError", String::class.java).apply {
            isAccessible = true
        }
        lateinit var title: String
        scenario.onActivity { activity ->
            showError.invoke(activity, activity.getString(R.string.player_error))
            title = activity.getString(R.string.stream_diagnostics)
            assertEquals(R.id.btnRetry, activity.currentFocus?.id)
        }
        ClassicRemoteInput.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        scenario.onActivity { assertEquals(R.id.btnStreamDiagnostics, it.currentFocus?.id) }
        ClassicRemoteInput.press(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        val window = instrumentation.uiAutomation.rootInActiveWindow
        assertTrue(window.findAccessibilityNodeInfosByText(title).isNotEmpty())
        assertTrue(window.findAccessibilityNodeInfosByText("Media3").isNotEmpty())
        ClassicRemoteInput.press(android.view.KeyEvent.KEYCODE_BACK)
        scenario.onActivity { assertEquals(R.id.btnStreamDiagnostics, it.currentFocus?.id) }
    }

    @Test fun engineBadgeOpensSwitcherAndSwapsBetweenMedia3AndVlc() = withPlayer(contentType = "MOVIE") { scenario, player ->
        awaitPlaying(player)
        scenario.onActivity { activity ->
            val badge = activity.findViewById<android.widget.TextView>(R.id.btnEngineBadge)
            assertEquals(android.view.View.VISIBLE, badge.visibility)
            badge.performClick()
            assertEquals(android.view.View.VISIBLE, activity.findViewById<android.view.View>(R.id.optionSheet).visibility)
            assertEquals(
                activity.getString(R.string.player_engine_switch),
                activity.findViewById<android.widget.TextView>(R.id.tvOptionSheetTitle).text.toString()
            )
            val sheetContent = activity.findViewById<android.view.ViewGroup>(R.id.optionSheetContent)
            assertEquals(2, sheetContent.childCount)
            sheetContent.getChildAt(1).performClick()
            assertEquals(android.view.View.GONE, activity.findViewById<android.view.View>(R.id.optionSheet).visibility)
            val managerField = PlayerActivity::class.java.getDeclaredField("engineManager").apply { isAccessible = true }
            val manager = managerField.get(activity) as PlayerEngineManager
            assertTrue(manager.isUsingVlc)
            assertTrue(badge.text.toString().startsWith(activity.getString(R.string.player_engine_vlc_short)))
        }
        awaitPlaying(player)
    }

    @Test fun sleepTimerAndScreenLockWorkWithBackUnlock() = withPlayer { scenario, player ->
        awaitPlaying(player)
        scenario.onActivity { activity ->
            activity.findViewById<android.view.View>(R.id.btnSleepTimer).performClick()
            assertEquals(android.view.View.VISIBLE, activity.findViewById<android.view.View>(R.id.optionSheet).visibility)
            assertEquals(
                activity.getString(R.string.player_sleep_timer),
                activity.findViewById<android.widget.TextView>(R.id.tvOptionSheetTitle).text.toString()
            )
            val sheetContent = activity.findViewById<android.view.ViewGroup>(R.id.optionSheetContent)
            sheetContent.getChildAt(1).performClick()
            assertEquals(android.view.View.GONE, activity.findViewById<android.view.View>(R.id.optionSheet).visibility)
            assertEquals(android.view.View.VISIBLE, activity.findViewById<android.view.View>(R.id.tvSleepTimerBadge).visibility)

            activity.findViewById<android.view.View>(R.id.btnLockScreen).performClick()
            assertEquals(android.view.View.VISIBLE, activity.findViewById<android.view.View>(R.id.btnUnlockScreen).visibility)
            assertEquals(android.view.View.GONE, activity.findViewById<android.view.View>(R.id.bottomControlsBar).visibility)
        }
        ClassicRemoteInput.press(android.view.KeyEvent.KEYCODE_BACK)
        scenario.onActivity { activity ->
            assertFalse(activity.isFinishing)
            assertEquals(android.view.View.GONE, activity.findViewById<android.view.View>(R.id.btnUnlockScreen).visibility)
        }
    }

    @Test fun newerPlayerTakesOverTheStreamAndThePlaybackService() = withPlayer { scenario, player ->
        awaitPlaying(player)
        lateinit var first: PlayerActivity
        scenario.onActivity { first = it }
        // A screen above the player makes the next request create a second player, as it does
        // over a player shrunk to PiP, instead of reusing the one on top.
        context.startActivity(Intent(context, com.mo.moplayer.ui.settings.SettingsActivity::class.java)
            .putExtra("open_panel", "ABOUT").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val settings = awaitResumed<com.mo.moplayer.ui.settings.SettingsActivity> { true }
        val secondTitle = "Second local player fixture"
        instrumentation.runOnMainSync {
            settings.startActivity(Intent(settings, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_STREAM_URL, first.intent.getStringExtra(PlayerActivity.EXTRA_STREAM_URL))
                .putExtra(PlayerActivity.EXTRA_TITLE, secondTitle)
                .putExtra(PlayerActivity.EXTRA_TYPE, "MOVIE")
                .putExtra(PlayerActivity.EXTRA_CONTENT_ID, "classic-qa-local-audio-2"))
        }
        val second = awaitResumed<PlayerActivity> { it !== first }
        try {
            waitFor("previous player closed") { first.isDestroyed }
            val managerField = PlayerActivity::class.java.getDeclaredField("engineManager").apply { isAccessible = true }
            instrumentation.runOnMainSync { assertNull("Previous player kept its stream", managerField.get(first)) }
            waitFor("new player playing") {
                var playing = false
                instrumentation.runOnMainSync {
                    playing = (managerField.get(second) as? PlayerEngineManager)?.isPlaying == true
                }
                playing
            }
            val notifications = context.getSystemService(android.app.NotificationManager::class.java)
            var published: String? = null
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (published != secondTitle && SystemClock.elapsedRealtime() < deadline) {
                // Read our own MediaStyle session, as PlaybackSessionOwnershipTest does.
                @Suppress("DEPRECATION")
                val token = notifications.activeNotifications.firstOrNull { it.id == 1 }?.notification?.extras
                    ?.getParcelable<android.media.session.MediaSession.Token>(android.app.Notification.EXTRA_MEDIA_SESSION)
                published = token?.let {
                    android.media.session.MediaController(context, it).metadata
                        ?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
                }
                if (published != secondTitle) SystemClock.sleep(50)
            }
            assertEquals("The old player's teardown stopped the new playback service", secondTitle, published)
        } finally {
            instrumentation.runOnMainSync { second.finish(); settings.finish() }
            waitFor("new player closed") { second.isDestroyed }
        }
    }

    private inline fun <reified T : android.app.Activity> awaitResumed(crossinline match: (T) -> Boolean): T {
        var found: T? = null
        waitFor("${T::class.java.simpleName} resumed") {
            instrumentation.runOnMainSync {
                found = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .filterIsInstance<T>().firstOrNull { match(it) }
            }
            found != null
        }
        return requireNotNull(found)
    }

    private fun waitFor(description: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        assertTrue("Timed out waiting for $description", condition())
    }

    private fun awaitPaused(player: RunningPlayer) {
        // LibVLC pause() returns before its native state transition is observable on some TVs.
        val deadline = SystemClock.elapsedRealtime() + 5_000
        do {
            var playing = true
            instrumentation.runOnMainSync { playing = player.isPlaying }
            if (!playing) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Native playback did not pause")
    }

    private fun awaitPlaying(player: RunningPlayer) {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        do {
            var playing = false
            instrumentation.runOnMainSync { playing = player.isPlaying }
            if (playing) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Media3 did not play/resume the local PCM fixture")
    }

    private class RunningPlayer(private val value: Any, private val pauseAction: () -> Unit) {
        val playWhenReady: Boolean get() = when (value) {
            is PlayerEngineManager -> value.playWhenReady
            else -> (value as org.videolan.libvlc.MediaPlayer).isPlaying
        }
        val isPlaying: Boolean get() = when (value) {
            is PlayerEngineManager -> value.isPlaying
            else -> (value as org.videolan.libvlc.MediaPlayer).isPlaying
        }
        fun pause() = pauseAction()

    }

    private fun withPlayer(
        playerType: Int = PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER,
        contentType: String = "MOVIE",
        block: (ActivityScenario<PlayerActivity>, RunningPlayer) -> Unit,
    ) {
        val preferences = PlayerPreferences(context)
        val previous = runBlocking { preferences.getPlayerType() }
        val audio = File.createTempFile("classic-qa", ".wav", context.cacheDir)
        val bytes = 16_000 * 2 * 60
        val wav = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
        wav.putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000)
        wav.putShort(2).putShort(16).put("data".toByteArray()).putInt(bytes)
        audio.writeBytes(wav.array())
        runBlocking { preferences.setPlayerType(playerType) }
        val intent = Intent(context, PlayerActivity::class.java)
            .putExtra(PlayerActivity.EXTRA_STREAM_URL, android.net.Uri.fromFile(audio).toString())
            .putExtra(PlayerActivity.EXTRA_TITLE, "Local player regression fixture")
            .putExtra(PlayerActivity.EXTRA_TYPE, contentType)
            .putExtra(PlayerActivity.EXTRA_CONTENT_ID, "classic-qa-local-audio")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        try {
            ActivityScenario.launch<PlayerActivity>(intent).use { scenario ->
                var player: Any? = null
                var activeActivity: PlayerActivity? = null
                val deadline = SystemClock.elapsedRealtime() + 30_000
                while (player == null && SystemClock.elapsedRealtime() < deadline) {
                    scenario.onActivity { activity ->
                        activeActivity = activity
                        val field = PlayerActivity::class.java.getDeclaredField(if (playerType == PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER) "engineManager" else "mediaPlayer").apply { isAccessible = true }
                        player = field.get(activity)
                    }
                    if (player == null) SystemClock.sleep(50)
                }
                block(scenario, RunningPlayer(requireNotNull(player) { "Player activity did not initialize" }) {
                    val activity = requireNotNull(activeActivity)
                    activity.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE))
                    activity.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE))
                })
            }
        } finally {
            runBlocking { preferences.setPlayerType(previous) }
            audio.delete()
        }
    }
}
