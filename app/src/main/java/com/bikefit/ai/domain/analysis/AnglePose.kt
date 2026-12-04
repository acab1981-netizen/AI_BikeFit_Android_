package com.bikefit.ai.domain.analysis

/** Результат извлечения позы для выбранного ракурса. */
sealed class AnglePose {
    data class Side(val frame: FramePose) : AnglePose()
    data class FrontRear(val frame: FrontRearPose) : AnglePose()
}
