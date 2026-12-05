package com.bikefit.ai

import android.graphics.PointF
import com.bikefit.ai.domain.advisor.BikeFitAdvisor
import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.FlexibilityLevel
import com.bikefit.ai.domain.advisor.MultiAngleSession
import com.bikefit.ai.domain.advisor.RiderBikeProfile
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.CycleDetector
import com.bikefit.ai.domain.analysis.CycleMetrics
import com.bikefit.ai.domain.analysis.FrontRearMetrics
import com.bikefit.ai.domain.analysis.FramePose
import com.bikefit.ai.domain.analysis.PoseConfidence
import com.bikefit.ai.domain.analysis.PoseTrackerEngine
import com.bikefit.ai.domain.analysis.TrackerState
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

@RunWith(JUnit4::class)
class BikeFitFullTest {

    private lateinit var engine: PoseTrackerEngine
    private val validConfidence = PoseConfidence(1f, 1f, 1f, 1f, 1f, 1f, 1f)

    @Before
    fun setup() {
        engine = PoseTrackerEngine()
        engine.reset()
    }

    private fun mockPoint(x: Float, y: Float): PointF = PointF(x, y)

    @Test
    fun testAcquisition_YOrderViolation() {
        engine.reset()
        val pose = createMockPose(shoulderYBelowHip = true)
        val result = engine.process(pose, validConfidence, 1L, 1000)
        assertEquals(TrackerState.ACQUISITION, result.getCurrentState())
        assertFalse(result.isLocked)
    }

    @Test
    fun testAcquisition_SilhouetteScaleViolation() {
        engine.reset()
        val pose = createMockPose(scaleInvalid = true)
        val result = engine.process(pose, validConfidence, 1L, 1000)
        assertEquals(TrackerState.ACQUISITION, result.getCurrentState())
        assertFalse(result.isLocked)
    }


    @Test
    fun testAcquisition_SuccessAndLock() {
        engine.reset()
        // 5 кадров с движением колена/лодыжки >= 8% от длины торса.
        var last = engine.process(createCyclistPose(frame = 0), validConfidence, 1L, 1000)
        last = engine.process(createCyclistPose(frame = 1), validConfidence, 2L, 1000)
        last = engine.process(createCyclistPose(frame = 2), validConfidence, 3L, 1000)
        last = engine.process(createCyclistPose(frame = 3), validConfidence, 4L, 1000)
        last = engine.process(createCyclistPose(frame = 4), validConfidence, 5L, 1000)
        assertEquals(TrackerState.LOCKED, last.getCurrentState())
        assertTrue(last.isLocked)
    }

    @Test
    fun testRejectsStaticBikeFrame() {
        engine.reset()
        // Валидные пропорции, но цикл замеров слишком статичен:
        // смещение педалей < 8% длины торса — трекер не должен перейти в LOCKED.
        repeat(5) { i ->
            val result = engine.process(createCyclistPose(frame = 0), validConfidence, (i + 1).toLong(), 1000)
            assertEquals(TrackerState.ACQUISITION, result.getCurrentState())
            assertFalse(result.isLocked)
        }
    }

    @Test
    fun testLocked_RigidBoneViolation() {
        engine.reset()
        var stablePose = createCyclistPose(frame = 0)
        engine.process(stablePose, validConfidence, 1L, 1000)
        engine.process(createCyclistPose(frame = 1), validConfidence, 2L, 1000)
        engine.process(createCyclistPose(frame = 2), validConfidence, 3L, 1000)
        engine.process(createCyclistPose(frame = 3), validConfidence, 4L, 1000)
        val initialResult = engine.process(createCyclistPose(frame = 4), validConfidence, 5L, 1000)
        assertEquals(TrackerState.LOCKED, initialResult.getCurrentState())

        val jumpingPose = createMockPose(violatingBoneLength = true)
        val result = engine.process(jumpingPose, validConfidence, 6L, 1000)
        // При невалидном кадре в LOCKED трекер держит grace-frame, но не теряет валидный захват мгновенно.
        assertTrue(result.isLocked)
        assertTrue(result.isGraceFrame)
    }

