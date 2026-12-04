package com.bikefit.ai.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Один завершённый замер (история подгонки посадки). */
@Entity(tableName = "fit_sessions")
data class FitSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val bikeType: String,
    val kneeDeg: Int,
    val hipDeg: Int,
    val shoulderDeg: Int,
    val torsoDeg: Int,
    val recommendationsJson: String,
    /** Профиль райдера/велосипеда нужен для повторного экспорта отчёта в PDF. */
    val profileJson: String = ""
)
