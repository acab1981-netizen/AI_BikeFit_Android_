package com.bikefit.ai.domain.analysis

import android.graphics.PointF
import com.bikefit.ai.domain.math.AngleCalculator
import kotlin.math.roundToInt

data class FramePose(
    val timestampMs: Long,
    val shoulder: PointF,
    val elbow: PointF,
    val wrist: PointF,
    val hip: PointF,
    val knee: PointF,
    val ankle: PointF,
    val head: PointF? = null
)

data class CycleMetrics(
    val avgKneeBdc: Float,
    val avgHipTdc: Float,
    val avgShoulder: Float,
    val avgElbow: Float,
    val avgTorso: Float,
    val pelvicRockingRatio: Float,
    val bestBdcFrame: FramePose?,
    val bestTdcFrame: FramePose?,
    /** Средний каденс по временным меткам нижних мёртвых точек. null — обороты не обнаружены. */
    val cadenceRpm: Int? = null,
    /** KOPS: смещение колена относительно оси педали в долях длины голени. */
    val kopsOffsetRatio: Float? = null
)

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

data class FrontRearMetrics(
    val leftKneeLateralDeviationRatio: Float,
    val rightKneeLateralDeviationRatio: Float,
    val pelvicTiltAmplitudeDeg: Float,
    val pelvisWidthPx: Float
)

data class JointAngleStats(
    val currentDeg: Float = 0f,
    val maxDeg: Float = 0f,
    val minDeg: Float = 0f
)

data class LiveAngleStats(
    val knee: JointAngleStats = JointAngleStats(),
    val hip: JointAngleStats = JointAngleStats(),
    val elbow: JointAngleStats = JointAngleStats(),
    val shoulder: JointAngleStats = JointAngleStats(),
    /** Живой каденс из скользящего окна; null пока не найдено минимум два BDC. */
    val cadenceRpm: Int? = null
)

class CycleDetector {
    private val frames = mutableListOf<FramePose>()
    private val frontRearFrames = mutableListOf<FrontRearPose>()
    private val angleSamples = mutableListOf<AngleSample>()
    private val lock = Any()

    /** Reason when analyze() returns null. */
    var failureReason: String? = null
        private set

    /** Add a validated side frame (LOCKED frames only for peak detection). */
    fun addFrame(pose: FramePose) {
        synchronized(lock) {
            frames.add(pose)
            if (frames.size > MAX_FRAMES) frames.removeAt(0)

            val sample = AngleSample(
                timestampMs = pose.timestampMs,
                knee = AngleCalculator.calculateAngle(pose.hip, pose.knee, pose.ankle),
                hip = AngleCalculator.calculateAngle(pose.shoulder, pose.hip, pose.knee),
                elbow = AngleCalculator.calculateAngle(pose.shoulder, pose.elbow, pose.wrist),
                shoulder = AngleCalculator.calculateAngle(pose.hip, pose.shoulder, pose.elbow)
            )
            angleSamples.add(sample)
            if (angleSamples.size > MAX_FRAMES) angleSamples.removeAt(0)
        }
    }

    /** Process a validated LOCKED frame for peak detection. */
    fun processLockedFrame(frame: FramePose, timestampMs: Long = frame.timestampMs) {
        addFrame(frame.copy(timestampMs = timestampMs))
    }

    /** Process a video frame for live angle stats. */
    fun processVideoFrame(frame: FramePose, timestampMs: Long = frame.timestampMs) {
        addFrame(frame.copy(timestampMs = timestampMs))
    }

    /** Process a validated LOCKED tracked pose. */
    fun processLockedFrame(trackedPose: TrackedSidePose) {
        if (trackedPose.isLocked && !trackedPose.isGraceFrame) addFrame(trackedPose.frame)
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
        angleSamples.clear()
        failureReason = null
    }

    /** Sliding min/max/current over the last window (default 4 seconds). */
    fun resetLiveStats() = synchronized(lock) {
        angleSamples.clear()
    }

    fun getLiveAngleStats(windowMs: Long = LIVE_STATS_WINDOW_MS): LiveAngleStats? = synchronized(lock) {
        if (angleSamples.isEmpty()) return null
        val lastTs = angleSamples.last().timestampMs
        val window = angleSamples.filter { lastTs - it.timestampMs <= windowMs }
        if (window.isEmpty()) return null
        val current = window.last()
        return LiveAngleStats(
            knee = JointAngleStats(current.knee, window.maxOf { it.knee }, window.minOf { it.knee }),
            hip = JointAngleStats(current.hip, window.maxOf { it.hip }, window.minOf { it.hip }),
            elbow = JointAngleStats(current.elbow, window.maxOf { it.elbow }, window.minOf { it.elbow }),
            shoulder = JointAngleStats(current.shoulder, window.maxOf { it.shoulder }, window.minOf { it.shoulder }),
            cadenceRpm = calculateCadenceRpm(detectBdcTimestamps(window))
        )
    }

