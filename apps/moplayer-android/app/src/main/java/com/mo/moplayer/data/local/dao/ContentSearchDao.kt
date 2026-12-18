package com.mo.moplayer.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mo.moplayer.data.local.entity.ContentSearchEntity

@Dao
interface ContentSearchDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ContentSearchEntity>)

    @Query("DELETE FROM content_search_index WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: Long)

    @Query("DELETE FROM content_search_index WHERE serverId = :serverId AND contentType = :contentType")
    suspend fun deleteByType(serverId: Long, contentType: String)

    @Query("DELETE FROM content_search_index WHERE serverId = :serverId AND contentId IN (:contentIds)")
    suspend fun deleteByContentIds(serverId: Long, contentIds: List<String>)

    @Query(
        """
        INSERT INTO content_search_index (uniqueId, serverId, contentId, contentType, title, subtitle, posterUrl)
        SELECT :serverId || ':channel:' || channelId, serverId, channelId, 'channel', name, categoryId, streamIcon
        FROM channels
        WHERE serverId = :serverId
        """
    )
    suspend fun rebuildChannelsIndex(serverId: Long)

    @Query(
        """
        INSERT INTO content_search_index (uniqueId, serverId, contentId, contentType, title, subtitle, posterUrl)
        SELECT :serverId || ':movie:' || movieId, serverId, movieId, 'movie', name, categoryId, streamIcon
        FROM movies
        WHERE serverId = :serverId
        """
    )
    suspend fun rebuildMoviesIndex(serverId: Long)

    @Query(
        """
        INSERT INTO content_search_index (uniqueId, serverId, contentId, contentType, title, subtitle, posterUrl)
        SELECT :serverId || ':series:' || seriesId, serverId, seriesId, 'series', name, categoryId, cover
        FROM series
        WHERE serverId = :serverId
        """
    )
    suspend fun rebuildSeriesIndex(serverId: Long)

    @Query(
        """
        SELECT rowid, * FROM content_search_index
        WHERE serverId = :serverId
          AND contentType IN (:contentTypes)
          AND content_search_index MATCH :ftsQuery
        ORDER BY CASE
            WHEN title = :titleQuery COLLATE NOCASE THEN 0
            WHEN instr(lower(title), lower(:titleQuery)) = 1 THEN 1
            WHEN instr(lower(title), lower(:titleQuery)) > 1 THEN 2
            ELSE 3
        END, title COLLATE NOCASE, contentId
        LIMIT :limit
        """
    )
    suspend fun searchFtsByServer(
        serverId: Long,
        ftsQuery: String,
        limit: Int,
        contentTypes: List<String> = listOf("channel", "movie", "series", "episode"),
        titleQuery: String = ""
    ): List<ContentSearchEntity>

    @Query(
        """
        SELECT rowid, * FROM content_search_index
        WHERE serverId = :serverId
          AND contentType IN (:contentTypes)
          AND instr(lower(title), lower(:query)) > 0
        ORDER BY CASE
            WHEN title = :query COLLATE NOCASE THEN 0
            WHEN instr(lower(title), lower(:query)) = 1 THEN 1
            ELSE 2
        END, title COLLATE NOCASE, contentId
        LIMIT :limit
        """
    )
    suspend fun searchLikeByServer(
        serverId: Long,
        query: String,
        limit: Int,
        contentTypes: List<String> = listOf("channel", "movie", "series", "episode")
    ): List<ContentSearchEntity>
    @Query(
        """SELECT rowid, * FROM content_search_index
           WHERE serverId = :serverId AND contentType IN (:contentTypes)
             AND content_search_index MATCH :prefixes LIMIT 240"""
    )
    suspend fun recoveryCandidates(serverId: Long, contentTypes: List<String>, prefixes: String): List<ContentSearchEntity>

    @Query("SELECT COUNT(*) FROM content_search_index WHERE serverId = :serverId")
    suspend fun countByServer(serverId: Long): Int
}
