package com.bikefit.ai.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface RiderProfileDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(profile: RiderProfileEntity): Long

    @Query("SELECT * FROM rider_profiles ORDER BY createdAt DESC")
    fun getAll(): Flow<List<RiderProfileEntity>>

    @Query("SELECT * FROM rider_profiles ORDER BY createdAt DESC, id DESC LIMIT 1")
    suspend fun getLatest(): RiderProfileEntity?

    @Query("DELETE FROM rider_profiles")
    suspend fun clearAll()
}