    @Test
    fun testGracePeriod_Expiration() {
        engine.reset()
        engine.process(createCyclistPose(frame = 0), validConfidence, 1L, 1000)
        engine.process(createCyclistPose(frame = 1), validConfidence, 2L, 1000)
        engine.process(createCyclistPose(frame = 2), validConfidence, 3L, 1000)
        engine.process(createCyclistPose(frame = 3), validConfidence, 4L, 1000)
        val initialResult = engine.process(createCyclistPose(frame = 4), validConfidence, 5L, 1000)
        assertEquals(TrackerState.LOCKED, initialResult.getCurrentState())

        val lostPose = createMockPose(isLost = true)
        val expiredResult = engine.process(lostPose, validConfidence, TimeUnit.MILLISECONDS.toMillis(1000), 1000)
        assertEquals(TrackerState.LOST, expiredResult.getCurrentState())
        assertFalse(expiredResult.isLocked)
    }

    @Test
    fun testRigidBoneCheckRejectsAnkleJump() {
        engine.reset()
        repeat(5) { i ->
            engine.process(createCyclistPose(frame = i), validConfidence, (i + 1).toLong(), 1000)
        }
        val lastValidFrame = createCyclistPose(frame = 4)
        // Лодыжка «вылетела» на переднее колесо: длина голени выросла на ~+50% и более.
        val jumpingPose = lastValidFrame.copy(
            ankle = PointF(lastValidFrame.ankle.x + 150f, lastValidFrame.ankle.y + 60f)
        )
        val result = engine.process(jumpingPose, validConfidence, 6L, 1000)

        assertTrue(result.isLocked)
        assertTrue(result.isGraceFrame)
        assertEquals(TrackerState.LOCKED, result.getCurrentState())
        // Grace period: кадр отбрасывается, но координаты остаются последним валидным скелетом.
        assertEquals(lastValidFrame.ankle.x, result.frame.ankle.x, 0.01f)
        assertEquals(lastValidFrame.ankle.y, result.frame.ankle.y, 0.01f)
    }

    @Test
    fun testGracePeriodExpiresAfter400ms() {
        engine.reset()
        repeat(5) { i ->
            engine.process(createCyclistPose(frame = i), validConfidence, (i + 1).toLong(), 1000)
        }

        // +200 мс после последнего валидного кадра: кадр внутри grace window отбрасывается.
        val graceFrame = engine.process(createMockPose(isLost = true), validConfidence, 205L, 1000)
        assertTrue(graceFrame.isGraceFrame)
        assertTrue(graceFrame.isLocked)
        assertEquals(TrackerState.LOCKED, graceFrame.getCurrentState())

        // +450 мс: grace period истёк — трекер теряет захват и возвращается в ACQUISITION.
        val expiredFrame = engine.process(createMockPose(isLost = true), validConfidence, 455L, 1000)
        assertEquals(TrackerState.LOST, expiredFrame.getCurrentState())
        assertFalse(expiredFrame.isLocked)

        val reacquired = engine.process(createCyclistPose(frame = 0), validConfidence, 1000L, 1000)
        assertEquals(TrackerState.ACQUISITION, reacquired.getCurrentState())
        assertFalse(reacquired.isLocked)
    }

    @Test
    fun testHandOrArmRejected() {
        engine.reset()
        // Поза "рука перед монитором" без головы: прямая линия, плохие пропорции/углы.
        val armPose = FramePose(
            timestampMs = 1L,
            shoulder = mockPoint(100f, 100f), // пальцы
            elbow = mockPoint(100f, 170f),
            wrist = mockPoint(100f, 210f),
            hip = mockPoint(100f, 140f),      // запястье
            knee = mockPoint(100f, 260f),     // предплечье
            ankle = mockPoint(100f, 380f),    // локоть
            head = null
        )

        repeat(6) { i ->
            val result = engine.process(armPose, validConfidence, (i + 1).toLong(), 1000)
            assertNotEquals(TrackerState.LOCKED, result.getCurrentState())
            assertFalse(result.isLocked)
        }
    }

