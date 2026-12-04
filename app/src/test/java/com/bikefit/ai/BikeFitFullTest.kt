package com.bikefit.ai

import android.graphics.PointF
import com.bikefit.ai.camera.PoseLandmarkExtractor
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.CycleDetector
import com.bikefit.ai.domain.analysis.CycleMetrics
import com.bikefit.ai.domain.analysis.FramePose
import com.bikefit.ai.domain.analysis.FrontRearMetrics
import com.bikefit.ai.domain.advisor.BikeFitAdvisor
import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.FlexibilityLevel
import com.bikefit.ai.domain.advisor.MultiAngleSession
import com.bikefit.ai.domain.advisor.RiderBikeProfile
import com.bikefit.ai.domain.advisor.Status
import com.google.mlkit.vision.mediapipe.pose.PoseHolder
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseLandmark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * Комплект JVM-юнит-тестов (JUnit4) на ключевые алгоритмы BikeFit:
 * валидация позы, детектор цикла и мультиракурсный советник.
 *
 * ML Kit не позволяет собрать Pose "из коробки" в JVM, поэтому тесты создают
 * Pose через внутренний PoseHolder (только рефлексия). PointF для JVM
 * подменяется минимальной реализацией в android/graphics/PointF.java.
 */
class BikeFitFullTest {

    // ------------------------------------------------------------------
    // 1. Геометрический фильтр PoseLandmarkExtractor
    // ------------------------------------------------------------------

    @Test
    fun handLikePose_isRejectedBySideGeometryFilter() {
        // Все опорные точки сгруппированы в 45 px = 4.5% высоты кадра (имитация кисти).
        val pose = sidePose(shoulderY = 400f, hipY = 415f, kneeY = 430f, ankleY = 445f)

        val result = PoseLandmarkExtractor(CameraAngle.RIGHT_SIDE)
            .extract(pose, timestampMs = 0L, imageWidth = 1000, imageHeight = 1000)

        assertNull("Кисть/предмет не должен признаваться человеком в полный рост", result)
    }

    @Test
    fun fullBodyPose_isAcceptedBySideGeometryFilter() {
        // Размах 700 px = 70% кадра, сегменты по 200 px, вероятность точек 0.9.
        val pose = sidePose(shoulderY = 200f, hipY = 500f, kneeY = 700f, ankleY = 900f)

        val result = PoseLandmarkExtractor(CameraAngle.RIGHT_SIDE)
            .extract(pose, timestampMs = 123L, imageWidth = 1000, imageHeight = 1000)

        assertNotNull("Нормальная поза в полный рост должна приниматься", result)
        assertTrue(result is AnglePose.Side)
        assertEquals(900f, (result as AnglePose.Side).frame.ankle.y, 0.001f)
    }

    @Test
    fun handLikePose_isRejectedByFrontRearGeometryFilter() {
        val pose = buildPose(
            Landmark(PoseLandmark.NOSE, 200f, 100f),
            Landmark(PoseLandmark.LEFT_HIP, 200f, 400f),
            Landmark(PoseLandmark.RIGHT_HIP, 240f, 400f),
            Landmark(PoseLandmark.LEFT_ANKLE, 200f, 420f),
            Landmark(PoseLandmark.RIGHT_ANKLE, 240f, 420f)
        )

        val result = PoseLandmarkExtractor(CameraAngle.FRONT)
            .extract(pose, timestampMs = 0L, imageWidth = 1000, imageHeight = 1000)

        assertNull("Компактный силуэт shouldn't pass front/rear фильтр", result)
    }

    // ------------------------------------------------------------------
    // 2. Независимость от FPS и устойчивость к выбросам (CycleDetector)
    // ------------------------------------------------------------------

    @Test
    fun cycleDetector_worksAt15Fps_andCutsSingleOutlierByPercentiles() {
        val detector = CycleDetector()
        val outlierIndex = 15

        // 30 кадров с шагом 66 мс, период цикла — 10 кадров (90 об/мин при 15 FPS).
        for (i in 0 until 30) {
            val phase = 2.0 * PI * i / 10.0
            val wave = sin(phase).toFloat()
            detector.addFrame(
                FramePose(
                    timestampMs = i * 66L,
                    shoulder = PointF(200f, 100f),
                    elbow = PointF(260f, 160f),
                    wrist = PointF(310f, 210f),
                    hip = PointF(200f, if (i == outlierIndex) 5000f else 300f + 4f * wave),
                    knee = PointF(200f, 400f + 10f * wave),
                    ankle = PointF(200f, 500f + 40f * wave)
                )
            )
        }

        val metrics = detector.analyze()

        assertNotNull("При 30 корректных кадрах analyze() не должен возвращать null", metrics)
        assertNotNull(metrics!!.bestBdcFrame)
        assertNotNull(metrics.bestTdcFrame)
        assertTrue(
            "Раскачка таза после отсечения выброса должна быть в норме (< 4.5%), получено ${metrics.pelvicRockingRatio}",
            metrics.pelvicRockingRatio >= 0f && metrics.pelvicRockingRatio < 0.045f
        )
    }

