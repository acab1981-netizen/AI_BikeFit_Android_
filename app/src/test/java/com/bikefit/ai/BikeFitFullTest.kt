package com.bikefit.ai

import android.graphics.PointF
import com.bikefit.ai.domain.advisor.BikeFitAdvisor
import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.FlexibilityLevel
import com.bikefit.ai.domain.advisor.RiderBikeProfile
import com.bikefit.ai.domain.analysis.CycleDetector
import com.bikefit.ai.domain.analysis.CycleMetrics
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
    fun testCycleDetector_BasicFunctionality() {
        val detector = CycleDetector()
        val samplePose = createCyclistPose(frame = 0)
        detector.processVideoFrame(samplePose, 100L)
        detector.processLockedFrame(samplePose, 100L)
        val stats = detector.getLiveAngleStats()
        assertNotNull("Should calculate live angle stats", stats)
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
        val shoulder = mockPoint(400f, 220f)
        val hip = mockPoint(380f, 400f)
        val knee = mockPoint(500f, 500f + movement * 0.2f)
        val ankle = mockPoint(430f + movement, 660f)
        val elbow = mockPoint(460f, 300f)
        val wrist = mockPoint(520f, 280f)
        val head = mockPoint(410f, 120f) // NOSE/ухо: выше плеча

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

    private var initialSetupCounter = 0
}
