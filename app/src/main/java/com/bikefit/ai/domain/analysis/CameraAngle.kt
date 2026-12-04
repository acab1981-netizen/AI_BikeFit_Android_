package com.bikefit.ai.domain.analysis

/** Ракурс съёмки/импортированного видео для мультиракурсного протокола замера. */
enum class CameraAngle {
    RIGHT_SIDE,
    LEFT_SIDE,
    FRONT,
    REAR;

    val label: String
        get() = when (this) {
            RIGHT_SIDE -> "Право"
            LEFT_SIDE -> "Лево"
            FRONT -> "Спереди"
            REAR -> "Сзади"
        }
}