    @Test
    fun testRejectsHandOrArmWithoutHead() {
        engine.reset()
        // Имитация «руки перед монитором»: нет головы над плечом, нарушены пропорции бедро/торс.
        val armPose = FramePose(
            timestampMs = 1L,
            shoulder = mockPoint(100f, 100f), // пальцы
            elbow = mockPoint(100f, 170f),
            wrist = mockPoint(100f, 210f),
            hip = mockPoint(100f, 140f),      // запястье
            knee = mockPoint(100f, 260f),     // предплечье
            ankle = mockPoint(100f, 380f),    // локоть
            head = null
        )

        repeat(6) { i ->
            val result = engine.process(armPose.copy(timestampMs = (i + 1).toLong()), validConfidence, (i + 1).toLong(), 1000)
            assertEquals(TrackerState.ACQUISITION, result.getCurrentState())
            assertFalse(result.isLocked)
        }
    }

    @Test
    fun testCycleDetector_BasicFunctionality() {
        val detector = CycleDetector()
        val samplePose = createCyclistPose(frame = 0)
        detector.processVideoFrame(samplePose, 100L)
        detector.processLockedFrame(samplePose, 100L)
        val stats = detector.getLiveAngleStats()
        assertNotNull("Should calculate live angle stats", stats)
    }

    @Test
    fun testCadenceCalculationAccuracy() {
        // Синусоидальный цикл педалирования: 4 оборота по 750 мс → 80 об/мин.
        val bdcTimestamps = generateSineBdcTimestamps(periodMs = 750L, cycles = 4)
        val cadenceRpm = CycleDetector().calculateCadenceRpm(bdcTimestamps)
        assertNotNull("Каденс должен вычисляться из синусоидального цикла", cadenceRpm)
        assertEquals(80, cadenceRpm ?: -1)
    }

    @Test
    fun testKopsForwardAndBackwardOffset() {
        val forward = CycleDetector()
        repeat(121) { i ->
            val ts = i * 25L
            forward.addFrame(kopsFrame(ts, shinDx = -52f))
        }
        val forwardMetrics = forward.analyze()
        assertNotNull("Forward KOPS: колено впереди оси педали должно давать положительный ratio", forwardMetrics)
        assertTrue("KOPS должен быть положительным при выносе колена впереди оси педали", forwardMetrics!!.kopsOffsetRatio!! > 0.05f)

        val backward = CycleDetector()
        repeat(121) { i ->
            val ts = i * 25L
            backward.addFrame(kopsFrame(ts, shinDx = 52f))
        }
        val backwardMetrics = backward.analyze()
        assertNotNull("Backward KOPS: колено позади оси педали должно давать отрицательный ratio", backwardMetrics)
        assertTrue("KOPS должен быть отрицательным при смещении колена позади оси педали", backwardMetrics!!.kopsOffsetRatio!! < -0.04f)
    }

    @Test
    fun testLiveAngleStatsReset() {
        val detector = CycleDetector()
        repeat(5) { i ->
            detector.processLockedFrame(createCyclistPose(frame = i).copy(timestampMs = (i + 1) * 100L))
        }
        val stats = detector.getLiveAngleStats()
        assertNotNull("Live stats должны обновляться на LOCKED кадрах до старта записи", stats)
        val jointStats = stats!!
        assertTrue("Live stats должны обновлять ▲ Max и ▼ Min", jointStats.knee.maxDeg > jointStats.knee.minDeg)

        detector.resetLiveStats()
        assertNull("После resetLiveStats live stats должны быть пустыми", detector.getLiveAngleStats())
    }

    @Test
    fun testAutoSideSelectionPrefersCloserRightSide() {
        engine.reset()
        val leftBase = makeCandidate(PoseTrackerEngine.Side.LEFT, avg = 0.90f, z = 0.20f, faces = false, frameOffsetX = -40f)
        val rightBase = makeCandidate(PoseTrackerEngine.Side.RIGHT, avg = 0.95f, z = -0.10f, faces = true, frameOffsetX = 40f)

        var lastState = TrackerState.ACQUISITION
        repeat(6) { i ->
            val l = leftBase.copy(frame = cyclistPoseForSide(frame = i, xOffset = -40f), confidence = validConfidence)
            val r = rightBase.copy(frame = cyclistPoseForSide(frame = i, xOffset = 40f), confidence = validConfidence)
            val result = engine.processAuto(l, r, (i + 1).toLong(), 1000)
            lastState = result.state
        }
        assertEquals(PoseTrackerEngine.Side.RIGHT, engine.lockedSide)
        assertEquals(TrackerState.LOCKED, lastState)
    }

