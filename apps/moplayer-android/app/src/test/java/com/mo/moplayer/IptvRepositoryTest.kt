package com.mo.moplayer

import com.mo.moplayer.data.local.dao.CategoryDao
import com.mo.moplayer.data.local.dao.ContentSearchDao
import com.mo.moplayer.data.local.dao.MovieDao
import com.mo.moplayer.data.local.dao.ServerDao
import com.mo.moplayer.data.local.dao.SeriesDao
import com.mo.moplayer.data.local.MoPlayerDatabase
import com.mo.moplayer.data.local.entity.CategoryEntity
import com.mo.moplayer.data.local.entity.MovieEntity
import com.mo.moplayer.data.local.entity.ServerEntity
import com.mo.moplayer.data.local.entity.SeriesEntity
import com.mo.moplayer.data.parser.M3uParser
import com.mo.moplayer.data.remote.api.XtreamApi
import com.mo.moplayer.data.remote.dto.EpisodeDto
import com.mo.moplayer.data.remote.dto.EpisodeInfoDto
import com.mo.moplayer.data.remote.dto.MovieData
import com.mo.moplayer.data.remote.dto.SeriesInfoDto
import com.mo.moplayer.data.remote.dto.SeriesInfoResponse
import com.mo.moplayer.data.remote.dto.VodInfo
import com.mo.moplayer.data.remote.dto.VodInfoResponse
import com.mo.moplayer.data.repository.IptvRepository
import com.mo.moplayer.util.CredentialManager
import com.mo.moplayer.util.Resource
import androidx.room.withTransaction
import com.mo.moplayer.data.remote.dto.CategoryDto
import io.mockk.coVerify
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response

/**
 * Unit tests for IptvRepository.
 */
class IptvRepositoryTest {

    private lateinit var xtreamApi: XtreamApi
    private lateinit var serverDao: ServerDao
    private lateinit var categoryDao: CategoryDao
    private lateinit var movieDao: MovieDao
    private lateinit var seriesDao: SeriesDao
    private lateinit var contentSearchDao: ContentSearchDao
    private lateinit var database: MoPlayerDatabase
    private lateinit var m3uParser: M3uParser
    private lateinit var credentialManager: CredentialManager
    private lateinit var repository: IptvRepository

