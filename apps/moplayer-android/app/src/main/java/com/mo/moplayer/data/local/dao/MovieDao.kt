package com.mo.moplayer.data.local.dao

import androidx.room.*
import com.mo.moplayer.data.local.entity.MovieEntity
import kotlinx.coroutines.flow.Flow

data class MovieCategoryCount(
    val categoryId: String,
    val itemCount: Int
)

@Dao
interface MovieDao {
    
    @Query("SELECT * FROM movies WHERE serverId = :serverId ORDER BY CASE WHEN serverOrder > 0 THEN 0 ELSE 1 END, serverOrder ASC, addedTimestamp DESC, name COLLATE NOCASE ASC")
    fun getAllMovies(serverId: Long): Flow<List<MovieEntity>>
    
    @Query("SELECT * FROM movies WHERE serverId = :serverId AND categoryId = :categoryId ORDER BY CASE WHEN serverOrder > 0 THEN 0 ELSE 1 END, serverOrder ASC, addedTimestamp DESC, name COLLATE NOCASE ASC")
    fun getMoviesByCategory(serverId: Long, categoryId: String): Flow<List<MovieEntity>>
    
    // Paging queries
    @Query("""
        SELECT * FROM (
            SELECT * FROM movies INDEXED BY index_movies_serverId_serverOrder
            WHERE serverId = :serverId AND serverOrder > 0
            ORDER BY serverOrder ASC, addedTimestamp DESC, name COLLATE NOCASE ASC, rowid
        )
        UNION ALL
        SELECT * FROM (
            SELECT * FROM movies INDEXED BY index_movies_serverId_serverOrder
            WHERE serverId = :serverId AND serverOrder <= 0
            ORDER BY serverOrder ASC, addedTimestamp DESC, name COLLATE NOCASE ASC, rowid
        )
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAllMoviesPaged(serverId: Long, limit: Int, offset: Int): List<MovieEntity>
    
    @Query("""
        SELECT * FROM (
            SELECT * FROM movies INDEXED BY index_movies_serverId_categoryId_serverOrder
            WHERE serverId = :serverId AND categoryId = :categoryId AND serverOrder > 0
            ORDER BY serverOrder ASC, addedTimestamp DESC, name COLLATE NOCASE ASC, rowid
        )
        UNION ALL
        SELECT * FROM (
            SELECT * FROM movies INDEXED BY index_movies_serverId_categoryId_serverOrder
            WHERE serverId = :serverId AND categoryId = :categoryId AND serverOrder <= 0
            ORDER BY serverOrder ASC, addedTimestamp DESC, name COLLATE NOCASE ASC, rowid
        )
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getMoviesByCategoryPaged(serverId: Long, categoryId: String, limit: Int, offset: Int): List<MovieEntity>
    
    @Query("SELECT * FROM movies WHERE movieId = :movieId")
    suspend fun getMovieById(movieId: String): MovieEntity?
    
    @Query("SELECT * FROM movies WHERE serverId = :serverId AND name LIKE '%' || :query || '%' ORDER BY name")
    fun searchMovies(serverId: Long, query: String): Flow<List<MovieEntity>>

    @Query("SELECT * FROM movies WHERE serverId = :serverId AND name LIKE '%' || :query || '%' ORDER BY name LIMIT :limit")
    suspend fun searchMoviesLimited(serverId: Long, query: String, limit: Int): List<MovieEntity>

    @Query("SELECT * FROM movies WHERE movieId IN (:movieIds)")
    suspend fun getMoviesByIds(movieIds: List<String>): List<MovieEntity>
    
    @Query("SELECT * FROM movies WHERE serverId = :serverId ORDER BY addedTimestamp DESC LIMIT :limit")
    fun getRecentlyAddedMovies(serverId: Long, limit: Int = 30): Flow<List<MovieEntity>>
    
    @Query("SELECT * FROM movies WHERE serverId = :serverId AND lastWatchedAt IS NOT NULL ORDER BY lastWatchedAt DESC LIMIT :limit")
    fun getContinueWatchingMovies(serverId: Long, limit: Int = 20): Flow<List<MovieEntity>>

    @Query("SELECT * FROM movies WHERE serverId = :serverId ORDER BY movieId LIMIT :limit OFFSET :offset")
    suspend fun getMoviesPage(serverId: Long, limit: Int, offset: Int): List<MovieEntity>
    
    @Query("SELECT * FROM movies WHERE serverId = :serverId AND rating IS NOT NULL ORDER BY rating DESC LIMIT :limit")
    fun getTopRatedMovies(serverId: Long, limit: Int = 30): Flow<List<MovieEntity>>
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMovies(movies: List<MovieEntity>)
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMovie(movie: MovieEntity)
    
    @Update
    suspend fun updateMovie(movie: MovieEntity)
    
    @Query("UPDATE movies SET lastWatchedPosition = :position, lastWatchedAt = :timestamp WHERE movieId = :movieId")
    suspend fun updateWatchProgress(movieId: String, position: Long, timestamp: Long = System.currentTimeMillis())
    
    @Query("DELETE FROM movies WHERE serverId = :serverId")
    suspend fun deleteAllMovies(serverId: Long)
    
    @Query("SELECT COUNT(*) FROM movies WHERE serverId = :serverId")
    suspend fun getMovieCount(serverId: Long): Int

    @Query(
        """
        SELECT categoryId, COUNT(*) AS itemCount
        FROM movies
        WHERE serverId = :serverId
          AND categoryId IS NOT NULL
          AND categoryId != ''
        GROUP BY categoryId
        """
    )
    suspend fun getMovieCategoryCounts(serverId: Long): List<MovieCategoryCount>

    @Query("SELECT * FROM movies WHERE serverId = :serverId ORDER BY RANDOM() LIMIT 1")
    suspend fun getRandomMovie(serverId: Long): MovieEntity?

    // --- Stale-content pruning support ---
    @Query("SELECT movieId FROM movies WHERE serverId = :serverId")
    suspend fun getMovieIds(serverId: Long): List<String>

    @Query("DELETE FROM movies WHERE movieId IN (:movieIds)")
    suspend fun deleteMoviesByIds(movieIds: List<String>)
}