    @Test
    fun testAutoSideSelectionPrefersLeftWhenLeftCloser() {
        engine.reset()
        val leftBase = makeCandidate(PoseTrackerEngine.Side.LEFT, avg = 0.96f, z = -0.10f, faces = true, frameOffsetX = -40f)
        val rightBase = makeCandidate(PoseTrackerEngine.Side.RIGHT, avg = 0.90f, z = 0.20f, faces = false, frameOffsetX = 40f)

        var lastState = TrackerState.ACQUISITION
        repeat(6) { i ->
            val l = leftBase.copy(frame = cyclistPoseForSide(frame = i, xOffset = -40f), confidence = validConfidence)
            val r = rightBase.copy(frame = cyclistPoseForSide(frame = i, xOffset = 40f), confidence = validConfidence)
            val result = engine.processAuto(l, r, (i + 1).toLong(), 1000)
            lastState = result.state
        }
        assertEquals(PoseTrackerEngine.Side.LEFT, engine.lockedSide)
        assertEquals(TrackerState.LOCKED, lastState)
    }

    @Test
    fun testAutoDetectsCloserSide() {
        engine.reset()
        // RIGHT заметен лучше (0.92) и нос правее уха, LEFT слишком слабый (0.55) — трекер должен зацепить RIGHT.
        val rightBase = makeCandidate(PoseTrackerEngine.Side.RIGHT, avg = 0.92f, z = -0.10f, faces = true, frameOffsetX = 40f)
        val leftBase = makeCandidate(PoseTrackerEngine.Side.LEFT, avg = 0.55f, z = 0.20f, faces = false, frameOffsetX = -40f)

        var lastState = TrackerState.ACQUISITION
        repeat(6) { i ->
            val l = leftBase.copy(frame = cyclistPoseForSide(frame = i, xOffset = -40f), confidence = validConfidence)
            val r = rightBase.copy(frame = cyclistPoseForSide(frame = i, xOffset = 40f), confidence = validConfidence)
            val result = engine.processAuto(l, r, (i + 1).toLong(), 1000)
            lastState = result.state
        }
        assertEquals(PoseTrackerEngine.Side.RIGHT, engine.lockedSide)
        assertEquals(TrackerState.LOCKED, lastState)
    }

    private fun makeCandidate(
        side: PoseTrackerEngine.Side,
        avg: Float,
        z: Float,
        faces: Boolean,
        frameOffsetX: Float
    ): PoseTrackerEngine.SideCandidate {
        val frame = cyclistPoseForSide(0, frameOffsetX)
        return PoseTrackerEngine.SideCandidate(side, frame, validConfidence, avg, z, faces)
    }

    private fun cyclistPoseForSide(frame: Int, xOffset: Float): FramePose {
        val p = createCyclistPose(frame)
        fun shift(pt: PointF) = PointF(pt.x + xOffset, pt.y)
        return FramePose(
            timestampMs = p.timestampMs,
            shoulder = shift(p.shoulder),
            elbow = shift(p.elbow),
            wrist = shift(p.wrist),
            hip = shift(p.hip),
            knee = shift(p.knee),
            ankle = shift(p.ankle),
            head = p.head?.let { shift(it) }
        )
    }

    /**
     * Реалистичная поза велосипедиста (вид сбоку) с головой над плечом и
     * анатомически правдоподобными пропорциями/углами.
     */
    private fun createCyclistPose(frame: Int): FramePose {
        val movement = frame * 18f // движение колена/лодыжки для захвата
        val shoulder = mockPoint(400f, 150f)
        val hip = mockPoint(380f, 350f)
        val knee = mockPoint(500f, 500f + movement * 0.15f)
        val ankle = mockPoint(430f + movement, 700f - movement * 0.6f)
        val elbow = mockPoint(460f, 240f)
        val wrist = mockPoint(520f, 220f)
        val head = mockPoint(410f, 60f) // NOSE/ухо: выше плеча

        return FramePose(
            timestampMs = frame.toLong(),
            shoulder = shoulder,
            elbow = elbow,
            wrist = wrist,
            hip = hip,
            knee = knee,
            ankle = ankle,
            head = head
        )
    }

