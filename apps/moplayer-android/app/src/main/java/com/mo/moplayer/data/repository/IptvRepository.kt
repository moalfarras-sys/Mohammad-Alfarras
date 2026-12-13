package com.mo.moplayer.data.repository

import android.content.Context
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.room.withTransaction
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonParseException
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.mo.moplayer.data.local.dao.*
import com.mo.moplayer.data.local.MoPlayerDatabase
import com.mo.moplayer.data.local.entity.*
import com.mo.moplayer.data.parser.M3uParser
import com.mo.moplayer.data.remote.api.XtreamApi
import com.mo.moplayer.data.remote.dto.AuthResponse
import com.mo.moplayer.data.remote.dto.EpisodeDto
import com.mo.moplayer.data.remote.dto.LiveStreamDto
import com.mo.moplayer.data.remote.dto.SeriesInfoResponse
import com.mo.moplayer.data.remote.dto.SeriesDto
import com.mo.moplayer.data.remote.dto.VodStreamDto
import com.mo.moplayer.data.util.ImageUrlNormalizer
import com.mo.moplayer.data.util.ProviderSourceUrlParser
import com.mo.moplayer.util.ContentSnapshot
import com.mo.moplayer.util.CredentialManager
import com.mo.moplayer.util.Resource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody
import retrofit2.Response
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject
import javax.inject.Singleton

data class CachedSeriesDetails(
    val series: SeriesEntity,
    val episodes: List<EpisodeEntity>
)

