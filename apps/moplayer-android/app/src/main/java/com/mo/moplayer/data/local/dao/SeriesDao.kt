package com.mo.moplayer.data.local.dao

import androidx.room.*
import com.mo.moplayer.data.local.entity.EpisodeEntity
import com.mo.moplayer.data.local.entity.SeriesEntity
import kotlinx.coroutines.flow.Flow

data class SeriesCategoryCount(
    val categoryId: String,
    val itemCount: Int
)

@Dao
interface SeriesDao {
    
    @Query("SELECT * FROM series WHERE serverId = :serverId ORDER BY CASE WHEN serverOrder > 0 THEN 0 ELSE 1 END, serverOrder ASC, lastModified DESC, name COLLATE NOCASE ASC")
    fun getAllSeries(serverId: Long): Flow<List<SeriesEntity>>
    
    @Query("SELECT * FROM series WHERE serverId = :serverId AND categoryId = :categoryId ORDER BY CASE WHEN serverOrder > 0 THEN 0 ELSE 1 END, serverOrder ASC, lastModified DESC, name COLLATE NOCASE ASC")
    fun getSeriesByCategory(serverId: Long, categoryId: String): Flow<List<SeriesEntity>>
    
    // Paging queries
    @Query("""
        SELECT * FROM (
            SELECT * FROM series INDEXED BY index_series_serverId_serverOrder
            WHERE serverId = :serverId AND serverOrder > 0
            ORDER BY serverOrder ASC, lastModified DESC, name COLLATE NOCASE ASC, rowid
        )
        UNION ALL
        SELECT * FROM (
            SELECT * FROM series INDEXED BY index_series_serverId_serverOrder
            WHERE serverId = :serverId AND serverOrder <= 0
            ORDER BY serverOrder ASC, lastModified DESC, name COLLATE NOCASE ASC, rowid
        )
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAllSeriesPaged(serverId: Long, limit: Int, offset: Int): List<SeriesEntity>

    @Query("""
        SELECT * FROM (
            SELECT * FROM series INDEXED BY index_series_serverId_categoryId_serverOrder
            WHERE serverId = :serverId AND categoryId = :categoryId AND serverOrder > 0
            ORDER BY serverOrder ASC, lastModified DESC, name COLLATE NOCASE ASC, rowid
        )
        UNION ALL
        SELECT * FROM (
            SELECT * FROM series INDEXED BY index_series_serverId_categoryId_serverOrder
            WHERE serverId = :serverId AND categoryId = :categoryId AND serverOrder <= 0
            ORDER BY serverOrder ASC, lastModified DESC, name COLLATE NOCASE ASC, rowid
        )
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getSeriesByCategoryPaged(serverId: Long, categoryId: String, limit: Int, offset: Int): List<SeriesEntity>
    
    @Query("SELECT * FROM series WHERE seriesId = :seriesId")
    suspend fun getSeriesById(seriesId: String): SeriesEntity?
    
    @Query("SELECT * FROM series WHERE serverId = :serverId AND name LIKE '%' || :query || '%' ORDER BY name")
    fun searchSeries(serverId: Long, query: String): Flow<List<SeriesEntity>>

    @Query("SELECT * FROM series WHERE serverId = :serverId AND name LIKE '%' || :query || '%' ORDER BY name LIMIT :limit")
    suspend fun searchSeriesLimited(serverId: Long, query: String, limit: Int): List<SeriesEntity>

    @Query("SELECT * FROM series WHERE seriesId IN (:seriesIds)")
    suspend fun getSeriesByIds(seriesIds: List<String>): List<SeriesEntity>
    
    @Query("SELECT * FROM series WHERE serverId = :serverId ORDER BY lastModified DESC LIMIT :limit")
    fun getRecentlyAddedSeries(serverId: Long, limit: Int = 30): Flow<List<SeriesEntity>>
    
    @Query("SELECT * FROM series WHERE serverId = :serverId AND rating IS NOT NULL ORDER BY rating DESC LIMIT :limit")
    fun getTopRatedSeries(serverId: Long, limit: Int = 30): Flow<List<SeriesEntity>>

    @Query("SELECT * FROM series WHERE serverId = :serverId ORDER BY seriesId LIMIT :limit OFFSET :offset")
    suspend fun getSeriesPage(serverId: Long, limit: Int, offset: Int): List<SeriesEntity>
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSeries(series: List<SeriesEntity>)
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSingleSeries(series: SeriesEntity)
    
    @Update
    suspend fun updateSeries(series: SeriesEntity)
    
    @Query("DELETE FROM series WHERE serverId = :serverId")
    suspend fun deleteAllSeries(serverId: Long)
    
    @Query("SELECT COUNT(*) FROM series WHERE serverId = :serverId")
    suspend fun getSeriesCount(serverId: Long): Int

    @Query(
        """
        SELECT categoryId, COUNT(*) AS itemCount
        FROM series
        WHERE serverId = :serverId
          AND categoryId IS NOT NULL
          AND categoryId != ''
        GROUP BY categoryId
        """
    )
    suspend fun getSeriesCategoryCounts(serverId: Long): List<SeriesCategoryCount>
    
    // Episode queries
    @Query("SELECT * FROM episodes WHERE seriesId = :seriesId ORDER BY seasonNumber, episodeNumber")
    fun getEpisodes(seriesId: String): Flow<List<EpisodeEntity>>
    
    @Query("SELECT * FROM episodes WHERE seriesId = :seriesId AND seasonNumber = :seasonNumber ORDER BY episodeNumber")
    fun getEpisodesBySeason(seriesId: String, seasonNumber: Int): Flow<List<EpisodeEntity>>
    
    @Query("SELECT * FROM episodes WHERE episodeId = :episodeId")
    suspend fun getEpisodeById(episodeId: String): EpisodeEntity?

    @Query(
        """
        SELECT * FROM episodes
        WHERE seriesId = :seriesId
        ORDER BY seasonNumber ASC, episodeNumber ASC
        LIMIT 1
        """
    )
    suspend fun getFirstEpisode(seriesId: String): EpisodeEntity?
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEpisodes(episodes: List<EpisodeEntity>)
    
    @Query("UPDATE episodes SET lastWatchedPosition = :position, lastWatchedAt = :timestamp WHERE episodeId = :episodeId")
    suspend fun updateEpisodeProgress(episodeId: String, position: Long, timestamp: Long = System.currentTimeMillis())
    
    @Query("DELETE FROM episodes WHERE seriesId = :seriesId")
    suspend fun deleteEpisodes(seriesId: String)

    // --- Stale-content pruning support ---
    @Query("SELECT seriesId FROM series WHERE serverId = :serverId")
    suspend fun getSeriesIds(serverId: Long): List<String>

    @Query("DELETE FROM series WHERE seriesId IN (:seriesIds)")
    suspend fun deleteSeriesByIds(seriesIds: List<String>)

    @Query("DELETE FROM episodes WHERE seriesId IN (:seriesIds)")
    suspend fun deleteEpisodesBySeriesIds(seriesIds: List<String>)
}