    private fun createMockPose(
        shoulderYBelowHip: Boolean = false,
        scaleInvalid: Boolean = false,
        initialSetup: Boolean = false,
        violatingBoneLength: Boolean = false,
        isLost: Boolean = false
    ): FramePose {
        if (isLost) {
            return FramePose(
                timestampMs = 0L,
                shoulder = PointF(0f, 0f),
                elbow = PointF(0f, 0f),
                wrist = PointF(0f, 0f),
                hip = PointF(0f, 0f),
                knee = PointF(0f, 0f),
                ankle = PointF(0f, 0f),
                head = null
            )
        }

        if (scaleInvalid) {
            // Слишком маленький силуэт по высоте кадра.
            return FramePose(
                timestampMs = 1L,
                shoulder = PointF(500f, 490f),
                elbow = PointF(510f, 500f),
                wrist = PointF(520f, 510f),
                hip = PointF(500f, 520f),
                knee = PointF(510f, 540f),
                ankle = PointF(500f, 560f),
                head = PointF(500f, 470f)
            )
        }

        val base = createCyclistPose(frame = initialSetupCounter)
        initialSetupCounter++
        if (shoulderYBelowHip) {
            return base.copy(shoulder = PointF(400f, 450f), head = PointF(410f, 470f))
        }
        if (violatingBoneLength) {
            // Резкий скачок длины ноги/положения колена (имитация перескока на раму).
            return base.copy(knee = PointF(700f, 520f), ankle = PointF(800f, 700f))
        }
        return base
    }

    @Test
    fun testCadenceCalculation_750MsIntervals() {
        val detector = CycleDetector()
        // Три полных оборота по 750 мс → 60 000 / 750 = 80 об/мин.
        assertEquals(80, detector.calculateCadenceRpm(listOf(0L, 750L, 1500L, 2250L)) ?: -1)
        // Слишком быстрые и слишком медленные интервалы отбрасываются.
        assertNull(detector.calculateCadenceRpm(listOf(0L, 300L, 600L)))
        assertNull(detector.calculateCadenceRpm(listOf(0L, 3000L, 6000L)))
        assertNull(detector.calculateCadenceRpm(listOf(0L)))
    }

    @Test
    fun testKopsRecommendation_SeatBackWhenKneeTooFarForward() {
        val profile = RiderBikeProfile(
            heightMm = 1800,
            inseamMm = 900,
            flexibility = FlexibilityLevel.MEDIUM,
            bikeType = BikeType.ROAD,
            crankLengthMm = 172.5,
            frameStackMm = 550,
            frameReachMm = 395,
            stemLengthMm = 100,
            spacersHeightMm = 20
        )
        val metrics = CycleMetrics(
            avgKneeBdc = 145f,
            avgHipTdc = 95f,
            avgShoulder = 45f,
            avgElbow = 90f,
            avgTorso = 48f,
            pelvicRockingRatio = 0.01f,
            bestBdcFrame = null,
            bestTdcFrame = null,
            cadenceRpm = 80,
            kopsOffsetRatio = 0.10f
        )

        val rec = BikeFitAdvisor.evaluate(metrics, profile)
            .first { it.title == "Сдвиг седла (KOPS)" }
        assertEquals("мм", rec.displayUnit)
        assertTrue(rec.advice.contains("назад"))
        // Нормальный каденс не добавляет предупреждение к высоте седла.
        assertFalse(BikeFitAdvisor.evaluate(metrics, profile).first().advice.contains("Каденс"))

        val lowCadence = BikeFitAdvisor.evaluate(metrics.copy(cadenceRpm = 55), profile)
        assertTrue(lowCadence.first().advice.contains("ниже 65"))
    }

