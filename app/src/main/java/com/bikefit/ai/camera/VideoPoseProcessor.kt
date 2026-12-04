package com.bikefit.ai.camera

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.CycleDetector
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.accurate.AccuratePoseDetectorOptions
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseDetector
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
    /** Подсказка экстрактора: выбран не тот бок (Право/Лево). */
    val wrongSideHint: String? = null,
    /** Понятная причина, если кадры не дали полный цикл педалирования. */
    val failureReason: String? = null
)

/** Анализ готового видео из галереи без контроля уровня наклона телефона. */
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
        check(!closed) { "Обработчик видео уже закрыт" }
        val retriever = MediaMetadataRetriever()
        val frames = mutableListOf<AnglePose>()
        // Сжатое видео и съёмка в полутьме дают меньшую уверенность суставов.
        val extractor = PoseLandmarkExtractor(angle, minLandmarkLikelihood = VIDEO_MIN_LIKELIHOOD)
        var wrongSideHint: String? = null
        var durationMs = 0L
        try {
            retriever.setDataSource(context, uri)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

            // Некоторые устройства отдают кадр без поворота — берём угол из метаданных.
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()?.let { ((it % 360) + 360) % 360 } ?: 0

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
                // Один повреждённый/тяжёлый кадр не должен закрывать всё приложение.
                val original = try {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Не удалось получить кадр timeUs=$timeUs", e)
                    null
                } catch (e: OutOfMemoryError) {
                    Log.e(TAG, "Недостаточно памяти для кадра timeUs=$timeUs", e)
                    null
                }

                if (original != null) {
                    var prepared: Bitmap = original
                    try {
                        prepared = scaleDownForAnalysis(original)
                        try {
                            val pose = detect(prepared, rotation)
                            // InputImage поворачивает координаты — меняем стороны кадра следом.
                            val swapped = rotation == 90 || rotation == 270
                            val frameW = if (swapped) prepared.height else prepared.width
                            val frameH = if (swapped) prepared.width else prepared.height
                            val result = extractor.extractWithHint(pose, timeUs / 1000L, frameW, frameH)
                            result.pose?.let { frames.add(it) }
                            if (wrongSideHint == null) wrongSideHint = result.wrongSideHint
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "ML Kit пропустил кадр timeUs=$timeUs", e)
                        } catch (e: OutOfMemoryError) {
                            Log.e(TAG, "Недостаточно памяти для ML Kit timeUs=$timeUs", e)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: OutOfMemoryError) {
                        Log.e(TAG, "Не удалось уменьшить кадр timeUs=$timeUs", e)
                    } finally {
                        // recycle только после завершения async ML Kit Task.
                        if (prepared !== original && !prepared.isRecycled) prepared.recycle()
                        if (!original.isRecycled) original.recycle()
                    }
                }

                processed++
                try {
                    onProgress((processed.toFloat() / totalSteps).coerceIn(0f, 1f))
                } catch (e: Exception) {
                    Log.w(TAG, "Ошибка обновления прогресса", e)
                }
                timeUs += FRAME_STEP_US
            }

            // Проверяем результат здесь, чтобы UI показал причину, а не «тихий» сбой.
            val cycle = CycleDetector()
            frames.forEach { frame ->
                when (frame) {
                    is AnglePose.Side -> cycle.addFrame(frame.frame)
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
                Log.e(TAG, "Ошибка анализа цикла", e)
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
                Log.w(TAG, "Ошибка release MediaMetadataRetriever", e)
            }
        }
    }

    /** Уменьшает большие кадры перед ML Kit, уменьшая нагрузку и риск OOM. */
    private fun scaleDownForAnalysis(source: Bitmap): Bitmap {
        val maxSide = maxOf(source.width, source.height)
        if (maxSide <= MAX_ANALYSIS_SIDE || source.width <= 0 || source.height <= 0) return source
        val scale = MAX_ANALYSIS_SIDE.toFloat() / maxSide.toFloat()
        val targetWidth = (source.width * scale).toInt().coerceAtLeast(1)
        val targetHeight = (source.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
    }

    /**
     * ML Kit Task нельзя отменить. suspendCoroutine не прерывает ожидание из-за отмены корутины,
     * поэтому Bitmap гарантированно recycle только после complete, а не во время нативной обработки.
     */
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
        const val NO_CYCLE_MESSAGE =
            "В видео не найдено полных оборотов педалей или выбрана не та сторона (Право/Лево)"
    }
}
