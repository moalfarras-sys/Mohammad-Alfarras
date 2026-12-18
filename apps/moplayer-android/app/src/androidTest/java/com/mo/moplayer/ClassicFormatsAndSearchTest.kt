package com.mo.moplayer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.mo.moplayer.data.repository.UnifiedSearchFilters
import com.mo.moplayer.ui.home.HomeActivity
import com.mo.moplayer.ui.login.LoginActivity
import com.mo.moplayer.ui.player.PlayerActivity
import com.mo.moplayer.ui.search.SearchActivity
import com.mo.moplayer.ui.series.SeriesDetailActivity
import com.mo.moplayer.ui.setup.LivingSetupActivity
import com.mo.moplayer.util.PlayerPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClassicFormatsAndSearchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val repository = (context.applicationContext as MoPlayerApp).iptvRepository
    private val preferences = PlayerPreferences(context)

    @Test
    fun seriesFilterFindsTitlesBeyondTheMixedResultLimitAndRemembersQuery() {
        val formatsPort = InstrumentationRegistry.getArguments().getString("formatsPort")
        val previousEngine = runBlocking { preferences.getPlayerType() }
        val history = context.getSharedPreferences("search_history", Context.MODE_PRIVATE)
        val previousHistory = history.getString("history", null)
        val previousServer = runBlocking { repository.getActiveServerSync()?.id }
        val serverId = runBlocking {
            val playlist = buildString {
                appendLine("#EXTM3U")
                for (index in 1..125) {
                    appendLine("#EXTINF:-1,Signal $index")
                    appendLine("http://127.0.0.1:19011/live/$index.ts")
                }
                appendLine("#EXTINF:-1,The Late Signal S01E01")
                appendLine("http://127.0.0.1:${formatsPort ?: "19011"}/series/late-signal.mp4")
            }
            requireNotNull(repository.importM3uPlaylist(playlist, "Temporary search fixture").data)
        }
        try {
            val series = runBlocking {
                repository.searchUnified("Signal Late", UnifiedSearchFilters(
                    includeLive = false, includeMovies = false, includeEpisodes = false,
                    includeFavorites = false, includeHistory = false
                ))
            }
            assertEquals(listOf("The Late Signal"), series.map { it.title })
            val corrected = runBlocking {
                repository.searchUnified("Late Singal", UnifiedSearchFilters(
                    includeLive = false, includeMovies = false, includeEpisodes = false,
                    includeFavorites = false, includeHistory = false
                ), recoverMisses = true)
            }
            assertEquals(listOf("The Late Signal"), corrected.map { it.title })
            startScreen(Intent(context, SearchActivity::class.java))
            waitUntil("series filter and search field") {
                withActivity<SearchActivity> { activity ->
                    val input = activity.findViewById<EditText>(R.id.etSearch) ?: return@withActivity false
                    activity.findViewById<View>(R.id.chipSeries).performClick()
                    input.setText("Signal")
                    true
                }
            }
            waitUntil("series in a channel-heavy library") {
                withActivity<SearchActivity> { activity ->
                    val result = activity.findViewById<RecyclerView>(R.id.rvSearchResults).getChildAt(0)
                    result?.findViewById<TextView>(R.id.tvTitle)?.text?.toString() == "The Late Signal"
                }
            }
            withActivity<SearchActivity> { activity ->
                activity.findViewById<EditText>(R.id.etSearch).setText("Signal Late")
                true
            }
            waitUntil("results for reordered keywords") {
                withActivity<SearchActivity> { activity ->
                    val grid = activity.findViewById<RecyclerView>(R.id.rvSearchResults)
                    val matching = grid.getChildAt(0)?.findViewById<TextView>(R.id.tvTitle)?.text?.toString() == "The Late Signal"
                    matching && grid.adapter?.itemCount == 1
                }
            }
            withActivity<SearchActivity> { activity ->
                val row = activity.findViewById<RecyclerView>(R.id.rvSearchResults).getChildAt(0)
                assertTrue(row.performClick())
                true
            }
            waitUntil("series details") { withActivity<SeriesDetailActivity> { true } }
            if (formatsPort != null) {
                runBlocking { preferences.setPlayerType(PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER) }
                waitUntil("playable first episode in series details") {
                    withActivity<SeriesDetailActivity> { activity ->
                        val episodes = activity.findViewById<RecyclerView>(R.id.rvEpisodes)
                        val play = activity.findViewById<View>(R.id.btnPlayPreview)
                            ?: activity.findViewById<View>(R.id.btnPlay)
                        (episodes.adapter?.itemCount ?: 0) > 0 && play.performClick()
                    }
                }
                waitUntil("episode playback") {
                    withActivity<PlayerActivity> { player ->
                        player.intent.getStringExtra(PlayerActivity.EXTRA_SERIES_ID) != null && isPlaying(player)
                    }
                }
            }
            startScreen(Intent(context, SearchActivity::class.java))
            waitUntil("last search visible after reopening") {
                withActivity<SearchActivity> { activity ->
                    val row = activity.findViewById<android.widget.LinearLayout>(R.id.recentSearchesContainer)
                    val first = row.getChildAt(0) as? TextView
                    first?.text?.toString() == "Signal Late"
                }
            }
            withActivity<SearchActivity> { activity ->
                assertTrue(activity.findViewById<View>(R.id.btnClearSearchHistory).performClick())
                true
            }
            waitUntil("recent searches cleared") {
                withActivity<SearchActivity> { activity -> !activity.findViewById<View>(R.id.recentSearchesHeader).isShown }
            }
            waitUntil("series suggestions when there is no query or search history") {
                withActivity<SearchActivity> { activity ->
                    val label = activity.findViewById<TextView>(R.id.tvResultsCount)
                    val grid = activity.findViewById<RecyclerView>(R.id.rvSearchResults)
                    label.isShown && label.text == activity.getString(R.string.search_discover) &&
                        grid.isShown && grid.getChildAt(0)?.findViewById<TextView>(R.id.tvTitle)?.text?.toString() == "The Late Signal"
                }
            }
        } finally {
            runBlocking {
                repository.deleteServer(serverId)
                previousServer?.let { repository.setActiveServer(it) }
                preferences.setPlayerType(previousEngine)
            }
            history.edit().putString("history", previousHistory).apply()
        }
    }

    @Test
    fun playlistImportsLiveMovieSeriesAndGuideWhileDirectHlsImportsOneChannel() {
        val port = InstrumentationRegistry.getArguments().getString("formatsPort") ?: run {
            assumeTrue("Set formatsPort to run the synthetic playlist fixture", false)
            return
        }
        val host = "http://127.0.0.1:$port"
        val previousServer = runBlocking { repository.getActiveServerSync()?.id }
        val fixtureServers = mutableListOf<Long>()
        try {
            submitPlaylist("$host/catalog.m3u")
            waitUntil("M3U catalogue and XMLTV programme", timeoutMs = 45_000) {
                runBlocking {
                    val source = repository.getActiveServerSync()?.takeIf { it.id != previousServer } ?: return@runBlocking false
                    if (source.id !in fixtureServers) fixtureServers.add(source.id)
                    val channel = repository.getAllChannelsLimited(source.id, 1).first().singleOrNull() ?: return@runBlocking false
                    repository.getMovieCount(source.id) == 1 && repository.getSeriesCount(source.id) == 1 &&
                        repository.getCurrentProgram(channel.streamId, source.id)?.title == "QA Programme"
                }
            }

            waitUntil("navigation after importing the playlist") {
                withActivity<HomeActivity> { true } || withActivity<LivingSetupActivity> { true }
            }
            submitPlaylist("$host/manifest")
            waitUntil("one channel for an extensionless HLS manifest") {
                runBlocking {
                    val source = repository.getActiveServerSync()
                        ?.takeIf { it.id != previousServer && it.id !in fixtureServers }
                        ?: return@runBlocking false
                    val channel = repository.getAllChannelsLimited(source.id, 2).first().singleOrNull()
                    if (channel?.streamUrl != "$host/manifest#moplayer-hls") return@runBlocking false
                    fixtureServers.add(source.id)
                    repository.getMovieCount(source.id) == 0
                }
            }
        } finally {
            runBlocking {
                fixtureServers.forEach { repository.deleteServer(it) }
                previousServer?.let { repository.setActiveServer(it) }
            }
        }
    }

    private fun submitPlaylist(url: String) {
        startScreen(Intent(context, LoginActivity::class.java).putExtra("add_new_server", true))
        waitUntil("playlist method", timeoutMs = 35_000) {
            withActivity<LoginActivity> { activity ->
                val method = activity.findViewById<View>(R.id.btnChooseM3u)
                method?.isShown == true && method.performClick()
            }
        }
        waitUntil("playlist form") {
            withActivity<LoginActivity> { activity ->
                val submit = activity.findViewById<View>(R.id.btnImportM3uClean)
                if (submit?.isShown != true || !submit.isEnabled) return@withActivity false
                activity.findViewById<EditText>(R.id.etM3uUrlClean).setText(url)
                submit.performClick()
            }
        }
    }

    @Test
    fun vodAndAdaptiveFormatsAdvancePlayback() {
        val port = InstrumentationRegistry.getArguments().getString("formatsPort") ?: run {
            assumeTrue("Set formatsPort to run the synthetic video fixture", false)
            return
        }
        val previous = runBlocking { preferences.getPlayerType() }
        val files = listOf("movie.mp4", "movie.mkv", "movie.webm", "hls/index.m3u8", "dash/manifest.mpd")
        try {
            for ((index, file) in files.withIndex()) {
                runBlocking {
                    preferences.setPlayerType(
                        if (file.endsWith(".mkv")) PlayerPreferences.PLAYER_INTERNAL_VLC
                        else PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER
                    )
                }
                startScreen(Intent(context, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_STREAM_URL, "http://127.0.0.1:$port/$file")
                    putExtra(PlayerActivity.EXTRA_TITLE, file)
                    putExtra(PlayerActivity.EXTRA_TYPE, if (index % 2 == 0) "MOVIE" else "EPISODE")
                })
                waitUntil("advancing video for $file", timeoutMs = 30_000) {
                    withActivity<PlayerActivity> { player ->
                        if (player.intent.getStringExtra(PlayerActivity.EXTRA_TITLE) != file) return@withActivity false
                        isPlaying(player)
                    }
                }
            }
        } finally {
            runBlocking { preferences.setPlayerType(previous) }
        }
    }

    @Test
    fun accessChallengeStopsAutomaticRetriesAndAllowsManualRetry() {
        val previous = runBlocking { preferences.getPlayerType() }
        val host = java.net.InetAddress.getByName("127.0.0.1")
        java.net.ServerSocket(0, 4, host).use { server ->
            val requests = java.util.concurrent.atomic.AtomicInteger()
            val worker = kotlin.concurrent.thread(isDaemon = true) {
                while (!server.isClosed) {
                    try {
                        server.accept().use { socket ->
                            socket.soTimeout = 2_000
                            val input = socket.getInputStream().bufferedReader()
                            while (!input.readLine().isNullOrEmpty()) { /* drain headers */ }
                            requests.incrementAndGet()
                            val response = "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                                "Content-Length: 0\r\nConnection: close\r\n\r\n"
                            socket.getOutputStream().write(response.toByteArray())
                        }
                    } catch (_: java.io.IOException) {
                        if (server.isClosed) break
                    }
                }
            }
            try {
                runBlocking { preferences.setPlayerType(PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER) }
                startScreen(Intent(context, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_STREAM_URL, "http://127.0.0.1:${server.localPort}/channel.m3u8")
                    putExtra(PlayerActivity.EXTRA_TITLE, "Access check")
                    putExtra(PlayerActivity.EXTRA_TYPE, "CHANNEL")
                })
                fun showsChallenge() = withActivity<PlayerActivity> { player ->
                    player.findViewById<View>(R.id.errorOverlay).isShown &&
                        player.findViewById<TextView>(R.id.tvErrorMessage).text.toString() ==
                            player.getString(R.string.player_access_challenge)
                }
                waitUntil("access message") { showsChallenge() }
                val initial = requests.get()
                assertTrue(initial > 0)
                SystemClock.sleep(2_000)
                assertEquals(initial, requests.get())
                assertTrue(withActivity<PlayerActivity> { it.findViewById<View>(R.id.btnRetry).performClick() })
                waitUntil("manual retry") { requests.get() > initial && showsChallenge() }
            } finally {
                server.close()
                worker.join(2_500)
                withActivity<PlayerActivity> { it.finish(); true }
                runBlocking { preferences.setPlayerType(previous) }
            }
        }
    }

    @Test
    fun liveRtspAndRtmpDecodeVideo() {
        val args = InstrumentationRegistry.getArguments()
        val rtspPort = args.getString("rtspPort")
        val rtmpPort = args.getString("rtmpPort")
        assumeTrue("Set rtspPort and rtmpPort to run the transport fixtures", rtspPort != null && rtmpPort != null)
        val previous = runBlocking { preferences.getPlayerType() }
        val streams = listOf(
            "rtsp://127.0.0.1:$rtspPort/demo" to PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER,
            "rtmp://127.0.0.1:$rtmpPort/demo" to PlayerPreferences.PLAYER_INTERNAL_VLC
        )
        try {
            for ((url, engine) in streams) {
                val title = url.substringBefore(':').uppercase()
                runBlocking { preferences.setPlayerType(engine) }
                startScreen(Intent(context, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_STREAM_URL, url)
                    putExtra(PlayerActivity.EXTRA_TITLE, title)
                    putExtra(PlayerActivity.EXTRA_TYPE, "CHANNEL")
                })
                waitUntil("$title decoding", timeoutMs = 35_000) {
                    withActivity<PlayerActivity> { player ->
                        if (player.intent.getStringExtra(PlayerActivity.EXTRA_TITLE) != title) return@withActivity false
                        val active = player.javaClass.getDeclaredMethod("isPlaybackActive").apply { isAccessible = true }
                        val width = player.javaClass.getDeclaredField("videoWidth").apply { isAccessible = true }
                        active.invoke(player) == true && width.getInt(player) > 0 &&
                            !player.findViewById<View>(R.id.errorOverlay).isShown
                    }
                }
            }
        } finally {
            runBlocking { preferences.setPlayerType(previous) }
        }
    }

    private fun isPlaying(player: PlayerActivity): Boolean {
        val active = player.javaClass.getDeclaredMethod("isPlaybackActive").apply { isAccessible = true }
        val position = player.javaClass.getDeclaredMethod("currentPlaybackPositionMs").apply { isAccessible = true }
        return active.invoke(player) == true && (position.invoke(player) as Long) >= 500 &&
            !player.findViewById<View>(R.id.errorOverlay).isShown
    }

    private fun startScreen(intent: Intent) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    private inline fun <reified T : Activity> withActivity(crossinline condition: (T) -> Boolean): Boolean {
        var matched = false
        instrumentation.runOnMainSync {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<T>().firstOrNull()
            matched = activity != null && activity.hasWindowFocus() && condition(activity)
        }
        return matched
    }

    private fun waitUntil(description: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(120)
        }
        assertTrue("Timed out waiting for $description", condition())
    }
}
