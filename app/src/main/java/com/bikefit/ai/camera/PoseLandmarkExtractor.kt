package com.bikefit.ai.camera

import android.graphics.PointF
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.FramePose
import com.bikefit.ai.domain.analysis.FrontRearPose
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseLandmark
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Извлекает точки позы под конкретный ракурс съёмки.
 * Сторона выбирается явно — больше не опираемся на likelihood/Z «по умолчанию».
 *
 * Жёсткая валидация: высокая достоверность опорных точек, наличие головы
 * и геометрический фильтр (отсекает кисти, руку и «фантомные» силуэты).
 * Дополнительно отсекается кадр, где видна противоположная сторона тела:
 * рисовать перекрытые рамой суставы бессмысленно — нужно переключить чип.
 */
class PoseLandmarkExtractor(
    angle: CameraAngle,
    /** Порог достоверности точек. Для сжатого видео используем 0.60f. */
    private val minLandmarkLikelihood: Float = MIN_LANDMARK_LIKELIHOOD
) {

    /** Смена ракурса без пересоздания камеры и закрытия ML Kit-детекторов. */
    @Volatile
    private var selectedAngle: CameraAngle = angle
    @Volatile
    var autoDetectSide: Boolean = false

    fun updateAngle(newAngle: CameraAngle) {
        selectedAngle = newAngle
    }

    data class ExtractionResult(
        val pose: AnglePose?,
        val wrongSideHint: String? = null
    )

    /** Обратная совместимость: обычный вызов возвращает только позу. */
    fun extract(
        pose: Pose,
        timestampMs: Long,
        imageWidth: Int = 0,
        imageHeight: Int = 0
    ): AnglePose? = extractWithHint(pose, timestampMs, imageWidth, imageHeight).pose

    /**
     * Извлечение с подсказкой о неверно выбранной стороне.
     * Если виден левый бок при выбранном «Право» (или наоборот), кадр
     * считаем невалидным и возвращаем понятную подсказку для UI.
     */
    fun extractWithHint(
        pose: Pose,
        timestampMs: Long,
        imageWidth: Int = 0,
        imageHeight: Int = 0
    ): ExtractionResult {
        if (!autoDetectSide &&
            (selectedAngle == CameraAngle.RIGHT_SIDE || selectedAngle == CameraAngle.LEFT_SIDE)
        ) {
            val hint = wrongSideHint(pose)
            if (hint != null) return ExtractionResult(null, hint)
        }
        val extracted = when (selectedAngle) {
            CameraAngle.RIGHT_SIDE, CameraAngle.LEFT_SIDE ->
                extractSide(pose, timestampMs, imageWidth, imageHeight)?.let { AnglePose.Side(it) }
            CameraAngle.FRONT, CameraAngle.REAR ->
                extractFrontRear(pose, timestampMs, imageWidth, imageHeight)?.let { AnglePose.FrontRear(it) }
        }
        return ExtractionResult(extracted, null)
    }

    /**
     * Строгий признак человека в полный рост для предварительного фильтра:
     * голова + обе ноги одновременно с высокой достоверностью.
     * Используется, когда object detection не смог подтвердить класс PERSON.
     */
    fun hasFullBodyPerson(pose: Pose): Boolean = FULL_BODY_LANDMARKS.all { index ->
        val landmark = pose.getPoseLandmark(index) ?: return false
        landmark.inFrameLikelihood > FULL_BODY_MIN_LIKELIHOOD
    }

    private fun point(pose: Pose, landmark: Int): PointF? {
        val found = pose.getPoseLandmark(landmark) ?: return null
        if (found.inFrameLikelihood < minLandmarkLikelihood) return null
        val p = found.position
        return if (p.x.isNaN() || p.y.isNaN()) null else p
    }

    /** Голова обязательна: нос ИЛИ любое ухо с уверенностью выше порога. */
    private fun hasHead(pose: Pose): Boolean {
        val threshold = minOf(HEAD_LIKELIHOOD, minLandmarkLikelihood)
        val nose = pose.getPoseLandmark(PoseLandmark.NOSE)?.inFrameLikelihood ?: 0f
        val leftEar = pose.getPoseLandmark(PoseLandmark.LEFT_EAR)?.inFrameLikelihood ?: 0f
        val rightEar = pose.getPoseLandmark(PoseLandmark.RIGHT_EAR)?.inFrameLikelihood ?: 0f
        return nose >= threshold || leftEar >= threshold || rightEar >= threshold
    }

    /**
     * Меньшее значение z означает более дальнюю сторону (по условию задачи).
     * Подсказку выдаём только когда глубина И достоверность одновременно
     * указывают на противоположный бок — единичный шум так не пройдёт.
     */
    private fun wrongSideHint(pose: Pose): String? {
        val leftHip = pose.getPoseLandmark(PoseLandmark.LEFT_HIP) ?: return null
        val rightHip = pose.getPoseLandmark(PoseLandmark.RIGHT_HIP) ?: return null
        val leftZ = leftHip.position3D.z
        val rightZ = rightHip.position3D.z
        if (leftZ.isNaN() || rightZ.isNaN()) return null
        val leftConfidence = sideConfidence(pose, left = true)
        val rightConfidence = sideConfidence(pose, left = false)
        return when {
            leftZ < rightZ - SIDE_DEPTH_MARGIN &&
                leftConfidence > rightConfidence &&
                selectedAngle == CameraAngle.RIGHT_SIDE ->
                "В кадре левый бок — переключитесь на «2. Лево»"

            rightZ < leftZ - SIDE_DEPTH_MARGIN &&
                rightConfidence > leftConfidence &&
                selectedAngle == CameraAngle.LEFT_SIDE ->
                "В кадре правый бок — переключитесь на «1. Право»"

            else -> null
        }
    }

    private fun sideConfidence(pose: Pose, left: Boolean): Float {
        val landmarks = if (left) {
            intArrayOf(
                PoseLandmark.LEFT_SHOULDER,
                PoseLandmark.LEFT_HIP,
                PoseLandmark.LEFT_KNEE,
                PoseLandmark.LEFT_ANKLE
            )
        } else {
            intArrayOf(
                PoseLandmark.RIGHT_SHOULDER,
                PoseLandmark.RIGHT_HIP,
                PoseLandmark.RIGHT_KNEE,
                PoseLandmark.RIGHT_ANKLE
            )
        }
        return landmarks.map { pose.getPoseLandmark(it)?.inFrameLikelihood ?: 0f }
            .average().toFloat()
    }

    private fun extractSide(pose: Pose, timestampMs: Long, width: Int, height: Int): FramePose? {
        if (!hasHead(pose)) return null
        val right = selectedAngle == CameraAngle.RIGHT_SIDE
        val shoulder = point(pose, if (right) PoseLandmark.RIGHT_SHOULDER else PoseLandmark.LEFT_SHOULDER)
            ?: return null
        val elbow = point(pose, if (right) PoseLandmark.RIGHT_ELBOW else PoseLandmark.LEFT_ELBOW)
            ?: return null
        val wrist = point(pose, if (right) PoseLandmark.RIGHT_WRIST else PoseLandmark.LEFT_WRIST)
            ?: return null
        val hip = point(pose, if (right) PoseLandmark.RIGHT_HIP else PoseLandmark.LEFT_HIP)
            ?: return null
        val knee = point(pose, if (right) PoseLandmark.RIGHT_KNEE else PoseLandmark.LEFT_KNEE)
            ?: return null
        val ankle = point(pose, if (right) PoseLandmark.RIGHT_ANKLE else PoseLandmark.LEFT_ANKLE)
            ?: return null
        if (!isValidSideGeometry(shoulder, hip, knee, ankle, height)) return null
        return FramePose(
            timestampMs = timestampMs,
            shoulder = shoulder,
            elbow = elbow,
            wrist = wrist,
            hip = hip,
            knee = knee,
            ankle = ankle
        )
    }

    private fun extractFrontRear(pose: Pose, timestampMs: Long, width: Int, height: Int): FrontRearPose? {
        if (!hasHead(pose)) return null
        val leftHip = point(pose, PoseLandmark.LEFT_HIP) ?: return null
        val rightHip = point(pose, PoseLandmark.RIGHT_HIP) ?: return null
        val leftAnkle = point(pose, PoseLandmark.LEFT_ANKLE) ?: return null
        val rightAnkle = point(pose, PoseLandmark.RIGHT_ANKLE) ?: return null
        if (!isValidFrontRearGeometry(leftHip, rightHip, leftAnkle, width, height)) return null
        return FrontRearPose(
            timestampMs = timestampMs,
            leftShoulder = point(pose, PoseLandmark.LEFT_SHOULDER),
            rightShoulder = point(pose, PoseLandmark.RIGHT_SHOULDER),
            leftHip = leftHip,
            rightHip = rightHip,
            // Сзади колени часто перекрыты — не требуем их видимости.
            leftKnee = point(pose, PoseLandmark.LEFT_KNEE),
            rightKnee = point(pose, PoseLandmark.RIGHT_KNEE),
            leftAnkle = leftAnkle,
            rightAnkle = rightAnkle,
            leftHeel = point(pose, PoseLandmark.LEFT_HEEL),
            rightHeel = point(pose, PoseLandmark.RIGHT_HEEL)
        )
    }

    /** Боковой ракурс: строгая иерархия сверху вниз + масштаб всего силуэта. */
    private fun isValidSideGeometry(
        shoulder: PointF, hip: PointF, knee: PointF, ankle: PointF, imageHeight: Int
    ): Boolean {
        if (imageHeight <= 0) return true
        val h = imageHeight.toFloat()
        return shoulder.y < hip.y &&
            hip.y < knee.y &&
            knee.y < ankle.y &&
            abs(ankle.y - shoulder.y) >= h * MIN_SILHOUETTE_RATIO &&
            hypot(knee.x - ankle.x, knee.y - ankle.y) >= h * MIN_LIMB_RATIO &&
            hypot(hip.x - knee.x, hip.y - knee.y) >= h * MIN_LIMB_RATIO
    }

    /** Фронт/спина: нога занимает заметную высоту кадра, таз — заметную ширину. */
    private fun isValidFrontRearGeometry(
        leftHip: PointF, rightHip: PointF, leftAnkle: PointF, imageWidth: Int, imageHeight: Int
    ): Boolean {
        if (imageWidth <= 0 || imageHeight <= 0) return true
        return abs(leftAnkle.y - leftHip.y) > imageHeight * MIN_FRONT_LEG_RATIO &&
            abs(rightHip.x - leftHip.x) > imageWidth * MIN_PELVIS_WIDTH_RATIO
    }

    companion object {
        private const val MIN_LANDMARK_LIKELIHOOD = 0.80f
        private const val HEAD_LIKELIHOOD = 0.70f
        private const val FULL_BODY_MIN_LIKELIHOOD = 0.85f
        private val FULL_BODY_LANDMARKS = intArrayOf(
            PoseLandmark.NOSE,
            PoseLandmark.LEFT_HIP,
            PoseLandmark.RIGHT_HIP,
            PoseLandmark.LEFT_ANKLE,
            PoseLandmark.RIGHT_ANKLE
        )
        private const val SIDE_DEPTH_MARGIN = 0.1f
        private const val MIN_SILHOUETTE_RATIO = 0.35f
        private const val MIN_LIMB_RATIO = 0.10f
        private const val MIN_FRONT_LEG_RATIO = 0.25f
        private const val MIN_PELVIS_WIDTH_RATIO = 0.05f
    }
}
