package com.bikefit.ai.camera

import android.graphics.PointF
import android.graphics.RectF
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.FramePose
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.accurate.AccuratePoseDetectorOptions
import kotlin.math.hypot

/**
 * Анализ кадра только AccuratePoseDetector в STREAM_MODE.
 *
 * Для боковых ракурсов используется устойчивый tracking:
 * три корректных кадра -> захват роста/ROI и эталонных костей -> EMA,
 * проверка Rigid Bone Check и короткий grace period при кратковременных сбоях ML Kit.
 */
class PoseAnalyzer(
    angle: CameraAngle,
    private val onPoseDetected: (AnglePose?, Int, Int, String?) -> Unit,
    /** AR: сам выбирать более видимый бок, не требовать ручной привязки. */
    private val autoDetectSide: Boolean = false,
    private val onAngleChanged: ((CameraAngle) -> Unit)? = null
) : ImageAnalysis.Analyzer {

    private val extractor = PoseLandmarkExtractor(
        angle = angle,
        minLandmarkLikelihood = LOCKED_LANDMARK_LIKELIHOOD
    ).apply {
        this.autoDetectSide = this@PoseAnalyzer.autoDetectSide
    }

    @Volatile
    private var currentAngle: CameraAngle = angle

    @Volatile
    private var closed = false

    /** Не передаём новый кадр в ML Kit, пока предыдущий ещё не обработан. */
    @Volatile
    private var processing = false

    private val detector = PoseDetection.getClient(
        AccuratePoseDetectorOptions.Builder()
            .setDetectorMode(AccuratePoseDetectorOptions.STREAM_MODE)
            .build()
    )

    // ---- Состояние трекинга боковой цепочки ----
    @Volatile
    private var isLocked = false
    private var consecutiveValidFrames = 0
    private var lockedRoi: RectF? = null
    private var baseThighLen = 0f
    private var baseShinLen = 0f
    private var lastValidPose: AnglePose? = null
    private var lastValidTimestampMs = 0L

    /** Смена ракурса без пересоздания CameraX analyzer. */
    fun updateAngle(angle: CameraAngle) {
        if (currentAngle == angle) return
        currentAngle = angle
        extractor.updateAngle(angle)
        resetSideTracking()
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
        } catch (e: Exception) {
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
        } catch (e: Exception) {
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
            }
            runCatching { onAngleChanged?.invoke(autoAngle) }
        }

        if (isSideMode()) {
            handleSidePose(pose, timestampMs, imgW, imgH)
        } else {
            handleFrontRearPose(pose, timestampMs, imgW, imgH)
        }
    }

    /** Для FRONT/REAR не применяем односторонние bone checks. */
    private fun handleFrontRearPose(pose: Pose, timestampMs: Long, imgW: Int, imgH: Int) {
        val result = try {
            extractor.extractWithHint(pose, timestampMs, imgW, imgH)
        } catch (e: Exception) {
            PoseLandmarkExtractor.ExtractionResult(null, null)
        }
        resetSideTracking()
        emit(result.pose, imgW, imgH, result.wrongSideHint)
    }

    /** Первичный захват и удержание соответствуют одному выбранному боку. */
    private fun handleSidePose(pose: Pose, timestampMs: Long, imgW: Int, imgH: Int) {
        val side = readSide(
            pose = pose,
            angle = currentAngle,
            imageWidth = imgW,
            imageHeight = imgH,
            minLikelihood = if (isLocked) LOCKED_LANDMARK_LIKELIHOOD else ACQUISITION_LANDMARK_LIKELIHOOD,
            requireFullBodyOnAcquisition = !isLocked
        )

        val extracted = try {
            extractor.extractWithHint(pose, timestampMs, imgW, imgH)
        } catch (e: Exception) {
            PoseLandmarkExtractor.ExtractionResult(null, null)
        }
        val extractedSide = (extracted.pose as? AnglePose.Side)?.frame
        val wrongSideHint = extracted.wrongSideHint

        if (side == null || extractedSide == null) {
            onSideFrameInvalid(timestampMs, imgW, imgH, wrongSideHint)
            return
        }

        if (!isLocked) {
            // После трёх корректных кадров подряд запоминаем ROI и длины костей.
            consecutiveValidFrames++
            if (consecutiveValidFrames >= REQUIRED_ACQUISITION_FRAMES) {
                lockedRoi = expandedPersonBounds(pose, imgW, imgH)
                baseThighLen = side.thighLen
                baseShinLen = side.shinLen
                isLocked = lockedRoi != null && baseThighLen > MIN_BONE_LENGTH_PX && baseShinLen > MIN_BONE_LENGTH_PX
                if (!isLocked) consecutiveValidFrames = REQUIRED_ACQUISITION_FRAMES - 1
            }
        } else {
            val roi = lockedRoi
            val hipCenterX = side.hip.x
            val hipCenterY = side.hip.y
            val roiOk = roi != null && roi.contains(hipCenterX, hipCenterY)
            val thighRatio = if (baseThighLen > MIN_BONE_LENGTH_PX) side.thighLen / baseThighLen else Float.MAX_VALUE
            val shinRatio = if (baseShinLen > MIN_BONE_LENGTH_PX) side.shinLen / baseShinLen else Float.MAX_VALUE
            val bonesOk = thighRatio in MIN_BONE_RATIO..MAX_BONE_RATIO &&
                shinRatio in MIN_BONE_RATIO..MAX_BONE_RATIO

            if (!roiOk || !bonesOk) {
                onSideFrameInvalid(timestampMs, imgW, imgH, wrongSideHint)
                return
            }
        }

        val current = AnglePose.Side(extractedSide)
        val smoothed = smoothAnglePose(lastValidPose, current)
        lastValidPose = smoothed
        lastValidTimestampMs = timestampMs
        emit(smoothed, imgW, imgH, wrongSideHint)
    }

    /** Моргание ML Kit на 1–5 кадрах не должно убирать скелет. */
    private fun onSideFrameInvalid(
        timestampMs: Long,
        imgW: Int,
        imgH: Int,
        wrongSideHint: String?
    ) {
        if (!isLocked) {
            consecutiveValidFrames = 0
            lastValidPose = null
            lastValidTimestampMs = 0L
        }

        val cached = lastValidPose
        if (isLocked && cached != null && timestampMs - lastValidTimestampMs <= GRACE_PERIOD_MS) {
            emit(cached, imgW, imgH, wrongSideHint)
            return
        }

        if (isLocked) resetSideTracking()
        emit(null, imgW, imgH, wrongSideHint)
    }

    private fun handleNoPose(imgW: Int, imgH: Int) {
        if (isSideMode()) {
            onSideFrameInvalid(System.currentTimeMillis(), imgW, imgH, null)
        } else {
            emit(null, imgW, imgH, null)
        }
    }

    private fun resetSideTracking() {
        isLocked = false
        consecutiveValidFrames = 0
        lockedRoi = null
        baseThighLen = 0f
        baseShinLen = 0f
        lastValidPose = null
        lastValidTimestampMs = 0L
    }

    private fun isSideMode(): Boolean =
        currentAngle == CameraAngle.RIGHT_SIDE || currentAngle == CameraAngle.LEFT_SIDE || autoDetectSide

    /** EMA: prev * 0.55 + curr * 0.45 для всех координат скелета. */
    private fun smoothAnglePose(previous: AnglePose?, current: AnglePose): AnglePose {
        val prev = (previous as? AnglePose.Side)?.frame ?: return current
        val curr = (current as? AnglePose.Side)?.frame ?: return current
        return AnglePose.Side(
            FramePose(
                timestampMs = curr.timestampMs,
                shoulder = smoothPoint(prev.shoulder, curr.shoulder),
                elbow = smoothPoint(prev.elbow, curr.elbow),
                wrist = smoothPoint(prev.wrist, curr.wrist),
                hip = smoothPoint(prev.hip, curr.hip),
                knee = smoothPoint(prev.knee, curr.knee),
                ankle = smoothPoint(prev.ankle, curr.ankle)
            )
        )
    }

    private fun smoothPoint(previous: PointF, current: PointF): PointF = PointF(
        previous.x * PREVIOUS_WEIGHT + current.x * CURRENT_WEIGHT,
        previous.y * PREVIOUS_WEIGHT + current.y * CURRENT_WEIGHT
    )

    private data class SideState(
        val noseY: Float,
        val shoulder: PointF,
        val hip: PointF,
        val knee: PointF,
        val ankle: PointF,
        val thighLen: Float,
        val shinLen: Float
    )

    /** Проверка уверенности, полного роста, вертикальной цепочки и Rigid Bone Check. */
    private fun readSide(
        pose: Pose,
        angle: CameraAngle,
        imageWidth: Int,
        imageHeight: Int,
        minLikelihood: Float,
        requireFullBodyOnAcquisition: Boolean
    ): SideState? {
        if (imageWidth <= 0 || imageHeight <= 0) return null
        val left = angle != CameraAngle.RIGHT_SIDE

        val nose = pose.getPoseLandmark(PoseLandmark.NOSE)
        val leftEar = pose.getPoseLandmark(PoseLandmark.LEFT_EAR)
        val rightEar = pose.getPoseLandmark(PoseLandmark.RIGHT_EAR)
        val noseOk = nose != null && nose.inFrameLikelihood > minLikelihood
        val earOk = (leftEar != null && leftEar.inFrameLikelihood > minLikelihood) ||
            (rightEar != null && rightEar.inFrameLikelihood > minLikelihood)
        if (!noseOk && !earOk) return null

        val shoulderLm = pose.getPoseLandmark(if (left) PoseLandmark.LEFT_SHOULDER else PoseLandmark.RIGHT_SHOULDER)
            ?: return null
        val hipLm = pose.getPoseLandmark(if (left) PoseLandmark.LEFT_HIP else PoseLandmark.RIGHT_HIP)
            ?: return null
        val kneeLm = pose.getPoseLandmark(if (left) PoseLandmark.LEFT_KNEE else PoseLandmark.RIGHT_KNEE)
            ?: return null
        val ankleLm = pose.getPoseLandmark(if (left) PoseLandmark.LEFT_ANKLE else PoseLandmark.RIGHT_ANKLE)
            ?: return null

        val minBodyLikelihood = minOf(
            shoulderLm.inFrameLikelihood,
            hipLm.inFrameLikelihood,
            kneeLm.inFrameLikelihood,
            ankleLm.inFrameLikelihood
        )
        if (minBodyLikelihood < minLikelihood ||
            (requireFullBodyOnAcquisition && minBodyLikelihood <= minLikelihood)
        ) {
            return null
        }

        val shoulder = shoulderLm.position.toCopy()
        val hip = hipLm.position.toCopy()
        val knee = kneeLm.position.toCopy()
        val ankle = ankleLm.position.toCopy()
        if (!shoulder.isFinite() || !hip.isFinite() || !knee.isFinite() || !ankle.isFinite()) return null

        // Для захвата требуем строгий порядок сверху вниз и разумный размер силуэта.
        if (requireFullBodyOnAcquisition) {
            val nosePosition = nose?.takeIf { noseOk }?.position?.takeIf { it.isFinite() }
            val earPosition = when {
                leftEar != null && leftEar.inFrameLikelihood > minLikelihood -> leftEar.position.takeIf { it.isFinite() }
                rightEar != null && rightEar.inFrameLikelihood > minLikelihood -> rightEar.position.takeIf { it.isFinite() }
                else -> null
            }
            val noseY = nosePosition?.y ?: earPosition?.y ?: return null
            val silhouetteRatio = kotlin.math.abs(ankle.y - noseY) / imageHeight.toFloat()
            if (silhouetteRatio !in MIN_SILHOUETTE_RATIO..MAX_SILHOUETTE_RATIO) return null
            if (!(noseY < shoulder.y && shoulder.y < hip.y && hip.y < knee.y && knee.y < ankle.y)) return null
        }

        val thighLen = distance(hip, knee)
        val shinLen = distance(knee, ankle)
        if (thighLen < MIN_BONE_LENGTH_PX || shinLen < MIN_BONE_LENGTH_PX) return null

        val noseY = nose?.position?.takeIf { it.isFinite() }?.y ?: shoulder.y
        return SideState(noseY, shoulder, hip, knee, ankle, thighLen, shinLen)
    }

    /** Ограничивающая рамка вокруг человека + запас 20%, clamp по кадру. */
    private fun expandedPersonBounds(pose: Pose, imageWidth: Int, imageHeight: Int): RectF? {
        val points = pose.getAllPoseLandmarks()
            .asSequence()
            .filter { it.inFrameLikelihood >= LOCKED_LANDMARK_LIKELIHOOD }
            .map { it.position }
            .filter { it.isFinite() }
            .toList()
        if (points.isEmpty()) return null

        var left = points.minOf { it.x }
        var top = points.minOf { it.y }
        var right = points.maxOf { it.x }
        var bottom = points.maxOf { it.y }
        val padX = (right - left) * ROI_PADDING
        val padY = (bottom - top) * ROI_PADDING
        left = (left - padX).coerceIn(0f, imageWidth.toFloat())
        top = (top - padY).coerceIn(0f, imageHeight.toFloat())
        right = (right + padX).coerceIn(0f, imageWidth.toFloat())
        bottom = (bottom + padY).coerceIn(0f, imageHeight.toFloat())
        if (right <= left || bottom <= top) return null
        return RectF(left, top, right, bottom)
    }

    /** Ближний бок: сначала достоверность цепочки, затем глубина ML Kit. */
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
        val ids = if (left) intArrayOf(
            PoseLandmark.LEFT_SHOULDER, PoseLandmark.LEFT_ELBOW, PoseLandmark.LEFT_WRIST,
            PoseLandmark.LEFT_HIP, PoseLandmark.LEFT_KNEE, PoseLandmark.LEFT_ANKLE
        ) else intArrayOf(
            PoseLandmark.RIGHT_SHOULDER, PoseLandmark.RIGHT_ELBOW, PoseLandmark.RIGHT_WRIST,
            PoseLandmark.RIGHT_HIP, PoseLandmark.RIGHT_KNEE, PoseLandmark.RIGHT_ANKLE
        )
        return ids.map { pose.getPoseLandmark(it)?.inFrameLikelihood ?: 0f }.average().toFloat()
    }

    private fun emit(pose: AnglePose?, imgW: Int, imgH: Int, wrongSideHint: String?) {
        if (closed) return
        runCatching { onPoseDetected(pose, imgW, imgH, wrongSideHint) }
    }

    fun close() {
        if (closed) return
        closed = true
        processing = false
        resetSideTracking()
        runCatching { detector.close() }
    }

    private companion object {
        const val ACQUISITION_LANDMARK_LIKELIHOOD = 0.65f
        const val LOCKED_LANDMARK_LIKELIHOOD = 0.45f
        const val REQUIRED_ACQUISITION_FRAMES = 3
        const val MIN_SILHOUETTE_RATIO = 0.35f
        const val MAX_SILHOUETTE_RATIO = 0.95f
        const val MIN_BONE_RATIO = 0.70f
        const val MAX_BONE_RATIO = 1.30f
        const val MIN_BONE_LENGTH_PX = 1f
        const val ROI_PADDING = 0.20f
        const val GRACE_PERIOD_MS = 400L
        const val PREVIOUS_WEIGHT = 0.55f
        const val CURRENT_WEIGHT = 0.45f
    }
}

private fun PointF.toCopy(): PointF = PointF(x, y)

private fun PointF.isFinite(): Boolean = x.isFinite() && y.isFinite()

private fun distance(a: PointF, b: PointF): Float =
    hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()
