package com.bikefit.ai.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [RiderProfileEntity::class, FitSessionEntity::class],
    version = 2,
    exportSchema = true
)
abstract class BikeFitDatabase : RoomDatabase() {
    abstract fun riderProfileDao(): RiderProfileDao
    abstract fun fitSessionDao(): FitSessionDao

    companion object {
        @Volatile
        private var INSTANCE: BikeFitDatabase? = null

        /**
         * Версия 1 содержала только rider_profiles. В версии 2 добавлена история замеров.
         * Профили не изменялись, поэтому достаточно создать новую таблицу без потери данных.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `fit_sessions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `timestampMs` INTEGER NOT NULL,
                        `bikeType` TEXT NOT NULL,
                        `kneeDeg` INTEGER NOT NULL,
                        `hipDeg` INTEGER NOT NULL,
                        `shoulderDeg` INTEGER NOT NULL,
                        `torsoDeg` INTEGER NOT NULL,
                        `recommendationsJson` TEXT NOT NULL,
                        `profileJson` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        fun get(context: Context): BikeFitDatabase {
            return INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(
                    context.applicationContext,
                    BikeFitDatabase::class.java,
                    "bikefit.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build().also { INSTANCE = it }
            }
        }
    }
}
