package com.bikefit.ai.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PointF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.effects.OverlayEffect
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.FramePose
import com.bikefit.ai.domain.analysis.FrontRearPose
import com.bikefit.ai.domain.analysis.TrackedSidePose
import com.bikefit.ai.domain.analysis.TrackerState
import com.bikefit.ai.domain.math.AngleCalculator
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class ArVideoRecorder(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner
) {
    private val appContext = context.applicationContext
    private val mainExecutor: Executor = ContextCompat.getMainExecutor(appContext)
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val recorder: Recorder = Recorder.Builder()
        .setQualitySelector(
            QualitySelector.from(
                Quality.HD,
                FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
            )
        )
        .build()
    private val videoCapture: VideoCapture<Recorder> = VideoCapture.withOutput(recorder)
    private val overlayEffect = OverlayEffect(
        CameraEffect.VIDEO_CAPTURE,
        2,
        mainHandler
    ) { error -> onError?.invoke(error.message ?: "Ошибка overlay") }

    private var poseAnalyzer: PoseAnalyzer? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: androidx.camera.core.Camera? = null
    private var activeRecording: Recording? = null
    private var boundPreviewView: PreviewView? = null

    @Volatile
    private var latestPose: FramePose? = null
    @Volatile
    private var latestFrontRearPose: FrontRearPose? = null
    @Volatile
    private var latestTrackedState: TrackerState = TrackerState.ACQUISITION
    @Volatile
    private var latestAngle: CameraAngle = CameraAngle.RIGHT_SIDE
    @Volatile
    private var imageWidth: Int = 0
    @Volatile
    private var imageHeight: Int = 0

    var onError: ((String) -> Unit)? = null
    var onVideoSaved: ((Uri) -> Unit)? = null
    var onRecordingChanged: ((Boolean) -> Unit)? = null
    var onAngleChanged: ((CameraAngle) -> Unit)? = null
    var onTrackedPose: ((TrackedSidePose?, Int, Int) -> Unit)? = null
    @Volatile var showAngles: Boolean = false
    @Volatile var selectedAngle: CameraAngle = CameraAngle.RIGHT_SIDE
        private set

    private val skeletonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 230, 118)
        strokeWidth = 5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val skeletonDimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(130, 0, 230, 118)
        strokeWidth = 4f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val jointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val hudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 34f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    private val smallTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 230, 118)
        textSize = 24f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    init {
        overlayEffect.setOnDrawListener { frame ->
            val canvas = frame.overlayCanvas
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            val pose = latestPose
            val frontRear = latestFrontRearPose
            if (imageWidth > 0 && imageHeight > 0) {
                if (CameraAngle.isSide(latestAngle)) {
                    if (pose != null) drawSidePoseAndHud(canvas, pose, canvas.width, canvas.height, latestTrackedState == TrackerState.LOCKED)
                } else {
                    if (frontRear != null) drawFrontRearPose(canvas, frontRear, canvas.width, canvas.height, latestTrackedState == TrackerState.LOCKED)
                }
            }
            drawWatermark(canvas.width, canvas.height, canvas)
            true
        }
    }

    fun bind(previewView: PreviewView) {
        boundPreviewView = previewView
        val providerFuture = ProcessCameraProvider.getInstance(appContext)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                bindUseCases(provider, previewView)
            } catch (e: Exception) {
                onError?.invoke("Ошибка камеры: ${e.message}")
            }
        }, mainExecutor)
    }

    fun setAngle(angle: CameraAngle) {
        selectedAngle = angle
        latestAngle = angle
        resetTracking()
        val pv = boundPreviewView
        val provider = cameraProvider
        if (pv != null && provider != null) {
            bindUseCases(provider, pv)
        }
    }

    fun resetTracking() {
        poseAnalyzer?.cycleDetector?.clear()
        poseAnalyzer?.updateAngle(selectedAngle)
        latestPose = null
        latestFrontRearPose = null
        latestTrackedState = TrackerState.ACQUISITION
        latestAngle = selectedAngle
    }

    fun toggleExposureBoost(): Int {
        val cam = camera ?: return 0
        val exposure = cam.cameraInfo.exposureState
        if (!exposure.isExposureCompensationSupported) return 0
        val range = exposure.exposureCompensationRange
        val current = exposure.exposureCompensationIndex
        val target = when {
            current < 1 && range.contains(1) -> 1
            current < 2 && range.contains(2) -> 2
            else -> 0
        }
        cam.cameraControl.setExposureCompensationIndex(target)
        return target
    }

    fun exposureLabel(): String {
        val cam = camera ?: return "EV 0"
        val idx = cam.cameraInfo.exposureState.exposureCompensationIndex
        return "EV ${if (idx > 0) "+$idx" else "$idx"}"
    }

    private fun bindUseCases(provider: ProcessCameraProvider, previewView: PreviewView) {
        val preview = Preview.Builder().build().apply {
            setSurfaceProvider(previewView.surfaceProvider)
        }
        val analysisResolutionSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
            )
            .build()
        val imageAnalysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(analysisResolutionSelector)
            .build()
        val analyzer = PoseAnalyzer(
            angle = selectedAngle,
            onPoseDetected = { _, width, height, _, tracked ->
                imageWidth = width
                imageHeight = height
                latestTrackedState = tracked?.state ?: TrackerState.LOST
                latestAngle = tracked?.cameraAngle ?: selectedAngle
                latestPose = tracked?.frame?.takeIf { tracked.state != TrackerState.LOST }
                latestFrontRearPose = tracked?.frontRearFrame?.takeIf { tracked.state != TrackerState.LOST }
                onTrackedPose?.invoke(tracked, width, height)
            },
            autoDetectSide = false,
            onAngleChanged = { angle ->
                latestAngle = angle
                onAngleChanged?.invoke(angle)
            }
        )
        poseAnalyzer?.close()
        poseAnalyzer = analyzer
        analyzer.cycleDetector.clear()
        imageAnalysis.setAnalyzer(cameraExecutor, analyzer)

        val builder = UseCaseGroup.Builder()
            .addUseCase(preview)
            .addUseCase(imageAnalysis)
            .addUseCase(videoCapture)
            .addEffect(overlayEffect)
        previewView.viewPort?.let { builder.setViewPort(it) }
        val useCaseGroup = builder.build()

        provider.unbindAll()
        camera = provider.bindToLifecycle(
            lifecycleOwner,
            CameraSelector.DEFAULT_BACK_CAMERA,
            useCaseGroup
        )
    }

    fun startRecording() {
        if (activeRecording != null) return
        try {
            resetTracking()
            val outputFileName = "BikeFit_AR_${System.currentTimeMillis()}.mp4"
            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, outputFileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/AI_BikeFit")
                }
            }
            val options = MediaStoreOutputOptions.Builder(
                appContext.contentResolver,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            ).setContentValues(contentValues).build()

            activeRecording = videoCapture.output
                .prepareRecording(appContext, options)
                .start(mainExecutor) { event -> handleVideoEvent(event) }
            onRecordingChanged?.invoke(true)
        } catch (e: Exception) {
            activeRecording = null
            onError?.invoke("Не удалось начать запись: ${e.message}")
        }
    }

    fun stopRecording() {
        activeRecording?.stop()
    }

    private fun handleVideoEvent(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Finalize -> {
                activeRecording?.close()
                activeRecording = null
                onRecordingChanged?.invoke(false)
                if (event.hasError()) {
                    onError?.invoke("Запись не сохранена: ${event.cause?.message ?: event.error}")
                } else {
                    onVideoSaved?.invoke(event.outputResults.outputUri)
                }
            }
            else -> Unit
        }
    }

    fun release() {
        activeRecording?.stop()
        activeRecording?.close()
        activeRecording = null
        cameraProvider?.unbindAll()
        cameraProvider = null
        poseAnalyzer?.close()
        poseAnalyzer = null
        cameraExecutor.shutdown()
    }

    private fun mapPoint(point: PointF, canvasWidth: Int, canvasHeight: Int): PointF {
        // PoseAnalyzer отдаёт координаты в upright-пространстве (после rotation для ML Kit).
        // OverlayEffect canvas — в пространстве буфера. Переводим точки обратно в буфер.
        val uprightW = imageWidth.toFloat().coerceAtLeast(1f)
        val uprightH = imageHeight.toFloat().coerceAtLeast(1f)
        val rot = poseAnalyzer?.lastRotationDegrees ?: 0
        val bufPoint = when (rot) {
            90 -> PointF(uprightH - point.y, point.x)
            180 -> PointF(uprightW - point.x, uprightH - point.y)
            270 -> PointF(point.y, uprightW - point.x)
            else -> PointF(point.x, point.y)
        }
        val bufW = if (rot == 90 || rot == 270) uprightH else uprightW
        val bufH = if (rot == 90 || rot == 270) uprightW else uprightH
        val scale = maxOf(canvasWidth / bufW, canvasHeight / bufH) // FILL_CENTER (cover)
        val dx = (canvasWidth - bufW * scale) / 2f
        val dy = (canvasHeight - bufH * scale) / 2f
        return PointF(bufPoint.x * scale + dx, bufPoint.y * scale + dy)
    }

    private fun drawSidePoseAndHud(
        canvas: android.graphics.Canvas,
        pose: FramePose,
        canvasWidth: Int,
        canvasHeight: Int,
        locked: Boolean
    ) {
        fun map(point: PointF) = mapPoint(point, canvasWidth, canvasHeight)

        val wrist = map(pose.wrist)
        val elbow = map(pose.elbow)
        val shoulder = map(pose.shoulder)
        val hip = map(pose.hip)
        val knee = map(pose.knee)
        val ankle = map(pose.ankle)

        val paint = if (locked) skeletonPaint else skeletonDimPaint
        drawChain(canvas, listOf(wrist, elbow, shoulder), paint)
        drawChain(canvas, listOf(shoulder, hip, knee, ankle), paint)
        listOf(wrist, elbow, shoulder, hip, knee, ankle).forEach { point ->
            canvas.drawCircle(point.x, point.y, 8f, jointPaint)
        }

        if (showAngles && locked) {
            val kneeDeg = AngleCalculator.calculateAngle(pose.hip, pose.knee, pose.ankle).roundToInt()
            val hipDeg = AngleCalculator.calculateAngle(pose.shoulder, pose.hip, pose.knee).roundToInt()
            val spineDeg = AngleCalculator.calculateTorsoAngle(pose.hip, pose.shoulder).roundToInt()
            val stats = poseAnalyzer?.cycleDetector?.getLiveAngleStats()

            val left = 24f
            val top = 24f
            val right = canvasWidth - 24f
            val hudHeight = 142f
            canvas.drawRoundRect(left, top, right.coerceAtLeast(left + 200f), top + hudHeight, 18f, 18f, hudPaint)
            val kneeRange = if (stats != null) " ▲${stats.knee.maxDeg.toInt()}° ▼${stats.knee.minDeg.toInt()}°" else ""
            val hipRange = if (stats != null) " ▲${stats.hip.maxDeg.toInt()}° ▼${stats.hip.minDeg.toInt()}°" else ""
            canvas.drawText("Knee: $kneeDeg°$kneeRange", left + 18f, top + 38f, textPaint)
            canvas.drawText("Hip: $hipDeg°$hipRange", left + 18f, top + 78f, textPaint)
            canvas.drawText("Torso: $spineDeg°", left + 18f, top + 118f, textPaint)
        }
    }

    private fun drawFrontRearPose(
        canvas: android.graphics.Canvas,
        pose: FrontRearPose,
        canvasWidth: Int,
        canvasHeight: Int,
        locked: Boolean
    ) {
        fun map(point: PointF?) = point?.let { mapPoint(it, canvasWidth, canvasHeight) }

        val ls = map(pose.leftShoulder)
        val rs = map(pose.rightShoulder)
        val lh = map(pose.leftHip)
        val rh = map(pose.rightHip)
        val lk = map(pose.leftKnee)
        val rk = map(pose.rightKnee)
        val la = map(pose.leftAnkle)
        val ra = map(pose.rightAnkle)
        val paint = if (locked) skeletonPaint else skeletonDimPaint

        drawChain(canvas, listOfNotNull(ls, lh, lk, la), paint)
        drawChain(canvas, listOfNotNull(rs, rh, rk, ra), paint)
        if (ls != null && rs != null) drawChain(canvas, listOf(ls, rs), paint)
        if (lh != null && rh != null) drawChain(canvas, listOf(lh, rh), paint)
        listOfNotNull(ls, rs, lh, rh, lk, rk, la, ra).forEach { p ->
            canvas.drawCircle(p.x, p.y, 8f, jointPaint)
        }
    }

    private fun drawChain(canvas: android.graphics.Canvas, points: List<PointF>, paint: Paint) {
        for (i in 0 until points.lastIndex) {
            canvas.drawLine(points[i].x, points[i].y, points[i + 1].x, points[i + 1].y, paint)
        }
    }

    private fun drawWatermark(canvasWidth: Int, canvasHeight: Int, canvas: android.graphics.Canvas) {
        canvas.drawText("AI BikeFit", 24f, canvasHeight - 24f, smallTextPaint)
    }
}




