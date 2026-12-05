package com.bikefit.ai.camera

import android.graphics.PointF
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.FramePose
import com.bikefit.ai.domain.analysis.FrontRearPose
import com.bikefit.ai.domain.analysis.PoseTrackerEngine
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseLandmark
import kotlin.math.abs
import kotlin.math.hypot

class PoseLandmarkExtractor(
    angle: CameraAngle,
    private val minLandmarkLikelihood: Float = MIN_LANDMARK_LIKELIHOOD
) {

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

    data class FrontRearExtraction(
        val frame: FrontRearPose,
        val confidence: PoseTrackerEngine.FrontRearConfidence
    )

    fun extract(
        pose: Pose,
        timestampMs: Long,
        imageWidth: Int = 0,
        imageHeight: Int = 0
    ): AnglePose? = extractWithHint(pose, timestampMs, imageWidth, imageHeight).pose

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

    fun hasFullBodyPerson(pose: Pose): Boolean = FULL_BODY_LANDMARKS.all { index ->
        val landmark = pose.getPoseLandmark(index) ?: return false
        landmark.inFrameLikelihood > FULL_BODY_MIN_LIKELIHOOD
    }

    fun extractFrontRearWithConfidence(pose: Pose, timestampMs: Long): FrontRearExtraction? {
        val leftShoulderLm = pose.getPoseLandmark(PoseLandmark.LEFT_SHOULDER)
        val rightShoulderLm = pose.getPoseLandmark(PoseLandmark.RIGHT_SHOULDER)
        val leftHipLm = pose.getPoseLandmark(PoseLandmark.LEFT_HIP)
        val rightHipLm = pose.getPoseLandmark(PoseLandmark.RIGHT_HIP)
        val leftKneeLm = pose.getPoseLandmark(PoseLandmark.LEFT_KNEE)
        val rightKneeLm = pose.getPoseLandmark(PoseLandmark.RIGHT_KNEE)
        val leftAnkleLm = pose.getPoseLandmark(PoseLandmark.LEFT_ANKLE)
        val rightAnkleLm = pose.getPoseLandmark(PoseLandmark.RIGHT_ANKLE)

        val leftHip = leftHipLm?.position?.takeIfFinite() ?: return null
        val rightHip = rightHipLm?.position?.takeIfFinite() ?: return null
        val leftAnkle = leftAnkleLm?.position?.takeIfFinite() ?: return null
        val rightAnkle = rightAnkleLm?.position?.takeIfFinite() ?: return null

        val leftShoulder = leftShoulderLm?.position?.takeIfFinite()
        val rightShoulder = rightShoulderLm?.position?.takeIfFinite()
        val leftKnee = leftKneeLm?.position?.takeIfFinite()
        val rightKnee = rightKneeLm?.position?.takeIfFinite()

        val noseLm = pose.getPoseLandmark(PoseLandmark.NOSE)
        val leftEarLm = pose.getPoseLandmark(PoseLandmark.LEFT_EAR)
        val rightEarLm = pose.getPoseLandmark(PoseLandmark.RIGHT_EAR)
        val bestEar = listOfNotNull(leftEarLm, rightEarLm).maxByOrNull { it.inFrameLikelihood }
        val headLm = listOfNotNull(noseLm, bestEar).maxByOrNull { it.inFrameLikelihood }

        // FRONT requires head visible; REAR does not.
        if (selectedAngle == CameraAngle.FRONT) {
            val headOk = (headLm?.inFrameLikelihood ?: 0f) >= HEAD_LIKELIHOOD
            if (!headOk) return null
        }

        val frame = FrontRearPose(
            timestampMs = timestampMs,
            leftShoulder = leftShoulder,
            rightShoulder = rightShoulder,
            leftHip = leftHip,
            rightHip = rightHip,
            leftKnee = leftKnee,
            rightKnee = rightKnee,
            leftAnkle = leftAnkle,
            rightAnkle = rightAnkle,
            leftHeel = pose.getPoseLandmark(PoseLandmark.LEFT_HEEL)?.position?.takeIfFinite(),
            rightHeel = pose.getPoseLandmark(PoseLandmark.RIGHT_HEEL)?.position?.takeIfFinite()
        )
        val confidence = PoseTrackerEngine.FrontRearConfidence(
            leftShoulder = leftShoulderLm?.inFrameLikelihood ?: 0f,
            rightShoulder = rightShoulderLm?.inFrameLikelihood ?: 0f,
            leftHip = leftHipLm.inFrameLikelihood,
            rightHip = rightHipLm.inFrameLikelihood,
            leftKnee = leftKneeLm?.inFrameLikelihood ?: 0f,
            rightKnee = rightKneeLm?.inFrameLikelihood ?: 0f,
            leftAnkle = leftAnkleLm.inFrameLikelihood,
            rightAnkle = rightAnkleLm.inFrameLikelihood,
            nose = noseLm?.inFrameLikelihood ?: 0f,
            ear = bestEar?.inFrameLikelihood ?: 0f,
            headY = headLm?.position?.takeIfFinite()?.y
        )
        return FrontRearExtraction(frame, confidence)
    }

    private fun point(pose: Pose, landmark: Int): PointF? {
        val found = pose.getPoseLandmark(landmark) ?: return null
        if (found.inFrameLikelihood < minLandmarkLikelihood) return null
        val p = found.position
        return if (p.x.isNaN() || p.y.isNaN()) null else p
    }

    private fun hasHead(pose: Pose): Boolean {
        val threshold = minOf(HEAD_LIKELIHOOD, minLandmarkLikelihood)
        val nose = pose.getPoseLandmark(PoseLandmark.NOSE)?.inFrameLikelihood ?: 0f
        val leftEar = pose.getPoseLandmark(PoseLandmark.LEFT_EAR)?.inFrameLikelihood ?: 0f
        val rightEar = pose.getPoseLandmark(PoseLandmark.RIGHT_EAR)?.inFrameLikelihood ?: 0f
        return nose >= threshold || leftEar >= threshold || rightEar >= threshold
    }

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
                "В кадре левая сторона — поверните велосипед правой стороной (Д-2)."

            rightZ < leftZ - SIDE_DEPTH_MARGIN &&
                rightConfidence > leftConfidence &&
                selectedAngle == CameraAngle.LEFT_SIDE ->
                "В кадре правая сторона — поверните велосипед левой стороной (Д-1)."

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
        if (selectedAngle == CameraAngle.FRONT && !hasHead(pose)) return null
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
            leftKnee = point(pose, PoseLandmark.LEFT_KNEE),
            rightKnee = point(pose, PoseLandmark.RIGHT_KNEE),
            leftAnkle = leftAnkle,
            rightAnkle = rightAnkle,
            leftHeel = point(pose, PoseLandmark.LEFT_HEEL),
            rightHeel = point(pose, PoseLandmark.RIGHT_HEEL)
        )
    }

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

private fun PointF.takeIfFinite(): PointF? = if (x.isFinite() && y.isFinite()) this else null