    @Test
    fun cycleDetector_rejectsStaticChairWithClearReason() {
        val detector = CycleDetector()
        // 20 кадров неподвижного предмета: стопа всё время в одной точке.
        repeat(20) { i ->
            detector.addFrame(
                FramePose(
                    timestampMs = i * 66L,
                    shoulder = PointF(200f, 100f),
                    elbow = PointF(260f, 160f),
                    wrist = PointF(310f, 210f),
                    hip = PointF(200f, 300f),
                    knee = PointF(200f, 400f),
                    ankle = PointF(200f, 500f)
                )
            )
        }

        assertNull(detector.analyze())
        assertEquals(
            "Движение педалей не обнаружено — крутите педали во время замера",
            detector.failureReason
        )
    }

    // ------------------------------------------------------------------
    // 3. Мультиракурсная оценка и асимметрия (BikeFitAdvisor)
    // ------------------------------------------------------------------

    @Test
    fun advisor_detectsAsymmetry_andSuggestsShimUnderShorterLeftLeg() {
        val session = MultiAngleSession(
            right = metrics(kneeBdc = 148f),
            left = metrics(kneeBdc = 142f)
        )

        val card = BikeFitAdvisor.evaluate(session, testProfile)
            .firstOrNull { it.title == "Асимметрия разгибания ног" }

        assertNotNull("Карточка асимметрии должна присутствовать", card)
        assertTrue("Совет должен содержать шим: ${card!!.advice}", card.advice.contains("шим", ignoreCase = true))
        assertTrue(
            "Шим должен подкладываться под левую (более согнутую) ногу: ${card.advice}",
            card.advice.contains("под левую ногу", ignoreCase = true)
        )
    }

    @Test
    fun advisor_detectsValgusFromFrontView() {
        // 18% от ширины таза > порога 12%.
        val front = FrontRearMetrics(
            leftKneeLateralDeviationRatio = 0.18f,
            rightKneeLateralDeviationRatio = 0f,
            pelvicTiltAmplitudeDeg = 0f,
            pelvisWidthPx = 100f
        )

        val card = BikeFitAdvisor.evaluate(MultiAngleSession(front = front), testProfile)
            .firstOrNull { it.title == "Траектория коленей (Вальгус)" }

        assertNotNull("Вальгус должен быть обнаружен по фронтальному ракурсу", card)
    }

    @Test
    fun advisor_marksRearPelvicTiltAsCritical() {
        val rear = FrontRearMetrics(
            leftKneeLateralDeviationRatio = 0f,
            rightKneeLateralDeviationRatio = 0f,
            pelvicTiltAmplitudeDeg = 7f,
            pelvisWidthPx = 100f
        )

        val card = BikeFitAdvisor.evaluate(MultiAngleSession(rear = rear), testProfile)
            .firstOrNull { it.title == "Перекос / раскачка таза (вид сзади)" }

        assertNotNull("Перекос таза 7° должен быть обнаружен сзади", card)
        assertEquals(Status.CRITICAL, card!!.status)
    }

    @Test
    fun extractor_rejectsVisibleLeftSideWhenRightIsSelected() {
        // Левый бок ближе к камере (z меньше) и увереннее распознан.
        val pose = buildPose(
            Landmark(PoseLandmark.NOSE, 200f, 100f),
            Landmark(PoseLandmark.LEFT_SHOULDER, 200f, 200f, 0.9f),
            Landmark(PoseLandmark.LEFT_HIP, 200f, 500f, 0.9f, z = -0.5f),
            Landmark(PoseLandmark.LEFT_KNEE, 200f, 700f, 0.9f),
            Landmark(PoseLandmark.LEFT_ANKLE, 200f, 900f, 0.9f),
            Landmark(PoseLandmark.RIGHT_HIP, 230f, 500f, 0.3f, z = 0.5f)
        )

        val result = PoseLandmarkExtractor(CameraAngle.RIGHT_SIDE)
            .extractWithHint(pose, 0L, 1000, 1000)

        assertNull("Перекрытую правую ногу рисовать не нужно", result.pose)
        assertEquals("В кадре левый бок — переключитесь на «2. Лево»", result.wrongSideHint)
    }

