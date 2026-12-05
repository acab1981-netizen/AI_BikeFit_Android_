package com.bikefit.ai.camera

import android.graphics.PointF
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.CycleDetector
import com.bikefit.ai.domain.analysis.FramePose
import com.bikefit.ai.domain.analysis.FrontRearPose
import com.bikefit.ai.domain.analysis.PoseConfidence
import com.bikefit.ai.domain.analysis.PoseTrackerEngine
import com.bikefit.ai.domain.analysis.TrackedSidePose
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.accurate.AccuratePoseDetectorOptions

/**
 * Real-time ML Kit pose analyzer.
 * Side mode: ML Kit pose -> PoseTrackerEngine (acquisition/lock/grace) -> UI/CycleDetector.
 * Front/Rear mode: ML Kit pose -> PoseTrackerEngine front/rear validation/lock -> UI/CycleDetector.
 */
class PoseAnalyzer(
    angle: CameraAngle,
    private val onPoseDetected: (AnglePose?, Int, Int, String?, TrackedSidePose?) -> Unit,
    /** AR: auto-pick closer side instead of fixed side. */
    private val autoDetectSide: Boolean = false,
    val cycleDetector: CycleDetector = CycleDetector(),
    private val onAngleChanged: ((CameraAngle) -> Unit)? = null
) : ImageAnalysis.Analyzer {

    private val extractor = PoseLandmarkExtractor(
        angle = angle,
        minLandmarkLikelihood = PoseTrackerEngine.LOCKED_CONFIDENCE
    ).apply {
        this.autoDetectSide = this@PoseAnalyzer.autoDetectSide
    }

    private val sideTracker = PoseTrackerEngine()

    @Volatile
    private var currentAngle: CameraAngle = angle

    @Volatile
    var lastRotationDegrees: Int = 0
        private set

    @Volatile
    private var closed = false

    /** Prevent ML Kit overload: skip frames while one is in flight. */
    @Volatile
    private var processing = false

    private val detector = PoseDetection.getClient(
        AccuratePoseDetectorOptions.Builder()
            .setDetectorMode(AccuratePoseDetectorOptions.STREAM_MODE)
            .build()
    )

    fun updateAngle(angle: CameraAngle) {
        if (currentAngle == angle) return
        currentAngle = angle
        extractor.updateAngle(angle)
        sideTracker.reset()
    }

    @OptIn(ExperimentalGetImage::class)
    override fun analyze(imageProxy: ImageProxy) {
        if (closed || processing) {
            imageProxy.close()
            return
        }
        val mediaImage = imageProxy.image ?: run {
            imageProxy.close()
            return
        }

        val rotation = imageProxy.imageInfo.rotationDegrees
        lastRotationDegrees = rotation
        val imgW = if (rotation == 90 || rotation == 270) imageProxy.height else imageProxy.width
        val imgH = if (rotation == 90 || rotation == 270) imageProxy.width else imageProxy.height

        val inputImage = try {
            InputImage.fromMediaImage(mediaImage, rotation)
        } catch (_: Exception) {
            imageProxy.close()
            handleNoPose(imgW, imgH)
            return
        }

        processing = true
        try {
            detector.process(inputImage)
                .addOnSuccessListener { pose ->
                    if (!closed) {
                        runCatching { handlePose(pose, imgW, imgH) }
                    }
                }
                .addOnFailureListener {
                    if (!closed) handleNoPose(imgW, imgH)
                }
                .addOnCompleteListener {
                    processing = false
                    imageProxy.close()
                }
        } catch (_: Exception) {
            processing = false
            imageProxy.close()
            handleNoPose(imgW, imgH)
        }
    }

    private fun handlePose(pose: Pose, imgW: Int, imgH: Int) {
        val timestampMs = System.currentTimeMillis()

        if (autoDetectSide) {
            val autoAngle = closestSide(pose)
            if (autoAngle != currentAngle) {
                currentAngle = autoAngle
                extractor.updateAngle(autoAngle)
                sideTracker.reset()
            }
            runCatching { onAngleChanged?.invoke(autoAngle) }
        }

        if (isSideMode()) {
            handleSidePose(pose, timestampMs, imgW, imgH)
        } else {
            handleFrontRearPose(pose, timestampMs, imgW, imgH)
        }
    }

    private fun handleFrontRearPose(pose: Pose, timestampMs: Long, imgW: Int, imgH: Int) {
        val extracted = try {
            extractor.extractFrontRearWithConfidence(pose, timestampMs)
        } catch (_: Exception) {
            null
        }
        if (extracted == null) {
            val tracked = sideTracker.onFrameLost(timestampMs, currentAngle)
            emit(null, imgW, imgH, null, tracked)
            return
        }
        val tracked = sideTracker.processFrontRear(
            frame = extracted.frame,
            confidence = extracted.confidence,
            timestampMs = timestampMs,
            imageHeight = imgH,
            cameraAngle = currentAngle
        )
        val poseOut = tracked.frontRearFrame?.let { AnglePose.FrontRear(it) }
        emit(poseOut, imgW, imgH, null, tracked)
    }

    private fun handleSidePose(pose: Pose, timestampMs: Long, imgW: Int, imgH: Int) {
        val left = readSideCandidate(pose, PoseTrackerEngine.Side.LEFT, timestampMs)
        val right = readSideCandidate(pose, PoseTrackerEngine.Side.RIGHT, timestampMs)
        val wrongSideHint = if (!autoDetectSide) wrongSideHint(pose) else null

        val tracked = sideTracker.processAuto(left, right, timestampMs, imgH, currentAngle)
        val poseOut = tracked.frame?.let { AnglePose.Side(it) }
        emit(poseOut, imgW, imgH, wrongSideHint, tracked)
    }

    private fun handleNoPose(imgW: Int, imgH: Int) {
        val tracked = sideTracker.onFrameLost(System.currentTimeMillis(), currentAngle)
        if (isSideMode()) {
            emit(tracked.frame?.let { AnglePose.Side(it) }, imgW, imgH, null, tracked)
        } else {
            emit(tracked.frontRearFrame?.let { AnglePose.FrontRear(it) }, imgW, imgH, null, tracked)
        }
    }

    private fun isSideMode(): Boolean =
        currentAngle == CameraAngle.RIGHT_SIDE || currentAngle == CameraAngle.LEFT_SIDE || autoDetectSide

    private fun readSideCandidate(pose: Pose, side: PoseTrackerEngine.Side, timestampMs: Long): PoseTrackerEngine.SideCandidate? {
        val left = side == PoseTrackerEngine.Side.LEFT
        fun lm(type: Int): PoseLandmark? = pose.getPoseLandmark(type)

        val shoulder = lm(if (left) PoseLandmark.LEFT_SHOULDER else PoseLandmark.RIGHT_SHOULDER) ?: return null
        val elbow = lm(if (left) PoseLandmark.LEFT_ELBOW else PoseLandmark.RIGHT_ELBOW) ?: return null
        val wrist = lm(if (left) PoseLandmark.LEFT_WRIST else PoseLandmark.RIGHT_WRIST) ?: return null
        val hip = lm(if (left) PoseLandmark.LEFT_HIP else PoseLandmark.RIGHT_HIP) ?: return null
        val knee = lm(if (left) PoseLandmark.LEFT_KNEE else PoseLandmark.RIGHT_KNEE) ?: return null
        val ankle = lm(if (left) PoseLandmark.LEFT_ANKLE else PoseLandmark.RIGHT_ANKLE) ?: return null
        val nose = lm(PoseLandmark.NOSE)
        val ear = lm(if (left) PoseLandmark.LEFT_EAR else PoseLandmark.RIGHT_EAR)
        val headLm = listOfNotNull(ear, nose).maxByOrNull { it.inFrameLikelihood }

        val points = listOf(shoulder, elbow, wrist, hip, knee, ankle)
        if (points.any { !it.position.isFinite() }) return null

        val frame = FramePose(
            timestampMs = timestampMs,
            shoulder = shoulder.position.toPointF(),
            elbow = elbow.position.toPointF(),
            wrist = wrist.position.toPointF(),
            hip = hip.position.toPointF(),
            knee = knee.position.toPointF(),
            ankle = ankle.position.toPointF(),
            head = headLm?.position?.toPointF()
        )
        val confidence = PoseConfidence(
            shoulder = shoulder.inFrameLikelihood,
            elbow = elbow.inFrameLikelihood,
            wrist = wrist.inFrameLikelihood,
            hip = hip.inFrameLikelihood,
            knee = knee.inFrameLikelihood,
            ankle = ankle.inFrameLikelihood,
            head = headLm?.inFrameLikelihood ?: 0f
        )
        val avgLikelihood = listOf(
            shoulder.inFrameLikelihood,
            hip.inFrameLikelihood,
            knee.inFrameLikelihood,
            ankle.inFrameLikelihood
        ).average().toFloat()
        val depthZ = listOf(shoulder, hip, knee, ankle).map { it.position3D.z }.average().toFloat()
        val headFacesCamera = isHeadFacingCamera(pose, side)
        val coreTorsoCount = listOf(
            PoseLandmark.LEFT_SHOULDER,
            PoseLandmark.RIGHT_SHOULDER,
            PoseLandmark.LEFT_HIP,
            PoseLandmark.RIGHT_HIP
        ).count { (pose.getPoseLandmark(it)?.inFrameLikelihood ?: 0f) >= PoseTrackerEngine.CORE_TORSO_CONFIDENCE }
        return PoseTrackerEngine.SideCandidate(side, frame, confidence, avgLikelihood, depthZ, headFacesCamera, coreTorsoCount)
    }

    private fun isHeadFacingCamera(pose: Pose, side: PoseTrackerEngine.Side): Boolean {
        val nose = pose.getPoseLandmark(PoseLandmark.NOSE)?.position ?: return false
        val leftEar = pose.getPoseLandmark(PoseLandmark.LEFT_EAR)?.position
        val rightEar = pose.getPoseLandmark(PoseLandmark.RIGHT_EAR)?.position
        val earX = when {
            leftEar != null && rightEar != null -> (leftEar.x + rightEar.x) / 2f
            leftEar != null -> leftEar.x
            rightEar != null -> rightEar.x
            else -> return false
        }
        // If nose is to the right of ears, rider faces camera's right side (RIGHT side is closer).
        // If nose is to the left of ears, rider faces camera's left side (LEFT side is closer).
        return if (side == PoseTrackerEngine.Side.RIGHT) nose.x > earX else nose.x < earX
    }

    /** Hint when camera shows the opposite side. */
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
                currentAngle == CameraAngle.RIGHT_SIDE ->
                "В кадре левая сторона — поверните велосипед правой стороной (Д-2)."

            rightZ < leftZ - SIDE_DEPTH_MARGIN &&
                rightConfidence > leftConfidence &&
                currentAngle == CameraAngle.LEFT_SIDE ->
                "В кадре правая сторона — поверните велосипед левой стороной (Д-1)."

            else -> null
        }
    }

    private fun sideConfidence(pose: Pose, left: Boolean): Float {
        val landmarks = if (left) {
            intArrayOf(PoseLandmark.LEFT_SHOULDER, PoseLandmark.LEFT_HIP, PoseLandmark.LEFT_KNEE, PoseLandmark.LEFT_ANKLE)
        } else {
            intArrayOf(PoseLandmark.RIGHT_SHOULDER, PoseLandmark.RIGHT_HIP, PoseLandmark.RIGHT_KNEE, PoseLandmark.RIGHT_ANKLE)
        }
        return landmarks.map { pose.getPoseLandmark(it)?.inFrameLikelihood ?: 0f }.average().toFloat()
    }

    /** Pick closest side: more visible landmarks wins, Z is tie-breaker. */
    private fun closestSide(pose: Pose): CameraAngle {
        val leftScore = sideScore(pose, left = true)
        val rightScore = sideScore(pose, left = false)
        if (leftScore != rightScore) {
            return if (leftScore > rightScore) CameraAngle.LEFT_SIDE else CameraAngle.RIGHT_SIDE
        }
        val leftHip = pose.getPoseLandmark(PoseLandmark.LEFT_HIP)
        val rightHip = pose.getPoseLandmark(PoseLandmark.RIGHT_HIP)
        val leftZ = leftHip?.position3D?.z ?: 0f
        val rightZ = rightHip?.position3D?.z ?: 0f
        return if (leftZ >= rightZ) CameraAngle.LEFT_SIDE else CameraAngle.RIGHT_SIDE
    }

    private fun sideScore(pose: Pose, left: Boolean): Float {
        val ids = if (left) {
            intArrayOf(
                PoseLandmark.LEFT_SHOULDER, PoseLandmark.LEFT_ELBOW, PoseLandmark.LEFT_WRIST,
                PoseLandmark.LEFT_HIP, PoseLandmark.LEFT_KNEE, PoseLandmark.LEFT_ANKLE
            )
        } else {
            intArrayOf(
                PoseLandmark.RIGHT_SHOULDER, PoseLandmark.RIGHT_ELBOW, PoseLandmark.RIGHT_WRIST,
                PoseLandmark.RIGHT_HIP, PoseLandmark.RIGHT_KNEE, PoseLandmark.RIGHT_ANKLE
            )
        }
        return ids.map { pose.getPoseLandmark(it)?.inFrameLikelihood ?: 0f }.average().toFloat()
    }

    private fun emit(
        pose: AnglePose?,
        imgW: Int,
        imgH: Int,
        wrongSideHint: String?,
        tracked: TrackedSidePose?
    ) {
        if (closed) return
        runCatching { onPoseDetected(pose, imgW, imgH, wrongSideHint, tracked) }
    }

    fun close() {
        if (closed) return
        closed = true
        processing = false
        sideTracker.reset()
        runCatching { detector.close() }
    }

    private companion object {
        const val SIDE_DEPTH_MARGIN = 0.1f
    }
}

private fun android.graphics.PointF.toPointF(): PointF = PointF(x, y)

private fun PointF.isFinite(): Boolean = x.isFinite() && y.isFinite()

