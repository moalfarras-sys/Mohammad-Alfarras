package com.mo.moplayer.data.local.dao

import androidx.room.*
import com.mo.moplayer.data.local.entity.ChannelEntity
import kotlinx.coroutines.flow.Flow

private const val LIVE_CHANNEL_FILTER = """
    FROM channels AS c
    WHERE c.serverId = :serverId
      AND (:categoryId IS NULL OR c.categoryId = :categoryId)
      AND (:query = '' OR instr(lower(c.name), lower(:query)) > 0)
      AND (:favoritesOnly = 0 OR EXISTS (
          SELECT 1 FROM favorites AS f
          WHERE f.contentId = c.channelId AND f.serverId = c.serverId
            AND f.contentType = 'channel' COLLATE NOCASE
      ))
"""

data class ChannelCategoryCount(
    val categoryId: String,
    val itemCount: Int
)

@Dao
interface ChannelDao {
    
    @Query("SELECT * FROM channels WHERE serverId = :serverId ORDER BY customOrder, name")
    fun getAllChannels(serverId: Long): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE serverId = :serverId ORDER BY customOrder, name LIMIT :limit")
    fun getAllChannelsLimited(serverId: Long, limit: Int): Flow<List<ChannelEntity>>
    
    @Query("SELECT * FROM channels WHERE serverId = :serverId AND categoryId = :categoryId ORDER BY customOrder, name")
    fun getChannelsByCategory(serverId: Long, categoryId: String): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE serverId = :serverId AND categoryId = :categoryId ORDER BY customOrder, name LIMIT :limit")
    fun getChannelsByCategoryLimited(serverId: Long, categoryId: String, limit: Int): Flow<List<ChannelEntity>>

    @Query("""
        WITH anchor AS (
            SELECT serverId, NULLIF(categoryId, '') AS categoryId, customOrder, name, channelId
            FROM channels WHERE serverId = :serverId AND channelId = :channelId
        ),
        previous AS (
            SELECT c.* FROM anchor AS a JOIN channels AS c ON c.serverId = a.serverId
            WHERE (a.categoryId IS NULL OR c.categoryId = a.categoryId)
              AND c.customOrder <= a.customOrder
              AND (c.customOrder < a.customOrder OR c.name < a.name
                   OR (c.name = a.name AND c.channelId < a.channelId))
            ORDER BY c.customOrder DESC, c.name DESC, c.channelId DESC
            LIMIT :before
        ),
        current_and_next AS (
            SELECT c.* FROM anchor AS a JOIN channels AS c ON c.serverId = a.serverId
            WHERE (a.categoryId IS NULL OR c.categoryId = a.categoryId)
              AND c.customOrder >= a.customOrder
              AND (c.customOrder > a.customOrder OR c.name > a.name
                   OR (c.name = a.name AND c.channelId >= a.channelId))
            ORDER BY c.customOrder, c.name, c.channelId
            LIMIT :includingCurrent
        )
        SELECT * FROM previous
        UNION ALL
        SELECT * FROM current_and_next
        ORDER BY customOrder, name, channelId
    """)
    suspend fun getLiveChannelWindow(
        serverId: Long, channelId: String, before: Int, includingCurrent: Int
    ): List<ChannelEntity>

    @Query("SELECT c.* " + LIVE_CHANNEL_FILTER + " ORDER BY c.customOrder, c.name, c.channelId LIMIT :limit")
    fun observeFilteredLiveChannels(
        serverId: Long, categoryId: String?, query: String, favoritesOnly: Boolean, limit: Int
    ): Flow<List<ChannelEntity>>

    @Query("SELECT COUNT(*) " + LIVE_CHANNEL_FILTER)
    suspend fun countFilteredLiveChannels(
        serverId: Long, categoryId: String?, query: String, favoritesOnly: Boolean
    ): Int
    
    @Query("SELECT * FROM channels WHERE channelId = :channelId")
    suspend fun getChannelById(channelId: String): ChannelEntity?
    
    @Query("SELECT * FROM channels WHERE serverId = :serverId AND name LIKE '%' || :query || '%' ORDER BY name")
    fun searchChannels(serverId: Long, query: String): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE serverId = :serverId AND name LIKE '%' || :query || '%' ORDER BY name LIMIT :limit")
    suspend fun searchChannelsLimited(serverId: Long, query: String, limit: Int): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE channelId IN (:channelIds)")
    suspend fun getChannelsByIds(channelIds: List<String>): List<ChannelEntity>
    
    @Query("SELECT * FROM channels WHERE serverId = :serverId ORDER BY addedAt DESC LIMIT :limit")
    fun getRecentlyAddedChannels(serverId: Long, limit: Int = 30): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE serverId = :serverId ORDER BY channelId LIMIT :limit OFFSET :offset")
    suspend fun getChannelsPage(serverId: Long, limit: Int, offset: Int): List<ChannelEntity>
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChannels(channels: List<ChannelEntity>)
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChannel(channel: ChannelEntity)
    
    @Update
    suspend fun updateChannel(channel: ChannelEntity)
    
    @Query("DELETE FROM channels WHERE serverId = :serverId")
    suspend fun deleteAllChannels(serverId: Long)
    
    @Query("SELECT COUNT(*) FROM channels WHERE serverId = :serverId")
    suspend fun getChannelCount(serverId: Long): Int

    @Query("SELECT COUNT(*) FROM channels WHERE serverId = :serverId AND categoryId = :categoryId")
    suspend fun getChannelCountByCategory(serverId: Long, categoryId: String): Int

    @Query(
        """
        SELECT categoryId, COUNT(*) AS itemCount
        FROM channels
        WHERE serverId = :serverId
          AND categoryId IS NOT NULL
          AND categoryId != ''
        GROUP BY categoryId
        """
    )
    suspend fun getChannelCountsByCategory(serverId: Long): List<ChannelCategoryCount>

    @Query("SELECT streamId FROM channels WHERE serverId = :serverId AND streamId > 0 ORDER BY customOrder, name LIMIT :limit")
    suspend fun getTopStreamIds(serverId: Long, limit: Int): List<Int>

    // --- Stale-content pruning support ---
    @Query("SELECT epgChannelId, streamId, name FROM channels WHERE serverId = :serverId")
    suspend fun getEpgKeys(serverId: Long): List<ChannelEpgKey>

    @Query("SELECT channelId FROM channels WHERE serverId = :serverId")
    suspend fun getChannelIds(serverId: Long): List<String>

    @Query("DELETE FROM channels WHERE channelId IN (:channelIds)")
    suspend fun deleteChannelsByIds(channelIds: List<String>)
}

/** Minimal channel columns used to map an XMLTV guide onto a playlist. */
data class ChannelEpgKey(
    val epgChannelId: String?,
    val streamId: Int,
    val name: String
)