@Singleton
class IptvRepository @Inject constructor(
    private val xtreamApi: XtreamApi,
    private val serverDao: ServerDao,
    private val categoryDao: CategoryDao,
    private val channelDao: ChannelDao,
    private val movieDao: MovieDao,
    private val seriesDao: SeriesDao,
    private val favoriteDao: FavoriteDao,
    private val watchHistoryDao: WatchHistoryDao,
    private val epgDao: EpgDao,
    private val serverSyncStateDao: ServerSyncStateDao,
    private val contentSearchDao: ContentSearchDao,
    private val m3uParser: M3uParser,
    private val database: MoPlayerDatabase,
    private val credentialManager: CredentialManager
) {
    companion object {
        private const val M3U_IMPORT_BATCH_SIZE = 400
        private const val API_IMPORT_BATCH_SIZE = 2000
        private const val CATALOG_BATCH_SIZE = 400
        private const val EPG_BULK_MAX_CHANNELS = 120
        private const val EPG_BULK_BATCH_SIZE = 30
        private const val EPG_BULK_CONCURRENCY = 3

        private val SEARCH_WORD = Regex("""[\p{L}\p{M}\p{N}]+""")
        private val RE_ESCAPED_CRLF = Regex("""\\+r\\+n""")
        private val RE_ESCAPED_NL = Regex("""\\+[rn]""")
        private val RE_ESCAPED_DQUOTE = Regex("""\\+"""")
        private val RE_ESCAPED_SQUOTE = Regex("""\\+'""")
        private val RE_ESCAPED_SLASH = Regex("""\\+/""")
        private val RE_MULTI_NEWLINE = Regex("\n{3,}")

        private val EPG_DATE_FORMAT = ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        }
        private val TIMESTAMP_FORMATS = ThreadLocal.withInitial {
            listOf(
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US),
                SimpleDateFormat("yyyy-MM-dd", Locale.US),
                SimpleDateFormat("dd-MM-yyyy HH:mm:ss", Locale.US),
                SimpleDateFormat("dd-MM-yyyy", Locale.US)
            )
        }
    }

    private val syncMutex = Mutex()
    private val streamGson by lazy { GsonBuilder().setLenient().create() }

    internal fun normalizeImageUrl(raw: String?): String? = ImageUrlNormalizer.normalize(raw)

    private fun contentSearchEntity(
        serverId: Long,
        contentType: String,
        contentId: String,
        title: String,
        subtitle: String?,
        posterUrl: String?
    ): ContentSearchEntity {
        val uniqueId = "$serverId:$contentType:$contentId"
        return ContentSearchEntity(
            rowId = stableSearchRowId(uniqueId),
            uniqueId = uniqueId,
            serverId = serverId,
            contentId = contentId,
            contentType = contentType,
            title = title,
            subtitle = subtitle,
            posterUrl = normalizeImageUrl(posterUrl)
        )
    }

    private fun stableSearchRowId(value: String): Long {
        var hash = -3750763034362895579L // FNV-1a 64-bit offset basis as signed Long.
        value.toByteArray(Charsets.UTF_8).forEach { byte ->
            hash = hash xor (byte.toLong() and 0xffL)
            hash *= 1099511628211L
        }
        val positive = hash and Long.MAX_VALUE
        return if (positive == 0L) 1L else positive
    }
    
    // Server operations
    fun getActiveServer(): Flow<ServerEntity?> = serverDao.getActiveServerFlow()
    
    suspend fun getActiveServerSync(): ServerEntity? = serverDao.getActiveServer()
    
    fun getAllServers(): Flow<List<ServerEntity>> = serverDao.getAllServers()

    // Watch History / Continue Watching
    fun getContinueWatching(limit: Int = 10): Flow<List<WatchHistoryEntity>> = 
        watchHistoryDao.getContinueWatching(limit)

    suspend fun getRandomMovie(serverId: Long): MovieEntity? = movieDao.getRandomMovie(serverId)
    
    suspend fun authenticateXtream(
        serverUrl: String,
        username: String,
        password: String,
        context: Context? = null
    ): Resource<AuthResponse> = withContext(Dispatchers.IO) {
        try {
            val apiUrl = buildApiUrl(serverUrl)
            val response = xtreamApi.authenticate(apiUrl, username, password)
            
            if (response.isSuccessful) {
                val authResponse = response.body()
                
                if (authResponse != null && authResponse.userInfo?.auth == 1) {
                    Resource.Success(authResponse)
                } else {
                    Resource.Error("Authentication failed: ${authResponse?.userInfo?.message ?: "Invalid credentials"}")
                }
            } else {
                Resource.Error("Server error: ${response.code()}")
            }
        } catch (e: Exception) {
            Resource.Error("Connection error: ${e.message}")
        }
    }
    
    suspend fun saveServer(
        name: String,
        serverUrl: String,
        username: String,
        password: String,
        serverType: String,
        authResponse: AuthResponse? = null,
        preferredOutputFormat: String? = null
    ): Long = withContext(Dispatchers.IO) {
        val server = ServerEntity(
            name = name,
            serverUrl = serverUrl,
            // Store empty strings in Room — real credentials go to EncryptedSharedPreferences
            username = "",
            password = "",
            serverType = serverType,
            isActive = true,
            serverInfo = buildServerInfoJson(authResponse, preferredOutputFormat),
            expirationDate = authResponse?.userInfo?.expDate,
            maxConnections = authResponse?.userInfo?.maxConnections?.toIntOrNull(),
            activeConnections = authResponse?.userInfo?.activeConnections?.toIntOrNull()
        )
        serverDao.deactivateAllServers()
        val serverId = serverDao.insertServer(server)
        serverSyncStateDao.upsert(ServerSyncStateEntity(serverId = serverId))
        // Save credentials securely
        credentialManager.saveCredentials(serverId, username, password)
        serverId
    }
    
    suspend fun setActiveServer(serverId: Long) = withContext(Dispatchers.IO) {
        serverDao.deactivateAllServers()
        serverDao.activateServer(serverId)
    }

    /**
     * Re-authenticate the active Xtream source and refresh its stored subscription window
     * (expiry date, account status, connection counts). Content sync alone never re-auths, so
     * without this a RENEWED account would stay stuck showing "expired", and a lapsed one would
     * never start warning. Failures are swallowed so a transient network blip never corrupts the
     * cached values. Returns true if the stored info was refreshed.
     */
    suspend fun refreshActiveServerSubscription(): Boolean = withContext(Dispatchers.IO) {
        val server = serverDao.getActiveServer() ?: return@withContext false
        if (!server.serverType.equals("xtream", ignoreCase = true) || server.serverUrl.isBlank()) {
            return@withContext false
        }
        val (username, password) = resolveCredentials(server)
        if (username.isBlank()) return@withContext false
        when (val auth = authenticateXtream(server.serverUrl, username, password)) {
            is Resource.Success -> {
                val info = auth.data
                if (info?.userInfo?.auth == 1) {
                    val preferred = existingPreferredOutputFormat(server.serverInfo)
                    serverDao.updateServer(
                        server.copy(
                            serverInfo = buildServerInfoJson(info, preferred),
                            expirationDate = info.userInfo?.expDate ?: server.expirationDate,
                            maxConnections = info.userInfo?.maxConnections?.toIntOrNull() ?: server.maxConnections,
                            activeConnections = info.userInfo?.activeConnections?.toIntOrNull() ?: server.activeConnections
                        )
                    )
                    true
                } else false
            }
            else -> false
        }
    }

    /** What the provider says about the active account, used to explain a stream that will not open. */
    enum class AccountCheck { ACTIVE, REJECTED, EXPIRED, LIMIT_REACHED, UNREACHABLE, NOT_APPLICABLE }

    /**
     * Asks the provider about the active Xtream account. A channel that keeps failing is usually a
     * changed password, an expired subscription or a one-connection line already in use elsewhere;
     * telling these apart lets the player say so at once instead of retrying on a black screen.
     */
    suspend fun checkActiveAccount(): AccountCheck = withContext(Dispatchers.IO) {
        val server = serverDao.getActiveServer() ?: return@withContext AccountCheck.NOT_APPLICABLE
        if (!server.serverType.equals("xtream", ignoreCase = true) || server.serverUrl.isBlank()) {
            return@withContext AccountCheck.NOT_APPLICABLE
        }
        val (username, password) = resolveCredentials(server)
        if (username.isBlank()) return@withContext AccountCheck.NOT_APPLICABLE
        try {
            val response = xtreamApi.authenticate(buildApiUrl(server.serverUrl), username, password)
            if (!response.isSuccessful) {
                return@withContext if (response.code() in 401..403) AccountCheck.REJECTED else AccountCheck.UNREACHABLE
            }
            val info = response.body()?.userInfo ?: return@withContext AccountCheck.REJECTED
            if (info.auth != 1) return@withContext AccountCheck.REJECTED
            val status = info.status?.trim()?.lowercase()
            if (!status.isNullOrEmpty() && status != "active") return@withContext AccountCheck.EXPIRED
            val expiresAt = info.expDate?.trim()?.toLongOrNull()
            if (expiresAt != null && expiresAt > 0 && expiresAt * 1000 < System.currentTimeMillis()) {
                return@withContext AccountCheck.EXPIRED
            }
            val max = info.maxConnections?.trim()?.toIntOrNull()
            val active = info.activeConnections?.trim()?.toIntOrNull()
            if (max != null && active != null && max > 0 && active >= max) {
                return@withContext AccountCheck.LIMIT_REACHED
            }
            AccountCheck.ACTIVE
        } catch (e: Exception) {
            AccountCheck.UNREACHABLE
        }
    }

    private fun existingPreferredOutputFormat(serverInfo: String?): String? {
        val json = serverInfo?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            com.google.gson.JsonParser.parseString(json).asJsonObject
                .get("preferred_output_format")?.asString?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }
    
    suspend fun deleteServer(serverId: Long) = withContext(Dispatchers.IO) {
        contentSearchDao.deleteByServer(serverId)
        serverSyncStateDao.deleteByServer(serverId)
        // Watch history and favorites have no foreign key to the source: without this, Continue
        // watching kept showing titles of a deleted source that could no longer be opened.
        watchHistoryDao.deleteByContentPrefix("${serverId}_")
        favoriteDao.deleteAllFavorites(serverId)
        serverDao.deleteServerById(serverId)
        // Clean up encrypted credentials
        credentialManager.deleteCredentials(serverId)
    }

    suspend fun switchActiveServer(serverId: Long, prewarm: Boolean): Resource<ServerEntity> =
        withContext(Dispatchers.IO) {
            val server = serverDao.getServerById(serverId)
                ?: return@withContext Resource.Error("Server not found")

            serverDao.deactivateAllServers()
            serverDao.activateServer(serverId)

            if (prewarm) {
                // Lightweight prewarm: ensure search index exists for active server.
                if (contentSearchDao.countByServer(serverId) == 0) {
                    rebuildSearchIndex(serverId)
                }
            }

            Resource.Success(server.copy(isActive = true))
        }

    suspend fun syncActiveServer(
        syncMode: SyncMode,
        expectedServerId: Long? = null
    ): Resource<ServerSyncStateEntity> =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                val server = getActiveServerSync()
                    ?: return@withContext Resource.Error("No active server selected")
                if (expectedServerId != null && server.id != expectedServerId) {
                    return@withContext Resource.Error("Active server changed")
                }

                val startedAt = System.currentTimeMillis()
                upsertSyncState(server.id, status = "RUNNING", error = null, durationMs = 0L)

                try {
                    // Refresh subscription window first so a renewed/lapsed account is reflected
                    // (content sync alone never re-authenticates).
                    runCatching { refreshActiveServerSubscription() }
                    when (syncMode) {
                        SyncMode.FULL -> {
                            val t0 = System.currentTimeMillis()
                            requireSyncSuccess("categories", fetchAndSaveCategoriesLocked(server))
                            val tCat = System.currentTimeMillis() - t0
                            val chRes = fetchAndSaveChannelsLocked(server)
                            requireSyncSuccess("channels", chRes)
                            val tCh = System.currentTimeMillis() - t0 - tCat
                            val mvRes = fetchAndSaveMoviesLocked(server)
                            requireSyncSuccess("movies", mvRes)
                            val tMv = System.currentTimeMillis() - t0 - tCat - tCh
                            val srRes = fetchAndSaveSeriesLocked(server)
                            requireSyncSuccess("series", srRes)
                            val tSr = System.currentTimeMillis() - t0 - tCat - tCh - tMv
                            fetchEpgForAllChannelsLocked(server)
                            val tEpg = System.currentTimeMillis() - t0 - tCat - tCh - tMv - tSr
                            logInfo(
                                "Sync FULL complete: cat=${tCat}ms ch=${tCh}ms(${chRes.data ?: 0}) mov=${tMv}ms(${mvRes.data ?: 0}) ser=${tSr}ms(${srRes.data ?: 0}) epg=${tEpg}ms"
                            )
                        }
                        SyncMode.DELTA -> {
                            requireSyncSuccess("channels", fetchAndSaveChannelsLocked(server))
                            requireSyncSuccess("movies", fetchAndSaveMoviesLocked(server))
                            requireSyncSuccess("series", fetchAndSaveSeriesLocked(server))
                        }
                        SyncMode.EPG_ONLY -> {
                            fetchEpgForAllChannelsLocked(server)
                        }
                    }

                    val duration = System.currentTimeMillis() - startedAt
                    val state = upsertSyncState(
                        serverId = server.id,
                        status = "SUCCESS",
                        error = null,
                        durationMs = duration
                    )
                    compactSearchIndexIfNeeded(server.id, state)
                    Resource.Success(state)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val duration = System.currentTimeMillis() - startedAt
                    val state = upsertSyncState(
                        serverId = server.id,
                        status = "ERROR",
                        error = e.message,
                        durationMs = duration
                    )
                    Resource.Error(e.message ?: "Sync failed", state)
                }
            }
        }

    suspend fun resolvePlayableByFavorite(favoriteId: Long): PlayableRef? =
        withContext(Dispatchers.IO) {
            val favorite = favoriteDao.getFavoriteById(favoriteId) ?: return@withContext null
            when (favorite.contentType.lowercase(Locale.ROOT)) {
                "channel" -> {
                    val channel = channelDao.getChannelById(favorite.contentId) ?: return@withContext null
                    PlayableRef(
                        type = UnifiedContentType.CHANNEL,
                        contentId = channel.channelId,
                        streamUrl = channel.streamUrl,
                        title = channel.name,
                        posterUrl = normalizeImageUrl(channel.streamIcon),
                        extras = mapOf("serverId" to channel.serverId.toString())
                    )
                }
                "movie" -> {
                    val movie = movieDao.getMovieById(favorite.contentId) ?: return@withContext null
                    PlayableRef(
                        type = UnifiedContentType.MOVIE,
                        contentId = movie.movieId,
                        streamUrl = movie.streamUrl,
                        title = movie.name,
                        posterUrl = normalizeImageUrl(movie.streamIcon),
                        extras = mapOf("serverId" to movie.serverId.toString())
                    )
                }
                "series" -> {
                    val episode = seriesDao.getFirstEpisode(favorite.contentId) ?: return@withContext null
                    PlayableRef(
                        type = UnifiedContentType.EPISODE,
                        contentId = episode.episodeId,
                        streamUrl = episode.streamUrl,
                        title = episode.title ?: favorite.name,
                        posterUrl = normalizeImageUrl(favorite.iconUrl),
                        extras = mapOf("seriesId" to episode.seriesId)
                    )
                }
                else -> null
            }
        }

    suspend fun searchUnified(
        query: String,
        filters: UnifiedSearchFilters = UnifiedSearchFilters(),
        serverScope: ServerScope = ServerScope.ACTIVE,
        limit: Int = 100
    ): List<UnifiedSearchHit> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return@withContext emptyList()

        val serverIds = when (serverScope) {
            ServerScope.ACTIVE -> listOfNotNull(serverDao.getActiveServer()?.id)
            ServerScope.ALL -> serverDao.getAllServersSync().map { it.id }
        }
        if (serverIds.isEmpty()) return@withContext emptyList()

        val ftsQuery = buildFtsQuery(cleanQuery)
        val contentTypes = buildList {
            if (filters.includeLive) add("channel")
            if (filters.includeMovies) add("movie")
            if (filters.includeSeries) add("series")
            if (filters.includeEpisodes) add("episode")
        }
        val indexedResults = mutableListOf<UnifiedSearchHit>()

        if (contentTypes.isNotEmpty()) for (serverId in serverIds) {
            ensureSearchIndexPopulated(serverId)
            val rows = if (ftsQuery.isEmpty()) {
                emptyList()
            } else {
                contentSearchDao.searchFtsByServer(serverId, ftsQuery, limit, contentTypes, cleanQuery)
            }
            // Keep mid-word matches when the prefix query leaves space in the result list.
            val matches = if (rows.size < limit) {
                rows + contentSearchDao.searchLikeByServer(serverId, cleanQuery, limit, contentTypes)
            } else rows
            indexedResults += matches.mapNotNull { row ->
                val type = row.contentType.toUnifiedTypeOrNull() ?: return@mapNotNull null
                UnifiedSearchHit(
                    serverId = row.serverId,
                    contentType = type,
                    contentId = row.contentId,
                    title = row.title,
                    subtitle = row.subtitle,
                    posterUrl = row.posterUrl
                )
            }
        }

        val extras = mutableListOf<UnifiedSearchHit>()
        if (filters.includeFavorites) {
            serverIds.forEach { serverId ->
                extras += favoriteDao.searchFavorites(serverId, cleanQuery, limit).map {
                    UnifiedSearchHit(
                        serverId = it.serverId,
                        contentType = UnifiedContentType.FAVORITE,
                        contentId = it.contentId,
                        title = it.name,
                        posterUrl = it.iconUrl
                    )
                }
            }
        }

        if (filters.includeHistory) {
            extras += watchHistoryDao.searchHistoryNow(cleanQuery, limit).map {
                UnifiedSearchHit(
                    serverId = 0L,
                    contentType = UnifiedContentType.HISTORY,
                    contentId = it.contentId,
                    title = it.name,
                    posterUrl = it.posterUrl
                )
            }
        }

        (indexedResults + extras)
            .distinctBy { "${it.contentType}:${it.contentId}:${it.serverId}" }
            .sortedByDescending { scoreSearchHit(it, cleanQuery) }
            .take(limit)
    }
    
    // Categories
    fun getLiveCategories(serverId: Long): Flow<List<CategoryEntity>> = 
        categoryDao.getCategoriesByType(serverId, "live")
    
    fun getMovieCategories(serverId: Long): Flow<List<CategoryEntity>> = 
        categoryDao.getCategoriesByType(serverId, "movie")
    
    fun getSeriesCategories(serverId: Long): Flow<List<CategoryEntity>> = 
        categoryDao.getCategoriesByType(serverId, "series")
    
    suspend fun fetchAndSaveCategories(server: ServerEntity): Resource<Unit> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            fetchAndSaveCategoriesLocked(server)
        }
    }

    private suspend fun fetchAndSaveCategoriesLocked(server: ServerEntity): Resource<Unit> = withContext(Dispatchers.IO) {
        try {
            val apiUrl = buildApiUrl(server.serverUrl)
            val (username, password) = resolveCredentials(server)
            
            // Fetch live categories
            val liveResponse = xtreamApi.getLiveCategories(apiUrl, username, password)
            if (liveResponse.isSuccessful) {
                val categories = liveResponse.body()?.mapIndexed { index, dto ->
                    CategoryEntity(
                        categoryId = "${server.id}_live_${dto.categoryId}",
                        serverId = server.id,
                        originalId = dto.categoryId ?: "",
                        name = cleanProviderText(dto.categoryName) ?: "Unknown",
                        type = "live",
                        parentId = dto.parentId?.toString(),
                        sortOrder = index
                    )
                } ?: emptyList()
                replaceCategoriesForType(server.id, "live", categories)
            }
            
            // Fetch movie categories
            val vodResponse = xtreamApi.getVodCategories(apiUrl, username, password)
            if (vodResponse.isSuccessful) {
                val categories = vodResponse.body()?.mapIndexed { index, dto ->
                    CategoryEntity(
                        categoryId = "${server.id}_movie_${dto.categoryId}",
                        serverId = server.id,
                        originalId = dto.categoryId ?: "",
                        name = cleanProviderText(dto.categoryName) ?: "Unknown",
                        type = "movie",
                        parentId = dto.parentId?.toString(),
                        sortOrder = index
                    )
                } ?: emptyList()
                replaceCategoriesForType(server.id, "movie", categories)
            }
            
            // Fetch series categories
            val seriesResponse = xtreamApi.getSeriesCategories(apiUrl, username, password)
            if (seriesResponse.isSuccessful) {
                val categories = seriesResponse.body()?.mapIndexed { index, dto ->
                    CategoryEntity(
                        categoryId = "${server.id}_series_${dto.categoryId}",
                        serverId = server.id,
                        originalId = dto.categoryId ?: "",
                        name = cleanProviderText(dto.categoryName) ?: "Unknown",
                        type = "series",
                        parentId = dto.parentId?.toString(),
                        sortOrder = index
                    )
                } ?: emptyList()
                replaceCategoriesForType(server.id, "series", categories)
            }
            
            Resource.Success(Unit)
        } catch (e: Exception) {
            Resource.Error("Failed to fetch categories: ${e.message}")
        }
    }

    private suspend fun replaceCategoriesForType(
        serverId: Long,
        type: String,
        categories: List<CategoryEntity>
    ) {
        if (categories.isEmpty()) return
        database.withTransaction {
            categoryDao.deleteCategoriesByType(serverId, type)
            categoryDao.insertCategories(categories)
        }
    }
    
    // Channels
    fun getAllChannels(serverId: Long): Flow<List<ChannelEntity>> = 
        channelDao.getAllChannels(serverId)

    fun getAllChannelsLimited(serverId: Long, limit: Int): Flow<List<ChannelEntity>> =
        channelDao.getAllChannelsLimited(serverId, limit)
    
    fun getChannelsByCategory(serverId: Long, categoryId: String): Flow<List<ChannelEntity>> =
        channelDao.getChannelsByCategory(serverId, categoryId)

    fun getChannelsByCategoryLimited(serverId: Long, categoryId: String, limit: Int): Flow<List<ChannelEntity>> =
        channelDao.getChannelsByCategoryLimited(serverId, categoryId, limit)

    suspend fun getLiveChannelWindow(serverId: Long, channelId: String): List<ChannelEntity> =
        channelDao.getLiveChannelWindow(serverId, channelId, before = 20, includingCurrent = 21)

    fun observeFilteredLiveChannels(
        serverId: Long, categoryId: String?, query: String, favoritesOnly: Boolean, limit: Int
    ): Flow<List<ChannelEntity>> =
        channelDao.observeFilteredLiveChannels(serverId, categoryId, query, favoritesOnly, limit)

    suspend fun countFilteredLiveChannels(
        serverId: Long, categoryId: String?, query: String, favoritesOnly: Boolean
    ): Int = channelDao.countFilteredLiveChannels(serverId, categoryId, query, favoritesOnly)

    fun getRecentlyAddedChannels(serverId: Long, limit: Int = 30): Flow<List<ChannelEntity>> =
        channelDao.getRecentlyAddedChannels(serverId, limit)
    
    fun searchChannels(serverId: Long, query: String): Flow<List<ChannelEntity>> =
        channelDao.searchChannels(serverId, query)

    suspend fun searchChannelsLimited(serverId: Long, query: String, limit: Int): List<ChannelEntity> =
        withContext(Dispatchers.IO) { channelDao.searchChannelsLimited(serverId, query, limit) }

    suspend fun getChannelsByIds(channelIds: List<String>): List<ChannelEntity> =
        withContext(Dispatchers.IO) {
            if (channelIds.isEmpty()) emptyList() else channelDao.getChannelsByIds(channelIds)
        }

    suspend fun getChannelCategoryCounts(serverId: Long): Map<String, Int> =
        withContext(Dispatchers.IO) {
            channelDao.getChannelCountsByCategory(serverId).associate { it.categoryId to it.itemCount }
        }
    
    suspend fun fetchAndSaveChannels(server: ServerEntity): Resource<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            fetchAndSaveChannelsLocked(server)
        }
    }

    private suspend fun fetchAndSaveChannelsLocked(server: ServerEntity): Resource<Int> = withContext(Dispatchers.IO) {
        val tStart = System.currentTimeMillis()
        try {
            val apiUrl = buildApiUrl(server.serverUrl)
            val (username, password) = resolveCredentials(server)
            var inserted = 0
            val seenIds = HashSet<String>(4096)

            val read = readCatalog(LiveStreamDto::class.java, { it.streamId != null }, {
                xtreamApi.getLiveStreamsRaw(apiUrl, username, password)
            }) { batch, offset ->
                inserted += insertChannelDtos(server, batch, orderOffset = offset, seenIds = seenIds)
                true
            }
            if (read.complete && seenIds.isNotEmpty()) {
                pruneStaleContent(channelDao.getChannelIds(server.id), seenIds, "channels") { stale ->
                    channelDao.deleteChannelsByIds(stale)
                }
            }
            if (inserted > 0) {
                rebuildTypeSearchIndex(server.id, "channel")
                logInfo("fetchChannels: mode=stream count=$inserted ms=${System.currentTimeMillis() - tStart}")
            }
            if (read.error != null) {
                Resource.Error("Failed to fetch channels: ${read.error}")
            } else {
                Resource.Success(channelDao.getChannelCount(server.id))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Resource.Error("Error fetching channels: ${e.message}")
        }
    }

    private suspend fun insertChannelDtos(
        server: ServerEntity,
        dtos: List<LiveStreamDto>,
        orderOffset: Int,
        seenIds: MutableSet<String>
    ): Int {
        if (dtos.isEmpty()) return 0
        val buffer = ArrayList<ChannelEntity>(minOf(API_IMPORT_BATCH_SIZE, dtos.size))
        var inserted = 0
        val baseUrl = server.serverUrl.trimEnd('/')
        val (username, password) = resolveCredentials(server)
        val liveExt = when (preferredLiveOutputFormat(server)) {
            "mpegts", "ts" -> ".ts"
            "rtmp" -> ""
            else -> ".m3u8"
        }
        val livePrefix = "$baseUrl/live/${encodeCredential(username)}/${encodeCredential(password)}/"

        suspend fun flush() {
            if (buffer.isEmpty()) return
            val batch = buffer.toList()
            database.withTransaction {
                channelDao.insertChannels(batch)
            }
            inserted += batch.size
            buffer.clear()
        }

        dtos.forEachIndexed { index, dto ->
            val streamId = dto.streamId ?: return@forEachIndexed
            val channelId = "${server.id}_$streamId"
            seenIds.add(channelId)
            val name = cleanProviderText(dto.name) ?: dto.name ?: "Unknown"
            val categoryId = dto.categoryId?.let { "${server.id}_live_$it" }
            buffer.add(
                ChannelEntity(
                    channelId = channelId,
                    serverId = server.id,
                    streamId = streamId,
                    name = name,
                    streamUrl = dto.directSource?.takeIf { it.isNotBlank() }
                        ?: "$livePrefix$streamId$liveExt",
                    streamIcon = normalizeImageUrl(dto.streamIcon),
                    categoryId = categoryId,
                    epgChannelId = dto.epgChannelId,
                    tvArchive = dto.tvArchive == 1,
                    tvArchiveDuration = dto.tvArchiveDuration ?: 0,
                    isAdult = dto.isAdult == "1",
                    addedAt = parseTimestamp(dto.added),
                    customOrder = dto.num?.takeIf { it > 0 } ?: (orderOffset + index + 1)
                )
            )
            if (buffer.size >= API_IMPORT_BATCH_SIZE) {
                flush()
            }
        }
        flush()
        return inserted
    }

    /**
     * Remove locally cached items whose ids are no longer present on the server, so the library
     * stays in sync as content is taken down — without ever wiping a healthy cache.
     *
     * Callers must only invoke this after a *complete, successful* fetch of the content type
     * (a non-empty response for channels; all category requests succeeding for VOD/series).
     * A safety net additionally refuses to delete more than half of a sizeable catalogue in a
     * single pass, so a truncated-but-"successful" provider response can never empty the library.
     */
    private suspend fun pruneStaleContent(
        existingIds: List<String>,
        seenIds: Set<String>,
        label: String,
        delete: suspend (List<String>) -> Unit
    ) {
        if (seenIds.isEmpty() || existingIds.isEmpty()) return
        val stale = existingIds.filterNot { seenIds.contains(it) }
        if (stale.isEmpty()) return
        if (existingIds.size > 200 && stale.size > existingIds.size / 2) {
            logWarn("Skipping $label prune: ${stale.size}/${existingIds.size} look stale (suspicious truncation)")
            return
        }
        stale.chunked(400).forEach { chunk ->
            database.withTransaction {
                delete(chunk)
            }
        }
        logDebug("Pruned ${stale.size} stale $label")
    }

    // Movies
    fun getAllMovies(serverId: Long): Flow<List<MovieEntity>> = movieDao.getAllMovies(serverId)
    
    fun getMoviesByCategory(serverId: Long, categoryId: String): Flow<List<MovieEntity>> =
        movieDao.getMoviesByCategory(serverId, categoryId)
    
    fun getRecentlyAddedMovies(serverId: Long, limit: Int = 30): Flow<List<MovieEntity>> =
        movieDao.getRecentlyAddedMovies(serverId, limit)

    fun getTopRatedMovies(serverId: Long, limit: Int = 20): Flow<List<MovieEntity>> =
        movieDao.getTopRatedMovies(serverId, limit)
    
    fun searchMovies(serverId: Long, query: String): Flow<List<MovieEntity>> =
        movieDao.searchMovies(serverId, query)

    suspend fun searchMoviesLimited(serverId: Long, query: String, limit: Int): List<MovieEntity> =
        withContext(Dispatchers.IO) { movieDao.searchMoviesLimited(serverId, query, limit) }

    suspend fun getMoviesByIds(movieIds: List<String>): List<MovieEntity> =
        withContext(Dispatchers.IO) {
            if (movieIds.isEmpty()) emptyList() else movieDao.getMoviesByIds(movieIds)
        }
    
    // Movies with Pagination
    fun getMoviesPaginated(serverId: Long, categoryId: String?): Flow<PagingData<MovieEntity>> {
        return Pager(
            config = PagingConfig(
                pageSize = 50,
                prefetchDistance = 15,
                enablePlaceholders = false,
                initialLoadSize = 50
            ),
            pagingSourceFactory = {
                if (categoryId.isNullOrEmpty()) {
                    movieDao.getAllMoviesPaged(serverId)
                } else {
                    movieDao.getMoviesByCategoryPaged(serverId, categoryId)
                }
            }
        ).flow
    }
    
    suspend fun fetchAndSaveMovies(server: ServerEntity): Resource<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            fetchAndSaveMoviesLocked(server)
        }
    }

    private suspend fun fetchAndSaveMoviesLocked(server: ServerEntity): Resource<Int> = withContext(Dispatchers.IO) {
        try {
            val apiUrl = buildApiUrl(server.serverUrl)
            val (username, password) = resolveCredentials(server)
            val seenIds = HashSet<String>(4096)
            val result = fetchCategorizedCatalog(
                categoryIds = getCategoryOriginalIds(server.id, "movie"),
                dtoClass = VodStreamDto::class.java,
                validId = { it.streamId != null },
                categoryOf = { it.categoryId },
                fetch = { categoryId -> xtreamApi.getVodStreamsRaw(apiUrl, username, password, categoryId = categoryId) }
            ) { batch, offset, categoryId ->
                val categorized = if (categoryId == null) batch else batch.map {
                    if (it.categoryId.isNullOrBlank()) it.copy(categoryId = categoryId) else it
                }
                insertMovieDtos(server, categorized, orderOffset = offset, seenIds = seenIds)
            }
            if (result.complete && seenIds.isNotEmpty()) {
                pruneStaleContent(movieDao.getMovieIds(server.id), seenIds, "movies") { stale ->
                    movieDao.deleteMoviesByIds(stale)
                }
            }
            if (result.inserted > 0) rebuildTypeSearchIndex(server.id, "movie")
            val count = movieDao.getMovieCount(server.id)
            if (result.inserted > 0) Resource.Success(result.inserted)
            else if (count > 0 || result.error == null) Resource.Success(count)
            else Resource.Error("Failed to fetch movies: ${result.error}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Resource.Error("Error fetching movies: ${e.message}")
        }
    }

    private suspend fun insertMovieDtos(
        server: ServerEntity,
        dtos: List<VodStreamDto>,
        orderOffset: Int = 0,
        seenIds: MutableSet<String>? = null
    ): Int {
        if (dtos.isEmpty()) return 0

        val buffer = ArrayList<MovieEntity>(minOf(API_IMPORT_BATCH_SIZE, dtos.size))
        var inserted = 0
        val baseUrl = server.serverUrl.trimEnd('/')
        val (username, password) = resolveCredentials(server)
        val moviePrefix = "$baseUrl/movie/${encodeCredential(username)}/${encodeCredential(password)}/"

        suspend fun flush() {
            if (buffer.isEmpty()) return
            val batch = buffer.toList()
            database.withTransaction {
                movieDao.insertMovies(batch)
            }
            inserted += batch.size
            buffer.clear()
        }

        dtos.forEachIndexed { index, dto ->
            val streamId = dto.streamId ?: return@forEachIndexed
            val movieId = "${server.id}_$streamId"
            seenIds?.add(movieId)
            val name = cleanProviderText(dto.name) ?: dto.name ?: "Unknown"
            val categoryId = dto.categoryId?.let { "${server.id}_movie_$it" }
            buffer.add(
                MovieEntity(
                    movieId = movieId,
                    serverId = server.id,
                    streamId = streamId,
                    name = name,
                    streamUrl = dto.directSource?.takeIf { it.isNotBlank() }
                        ?: "$moviePrefix$streamId.${dto.containerExtension ?: "mp4"}",
                    containerExtension = dto.containerExtension,
                    streamIcon = normalizeImageUrl(dto.streamIcon),
                    categoryId = categoryId,
                    rating = tenPointRating(dto.rating, dto.rating5Based),
                    addedTimestamp = parseTimestamp(dto.added),
                    isAdult = dto.isAdult == "1",
                    serverOrder = dto.num?.takeIf { it > 0 } ?: (orderOffset + index + 1)
                )
            )

            if (buffer.size >= API_IMPORT_BATCH_SIZE) {
                flush()
            }
        }

        flush()
        return inserted
    }
    
    suspend fun updateMovieProgress(movieId: String, position: Long) {
        movieDao.updateWatchProgress(movieId, position)
    }
    
    // Series
    fun getAllSeries(serverId: Long): Flow<List<SeriesEntity>> = seriesDao.getAllSeries(serverId)
    
    fun getSeriesByCategory(serverId: Long, categoryId: String): Flow<List<SeriesEntity>> =
        seriesDao.getSeriesByCategory(serverId, categoryId)
    
    fun getRecentlyAddedSeries(serverId: Long, limit: Int = 30): Flow<List<SeriesEntity>> =
        seriesDao.getRecentlyAddedSeries(serverId, limit)

    fun getTopRatedSeries(serverId: Long, limit: Int = 20): Flow<List<SeriesEntity>> =
        seriesDao.getTopRatedSeries(serverId, limit)

    fun getEpisodes(seriesId: String): Flow<List<EpisodeEntity>> =
        seriesDao.getEpisodes(seriesId)
    
    fun searchSeries(serverId: Long, query: String): Flow<List<SeriesEntity>> =
        seriesDao.searchSeries(serverId, query)

    suspend fun searchSeriesLimited(serverId: Long, query: String, limit: Int): List<SeriesEntity> =
        withContext(Dispatchers.IO) { seriesDao.searchSeriesLimited(serverId, query, limit) }

    suspend fun getSeriesByIds(seriesIds: List<String>): List<SeriesEntity> =
        withContext(Dispatchers.IO) {
            if (seriesIds.isEmpty()) emptyList() else seriesDao.getSeriesByIds(seriesIds)
        }
    
    // Series with Pagination
    fun getSeriesPaginated(serverId: Long, categoryId: String?): Flow<PagingData<SeriesEntity>> {
        return Pager(
            config = PagingConfig(
                pageSize = 50,
                prefetchDistance = 15,
                enablePlaceholders = false,
                initialLoadSize = 50
            ),
            pagingSourceFactory = {
                if (categoryId.isNullOrEmpty()) {
                    seriesDao.getAllSeriesPaged(serverId)
                } else {
                    seriesDao.getSeriesByCategoryPaged(serverId, categoryId)
                }
            }
        ).flow
    }
    
    suspend fun fetchAndSaveSeries(server: ServerEntity): Resource<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            fetchAndSaveSeriesLocked(server)
        }
    }

    private suspend fun fetchAndSaveSeriesLocked(server: ServerEntity): Resource<Int> = withContext(Dispatchers.IO) {
        try {
            val apiUrl = buildApiUrl(server.serverUrl)
            val (username, password) = resolveCredentials(server)
            val seenIds = HashSet<String>(4096)
            val result = fetchCategorizedCatalog(
                categoryIds = getCategoryOriginalIds(server.id, "series"),
                dtoClass = SeriesDto::class.java,
                validId = { it.seriesId != null },
                categoryOf = { it.categoryId },
                fetch = { categoryId -> xtreamApi.getSeriesRaw(apiUrl, username, password, categoryId = categoryId) }
            ) { batch, offset, categoryId ->
                val categorized = if (categoryId == null) batch else batch.map {
                    if (it.categoryId.isNullOrBlank()) it.copy(categoryId = categoryId) else it
                }
                insertSeriesDtos(server, categorized, orderOffset = offset, seenIds = seenIds)
            }
            if (result.complete && seenIds.isNotEmpty()) {
                pruneStaleContent(seriesDao.getSeriesIds(server.id), seenIds, "series") { stale ->
                    seriesDao.deleteEpisodesBySeriesIds(stale)
                    seriesDao.deleteSeriesByIds(stale)
                }
            }
            if (result.inserted > 0) rebuildTypeSearchIndex(server.id, "series")
            val count = seriesDao.getSeriesCount(server.id)
            if (result.inserted > 0) Resource.Success(result.inserted)
            else if (count > 0 || result.error == null) Resource.Success(count)
            else Resource.Error("Failed to fetch series: ${result.error}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Resource.Error("Error fetching series: ${e.message}")
        }
    }

    private data class CatalogRead(
        val complete: Boolean,
        val rows: Int = 0,
        val error: String? = null
    )

    private data class CatalogImport(val inserted: Int, val complete: Boolean, val error: String?)

    private suspend fun <T> fetchCategorizedCatalog(
        categoryIds: List<String>,
        dtoClass: Class<T>,
        validId: (T) -> Boolean,
        categoryOf: (T) -> String?,
        fetch: suspend (String?) -> Response<ResponseBody>,
        insert: suspend (List<T>, Int, String?) -> Int
    ): CatalogImport {
        var inserted = 0
        val bulk = readCatalog(dtoClass, validId, { fetch(null) }) { batch, offset ->
            // Some providers only supply category membership on filtered requests.
            if (offset == 0 && categoryIds.isNotEmpty() && batch.none { !categoryOf(it).isNullOrBlank() }) {
                false
            } else {
                inserted += insert(batch, offset, null)
                true
            }
        }
        if ((bulk.error == null && bulk.rows > 0) || categoryIds.isEmpty()) {
            return CatalogImport(inserted, bulk.complete, bulk.error)
        }

        // Consume and close each response before opening another. Some providers ignore
        // category_id and return the full catalogue even for a filtered request.
        var allCategoriesRead = true
        var sawUsableResponse = false
        var firstError: String? = null
        var orderOffset = 0
        for (categoryId in categoryIds) {
            var otherCategoryRows = 0
            val read = readCatalog(dtoClass, validId, { fetch(categoryId) }) { batch, offset ->
                otherCategoryRows += batch.count {
                    val returnedCategory = categoryOf(it)
                    !returnedCategory.isNullOrBlank() && returnedCategory != categoryId
                }
                inserted += insert(batch, orderOffset + offset, categoryId)
                true
            }
            orderOffset += read.rows
            allCategoriesRead = allCategoriesRead && read.complete
            sawUsableResponse = sawUsableResponse || read.error == null
            firstError = firstError ?: read.error
            if (read.complete && read.rows > API_IMPORT_BATCH_SIZE && otherCategoryRows > read.rows / 2) {
                // A provider that disregards the filter cannot prove that every group was read.
                return CatalogImport(inserted, complete = false, error = null)
            }
        }
        return CatalogImport(inserted, allCategoriesRead, if (sawUsableResponse) null else firstError ?: bulk.error)
    }

    private suspend fun <T> readCatalog(
        dtoClass: Class<T>,
        validId: (T) -> Boolean,
        fetch: suspend () -> Response<ResponseBody>,
        onBatch: suspend (List<T>, Int) -> Boolean
    ): CatalogRead {
        var offset = 0
        try {
            val response = fetch()
            if (!response.isSuccessful) {
                response.errorBody()?.close()
                return CatalogRead(complete = false, error = "HTTP ${response.code()}")
            }
            val body = response.body() ?: return CatalogRead(complete = false, error = "empty response")
            body.use {
                val json = JsonReader(it.charStream()).apply { isLenient = true }
                if (json.peek() != JsonToken.BEGIN_ARRAY) {
                    return CatalogRead(complete = false, error = "expected a catalogue array")
                }
                json.beginArray()
                val batch = ArrayList<T>(CATALOG_BATCH_SIZE)
                var skippedRow = false
                val adapter = streamGson.getAdapter(dtoClass)
                val treeAdapter = streamGson.getAdapter(JsonElement::class.java)
                val coroutineContext = currentCoroutineContext()
                while (json.hasNext()) {
                    coroutineContext.ensureActive()
                    // Consume a whole value before mapping it. A bad field in one row must
                    // not leave the reader stuck inside that row or hide the rest of the array.
                    val row = treeAdapter.read(json)
                    val item = try {
                        adapter.fromJsonTree(row)
                    } catch (_: JsonParseException) {
                        null
                    } catch (_: NumberFormatException) {
                        null
                    }
                    if (item == null || !validId(item)) {
                        skippedRow = true
                        continue
                    }
                    batch.add(item)
                    if (batch.size == CATALOG_BATCH_SIZE) {
                        if (!onBatch(batch, offset)) return CatalogRead(complete = false)
                        offset += batch.size
                        batch.clear()
                    }
                }
                json.endArray()
                if (json.peek() != JsonToken.END_DOCUMENT) {
                    return CatalogRead(complete = false, rows = offset, error = "unexpected catalogue data")
                }
                if (batch.isNotEmpty()) {
                    if (!onBatch(batch, offset)) return CatalogRead(complete = false)
                    offset += batch.size
                }
                return CatalogRead(complete = !skippedRow, rows = offset)
            }
        } catch (_: IOException) {
            return CatalogRead(complete = false, rows = offset, error = "catalogue download interrupted")
        } catch (_: JsonParseException) {
            return CatalogRead(complete = false, rows = offset, error = "invalid catalogue response")
        }
    }

    private suspend fun insertSeriesDtos(
        server: ServerEntity,
        dtos: List<SeriesDto>,
        orderOffset: Int = 0,
        seenIds: MutableSet<String>? = null
    ): Int {
        if (dtos.isEmpty()) return 0

        val buffer = ArrayList<SeriesEntity>(minOf(API_IMPORT_BATCH_SIZE, dtos.size))
        var inserted = 0

        suspend fun flush() {
            if (buffer.isEmpty()) return
            val batch = buffer.toList()
            database.withTransaction {
                seriesDao.insertSeries(batch)
            }
            inserted += batch.size
            buffer.clear()
        }

        dtos.forEachIndexed { index, dto ->
            val seriesId = dto.seriesId ?: return@forEachIndexed
            val localSeriesId = "${server.id}_$seriesId"
            seenIds?.add(localSeriesId)
            val name = cleanProviderText(dto.name) ?: dto.name ?: "Unknown"
            val categoryId = dto.categoryId?.let { "${server.id}_series_$it" }
            buffer.add(
                SeriesEntity(
                    seriesId = localSeriesId,
                    serverId = server.id,
                    originalSeriesId = seriesId,
                    name = name,
                    cover = normalizeImageUrl(dto.cover),
                    categoryId = categoryId,
                    rating = tenPointRating(dto.rating, dto.rating5Based),
                    plot = cleanProviderText(dto.plot),
                    cast = dto.cast,
                    director = dto.director,
                    genre = dto.genre,
                    releaseDate = dto.releaseDate ?: dto.releaseDateAlt,
                    lastModified = parseTimestamp(dto.lastModified),
                    backdrop = normalizeImageUrl(dto.backdropPath?.firstOrNull()),
                    youtubeTrailer = dto.youtubeTrailer,
                    tmdbId = dto.tmdbId,
                    isAdult = dto.isAdult == "1",
                    serverOrder = dto.num?.takeIf { it > 0 } ?: (orderOffset + index + 1)
                )
            )

            if (buffer.size >= API_IMPORT_BATCH_SIZE) {
                flush()
            }
        }

        flush()
        return inserted
    }

    private suspend fun getCategoryOriginalIds(serverId: Long, type: String): List<String> =
        categoryDao.getCategoriesByTypeOnce(serverId, type)
            .mapNotNull { category ->
                category.originalId.trim().takeIf { it.isNotEmpty() }
            }
            .distinct()

    suspend fun getSeriesInfo(
        server: ServerEntity,
        seriesId: Int
    ): Resource<SeriesInfoResponse> = withContext(Dispatchers.IO) {
        try {
            val apiUrl = buildApiUrl(server.serverUrl)
            val (username, password) = resolveCredentials(server)
            val response = xtreamApi.getSeriesInfo(
                apiUrl, 
                username, 
                password, 
                seriesId = seriesId
            )
            
            if (response.isSuccessful && response.body() != null) {
                Resource.Success(response.body()!!)
            } else {
                Resource.Error("Failed to fetch series info: ${response.code()}")
            }
        } catch (e: Exception) {
            Resource.Error("Error: ${e.message}")
        }
    }

    /**
     * Fetches a film's full details (plot, runtime, credits, backdrop). With [persist] false
     * nothing is written: the library preview uses that, because a write to `movies`
     * invalidates the paged grid the viewer is browsing.
     */
    suspend fun refreshMovieDetails(
        movie: MovieEntity,
        persist: Boolean = true
    ): Resource<MovieEntity> = withContext(Dispatchers.IO) {
        try {
            val server = serverDao.getServerById(movie.serverId)
                ?: return@withContext Resource.Error("Server not found")
            if (!server.serverType.equals("xtream", ignoreCase = true)) {
                return@withContext Resource.Success(movie)
            }

            val apiUrl = buildApiUrl(server.serverUrl)
            val (username, password) = resolveCredentials(server)
            val response = xtreamApi.getVodInfo(apiUrl, username, password, vodId = movie.streamId)
            if (!response.isSuccessful) {
                return@withContext Resource.Error("Failed to fetch movie details: ${response.code()}")
            }

            val body = response.body() ?: return@withContext Resource.Success(movie)
            val info = body.info
            val movieData = body.movieData
            val streamId = movieData?.streamId ?: movie.streamId
            val extension = firstNonBlank(movieData?.containerExtension, movie.containerExtension)
            val directSource = movieData?.directSource?.takeIf { it.isNotBlank() }
            val releaseDate = firstNonBlank(info?.releaseDate, info?.releaseDateAlt, movie.releaseDate)
            val poster = normalizeImageUrl(firstNonBlank(info?.movieImage, movie.streamIcon)) ?: movie.streamIcon
            val backdrop = normalizeImageUrl(info?.backdropPath?.firstOrNull()) ?: movie.backdrop

            val enriched = movie.copy(
                streamId = streamId,
                name = firstNonBlank(info?.name, movieData?.name, movie.name) ?: movie.name,
                streamUrl = directSource ?: buildStreamUrl(server, streamId, "movie", extension),
                containerExtension = extension,
                streamIcon = poster,
                categoryId = movieData?.categoryId?.takeIf { it.isNotBlank() }?.let { "${server.id}_movie_$it" }
                    ?: movie.categoryId,
                rating = tenPointRating(info?.rating, null) ?: movie.rating,
                plot = cleanProviderText(firstNonBlank(info?.plot, movie.plot)),
                cast = firstNonBlank(info?.cast, movie.cast),
                director = firstNonBlank(info?.director, movie.director),
                genre = firstNonBlank(info?.genre, movie.genre),
                releaseDate = releaseDate,
                year = movie.year ?: releaseDate?.takeIf { it.length >= 4 }?.take(4),
                duration = firstNonBlank(info?.duration, movie.duration),
                durationSeconds = info?.durationSecs ?: movie.durationSeconds,
                backdrop = backdrop,
                youtubeTrailer = firstNonBlank(info?.youtubeTrailer, movie.youtubeTrailer),
                tmdbId = info?.tmdbId ?: movie.tmdbId,
                addedTimestamp = movieData?.added?.takeIf { it.isNotBlank() }?.let { parseTimestamp(it) }
                    ?: movie.addedTimestamp
            )

            if (!persist) return@withContext Resource.Success(enriched)
            movieDao.updateMovie(enriched)
            contentSearchDao.upsertAll(
                listOf(
                    contentSearchEntity(
                        serverId = server.id,
                        contentType = "movie",
                        contentId = enriched.movieId,
                        title = enriched.name,
                        subtitle = enriched.categoryId,
                        posterUrl = enriched.streamIcon
                    )
                )
            )
            Resource.Success(enriched)
        } catch (e: Exception) {
            Resource.Error("Error fetching movie details: ${e.message}")
        }
    }

    /**
     * Builds before 3.1.0 stored Xtream short-EPG titles still base64-encoded, so Live TV showed
     * strings like "VGFsayBvZiB0aGUgVG93bg==" until the schedule rolled over. Decodes them in
     * place once after the update. Returns the number of repaired programmes.
     */
    /**
     * Before 3.1.0, deleting a source left its watch history and favorites behind, so Continue
     * watching showed titles that could no longer open. Removes those leftovers once.
     */
    suspend fun pruneOrphanedPersonalData(): Int = withContext(Dispatchers.IO) {
        watchHistoryDao.deleteOrphans() + favoriteDao.deleteOrphans()
    }

    suspend fun repairEncodedEpgText(): Int = withContext(Dispatchers.IO) {
        val candidates = epgDao.getBase64ShapedTitles(System.currentTimeMillis() - 6 * 60 * 60 * 1000L)
        val repaired = com.mo.moplayer.data.util.XtreamEpgText.repairStored(
            candidates,
            channelOf = { it.serverId to it.streamId },
            titleOf = { it.title },
            descriptionOf = { it.description },
            copy = { row, title, description -> row.copy(title = title, description = description) }
        )
        repaired.chunked(500).forEach { epgDao.insertAll(it) }
        repaired.size
    }

    suspend fun refreshSeriesDetails(
        series: SeriesEntity,
        force: Boolean = false
    ): Resource<CachedSeriesDetails> = withContext(Dispatchers.IO) {
        try {
            val cachedEpisodes = seriesDao.getEpisodes(series.seriesId).first()
            val server = serverDao.getServerById(series.serverId)
                ?: return@withContext Resource.Error("Server not found")
            if (!server.serverType.equals("xtream", ignoreCase = true)) {
                return@withContext Resource.Success(CachedSeriesDetails(series, cachedEpisodes))
            }
            if (!force && cachedEpisodes.isNotEmpty() && hasUsefulSeriesDetails(series)) {
                return@withContext Resource.Success(CachedSeriesDetails(series, cachedEpisodes))
            }

            when (val result = getSeriesInfo(server, series.originalSeriesId)) {
                is Resource.Success -> {
                    val response = result.data ?: return@withContext Resource.Success(
                        CachedSeriesDetails(series, cachedEpisodes)
                    )
                    val info = response.info
                    val releaseDate = firstNonBlank(info?.releaseDate, info?.releaseDateAlt, series.releaseDate)
                    val enriched = series.copy(
                        name = firstNonBlank(info?.name, series.name) ?: series.name,
                        cover = normalizeImageUrl(firstNonBlank(info?.cover, series.cover)) ?: series.cover,
                        plot = cleanProviderText(firstNonBlank(info?.plot, series.plot)),
                        cast = firstNonBlank(info?.cast, series.cast),
                        director = firstNonBlank(info?.director, series.director),
                        genre = firstNonBlank(info?.genre, series.genre),
                        releaseDate = releaseDate,
                        lastModified = series.lastModified,
                        rating = tenPointRating(info?.rating, info?.rating5Based) ?: series.rating,
                        backdrop = normalizeImageUrl(info?.backdropPath?.firstOrNull()) ?: series.backdrop,
                        youtubeTrailer = firstNonBlank(info?.youtubeTrailer, series.youtubeTrailer),
                        tmdbId = info?.tmdbId ?: series.tmdbId
                    )

                    val episodes = buildEpisodeEntities(server, enriched, response.episodes, cachedEpisodes)
                    seriesDao.updateSeries(enriched)
                    if (episodes.isNotEmpty()) {
                        seriesDao.deleteEpisodes(enriched.seriesId)
                        episodes.chunked(API_IMPORT_BATCH_SIZE).forEach { seriesDao.insertEpisodes(it) }
                    }
                    contentSearchDao.upsertAll(
                        listOf(
                            contentSearchEntity(
                                serverId = server.id,
                                contentType = "series",
                                contentId = enriched.seriesId,
                                title = enriched.name,
                                subtitle = enriched.categoryId,
                                posterUrl = enriched.cover
                            )
                        )
                    )

                    Resource.Success(CachedSeriesDetails(enriched, episodes.ifEmpty { cachedEpisodes }))
                }
                is Resource.Error -> {
                    if (cachedEpisodes.isNotEmpty()) {
                        Resource.Success(CachedSeriesDetails(series, cachedEpisodes))
                    } else {
                        Resource.Error(result.message ?: "Failed to fetch series details")
                    }
                }
                is Resource.Loading -> Resource.Loading()
            }
        } catch (e: Exception) {
            Resource.Error("Error fetching series details: ${e.message}")
        }
    }
    
    // Favorites
    fun getAllFavorites(serverId: Long): Flow<List<FavoriteEntity>> = 
        favoriteDao.getAllFavorites(serverId)
    
    fun isFavorite(serverId: Long, contentId: String): Flow<Boolean> =
        favoriteDao.isFavorite(serverId, contentId)
    
    suspend fun toggleFavorite(
        serverId: Long,
        contentId: String,
        contentType: String,
        name: String,
        iconUrl: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val existing = favoriteDao.getFavorite(serverId, contentId)
        if (existing != null) {
            favoriteDao.removeFavorite(serverId, contentId)
            false
        } else {
            val favorite = FavoriteEntity(
                serverId = serverId,
                contentId = contentId,
                contentType = contentType,
                name = name,
                iconUrl = normalizeImageUrl(iconUrl)
            )
            favoriteDao.addFavorite(favorite)
            true
        }
    }
    
    // EPG Operations
    suspend fun getCurrentProgram(streamId: Int, serverId: Long): EpgEntity? {
        return epgDao.getCurrentProgram(streamId, serverId)
    }
    
    suspend fun getNextProgram(streamId: Int, serverId: Long): EpgEntity? {
        return epgDao.getNextProgram(streamId, serverId)
    }
    
    suspend fun getUpcomingPrograms(streamId: Int, serverId: Long, limit: Int = 5): List<EpgEntity> {
        return epgDao.getUpcomingPrograms(streamId, serverId, limit)
    }
    
    suspend fun getEpgForDay(streamId: Int, serverId: Long, dayStart: Long, dayEnd: Long): List<EpgEntity> {
        return epgDao.getEpgForDay(streamId, serverId, dayStart, dayEnd)
    }

    /**
     * EPG for a set of channels across a visible window, grouped by streamId.
     * Backs the full program-guide grid. SQLite caps a single statement at ~999 bound
     * args, so we chunk the streamId list and merge the results.
     */
    suspend fun getEpgWindowForChannels(
        serverId: Long,
        streamIds: List<Int>,
        windowStart: Long,
        windowEnd: Long
    ): Map<Int, List<EpgEntity>> = withContext(Dispatchers.IO) {
        if (streamIds.isEmpty()) return@withContext emptyMap()
        val out = HashMap<Int, MutableList<EpgEntity>>(streamIds.size)
        streamIds.distinct().chunked(900).forEach { chunk ->
            epgDao.getEpgForChannelsInWindow(serverId, chunk, windowStart, windowEnd).forEach { entity ->
                out.getOrPut(entity.streamId) { mutableListOf() }.add(entity)
            }
        }
        out
    }

    /**
     * Which of the given channels already hold EPG inside the window — so the guide can
     * fetch only the ones that are missing it.
     */
    suspend fun getChannelsWithEpgInWindow(
        serverId: Long,
        streamIds: List<Int>,
        windowStart: Long,
        windowEnd: Long
    ): Set<Int> = withContext(Dispatchers.IO) {
        if (streamIds.isEmpty()) return@withContext emptySet()
        val have = HashSet<Int>(streamIds.size)
        streamIds.distinct().chunked(900).forEach { chunk ->
            have.addAll(epgDao.getChannelsWithEpgInWindow(serverId, chunk, windowStart, windowEnd))
        }
        have
    }
    
    suspend fun hasEpgData(streamId: Int, serverId: Long): Boolean {
        return epgDao.hasEpgData(streamId, serverId)
    }
    
    suspend fun fetchAndSaveEpg(server: ServerEntity, streamId: Int): Resource<Int> = withContext(Dispatchers.IO) {
        try {
            val apiUrl = buildApiUrl(server.serverUrl)
            val (username, password) = resolveCredentials(server)
            val response = xtreamApi.getShortEpg(apiUrl, username, password, streamId = streamId, limit = 20)
            
            if (response.isSuccessful) {
                val epgMap = response.body()
                if (epgMap != null) {
                    val epgListings = mutableListOf<EpgEntity>()
                    val dtos = epgMap.values.flatten()
                    // Xtream sends short-EPG titles and descriptions base64-encoded.
                    val encoded = com.mo.moplayer.data.util.XtreamEpgText.looksEncoded(dtos.map { it.title })
                    fun text(value: String?) =
                        if (encoded) com.mo.moplayer.data.util.XtreamEpgText.decode(value) else value

                    dtos.forEach { dto ->
                        val startTime = dto.startTimestamp?.times(1000) ?: parseEpgTime(dto.start)
                        val endTime = dto.stopTimestamp?.times(1000) ?: parseEpgTime(dto.end)
                        
                        if (startTime != null && endTime != null) {
                            epgListings.add(
                                EpgEntity(
                                    id = "${streamId}_${startTime}",
                                    channelId = dto.channelId ?: streamId.toString(),
                                    streamId = streamId,
                                    serverId = server.id,
                                    title = cleanProviderText(text(dto.title)) ?: "Unknown Program",
                                    description = cleanProviderText(text(dto.description)),
                                    lang = dto.lang,
                                    startTime = startTime,
                                    endTime = endTime
                                )
                            )
                        }
                    }
                    
                    if (epgListings.isNotEmpty()) {
                        epgDao.insertAll(epgListings)
                    }
                    
                    Resource.Success(epgListings.size)
                } else {
                    Resource.Success(0) // Safe valid response but empty
                }
            } else {
                Resource.Error("Failed to fetch EPG: ${response.code()}")
            }
        } catch (e: Exception) {
            Resource.Error("Error fetching EPG: ${e.message}")
        }
    }
    
    suspend fun fetchEpgForAllChannels(server: ServerEntity): Resource<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            fetchEpgForAllChannelsLocked(server)
        }
    }

    private suspend fun fetchEpgForAllChannelsLocked(server: ServerEntity): Resource<Int> = withContext(Dispatchers.IO) {
        try {
            val topStreamIds = channelDao.getTopStreamIds(server.id, EPG_BULK_MAX_CHANNELS * 2)
            val now = System.currentTimeMillis()
            val existingWithEpg = if (topStreamIds.isNotEmpty()) {
                epgDao.getChannelsWithEpgInWindow(server.id, topStreamIds, now, now + 60_000L).toHashSet()
            } else {
                emptySet()
            }
            val missingStreamIds = topStreamIds
                .filter { it !in existingWithEpg }
                .take(EPG_BULK_MAX_CHANNELS)

            var totalEpgCount = 0
            var processedCount = 0

            val semaphore = Semaphore(EPG_BULK_CONCURRENCY)
            missingStreamIds.chunked(EPG_BULK_BATCH_SIZE).forEach { batch ->
                val batchTotal = coroutineScope {
                    batch.map { streamId ->
                        async {
                            semaphore.withPermit {
                                try {
                                    val result = fetchAndSaveEpg(server, streamId)
                                    if (result is Resource.Success) result.data ?: 0 else 0
                                } catch (_: Exception) {
                                    0
                                }
                            }
                        }
                    }.awaitAll().sum()
                }
                totalEpgCount += batchTotal
                processedCount += batch.size
                if (processedCount < missingStreamIds.size) {
                    kotlinx.coroutines.delay(80)
                }
            }

            val existing = serverSyncStateDao.getState(server.id)
            serverSyncStateDao.upsert(
                ServerSyncStateEntity(
                    serverId = server.id,
                    lastSyncAt = existing?.lastSyncAt ?: System.currentTimeMillis(),
                    lastStatus = existing?.lastStatus ?: "SUCCESS",
                    lastError = existing?.lastError,
                    totalChannels = channelDao.getChannelCount(server.id),
                    totalMovies = movieDao.getMovieCount(server.id),
                    totalSeries = seriesDao.getSeriesCount(server.id),
                    totalCategories = categoryDao.getCategoryCount(server.id),
                    totalEpgItems = epgDao.getEpgCount(server.id),
                    lastDurationMs = existing?.lastDurationMs ?: 0L
                )
            )
            
            Resource.Success(totalEpgCount)
        } catch (e: Exception) {
            Resource.Error("Error fetching EPG for channels: ${e.message}")
        }
    }
    
    suspend fun cleanupOldEpg() = withContext(Dispatchers.IO) {
        // Delete EPG entries older than 24 hours
        val cutoffTime = System.currentTimeMillis() - (24 * 60 * 60 * 1000)
        epgDao.deleteOldEpg(cutoffTime)
    }
    
    private fun parseEpgTime(timeString: String?): Long? {
        if (timeString.isNullOrEmpty()) return null
        return try {
            EPG_DATE_FORMAT.get()?.parse(timeString)?.time
        } catch (e: Exception) {
            null
        }
    }
    
    // TV Archive (Catch-up) URL Builder
    fun buildArchiveUrl(server: ServerEntity, streamId: Int, startTimestamp: Long, durationMinutes: Int): String {
        val baseUrl = server.serverUrl.trimEnd('/')
        val (username, password) = credentialManager.getCredentials(server.id) ?: ("" to "")
        // Format: /timeshift/{username}/{password}/{duration}/{start}/{stream_id}.ts
        return "$baseUrl/timeshift/${encodeCredential(username)}/${encodeCredential(password)}/$durationMinutes/$startTimestamp/$streamId.ts"
    }
    
    fun buildArchiveM3u8Url(server: ServerEntity, streamId: Int, startTimestamp: Long, durationMinutes: Int): String {
        val baseUrl = server.serverUrl.trimEnd('/')
        val (username, password) = credentialManager.getCredentials(server.id) ?: ("" to "")
        // Alternative format with m3u8
        return "$baseUrl/streaming/timeshift.php?username=${encodeCredential(username)}&password=${encodeCredential(password)}&stream=$streamId&start=$startTimestamp&duration=$durationMinutes"
    }
    
    // M3U Import
    suspend fun importM3uPlaylist(
        content: String,
        serverName: String
    ): Resource<Long> = withContext(Dispatchers.IO) {
        try {
            val parseResult = m3uParser.parse(content)
            importParsedM3u(parseResult, serverName)
        } catch (e: Exception) {
            Resource.Error("Failed to import M3U: ${e.message}")
        }
    }

    suspend fun importM3uPlaylist(
        inputStream: InputStream,
        serverName: String,
        playlistUrl: String? = null,
        epgUrl: String? = null,
        onProgress: (Int) -> Unit = {}
    ): Resource<Long> = withContext(Dispatchers.IO) {
        try {
            importLargeM3uPlaylist(inputStream, serverName, playlistUrl, epgUrl, onProgress)
        } catch (e: Exception) {
            Resource.Error("Failed to import M3U: ${e.message}")
        }
    }

    private suspend fun importLargeM3uPlaylist(
        inputStream: InputStream,
        serverName: String,
        playlistUrl: String?,
        epgUrl: String?,
        onProgress: (Int) -> Unit
    ): Resource<Long> {
        val serverId = saveServer(
            name = serverName,
            serverUrl = "",
            username = "",
            password = "",
            serverType = "m3u"
        )

        return try {
            val importTimestamp = System.currentTimeMillis()
            val categoryOrderMap = linkedMapOf<String, Int>()
            val categoryIdMap = hashMapOf<String, String>()
            val seriesIdMap = hashMapOf<String, String>()
            val pendingCategories = mutableListOf<CategoryEntity>()
            val pendingChannels = mutableListOf<ChannelEntity>()
            val pendingMovies = mutableListOf<MovieEntity>()
            val pendingSeries = mutableListOf<SeriesEntity>()
            val pendingEpisodes = mutableListOf<EpisodeEntity>()
            val pendingSearchItems = mutableListOf<ContentSearchEntity>()
            var streamIndex = 0
            var importedItems = 0
            var liveCount = 0
            var movieCount = 0
            var seriesCount = 0

            suspend fun flushPendingImport() {
                if (
                    pendingCategories.isEmpty() &&
                    pendingChannels.isEmpty() &&
                    pendingMovies.isEmpty() &&
                    pendingSeries.isEmpty() &&
                    pendingEpisodes.isEmpty() &&
                    pendingSearchItems.isEmpty()
                ) {
                    return
                }
                val categoriesBatch = pendingCategories.toList()
                val channelsBatch = pendingChannels.toList()
                val moviesBatch = pendingMovies.toList()
                val seriesBatch = pendingSeries.toList()
                val episodesBatch = pendingEpisodes.toList()
                val searchBatch = pendingSearchItems.toList()
                database.withTransaction {
                    if (categoriesBatch.isNotEmpty()) {
                        categoryDao.insertCategories(categoriesBatch)
                    }
                    if (channelsBatch.isNotEmpty()) {
                        channelDao.insertChannels(channelsBatch)
                    }
                    if (moviesBatch.isNotEmpty()) {
                        movieDao.insertMovies(moviesBatch)
                    }
                    if (seriesBatch.isNotEmpty()) {
                        seriesDao.insertSeries(seriesBatch)
                    }
                    if (episodesBatch.isNotEmpty()) {
                        seriesDao.insertEpisodes(episodesBatch)
                    }
                    if (searchBatch.isNotEmpty()) {
                        contentSearchDao.upsertAll(searchBatch)
                    }
                }
                pendingCategories.clear()
                pendingChannels.clear()
                pendingMovies.clear()
                pendingSeries.clear()
                pendingEpisodes.clear()
                pendingSearchItems.clear()
            }

            val summary = inputStream.use { stream ->
                m3uParser.parseStreaming(stream) { item ->
                    importedItems += 1
                    if (importedItems == 1 || importedItems % 250 == 0) {
                        onProgress(importedItems)
                    }
                    val contentType = when {
                        item.isLive -> "live"
                        item.isSeries -> "series"
                        else -> "movie"
                    }
                    val categoryName = item.group?.takeIf { it.isNotBlank() } ?: "Uncategorized"
                    val categoryKey = "$contentType:$categoryName"
                    val categoryId = categoryIdMap.getOrPut(categoryKey) {
                        val id = m3uCategoryId(serverId, categoryName, contentType)
                        pendingCategories += CategoryEntity(
                            categoryId = id,
                            serverId = serverId,
                            originalId = categoryName.hashCode().toString(),
                            name = categoryName,
                            type = contentType,
                            sortOrder = categoryOrderMap.size
                        )
                        categoryOrderMap[categoryKey] = categoryOrderMap.size
                        id
                    }
                    val normalizedLogo = normalizeImageUrl(item.logo)
                    val isAdult = categoryName.contains("adult", ignoreCase = true) ||
                        categoryName.contains("xxx", ignoreCase = true)

                    when {
                        item.isLive -> {
                            liveCount += 1
                            val channelId = "${serverId}_${streamIndex}_${item.name.hashCode()}"
                            val channel = ChannelEntity(
                                channelId = channelId,
                                serverId = serverId,
                                streamId = streamIndex,
                                name = item.name,
                                streamUrl = item.url,
                                streamIcon = normalizedLogo,
                                categoryId = categoryId,
                                epgChannelId = item.tvgId,
                                tvArchive = false,
                                tvArchiveDuration = 0,
                                isAdult = isAdult,
                                addedAt = importTimestamp,
                                customOrder = liveCount
                            )
                            pendingChannels += channel
                            pendingSearchItems += contentSearchEntity(
                                serverId = serverId,
                                contentType = "channel",
                                contentId = channel.channelId,
                                title = channel.name,
                                subtitle = channel.categoryId,
                                posterUrl = channel.streamIcon
                            )
                        }
                        item.isSeries -> {
                            val epInfo = m3uParser.parseSeriesEpisodeInfo(item.name)
                            val seriesKey = "$categoryId:${epInfo.seriesName.lowercase(Locale.ROOT)}"
                            val seriesId = seriesIdMap.getOrPut(seriesKey) {
                                seriesCount += 1
                                val id = "${serverId}_m3u_series_$seriesCount"
                                val series = SeriesEntity(
                                    seriesId = id,
                                    serverId = serverId,
                                    originalSeriesId = seriesCount,
                                    name = epInfo.seriesName,
                                    cover = normalizedLogo,
                                    categoryId = categoryId,
                                    lastModified = importTimestamp,
                                    isAdult = isAdult,
                                    serverOrder = seriesCount
                                )
                                pendingSeries += series
                                pendingSearchItems += contentSearchEntity(
                                    serverId = serverId,
                                    contentType = "series",
                                    contentId = id,
                                    title = series.name,
                                    subtitle = series.categoryId,
                                    posterUrl = series.cover
                                )
                                id
                            }
                            val extension = item.url.substringBefore('?').substringAfterLast('.', "mp4").take(4)
                            pendingEpisodes += EpisodeEntity(
                                episodeId = "${seriesId}_ep_$streamIndex",
                                seriesId = seriesId,
                                seasonNumber = epInfo.seasonNumber,
                                episodeNumber = epInfo.episodeNumber,
                                title = epInfo.episodeTitle,
                                streamId = streamIndex,
                                streamUrl = item.url,
                                containerExtension = extension,
                                cover = normalizedLogo
                            )
                        }
                        else -> {
                            movieCount += 1
                            val extension = item.url.substringBefore('?').substringAfterLast('.', "mp4").take(4)
                            val movieId = "${serverId}_${streamIndex}_${item.name.hashCode()}"
                            val movie = MovieEntity(
                                movieId = movieId,
                                serverId = serverId,
                                streamId = streamIndex,
                                name = item.name,
                                streamUrl = item.url,
                                containerExtension = extension,
                                streamIcon = normalizedLogo,
                                categoryId = categoryId,
                                addedTimestamp = importTimestamp,
                                isAdult = isAdult,
                                serverOrder = movieCount
                            )
                            pendingMovies += movie
                            pendingSearchItems += contentSearchEntity(
                                serverId = serverId,
                                contentType = "movie",
                                contentId = movie.movieId,
                                title = movie.name,
                                subtitle = movie.categoryId,
                                posterUrl = movie.streamIcon
                            )
                        }
                    }

                    if (
                        pendingCategories.size >= M3U_IMPORT_BATCH_SIZE ||
                        pendingChannels.size >= M3U_IMPORT_BATCH_SIZE ||
                        pendingMovies.size >= M3U_IMPORT_BATCH_SIZE ||
                        pendingSeries.size >= M3U_IMPORT_BATCH_SIZE ||
                        pendingEpisodes.size >= M3U_IMPORT_BATCH_SIZE ||
                        pendingSearchItems.size >= M3U_IMPORT_BATCH_SIZE
                    ) {
                        flushPendingImport()
                    }

                    streamIndex += 1
                }
            }

            if (importedItems == 0 || summary.itemCount == 0) {
                deleteServer(serverId)
                return Resource.Error(
                    "Playlist did not contain playable items. Check that the M3U URL is valid and contains stream URLs."
                )
            }

            flushPendingImport()
            onProgress(importedItems)
            // Guide link from the website handoff wins; otherwise the playlist's own url-tvg header.
            credentialManager.saveSourceLinks(serverId, playlistUrl, epgUrl?.takeIf { it.isNotBlank() } ?: summary.epgUrl)

            serverSyncStateDao.upsert(
                ServerSyncStateEntity(
                    serverId = serverId,
                    lastSyncAt = System.currentTimeMillis(),
                    lastStatus = "SUCCESS",
                    totalChannels = liveCount,
                    totalMovies = movieCount,
                    totalSeries = seriesCount,
                    totalCategories = categoryIdMap.size
                )
            )

            Resource.Success(serverId)
        } catch (e: Exception) {
            deleteServer(serverId)
            Resource.Error("Failed to import M3U: ${e.message}")
        }
    }

    private suspend fun importParsedM3u(
        parseResult: M3uParser.ParseResult,
        serverName: String
    ): Resource<Long> {
        if (parseResult.items.isEmpty()) {
            return Resource.Error(
                "Playlist did not contain playable items. Check that the M3U URL is valid and contains stream URLs."
            )
        }

        val serverId = saveServer(
            name = serverName,
            serverUrl = "",
            username = "",
            password = "",
            serverType = "m3u"
        )

        val liveCategoryNames = parseResult.items
            .filter { it.isLive }
            .map { it.group?.takeIf { name -> name.isNotBlank() } ?: "Uncategorized" }
            .toSet()
        val movieCategoryNames = parseResult.items
            .filter { !it.isLive && !it.isSeries }
            .map { it.group?.takeIf { name -> name.isNotBlank() } ?: "Uncategorized" }
            .toSet()
        val seriesCategoryNames = parseResult.items
            .filter { it.isSeries }
            .map { it.group?.takeIf { name -> name.isNotBlank() } ?: "Uncategorized" }
            .toSet()
        val liveCategories = m3uCategories(liveCategoryNames, serverId, "live")
        val movieCategories = m3uCategories(movieCategoryNames, serverId, "movie")
        val seriesCategories = m3uCategories(seriesCategoryNames, serverId, "series")
        val liveCategoryMap = liveCategories.associate { it.name to it.categoryId }
        val movieCategoryMap = movieCategories.associate { it.name to it.categoryId }
        val seriesCategoryMap = seriesCategories.associate { it.name to it.categoryId }
        val channels = m3uParser.toChannelEntities(parseResult.items, serverId, liveCategoryMap)
        val movies = m3uParser.toMovieEntities(parseResult.items, serverId, movieCategoryMap)
        val (seriesList, episodes) = m3uParser.toSeriesAndEpisodes(parseResult.items, serverId, seriesCategoryMap)
        val allCategories = liveCategories + movieCategories + seriesCategories
        val searchItems = buildList {
            addAll(
                channels.map {
                    contentSearchEntity(
                        serverId = serverId,
                        contentType = "channel",
                        contentId = it.channelId,
                        title = it.name,
                        subtitle = it.categoryId,
                        posterUrl = it.streamIcon
                    )
                }
            )
            addAll(
                movies.map {
                    contentSearchEntity(
                        serverId = serverId,
                        contentType = "movie",
                        contentId = it.movieId,
                        title = it.name,
                        subtitle = it.categoryId,
                        posterUrl = it.streamIcon
                    )
                }
            )
            addAll(
                seriesList.map {
                    contentSearchEntity(
                        serverId = serverId,
                        contentType = "series",
                        contentId = it.seriesId,
                        title = it.name,
                        subtitle = it.categoryId,
                        posterUrl = it.cover
                    )
                }
            )
        }

        database.withTransaction {
            categoryDao.insertCategories(allCategories)
            channelDao.insertChannels(channels)
            movieDao.insertMovies(movies)
            if (seriesList.isNotEmpty()) {
                seriesDao.insertSeries(seriesList)
                episodes.chunked(API_IMPORT_BATCH_SIZE).forEach { chunk ->
                    seriesDao.insertEpisodes(chunk)
                }
            }
            contentSearchDao.deleteByServer(serverId)
            searchItems.chunked(API_IMPORT_BATCH_SIZE).forEach { chunk ->
                contentSearchDao.upsertAll(chunk)
            }
        }

        serverSyncStateDao.upsert(
            ServerSyncStateEntity(
                serverId = serverId,
                lastSyncAt = System.currentTimeMillis(),
                lastStatus = "SUCCESS",
                lastError = buildString {
                    append("Imported ${channels.size} live, ${movies.size} movies, and ${seriesList.size} series")
                    if (parseResult.categories.isNotEmpty()) {
                        append(" across ${allCategories.size} categories")
                    }
                    if (parseResult.skippedEntries > 0 || parseResult.duplicateEntries > 0) {
                        append(". Skipped ${parseResult.skippedEntries} malformed and ${parseResult.duplicateEntries} duplicate entries")
                    }
                },
                totalChannels = channels.size,
                totalMovies = movies.size,
                totalSeries = seriesList.size,
                totalCategories = allCategories.size
            )
        )

        return Resource.Success(serverId)
    }
    
    // Content Count Operations (for smart sync)
    suspend fun getContentSnapshot(serverId: Long): ContentSnapshot = withContext(Dispatchers.IO) {
        ContentSnapshot(
            serverId = serverId,
            channelsCount = channelDao.getChannelCount(serverId),
            moviesCount = movieDao.getMovieCount(serverId),
            seriesCount = seriesDao.getSeriesCount(serverId),
            categoriesCount = categoryDao.getCategoryCount(serverId)
        )
    }
    
    suspend fun getChannelCount(serverId: Long): Int = withContext(Dispatchers.IO) {
        channelDao.getChannelCount(serverId)
    }

    suspend fun getChannelCountByCategory(serverId: Long, categoryId: String): Int = withContext(Dispatchers.IO) {
        channelDao.getChannelCountByCategory(serverId, categoryId)
    }

    suspend fun getMovieById(movieId: String): MovieEntity? = withContext(Dispatchers.IO) {
        movieDao.getMovieById(movieId)
    }

    suspend fun getSeriesById(seriesId: String): SeriesEntity? = withContext(Dispatchers.IO) {
        seriesDao.getSeriesById(seriesId)
    }

    suspend fun getEpisodeById(episodeId: String): EpisodeEntity? = withContext(Dispatchers.IO) {
        seriesDao.getEpisodeById(episodeId)
    }

    suspend fun getChannelById(channelId: String): ChannelEntity? = withContext(Dispatchers.IO) {
        channelDao.getChannelById(channelId)
    }
    
    suspend fun getMovieCount(serverId: Long): Int = withContext(Dispatchers.IO) {
        movieDao.getMovieCount(serverId)
    }

    suspend fun getMovieCategoryCounts(serverId: Long): Map<String, Int> = withContext(Dispatchers.IO) {
        movieDao.getMovieCategoryCounts(serverId).associate { it.categoryId to it.itemCount }
    }
    
    suspend fun getSeriesCount(serverId: Long): Int = withContext(Dispatchers.IO) {
        seriesDao.getSeriesCount(serverId)
    }

    suspend fun getSeriesCategoryCounts(serverId: Long): Map<String, Int> = withContext(Dispatchers.IO) {
        seriesDao.getSeriesCategoryCounts(serverId).associate { it.categoryId to it.itemCount }
    }
    
    suspend fun getCategoryCount(serverId: Long): Int = withContext(Dispatchers.IO) {
        categoryDao.getCategoryCount(serverId)
    }

    suspend fun getServerSyncState(serverId: Long): ServerSyncStateEntity? = withContext(Dispatchers.IO) {
        val state = serverSyncStateDao.getState(serverId) ?: return@withContext null
        val channels = channelDao.getChannelCount(serverId)
        val movies = movieDao.getMovieCount(serverId)
        val series = seriesDao.getSeriesCount(serverId)
        val categories = categoryDao.getCategoryCount(serverId)
        if (
            state.totalChannels == channels &&
                state.totalMovies == movies &&
                state.totalSeries == series &&
                state.totalCategories == categories
        ) {
            return@withContext state
        }

        val repaired = state.copy(
            totalChannels = channels,
            totalMovies = movies,
            totalSeries = series,
            totalCategories = categories
        )
        serverSyncStateDao.upsert(repaired)
        repaired
    }

    private suspend fun ensureSearchIndexPopulated(serverId: Long) {
        if (contentSearchDao.countByServer(serverId) > 0) return
        val expectedRows = channelDao.getChannelCount(serverId) +
            movieDao.getMovieCount(serverId) +
            seriesDao.getSeriesCount(serverId)
        if (expectedRows > 0) {
            rebuildSearchIndex(serverId)
        }
    }

    private suspend fun compactSearchIndexIfNeeded(serverId: Long, state: ServerSyncStateEntity) {
        val expectedRows = state.totalChannels + state.totalMovies + state.totalSeries
        if (expectedRows <= 0) return

        val actualRows = contentSearchDao.countByServer(serverId)
        val allowedOverage = maxOf(1_000, expectedRows / 5)
        if (actualRows == 0 || actualRows > expectedRows + allowedOverage) {
            logDebug("Rebuilding bloated search index: actual=$actualRows expected=$expectedRows")
            rebuildSearchIndex(serverId)
        }
    }

    private suspend fun rebuildTypeSearchIndex(serverId: Long, contentType: String) {
        database.withTransaction {
            contentSearchDao.deleteByType(serverId, contentType)
            when (contentType) {
                "channel" -> contentSearchDao.rebuildChannelsIndex(serverId)
                "movie" -> contentSearchDao.rebuildMoviesIndex(serverId)
                "series" -> contentSearchDao.rebuildSeriesIndex(serverId)
            }
        }
    }

    private suspend fun rebuildSearchIndex(serverId: Long) {
        database.withTransaction {
            contentSearchDao.deleteByServer(serverId)
            contentSearchDao.rebuildChannelsIndex(serverId)
            contentSearchDao.rebuildMoviesIndex(serverId)
            contentSearchDao.rebuildSeriesIndex(serverId)
        }
    }

    suspend fun recordCatalogSyncSuccess(serverId: Long, durationMs: Long) = withContext(Dispatchers.IO) {
        upsertSyncState(
            serverId = serverId,
            status = "SUCCESS",
            error = null,
            durationMs = durationMs
        )
    }

    private suspend fun upsertSyncState(
        serverId: Long,
        status: String,
        error: String?,
        durationMs: Long
    ): ServerSyncStateEntity {
        val current = serverSyncStateDao.getState(serverId)
        val state = ServerSyncStateEntity(
            serverId = serverId,
            lastSyncAt = System.currentTimeMillis(),
            lastStatus = status,
            lastError = error,
            totalChannels = channelDao.getChannelCount(serverId),
            totalMovies = movieDao.getMovieCount(serverId),
            totalSeries = seriesDao.getSeriesCount(serverId),
            totalCategories = categoryDao.getCategoryCount(serverId),
            totalEpgItems = current?.totalEpgItems ?: 0,
            lastDurationMs = durationMs
        )
        serverSyncStateDao.upsert(state)
        return state
    }

    private fun requireSyncSuccess(label: String, result: Resource<*>) {
        if (result is Resource.Error) {
            throw IllegalStateException(result.message ?: "$label sync failed")
        }
    }

    private fun buildFtsQuery(query: String): String =
        SEARCH_WORD.findAll(query.lowercase(Locale.ROOT))
            .map { it.value }
            .distinct()
            .take(12)
            .joinToString(" ") { "${it}*" }

    private fun scoreSearchHit(hit: UnifiedSearchHit, query: String): Int {
        val q = query.lowercase(Locale.ROOT)
        val title = hit.title.lowercase(Locale.ROOT)
        return when {
            title == q -> 5
            title.startsWith(q) -> 4
            title.contains(q) -> 3
            hit.contentType == UnifiedContentType.FAVORITE -> 2
            hit.contentType == UnifiedContentType.HISTORY -> 1
            else -> 0
        }
    }

    private fun String.toUnifiedTypeOrNull(): UnifiedContentType? {
        return when (lowercase(Locale.ROOT)) {
            "channel", "live" -> UnifiedContentType.CHANNEL
            "movie" -> UnifiedContentType.MOVIE
            "series" -> UnifiedContentType.SERIES
            "episode" -> UnifiedContentType.EPISODE
            else -> null
        }
    }

    // Helper functions
    private fun buildApiUrl(serverUrl: String): String {
        val cleanUrl = serverUrl.trimEnd('/')
        return if (cleanUrl.contains("/player_api.php")) {
            cleanUrl
        } else {
            "$cleanUrl/player_api.php"
        }
    }
    
    private fun encodeCredential(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    fun buildStreamUrl(
        server: ServerEntity,
        streamId: Int,
        type: String,
        extension: String? = null
    ): String {
        val baseUrl = server.serverUrl.trimEnd('/')
        val (rawUsername, rawPassword) = resolveCredentials(server)
        val username = encodeCredential(rawUsername)
        val password = encodeCredential(rawPassword)
        return when (type) {
            "live" -> buildLiveStreamUrl(baseUrl, username, password, streamId, server)
            "movie" -> "$baseUrl/movie/$username/$password/$streamId.${extension ?: "mp4"}"
            "series" -> "$baseUrl/series/$username/$password/$streamId.${extension ?: "mp4"}"
            else -> "$baseUrl/$type/$username/$password/$streamId"
        }
    }

    private fun buildLiveStreamUrl(
        baseUrl: String,
        username: String,
        password: String,
        streamId: Int,
        server: ServerEntity
    ): String {
        return when (preferredLiveOutputFormat(server)) {
            "mpegts", "ts" -> "$baseUrl/live/$username/$password/$streamId.ts"
            "rtmp" -> "$baseUrl/live/$username/$password/$streamId"
            else -> "$baseUrl/live/$username/$password/$streamId.m3u8"
        }
    }

    private fun preferredLiveOutputFormat(server: ServerEntity): String {
        val metadata = runCatching {
            server.serverInfo?.takeIf { it.isNotBlank() }?.let { JsonParser.parseString(it).asJsonObject }
        }.getOrNull()
        val preferred = ProviderSourceUrlParser.normalizeOutputFormat(
            metadata?.stringOrNull("preferred_output_format")
        )
        val allowed = metadata?.getAsJsonArray("allowed_output_formats")
            ?.mapNotNull { element ->
                ProviderSourceUrlParser.normalizeOutputFormat(element.takeIf { it.isJsonPrimitive }?.asString)
            }
            .orEmpty()
        if (preferred in setOf("m3u8", "mpegts", "rtmp") && (allowed.isEmpty() || preferred in allowed)) {
            return requireNotNull(preferred)
        }
        return when {
            "m3u8" in allowed -> "m3u8"
            "mpegts" in allowed || "ts" in allowed -> "mpegts"
            "rtmp" in allowed -> "rtmp"
            else -> "m3u8"
        }
    }

    private fun buildServerInfoJson(authResponse: AuthResponse?, preferredOutputFormat: String?): String? {
        if (authResponse == null && preferredOutputFormat.isNullOrBlank()) return null
        return JsonObject().apply {
            ProviderSourceUrlParser.normalizeOutputFormat(preferredOutputFormat)?.let {
                addProperty("preferred_output_format", it)
            }
            val allowed = authResponse?.userInfo?.allowedOutputFormats
                ?.mapNotNull { ProviderSourceUrlParser.normalizeOutputFormat(it) }
                ?.distinct()
                .orEmpty()
            if (allowed.isNotEmpty()) {
                add("allowed_output_formats", JsonArray().apply { allowed.forEach { add(it) } })
            }
            authResponse?.serverInfo?.let { info ->
                addProperty("server_protocol", info.serverProtocol ?: "")
                addProperty("server_timezone", info.timezone ?: "")
            }
            // Persist the panel account status so an expired/banned/disabled account can be
            // surfaced clearly even when the expiry date alone is ambiguous.
            authResponse?.userInfo?.status?.takeIf { it.isNotBlank() }?.let {
                addProperty(com.mo.moplayer.util.ProviderSubscription.SERVER_INFO_STATUS_KEY, it)
            }
        }.toString()
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val element = get(key) ?: return null
        if (!element.isJsonPrimitive) return null
        return element.asString.takeIf { it.isNotBlank() }
    }

    private fun m3uCategoryId(serverId: Long, categoryName: String, type: String): String =
        "${serverId}_${type}_${categoryName.hashCode()}"

    private fun m3uCategories(categoryNames: Set<String>, serverId: Long, type: String): List<CategoryEntity> {
        return categoryNames.mapIndexed { index, categoryName ->
            CategoryEntity(
                categoryId = m3uCategoryId(serverId, categoryName, type),
                serverId = serverId,
                originalId = categoryName.hashCode().toString(),
                name = categoryName,
                type = type,
                sortOrder = index
            )
        }
    }

    private fun buildEpisodeEntities(
        server: ServerEntity,
        series: SeriesEntity,
        episodeGroups: Map<String, List<EpisodeDto>>?,
        cachedEpisodes: List<EpisodeEntity>
    ): List<EpisodeEntity> {
        if (episodeGroups.isNullOrEmpty()) return emptyList()
        val cachedByStreamId = cachedEpisodes.associateBy { it.streamId }
        val baseUrl = server.serverUrl.trimEnd('/')
        val (username, password) = resolveCredentials(server)
        val seriesPrefix = "$baseUrl/series/${encodeCredential(username)}/${encodeCredential(password)}/"

        return episodeGroups.entries
            .sortedBy { it.key.toIntOrNull() ?: Int.MAX_VALUE }
            .flatMap { (seasonKey, episodes) ->
                val fallbackSeason = seasonKey.toIntOrNull() ?: 1
                episodes.mapIndexedNotNull { index, dto ->
                    val streamId = dto.id?.toIntOrNull() ?: return@mapIndexedNotNull null
                    val seasonNumber = dto.season?.takeIf { it > 0 } ?: fallbackSeason
                    val episodeNumber = dto.episodeNum?.takeIf { it > 0 } ?: (index + 1)
                    val extension = dto.containerExtension?.takeIf { it.isNotBlank() } ?: "mp4"
                    val existing = cachedByStreamId[streamId]
                    EpisodeEntity(
                        episodeId = "${series.seriesId}_$streamId",
                        seriesId = series.seriesId,
                        seasonNumber = seasonNumber,
                        episodeNumber = episodeNumber,
                        title = firstNonBlank(dto.title, "Episode $episodeNumber"),
                        streamId = streamId,
                        streamUrl = dto.directSource?.takeIf { it.isNotBlank() }
                            ?: "$seriesPrefix$streamId.$extension",
                        containerExtension = extension,
                        plot = cleanProviderText(dto.info?.plot),
                        duration = dto.info?.duration,
                        durationSeconds = dto.info?.durationSecs,
                        releaseDate = dto.info?.releaseDate,
                        cover = normalizeImageUrl(firstNonBlank(dto.info?.movieImage, series.cover)),
                        lastWatchedPosition = existing?.lastWatchedPosition ?: 0L,
                        lastWatchedAt = existing?.lastWatchedAt
                    )
                }
            }
            .sortedWith(compareBy<EpisodeEntity> { it.seasonNumber }.thenBy { it.episodeNumber })
    }

    private fun hasUsefulSeriesDetails(series: SeriesEntity): Boolean =
        !series.plot.isNullOrBlank() ||
            !series.backdrop.isNullOrBlank() ||
            !series.genre.isNullOrBlank() ||
            series.rating != null

    /**
     * Providers send `rating` (usually 0-10, sometimes a percentage) and `rating_5based`. Every
     * screen shows a 10-point rating, so both are normalised to it; 0 means "no rating".
     */
    private fun tenPointRating(raw: String?, fiveBased: Double?): Double? {
        val parsed = parseRating(raw)
        val tenPoint = when {
            parsed == null || parsed <= 0.0 -> null
            parsed <= 10.0 -> parsed
            parsed <= 100.0 -> parsed / 10.0
            else -> null
        }
        return tenPoint ?: fiveBased?.takeIf { it > 0.0 && it <= 5.0 }?.times(2.0)
    }

    /** Providers often double-escape line breaks and quotes (e.g. `\\r\\n`, `\\\"`). */
    internal fun cleanProviderText(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val cleaned = if (!value.contains('\\') && !value.contains("\n\n\n")) {
            value
        } else {
            value
                .replace(RE_ESCAPED_CRLF, "\n")
                .replace(RE_ESCAPED_NL, "\n")
                .replace(RE_ESCAPED_DQUOTE, "\"")
                .replace(RE_ESCAPED_SQUOTE, "'")
                .replace(RE_ESCAPED_SLASH, "/")
                .replace(RE_MULTI_NEWLINE, "\n\n")
        }
        return cleaned.trim().takeIf { it.isNotBlank() }
    }

    private fun parseRating(value: String?): Double? =
        value
            ?.trim()
            ?.replace(',', '.')
            ?.takeIf { it.isNotBlank() }
            ?.toDoubleOrNull()

    private fun firstNonBlank(vararg values: String?): String? =
        values.firstOrNull { !it.isNullOrBlank() }?.trim()
    
    internal fun parseTimestamp(timestamp: String?): Long {
        if (timestamp.isNullOrBlank()) return 0L
        val trimmed = timestamp.trim()
        return try {
            // Try Unix timestamp first
            trimmed.toLongOrNull()?.times(1000) ?: run {
                val formats = TIMESTAMP_FORMATS.get().orEmpty()
                var result: Long? = null
                for (sdf in formats) {
                    try {
                        result = sdf.parse(trimmed)?.time
                        if (result != null) break
                    } catch (_: Exception) { }
                }
                result ?: 0L
            }
        } catch (e: Exception) {
            0L
        }
    }
    /**
     * One-time migration: move plaintext credentials from Room to EncryptedSharedPreferences.
     * Called from MoPlayerApp.onCreate() guarded by a migration flag.
     * After migration, Room username/password fields are cleared.
     */
    suspend fun migrateCredentialsIfNeeded() = withContext(Dispatchers.IO) {
        val servers = serverDao.getAllServersSync()
        val toMigrate = servers.filter { it.username.isNotEmpty() || it.password.isNotEmpty() }
        if (toMigrate.isEmpty()) return@withContext

        credentialManager.migrateFromPlaintext(
            toMigrate.map { Triple(it.id, it.username, it.password) }
        )
        // Clear plaintext from Room
        toMigrate.forEach { server ->
            serverDao.updateServer(server.copy(username = "", password = ""))
        }
        logInfo("Migrated credentials for ${toMigrate.size} server(s)")
    }

    /**
     * Authenticate with Xtream API using credentials resolved from CredentialManager.
     * Falls back to provided username/password for new server setup (before first save).
     */
    fun getServerCredentials(serverId: Long): Pair<String, String> {
        return credentialManager.getCredentials(serverId) ?: ("" to "")
    }

    private fun resolveCredentials(server: ServerEntity): Pair<String, String> {
        val stored = credentialManager.getCredentials(server.id)
        val username = stored?.first?.takeIf { it.isNotBlank() } ?: server.username
        val password = stored?.second?.takeIf { it.isNotBlank() } ?: server.password
        return username to password
    }

    private fun logInfo(message: String) {
        runCatching { android.util.Log.i("IptvRepository", message) }
    }

    private fun logDebug(message: String) {
        runCatching { android.util.Log.d("IptvRepository", message) }
    }

    private fun logWarn(message: String) {
        runCatching { android.util.Log.w("IptvRepository", message) }
    }
}
