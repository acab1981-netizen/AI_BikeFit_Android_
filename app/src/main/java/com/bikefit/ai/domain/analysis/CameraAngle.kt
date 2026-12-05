package com.bikefit.ai.domain.analysis

/** Ракурс съёмки/импортированного видео для мультиракурсного протокола замера. */
enum class CameraAngle {
    RIGHT_SIDE,
    LEFT_SIDE,
    FRONT,
    REAR;

    val label: String
        get() = when (this) {
            RIGHT_SIDE -> "Сбоку"
            LEFT_SIDE -> "Сбоку"
            FRONT -> "Спереди"
            REAR -> "Сзади"
        }

    companion object {
        /** Полный 3D-замер: 3 ракурса — бок (сторону определяет трекер), спереди, сзади. */
        val FULL_FIT: List<CameraAngle> = listOf(RIGHT_SIDE, FRONT, REAR)

        /** Левый и правый бок — один и тот же шаг: ближнюю сторону определяет трекер. */
        fun isSide(angle: CameraAngle): Boolean = angle == RIGHT_SIDE || angle == LEFT_SIDE
    }
}
