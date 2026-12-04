package com.bikefit.ai.camera

import android.graphics.PointF
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.FramePose
import com.bikefit.ai.domain.analysis.PoseConfidence
import com.bikefit.ai.domain.analysis.PoseTrackerEngine
import com.bikefit.ai.domain.analysis.TrackedSidePose
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.accurate.AccuratePoseDetectorOptions
import kotlin.math.hypot

/**
 * Real-time ML Kit pose analyzer.
 * Side mode: ML Kit pose -> PoseTrackerEngine (acquisition/lock/EMA/grace) -> UI/CycleDetector.
 * Front/Rear mode: extractor-based two-side rendering (no side lock).
 */
import com.bikefit.ai.domain.analysis.CycleDetector // Import CycleDetector here
// ... [rest of imports]

class PoseAnalyzer(
    angle: CameraAngle,
    private val onPoseDetected: (AnglePose?, Int, Int, String?, TrackedSidePose?) -> Unit,
    /** AR: auto-pick closer side instead of fixed side. */
    private val autoDetectSide: Boolean = false,
    // ADDED: CycleDetector instance for video/realtime analysis integration
    private val cycleDetector: CycleDetector = CycleDetector(),
    private val onAngleChanged: ((CameraAngle) -> Unit)? = null
) : ImageAnalysis.Analyzer {
// ... [rest of the class]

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
        val result = try {
            extractor.extractWithHint(pose, timestampMs, imgW, imgH)
        } catch (_: Exception) {
            PoseLandmarkExtractor.ExtractionResult(null, null)
        }
        sideTracker.reset()
        emit(result.pose, imgW, imgH, result.wrongSideHint, null)
    }

    private fun handleSidePose(pose: Pose, timestampMs: Long, imgW: Int, imgH: Int) {
        val sample = readSideSample(pose, currentAngle, timestampMs)
        val wrongSideHint = if (!autoDetectSide) wrongSideHint(pose) else null

        val tracked = if (sample == null) {
            sideTracker.onFrameLost(timestampMs)
        } else {
            sideTracker.process(
                frame = sample.frame,
                confidence = sample.confidence,
                timestampMs = timestampMs,
                imageHeight = imgH
            )
        }

        val poseOut = tracked.frame?.let { AnglePose.Side(it) }
        emit(poseOut, imgW, imgH, wrongSideHint, tracked)
    }

    private fun handleNoPose(imgW: Int, imgH: Int) {
        if (isSideMode()) {
            val tracked = sideTracker.onFrameLost(System.currentTimeMillis())
            emit(tracked.frame?.let { AnglePose.Side(it) }, imgW, imgH, null, tracked)
        } else {
            emit(null, imgW, imgH, null, null)
        }
    }

    private fun isSideMode(): Boolean =
        currentAngle == CameraAngle.RIGHT_SIDE || currentAngle == CameraAngle.LEFT_SIDE || autoDetectSide

    private data class SideSample(
        val frame: FramePose,
        val confidence: PoseConfidence
    )

    private fun readSideSample(pose: Pose, angle: CameraAngle, timestampMs: Long): SideSample? {
        val left = angle != CameraAngle.RIGHT_SIDE

        fun lm(type: Int): PoseLandmark? = pose.getPoseLandmark(type)

        val shoulder = lm(if (left) PoseLandmark.LEFT_SHOULDER else PoseLandmark.RIGHT_SHOULDER) ?: return null
        val elbow = lm(if (left) PoseLandmark.LEFT_ELBOW else PoseLandmark.RIGHT_ELBOW) ?: return null
        val wrist = lm(if (left) PoseLandmark.LEFT_WRIST else PoseLandmark.RIGHT_WRIST) ?: return null
        val hip = lm(if (left) PoseLandmark.LEFT_HIP else PoseLandmark.RIGHT_HIP) ?: return null
        val knee = lm(if (left) PoseLandmark.LEFT_KNEE else PoseLandmark.RIGHT_KNEE) ?: return null
        val ankle = lm(if (left) PoseLandmark.LEFT_ANKLE else PoseLandmark.RIGHT_ANKLE) ?: return null

        val points = listOf(shoulder, elbow, wrist, hip, knee, ankle)
        if (points.any { !it.position.isFinite() }) return null

        val frame = FramePose(
            timestampMs = timestampMs,
            shoulder = shoulder.position.toPointF(),
            elbow = elbow.position.toPointF(),
            wrist = wrist.position.toPointF(),
            hip = hip.position.toPointF(),
            knee = knee.position.toPointF(),
            ankle = ankle.position.toPointF()
        )
        val confidence = PoseConfidence(
            shoulder = shoulder.inFrameLikelihood,
            elbow = elbow.inFrameLikelihood,
            wrist = wrist.inFrameLikelihood,
            hip = hip.inFrameLikelihood,
            knee = knee.inFrameLikelihood,
            ankle = ankle.inFrameLikelihood
        )
        return SideSample(frame, confidence)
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
                "В кадре левая сторона — поверните велосипед правой стороной (№2)."

            rightZ < leftZ - SIDE_DEPTH_MARGIN &&
                rightConfidence > leftConfidence &&
                currentAngle == CameraAngle.LEFT_SIDE ->
                "В кадре правая сторона — поверните велосипед левой стороной (№1)."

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

