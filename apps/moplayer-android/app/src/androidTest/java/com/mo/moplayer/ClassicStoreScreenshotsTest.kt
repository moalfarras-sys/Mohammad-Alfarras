package com.mo.moplayer

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mo.moplayer.data.local.MoPlayerDatabase
import com.mo.moplayer.data.local.entity.EpgEntity
import com.mo.moplayer.data.local.entity.EpisodeEntity
import com.mo.moplayer.data.local.entity.SeriesEntity
import com.mo.moplayer.data.local.entity.WatchHistoryEntity
import com.mo.moplayer.data.repository.IptvRepository
import com.mo.moplayer.data.weather.WeatherService
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.ui.home.HomeActivity
import com.mo.moplayer.ui.livetv.LiveTvActivity
import com.mo.moplayer.ui.movies.MovieDetailActivity
import com.mo.moplayer.ui.movies.MoviesActivity
import com.mo.moplayer.ui.series.SeriesDetailActivity
import com.mo.moplayer.util.DisplayScale
import com.mo.moplayer.util.ThemeManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Google Play screenshots of the real app with a private demo catalog: original nature scenes
 * (from the Pro store package, test APK only), original titles and fictional channels. Nothing
 * here ships in the app. Run on a TV and a phone emulator:
 *
 * am instrument -w -e class com.mo.moplayer.ClassicStoreScreenshotsTest -e storeShots true
 *   -e language en|ar com.mo.moplayer.debug.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Pull /sdcard/Android/data/com.mo.moplayer.debug/files/store-*.png afterwards.
 */
@RunWith(AndroidJUnit4::class)
class ClassicStoreScreenshotsTest {

    private data class Title(val scene: String, val left: Boolean, val en: String, val ar: String, val year: String, val rating: Double, val minutes: Int)

    private val films = listOf(
        Title("desert", false, "Desert Light", "ضوء الصحراء", "2026", 8.4, 94),
        Title("aurora", false, "Northern Glow", "وهج الشمال", "2025", 8.7, 102),
        Title("coast", false, "The Long Coast", "الساحل الطويل", "2026", 7.9, 88),
        Title("alpine", false, "Alpine Morning", "صباح جبلي", "2024", 8.1, 112),
        Title("forest", false, "Forest Hours", "ساعات الغابة", "2025", 7.6, 79),
        Title("canyon", false, "Red Canyon", "الوادي الأحمر", "2026", 8.2, 97),
        Title("desert", true, "Quiet Dunes", "كثبان هادئة", "2023", 7.4, 86),
        Title("aurora", true, "Polar Night", "ليل قطبي", "2024", 8.0, 91),
        Title("coast", true, "Tide Lines", "خطوط المد", "2025", 7.7, 83),
        Title("alpine", true, "Snow Line", "خط الثلج", "2026", 8.3, 105),
        Title("forest", true, "Green Silence", "صمت أخضر", "2024", 7.8, 99),
        Title("canyon", true, "Stone River", "نهر الحجر", "2025", 8.5, 108)
    )
    private val channels = listOf(
        "Horizon Nature" to "forest", "Quiet Coast" to "coast", "Summit Live" to "alpine",
        "Aurora 24" to "aurora", "Dune TV" to "desert", "Canyon One" to "canyon"
    )