    /**
     * Каденс по меткам нижних мёртвых точек. Интервалы вне 400–2000 мс считаются выбросами
     * (остановка, рывок камеры, потеря трекера) и в среднее не попадают.
     */
    fun calculateCadenceRpm(bdcTimestampsMs: List<Long>): Int? {
        if (bdcTimestampsMs.size < 2) return null
        val sorted = bdcTimestampsMs.sorted()
        val intervals = sorted.zipWithNext().map { (from, to) -> to - from }
            .filter { it in MIN_CYCLE_INTERVAL_MS..MAX_CYCLE_INTERVAL_MS }
        if (intervals.isEmpty()) return null
        val avgCycleMs = intervals.average()
        if (avgCycleMs <= 0.0) return null
        return (60_000f / avgCycleMs.toFloat()).roundToInt()
    }

    /** BDC по тому же правилу локального максимума колена, что и в analyze(). */
    private fun detectBdcTimestamps(samples: List<AngleSample>): List<Long> {
        if (samples.size < 5) return emptyList()
        val indices = mutableListOf<Int>()
        for (i in 2 until samples.size - 2) {
            val knee = samples[i].knee
            if (knee > samples[i - 1].knee && knee > samples[i - 2].knee &&
                knee >= samples[i + 1].knee && knee >= samples[i + 2].knee &&
                (indices.isEmpty() || samples[i].timestampMs - samples[indices.last()].timestampMs
                    >= MIN_PEAK_INTERVAL_MS)
            ) indices.add(i)
        }
        return indices.map { samples[it].timestampMs }
    }

    /** Медианное KOPS по циклам между соседними BDC; знак учитывает направление езды. */
    private fun calculateKopsOffsetRatio(snapshot: List<FramePose>, bdcIndices: List<Int>): Float? {
        if (snapshot.size < 3) return null
        val facingRight = snapshot.map { it.shoulder.x - it.hip.x }.average() >= 0f
        val directionSign = if (facingRight) 1f else -1f
        val segments = if (bdcIndices.size >= 2) {
            bdcIndices.zipWithNext().map { (from, to) -> from + 1 until to }
        } else {
            listOf(snapshot.indices)
        }
        val ratios = mutableListOf<Float>()
        for (segment in segments) {
            val extreme = if (facingRight) {
                segment.maxByOrNull { snapshot[it].ankle.x }
            } else {
                segment.minByOrNull { snapshot[it].ankle.x }
            } ?: continue
            val frame = snapshot[extreme]
            val shinLength = kotlin.math.hypot(
                (frame.knee.x - frame.ankle.x).toDouble(),
                (frame.knee.y - frame.ankle.y).toDouble()
            ).toFloat()
            if (shinLength < MIN_SHIN_LENGTH_PX) continue
            val pedalAxisX = frame.ankle.x + directionSign * shinLength * PEDAL_AXIS_SHIN_RATIO
            val offsetPx = (frame.knee.x - pedalAxisX) * directionSign
            ratios.add(offsetPx / shinLength)
        }
        if (ratios.isEmpty()) return null
        val sorted = ratios.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[middle]
        } else {
            (sorted[middle - 1] + sorted[middle]) / 2f
        }
    }

    fun analyze(): CycleMetrics? {
        failureReason = null
        val snapshot = synchronized(lock) { frames.toList() }
        if (snapshot.size < MIN_FRAMES) return null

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
            val knee = smoothedKneeAngles[i]
            if (knee > smoothedKneeAngles[i - 1] && knee > smoothedKneeAngles[i - 2] &&
                knee >= smoothedKneeAngles[i + 1] && knee >= smoothedKneeAngles[i + 2]
            ) {
                if (bdcIndices.isEmpty() ||
                    snapshot[i].timestampMs - snapshot[bdcIndices.last()].timestampMs >= MIN_PEAK_INTERVAL_MS
                ) bdcIndices.add(i)
            }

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
        val cadenceRpm = calculateCadenceRpm(bdcIndices.map { snapshot[it].timestampMs })
        val kopsOffsetRatio = calculateKopsOffsetRatio(snapshot, bdcIndices)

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
            bestTdcFrame = snapshot[tdcIndices[tdcIndices.size / 2]],
            cadenceRpm = cadenceRpm,
            kopsOffsetRatio = kopsOffsetRatio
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

    private data class AngleSample(
        val timestampMs: Long,
        val knee: Float,
        val hip: Float,
        val elbow: Float,
        val shoulder: Float
    )

    private fun List<Float>.averageOrZero(): Float = if (isEmpty()) 0f else average().toFloat()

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
        const val MIN_PEDAL_MOTION_RATIO = 0.08f
        const val LIVE_STATS_WINDOW_MS = 4000L
        const val MIN_CYCLE_INTERVAL_MS = 400L
        const val MAX_CYCLE_INTERVAL_MS = 2000L
        const val MIN_SHIN_LENGTH_PX = 5f
        /** Ось педали находится примерно на 22% длины голени вперёд от лодыжки. */
        const val PEDAL_AXIS_SHIN_RATIO = 0.22f
        const val NO_PEDAL_MOTION_MESSAGE =
            "Движение педалей не обнаружено — крутите педали не менее 4 секунд"
    }
}
