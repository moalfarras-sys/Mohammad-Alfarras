package com.moalfarras.moplayer.data.repository

import androidx.room.Room
import com.moalfarras.moplayer.core.PlaybackActivity
import androidx.test.platform.app.InstrumentationRegistry
import com.moalfarras.moplayer.data.db.MoPlayerDatabase
import com.moalfarras.moplayer.data.network.NetworkModule
import com.moalfarras.moplayer.data.network.XtreamService
import com.moalfarras.moplayer.data.parser.M3uParser
import com.moalfarras.moplayer.domain.model.ContentType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Real HTTP -> streaming parser -> Room, with no provider or external network. */
class LibraryRefreshInstrumentedTest {
    /** Runs with scripts/qa/mock_xtream_server.py --live 1350 --vod 700 --series 420. */
    @Test fun importsAllSectionsFromXtreamFixture() = runBlocking {
        val port = InstrumentationRegistry.getArguments().getString("xtreamFixturePort")?.toIntOrNull()
        org.junit.Assume.assumeTrue("Local Xtream fixture required", port != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "xtream-qa-${UUID.randomUUID()}.db"
        val db = Room.databaseBuilder(context, MoPlayerDatabase::class.java, name).build()
        try {
            val base = "http://127.0.0.1:$port"
            val calls = AtomicInteger()
            val upstream = NetworkModule.xtream(base)
            val api = object : XtreamService by upstream {
                override suspend fun rawPlayerApi(query: Map<String, String>): okhttp3.ResponseBody {
                    if ("action" !in query) calls.incrementAndGet()
                    return upstream.rawPlayerApi(query)
                }
            }
            val repository = IptvRepository(db, NetworkModule.playlistService, { api },
                null, NetworkModule.webApiService, M3uParser())
            val server = requireNotNull(repository.registerXtreamFromPlaylistUrl(
                "Local fixture", "$base/get.php?username=qa&password=qa&type=m3u_plus&output=ts",
            ))
            repository.refreshServerFast(server).collect {}
            assertEquals("duplicate login while importing", 1, calls.get())
            repository.testServerConnection(server)
            assertEquals("explicit checks must be fresh", 2, calls.get())
            // The optional stress fixture uses the same parser and database as the smoke test.
            // Count in SQLite so verification itself never materializes 100,000 IDs.
            fun expected(key: String, default: Int) =
                InstrumentationRegistry.getArguments().getString("expected_$key")?.toIntOrNull() ?: default
            val dao = db.mediaDao()
            assertEquals(expected("live", 1350), dao.countForServerType(server.id, ContentType.LIVE))
            assertEquals(expected("movie", 700), dao.countForServerType(server.id, ContentType.MOVIE))
            assertEquals(expected("series", 420), dao.countForServerType(server.id, ContentType.SERIES))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun changedPlaylistRefreshesAtomicallyAndFreshBackgroundPassSkipsDownload() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "refresh-qa-${UUID.randomUUID()}.db"
        val db = Room.databaseBuilder(context, MoPlayerDatabase::class.java, name).build()
        val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val calls = AtomicInteger()
        val body = AtomicReference("#EXTM3U\n#EXTINF:-1 tvg-id=\"one\" group-title=\"QA\",Keep channel\nhttp://127.0.0.1/one.ts\n")
        val serving = thread(name = "playlist-fixture", isDaemon = true) {
            while (!listener.isClosed) {
                try {
                    listener.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = socket.getInputStream().bufferedReader()
                        while (true) { if (input.readLine().isNullOrEmpty()) break }
                        calls.incrementAndGet()
                        val bytes = body.get().toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: application/x-mpegURL\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes); flush()
                        }
                    }
                } catch (_: java.io.IOException) { if (listener.isClosed) break }
            }
        }
        try {
            val repository = IptvRepository(db, NetworkModule.playlistService,
                { error("M3U must not request Xtream") }, null, NetworkModule.webApiService, M3uParser())
            val server = repository.registerM3uSource("Synthetic QA", "http://127.0.0.1:${listener.localPort}/qa.m3u")
            repository.refreshServerFast(server).collect {}
            assertEquals(1, calls.get())
            val old = db.mediaDao().idsForServerType(server.id, ContentType.LIVE).single()
            db.mediaDao().toggleFavorite(server.id, old, ContentType.LIVE, 10)
            repository.refreshServerFast(server, SyncMode.BACKGROUND).collect {}
            assertEquals("fresh background pass downloaded again", 1, calls.get())
            assertFalse(repository.needsLibraryRefresh(server))
            val state = requireNotNull(db.syncStateDao().get(server.id))
            db.syncStateDao().upsert(state.copy(lastSyncAt = 1))
            body.set(body.get() + "#EXTINF:-1 tvg-id=\"two\" group-title=\"QA\",New channel\nhttp://127.0.0.1/two.ts\n")
            assertTrue(repository.needsLibraryRefresh(server))
            PlaybackActivity.setActive(true)
            try {
                repository.refreshServerFast(server, SyncMode.BACKGROUND).collect {}
                assertEquals("background playlist download during playback", 1, calls.get())
                assertTrue(repository.needsLibraryRefresh(server))
            } finally {
                PlaybackActivity.setActive(false)
            }
            repository.refreshServerFast(server, SyncMode.BACKGROUND).collect {}
            assertEquals(2, calls.get())
            assertEquals(2, db.mediaDao().countForServer(server.id))
            val updated = requireNotNull(db.syncStateDao().get(server.id))
            db.syncStateDao().upsert(updated.copy(lastSyncAt = System.currentTimeMillis() - 90 * 60_000L))
            assertTrue(repository.needsLibraryRefresh(server))
            repository.refreshServerFast(server, SyncMode.BACKGROUND).collect {}
            assertEquals(3, calls.get())
            val steady = requireNotNull(db.syncStateDao().get(server.id))
            db.syncStateDao().upsert(steady.copy(lastSyncAt = System.currentTimeMillis() - 90 * 60_000L))
            assertTrue(requireNotNull(db.mediaDao().get(server.id, old, ContentType.LIVE)).isFavorite)
            assertFalse(repository.needsLibraryRefresh(server))
        } finally {
            listener.close(); serving.join(5_000)
            db.close(); context.deleteDatabase(name)
        }
    }
}
