package com.bikefit.ai.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.CycleDetector
import com.bikefit.ai.domain.analysis.FramePose
import com.bikefit.ai.domain.analysis.PoseConfidence
import com.bikefit.ai.domain.analysis.PoseTrackerEngine
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseDetector
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.accurate.AccuratePoseDetectorOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

data class VideoAnalysisResult(
    val frames: List<AnglePose>,
    val durationMs: Long,
    /** Hint when user filmed wrong side. */
    val wrongSideHint: String? = null,
    /** Reason when no full cycle was detected. */
    val failureReason: String? = null
)

/** Analyzes imported video frame-by-frame with ML Kit. */
class VideoPoseProcessor(private val context: Context) {

    private val detector: PoseDetector = PoseDetection.getClient(
        AccuratePoseDetectorOptions.Builder()
            .setDetectorMode(AccuratePoseDetectorOptions.STREAM_MODE)
            .build()
    )

    @Volatile private var closed = false

    suspend fun process(
        uri: Uri,
        angle: CameraAngle,
        onProgress: (Float) -> Unit
    ): VideoAnalysisResult = withContext(Dispatchers.Default) {
        check(!closed) { "Video processor is closed" }
        val retriever = MediaMetadataRetriever()
        val frames = mutableListOf<AnglePose>()
        val extractor = PoseLandmarkExtractor(angle, minLandmarkLikelihood = VIDEO_MIN_LIKELIHOOD)
        val sideTracker = PoseTrackerEngine()
        var wrongSideHint: String? = null
        var durationMs = 0L
        try {
            retriever.setDataSource(context, uri)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()?.let { ((it % 360) + 360) % 360 } ?: 0

            val windowMs = if (durationMs > MAX_VIDEO_MS) 10_000L else durationMs.coerceAtLeast(1L)
            val startMs = if (durationMs > MAX_VIDEO_MS) (durationMs - windowMs) / 2L else 0L
            val startUs = startMs * 1000L
            val endUs = (startMs + windowMs) * 1000L
            val totalSteps = ((endUs - startUs) / FRAME_STEP_US).coerceAtLeast(1L)

            var timeUs = startUs
            var processed = 0L
            while (timeUs <= endUs) {
                ensureActive()
                val original = try {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not read frame at timeUs=$timeUs", e)
                    null
                } catch (e: OutOfMemoryError) {
                    Log.e(TAG, "OOM reading frame at timeUs=$timeUs", e)
                    null
                }

                if (original != null) {
                    var prepared: Bitmap = original
                    try {
                        prepared = scaleDownForAnalysis(original)
                        try {
                            val pose = detect(prepared, rotation)
                            val swapped = rotation == 90 || rotation == 270
                            val frameW = if (swapped) prepared.height else prepared.width
                            val frameH = if (swapped) prepared.width else prepared.height
                            val timestampMs = timeUs / 1000L

                            when (angle) {
                                CameraAngle.RIGHT_SIDE, CameraAngle.LEFT_SIDE -> {
                                    val left = readSideCandidate(pose, PoseTrackerEngine.Side.LEFT, timestampMs)
                                    val right = readSideCandidate(pose, PoseTrackerEngine.Side.RIGHT, timestampMs)
                                    val tracked = sideTracker.processAuto(left, right, timestampMs, frameH)
                                    // Only LOCKED frames are used for cycle detection.
                                    if (tracked.isLocked && !tracked.isGraceFrame && tracked.frame != null) {
                                        frames.add(AnglePose.Side(tracked.frame))
                                    }
                                    if (wrongSideHint == null) {
                                        wrongSideHint = wrongSideHintFor(pose, angle)
                                    }
                                }
                                CameraAngle.FRONT, CameraAngle.REAR -> {
                                    val result = extractor.extractWithHint(pose, timestampMs, frameW, frameH)
                                    result.pose?.let { frames.add(it) }
                                    if (wrongSideHint == null) wrongSideHint = result.wrongSideHint
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "ML Kit failed at timeUs=$timeUs", e)
                        } catch (e: OutOfMemoryError) {
                            Log.e(TAG, "OOM in ML Kit at timeUs=$timeUs", e)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: OutOfMemoryError) {
                        Log.e(TAG, "OOM scaling frame at timeUs=$timeUs", e)
                    } finally {
                        if (prepared !== original && !prepared.isRecycled) prepared.recycle()
                        if (!original.isRecycled) original.recycle()
                    }
                }

                processed++
                try {
                    onProgress((processed.toFloat() / totalSteps).coerceIn(0f, 1f))
                } catch (e: Exception) {
                    Log.w(TAG, "Progress callback failed", e)
                }
                timeUs += FRAME_STEP_US
            }

            val cycle = CycleDetector()
            // Iterate through collected frames to feed them into the cycle detector, 
            // ensuring only LOCKED frames contribute to the cycle analysis.
            frames.forEach { frame ->
                when (frame) {
                    is AnglePose.Side -> {
                        // Assuming SidePose in video context is stable enough to use as a candidate for locked tracking
                        cycle.processLockedFrame(frame.frame)
                    }
                    is AnglePose.FrontRear -> cycle.addFrontRearFrame(frame.frame)
                }
            }
            var cycleFailureReason: String? = null
            val hasCycle = try {
                when (angle) {
                    CameraAngle.RIGHT_SIDE, CameraAngle.LEFT_SIDE -> {
                        val metrics = cycle.analyze()
                        cycleFailureReason = cycle.failureReason
                        metrics != null
                    }
                    CameraAngle.FRONT, CameraAngle.REAR -> cycle.analyzeFrontRear() != null
                }
            } catch (e: Exception) {
                Log.e(TAG, "Cycle analysis failed", e)
                false
            }

            val reason = if (frames.isEmpty() || !hasCycle) {
                wrongSideHint ?: cycleFailureReason ?: NO_CYCLE_MESSAGE
            } else {
                null
            }

            VideoAnalysisResult(frames.toList(), durationMs, wrongSideHint, reason)
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to release MediaMetadataRetriever", e)
            }
        }
    }

    private data class SideSample(
        val frame: FramePose,
        val confidence: PoseConfidence
    )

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
        return PoseTrackerEngine.SideCandidate(side, frame, confidence, avgLikelihood, depthZ, headFacesCamera)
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
        return if (side == PoseTrackerEngine.Side.RIGHT) nose.x > earX else nose.x < earX
    }