    @Test
    fun extractor_rejectsVisibleRightSideWhenLeftIsSelected() {
        val pose = buildPose(
            Landmark(PoseLandmark.NOSE, 200f, 100f),
            Landmark(PoseLandmark.RIGHT_SHOULDER, 200f, 200f, 0.9f),
            Landmark(PoseLandmark.RIGHT_HIP, 200f, 500f, 0.9f, z = -0.5f),
            Landmark(PoseLandmark.RIGHT_KNEE, 200f, 700f, 0.9f),
            Landmark(PoseLandmark.RIGHT_ANKLE, 200f, 900f, 0.9f),
            Landmark(PoseLandmark.LEFT_HIP, 170f, 500f, 0.3f, z = 0.5f)
        )

        val result = PoseLandmarkExtractor(CameraAngle.LEFT_SIDE)
            .extractWithHint(pose, 0L, 1000, 1000)

        assertNull(result.pose)
        assertEquals("В кадре правый бок — переключитесь на «1. Право»", result.wrongSideHint)
    }

    // ------------------------------------------------------------------
    // Вспомогательные методы
    // ------------------------------------------------------------------

    private val testProfile = RiderBikeProfile(
        heightMm = 1750,
        inseamMm = 820,
        flexibility = FlexibilityLevel.MEDIUM,
        bikeType = BikeType.ROAD,
        crankLengthMm = 170.0,
        frameStackMm = 550,
        frameReachMm = 390,
        stemLengthMm = 100,
        spacersHeightMm = 25
    )

    private fun metrics(kneeBdc: Float) = CycleMetrics(
        avgKneeBdc = kneeBdc,
        avgHipTdc = 80f,
        avgShoulder = 88f,
        avgElbow = 120f,
        avgTorso = 40f,
        pelvicRockingRatio = 0.01f,
        bestBdcFrame = null,
        bestTdcFrame = null
    )

    private data class Landmark(
        val index: Int,
        val x: Float,
        val y: Float,
        val likelihood: Float = 0.95f,
        val z: Float = 0f
    )

    private fun sidePose(
        shoulderY: Float,
        hipY: Float,
        kneeY: Float,
        ankleY: Float,
        likelihood: Float = 0.9f
    ): Pose = buildPose(
        Landmark(PoseLandmark.NOSE, 200f, 100f),
        Landmark(PoseLandmark.RIGHT_SHOULDER, 200f, shoulderY, likelihood),
        Landmark(PoseLandmark.RIGHT_ELBOW, 210f, (shoulderY + hipY) / 2f, likelihood),
        Landmark(PoseLandmark.RIGHT_WRIST, 220f, hipY, likelihood),
        Landmark(PoseLandmark.RIGHT_HIP, 200f, hipY, likelihood),
        Landmark(PoseLandmark.RIGHT_KNEE, 200f, kneeY, likelihood),
        Landmark(PoseLandmark.RIGHT_ANKLE, 200f, ankleY, likelihood)
    )

    /**
     * Собирает настоящий ML Kit Pose из заданных точек без запуска камеры.
     * Класс Pose публично создаётся только из PoseHolder, поэтому контейнер
     * создаётся через Unsafe (доступ к нему — тоже через рефлексию, без
     * compile-time зависимости от jdk.internal). Нативных библиотек не нужно.
     */
    private fun buildPose(vararg landmarks: Landmark): Pose {
        val byIndex = landmarks.associateBy { it.index }
        val lmClass = Class.forName(
            "com.google.mlkit.vision.mediapipe.pose.PoseHolder\$PoseLandmarkHolder"
        )
        val lmCtor = lmClass.getDeclaredConstructor(
            Int::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType
        ).apply { isAccessible = true }

        // (index, x, y, z, inFrameLikelihood); индекс = позиция в списке.
        val holders = (0 until 33).map { index ->
            val lm = byIndex[index]
            lmCtor.newInstance(index, lm?.x ?: 0f, lm?.y ?: 0f, lm?.z ?: 0f, lm?.likelihood ?: 0f)
        }

        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe")
            .apply { isAccessible = true }.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val objectFieldOffset = unsafeClass.getMethod("objectFieldOffset", java.lang.reflect.Field::class.java)
        val putObject = unsafeClass.getMethod(
            "putObject", Any::class.java, Long::class.javaPrimitiveType, Any::class.java
        )

        val holder = allocateInstance(unsafe, PoseHolder::class.java) as PoseHolder
        val field = PoseHolder::class.java.getDeclaredField("zza")
        putObject(unsafe, holder, objectFieldOffset(unsafe, field), holders)
        return Pose(holder, null)
    }
}
