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
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.effects.OverlayEffect
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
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
import com.bikefit.ai.domain.math.AngleCalculator
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * CameraX + ML Kit + OverlayEffect recorder.
 * РћРІРµСЂР»РµР№ РїРѕР»СѓС‡Р°РµС‚ С‚Рµ Р¶Рµ РєР°РґСЂС‹, РєРѕС‚РѕСЂС‹Рµ РїРёС€СѓС‚СЃСЏ РІ MP4, РїРѕСЌС‚РѕРјСѓ СЃРєРµР»РµС‚ Рё СѓРіР»С‹
 * СЃРѕС…СЂР°РЅСЏСЋС‚СЃСЏ РІ РІРёРґРµРѕС„Р°Р№Р», Р° РЅРµ С‚РѕР»СЊРєРѕ РїРѕРєР°Р·С‹РІР°СЋС‚СЃСЏ РЅР° РїСЂРµРІСЊСЋ.
 */
class ArVideoRecorder(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner
) {
    private val appContext = context.applicationContext
    private val mainExecutor: Executor = ContextCompat.getMainExecutor(appContext)
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val recorder: Recorder = Recorder.Builder()
        .setQualitySelector(QualitySelector.from(Quality.HD))
        .build()
    private val videoCapture: VideoCapture<Recorder> = VideoCapture.withOutput(recorder)
    private val overlayEffect = OverlayEffect(
        CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE,
        2,
        mainHandler
    ) { error -> onError?.invoke(error.message ?: "РћС€РёР±РєР° РѕРІРµСЂР»РµСЏ") }

    private var poseAnalyzer: PoseAnalyzer? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var activeRecording: Recording? = null
    private var outputFileName = ""

    /** РђРєС‚СѓР°Р»СЊРЅР°СЏ Р±Р»РёР¶РЅСЏСЏ СЃС‚РѕСЂРѕРЅР° С‚РµР»Р°; РѕР±РЅРѕРІР»СЏРµС‚СЃСЏ РґР»СЏ РєР°Р¶РґРѕРіРѕ РєР°РґСЂР°. */
    @Volatile
    private var latestPose: FramePose? = null
    @Volatile
    private var imageWidth: Int = 0
    @Volatile
    private var imageHeight: Int = 0

    var onError: ((String) -> Unit)? = null
    var onVideoSaved: ((Uri) -> Unit)? = null
    var onRecordingChanged: ((Boolean) -> Unit)? = null
    var onAngleChanged: ((CameraAngle) -> Unit)? = null

    private val skeletonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 230, 118)
        strokeWidth = 5f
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
            if (pose != null && imageWidth > 0 && imageHeight > 0) {
                drawPoseAndHud(canvas, pose, canvas.width, canvas.height)
            } else {
                drawWatermark(canvas.width, canvas.height, canvas)
            }
            true
        }
    }

    fun bind(previewView: PreviewView) {
        val providerFuture = ProcessCameraProvider.getInstance(appContext)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                cameraProvider = provider

                val preview = Preview.Builder().build().apply {
                    setSurfaceProvider(previewView.surfaceProvider)
                }
                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                val analyzer = PoseAnalyzer(
                    angle = CameraAngle.RIGHT_SIDE,
                    onPoseDetected = { pose, width, height, _, tracked ->
                        imageWidth = width
                        imageHeight = height
                        val trackedFrame = tracked?.frame
                        latestPose = when {
                            trackedFrame != null -> trackedFrame
                            pose is AnglePose.Side -> pose.frame
                            else -> null
                        }
                    },
                    autoDetectSide = true,
                    onAngleChanged = { angle -> onAngleChanged?.invoke(angle) }
                )
                poseAnalyzer?.close()
                poseAnalyzer = analyzer
                imageAnalysis.setAnalyzer(cameraExecutor, analyzer)

                val useCaseGroup = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(imageAnalysis)
                    .addUseCase(videoCapture)
                    .addEffect(overlayEffect)
                    .build()

                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    useCaseGroup
                )
            } catch (e: Exception) {
                onError?.invoke("РћС€РёР±РєР° Р·Р°РїСѓСЃРєР° РєР°РјРµСЂС‹: ${e.message}")
            }
        }, mainExecutor)
    }

    fun startRecording() {
        if (activeRecording != null) return
        try {
            outputFileName = "BikeFit_AR_${System.currentTimeMillis()}.mp4"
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
            onError?.invoke("РќРµ СѓРґР°Р»РѕСЃСЊ РЅР°С‡Р°С‚СЊ Р·Р°РїРёСЃСЊ: ${e.message}")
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
                    onError?.invoke("Р—Р°РїРёСЃСЊ РЅРµ СЃРѕС…СЂР°РЅРµРЅР°: ${event.cause?.message ?: event.error}")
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

    private fun drawPoseAndHud(
        canvas: android.graphics.Canvas,
        pose: FramePose,
        canvasWidth: Int,
        canvasHeight: Int
    ) {
        val scaleX = canvasWidth.toFloat() / imageWidth
        val scaleY = canvasHeight.toFloat() / imageHeight
        fun map(point: PointF) = PointF(point.x * scaleX, point.y * scaleY)

        val wrist = map(pose.wrist)
        val elbow = map(pose.elbow)
        val shoulder = map(pose.shoulder)
        val hip = map(pose.hip)
        val knee = map(pose.knee)
        val ankle = map(pose.ankle)

        drawChain(canvas, listOf(wrist, elbow, shoulder), skeletonPaint)
        drawChain(canvas, listOf(shoulder, hip, knee, ankle), skeletonPaint)
        listOf(wrist, elbow, shoulder, hip, knee, ankle).forEach { point ->
            canvas.drawCircle(point.x, point.y, 9f, jointPaint)
        }

        val kneeDeg = AngleCalculator.calculateAngle(pose.hip, pose.knee, pose.ankle).roundToInt()
        val hipDeg = AngleCalculator.calculateAngle(pose.shoulder, pose.hip, pose.knee).roundToInt()
        val spineDeg = AngleCalculator.calculateTorsoAngle(pose.hip, pose.shoulder).roundToInt()

        val left = 24f
        val top = 24f
        val right = canvasWidth - 24f
        val hudHeight = 142f
        canvas.drawRoundRect(left, top, right.coerceAtLeast(left + 200f), top + hudHeight, 18f, 18f, hudPaint)
        canvas.drawText("Knee: $kneeDeg°", left + 18f, top + 38f, textPaint)
        canvas.drawText("Hip: $hipDeg°", left + 18f, top + 78f, textPaint)
        canvas.drawText("Torso: $spineDeg°", left + 18f, top + 118f, textPaint)
        drawWatermark(canvasWidth, canvasHeight, canvas)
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