    @Test
    fun testKopsAdvisorRecommendations() {
        val profile = RiderBikeProfile(
            heightMm = 1800,
            inseamMm = 900,
            flexibility = FlexibilityLevel.MEDIUM,
            bikeType = BikeType.ROAD,
            crankLengthMm = 172.5,
            frameStackMm = 550,
            frameReachMm = 395,
            stemLengthMm = 100,
            spacersHeightMm = 20
        )
        val metrics = CycleMetrics(
            avgKneeBdc = 145f,
            avgHipTdc = 95f,
            avgShoulder = 45f,
            avgElbow = 90f,
            avgTorso = 48f,
            pelvicRockingRatio = 0.01f,
            bestBdcFrame = null,
            bestTdcFrame = null,
            cadenceRpm = 80,
            kopsOffsetRatio = 0f
        )

        // Колено позади оси педали → сдвиг седла вперёд.
        val forwardMetrics = metrics.copy(kopsOffsetRatio = -0.08f)
        val forwardRec = BikeFitAdvisor.evaluate(forwardMetrics, profile)
            .first { it.title == "Сдвиг седла (KOPS)" }
        assertEquals("мм", forwardRec.displayUnit)
        assertTrue(forwardRec.advice.contains("вперёд"))

        // Колено впереди оси педали → сдвиг седла назад.
        val backwardMetrics = metrics.copy(kopsOffsetRatio = 0.12f)
        val backwardRec = BikeFitAdvisor.evaluate(backwardMetrics, profile)
            .first { it.title == "Сдвиг седла (KOPS)" }
        assertTrue(backwardRec.advice.contains("назад"))
        assertEquals("мм", backwardRec.displayUnit)
    }

    @Test
    fun testFull3dSessionHasThreeSteps() {
        // Полный 3D-замер: строго 3 шага — Бок -> Спереди -> Сзади.
        assertEquals(3, CameraAngle.FULL_FIT.size)
        assertEquals(CameraAngle.RIGHT_SIDE, CameraAngle.FULL_FIT[0])
        assertEquals(CameraAngle.FRONT, CameraAngle.FULL_FIT[1])
        assertEquals(CameraAngle.REAR, CameraAngle.FULL_FIT[2])

        // После всех трёх шагов формируется отчёт по сессии всех ракурсов.
        val session = MultiAngleSession(
            right = CycleMetrics(
                avgKneeBdc = 145f,
                avgHipTdc = 95f,
                avgShoulder = 45f,
                avgElbow = 90f,
                avgTorso = 48f,
                pelvicRockingRatio = 0.01f,
                bestBdcFrame = null,
                bestTdcFrame = null,
                cadenceRpm = 80,
                kopsOffsetRatio = 0.05f
            ),
            front = FrontRearMetrics(
                leftKneeLateralDeviationRatio = 0.05f,
                rightKneeLateralDeviationRatio = 0.05f,
                pelvicTiltAmplitudeDeg = 2f,
                pelvisWidthPx = 120f
            ),
            rear = FrontRearMetrics(
                leftKneeLateralDeviationRatio = 0.05f,
                rightKneeLateralDeviationRatio = 0.05f,
                pelvicTiltAmplitudeDeg = 2f,
                pelvisWidthPx = 120f
            )
        )
        val recommendations = BikeFitAdvisor.evaluate(session, profileForFullFitTest())
        assertTrue(recommendations.isNotEmpty())
    }

    private fun profileForFullFitTest() = RiderBikeProfile(
        heightMm = 1800,
        inseamMm = 900,
        flexibility = FlexibilityLevel.MEDIUM,
        bikeType = BikeType.ROAD,
        crankLengthMm = 172.5,
        frameStackMm = 550,
        frameReachMm = 395,
        stemLengthMm = 100,
        spacersHeightMm = 20
    )

    /** Генерирует метки нижних мёртвых точек (пики синуса) для цикла длительностью periodMs. */
    private fun generateSineBdcTimestamps(periodMs: Long, cycles: Int): List<Long> {
        val timestamps = mutableListOf<Long>()
        for (cycle in 0 until cycles) {
            val cycleStart = cycle * periodMs
            var bestMs = cycleStart
            var bestAngle = -1e9
            var t = cycleStart
            while (t < cycleStart + periodMs) {
                val angle = 90.0 + 40.0 * sin(2.0 * PI * t / periodMs)
                if (angle > bestAngle) {
                    bestAngle = angle
                    bestMs = t
                }
                t += 10L
            }
            if (timestamps.isEmpty() || bestMs - timestamps.last() >= 350L) timestamps.add(bestMs)
        }
        return timestamps
    }

