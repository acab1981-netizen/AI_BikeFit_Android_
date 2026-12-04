package com.bikefit.ai.domain.analysis

import android.graphics.PointF
import com.bikefit.ai.domain.math.AngleCalculator

data class FramePose(
    val timestampMs: Long,
    val shoulder: PointF,
    val elbow: PointF,
    val wrist: PointF,
    val hip: PointF,
    val knee: PointF,
    val ankle: PointF
)

data class CycleMetrics(
    val avgKneeBdc: Float,
    val avgHipTdc: Float,
    val avgShoulder: Float,
    val avgElbow: Float,
    val avgTorso: Float,
    val pelvicRockingRatio: Float, // амплитуда Y таза / длина торса
    val bestBdcFrame: FramePose?,
    val bestTdcFrame: FramePose?
)

/** Кадр вида спереди/сзади с обеими сторонами тела. */
data class FrontRearPose(
    val timestampMs: Long,
    val leftShoulder: PointF?,
    val rightShoulder: PointF?,
    val leftHip: PointF,
    val rightHip: PointF,
    val leftKnee: PointF?,
    val rightKnee: PointF?,
    val leftAnkle: PointF,
    val rightAnkle: PointF,
    val leftHeel: PointF?,
    val rightHeel: PointF?
)

/**
 * Метрики фронтального/заднего ракурса.
 * Значение отклонения со знаком: >0 — завал колена внутрь (вальгус), <0 — наружу (варус).
 */
data class FrontRearMetrics(
    val leftKneeLateralDeviationRatio: Float,
    val rightKneeLateralDeviationRatio: Float,
    val pelvicTiltAmplitudeDeg: Float,
    val pelvisWidthPx: Float
)

class CycleDetector {
    private val frames = mutableListOf<FramePose>()
    private val frontRearFrames = mutableListOf<FrontRearPose>()
    private val lock = Any()

    fun addFrame(pose: FramePose) {
        synchronized(lock) {
            frames.add(pose)
            if (frames.size > MAX_FRAMES) frames.removeAt(0)
        }
    }

    fun addFrontRearFrame(pose: FrontRearPose) {
        synchronized(lock) {
            frontRearFrames.add(pose)
            if (frontRearFrames.size > MAX_FRAMES) frontRearFrames.removeAt(0)
        }
    }

    fun clear() = synchronized(lock) {
        frames.clear()
        frontRearFrames.clear()
    }

