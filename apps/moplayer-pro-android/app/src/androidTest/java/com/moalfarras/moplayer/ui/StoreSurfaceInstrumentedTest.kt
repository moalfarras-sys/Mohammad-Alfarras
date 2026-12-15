package com.moalfarras.moplayer.ui

import android.content.Intent
import android.graphics.*
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToLog
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moalfarras.moplayer.MainActivity
import com.moalfarras.moplayer.core.AppGraph
import com.moalfarras.moplayer.data.db.MoPlayerDatabase
import com.moalfarras.moplayer.data.db.ServerEntity
import com.moalfarras.moplayer.data.db.SyncStateEntity
import com.moalfarras.moplayer.ui.i18n.ArStrings
import com.moalfarras.moplayer.ui.i18n.EnStrings
import com.moalfarras.moplayer.ui.i18n.search
import com.moalfarras.moplayer.ui.i18n.home
import com.moalfarras.moplayer.data.repository.CatalogWriter
import com.moalfarras.moplayer.domain.model.*
import com.moalfarras.moplayerpro.BuildConfig
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Actual app shell + Room catalog, not a screenshot of a standalone preview component. */
@RunWith(AndroidJUnit4::class)
class StoreSurfaceInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun realLibrarySurfacesAndSystemBackWorkInBothLanguages() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        check(BuildConfig.DEBUG && context.packageName.endsWith(".debug"))
        val graph = AppGraph.get(context)
        val settings = graph.settingsRepository
        val previous = runBlocking { settings.settings.first() }
        val previousNavigation = runBlocking { settings.readNavigationState() }
        val db = MoPlayerDatabase.get(context)
        val now = System.currentTimeMillis()
        val directory = File(context.cacheDir, "store-surface-qa").apply { mkdirs() }
        val source = runBlocking { db.serverDao().upsert(ServerEntity(
            name = "MoPlayer Studio · Local demo", kind = LoginKind.M3U,
            baseUrl = "file:studio-demo.m3u", username = "", password = "", playlistUrl = "file:studio-demo.m3u",
            createdAt = now, lastSyncAt = now, host = "Local demo", accountStatus = "Active", expiryDate = 0,
            activeConnections = 0, maxConnections = 0, allowedOutputFormats = "", timezone = "",
            serverMessage = "", lastSyncSource = "m3u-file", epgUrl = "", sourceKey = "store-surface-qa-$now")) }
        try {
            val writer = CatalogWriter(db, source)
            val scenes = listOf("desert", "coast", "alpine", "forest", "aurora", "canyon")
            val englishNames = listOf("Desert Light", "Coastal Light", "Alpine Dawn", "Forest Light", "Northern Lights", "Stone and Light")
            val arabicNames = listOf("ضوء الصحراء", "ضوء الساحل", "فجر الجبال", "ضوء الغابة", "أضواء الشمال", "صخر وضوء")
            val fixtureItems = mutableListOf<MediaItem>()
            val sample = File(directory, "studio-sample.mp4")
            instrument.context.assets.open("store-scenes/studio-sample.mp4").use { input -> sample.outputStream().use { input.copyTo(it) } }
            runBlocking {
                settings.setShowWeatherWidget(false)
                settings.setShowFootballWidget(false)
                settings.setPreviewEnabled(true)
                settings.setShowTrailerPreviews(false)
                settings.setAutoPlayLastLive(false)
                settings.setMotionLevel(MotionLevel.LOW)
                settings.setPerformanceMode(PerformanceMode.QUALITY)
                settings.setUiScale(UiScale.STANDARD)
                settings.setBackgroundMode(BackgroundMode.DYNAMIC_CONTENT)
                db.syncStateDao().upsert(SyncStateEntity(source, "m3u-file", "success", now, now, now, now, 0, "", "{}", now))
                for ((index, name) in englishNames.withIndex()) {
                    val file = File(directory, "$index.png")
                    // Generated original nature stills belong only to this private
                    // test catalog. The released player ships with no media catalog.
                    instrument.context.assets.open("store-scenes/${scenes[index]}.png").use { input ->
                        file.outputStream().use { input.copyTo(it) }
                    }
                    val art = android.net.Uri.fromFile(file).toString()
                    for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) fixtureItems.add(MediaItem(
                        id = "${type.name}-$index", serverId = source, type = type, categoryId = "studio",
                        categoryName = "MoPlayer Studio", title = name,
                        streamUrl = android.net.Uri.fromFile(sample).toString(), posterUrl = art, backdropUrl = art,
                        description = "A private local demo. No media is included with the app.",
                        rating = "", durationSecs = 0, addedAt = now - index * 1000L,
                        lastModifiedAt = now - index * 1000L, serverOrder = index, containerExtension = "mp4"))
                }
                fixtureItems.forEach { writer.add(it) }
                writer.finish(listOf(ContentType.MOVIE, ContentType.SERIES), emptyList())
                db.mediaDao().toggleFavorite(source, "MOVIE-0", ContentType.MOVIE, now)
                db.mediaDao().markPlayed(source, "MOVIE-1", ContentType.MOVIE, now)
                db.mediaDao().updateWatch(source, "MOVIE-1", ContentType.MOVIE, 3_000, 8_000, now)
            }
            instrument.setInTouchMode(false)
            for (language in listOf("en", "ar")) {
                val names = if (language == "ar") arabicNames else englishNames
                runBlocking {
                    val localized = CatalogWriter(db, source)
                    fixtureItems.forEach { item -> localized.add(item.copy(
                        title = names[item.id.substringAfterLast("-").toInt()],
                        description = if (language == "ar") "عرض محلي خاص. التطبيق لا يتضمن أي محتوى." else item.description)) }
                    localized.finish(listOf(ContentType.MOVIE, ContentType.SERIES), emptyList())
                    settings.setLanguage(language)
                    settings.setThemePreset(if (language == "ar") ThemePreset.CALM else ThemePreset.CITY)
                    settings.setLastNavigationState("HOME", "", "")
                }
                ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                    var model: MainViewModel? = null
                    val deadline = SystemClock.elapsedRealtime() + 20_000
                    var ready = false
                    while (!ready && SystemClock.elapsedRealtime() < deadline) {
                        scenario.onActivity { activity ->
                            model = ViewModelProvider(activity)[MainViewModel::class.java]
                            ready = model!!.uiState.value.initialized && model!!.uiState.value.activeServer?.id == source && activity.hasWindowFocus()
                        }
                        if (!ready) SystemClock.sleep(50)
                    }
                    assertTrue("App shell never loaded its local library: $language", ready)
                    for (section in listOf(AppSection.HOME, AppSection.MOVIES, AppSection.SERIES, AppSection.FAVORITES, AppSection.SEARCH, AppSection.SETTINGS)) {
                        scenario.onActivity {
                            if (section == AppSection.SEARCH) model!!.setSearch(names.first().dropLast(1)) else model!!.select(section)
                        }
                        // Model state can precede Compose's committed frame. Assert the
                        // actual screen semantics before capturing or accepting this case.
                        val strings = if (language == "ar") ArStrings else EnStrings
                        val expected = when (section) {
                            AppSection.HOME -> strings.home.rowResumeVod
                            AppSection.MOVIES -> strings.navMovies
                            AppSection.SERIES -> strings.navSeries
                            AppSection.FAVORITES -> strings.navFavorites
                            AppSection.SEARCH -> strings.navSearch
                            else -> strings.navSettings
                        }
                        try {
                            compose.waitUntil(10_000) {
                                val viewport = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                                compose.onAllNodesWithText(expected, useUnmergedTree = true).fetchSemanticsNodes().any { node ->
                                    val bounds = node.boundsInRoot
                                    // A matching dock label on the old screen is not its heading.
                                    bounds.width > 0 && bounds.top >= 0 && bounds.bottom <= viewport.bottom &&
                                        (section == AppSection.HOME || bounds.top < viewport.height * 0.3f)
                                }
                            }
                            if (section in listOf(AppSection.MOVIES, AppSection.SERIES, AppSection.FAVORITES, AppSection.SEARCH)) {
                                compose.waitUntil(10_000) {
                                    compose.onAllNodesWithText(names.first(), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                                }
                            }
                            if (section == AppSection.SEARCH) {
                                compose.onNode(hasText(strings.search.sectionSeries) and isSelectable()).performClick()
                                compose.waitUntil(5_000) {
                                    model!!.uiState.value.searchType == ContentType.SERIES &&
                                        compose.onAllNodesWithText(names.first(), useUnmergedTree = true)
                                            .fetchSemanticsNodes().size == 1
                                }
                            }
                            compose.waitForIdle()
                        } catch (failure: Throwable) {
                            compose.onRoot(useUnmergedTree = true).printToLog("StoreSurfaceQA")
                            val image = instrument.uiAutomation.takeScreenshot()
                            File(context.getExternalFilesDir(null), "pro-failed-${section.name.lowercase()}-$language.png").outputStream().use {
                                image.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                            image.recycle()
                            throw AssertionError("Rendered screen not ready: $section/$language, expected a visible heading: $expected", failure)
                        }
                        scenario.onActivity { activity ->
                            assertEquals(section, model!!.uiState.value.section)
                            assertNull("Unexpected block in the real app", model!!.uiState.value.appBlock)
                            assertFalse(activity.isFinishing)
                            assertTrue(activity.hasWindowFocus())
                        }
                        if (InstrumentationRegistry.getArguments().getString("screenshots") == "true") {
                            // Semantics can already contain the first poster while the display still
                            // shows the loading frame. Allow one more submitted frame for presentation.
                            if (Build.VERSION.SDK_INT >= 29) {
                                repeat(2) {
                                    val committed = CountDownLatch(1)
                                    scenario.onActivity { activity ->
                                        val view = activity.window.decorView
                                        if (view.isHardwareAccelerated) {
                                            view.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
                                            view.postInvalidateOnAnimation()
                                        } else {
                                            view.postOnAnimation { committed.countDown() }
                                        }
                                    }
                                    assertTrue("No frame submitted for $section/$language", committed.await(5, TimeUnit.SECONDS))
                                }
                            }
                            val image = instrument.uiAutomation.takeScreenshot()
                            File(context.getExternalFilesDir(null), "pro-${section.name.lowercase()}-$language.png").outputStream().use {
                                image.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                            image.recycle()
                        }
                    }
                    val down = SystemClock.uptimeMillis()
                    for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) assertTrue(instrument.uiAutomation.injectInputEvent(
                        KeyEvent(down, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_BACK, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_DPAD), true))
                    // Accessibility can be idle before the navigation flow emits on API 29.
                    // Wait for that one Back action to reach the actual Home surface.
                    compose.waitUntil(10_000) {
                        model!!.uiState.value.section == AppSection.HOME &&
                            compose.onAllNodesWithText(
                                if (language == "ar") ArStrings.home.rowResumeVod else EnStrings.home.rowResumeVod,
                                useUnmergedTree = true,
                            ).fetchSemanticsNodes().any { it.boundsInRoot.width > 0 }
                    }
                }
            }
        } finally {
            runBlocking {
                graph.iptvRepository.deleteServer(source)
                settings.setLanguage(previous.languageTag)
                settings.setThemePreset(previous.themePreset)
                settings.setShowWeatherWidget(previous.showWeatherWidget)
                settings.setShowFootballWidget(previous.showFootballWidget)
                settings.setPreviewEnabled(previous.previewEnabled)
                settings.setShowTrailerPreviews(previous.showTrailerPreviews)
                settings.setAutoPlayLastLive(previous.autoPlayLastLive)
                settings.setMotionLevel(previous.motionLevel)
                settings.setPerformanceMode(previous.performanceMode)
                settings.setUiScale(previous.uiScale)
                settings.setBackgroundMode(previous.backgroundMode)
                settings.setLastNavigationState(previousNavigation.section, previousNavigation.focusState, previousNavigation.categoryState)
            }
            directory.deleteRecursively()
        }
    }
}
