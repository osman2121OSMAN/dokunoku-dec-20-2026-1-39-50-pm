package com.master.sandbox.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        SandboxLogEntity::class,
        NativeBenchmarkEntity::class,
        SandboxAppEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class SandboxDatabase : RoomDatabase() {

    abstract fun sandboxDao(): SandboxDao
    abstract fun sandboxAppDao(): SandboxAppDao

    companion object {
        const val DATABASE_NAME = "master_sandbox.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sandbox_apps` (
                        `packageName` TEXT NOT NULL,
                        `appName` TEXT NOT NULL,
                        `versionName` TEXT NOT NULL,
                        `sandboxDir` TEXT NOT NULL,
                        `iconPath` TEXT,
                        `totalSizeBytes` INTEGER NOT NULL,
                        `slotId` INTEGER NOT NULL,
                        `adBlockEnabled` INTEGER NOT NULL,
                        `gmsBlockEnabled` INTEGER NOT NULL,
                        `offlineOnly` INTEGER NOT NULL,
                        `lastLaunchedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`packageName`, `slotId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sandbox_apps_slotId` ON `sandbox_apps` (`slotId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sandbox_apps_lastLaunchedAt` ON `sandbox_apps` (`lastLaunchedAt`)"
                )
            }
        }

        @Volatile
        private var instance: SandboxDatabase? = null

        fun getInstance(context: Context): SandboxDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    SandboxDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
    }
}