    @Test
    fun captureStoreScreens() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Run with -e storeShots true", args.getString("storeShots") == "true")
        val language = args.getString("language") ?: "en"
        val ar = language == "ar"
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = (context.applicationContext as MoPlayerApp).iptvRepository
        val db = IptvRepository::class.java.getDeclaredField("database").run { isAccessible = true; get(repository) as MoPlayerDatabase }
        val tv = (context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
        val device = if (tv) "tv" else "phone"
        val previousSource = runBlocking { repository.getActiveServerSync() }
        val previousLanguage = DisplayScale.language(context)
        val dir = File(context.cacheDir, "store-scenes").apply { mkdirs() }

        // Artwork: 16:9 backdrops and 2:3 posters cropped from the original scenes.
        val assets = instrumentation.context.assets
        val scenes = films.map { it.scene }.distinct().associateWith { name ->
            assets.open("$name.png").use { BitmapFactory.decodeStream(it) }
        }
        fun save(name: String, bitmap: Bitmap): String {
            val file = File(dir, "$name.jpg")
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            return android.net.Uri.fromFile(file).toString()
        }
        val backdrops = scenes.mapValues { (name, scene) ->
            save("$name-wide", Bitmap.createScaledBitmap(scene, 1280, 720, true))
        }
        fun poster(t: Title): String {
            val scene = scenes.getValue(t.scene)
            val w = scene.height * 2 / 3
            val x = if (t.left) scene.width / 6 else scene.width - w - scene.width / 8
            val crop = Bitmap.createBitmap(scene, x.coerceIn(0, scene.width - w), 0, w, scene.height)
            return save("${t.scene}-${if (t.left) "l" else "r"}-poster", Bitmap.createScaledBitmap(crop, 480, 720, true))
        }
        fun logo(name: String, scene: String): String {
            val out = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val src = scenes.getValue(scene)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(Bitmap.createScaledBitmap(src, 455, 256, true), -100f, 0f, paint)
            paint.color = 0x88000000.toInt()
            canvas.drawRoundRect(RectF(28f, 150f, 228f, 228f), 18f, 18f, paint)
            paint.color = Color.WHITE
            paint.textSize = 44f
            paint.textAlign = Paint.Align.CENTER
            paint.isFakeBoldText = true
            canvas.drawText(name.split(' ').joinToString("") { it.take(1) }, 128f, 204f, paint)
            return save("logo-${name.replace(' ', '-')}", out)
        }

        val movieGroup = if (ar) "وثائقيات الطبيعة" else "Nature documentaries"
        val liveGroups = if (ar) listOf("طبيعة", "سفر") else listOf("Nature", "Travel")
        val playlist = buildString {
            appendLine("#EXTM3U")
            films.forEachIndexed { i, t ->
                appendLine("#EXTINF:-1 tvg-logo=\"${poster(t)}\" group-title=\"$movieGroup\",${if (ar) t.ar else t.en}")
                appendLine("http://127.0.0.1:18820/movie/$i.mp4")
            }
            channels.forEachIndexed { i, (name, scene) ->
                appendLine("#EXTINF:-1 tvg-logo=\"${logo(name, scene)}\" group-title=\"${liveGroups[i % 2]}\",$name")
                appendLine("http://127.0.0.1:18820/live/$i.m3u8")
            }
        }
        val source = requireNotNull(runBlocking { repository.importM3uPlaylist(playlist, "MoPlayer demo") }.data)
        val historyIds = mutableListOf<String>()
        val keep = args.getString("keepFixtures") == "true"
        lateinit var theme: ThemeManager
        var previousLook: ClassicAppearance? = null
        lateinit var weather: WeatherService
        lateinit var football: com.mo.moplayer.data.football.FootballService
        var previousFootball: Boolean? = null
        try {
            enrich(db, repository, source, ar, historyIds)
            DisplayScale.setLanguage(context, language)
            instrumentation.setInTouchMode(false)

            ActivityScenario.launch<HomeActivity>(Intent(context, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)).use { home ->
                home.onActivity { theme = it.themeManager; weather = it.weatherService }
                previousLook = theme.appearance.value
                home.onActivity { football = it.footballService }
                runBlocking {
                    theme.setAppearance(ClassicAppearance.LIVING)
                    // Store images must not show real club names; the widget is the viewer's choice.
                    previousFootball = football.footballWidgetEnabled.first()
                    football.setFootballWidgetEnabled(false)
                }
                waitFor(home) { a -> (a.findViewById<RecyclerView>(R.id.rvContent).adapter?.itemCount ?: 0) > 0 }
                SystemClock.sleep(3_500)
                shot(device, language, "01-home")
                home.onActivity { it.showScreensaverNow() }
                SystemClock.sleep(4_000)
                shot(device, language, "05-screensaver")
                ClassicRemoteInput.press(android.view.KeyEvent.KEYCODE_BACK)
                SystemClock.sleep(800)
                runBlocking { theme.setAppearance(ClassicAppearance.SUNSET) }
                SystemClock.sleep(2_500)
                shot(device, language, "06-home-sunset")
                runBlocking { theme.setAppearance(ClassicAppearance.NEON) }
                SystemClock.sleep(2_500)
                shot(device, language, "07-home-neon")
                runBlocking { theme.setAppearance(ClassicAppearance.CINEMA) }
                SystemClock.sleep(3_500)
                shot(device, language, "09-home-cinema")
                ClassicRemoteInput.press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
                ClassicRemoteInput.press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
                SystemClock.sleep(2_000)
                shot(device, language, "10-home-cinema-browse")
                runBlocking { theme.setAppearance(ClassicAppearance.LIVING) }
            }

            ActivityScenario.launch<MoviesActivity>(Intent(context, MoviesActivity::class.java)).use { movies ->
                waitFor(movies) { a -> (a.findViewById<RecyclerView>(R.id.rvMovies)?.childCount ?: 0) > 0 }
                SystemClock.sleep(3_000)
                shot(device, language, "02-movies")
            }

            val featured = runBlocking { db.movieDao().getMovieById(movieId(db, source, if (ar) films[1].ar else films[1].en)) }
            ActivityScenario.launch<Activity>(Intent(context, MovieDetailActivity::class.java)
                .putExtra(MovieDetailActivity.EXTRA_MOVIE_ID, featured?.movieId)).use { detail ->
                waitFor(detail) { a -> a.findViewById<View>(R.id.btnPlay)?.isShown == true }
                SystemClock.sleep(2_500)
                shot(device, language, "03-movie-detail")
            }

            ActivityScenario.launch<Activity>(Intent(context, LiveTvActivity::class.java)).use { live ->
                waitFor(live) { a -> (a.findViewById<RecyclerView>(R.id.rvChannels)?.childCount ?: 0) > 0 }
                SystemClock.sleep(2_500)
                shot(device, language, "04-live")
                lateinit var station: View
                live.onActivity { activity ->
                    val bounds = android.graphics.Rect()
                    for (id in listOf(R.id.tvNowPlaying, R.id.tvNextProgram, R.id.btnQuickFavorite,
                        R.id.btnQuickGuide, R.id.btnQuickOptions, R.id.tvClock)) {
                        val view = activity.findViewById<View>(id)
                        check(view.getGlobalVisibleRect(bounds) && bounds.height() >= view.height - 1) {
                            "Live panel clipped ${activity.resources.getResourceEntryName(id)} on $device/$language"
                        }
                    }
                    station = checkNotNull(activity.findViewById<RecyclerView>(R.id.rvChannels).findFocus())
                }
                val forward = if (ar) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
                val back = if (ar) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                fun move(key: Int, id: Int) {
                    ClassicRemoteInput.press(key)
                    live.onActivity { activity ->
                        check(activity.currentFocus?.id == id) {
                            "Expected ${activity.resources.getResourceEntryName(id)} after one key on $device/$language"
                        }
                    }
                }
                move(forward, R.id.btnQuickFavorite)
                move(forward, R.id.btnQuickGuide)
                move(forward, R.id.btnQuickOptions)
                move(forward, R.id.btnQuickOptions)
                move(back, R.id.btnQuickGuide)
                move(back, R.id.btnQuickFavorite)
                ClassicRemoteInput.press(back)
                waitFor(live) { it.currentFocus === station }
            }

            ActivityScenario.launch<Activity>(Intent(context, SeriesDetailActivity::class.java)
                .putExtra(SeriesDetailActivity.EXTRA_SERIES_ID, "${source}_demo_series_0")).use { series ->
                SystemClock.sleep(4_000)
                shot(device, language, "08-series-detail")
            }
        } finally {
            if (!keep) {
                runBlocking {
                    previousLook?.let { theme.setAppearance(it) }
                    previousFootball?.let { football.setFootballWidgetEnabled(it) }
                    historyIds.forEach { db.watchHistoryDao().deleteById(it) }
                    repository.deleteServer(source)
                    previousSource?.let { repository.setActiveServer(it.id) }
                }
                dir.deleteRecursively()
            }
            DisplayScale.setLanguage(context, previousLanguage)
        }
    }

