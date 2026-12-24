package com.seahorsedl.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DownloadTaskEntity::class, HistoryEntity::class],
    version = 4,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class SeahorseDatabase : RoomDatabase() {
    abstract fun downloadTaskDao(): DownloadTaskDao
    abstract fun historyDao(): HistoryDao

    companion object {
        const val NAME = "seahorse.db"

        /**
         * Removes the legacy per-download switches. Every download now uses fixed,
         * optimised defaults, so the columns are no longer needed.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `download_tasks_new` (" +
                        "`id` TEXT NOT NULL, " +
                        "`url` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`thumbnailUrl` TEXT, " +
                        "`channel` TEXT, " +
                        "`presetKey` TEXT NOT NULL, " +
                        "`mediaKind` TEXT NOT NULL, " +
                        "`sizeBytes` INTEGER, " +
                        "`sizeApproximate` INTEGER NOT NULL, " +
                        "`status` TEXT NOT NULL, " +
                        "`progress` REAL NOT NULL, " +
                        "`speedBytesPerSec` INTEGER NOT NULL, " +
                        "`etaSeconds` INTEGER NOT NULL, " +
                        "`errorMessage` TEXT, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "INSERT INTO `download_tasks_new` (" +
                        "`id`, `url`, `title`, `thumbnailUrl`, `channel`, `presetKey`, " +
                        "`mediaKind`, `sizeBytes`, `sizeApproximate`, `status`, `progress`, " +
                        "`speedBytesPerSec`, `etaSeconds`, `errorMessage`, `createdAt`, `updatedAt`) " +
                        "SELECT `id`, `url`, `title`, `thumbnailUrl`, `channel`, `presetKey`, " +
                        "`mediaKind`, `sizeBytes`, `sizeApproximate`, `status`, `progress`, " +
                        "`speedBytesPerSec`, `etaSeconds`, `errorMessage`, `createdAt`, `updatedAt` " +
                        "FROM `download_tasks`"
                )
                db.execSQL("DROP TABLE `download_tasks`")
                db.execSQL("ALTER TABLE `download_tasks_new` RENAME TO `download_tasks`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_download_tasks_status` " +
                        "ON `download_tasks` (`status`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_download_tasks_createdAt` " +
                        "ON `download_tasks` (`createdAt`)"
                )
            }
        }

        /**
         * Instagram carousel support: direct image URL, carousel slide index and a
         * photo flag are stored per queued task so the queue survives process death.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `download_tasks` ADD COLUMN `directMediaUrl` TEXT")
                db.execSQL("ALTER TABLE `download_tasks` ADD COLUMN `playlistIndex` INTEGER")
                db.execSQL(
                    "ALTER TABLE `download_tasks` ADD COLUMN `isPhoto` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        /** Store the verified dimensions so history can show the real saved size. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `history` ADD COLUMN `width` INTEGER")
                db.execSQL("ALTER TABLE `history` ADD COLUMN `height` INTEGER")
                db.execSQL("ALTER TABLE `history` ADD COLUMN `sourceLabel` TEXT")
            }
        }
    }
}
