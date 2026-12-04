package com.bikefit.ai.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "rider_profiles")
data class RiderProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val heightMm: Int,
    val inseamMm: Int,
    val torsoMm: Int?,
    val armMm: Int?,
    val flexibility: String,
    val bikeType: String,
    val crankLengthMm: Double,
    val frameStackMm: Int?,
    val frameReachMm: Int?,
    val stemLengthMm: Int,
    val stemAngleDeg: Int,
    val spacersHeightMm: Int,
    val createdAt: Long = System.currentTimeMillis()
)