    /** Синусоидальный кадр педалирования: колено скользит по кругу с длиной голени shinDx/vy. */
    private fun kopsFrame(timestampMs: Long, shinDx: Float): FramePose {
        val periodMs = 750L
        val theta = 170.0 - 80.0 * sin(2.0 * PI * timestampMs / periodMs)
        val vy = sqrt(174.0 * 174.0 - shinDx * shinDx)
        val cosTheta = cos(theta)
        val sinTheta = sin(theta)
        val uX = -156.0 * (cosTheta * shinDx - sinTheta * vy) / 174.0
        val uY = -156.0 * (cosTheta * vy + sinTheta * shinDx) / 174.0
        val hip = PointF(380f, 400f)
        val shoulder = PointF(400f, 220f)
        val knee = PointF(hip.x + uX.toFloat(), hip.y + uY.toFloat())
        val ankle = PointF(knee.x + shinDx, knee.y + vy.toFloat())
        return FramePose(
            timestampMs = timestampMs,
            shoulder = shoulder,
            elbow = PointF(460f, 300f),
            wrist = PointF(520f, 280f),
            hip = hip,
            knee = knee,
            ankle = ankle,
            head = PointF(410f, 120f)
        )
    }

    @Test
    fun testHandlebarFalseCaptureRejected() {
        engine.reset()
        // Маленький "силуэт" руля (0.38 высоты), без парного таза (coreTorsoCount=1),
        // мелкая дрожь лодыжки ±1% от торса -> не должно быть LOCKED.
        val torso = 120f
        repeat(8) { i ->
            val jitter = if (i % 2 == 0) torso * 0.01f else -torso * 0.01f
            val frame = FramePose(
                timestampMs = (i + 1).toLong(),
                shoulder = mockPoint(300f, 300f),
                elbow = mockPoint(340f, 360f),
                wrist = mockPoint(360f, 420f),
                hip = mockPoint(320f, 420f),
                knee = mockPoint(330f, 560f),
                ankle = mockPoint(340f, 680f + jitter), // silhouette 380px = 0.38 of 1000
                head = mockPoint(305f, 260f)
            )
            val result = engine.process(
                frame = frame,
                confidence = validConfidence,
                timestampMs = (i + 1).toLong(),
                imageHeight = 1000,
                cameraAngle = CameraAngle.RIGHT_SIDE,
                coreTorsoCount = 1
            )
            assertNotEquals("Handlebar-like frame must not lock", TrackerState.LOCKED, result.getCurrentState())
            assertFalse(result.isLocked)
        }
    }

    @Test
    fun testFrontAngleLocksWithBothLegs() {
        engine.reset()
        var last: com.bikefit.ai.domain.analysis.TrackedSidePose? = null
        repeat(6) { i ->
            val frame = createFrontRearPose(
                timestampMs = (i + 1) * 100L,
                shoulderY = 180f,
                hipY = 380f,
                kneeY = 560f,
                ankleY = 760f + i * 4f, // vertical range >= 8% torso
                ankleSpread = 90f,
                kneeAngleDeg = 176f
            )
            last = engine.processFrontRear(
                frame = frame,
                confidence = frontRearConfidence(nose = 0.95f, ear = 0.1f),
                timestampMs = (i + 1) * 100L,
                imageHeight = 1000,
                cameraAngle = CameraAngle.FRONT
            )
        }
        assertNotNull(last)
        assertEquals(TrackerState.LOCKED, last!!.getCurrentState())
        assertTrue(last.isLocked)
        assertNotNull(last.frontRearFrame)
        assertNotNull(last.frontRearFrame!!.leftKnee)
        assertNotNull(last.frontRearFrame!!.rightKnee)
    }

