package com.mo.moplayer

import android.content.Intent
import android.graphics.*
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import com.mo.moplayer.data.local.MoPlayerDatabase
import com.mo.moplayer.data.repository.IptvRepository
import com.mo.moplayer.data.local.entity.SeriesEntity
import com.mo.moplayer.data.local.entity.WatchHistoryEntity
import com.mo.moplayer.ui.home.adapters.ContentRowAdapter
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mo.moplayer.data.weather.WeatherService
import com.mo.moplayer.ui.living.sky.LivingSkyView
import com.mo.moplayer.ui.living.sky.SkyConditions
import com.mo.moplayer.ui.living.sky.SkyLayer
import com.mo.moplayer.ui.living.sky.SkyQuality
import com.mo.moplayer.ui.home.HomeActivity
import com.mo.moplayer.util.DisplayScale
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exercises the real imported library, home layout and D-pad. All art/media is a local QA fixture. */
@RunWith(AndroidJUnit4::class)
class ClassicHomeVisualTest {
    private fun visibleCard(rail: RecyclerView): View? {
        val manager = rail.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        return manager.findViewByPosition(manager.findFirstCompletelyVisibleItemPosition())
    }

    @Test fun homeFitsEveryInterfaceSizeAndLanguageAndKeepsRemoteFocus() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = (context.applicationContext as MoPlayerApp).iptvRepository
        val args = InstrumentationRegistry.getArguments()
        val keep = BuildConfig.DEBUG && args.getString("keepFixtures") == "true"
        val previousSize = DisplayScale.interfaceSize(context)
        val previousLanguage = DisplayScale.language(context)
        val previousSource = runBlocking { repository.getActiveServerSync() }
        val files = File(context.cacheDir, "classic-visual-qa").apply { mkdirs() }
        val names = listOf("BLUE HORIZON", "رحلة إلى النجوم", "AFTER THE RAIN", "أحلام المدينة", "NORTH SHORE", "أضواء الليل")
        val colors = intArrayOf(0xff315d92.toInt(), 0xff475889.toInt(), 0xff377870.toInt(), 0xff92623c.toInt(), 0xff4d7495.toInt(), 0xff5d4779.toInt())
        val playlist = buildString {
            appendLine("#EXTM3U")
            repeat(18) { index ->
                val poster = File(files, "poster-$index.jpg")
                val bitmap = Bitmap.createBitmap(480, 720, Bitmap.Config.RGB_565)
                val canvas = Canvas(bitmap)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                paint.shader = LinearGradient(0f, 0f, 480f, 720f, colors[index % 6], 0xff070f21.toInt(), Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, 480f, 720f, paint)
                paint.shader = null; paint.color = 0x22ffffff
                canvas.drawCircle(325f, 210f, 150f, paint)
                paint.color = 0xff10233c.toInt()
                val path = Path().apply { moveTo(0f, 520f); lineTo(180f, 280f); lineTo(390f, 560f); lineTo(480f, 400f); lineTo(480f, 720f); lineTo(0f, 720f); close() }
                canvas.drawPath(path, paint)
                paint.color = Color.WHITE; paint.textSize = 22f; paint.textAlign = Paint.Align.CENTER
                canvas.drawText("MoPlayer • QA ${index + 1}", 240f, 655f, paint)
                poster.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }; bitmap.recycle()
                appendLine("#EXTINF:-1 tvg-logo=\"${android.net.Uri.fromFile(poster)}\" group-title=\"Cinema • السينما\",${names[index % 6]}")
                appendLine("http://127.0.0.1:18820/movie/$index.mp4")
            }
            repeat(8) { index ->
                appendLine("#EXTINF:-1 group-title=\"Live • مباشر\",MoPlayer Live ${index + 1}")
                appendLine("http://127.0.0.1:18820/live/$index.m3u8")
            }
        }
        val sourceId = requireNotNull(runBlocking { repository.importM3uPlaylist(playlist, "Classic local visual QA") }.data)
        // Use the injected application's Room owner so fixture writes exercise its real
        // invalidation/Flow path. A second Room instance would bypass that notification.
        val fixtureDb = IptvRepository::class.java.getDeclaredField("database").run {
            isAccessible = true
            get(repository) as MoPlayerDatabase
        }
        val historyIds = mutableListOf<String>()
        runBlocking {
            fixtureDb.seriesDao().insertSeries((0 until 8).map { index -> SeriesEntity(
                seriesId = "${sourceId}_qa_series_$index", serverId = sourceId,
                originalSeriesId = index, name = "Series • مسلسل ${index + 1}",
                cover = android.net.Uri.fromFile(File(files, "poster-$index.jpg")).toString(),
                rating = 7.0 + index / 5.0, releaseDate = "2026-03-01",
                lastModified = System.currentTimeMillis() + index) })
            repository.getRecentlyAddedMovies(sourceId, 6).first().forEachIndexed { index, movie ->
                val id = "${movie.movieId}_MOVIE"
                historyIds += id
                fixtureDb.watchHistoryDao().insertOrUpdate(WatchHistoryEntity(id, movie.movieId, "MOVIE", movie.name,
                    movie.streamIcon, 30_000, 120_000, false, System.currentTimeMillis() + index))
            }
        }
        try {
            instrumentation.setInTouchMode(false)
            for (language in listOf("en", "ar")) for (size in DisplayScale.InterfaceSize.entries) {
                DisplayScale.setLanguage(context, language)
                DisplayScale.setInterfaceSize(context, size)
                ActivityScenario.launch<HomeActivity>(Intent(context, HomeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)).use { scenario ->
                    val deadline = SystemClock.elapsedRealtime() + 15_000
                    var ready = false
                    while (!ready && SystemClock.elapsedRealtime() < deadline) {
                        scenario.onActivity { activity ->
                            val rowsReady = (activity.findViewById<RecyclerView>(R.id.rvContent).adapter?.itemCount ?: 0) == 3
                            val clockReady = activity.findViewById<android.widget.TextView>(R.id.tvMinute2).text.isNotBlank()
                            ready = rowsReady && clockReady && activity.hasWindowFocus() &&
                                activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                        }
                        if (!ready) SystemClock.sleep(100)
                    }
                    assertTrue("Imported home library did not load: $language/$size", ready)
                    instrumentation.waitForIdleSync()
                    scenario.onActivity { activity ->
                        val root = activity.window.decorView
                        val dock = activity.findViewById<View>(R.id.dockHome)
                        val settings = activity.findViewById<View>(R.id.dockSettings)
                        val bounds = Rect()
                        for (view in listOf(dock, settings, activity.findViewById(R.id.btnSearch))) {
                            assertTrue("Clipped action $language/$size", view.getGlobalVisibleRect(bounds))
                            // Focus scales the visible rectangle above the resting layout height.
                            assertTrue("Clipped height $language/$size", bounds.height() >= view.height - 1)
                            assertTrue(bounds.left >= 0 && bounds.right <= root.width)
                        }
                        assertEquals(if (language == "ar") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR, root.layoutDirection)
                        for (id in listOf(R.id.tvHour1, R.id.tvHour2, R.id.tvMinute1, R.id.tvMinute2)) {
                            val digit = activity.findViewById<android.widget.TextView>(id)
                            assertTrue(digit.isShown && digit.text.toString().matches(Regex("[0-9]")))
                        }
                        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.topSignalBar).visibility)
                        assertEquals(View.GONE, activity.findViewById<View>(R.id.previewInfoPanel).visibility)
                        val rows = activity.findViewById<RecyclerView>(R.id.rvContent)
                        val adapter = rows.adapter as ContentRowAdapter
                        assertEquals(listOf("recent_movies", "recent_series", "continue_watching"), adapter.currentList.map { it.id })
                        assertEquals("All three shelves must fit together: $language/$size", 3, rows.childCount)
                        for (index in 0 until rows.childCount) {
                            val row = rows.getChildAt(index)
                            assertTrue("Shelf disappeared: $language/$size", row.getGlobalVisibleRect(bounds))
                            assertEquals("Shelf clipped: $language/$size", row.height, bounds.height())
                        }
                        if (language == "en" && size == DisplayScale.InterfaceSize.STANDARD) {
                            val holder = rows.getChildViewHolder(rows.getChildAt(0)) as ContentRowAdapter.RowViewHolder
                            val rail = rows.getChildAt(0).findViewById<RecyclerView>(R.id.rvRowItems)
                            val card = rail.findViewHolderForAdapterPosition(0) as com.mo.moplayer.ui.home.adapters.ContentItemAdapter.ItemViewHolder
                            val poster = card.itemView.findViewById<android.widget.ImageView>(R.id.ivPoster)
                            val original = poster.drawable
                            val sentinel = android.graphics.drawable.ColorDrawable(Color.BLUE)
                            poster.setImageDrawable(sentinel)
                            val item = holder.itemAdapter.currentList.first()
                            card.bind(item.copy(progress = 42), 0)
                            assertSame("A progress update flashed/reloaded the same cover", sentinel, poster.drawable)
                            assertEquals(42, card.itemView.findViewById<android.widget.ProgressBar>(R.id.progressWatch).progress)
                            poster.setImageDrawable(original)
                            card.bind(item, 0)
                        }
                        assertTrue(dock.requestFocus())
                    }
                    // Reflow an actual shorter viewport (e.g. older phone system/navigation insets).
                    var originalViewportHeight = 0
                    scenario.onActivity { activity ->
                        originalViewportHeight = activity.findViewById<View>(R.id.rvContent).height
                        val container = activity.findViewById<View>(R.id.mainContentContainer)
                        // System bars own the padding and can redispatch on phones during reflow.
                        val params = container.layoutParams as android.view.ViewGroup.MarginLayoutParams
                        params.bottomMargin += (16 * activity.resources.displayMetrics.density).toInt()
                        container.layoutParams = params
                    }
                    var insetFits = false
                    val insetDeadline = SystemClock.elapsedRealtime() + 5_000
                    while (!insetFits && SystemClock.elapsedRealtime() < insetDeadline) {
                        scenario.onActivity { activity ->
                            val rows = activity.findViewById<RecyclerView>(R.id.rvContent)
                            val bounds = Rect()
                            insetFits = rows.height in 1 until originalViewportHeight && rows.childCount == 3 &&
                                (0 until rows.childCount).all { index ->
                                    val row = rows.getChildAt(index)
                                    val rowFits = row.getGlobalVisibleRect(bounds) && bounds.height() == row.height
                                    val title = visibleCard(row.findViewById(R.id.rvRowItems))
                                        ?.findViewById<android.widget.TextView>(R.id.tvTitle)
                                    rowFits && title != null && title.getGlobalVisibleRect(bounds) && bounds.height() >= title.height - 1
                                }
                        }
                        if (!insetFits) SystemClock.sleep(50)
                    }
                    if (!insetFits) scenario.onActivity { activity ->
                        val rows = activity.findViewById<RecyclerView>(R.id.rvContent)
                        val sizes = (0 until rows.childCount).map { index ->
                            val row = rows.getChildAt(index)
                            val title = visibleCard(row.findViewById(R.id.rvRowItems))
                                ?.findViewById<View>(R.id.tvTitle)
                            val bounds = Rect()
                            row.getGlobalVisibleRect(bounds)
                            val rowVisible = bounds.height()
                            title?.getGlobalVisibleRect(bounds)
                            "row=${row.height}/$rowVisible title=${title?.height}/${bounds.height()}"
                        }
                        org.junit.Assert.fail("Shorter viewport clipped a shelf: $language/$size viewport=$originalViewportHeight->${rows.height} $sizes")
                    }
                    // Real remote browsing must keep the background stable and each rail reachable.
                    scenario.onActivity { activity ->
                        val rows = activity.findViewById<RecyclerView>(R.id.rvContent)
                        val rail = rows.getChildAt(0).findViewById<RecyclerView>(R.id.rvRowItems)
                        assertTrue("A visible card must receive remote focus", visibleCard(rail)?.requestFocus() == true)
                    }
                    val backward = if (language == "ar") KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                    val forward = if (language == "ar") KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
                    ClassicRemoteInput.press(backward)
                    scenario.onActivity { activity ->
                        val rows = activity.findViewById<RecyclerView>(R.id.rvContent)
                        assertTrue("Rail edge lost focus: $language/$size", rows.getChildAt(0).hasFocus())
                    }
                    var isWideScreen = false
                    var initialTitle = ""
                    scenario.onActivity { activity ->
                        isWideScreen = activity.resources.configuration.screenWidthDp >= 560
                    }
                    if (isWideScreen && language == "en" && size == DisplayScale.InterfaceSize.STANDARD) {
                        scenario.onActivity { activity ->
                            val spotlight = activity.findViewById<View>(R.id.btnSpotlightPill)
                            val rows = activity.findViewById<View>(R.id.rvContent)
                            assertEquals(View.VISIBLE, spotlight.visibility)
                            val sRect = Rect()
                            val rRect = Rect()
                            assertTrue(spotlight.getGlobalVisibleRect(sRect))
                            assertTrue(rows.getGlobalVisibleRect(rRect))
                            assertFalse("Spotlight must never overlap content rows", Rect.intersects(sRect, rRect))
                            initialTitle = activity.findViewById<android.widget.TextView>(R.id.spotlightTitle).text.toString()
                        }
                        ClassicRemoteInput.press(forward)
                        val reactDeadline = SystemClock.elapsedRealtime() + 2_000
                        var reacted = false
                        while (!reacted && SystemClock.elapsedRealtime() < reactDeadline) {
                            scenario.onActivity { activity ->
                                val focusedTitle = activity.currentFocus?.findViewById<android.widget.TextView>(R.id.tvTitle)?.text?.toString().orEmpty()
                                val spotTitle = activity.findViewById<android.widget.TextView>(R.id.spotlightTitle).text.toString()
                                reacted = focusedTitle.isNotBlank() && spotTitle == focusedTitle && spotTitle != initialTitle
                            }
                            if (!reacted) SystemClock.sleep(50)
                        }
                        assertTrue("Spotlight did not react to newly focused poster", reacted)
                        ClassicRemoteInput.press(backward)
                    }
                    repeat(2) { index ->
                        ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_DOWN)
                        scenario.onActivity { activity ->
                            val rows = activity.findViewById<RecyclerView>(R.id.rvContent)
                            assertTrue("Next shelf unreachable: $language/$size", rows.getChildAt(index + 1).hasFocus())
                            assertEquals(View.GONE, activity.findViewById<View>(R.id.previewContainer).visibility)
                            assertEquals(View.GONE, activity.findViewById<View>(R.id.previewInfoPanel).visibility)
                        }
                    }
                    if (isWideScreen && language == "en" && size == DisplayScale.InterfaceSize.STANDARD) {
                        // Reach the lens as a viewer would so the Home focus guard sees a remote key.
                        repeat(3) { ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_UP) }
                        var onNotification = false
                        scenario.onActivity { activity ->
                            onNotification = activity.currentFocus?.id == R.id.newContentBadge
                        }
                        if (onNotification) ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_UP)
                        scenario.onActivity {
                            assertEquals("Lens strip unreachable from content rows", R.id.btnLensOverview, it.currentFocus?.id)
                        }
                        ClassicRemoteInput.press(backward)
                        scenario.onActivity { assertEquals("Spotlight unreachable from lens strip", R.id.btnSpotlightPill, it.currentFocus?.id) }
                        ClassicRemoteInput.press(forward)
                        scenario.onActivity { activity ->
                            val rows = activity.findViewById<RecyclerView>(R.id.rvContent)
                            assertTrue("Focus must return from Spotlight to content rows", rows.hasFocus())
                            val lastRowRail = rows.getChildAt(2).findViewById<RecyclerView>(R.id.rvRowItems)
                            assertTrue(visibleCard(lastRowRail)?.requestFocus() == true)
                        }
                    }
                    ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_DOWN)
                    scenario.onActivity { assertEquals(R.id.dockHome, it.currentFocus?.id) }
                    if (language == "en" && size == DisplayScale.InterfaceSize.STANDARD) {
                        val resume = runBlocking { fixtureDb.watchHistoryDao().getHomeContinueWatching().first().first() }
                        runBlocking { fixtureDb.watchHistoryDao().insertOrUpdate(resume.copy(positionMs = 60_000)) }
                        val progressDeadline = SystemClock.elapsedRealtime() + 5_000
                        var updated = false
                        while (!updated && SystemClock.elapsedRealtime() < progressDeadline) {
                            scenario.onActivity { activity ->
                                val rows = activity.findViewById<RecyclerView>(R.id.rvContent)
                                val row = (rows.adapter as ContentRowAdapter).currentList.first { it.id == "continue_watching" }
                                val updatedItem = row.items.first { it.id == resume.contentId }
                                val spotlight = activity.findViewById<View>(R.id.btnSpotlightPill)
                                val spotlightUpdated = !spotlight.isShown || (
                                    activity.findViewById<android.widget.TextView>(R.id.spotlightTitle).text == updatedItem.title &&
                                        activity.findViewById<android.widget.ProgressBar>(R.id.spotlightProgress).progress == 50 &&
                                        activity.findViewById<android.widget.TextView>(R.id.spotlightActionLabel).text ==
                                        activity.getString(R.string.spotlight_cta_resume, 50)
                                    )
                                updated = updatedItem.progress == 50 && spotlightUpdated
                                assertEquals("A progress update stole remote focus", R.id.dockHome, activity.currentFocus?.id)
                            }
                            if (!updated) SystemClock.sleep(50)
                        }
                        assertTrue("Resume shelf and spotlight must both reflect updated watch progress", updated)
                    }
                    val direction = if (language == "ar") KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
                    repeat(6) {
                        ClassicRemoteInput.press(direction)
                        scenario.onActivity { assertNotNull("Lost remote focus $language/$size", it.currentFocus) }
                    }
                    scenario.onActivity { assertEquals("Settings unreachable from dock $language/$size", R.id.dockSettings, it.currentFocus?.id) }
                    if (size == DisplayScale.InterfaceSize.STANDARD) {
                        // Living screensaver: covers Home, swallows the key that closes it and gives focus back.
                        scenario.onActivity { it.showScreensaverNow() }
                        SystemClock.sleep(2_500)
                        scenario.onActivity {
                            assertTrue("Screensaver did not open $language", it.isScreensaverShowing())
                        }
                        if (args.getString("screenshots") == "true") {
                            val shot = instrumentation.uiAutomation.takeScreenshot()
                            File(context.getExternalFilesDir(null), "classic-home-screensaver-$language.png").outputStream().use {
                                shot.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                            shot.recycle()
                        }
                        ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_UP)
                        instrumentation.waitForIdleSync()
                        scenario.onActivity { activity ->
                            assertFalse("Screensaver ignored the remote $language", activity.isScreensaverShowing())
                            val homeRoot = activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
                            assertEquals("Home stayed hidden $language", 1f, homeRoot.alpha, 0.001f)
                            assertEquals("Closing key leaked to Home or focus was lost $language", R.id.dockSettings, activity.currentFocus?.id)
                        }
                    }
                    if (args.getString("weatherGallery") == "true" && language == "ar" &&
                        size == DisplayScale.InterfaceSize.STANDARD) {
                        captureWeatherGallery(scenario)
                    }
                    if (args.getString("themeGallery") == "true" && language == "en" &&
                        size == DisplayScale.InterfaceSize.STANDARD) {
                        captureThemeGallery(scenario)
                    }
                    if (args.getString("recordRain") == "true" && language == "ar" &&
                        size == DisplayScale.InterfaceSize.STANDARD) {
                        scenario.onActivity { activity ->
                            val sky = activity.findViewById<LivingSkyView>(R.id.livingSky)
                            sky.visibility = View.VISIBLE
                            sky.setRendering(SkyLayer.FULL, SkyQuality.HIGH, lightning = false)
                            sky.setConditions(SkyConditions(WeatherService.WeatherCategory.RAINY, true,
                                windKph = 18.0, windDegree = 250, precipMm = 4.0, cloud = 85, humidity = 92))
                            sky.triggerWiper()
                            android.util.Log.i("ClassicWeatherQA", "Rain scene ready")
                        }
                        SystemClock.sleep(10_000)
                    }
                    if (args.getString("screenshots") == "true") {
                        SystemClock.sleep(800)
                        val shot = instrumentation.uiAutomation.takeScreenshot()
                        File(context.getExternalFilesDir(null), "classic-home-$language-${size.key}.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        shot.recycle()
                    }
                }
            }
        } finally {
            if (!keep) {
                runBlocking { repository.deleteServer(sourceId); previousSource?.let { repository.setActiveServer(it.id) } }
                runBlocking { historyIds.forEach { fixtureDb.watchHistoryDao().deleteById(it) } }
                files.deleteRecursively()
            }
            // The application owns fixtureDb; closing it would break subsequent player tests.
            DisplayScale.setInterfaceSize(context, previousSize)
            DisplayScale.setLanguage(context, previousLanguage)
        }
    }
    /** One Home screenshot per look, restoring the user's look afterwards. */
    private fun captureThemeGallery(scenario: ActivityScenario<HomeActivity>) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var theme: com.mo.moplayer.util.ThemeManager
        scenario.onActivity { theme = it.themeManager }
        val previous = theme.appearance.value
        try {
            for (look in com.mo.moplayer.ui.common.design.ClassicAppearance.entries) {
                runBlocking { theme.setAppearance(look) }
                instrumentation.waitForIdleSync()
                SystemClock.sleep(1_200)
                val shot = instrumentation.uiAutomation.takeScreenshot()
                File(instrumentation.targetContext.getExternalFilesDir(null),
                    "classic-home-theme-${look.name.lowercase(java.util.Locale.ROOT)}.png").outputStream().use {
                    shot.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                shot.recycle()
            }
        } finally {
            runBlocking { theme.setAppearance(previous) }
        }
    }

    private fun captureWeatherGallery(scenario: ActivityScenario<HomeActivity>) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var weather: WeatherService
        scenario.onActivity { weather = it.weatherService }
        check(!runBlocking { weather.weatherDebugEnabled.first() }) { "Weather Lab is already in use" }
        val hour = 3_600_000L
        val now = System.currentTimeMillis()
        val scenes = WeatherService.WeatherCategory.entries.map { it.name.lowercase(java.util.Locale.ROOT) to it } +
            listOf("night", "dawn", "dusk", "golden").map { it to WeatherService.WeatherCategory.CLEAR } +
            listOf("rain-night" to WeatherService.WeatherCategory.RAINY, "snow-night" to WeatherService.WeatherCategory.SNOWY)
        try {
            for ((name, category) in scenes) {
                val day = !name.contains("night") && name != "dusk"
                val cloud = when (category) {
                    WeatherService.WeatherCategory.CLEAR -> if (name == "clear") 30 else 10
                    else -> 85
                }
                runBlocking {
                    weather.applyWeatherDebugOverride(WeatherService.WeatherDebugOverride(
                        category, day, 8, 7, 75, 12.0, 245, 16.0,
                        if (category == WeatherService.WeatherCategory.RAINY) 4.0 else 0.0, cloud))
                }
                instrumentation.waitForIdleSync()
                val (rise, set) = when (name) {
                    "dawn" -> now - 10 * 60_000L to now + 11 * hour
                    "golden" -> now - 10 * hour to now + 50 * 60_000L
                    "dusk" -> now - 12 * hour to now - 12 * 60_000L
                    else -> if (day) now - 6 * hour to now + 6 * hour else now - 18 * hour to now - 6 * hour
                }
                scenario.onActivity { activity ->
                    val sky = activity.findViewById<LivingSkyView>(R.id.livingSky)
                    assertTrue("Living sky hidden for $name", sky.isShown)
                    sky.setRendering(SkyLayer.FULL, SkyQuality.HIGH, lightning = true)
                    sky.setConditions(SkyConditions(category, day, now, rise, set, "UTC", 16.0, 245,
                        if (category == WeatherService.WeatherCategory.RAINY) 4.0 else 0.0, cloud, 75))
                    if (category == WeatherService.WeatherCategory.RAINY) sky.triggerWiper()
                }
                // Let palettes settle, particles spread out and the wiper start its sweep.
                SystemClock.sleep(if (category == WeatherService.WeatherCategory.RAINY) 2600 else 2400)
                val frame = instrumentation.uiAutomation.takeScreenshot()
                File(instrumentation.targetContext.getExternalFilesDir(null), "weather-scene-$name.png")
                    .outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 100, it) }
                frame.recycle()
            }
        } finally {
            runBlocking { weather.clearWeatherDebugOverride() }
        }
    }

}
