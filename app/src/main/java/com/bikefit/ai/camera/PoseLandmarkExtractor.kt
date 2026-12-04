package com.bikefit.ai.camera

import android.graphics.PointF
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.FramePose
import com.bikefit.ai.domain.analysis.FrontRearPose
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseLandmark

/**
 * Извлекает точки позы под конкретный ракурс съёмки.
 * Сторона выбирается явно — больше не опираемся на likelihood/Z «по умолчанию».
 */
class PoseLandmarkExtractor(private val angle: CameraAngle) {

    fun extract(pose: Pose, timestampMs: Long): AnglePose? = when (angle) {
        CameraAngle.RIGHT_SIDE, CameraAngle.LEFT_SIDE ->
            extractSide(pose, timestampMs)?.let { AnglePose.Side(it) }
        CameraAngle.FRONT, CameraAngle.REAR ->
            extractFrontRear(pose, timestampMs)?.let { AnglePose.FrontRear(it) }
    }

    private fun point(pose: Pose, landmark: Int): PointF? {
        val found = pose.getPoseLandmark(landmark) ?: return null
        if (found.inFrameLikelihood <= 0.65f) return null
        val p = found.position
        return if (p.x.isNaN() || p.y.isNaN()) null else p
    }

    private fun extractSide(pose: Pose, timestampMs: Long): FramePose? {
        val right = angle == CameraAngle.RIGHT_SIDE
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
        return FramePose(timestampMs, wrist, elbow, shoulder, hip, knee, ankle)
    }

    private fun extractFrontRear(pose: Pose, timestampMs: Long): FrontRearPose? {
        val leftHip = point(pose, PoseLandmark.LEFT_HIP) ?: return null
        val rightHip = point(pose, PoseLandmark.RIGHT_HIP) ?: return null
        val leftAnkle = point(pose, PoseLandmark.LEFT_ANKLE) ?: return null
        val rightAnkle = point(pose, PoseLandmark.RIGHT_ANKLE) ?: return null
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
}