    @Test
    fun testRearAngleLocksWithoutNose() {
        engine.reset()
        var last: com.bikefit.ai.domain.analysis.TrackedSidePose? = null
        repeat(6) { i ->
            val frame = createFrontRearPose(
                timestampMs = (i + 1) * 100L,
                shoulderY = 180f,
                hipY = 380f,
                kneeY = 560f,
                ankleY = 760f + i * 4f,
                ankleSpread = 90f,
                kneeAngleDeg = 175f
            )
            last = engine.processFrontRear(
                frame = frame,
                confidence = frontRearConfidence(nose = 0.0f, ear = 0.2f),
                timestampMs = (i + 1) * 100L,
                imageHeight = 1000,
                cameraAngle = CameraAngle.REAR
            )
        }
        assertNotNull(last)
        assertEquals(TrackerState.LOCKED, last!!.getCurrentState())
        assertTrue(last.isLocked)
        assertNotNull(last.frontRearFrame)
    }

    @Test
    fun testSideNormalPedalingNoRegression() {
        engine.reset()
        var last = engine.process(createCyclistPose(frame = 0), validConfidence, 1L, 1000, CameraAngle.RIGHT_SIDE)
        last = engine.process(createCyclistPose(frame = 1), validConfidence, 2L, 1000, CameraAngle.RIGHT_SIDE)
        last = engine.process(createCyclistPose(frame = 2), validConfidence, 3L, 1000, CameraAngle.RIGHT_SIDE)
        last = engine.process(createCyclistPose(frame = 3), validConfidence, 4L, 1000, CameraAngle.RIGHT_SIDE)
        last = engine.process(createCyclistPose(frame = 4), validConfidence, 5L, 1000, CameraAngle.RIGHT_SIDE)
        assertEquals(TrackerState.LOCKED, last.getCurrentState())
        assertTrue(last.isLocked)

        val detector = CycleDetector()
        repeat(121) { i ->
            val ts = i * 25L
            detector.addFrame(kopsFrame(ts, shinDx = -52f))
        }
        val metrics = detector.analyze()
        assertNotNull(metrics)
        assertTrue((metrics?.avgKneeBdc ?: 0f) > 100f)
        assertNotNull(metrics?.kopsOffsetRatio)
    }

    private fun frontRearConfidence(nose: Float, ear: Float): PoseTrackerEngine.FrontRearConfidence {
        return PoseTrackerEngine.FrontRearConfidence(
            leftShoulder = 0.95f,
            rightShoulder = 0.95f,
            leftHip = 0.95f,
            rightHip = 0.95f,
            leftKnee = 0.95f,
            rightKnee = 0.95f,
            leftAnkle = 0.95f,
            rightAnkle = 0.95f,
            nose = nose,
            ear = ear,
            headY = 60f
        )
    }

    private fun createFrontRearPose(
        timestampMs: Long,
        shoulderY: Float,
        hipY: Float,
        kneeY: Float,
        ankleY: Float,
        ankleSpread: Float,
        kneeAngleDeg: Float
    ): com.bikefit.ai.domain.analysis.FrontRearPose {
        val centerX = 360f
        val shoulderHalf = 110f
        val hipHalf = 90f
        val leftShoulder = mockPoint(centerX - shoulderHalf, shoulderY)
        val rightShoulder = mockPoint(centerX + shoulderHalf, shoulderY)
        val leftHip = mockPoint(centerX - hipHalf, hipY)
        val rightHip = mockPoint(centerX + hipHalf, hipY)
        // For a near-straight leg in front view, knee is slightly inward and above ankle.
        val kneeInset = 8f
        val leftKnee = mockPoint(centerX - hipHalf + kneeInset, kneeY)
        val rightKnee = mockPoint(centerX + hipHalf - kneeInset, kneeY)
        val leftAnkle = mockPoint(centerX - ankleSpread, ankleY)
        val rightAnkle = mockPoint(centerX + ankleSpread, ankleY)
        return com.bikefit.ai.domain.analysis.FrontRearPose(
            timestampMs = timestampMs,
            leftShoulder = leftShoulder,
            rightShoulder = rightShoulder,
            leftHip = leftHip,
            rightHip = rightHip,
            leftKnee = leftKnee,
            rightKnee = rightKnee,
            leftAnkle = leftAnkle,
            rightAnkle = rightAnkle,
            leftHeel = null,
            rightHeel = null
        )
    }

    private var initialSetupCounter = 0
}










