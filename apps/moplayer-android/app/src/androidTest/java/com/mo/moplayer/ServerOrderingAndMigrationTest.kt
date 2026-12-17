package com.mo.moplayer

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mo.moplayer.data.local.MoPlayerDatabase
import com.mo.moplayer.data.local.entity.MovieEntity
import com.mo.moplayer.data.local.entity.SeriesEntity
import com.mo.moplayer.data.local.entity.ServerEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ServerOrderingAndMigrationTest {

    @Test
    fun movieAndSeriesCatalogQueriesPreserveServerOrderWhileRecentlyAddedUsesTimestamp() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, MoPlayerDatabase::class.java).build()
        try {
            val serverId = db.serverDao().insertServer(
                ServerEntity(
                    name = "Order QA",
                    serverUrl = "http://example.com",
                    username = "",
                    password = "",
                    serverType = "xtream",
                    isActive = true
                )
            )
            db.movieDao().insertMovies(
                listOf(
                    MovieEntity("${serverId}_1", serverId, 1, "Zulu First", "http://example.com/1.mp4", addedTimestamp = 100L, serverOrder = 1),
                    MovieEntity("${serverId}_2", serverId, 2, "Alpha Second", "http://example.com/2.mp4", addedTimestamp = 300L, serverOrder = 2),
                    MovieEntity("${serverId}_3", serverId, 3, "Unordered Newest", "http://example.com/3.mp4", addedTimestamp = 500L, serverOrder = 0)
                )
            )
            db.seriesDao().insertSeries(
                listOf(
                    SeriesEntity("${serverId}_10", serverId, 10, "Series First", lastModified = 100L, serverOrder = 1),
                    SeriesEntity("${serverId}_20", serverId, 20, "Series Second", lastModified = 300L, serverOrder = 2),
                    SeriesEntity("${serverId}_30", serverId, 30, "Series Unordered", lastModified = 500L, serverOrder = 0)
                )
            )

            val catalogMovies = db.movieDao().getAllMovies(serverId).first().map { it.name }
            assertEquals(listOf("Zulu First", "Alpha Second", "Unordered Newest"), catalogMovies)

            assertEquals(catalogMovies, db.movieDao().getAllMoviesPaged(serverId, 20, 0).map { it.name })
            assertEquals(catalogMovies.drop(1), db.movieDao().getAllMoviesPaged(serverId, 2, 1).map { it.name })
            val recentMovies = db.movieDao().getRecentlyAddedMovies(serverId, 3).first().map { it.name }
            assertEquals(listOf("Unordered Newest", "Alpha Second", "Zulu First"), recentMovies)

            val catalogSeries = db.seriesDao().getAllSeries(serverId).first().map { it.name }
            assertEquals(listOf("Series First", "Series Second", "Series Unordered"), catalogSeries)

            assertEquals(catalogSeries, db.seriesDao().getAllSeriesPaged(serverId, 20, 0).map { it.name })
            assertEquals(catalogSeries.drop(2), db.seriesDao().getAllSeriesPaged(serverId, 2, 2).map { it.name })
            val recentSeries = db.seriesDao().getRecentlyAddedSeries(serverId, 3).first().map { it.name }
            assertEquals(listOf("Series Unordered", "Series Second", "Series First"), recentSeries)
        } finally {
            db.close()
        }
    }

    @Test
    fun migration6To7ValidatesAgainstRoomSchema() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_6_7_test.db"
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS `servers` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `serverUrl` TEXT NOT NULL, `username` TEXT NOT NULL, `password` TEXT NOT NULL, `serverType` TEXT NOT NULL, `isActive` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `serverInfo` TEXT, `expirationDate` TEXT, `maxConnections` INTEGER, `activeConnections` INTEGER)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `categories` (`categoryId` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `originalId` TEXT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, `parentId` TEXT, `sortOrder` INTEGER NOT NULL, PRIMARY KEY(`categoryId`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `channels` (`channelId` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `streamId` INTEGER NOT NULL, `name` TEXT NOT NULL, `streamUrl` TEXT NOT NULL, `streamIcon` TEXT, `categoryId` TEXT, `epgChannelId` TEXT, `tvArchive` INTEGER NOT NULL, `tvArchiveDuration` INTEGER NOT NULL, `isAdult` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, `customOrder` INTEGER NOT NULL, PRIMARY KEY(`channelId`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `movies` (`movieId` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `streamId` INTEGER NOT NULL, `name` TEXT NOT NULL, `streamUrl` TEXT NOT NULL, `containerExtension` TEXT, `streamIcon` TEXT, `categoryId` TEXT, `rating` REAL, `ratingCount` INTEGER, `year` TEXT, `plot` TEXT, `cast` TEXT, `director` TEXT, `genre` TEXT, `releaseDate` TEXT, `duration` TEXT, `durationSeconds` INTEGER, `backdrop` TEXT, `youtubeTrailer` TEXT, `tmdbId` INTEGER, `addedTimestamp` INTEGER NOT NULL, `isAdult` INTEGER NOT NULL, `lastWatchedPosition` INTEGER NOT NULL, `lastWatchedAt` INTEGER, PRIMARY KEY(`movieId`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `series` (`seriesId` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `originalSeriesId` INTEGER NOT NULL, `name` TEXT NOT NULL, `cover` TEXT, `categoryId` TEXT, `rating` REAL, `ratingCount` INTEGER, `plot` TEXT, `cast` TEXT, `director` TEXT, `genre` TEXT, `releaseDate` TEXT, `lastModified` INTEGER NOT NULL, `backdrop` TEXT, `youtubeTrailer` TEXT, `tmdbId` INTEGER, `episodesJson` TEXT, `isAdult` INTEGER NOT NULL, PRIMARY KEY(`seriesId`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val v6 = helper.writableDatabase
            MoPlayerDatabase.MIGRATION_6_7.migrate(v6)
            v6.query("SELECT serverOrder FROM movies LIMIT 0").close()
            v6.query("SELECT serverOrder FROM series LIMIT 0").close()
        } finally {
            helper.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migration7To8ValidatesAgainstRoomSchema() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_7_8_test.db"
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(7) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS `servers` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `serverUrl` TEXT NOT NULL, `username` TEXT NOT NULL, `password` TEXT NOT NULL, `serverType` TEXT NOT NULL, `isActive` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `serverInfo` TEXT, `expirationDate` TEXT, `maxConnections` INTEGER, `activeConnections` INTEGER)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `categories` (`categoryId` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `originalId` TEXT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, `parentId` TEXT, `sortOrder` INTEGER NOT NULL, PRIMARY KEY(`categoryId`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `channels` (`channelId` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `streamId` INTEGER NOT NULL, `name` TEXT NOT NULL, `streamUrl` TEXT NOT NULL, `streamIcon` TEXT, `categoryId` TEXT, `epgChannelId` TEXT, `tvArchive` INTEGER NOT NULL, `tvArchiveDuration` INTEGER NOT NULL, `isAdult` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, `customOrder` INTEGER NOT NULL, PRIMARY KEY(`channelId`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `watch_history` (`id` TEXT NOT NULL, `contentId` TEXT NOT NULL, `type` TEXT NOT NULL, `name` TEXT NOT NULL, `posterUrl` TEXT, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `completed` INTEGER NOT NULL, `lastWatched` INTEGER NOT NULL, `seasonNumber` INTEGER, `episodeNumber` INTEGER, `seriesId` TEXT, `seriesName` TEXT, PRIMARY KEY(`id`))")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `epg_listings` (`id` TEXT NOT NULL, `channelId` TEXT NOT NULL, `streamId` INTEGER NOT NULL, `serverId` INTEGER NOT NULL, `title` TEXT NOT NULL, `description` TEXT, `lang` TEXT, `startTime` INTEGER NOT NULL, `endTime` INTEGER NOT NULL, `lastUpdated` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val v7 = helper.writableDatabase
            MoPlayerDatabase.MIGRATION_7_8.migrate(v7)
            val expectedIndexes = listOf(
                "index_epg_listings_serverId_streamId_startTime_endTime",
                "index_channels_serverId_categoryId_customOrder",
                "index_channels_serverId_customOrder",
                "index_watch_history_completed_lastWatched",
                "index_watch_history_lastWatched"
            )
            expectedIndexes.forEach { indexName ->
                v7.query("SELECT name FROM sqlite_master WHERE type='index' AND name=?", arrayOf(indexName)).use { cursor ->
                    assertEquals("Missing migrated index $indexName", 1, cursor.count)
                }
            }
        } finally {
            helper.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migration8To9ValidatesAgainstRoomSchema() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_8_9_test.db"
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(8) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS `servers` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `serverUrl` TEXT NOT NULL, `username` TEXT NOT NULL, `password` TEXT NOT NULL, `serverType` TEXT NOT NULL, `isActive` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `lastUsedAt` INTEGER NOT NULL, `serverInfo` TEXT, `expirationDate` TEXT, `maxConnections` INTEGER, `activeConnections` INTEGER)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `categories` (`categoryId` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `originalId` TEXT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, `parentId` TEXT, `sortOrder` INTEGER NOT NULL, PRIMARY KEY(`categoryId`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_categories_serverId` ON `categories` (`serverId`)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `channels` (`channelId` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `streamId` INTEGER NOT NULL, `name` TEXT NOT NULL, `streamUrl` TEXT NOT NULL, `streamIcon` TEXT, `categoryId` TEXT, `epgChannelId` TEXT, `tvArchive` INTEGER NOT NULL, `tvArchiveDuration` INTEGER NOT NULL, `isAdult` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, `customOrder` INTEGER NOT NULL, PRIMARY KEY(`channelId`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_channels_serverId` ON `channels` (`serverId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_channels_categoryId` ON `channels` (`categoryId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_channels_serverId_categoryId_customOrder` ON `channels` (`serverId`, `categoryId`, `customOrder`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_channels_serverId_customOrder` ON `channels` (`serverId`, `customOrder`)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `movies` (`movieId` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `streamId` INTEGER NOT NULL, `name` TEXT NOT NULL, `streamUrl` TEXT NOT NULL, `containerExtension` TEXT, `streamIcon` TEXT, `categoryId` TEXT, `rating` REAL, `ratingCount` INTEGER, `year` TEXT, `plot` TEXT, `cast` TEXT, `director` TEXT, `genre` TEXT, `releaseDate` TEXT, `duration` TEXT, `durationSeconds` INTEGER, `backdrop` TEXT, `youtubeTrailer` TEXT, `tmdbId` INTEGER, `addedTimestamp` INTEGER NOT NULL, `isAdult` INTEGER NOT NULL, `lastWatchedPosition` INTEGER NOT NULL, `lastWatchedAt` INTEGER, `serverOrder` INTEGER NOT NULL, PRIMARY KEY(`movieId`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_movies_serverId` ON `movies` (`serverId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_movies_categoryId` ON `movies` (`categoryId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_movies_addedTimestamp` ON `movies` (`addedTimestamp`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_movies_serverOrder` ON `movies` (`serverOrder`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_movies_serverId_categoryId_name` ON `movies` (`serverId`, `categoryId`, `name`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_movies_serverId_name` ON `movies` (`serverId`, `name`)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `series` (`seriesId` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `originalSeriesId` INTEGER NOT NULL, `name` TEXT NOT NULL, `cover` TEXT, `categoryId` TEXT, `rating` REAL, `ratingCount` INTEGER, `plot` TEXT, `cast` TEXT, `director` TEXT, `genre` TEXT, `releaseDate` TEXT, `lastModified` INTEGER NOT NULL, `backdrop` TEXT, `youtubeTrailer` TEXT, `tmdbId` INTEGER, `episodesJson` TEXT, `isAdult` INTEGER NOT NULL, `serverOrder` INTEGER NOT NULL, PRIMARY KEY(`seriesId`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_serverId` ON `series` (`serverId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_categoryId` ON `series` (`categoryId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_lastModified` ON `series` (`lastModified`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_serverOrder` ON `series` (`serverOrder`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_serverId_categoryId_name` ON `series` (`serverId`, `categoryId`, `name`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_serverId_name` ON `series` (`serverId`, `name`)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `episodes` (`episodeId` TEXT NOT NULL, `seriesId` TEXT NOT NULL, `seasonNumber` INTEGER NOT NULL, `episodeNumber` INTEGER NOT NULL, `title` TEXT, `streamId` INTEGER NOT NULL, `streamUrl` TEXT NOT NULL, `containerExtension` TEXT, `plot` TEXT, `duration` TEXT, `durationSeconds` INTEGER, `releaseDate` TEXT, `cover` TEXT, `lastWatchedPosition` INTEGER NOT NULL, `lastWatchedAt` INTEGER, PRIMARY KEY(`episodeId`), FOREIGN KEY(`seriesId`) REFERENCES `series`(`seriesId`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_episodes_seriesId` ON `episodes` (`seriesId`)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `favorites` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `serverId` INTEGER NOT NULL, `contentId` TEXT NOT NULL, `contentType` TEXT NOT NULL, `name` TEXT NOT NULL, `iconUrl` TEXT, `addedAt` INTEGER NOT NULL)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_favorites_contentId` ON `favorites` (`contentId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_favorites_contentType` ON `favorites` (`contentType`)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `watch_history` (`id` TEXT NOT NULL, `contentId` TEXT NOT NULL, `type` TEXT NOT NULL, `name` TEXT NOT NULL, `posterUrl` TEXT, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `completed` INTEGER NOT NULL, `lastWatched` INTEGER NOT NULL, `seasonNumber` INTEGER, `episodeNumber` INTEGER, `seriesId` TEXT, `seriesName` TEXT, PRIMARY KEY(`id`))")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_watch_history_completed_lastWatched` ON `watch_history` (`completed`, `lastWatched`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_watch_history_lastWatched` ON `watch_history` (`lastWatched`)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `epg_listings` (`id` TEXT NOT NULL, `channelId` TEXT NOT NULL, `streamId` INTEGER NOT NULL, `serverId` INTEGER NOT NULL, `title` TEXT NOT NULL, `description` TEXT, `lang` TEXT, `startTime` INTEGER NOT NULL, `endTime` INTEGER NOT NULL, `lastUpdated` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_epg_listings_channelId` ON `epg_listings` (`channelId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_epg_listings_serverId` ON `epg_listings` (`serverId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_epg_listings_startTime` ON `epg_listings` (`startTime`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_epg_listings_endTime` ON `epg_listings` (`endTime`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_epg_listings_serverId_streamId_startTime_endTime` ON `epg_listings` (`serverId`, `streamId`, `startTime`, `endTime`)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `server_sync_state` (`serverId` INTEGER NOT NULL, `lastSyncAt` INTEGER, `lastStatus` TEXT NOT NULL, `lastError` TEXT, `totalChannels` INTEGER NOT NULL, `totalMovies` INTEGER NOT NULL, `totalSeries` INTEGER NOT NULL, `totalCategories` INTEGER NOT NULL, `totalEpgItems` INTEGER NOT NULL, `lastDurationMs` INTEGER NOT NULL, PRIMARY KEY(`serverId`), FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_server_sync_state_lastSyncAt` ON `server_sync_state` (`lastSyncAt`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_server_sync_state_lastStatus` ON `server_sync_state` (`lastStatus`)")
                        db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS `content_search_index` USING FTS4(`uniqueId` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `contentId` TEXT NOT NULL, `contentType` TEXT NOT NULL, `title` TEXT NOT NULL, `subtitle` TEXT, `posterUrl` TEXT)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.writableDatabase.close()
        helper.close()

        val roomDb = Room.databaseBuilder(context, MoPlayerDatabase::class.java, dbName)
            .addMigrations(
                MoPlayerDatabase.MIGRATION_5_6,
                MoPlayerDatabase.MIGRATION_6_7,
                MoPlayerDatabase.MIGRATION_7_8,
                MoPlayerDatabase.MIGRATION_8_9,
                MoPlayerDatabase.MIGRATION_9_10
            )
            .build()
        try {
            assertEquals(0, roomDb.contentSearchDao().countByServer(1L))
            roomDb.contentSearchDao().upsertAll(
                listOf(
                    com.mo.moplayer.data.local.entity.ContentSearchEntity(
                        uniqueId = "1_movie_99",
                        serverId = 1L,
                        contentId = "1_99",
                        contentType = "movie",
                        title = "Inception Movie",
                        subtitle = "Sci-Fi",
                        posterUrl = "http://example.com/poster.jpg"
                    )
                )
            )
            assertEquals(1, roomDb.contentSearchDao().searchFtsByServer(1L, "Inception*", 10).size)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