    private fun movieId(db: MoPlayerDatabase, source: Long, name: String): String = runBlocking {
        db.movieDao().getAllMovies(source).first().first { it.name == name }.movieId
    }

    private fun enrich(db: MoPlayerDatabase, repository: IptvRepository, source: Long, ar: Boolean, historyIds: MutableList<String>) = runBlocking {
        val genre = if (ar) "وثائقي • طبيعة" else "Documentary, Nature"
        val movies = db.movieDao().getAllMovies(source).first()
        val byName = films.associateBy { if (ar) it.ar else it.en }
        val now = System.currentTimeMillis()
        movies.forEachIndexed { index, movie ->
            val t = byName[movie.name] ?: return@forEachIndexed
            val plot = if (ar) {
                "رحلة هادئة إلى ${t.ar}: ضوء يتبدّل من الفجر حتى المساء، وأصوات الطبيعة كما هي، بلا راوٍ ولا موسيقى صاخبة."
            } else {
                "A quiet journey through ${t.en.lowercase()}: light shifting from dawn to dusk and the sounds of nature, with no narrator and no rush."
            }
            val poster = android.net.Uri.fromFile(File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
                "store-scenes/${t.scene}-${if (t.left) "l" else "r"}-poster.jpg")).toString()
            db.movieDao().updateMovie(movie.copy(
                streamIcon = poster,
                plot = plot, year = t.year, releaseDate = "${t.year}-0${1 + index % 9}-12", genre = genre, rating = t.rating,
                durationSeconds = t.minutes * 60, duration = "${t.minutes} min",
                director = if (ar) "استوديو MoPlayer" else "MoPlayer Studio",
                cast = if (ar) "الطبيعة" else "Nature",
                backdrop = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "store-scenes/${t.scene}-wide.jpg")
                    .let { android.net.Uri.fromFile(it).toString() },
                addedTimestamp = now - index * 3_600_000L
            ))
        }
        // The same one-time cleanup users get on update: no titles of deleted sources.
        repository.pruneOrphanedPersonalData()
        val first = db.movieDao().getAllMovies(source).first().firstOrNull { it.name == (if (ar) films[3].ar else films[3].en) }
        if (first != null) {
            val id = "${first.movieId}_MOVIE"
            historyIds += id
            db.watchHistoryDao().insertOrUpdate(WatchHistoryEntity(id, first.movieId, "MOVIE", first.name,
                first.streamIcon, 41 * 60_000L, 112 * 60_000L, false, now))
            repository.toggleFavorite(source, first.movieId, "movie", first.name, first.streamIcon)
        }

        // Two series with seasons, for Home and the series page.
        val seriesTitles = listOf(
            Triple(if (ar) "آفاق برية" else "Wild Horizons", "alpine", "2026"),
            Triple(if (ar) "يوميات المحيط" else "Ocean Diaries", "coast", "2025")
        )
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        seriesTitles.forEachIndexed { i, (name, scene, year) ->
            val cover = android.net.Uri.fromFile(File(cache, "store-scenes/$scene-r-poster.jpg")).toString()
            val wide = android.net.Uri.fromFile(File(cache, "store-scenes/$scene-wide.jpg")).toString()
            val plot = if (ar) "سلسلة وثائقية عن أماكن بعيدة وهادئة، كل حلقة يوم كامل في مكان واحد." else
                "A documentary series about remote, quiet places, one full day in a single place per episode."
            val series = SeriesEntity("${source}_demo_series_$i", source, 900 + i, name, cover, plot = plot,
                genre = if (ar) "وثائقي" else "Documentary", rating = 8.6 - i * 0.3, releaseDate = "$year-03-01",
                backdrop = wide, lastModified = now - i * 1_800_000L)
            db.seriesDao().insertSingleSeries(series)
            db.seriesDao().insertEpisodes((1..8).map { e ->
                val season = if (e <= 4) 1 else 2
                EpisodeEntity("${series.seriesId}_$e", series.seriesId, season, if (season == 1) e else e - 4,
                    if (ar) "الحلقة $e" else "Episode $e", e, "http://127.0.0.1:18820/movie/0.mp4", cover = wide, plot = plot)
            })
        }

        // Now and next for every channel.
        val programmes = if (ar) listOf("صباح الغابة", "الساحل عند الغروب", "قمم الثلج", "ليلة الشفق", "رمال متحركة", "حكايات الوادي") else
            listOf("Forest Morning", "Coast at Sunset", "Snow Peaks", "Aurora Night", "Shifting Sands", "Canyon Stories")
        val next = if (ar) "جولة في الطبيعة" else "Nature Walk"
        val list = db.channelDao().getAllChannels(source).first().map { ch ->
            val logo = File(cache, "store-scenes/logo-${ch.name.replace(' ', '-')}.jpg")
            ch.copy(streamIcon = android.net.Uri.fromFile(logo).toString()).also { db.channelDao().updateChannel(it) }
        }
        db.epgDao().insertAll(list.flatMapIndexed { i, ch ->
            val start = now - (12 + i * 4) * 60_000L
            val end = start + 55 * 60_000L
            listOf(
                EpgEntity("${ch.channelId}_now", ch.epgChannelId ?: ch.channelId, ch.streamId, source, programmes[i % programmes.size],
                    null, null, start, end),
                EpgEntity("${ch.channelId}_next", ch.epgChannelId ?: ch.channelId, ch.streamId, source, next, null, null, end, end + 50 * 60_000L)
            )
        })
    }

    private fun <A : Activity> waitFor(scenario: ActivityScenario<A>, ready: (A) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        var ok = false
        while (!ok && SystemClock.elapsedRealtime() < deadline) {
            scenario.onActivity { ok = it.hasWindowFocus() && ready(it) }
            if (!ok) SystemClock.sleep(100)
        }
        if (!ok) shot("failure", "x", scenario.state.name)
        check(ok) { "Screen never became ready" }
    }

    private fun shot(device: String, language: String, name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val image = instrumentation.uiAutomation.takeScreenshot()
        File(instrumentation.targetContext.getExternalFilesDir(null), "store-$device-$language-$name.png").outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        image.recycle()
    }
}