    fun analyze(): CycleMetrics? {
        // Снимаем снимок: список может пополняться из потока камеры.
        val snapshot = synchronized(lock) { frames.toList() }
        if (snapshot.size < MIN_FRAMES) return null

        // Сглаживание Y голеностопа окном 3 кадра
        val smoothAnkleY = snapshot.indices.map { i ->
            val from = maxOf(0, i - 1)
            val to = minOf(snapshot.lastIndex, i + 1)
            snapshot.subList(from, to + 1).map { it.ankle.y }.average().toFloat()
        }

        val bdcIndices = mutableListOf<Int>()
        val tdcIndices = mutableListOf<Int>()

        for (i in 2 until smoothAnkleY.size - 2) {
            val y = smoothAnkleY[i]
            // Локальный максимум Y = нижняя точка (BDC)
            if (y > smoothAnkleY[i - 1] && y > smoothAnkleY[i - 2] &&
                y >= smoothAnkleY[i + 1] && y >= smoothAnkleY[i + 2]) {
                if (bdcIndices.isEmpty() ||
                    snapshot[i].timestampMs - snapshot[bdcIndices.last()].timestampMs >= 350L
                ) bdcIndices.add(i)
            }
            // Локальный минимум Y = верхняя точка (TDC)
            if (y < smoothAnkleY[i - 1] && y < smoothAnkleY[i - 2] &&
                y <= smoothAnkleY[i + 1] && y <= smoothAnkleY[i + 2]) {
                if (tdcIndices.isEmpty() ||
                    snapshot[i].timestampMs - snapshot[tdcIndices.last()].timestampMs >= 350L
                ) tdcIndices.add(i)
            }
        }

        if (bdcIndices.isEmpty() || tdcIndices.isEmpty()) return null

        val bdcAngles = bdcIndices.map { idx ->
            val f = snapshot[idx]
            AngleCalculator.calculateAngle(f.hip, f.knee, f.ankle)
        }
        val tdcAngles = tdcIndices.map { idx ->
            val f = snapshot[idx]
            AngleCalculator.calculateAngle(f.shoulder, f.hip, f.knee)
        }

        // Перцентили вместо max/min: один выброс ML Kit не должен ломать раскачку таза.
        val sortedHipY = snapshot.map { it.hip.y }.sorted()
        val p90 = sortedHipY[(sortedHipY.size * 0.9).toInt().coerceAtMost(sortedHipY.lastIndex)]
        val p10 = sortedHipY[(sortedHipY.size * 0.1).toInt()]
        val hipAmp = p90 - p10
        val torsoLen = snapshot.map {
            kotlin.math.hypot((it.shoulder.x - it.hip.x).toDouble(), (it.shoulder.y - it.hip.y).toDouble()).toFloat()
        }.average().toFloat().coerceAtLeast(1f)

        return CycleMetrics(
            avgKneeBdc = bdcAngles.average().toFloat(),
            avgHipTdc = tdcAngles.average().toFloat(),
            avgShoulder = snapshot.map { AngleCalculator.calculateAngle(it.hip, it.shoulder, it.elbow) }.average().toFloat(),
            avgElbow = snapshot.map { AngleCalculator.calculateAngle(it.shoulder, it.elbow, it.wrist) }.average().toFloat(),
            avgTorso = snapshot.map { AngleCalculator.calculateTorsoAngle(it.hip, it.shoulder) }.average().toFloat(),
            pelvicRockingRatio = hipAmp / torsoLen,
            bestBdcFrame = snapshot[bdcIndices[bdcIndices.size / 2]],
            bestTdcFrame = snapshot[tdcIndices[tdcIndices.size / 2]]
        )
    }

    fun analyzeFrontRear(): FrontRearMetrics? {
        val snapshot = synchronized(lock) { frontRearFrames.toList() }
        if (snapshot.size < MIN_FRAMES) return null

        val widths = snapshot.map { kotlin.math.abs(it.rightHip.x - it.leftHip.x) }
            .filter { it > 1f }
            .sorted()
        if (widths.isEmpty()) return null
        val pelvisWidth = widths[widths.size / 2]

        // Положительное значение — колено уходит внутрь (вальгус), отрицательное — наружу.
        fun deviation(hip: PointF, knee: PointF?, ankle: PointF, isLeft: Boolean): Float? {
            if (knee == null) return null
            val expectedX = (hip.x + ankle.x) / 2f
            val raw = knee.x - expectedX
            return (if (isLeft) raw else -raw) / pelvisWidth
        }

        val leftDeviations = snapshot.mapNotNull { deviation(it.leftHip, it.leftKnee, it.leftAnkle, true) }
        val rightDeviations = snapshot.mapNotNull { deviation(it.rightHip, it.rightKnee, it.rightAnkle, false) }

        val tilts = snapshot.map {
            Math.toDegrees(
                kotlin.math.atan2(
                    (it.rightHip.y - it.leftHip.y).toDouble(),
                    (it.rightHip.x - it.leftHip.x).toDouble()
                )
            ).toFloat().let { kotlin.math.abs(it) }
        }.sorted()
        val tiltHigh = tilts[(tilts.size * 0.9).toInt().coerceAtMost(tilts.lastIndex)]
        val tiltLow = tilts[(tilts.size * 0.1).toInt()]

        return FrontRearMetrics(
            leftKneeLateralDeviationRatio = leftDeviations.averageOrZero(),
            rightKneeLateralDeviationRatio = rightDeviations.averageOrZero(),
            pelvicTiltAmplitudeDeg = tiltHigh - tiltLow,
            pelvisWidthPx = pelvisWidth
        )
    }

    private fun List<Float>.averageOrZero(): Float = if (isEmpty()) 0f else average().toFloat()

    private companion object {
        const val MIN_FRAMES = 15
        const val MAX_FRAMES = 600
    }
}