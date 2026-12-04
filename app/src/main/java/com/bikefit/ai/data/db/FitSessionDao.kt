package com.bikefit.ai.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FitSessionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(session: FitSessionEntity): Long

    @Query("SELECT * FROM fit_sessions ORDER BY timestampMs DESC, id DESC")
    fun getAllFlow(): Flow<List<FitSessionEntity>>

    @Query("DELETE FROM fit_sessions WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM fit_sessions")
    suspend fun deleteAll()
}
