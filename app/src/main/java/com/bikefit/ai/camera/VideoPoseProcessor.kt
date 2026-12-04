package com.bikefit.ai.camera

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.accurate.AccuratePoseDetectorOptions
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class VideoAnalysisResult(
    val frames: List<AnglePose>,
    val durationMs: Long
)

/** Анализ готового видео из галереи без контроля уровня наклона телефона. */
class VideoPoseProcessor(private val context: Context) {

    private val detector: PoseDetector = PoseDetection.getClient(
        AccuratePoseDetectorOptions.Builder()
            .setDetectorMode(AccuratePoseDetectorOptions.STREAM_MODE)
            .build()
    )

    suspend fun process(
        uri: Uri,
        angle: CameraAngle,
        onProgress: (Float) -> Unit
    ): VideoAnalysisResult = withContext(Dispatchers.Default) {
        val retriever = MediaMetadataRetriever()
        val frames = mutableListOf<AnglePose>()
        val extractor = PoseLandmarkExtractor(angle)
        try {
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L

            // Длинное видео: центральный 10-секундный отрезок (исключаем посадку на велосипед).
            val windowMs = if (durationMs > MAX_VIDEO_MS) 10_000L else durationMs.coerceAtLeast(1L)
            val startMs = if (durationMs > MAX_VIDEO_MS) (durationMs - windowMs) / 2L else 0L
            val startUs = startMs * 1000L
            val endUs = (startMs + windowMs) * 1000L
            val totalSteps = ((endUs - startUs) / FRAME_STEP_US).coerceAtLeast(1L)

            var timeUs = startUs
            var processed = 0L
            while (timeUs <= endUs) {
                ensureActive()
                val bitmap = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                if (bitmap != null) {
                    try {
                        val pose = detect(bitmap)
                        extractor.extract(pose, timeUs / 1000L)?.let { frames.add(it) }
                    } finally {
                        bitmap.recycle()
                    }
                }
                processed++
                onProgress((processed.toFloat() / totalSteps).coerceIn(0f, 1f))
                timeUs += FRAME_STEP_US
            }

            VideoAnalysisResult(frames.toList(), durationMs)
        } finally {
            retriever.release()
        }
    }

    private suspend fun detect(bitmap: Bitmap): Pose = suspendCancellableCoroutine { cont ->
        val image = InputImage.fromBitmap(bitmap, 0)
        val task = detector.process(image)
        task.addOnSuccessListener { pose -> if (cont.isActive) cont.resume(pose) }
        task.addOnFailureListener { error -> if (cont.isActive) cont.resumeWithException(error) }
        cont.invokeOnCancellation { }
    }

    fun close() {
        detector.close()
    }

    private companion object {
        const val FRAME_STEP_US = 50_000L // 20 FPS
        const val MAX_VIDEO_MS = 12_000L
    }
}