    private fun wrongSideHintFor(pose: Pose, angle: CameraAngle): String? {
        val leftHip = pose.getPoseLandmark(PoseLandmark.LEFT_HIP) ?: return null
        val rightHip = pose.getPoseLandmark(PoseLandmark.RIGHT_HIP) ?: return null
        val leftZ = leftHip.position3D.z
        val rightZ = rightHip.position3D.z
        if (leftZ.isNaN() || rightZ.isNaN()) return null
        val leftConfidence = listOf(PoseLandmark.LEFT_SHOULDER, PoseLandmark.LEFT_HIP, PoseLandmark.LEFT_KNEE, PoseLandmark.LEFT_ANKLE)
            .map { pose.getPoseLandmark(it)?.inFrameLikelihood ?: 0f }.average().toFloat()
        val rightConfidence = listOf(PoseLandmark.RIGHT_SHOULDER, PoseLandmark.RIGHT_HIP, PoseLandmark.RIGHT_KNEE, PoseLandmark.RIGHT_ANKLE)
            .map { pose.getPoseLandmark(it)?.inFrameLikelihood ?: 0f }.average().toFloat()
        return when {
            leftZ < rightZ - SIDE_DEPTH_MARGIN && leftConfidence > rightConfidence && angle == CameraAngle.RIGHT_SIDE ->
                "В кадре левая сторона — поверните велосипед правой стороной (№2)."
            rightZ < leftZ - SIDE_DEPTH_MARGIN && rightConfidence > leftConfidence && angle == CameraAngle.LEFT_SIDE ->
                "В кадре правая сторона — поверните велосипед левой стороной (№1)."
            else -> null
        }
    }

    private fun scaleDownForAnalysis(source: Bitmap): Bitmap {
        val maxSide = maxOf(source.width, source.height)
        if (maxSide <= MAX_ANALYSIS_SIDE || source.width <= 0 || source.height <= 0) return source
        val scale = MAX_ANALYSIS_SIDE.toFloat() / maxSide.toFloat()
        val targetWidth = (source.width * scale).toInt().coerceAtLeast(1)
        val targetHeight = (source.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
    }

    private suspend fun detect(bitmap: Bitmap, rotation: Int): Pose = suspendCoroutine { cont ->
        val image = InputImage.fromBitmap(bitmap, rotation)
        val task = detector.process(image)
        task.addOnSuccessListener { pose -> cont.resume(pose) }
        task.addOnFailureListener { error -> cont.resumeWithException(error) }
    }

    fun close() {
        if (closed) return
        closed = true
        detector.close()
    }

    private companion object {
        const val TAG = "VideoPoseProcessor"
        const val FRAME_STEP_US = 50_000L // 20 FPS
        const val MAX_VIDEO_MS = 12_000L
        const val MAX_ANALYSIS_SIDE = 960
        const val VIDEO_MIN_LIKELIHOOD = 0.60f
        const val SIDE_DEPTH_MARGIN = 0.1f
        const val NO_CYCLE_MESSAGE =
            "В видео не найден полный цикл педалей — снимите сбоку и крутите педали не менее 4 секунд"
    }
}

private fun android.graphics.PointF.toPointF(): PointF = PointF(x, y)
private fun PointF.isFinite(): Boolean = x.isFinite() && y.isFinite()
