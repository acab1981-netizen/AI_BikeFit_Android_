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

class CycleDetector {
    private val frames = mutableListOf<FramePose>()
    private val lock = Any()

    fun addFrame(pose: FramePose) {
        synchronized(lock) {
            frames.add(pose)
            if (frames.size > MAX_FRAMES) frames.removeAt(0)
        }
    }

    fun clear() = synchronized(lock) { frames.clear() }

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
                if (bdcIndices.isEmpty() || i - bdcIndices.last() > 12) bdcIndices.add(i)
            }
            // Локальный минимум Y = верхняя точка (TDC)
            if (y < smoothAnkleY[i - 1] && y < smoothAnkleY[i - 2] &&
                y <= smoothAnkleY[i + 1] && y <= smoothAnkleY[i + 2]) {
                if (tdcIndices.isEmpty() || i - tdcIndices.last() > 12) tdcIndices.add(i)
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

        val hipYs = snapshot.map { it.hip.y }
        val hipAmp = (hipYs.maxOrNull() ?: 0f) - (hipYs.minOrNull() ?: 0f)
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

    private companion object {
        const val MIN_FRAMES = 30
        const val MAX_FRAMES = 600
    }
}