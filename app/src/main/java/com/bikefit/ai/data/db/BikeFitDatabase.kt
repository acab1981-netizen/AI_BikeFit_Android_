package com.bikefit.ai.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [RiderProfileEntity::class, FitSessionEntity::class],
    version = 2,
    exportSchema = false
)
abstract class BikeFitDatabase : RoomDatabase() {
    abstract fun riderProfileDao(): RiderProfileDao
    abstract fun fitSessionDao(): FitSessionDao

    companion object {
        @Volatile
        private var INSTANCE: BikeFitDatabase? = null

        fun get(context: Context): BikeFitDatabase {
            return INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(
                    context.applicationContext,
                    BikeFitDatabase::class.java,
                    "bikefit.db"
                )
                    .fallbackToDestructiveMigration()
                    .build().also { INSTANCE = it }
            }
        }
    }
}
