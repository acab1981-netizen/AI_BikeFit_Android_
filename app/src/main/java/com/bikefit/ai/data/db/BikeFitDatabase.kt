package com.bikefit.ai.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [RiderProfileEntity::class],
    version = 1,
    exportSchema = false
)
abstract class BikeFitDatabase : RoomDatabase() {
    abstract fun riderProfileDao(): RiderProfileDao

    companion object {
        @Volatile
        private var INSTANCE: BikeFitDatabase? = null

        fun get(context: Context): BikeFitDatabase {
            return INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(
                    context.applicationContext,
                    BikeFitDatabase::class.java,
                    "bikefit.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