    @Before
    fun setup() {
        xtreamApi = mockk(relaxed = true)
        serverDao = mockk(relaxed = true)
        categoryDao = mockk(relaxed = true)
        movieDao = mockk(relaxed = true)
        seriesDao = mockk(relaxed = true)
        contentSearchDao = mockk(relaxed = true)
        database = mockk(relaxed = true)
        m3uParser = mockk(relaxed = true)
        credentialManager = mockk(relaxed = true)
        mockkStatic("androidx.room.RoomDatabaseKt")
        coEvery { database.withTransaction<Any?>(any()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
        // Create repository with all required mocks - use relaxed mocks for unused DAOs
        repository = IptvRepository(
            xtreamApi = xtreamApi,
            serverDao = serverDao,
            categoryDao = categoryDao,
            channelDao = mockk(relaxed = true),
            movieDao = movieDao,
            seriesDao = seriesDao,
            favoriteDao = mockk(relaxed = true),
            watchHistoryDao = mockk(relaxed = true),
            epgDao = mockk(relaxed = true),
            serverSyncStateDao = mockk(relaxed = true),
            contentSearchDao = contentSearchDao,
            m3uParser = m3uParser,
            database = database,
            credentialManager = credentialManager
        )
    }

    @After
    fun tearDown() {
        unmockkStatic("androidx.room.RoomDatabaseKt")
    }

    @Test
    fun `getActiveServerSync returns server when dao has active server`() = runTest {
        val server = createTestServer(id = 1L)
        coEvery { serverDao.getActiveServer() } returns server

        val result = repository.getActiveServerSync()

        assertEquals(server, result)
    }

    @Test
    fun `getActiveServerSync returns null when dao has no active server`() = runTest {
        coEvery { serverDao.getActiveServer() } returns null

        val result = repository.getActiveServerSync()

        assertNull(result)
    }

    @Test
    fun `getLiveCategories returns categories from dao`() = runTest {
        val categories = listOf(
            createCategoryEntity("cat1", "Live 1"),
            createCategoryEntity("cat2", "Live 2")
        )
        coEvery { categoryDao.getCategoriesByType(1L, "live") } returns flowOf(categories)

        val result = repository.getLiveCategories(1L).first()

        assertEquals(2, result.size)
        assertEquals("Live 1", result[0].name)
        assertEquals("Live 2", result[1].name)
    }

    @Test
    fun `getMovieCategories returns categories from dao`() = runTest {
        val categories = listOf(createCategoryEntity("movie_cat1", "Action"))
        coEvery { categoryDao.getCategoriesByType(1L, "movie") } returns flowOf(categories)

        val result = repository.getMovieCategories(1L).first()

        assertEquals(1, result.size)
        assertEquals("Action", result[0].name)
    }

    @Test
    fun `buildStreamUrl respects mpegts preferred live output`() {
        every { credentialManager.getCredentials(7L) } returns ("demo" to "secret")
        val server = createTestServer(id = 7L).copy(
            serverInfo = """{"preferred_output_format":"mpegts","allowed_output_formats":["mpegts","m3u8"]}"""
        )

        val result = repository.buildStreamUrl(server, streamId = 99, type = "live")

        assertEquals("http://example.com/live/demo/secret/99.ts", result)
    }

    @Test
    fun `buildStreamUrl prefers hls when server allows m3u8 without explicit output`() {
        every { credentialManager.getCredentials(7L) } returns ("demo" to "secret")
        val server = createTestServer(id = 7L).copy(
            serverInfo = """{"allowed_output_formats":["mpegts","m3u8"]}"""
        )

        val result = repository.buildStreamUrl(server, streamId = 99, type = "live")

        assertEquals("http://example.com/live/demo/secret/99.m3u8", result)
    }

    @Test
    fun `buildStreamUrl defaults live streams to hls for old device compatibility`() {
        every { credentialManager.getCredentials(7L) } returns ("demo" to "secret")
        val server = createTestServer(id = 7L)

        val result = repository.buildStreamUrl(server, streamId = 99, type = "live")

        assertEquals("http://example.com/live/demo/secret/99.m3u8", result)
    }

    @Test
    fun `refreshMovieDetails persists Xtream VOD metadata`() = runTest {
        val server = createTestServer(id = 7L)
        val movie = createMovieEntity(serverId = 7L, streamId = 42)
        coEvery { serverDao.getServerById(7L) } returns server
        every { credentialManager.getCredentials(7L) } returns ("user" to "pass")
        coEvery {
            xtreamApi.getVodInfo(any(), "user", "pass", any(), 42)
        } returns Response.success(
            VodInfoResponse(
                info = VodInfo(
                    movieImage = "http://cdn.test/poster.jpg",
                    tmdbId = 123,
                    name = "Better Movie",
                    originalName = null,
                    plot = "Full plot",
                    cast = "Actor",
                    director = "Director",
                    genre = "Action",
                    releaseDate = "2026-01-02",
                    releaseDateAlt = null,
                    durationSecs = 5400,
                    duration = "01:30:00",
                    video = null,
                    audio = null,
                    bitrate = null,
                    rating = "8.4",
                    backdropPath = listOf("http://cdn.test/backdrop.jpg"),
                    youtubeTrailer = "abc123",
                    country = null
                ),
                movieData = MovieData(
                    streamId = 42,
                    name = "Better Movie",
                    added = "1710000000",
                    categoryId = "9",
                    containerExtension = "mkv",
                    customSid = null,
                    directSource = ""
                )
            )
        )

        val result = repository.refreshMovieDetails(movie)

        val enriched = (result as Resource.Success).data!!
        assertEquals("Better Movie", enriched.name)
        assertEquals("Full plot", enriched.plot)
        assertEquals(8.4, enriched.rating!!, 0.001)
        assertEquals("http://example.com/movie/user/pass/42.mkv", enriched.streamUrl)
        coVerify { movieDao.updateMovie(match { it.plot == "Full plot" && it.tmdbId == 123 }) }
    }

    @Test
    fun `refreshSeriesDetails caches episodes for local playback`() = runTest {
        val server = createTestServer(id = 7L)
        val series = createSeriesEntity(serverId = 7L, originalSeriesId = 55)
        coEvery { serverDao.getServerById(7L) } returns server
        every { credentialManager.getCredentials(7L) } returns ("user" to "pass")
        coEvery { seriesDao.getEpisodes(series.seriesId) } returns flowOf(emptyList())
        coEvery {
            xtreamApi.getSeriesInfo(any(), "user", "pass", any(), 55)
        } returns Response.success(
            SeriesInfoResponse(
                seasons = emptyList(),
                info = SeriesInfoDto(
                    name = "Better Series",
                    cover = "http://cdn.test/series.jpg",
                    plot = "Series plot",
                    cast = "Cast",
                    director = "Director",
                    genre = "Drama",
                    releaseDate = "2025",
                    releaseDateAlt = null,
                    lastModified = null,
                    rating = "7.7",
                    rating5Based = 3.8,
                    backdropPath = listOf("http://cdn.test/series-bg.jpg"),
                    youtubeTrailer = null,
                    tmdbId = 456,
                    categoryId = null
                ),
                episodes = mapOf(
                    "1" to listOf(
                        EpisodeDto(
                            id = "9001",
                            episodeNum = 1,
                            title = "Pilot",
                            containerExtension = "mp4",
                            info = EpisodeInfoDto(
                                movieImage = "http://cdn.test/ep.jpg",
                                plot = "Episode plot",
                                releaseDate = "2025-01-01",
                                durationSecs = 1800,
                                duration = "00:30:00",
                                bitrate = null,
                                rating = 8.0
                            ),
                            customSid = null,
                            added = null,
                            season = 1,
                            directSource = ""
                        )
                    )
                )
            )
        )

        val result = repository.refreshSeriesDetails(series)

        val details = (result as Resource.Success).data!!
        assertEquals("Better Series", details.series.name)
        assertEquals(1, details.episodes.size)
        assertEquals("${series.seriesId}_9001", details.episodes.first().episodeId)
        assertEquals("http://example.com/series/user/pass/9001.mp4", details.episodes.first().streamUrl)
        coVerify { seriesDao.updateSeries(match { it.plot == "Series plot" && it.tmdbId == 456 }) }
        coVerify { seriesDao.insertEpisodes(match { it.size == 1 && it.first().title == "Pilot" }) }
    }

    @Test
    fun `cleanProviderText unescapes newlines slashes and repeated quotes`() {
        assertEquals(
            "مسلسل \"رؤيا\"\nالسطر الثاني 'تجربة' a/b",
            repository.cleanProviderText("""مسلسل \\\\\\\"رؤيا\\\\\\\"\\r\\nالسطر الثاني \\'تجربة\\' a\/b""")
        )
        assertNull(repository.cleanProviderText("   "))
    }

    @Test
    fun `parseTimestamp returns zero for blank or invalid values`() {
        assertEquals(0L, repository.parseTimestamp(null))
        assertEquals(0L, repository.parseTimestamp("   "))
        assertEquals(0L, repository.parseTimestamp("not-a-timestamp"))
        assertEquals(1_710_000_000_000L, repository.parseTimestamp("1710000000"))
    }

    @Test
    fun `fetchAndSaveMovies prefers bulk request and preserves server order`() = runTest {
        val server = createTestServer(id = 7L)
        every { credentialManager.getCredentials(7L) } returns ("user" to "pass")
        coEvery { categoryDao.getCategoriesByTypeOnce(7L, "movie") } returns listOf(
            createCategoryEntity("7_movie_10", "Action").copy(serverId = 7L, originalId = "10", type = "movie"),
            createCategoryEntity("7_movie_20", "Drama").copy(serverId = 7L, originalId = "20", type = "movie")
        )
        coEvery {
            xtreamApi.getVodStreamsRaw(any(), "user", "pass", any(), categoryId = null)
        } returns Response.success(
            """[
                {"num":1,"name":"First Movie","stream_id":101,"category_id":"10","container_extension":"mp4"},
                {"num":2,"name":"Second Movie","stream_id":102,"category_id":"20","container_extension":"mkv"}
            ]""".toResponseBody()
        )

        val result = repository.fetchAndSaveMovies(server)

        assertEquals(2, (result as Resource.Success).data)
        coVerify(exactly = 1) { xtreamApi.getVodStreamsRaw(any(), "user", "pass", any(), categoryId = null) }
        coVerify(exactly = 0) { xtreamApi.getVodStreamsRaw(any(), "user", "pass", any(), categoryId = "10") }
        coVerify {
            movieDao.insertMovies(
                match { movies ->
                    movies.size == 2 && movies[0].serverOrder == 1 && movies[1].serverOrder == 2
                }
            )
        }
    }

    @Test
    fun `fetchAndSaveMovies falls back to per-category fetch when bulk lacks category ids`() = runTest {
        val server = createTestServer(id = 7L)
        every { credentialManager.getCredentials(7L) } returns ("user" to "pass")
        coEvery { categoryDao.getCategoriesByTypeOnce(7L, "movie") } returns listOf(
            createCategoryEntity("7_movie_10", "Action").copy(serverId = 7L, originalId = "10", type = "movie")
        )
        coEvery {
            xtreamApi.getVodStreamsRaw(any(), "user", "pass", any(), categoryId = null)
        } returns Response.success(
            """[{"num":1,"name":"No Cat","stream_id":99}]""".toResponseBody()
        )
        coEvery {
            xtreamApi.getVodStreamsRaw(any(), "user", "pass", any(), categoryId = "10")
        } returns Response.success(
            """[{"name":"Action Movie","stream_id":201}]""".toResponseBody()
        )

        val result = repository.fetchAndSaveMovies(server)

        assertEquals(1, (result as Resource.Success).data)
        coVerify(exactly = 1) { xtreamApi.getVodStreamsRaw(any(), "user", "pass", any(), categoryId = "10") }
        coVerify { movieDao.insertMovies(match { it.size == 1 && it.first().serverOrder == 1 && it.first().categoryId == "7_movie_10" }) }
    }

    @Test
    fun `large category response is saved in bounded batches and malformed rows do not prune cache`() = runTest {
        val server = createTestServer(id = 7L)
        every { credentialManager.getCredentials(7L) } returns ("user" to "pass")
        coEvery { categoryDao.getCategoriesByTypeOnce(7L, "movie") } returns listOf(
            createCategoryEntity("7_movie_10", "Action").copy(serverId = 7L, originalId = "10", type = "movie")
        )
        coEvery { xtreamApi.getVodStreamsRaw(any(), "user", "pass", any(), categoryId = null) } returns
            Response.error(503, "Use category_id".toResponseBody())
        val catalog = (1..850).joinToString(prefix = "[", postfix = "]") { id ->
            if (id == 404) """{"stream_id":{"invalid":true},"name":"Broken"}"""
            else """{"stream_id":$id,"name":"Movie $id"}"""
        }
        coEvery { xtreamApi.getVodStreamsRaw(any(), "user", "pass", any(), categoryId = "10") } returns
            Response.success(catalog.toResponseBody())

        val result = repository.fetchAndSaveMovies(server)

        assertEquals(849, (result as Resource.Success).data)
        coVerify(exactly = 2) { movieDao.insertMovies(match { it.size == 400 }) }
        coVerify(exactly = 1) {
            movieDao.insertMovies(match { it.size == 49 && it.last().movieId == "7_850" })
        }
        coVerify(exactly = 0) { movieDao.getMovieIds(any()) }
        coVerify(exactly = 1) { contentSearchDao.rebuildMoviesIndex(7L) }
    }

    @Test
    fun `interrupted bulk catalogue keeps cached titles and indexes complete batches`() = runTest {
        val server = createTestServer(id = 7L)
        every { credentialManager.getCredentials(7L) } returns ("user" to "pass")
        coEvery { categoryDao.getCategoriesByTypeOnce(7L, "movie") } returns emptyList()
        val truncated = (1..405).joinToString(prefix = "[", postfix = ",") { id ->
            """{"stream_id":$id,"name":"Movie $id","category_id":"10"}"""
        }
        coEvery { xtreamApi.getVodStreamsRaw(any(), "user", "pass", any(), categoryId = null) } returns
            Response.success(truncated.toResponseBody())

        val result = repository.fetchAndSaveMovies(server)

        assertEquals(400, (result as Resource.Success).data)
        coVerify(exactly = 1) { movieDao.insertMovies(match { it.size == 400 }) }
        coVerify(exactly = 0) { movieDao.getMovieIds(any()) }
        coVerify(exactly = 1) { contentSearchDao.rebuildMoviesIndex(7L) }
    }

    @Test
    fun `fetchAndSaveCategories replaces stale categories per type`() = runTest {
        val server = createTestServer(id = 7L)
        every { credentialManager.getCredentials(7L) } returns ("user" to "pass")
        coEvery { xtreamApi.getLiveCategories(any(), "user", "pass", any()) } returns Response.success(
            listOf(CategoryDto("1", "Sports", 0))
        )
        coEvery { xtreamApi.getVodCategories(any(), "user", "pass", any()) } returns Response.success(emptyList())
        coEvery { xtreamApi.getSeriesCategories(any(), "user", "pass", any()) } returns Response.success(emptyList())

        val result = repository.fetchAndSaveCategories(server)

        assertTrue(result is Resource.Success)
        coVerify { categoryDao.deleteCategoriesByType(7L, "live") }
        coVerify { categoryDao.insertCategories(match { it.size == 1 && it.first().name == "Sports" }) }
        coVerify(exactly = 0) { categoryDao.deleteCategoriesByType(7L, "movie") }
    }

    @Test
    fun `importM3uPlaylist string separates live movies and series`() = runTest {
        val realParserRepo = IptvRepository(
            xtreamApi = xtreamApi,
            serverDao = serverDao,
            categoryDao = categoryDao,
            channelDao = mockk(relaxed = true),
            movieDao = movieDao,
            seriesDao = seriesDao,
            favoriteDao = mockk(relaxed = true),
            watchHistoryDao = mockk(relaxed = true),
            epgDao = mockk(relaxed = true),
            serverSyncStateDao = mockk(relaxed = true),
            contentSearchDao = contentSearchDao,
            m3uParser = M3uParser(),
            database = database,
            credentialManager = credentialManager
        )
        coEvery { serverDao.insertServer(any()) } returns 9L

        val result = realParserRepo.importM3uPlaylist(
            """
            #EXTM3U
            #EXTINF:-1 group-title="Live",Ch1
            http://example.com/live/u/p/1.ts
            #EXTINF:-1 group-title="Movies",Mov1
            http://example.com/movie/u/p/2.mp4
            #EXTINF:-1 group-title="Arabic Series",Show S01 E01
            http://example.com/series/u/p/3.mp4
            """.trimIndent(),
            "Mixed M3U"
        )

        assertEquals(9L, (result as Resource.Success).data)
        coVerify { movieDao.insertMovies(match { it.size == 1 && it.first().name == "Mov1" }) }
        coVerify { seriesDao.insertSeries(match { it.size == 1 && it.first().name == "Show" }) }
        coVerify { seriesDao.insertEpisodes(match { it.size == 1 && it.first().seasonNumber == 1 && it.first().episodeNumber == 1 }) }
    }

    private fun createTestServer(id: Long = 1L) = ServerEntity(
        id = id,
        name = "Test Server",
        serverUrl = "http://example.com",
        username = "user",
        password = "pass",
        serverType = "xtream",
        isActive = true,
        expirationDate = null,
        maxConnections = null,
        activeConnections = null
    )

    private fun createCategoryEntity(categoryId: String, name: String) = CategoryEntity(
        categoryId = categoryId,
        serverId = 1L,
        originalId = categoryId,
        name = name,
        type = "live",
        parentId = null,
        sortOrder = 0
    )

    private fun createMovieEntity(serverId: Long, streamId: Int) = MovieEntity(
        movieId = "${serverId}_$streamId",
        serverId = serverId,
        streamId = streamId,
        name = "Movie",
        streamUrl = "http://example.com/movie/user/pass/$streamId.mp4",
        containerExtension = "mp4"
    )

    private fun createSeriesEntity(serverId: Long, originalSeriesId: Int) = SeriesEntity(
        seriesId = "${serverId}_$originalSeriesId",
        serverId = serverId,
        originalSeriesId = originalSeriesId,
        name = "Series"
    )
}
