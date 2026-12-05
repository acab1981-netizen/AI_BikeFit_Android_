package com.bikefit.ai

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.SensorManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import com.bikefit.ai.BuildConfig
import com.bikefit.ai.billing.BillingManager
import com.bikefit.ai.camera.PoseAnalyzer
import com.bikefit.ai.camera.VideoPoseProcessor
import com.bikefit.ai.data.db.BikeFitDatabase
import com.bikefit.ai.data.settings.SettingsDataStore
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.sensor.TiltSensor
import com.bikefit.ai.ui.AppRoot
import com.bikefit.ai.ui.theme.AI_BikeFit_Theme
import com.bikefit.ai.viewmodel.BikeFitViewModel
import com.bikefit.ai.voice.VoiceAssistant
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Точка входа: зависимости, разрешение камеры и lifecycle камеры. Навигация — в AppNavigation.kt. */
class MainActivity : ComponentActivity() {

    private lateinit var viewModel: BikeFitViewModel
    private var previewView: PreviewView? = null
    private lateinit var tiltSensor: TiltSensor
    private lateinit var settings: SettingsDataStore
    private lateinit var billing: BillingManager
    private lateinit var voice: VoiceAssistant
    private var cameraProvider: ProcessCameraProvider? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var poseAnalyzer: PoseAnalyzer? = null
    private var autoDetectSide = false

    // Флаги жизненного цикла: камера должна включаться только на экране замера.
    private var cameraRequested = false
    private var paused = false
    private var cameraStartToken = 0

    private val requestCameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else viewModel.setErrorMessage("Разрешение на камеру не получено")
        }

    private val pickVideo = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.importVideo(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        settings = SettingsDataStore(this)
        voice = VoiceAssistant(this)
        billing = BillingManager()
        // Полный доступ по умолчанию включён только в debug; в release работает RuStore/ключ.
        if (BuildConfig.DEBUG) billing.setDebugFullAccess(true)

        viewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                return BikeFitViewModel(
                    VideoPoseProcessor(this@MainActivity.applicationContext),
                    BikeFitDatabase.get(this@MainActivity).riderProfileDao(),
                    BikeFitDatabase.get(this@MainActivity).fitSessionDao(),
                    voice
                ) as T
            }
        })[BikeFitViewModel::class.java]

        val sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        tiltSensor = TiltSensor(sensorManager, this) { tilt -> viewModel.calculateTiltFromSensor(tilt) }

        setContent {
            val darkTheme by settings.darkTheme.collectAsState(initial = true)
            AI_BikeFit_Theme(darkTheme = darkTheme) {
                AppRoot(
                    viewModel = viewModel,
                    settings = settings,
                    billing = billing,
                    voice = voice,
                    darkTheme = darkTheme,
                    onPreviewView = { view ->
                        previewView = view
                        // Если камера открылась раньше AndroidView, пробуем снова, когда Surface готов.
                        if (view != null && cameraRequested && !paused && !isFinishing && !isDestroyed &&
                            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                                == PackageManager.PERMISSION_GRANTED
                        ) {
                            startCamera()
                        }
                    },
                    onOpenCamera = { express -> openCamera(express) },
                    onSelectAngle = { angle ->
                        if (viewModel.uiState.value.selectedAngle != angle) {
                            viewModel.selectAngle(angle)
                        }
                        // На перестановку камеры/смену шага 3D-замера обновляем анализатор.
                        poseAnalyzer?.updateAngle(angle)
                    },
                    onPickVideo = {
                        pickVideo.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                        )
                    },
                    onGenerateReport = { viewModel.generateFinalReport() },
                    onStartMeasurement = {
                        if (!billing.isPremiumUnlocked() && !billing.isTrialAvailable()) {
                            viewModel.setErrorMessage("Лимит замеров исчерпан. Активируйте премиум или ключ.")
                            false
                        } else {
                            val started = viewModel.startAnalysis()
                            if (started) billing.useTrialAnalysis()
                            started
                        }
                    },
                    onStop = { stopRecording() }
                )
            }
        }
    }

    /** Переход с формы ввода к камере: сохраняем профиль и включаем сенсор. */
    private fun openCamera(expressMode: Boolean = false) {
        autoDetectSide = expressMode
        cameraRequested = true
        tiltSensor.start()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            requestCameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun stopRecording() {
        cameraRequested = false
        cameraStartToken++ // инвалидируем ещё не завершившийся запуск камеры
        viewModel.stopAnalysis()
        releaseCamera()
        tiltSensor.stop()
    }

    private fun releaseCamera() {
        cameraProvider?.unbindAll()
        cameraProvider = null
        poseAnalyzer?.close()
        poseAnalyzer = null
    }

    private fun startCamera() {
        val token = ++cameraStartToken
        if (!cameraRequested || isFinishing || isDestroyed) return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (token != cameraStartToken || !cameraRequested || isFinishing || isDestroyed) {
                return@addListener
            }
            try {
                val provider = future.get()
                cameraProvider = provider

                val preview = Preview.Builder().build().also { p ->
                    // Surface может появиться после onOpenCamera; onPreviewView повторит запуск.
                    val view = previewView ?: return@addListener
                    p.setSurfaceProvider(view.surfaceProvider)
                }

                poseAnalyzer?.close()
                poseAnalyzer = null
                val analyzer = PoseAnalyzer(
                    angle = viewModel.uiState.value.selectedAngle,
                    onPoseDetected = { pose, w, h, hint, tracked ->
                        if (pose != null && viewModel.uiState.value.isRecording) {
                            viewModel.processPoseForCycleDetection(pose, tracked)
                        }
                        viewModel.onPoseDetected(pose, w, h, hint, tracked)
                    },
                    autoDetectSide = autoDetectSide,
                    onAngleChanged = { angle ->
                        if (autoDetectSide) viewModel.updateAutoAngle(angle)
                    }
                )
                poseAnalyzer = analyzer

                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { it.setAnalyzer(cameraExecutor, analyzer) }

                provider.unbindAll()
                provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageAnalysis
                )
            } catch (e: Exception) {
                viewModel.setErrorMessage("Ошибка запуска камеры: ${e.message}")
                cameraRequested = false
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onPause() {
        super.onPause()
        paused = true
        // Поворот/сворачивание не должны оставлять замер или видеоразбор в фоне.
        viewModel.stopAnalysis()
        releaseCamera()
        tiltSensor.stop()
    }

    override fun onResume() {
        super.onResume()
        if (paused && cameraRequested && !isFinishing &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            tiltSensor.start()
            startCamera()
        }
        paused = false
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraStartToken++
        releaseCamera()
        poseAnalyzer?.close()
        poseAnalyzer = null
        voice.shutdown()
        tiltSensor.stop()
        cameraExecutor.shutdown()
    }
}

