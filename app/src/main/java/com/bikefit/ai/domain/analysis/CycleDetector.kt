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

    /** Причина последнего отказа analyze() (например, педали не крутились). */
    var failureReason: String? = null
        private set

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
        failureReason = null
        // Снимаем снимок: список может пополняться из потока камеры.
        val snapshot = synchronized(lock) { frames.toList() }
        if (snapshot.size < MIN_FRAMES) return null

        // Фильтр статичных предметов: стул/велосипед без кручения педалей дают почти нулевой размах стопы.
        val ankleYRange = snapshot.map { it.ankle.y }.percentile(0.9f) -
            snapshot.map { it.ankle.y }.percentile(0.1f)
        val ankleXRange = snapshot.map { it.ankle.x }.percentile(0.9f) -
            snapshot.map { it.ankle.x }.percentile(0.1f)
        val bodyHeight = snapshot.map { kotlin.math.abs(it.ankle.y - it.hip.y) }
            .average().toFloat().coerceAtLeast(1f)
        val pedalMotionRatio = maxOf(ankleYRange, ankleXRange) / bodyHeight
        if (pedalMotionRatio < MIN_PEDAL_MOTION_RATIO) {
            failureReason = NO_PEDAL_MOTION_MESSAGE
            return null
        }

        // Основные extrema ищем по сглаживаемым углам, а не по сырым пикселям.
        val kneeAngles = snapshot.map {
            AngleCalculator.calculateAngle(it.hip, it.knee, it.ankle)
        }
        val hipAngles = snapshot.map {
            AngleCalculator.calculateAngle(it.shoulder, it.hip, it.knee)
        }
        val smoothedKneeAngles = smoothSeries(kneeAngles)
        val smoothedHipAngles = smoothSeries(hipAngles)

        val bdcIndices = mutableListOf<Int>()
        val tdcIndices = mutableListOf<Int>()

        for (i in 2 until smoothedKneeAngles.size - 2) {
            // BDC: локальный МАКСИМУМ сглаженного угла колена.
            val knee = smoothedKneeAngles[i]
            if (knee > smoothedKneeAngles[i - 1] && knee > smoothedKneeAngles[i - 2] &&
                knee >= smoothedKneeAngles[i + 1] && knee >= smoothedKneeAngles[i + 2]
            ) {
                if (bdcIndices.isEmpty() ||
                    snapshot[i].timestampMs - snapshot[bdcIndices.last()].timestampMs >= MIN_PEAK_INTERVAL_MS
                ) bdcIndices.add(i)
            }

            // TDC: локальный МИНИМУМ сглаженного угла бедра (shoulder-hip-knee).
            val hip = smoothedHipAngles[i]
            if (hip < smoothedHipAngles[i - 1] && hip < smoothedHipAngles[i - 2] &&
                hip <= smoothedHipAngles[i + 1] && hip <= smoothedHipAngles[i + 2]
            ) {
                if (tdcIndices.isEmpty() ||
                    snapshot[i].timestampMs - snapshot[tdcIndices.last()].timestampMs >= MIN_PEAK_INTERVAL_MS
                ) tdcIndices.add(i)
            }
        }

        if (bdcIndices.isEmpty() || tdcIndices.isEmpty()) return null
        val bdcAngles = bdcIndices.map { smoothedKneeAngles[it] }
        val tdcAngles = tdcIndices.map { smoothedHipAngles[it] }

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

    /** Устойчивый к единичным выбросам перцентиль. */
    private fun List<Float>.percentile(fraction: Float): Float {
        val sorted = sorted()
        val index = (sorted.size * fraction).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[index]
    }

    private fun smoothSeries(values: List<Float>): List<Float> = values.indices.map { i ->
        val from = maxOf(0, i - 1)
        val to = minOf(values.lastIndex, i + 1)
        values.subList(from, to + 1).average().toFloat()
    }

    private companion object {
        const val MIN_FRAMES = 15
        const val MIN_PEAK_INTERVAL_MS = 350L
        const val MAX_FRAMES = 600
        /** Размах стопы должен быть не менее 8% от роста человека в кадре. */
        const val MIN_PEDAL_MOTION_RATIO = 0.08f
        const val NO_PEDAL_MOTION_MESSAGE =
            "Движение педалей не обнаружено — крутите педали во время замера"
    }
}