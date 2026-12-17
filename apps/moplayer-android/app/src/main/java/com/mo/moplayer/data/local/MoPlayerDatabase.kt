package com.mo.moplayer.data.local

import androidx.room.Database
import androidx.room.migration.Migration
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mo.moplayer.data.local.dao.*
import com.mo.moplayer.data.local.entity.*

@Database(
    entities = [
        ServerEntity::class,
        CategoryEntity::class,
        ChannelEntity::class,
        MovieEntity::class,
        SeriesEntity::class,
        EpisodeEntity::class,
        FavoriteEntity::class,
        WatchHistoryEntity::class,
        EpgEntity::class,
        ServerSyncStateEntity::class,
        ContentSearchEntity::class
    ],
    version = 10,
    exportSchema = false
)
abstract class MoPlayerDatabase : RoomDatabase() {
    
    abstract fun serverDao(): ServerDao
    abstract fun categoryDao(): CategoryDao
    abstract fun channelDao(): ChannelDao
    abstract fun movieDao(): MovieDao
    abstract fun seriesDao(): SeriesDao
    abstract fun favoriteDao(): FavoriteDao
    abstract fun watchHistoryDao(): WatchHistoryDao
    abstract fun epgDao(): EpgDao
    abstract fun serverSyncStateDao(): ServerSyncStateDao
    abstract fun contentSearchDao(): ContentSearchDao
    
    companion object {
        const val DATABASE_NAME = "moplayer_database"

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Schema unchanged. This version bump gives current installs a non-destructive
                // migration path so app updates keep the cached library and watch state.
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE movies ADD COLUMN serverOrder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_movies_serverOrder` ON `movies` (`serverOrder`)")
                db.execSQL("ALTER TABLE series ADD COLUMN serverOrder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_serverOrder` ON `series` (`serverOrder`)")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_epg_listings_serverId_streamId_startTime_endTime` ON `epg_listings` (`serverId`, `streamId`, `startTime`, `endTime`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_channels_serverId_categoryId_customOrder` ON `channels` (`serverId`, `categoryId`, `customOrder`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_channels_serverId_customOrder` ON `channels` (`serverId`, `customOrder`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_watch_history_completed_lastWatched` ON `watch_history` (`completed`, `lastWatched`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_watch_history_lastWatched` ON `watch_history` (`lastWatched`)")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `content_search_index`")
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `content_search_index` USING FTS4(" +
                        "`uniqueId` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `contentId` TEXT NOT NULL, " +
                        "`contentType` TEXT NOT NULL, `title` TEXT NOT NULL, `subtitle` TEXT, `posterUrl` TEXT, " +
                        "notindexed=`uniqueId`, notindexed=`serverId`, notindexed=`contentId`, notindexed=`contentType`, notindexed=`subtitle`, notindexed=`posterUrl`)"
                )
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (table in listOf("movies", "series")) {
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_${table}_serverId_serverOrder ON $table(serverId, serverOrder)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_${table}_serverId_categoryId_serverOrder ON $table(serverId, categoryId, serverOrder)")
                }
            }
        }
    }
}
