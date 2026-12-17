package com.mo.moplayer

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.ui.setup.LivingSetupActivity
import com.mo.moplayer.util.DisplayScale
import com.mo.moplayer.util.PlayerPreferences
import com.mo.moplayer.util.TvUiPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Walks the Classic 3.0 setup with the remote and proves each choice reaches its real store. */
@RunWith(AndroidJUnit4::class)
class ClassicLivingSetupTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun remoteWalksEveryStepAndPersistsChoices() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        val language = args.getString("language") ?: "en"
        val previousLanguage = DisplayScale.language(context)
        DisplayScale.setLanguage(context, language)
        instrumentation.setInTouchMode(false)
        val scenario = ActivityScenario.launch<LivingSetupActivity>(LivingSetupActivity.intent(context, firstSetup = false))
        lateinit var activity: LivingSetupActivity
        scenario.onActivity { activity = it }
        val tvUi = activity.tvUi
        val player = activity.playerPreferences
        val theme = activity.themeManager
        val before = runBlocking {
            Snapshot(theme.appearance.value, tvUi.clockFormat.first(), tvUi.layoutStyle.first(), tvUi.posterSize.first(),
                tvUi.animationsEnabled.first(), player.playerType.first(), player.playbackProfile.first())
        }
        val res = DisplayScale.localized(context)
        val shots = args.getString("screenshots") == "true"
        fun capture(name: String) {
            if (!shots) return
            SystemClock.sleep(1400)
            val frame = instrumentation.uiAutomation.takeScreenshot()
            File(context.getExternalFilesDir(null), "living-setup-$language-$name.png").outputStream().use {
                frame.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            frame.recycle()
        }
        fun waitFor(text: String) = compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        // Keys are only sent once the step has given focus to its first choice, as a remote user would see it.
        fun focusOn(text: String) = compose.waitUntil(8_000) {
            compose.onAllNodes(hasText(text, substring = true) and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        fun next() {
            compose.onNodeWithText(res.getString(R.string.living_setup_next)).performClick()
            compose.waitForIdle()
        }
        val sideways = if (language == "ar") KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        try {
            waitFor(res.getString(R.string.living_language_title))
            capture("1-language")
            next()

            waitFor(res.getString(R.string.living_look_title))
            focusOn(res.getString(R.string.pack_aurora))
            ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_DOWN) // Aurora -> Arctic glass pack
            focusOn(res.getString(R.string.pack_arctic))
            ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_CENTER)
            capture("2-look")
            next()

            waitFor(res.getString(R.string.living_sky_title))
            compose.onNodeWithText(res.getString(R.string.living_preview_storm)).performClick()
            capture("3-sky-storm")
            compose.onNodeWithText(res.getString(R.string.living_preview_snow)).performClick()
            capture("3-sky-snow")
            compose.onNodeWithText(res.getString(R.string.living_preview_rain)).performClick()
            capture("3-sky-rain")
            next()

            waitFor(res.getString(R.string.living_clock_title))
            focusOn(res.getString(R.string.settings_clock_format_24))
            ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_DOWN) // 24h -> 12h
            focusOn(res.getString(R.string.settings_clock_format_12))
            ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_CENTER)
            capture("4-clock")
            next()

            waitFor(res.getString(R.string.living_library_title))
            focusOn(res.getString(R.string.living_layout_rows))
            ClassicRemoteInput.press(sideways) // Rows -> Grid
            focusOn(res.getString(R.string.living_layout_grid))
            ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_CENTER)
            capture("5-library")
            next()

            waitFor(res.getString(R.string.living_player_title))
            focusOn(res.getString(R.string.player_engine_vlc))
            ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_DOWN) // LibVLC -> Media3
            focusOn(res.getString(R.string.player_engine_media3))
            ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_CENTER)
            capture("6-player")
            next()

            waitFor(res.getString(R.string.living_motion_title))
            capture("7-motion")
            next()

            waitFor(res.getString(R.string.living_parental_title))
            capture("8-parental")
            next()

            waitFor(res.getString(R.string.living_ready_title))
            // AnimatedContent can still expose the previous step or Skip before Finish takes focus.
            focusOn(res.getString(R.string.living_setup_finish))
            capture("9-ready")
            ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_CENTER) // "Enter MoPlayer" owns first focus

            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (scenario.state != Lifecycle.State.DESTROYED && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
            assertEquals("Setup did not close after applying", Lifecycle.State.DESTROYED, scenario.state)
            runBlocking {
                assertEquals(ClassicAppearance.GLASS, theme.appearance.value)
                assertEquals(TvUiPreferences.ClockFormat.HOUR_12, tvUi.clockFormat.first())
                assertEquals(TvUiPreferences.LayoutStyle.GRID, tvUi.layoutStyle.first())
                assertEquals(PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER, player.playerType.first())
            }
        } finally {
            scenario.close()
            runBlocking {
                theme.setAppearance(before.mode)
                tvUi.setClockFormat(before.clock)
                tvUi.setLayoutStyle(before.layout)
                tvUi.setPosterSize(before.poster)
                tvUi.setAnimationsEnabled(before.motion)
                player.setPlayerType(before.engine)
                player.setPlaybackProfile(before.profile)
            }
            DisplayScale.setLanguage(context, previousLanguage)
        }
    }

    private data class Snapshot(
        val mode: ClassicAppearance,
        val clock: TvUiPreferences.ClockFormat,
        val layout: TvUiPreferences.LayoutStyle,
        val poster: TvUiPreferences.PosterSize,
        val motion: Boolean,
        val engine: Int,
        val profile: Int
    )
}
