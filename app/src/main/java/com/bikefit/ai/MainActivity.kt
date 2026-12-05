package com.bikefit.ai

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.SensorManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import com.bikefit.ai.billing.BillingManager
import com.bikefit.ai.camera.PoseAnalyzer
import com.bikefit.ai.camera.VideoPoseProcessor
import com.bikefit.ai.data.db.BikeFitDatabase
import com.bikefit.ai.data.db.toFitRecommendations
import com.bikefit.ai.data.db.toRiderBikeProfile
import com.bikefit.ai.data.settings.SettingsDataStore
import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.FitRecommendation
import com.bikefit.ai.domain.advisor.FlexibilityLevel
import com.bikefit.ai.domain.advisor.RideGoal
import com.bikefit.ai.domain.advisor.RiderBikeProfile
import com.bikefit.ai.domain.advisor.Status
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.FrontRearPose
import com.bikefit.ai.domain.analysis.LiveAngleStats
import com.bikefit.ai.domain.analysis.TrackedSidePose
import com.bikefit.ai.domain.analysis.TrackerState
import com.bikefit.ai.domain.math.AngleCalculator
import com.bikefit.ai.sensor.TiltSensor
import com.bikefit.ai.ui.ResponsiveScreen
import com.bikefit.ai.voice.VoiceAssistant
import com.bikefit.ai.report.ReportExporter
import com.bikefit.ai.ui.screens.ArVideoRecordScreen
import com.bikefit.ai.ui.screens.ExpressStartScreen
import com.bikefit.ai.ui.screens.HistoryScreen
import com.bikefit.ai.ui.screens.ModeSelectionScreen
import com.bikefit.ai.ui.screens.OnboardingScreen
import com.bikefit.ai.ui.theme.AI_BikeFit_Theme
import com.bikefit.ai.viewmodel.BikeFitUiState
import com.bikefit.ai.viewmodel.BikeFitViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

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
        billing.enableFullAccessForTesting() // тестовый режим: полный доступ без платного замера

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
                        viewModel.selectAngle(angle)
                        // Не пересоздаём камеру при смене ракурса: только обновляем режим анализа.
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

@Composable
fun AppRoot(
    viewModel: BikeFitViewModel,
    settings: SettingsDataStore,
    billing: BillingManager,
    voice: VoiceAssistant,
    darkTheme: Boolean,
    onPreviewView: (PreviewView?) -> Unit,
    onOpenCamera: (Boolean) -> Unit,
    onSelectAngle: (CameraAngle) -> Unit,
    onPickVideo: () -> Unit,
    onGenerateReport: () -> Unit,
    onStartMeasurement: () -> Boolean,
    onStop: () -> Unit
) {
    val onboardingDone by settings.onboardingCompleted.collectAsState(initial = false)
    val scope = rememberCoroutineScope()

    if (!onboardingDone) {
        OnboardingScreen { accepted ->
            scope.launch(Dispatchers.IO) { settings.completeOnboarding(accepted) }
        }
    } else {
        MainScreen(
            viewModel = viewModel,
            settings = settings,
            billing = billing,
            voice = voice,
            darkTheme = darkTheme,
            onToggleDarkTheme = {
                scope.launch(Dispatchers.IO) { settings.setDarkTheme(!darkTheme) }
            },
            onPreviewView = onPreviewView,
            onOpenCamera = onOpenCamera,
            onSelectAngle = onSelectAngle,
            onPickVideo = onPickVideo,
            onGenerateReport = onGenerateReport,
            onStartMeasurement = onStartMeasurement,
            onStop = onStop
        )
    }
}

/** Экраны приложения: используется для истории и восстановленного отчёта. */
enum class AppScreen { HOME, EXPRESS_INPUT, INPUT, CAMERA, REPORT, HISTORY, AR_VIDEO }

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun MainScreen(
    viewModel: BikeFitViewModel,
    settings: SettingsDataStore,
    billing: BillingManager,
    voice: VoiceAssistant,
    darkTheme: Boolean,
    onToggleDarkTheme: () -> Unit,
    onPreviewView: (PreviewView?) -> Unit,
    onOpenCamera: (Boolean) -> Unit,
    onSelectAngle: (CameraAngle) -> Unit,
    onPickVideo: () -> Unit,
    onGenerateReport: () -> Unit,
    onStartMeasurement: () -> Boolean,
    onStop: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val sessions by viewModel.history.collectAsState(initial = emptyList())
    val context = LocalContext.current
    val exporter = remember { ReportExporter(context) }
    var screen by remember { mutableStateOf(AppScreen.HOME) }
    var expressMode by remember { mutableStateOf(false) }

    val finished = screen == AppScreen.CAMERA && !state.isRecording && !state.isLoading &&
        state.recommendations.isNotEmpty()

    LaunchedEffect(finished) {
        if (finished) {
            screen = AppScreen.REPORT
            onStop()
        }
    }

    // Экспресс: после 10-секундного замера сразу строим отчёт без ручной кнопки.
    LaunchedEffect(
        expressMode,
        state.capturedAngles.size,
        state.isRecording,
        state.isCountingDown,
        state.recommendations.size
    ) {
        if (expressMode && state.capturedAngles.isNotEmpty() &&
            !state.isRecording && !state.isCountingDown && state.recommendations.isEmpty()
        ) {
            onGenerateReport()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            if (screen == AppScreen.HOME || screen == AppScreen.INPUT) {
                TopAppBar(
                    title = { Text("AI BikeFit Assistant", maxLines = 1, softWrap = false) },
                    actions = {
                        // История замеров и переключатель тёмной / светлой темы.
                        TextButton(onClick = { screen = AppScreen.HISTORY }) { Text("История замеров") }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (darkTheme) "Тёмная тема" else "Светлая тема",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Switch(checked = darkTheme, onCheckedChange = { onToggleDarkTheme() })
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            // Ошибки импорта и замера показываем по центру экрана, а не мелкой плашкой.
            state.errorMessage?.let { error ->
                AlertDialog(
                    onDismissRequest = { viewModel.clearErrorMessage() },
                    title = { Text("Ошибка") },
                    text = { Text(error) },
                    confirmButton = {
                        Button(onClick = { viewModel.clearErrorMessage() }) { Text("ОК") }
                    }
                )
            }

            when (screen) {
                AppScreen.HOME -> ModeSelectionScreen(
                    onExpressFit = { expressMode = true; screen = AppScreen.EXPRESS_INPUT },
                    onFull4dFit = { expressMode = false; screen = AppScreen.INPUT },
                    onArVideo = { expressMode = false; screen = AppScreen.AR_VIDEO }
                )
                AppScreen.EXPRESS_INPUT -> ExpressStartScreen(
                    initialProfile = viewModel.currentProfile,
                    initialRideGoal = state.rideGoal,
                    onBack = { screen = AppScreen.HOME },
                    onStart = { profile, goal ->
                        expressMode = true
                        viewModel.setRideGoal(goal)
                        viewModel.saveProfile(profile)
                        viewModel.selectAngle(CameraAngle.RIGHT_SIDE)
                        screen = AppScreen.CAMERA
                        onOpenCamera(true)
                    }
                )
                AppScreen.AR_VIDEO -> ArVideoRecordScreen(
                    onBack = { screen = AppScreen.HOME }
                )
                AppScreen.CAMERA -> CameraAndAnalysisScreen(
                    state = state,
                    onPreviewView = onPreviewView,
                    onSelectAngle = onSelectAngle,
                    onPickVideo = onPickVideo,
                    onGenerateReport = onGenerateReport,
                    onStart = onStartMeasurement,
                    onSetPrepSeconds = { viewModel.setPrepSeconds(it) },
                    onResetLiveStats = viewModel::resetLiveStats,
                    expressMode = expressMode,
                    onStop = {
                        screen = if (expressMode) AppScreen.EXPRESS_INPUT else AppScreen.INPUT
                        onStop()
                    }
                )
                AppScreen.REPORT -> ReportScreen(
                    state = state,
                    onRestart = {
                        viewModel.resetAnalysis()
                        screen = AppScreen.CAMERA
                        onOpenCamera(expressMode)
                    },
                    onEditProfile = {
                        viewModel.resetAnalysis()
                        screen = if (expressMode) AppScreen.EXPRESS_INPUT else AppScreen.INPUT
                        onStop()
                    },
                    onBack = {
                        onStop()
                        screen = AppScreen.HOME
                    },
                    onExportPdf = {
                        try {
                            val file = exporter.export(
                                state.reportTimestampMs.takeIf { it != 0L }
                                    ?: System.currentTimeMillis(),
                                viewModel.currentProfile,
                                state.recommendations
                            )
                            ReportExporter.sharePdf(context, file)
                        } catch (e: Exception) {
                            Toast.makeText(
                                context,
                                "Ошибка экспорта PDF: ${e.message}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )
                AppScreen.HISTORY -> HistoryScreen(
                    sessions = sessions,
                    onBack = { screen = AppScreen.HOME },
                    onOpenSession = { session ->
                        viewModel.openSession(session)
                        screen = AppScreen.REPORT
                    },
                    onDelete = { id -> viewModel.deleteSession(id) },
                    onDeleteAll = { viewModel.deleteAllSessions() },
                    onSharePdf = { session ->
                        try {
                            val file = exporter.export(
                                session.timestampMs,
                                session.profileJson.toRiderBikeProfile(),
                                session.recommendationsJson.toFitRecommendations()
                            )
                            ReportExporter.sharePdf(context, file)
                        } catch (e: Exception) {
                            Toast.makeText(
                                context,
                                "Ошибка экспорта PDF: ${e.message}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )
                AppScreen.INPUT -> InputAndStartScreen(
                    billing = billing,
                    initialProfile = viewModel.currentProfile,
                    initialRideGoal = state.rideGoal,
                    onStart = { profile, goal ->
                        expressMode = false
                        viewModel.setRideGoal(goal)
                        viewModel.saveProfile(profile)
                        screen = AppScreen.CAMERA
                        onOpenCamera(false)
                    },
                    onHistory = { screen = AppScreen.HISTORY },
                    onBack = { screen = AppScreen.HOME }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InputAndStartScreen(
    billing: BillingManager,
    initialProfile: RiderBikeProfile,
    initialRideGoal: RideGoal = RideGoal.BALANCED,
    onStart: (RiderBikeProfile, RideGoal) -> Unit,
    onHistory: () -> Unit,
    onBack: () -> Unit
) {
    var rideGoal by remember { mutableStateOf(initialRideGoal) }
    var height by remember { mutableStateOf(initialProfile.heightMm.toString()) }
    var inseam by remember { mutableStateOf(initialProfile.inseamMm.toString()) }
    var torso by remember { mutableStateOf(initialProfile.torsoMm?.toString().orEmpty()) }
    var arm by remember { mutableStateOf(initialProfile.armMm?.toString().orEmpty()) }
    var crank by remember { mutableStateOf(initialProfile.crankLengthMm.toString()) }
    var stack by remember { mutableStateOf(initialProfile.frameStackMm?.toString().orEmpty()) }
    var reach by remember { mutableStateOf(initialProfile.frameReachMm?.toString().orEmpty()) }
    var stem by remember { mutableStateOf(initialProfile.stemLengthMm.toString()) }
    var stemAngle by remember { mutableStateOf(initialProfile.stemAngleDeg.toString()) }
    var spacers by remember { mutableStateOf(initialProfile.spacersHeightMm.toString()) }
    var licenseKey by remember { mutableStateOf("") }
    var premium by remember { mutableStateOf(billing.isPremiumUnlocked()) }
    var expandedBike by remember { mutableStateOf(false) }
    var expandedFlex by remember { mutableStateOf(false) }
    var showInseamHelp by remember { mutableStateOf(false) }
    var geometryExpanded by remember { mutableStateOf(false) }
    val crankPresets = listOf("165", "170", "172.5", "175")
    var bikeType by remember { mutableStateOf(initialProfile.bikeType) }
    var flexibility by remember { mutableStateOf(initialProfile.flexibility) }
    var validationError by remember { mutableStateOf<String?>(null) }

    ResponsiveScreen(modifier = Modifier.fillMaxSize(), contentMaxWidth = 720.dp) { _ ->
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("AI BikeFit Assistant", style = MaterialTheme.typography.headlineMedium, maxLines = 1, softWrap = false)
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
            Text("← Назад к выбору режима")
        }
        Text(
            "Введите параметры райдера и велосипеда. Диапазоны проверяются автоматически.",
            style = MaterialTheme.typography.bodyMedium
        )

        // Цель посадки: сдвигает норму наклона спины (COMFORT +4°, AERO -4°).
        Text("Цель посадки", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = rideGoal == RideGoal.COMFORT,
                onClick = { rideGoal = RideGoal.COMFORT },
                label = { Text("Комфорт / Дальняк") }
            )
            FilterChip(
                selected = rideGoal == RideGoal.BALANCED,
                onClick = { rideGoal = RideGoal.BALANCED },
                label = { Text("Баланс") }
            )
            FilterChip(
                selected = rideGoal == RideGoal.AERO,
                onClick = { rideGoal = RideGoal.AERO },
                label = { Text("Спорт / Аэро") }
            )
        }

        NumericField(height, { height = it }, "Рост, мм (1400–2100)")
        // Инсим + подсказка «?» как замерить.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.weight(1f)) {
                NumericField(inseam, { inseam = it }, "Инсим, мм (600–1050)")
            }
            IconButton(onClick = { showInseamHelp = true }) {
                Text("?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        }
        if (showInseamHelp) {
            AlertDialog(
                onDismissRequest = { showInseamHelp = false },
                title = { Text("Как измерить инсим") },
                text = {
                    Text("Встаньте спиной к стене без обуви, зажмите книгу между ног до упора и измерьте расстояние от пола до верхнего края книги.")
                },
                confirmButton = {
                    TextButton(onClick = { showInseamHelp = false }) { Text("Понятно") }
                }
            )
        }

        ExposedDropdownMenuBox(
            expanded = expandedFlex,
            onExpandedChange = { expandedFlex = !expandedFlex }
        ) {
            OutlinedTextField(
                value = flexibilityLabel(flexibility),
                onValueChange = {},
                readOnly = true,
                label = { Text("Гибкость") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandedFlex) },
                modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable, true)
            )
            ExposedDropdownMenu(expanded = expandedFlex, onDismissRequest = { expandedFlex = false }) {
                FlexibilityLevel.entries.forEach { level ->
                    DropdownMenuItem(
                        text = { Text(flexibilityLabel(level)) },
                        onClick = { flexibility = level; expandedFlex = false }
                    )
                }
            }
        }

        ExposedDropdownMenuBox(
            expanded = expandedBike,
            onExpandedChange = { expandedBike = !expandedBike }
        ) {
            OutlinedTextField(
                value = bikeTypeLabel(bikeType),
                onValueChange = {},
                readOnly = true,
                label = { Text("Тип велосипеда") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandedBike) },
                modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable, true)
            )
            ExposedDropdownMenu(expanded = expandedBike, onDismissRequest = { expandedBike = false }) {
                BikeType.entries.forEach { type ->
                    DropdownMenuItem(
                        text = { Text(bikeTypeLabel(type)) },
                        onClick = { bikeType = type; expandedBike = false }
                    )
                }
            }
        }

        // Быстрый выбор длины шатунов + своё значение.
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            crankPresets.forEach { preset ->
                FilterChip(
                    selected = crank == preset,
                    onClick = { crank = preset },
                    label = { Text("$preset мм") }
                )
            }
            FilterChip(
                selected = crank !in crankPresets,
                onClick = { crank = "" },
                label = { Text("Свот") }
            )
        }
        NumericField(crank, { crank = it }, "Длина шатунов, мм (160–175)")

        // Сворачиваемая секция опциональных параметров рамы и кокпита.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { geometryExpanded = !geometryExpanded }
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Дополнительные параметры рамы и кокпита (опционально)",
                style = MaterialTheme.typography.titleSmall
            )
            Text(if (geometryExpanded) "в–І" else "в–ј")
        }
        AnimatedVisibility(visible = geometryExpanded) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                NumericField(torso, { torso = it }, "Длина торса, мм (опц., 400–700)")
                NumericField(arm, { arm = it }, "Длина рук, мм (опц., 500–850)")
                NumericField(stack, { stack = it }, "Stack рамы, мм (опц., 480–640)")
                NumericField(reach, { reach = it }, "Reach рамы, мм (опц., 350–430)")
                NumericField(stem, { stem = it }, "Длина выноса, мм (60–140)")
                NumericField(stemAngle, { stemAngle = it }, "Угол выноса, ° (−17…17)")
                NumericField(spacers, { spacers = it }, "Кольца под выносом, мм (0–40)")
            }
        }

        validationError?.let { error ->
            Text(text = error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        Spacer(Modifier.height(4.dp))

        Button(
            onClick = {
                val errors = buildList {
                    checkInt(height, 1400, 2100, "Рост")?.let(::add)
                    checkInt(inseam, 600, 1050, "Инсим")?.let(::add)
                    checkOptionalInt(torso, 400, 700, "Торс")?.let(::add)
                    checkOptionalInt(arm, 500, 850, "Руки")?.let(::add)
                    checkDouble(crank, 160.0, 175.0, "Шатуны")?.let(::add)
                    checkOptionalInt(stack, 480, 640, "Stack")?.let(::add)
                    checkOptionalInt(reach, 350, 430, "Reach")?.let(::add)
                    checkInt(stem, 60, 140, "Вынос")?.let(::add)
                    checkInt(stemAngle, -17, 17, "Угол выноса")?.let(::add)
                    checkInt(spacers, 0, 40, "Кольца")?.let(::add)
                }
                if (errors.isEmpty()) {
                    validationError = null
                    onStart(
                        RiderBikeProfile(
                            heightMm = height.toInt(),
                            inseamMm = inseam.toInt(),
                            torsoMm = torso.toIntOrNull(),
                            armMm = arm.toIntOrNull(),
                            flexibility = flexibility,
                            bikeType = bikeType,
                            crankLengthMm = crank.toDouble(),
                            frameStackMm = stack.toIntOrNull(),
                            frameReachMm = reach.toIntOrNull(),
                            stemLengthMm = stem.toInt(),
                            stemAngleDeg = stemAngle.toInt(),
                            spacersHeightMm = spacers.toInt()
                        ),
                        rideGoal
                    )
                } else {
                    validationError = errors.joinToString("; ")
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Перейти к камере")
        }

        OutlinedButton(onClick = onHistory, modifier = Modifier.fillMaxWidth()) {
            Text("История замеров")
        }

        Spacer(Modifier.height(8.dp))
        Text("Монетизация (заглушка RuStore Pay)", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = licenseKey,
            onValueChange = { licenseKey = it },
            label = { Text("Ключ активации BIKEFIT-XXXX-XXXX") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { premium = billing.activateKey(licenseKey) }) {
                Text("Активировать")
            }
            Text(
                text = if (premium) "Премиум активен" else if (billing.isTrialAvailable()) "Доступен пробный замер" else "Пробный замер использован",
                modifier = Modifier.align(Alignment.CenterVertically),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
    }
}

private fun flexibilityLabel(level: FlexibilityLevel): String = when (level) {
    FlexibilityLevel.LOW -> "Низкая"
    FlexibilityLevel.MEDIUM -> "Средняя"
    FlexibilityLevel.HIGH -> "Высокая"
}

private fun bikeTypeLabel(type: BikeType): String = when (type) {
    BikeType.ROAD -> "Шоссе"
    BikeType.GRAVEL -> "Гравий"
    BikeType.MTB -> "MTB"
}

@Composable
private fun NumericField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )
}

private fun checkInt(value: String, min: Int, max: Int, name: String): String? {
    val number = value.toIntOrNull() ?: return "$name: enter a whole number"
    return if (number in min..max) null else "$name: range $min-$max"
}
private fun checkOptionalInt(value: String, min: Int, max: Int, name: String): String? {
    if (value.isBlank()) return null
    return checkInt(value, min, max, name)
}

private fun checkDouble(value: String, min: Double, max: Double, name: String): String? {
    val number = value.toDoubleOrNull() ?: return "$name: enter a number"
    return if (number in min..max) null else "$name: range ${min.toInt()}-${max.toInt()}"
}

@Composable
fun CameraAndAnalysisScreen(
    state: BikeFitUiState,
    onPreviewView: (PreviewView?) -> Unit,
    onSelectAngle: (CameraAngle) -> Unit,
    onPickVideo: () -> Unit,
    onGenerateReport: () -> Unit,
    onStart: () -> Boolean,
    onStop: () -> Unit,
    onSetPrepSeconds: (Int) -> Unit = {},
    onResetLiveStats: () -> Unit = {},
    expressMode: Boolean = false
) {
    val context = LocalContext.current
    val sideLockedPose = state.lastTrackedPose?.takeIf { it.isLocked }
    val isSideAngle = state.selectedAngle == CameraAngle.RIGHT_SIDE ||
        state.selectedAngle == CameraAngle.LEFT_SIDE
    val personInFrame = if (isSideAngle) sideLockedPose != null else state.lastFrontRearPose != null
    val livePose = sideLockedPose?.frame
    val kneeDeg = livePose?.let { AngleCalculator.calculateAngle(it.hip, it.knee, it.ankle) }
    val hipDeg = livePose?.let { AngleCalculator.calculateAngle(it.shoulder, it.hip, it.knee) }
    val spineDeg = livePose?.let { AngleCalculator.calculateTorsoAngle(it.hip, it.shoulder) }
    var showAngles by remember { mutableStateOf(true) }
    BoxWithConstraints(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        // Авто-адаптация под ориентацию/размер: в ландшафте панель действий уходит на бок.
        val isLandscape = maxWidth > maxHeight
        val captureActive = state.isCountingDown || state.isRecording
        val importingVideo = state.importProgress != null
        val isLevelOk = kotlin.math.abs(state.currentTiltDegrees) <= 2.0f
        AndroidView(
            factory = { ctx -> PreviewView(ctx).also(onPreviewView) },
            modifier = Modifier.fillMaxSize()
        )
        DisposableEffect(Unit) {
            onDispose { onPreviewView(null) }
        }

        SkeletonOverlay(
            frontRearPose = state.lastFrontRearPose,
            imageWidth = state.imageWidth,
            imageHeight = state.imageHeight,
            trackedPose = state.lastTrackedPose,
            isSideAngle = isSideAngle,
            liveAngleStats = state.liveAngleStats,
            showAngles = showAngles
        )

        // HUD с текущими углами: показываем только при захваченном трекере и валидных углах.
        val hasValidAngles = listOfNotNull(kneeDeg, hipDeg, spineDeg).any { it > 0f }
        if (sideLockedPose != null && sideLockedPose.isLocked && isSideAngle && livePose != null && hasValidAngles) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 8.dp, end = 12.dp),
                shape = RoundedCornerShape(16.dp),
                color = Color(0x99000000)
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        text = "Колено: ${kneeDeg?.toInt() ?: 0}°",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = "Бедро: ${hipDeg?.toInt() ?: 0}°",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = "Спина: ${spineDeg?.toInt() ?: 0}°",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }

        // Компактная подсказка; полноценная верхняя шторка не перекрывает камеру.
        state.wrongSideHint?.let { hint ->
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp, start = 12.dp, end = 12.dp)
                    .widthIn(max = 560.dp),
                shape = RoundedCornerShape(12.dp),
                color = Color(0xCCB71C1C)
            ) {
                Text(
                    text = hint,
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        // Адаптивная нижняя панель: при замере скрываем необязательные настройки.
        Surface(
            modifier = Modifier
                .align(if (isLandscape) Alignment.CenterEnd else Alignment.BottomCenter)
                .widthIn(max = if (isLandscape) 360.dp else 640.dp)
                .fillMaxWidth()
                .heightIn(
                    max = if (isLandscape) {
                        (maxHeight - 16.dp).coerceAtLeast(120.dp)
                    } else {
                        (maxHeight * 0.48f).coerceIn(180.dp, 560.dp)
                    }
                )
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            tonalElevation = 3.dp
        ) {
            Column(
                modifier = Modifier
                    .padding(10.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (!captureActive && !importingVideo) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            color = if (isLevelOk) Color(0xAA1B5E20) else Color(0xAAB71C1C)
                        ) {
                            Text(
                                text = if (isLevelOk) "Уровень OK" else "Уровень ${"%.1f".format(state.currentTiltDegrees)}°",
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            color = if (personInFrame) Color(0xAA1B5E20) else Color(0xAAB71C1C)
                        ) {
                            Text(
                                text = if (personInFrame) "В кадре" else "Встаньте в кадр",
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                if (!expressMode && !captureActive && !importingVideo) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CameraAngle.values().forEachIndexed { index, angle ->
                            val captured = angle in state.capturedAngles
                            FilterChip(
                                selected = state.selectedAngle == angle,
                                onClick = { onSelectAngle(angle) },
                                label = { Text(if (captured) "${index + 1}. ${angle.label} ✓" else "${index + 1}. ${angle.label}") }
                            )
                        }
                    }
                }

                if (!captureActive && !importingVideo) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Подготовка", style = MaterialTheme.typography.labelSmall)
                        listOf(0, 5, 10, 15).forEach { sec ->
                            FilterChip(
                                selected = state.prepSeconds == sec,
                                onClick = { onSetPrepSeconds(sec) },
                                enabled = !state.isCountingDown && !state.isRecording,
                                label = { Text("$sec с") }
                            )
                        }
                    }
                }

                if (captureActive) {
                    Text(
                        text = if (state.isCountingDown) {
                            "Займите посадку: ${state.prepSecondsLeft} сек..."
                        } else {
                            "Крутите педали: ${state.secondsLeft} сек..."
                        },
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                if (!importingVideo) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = showAngles,
                            onClick = { showAngles = !showAngles },
                            label = { Text("Углы") }
                        )
                        OutlinedButton(
                            onClick = onResetLiveStats,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("Сброс ▲/▼", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                if (importingVideo) {
                    Text(
                        text = "Анализ видео: ${((state.importProgress ?: 0f) * 100).toInt()}%",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                if (!captureActive && !importingVideo) {
                    Button(
                        onClick = {
                            if (!onStart()) {
                                Toast.makeText(
                                    context,
                                    "Замер не запущен: встаньте в кадр целиком, выровняйте телефон или проверьте лимит замеров",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        enabled = isLevelOk && personInFrame,
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) { Text("Начать замер (10 сек)") }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!importingVideo) {
                        OutlinedButton(
                            onClick = onPickVideo,
                            enabled = !captureActive,
                            modifier = Modifier.weight(1f)
                        ) { Text(if (isLandscape) "Видео" else "Из галереи") }
                    }
                    OutlinedButton(onClick = onStop, modifier = Modifier.weight(1f)) {
                        Text(if (captureActive) "Стоп" else "Назад")
                    }
                }

                if (!expressMode && !captureActive && !importingVideo) {
                    Button(
                        onClick = onGenerateReport,
                        enabled = state.capturedAngles.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Рассчитать посадку (${state.capturedAngles.size}/4)")
                    }
                }
            }
        }
    }
}

/** Оверлей скелета: линии рисуются только при валидном захвате трекера. */
@Composable
fun SkeletonOverlay(
    frontRearPose: com.bikefit.ai.domain.analysis.FrontRearPose? = null,
    imageWidth: Int,
    imageHeight: Int,
    tiltDegrees: Float = 0f,
    secondsLeft: Int = 10,
    isRecording: Boolean = false,
    onStartClick: (() -> Boolean)? = null,
    trackedPose: TrackedSidePose? = null,
    isSideAngle: Boolean = true,
    liveAngleStats: LiveAngleStats? = null,
    showAngles: Boolean = false
) {
    val sideLocked = isSideAngle && trackedPose != null && trackedPose.isLocked
    val frontRearValid = !isSideAngle && frontRearPose != null
    val personInFrame = sideLocked || frontRearValid
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (!personInFrame) {
                val ghost = Color(0x88FFFFFF)
                val dash = PathEffect.dashPathEffect(floatArrayOf(16f, 12f), 0f)
                val zoneW = size.width * 0.55f
                val zoneH = size.height * 0.72f
                val zoneTopLeft = Offset((size.width - zoneW) / 2f, (size.height - zoneH) / 2f)
                drawRoundRect(
                    color = ghost,
                    topLeft = zoneTopLeft,
                    size = Size(zoneW, zoneH),
                    cornerRadius = CornerRadius(24f, 24f),
                    style = Stroke(width = 4f, pathEffect = dash)
                )
                val wheelR = zoneH * 0.18f
                val wheelY = zoneTopLeft.y + zoneH * 0.72f
                drawCircle(ghost, wheelR, Offset(zoneTopLeft.x + zoneW * 0.22f, wheelY), style = Stroke(width = 4f, pathEffect = dash))
                drawCircle(ghost, wheelR, Offset(zoneTopLeft.x + zoneW * 0.78f, wheelY), style = Stroke(width = 4f, pathEffect = dash))
                drawLine(
                    ghost,
                    Offset(zoneTopLeft.x + zoneW * 0.22f, wheelY),
                    Offset(zoneTopLeft.x + zoneW * 0.55f, zoneTopLeft.y + zoneH * 0.45f),
                    strokeWidth = 4f,
                    pathEffect = dash
                )
                drawLine(
                    ghost,
                    Offset(zoneTopLeft.x + zoneW * 0.78f, wheelY),
                    Offset(zoneTopLeft.x + zoneW * 0.55f, zoneTopLeft.y + zoneH * 0.45f),
                    strokeWidth = 4f,
                    pathEffect = dash
                )
            }

            if (imageWidth <= 0 || imageHeight <= 0) return@Canvas
            val sourceAspect = imageWidth.toFloat() / imageHeight
            val targetAspect = size.width / size.height
            val scaledWidth: Float
            val scaledHeight: Float
            if (sourceAspect > targetAspect) {
                scaledHeight = size.height
                scaledWidth = size.height * sourceAspect
            } else {
                scaledWidth = size.width
                scaledHeight = size.width / sourceAspect
            }
            val offsetX = (size.width - scaledWidth) / 2f
            val offsetY = (size.height - scaledHeight) / 2f
            fun mapPt(p: android.graphics.PointF) = Offset(
                offsetX + p.x / imageWidth * scaledWidth,
                offsetY + p.y / imageHeight * scaledHeight
            )

            // Боковой режим: рисуем скелет только когда трекер захватил человека (isLocked).
            if (sideLocked) {
                val p = trackedPose!!.frame
                val armChain = listOf(p.wrist, p.elbow, p.shoulder).map(::mapPt)
                val bodyChain = listOf(p.shoulder, p.hip, p.knee, p.ankle).map(::mapPt)
                for (chain in listOf(armChain, bodyChain)) {
                    for (i in 0 until chain.lastIndex) {
                        drawLine(Color(0xFF00E676), chain[i], chain[i + 1], strokeWidth = 10f)
                    }
                }
                armChain.forEach { drawCircle(Color.White, radius = 14f, center = it) }
                bodyChain.drop(1).forEach { drawCircle(Color.White, radius = 14f, center = it) }

                if (showAngles) {
                    val stats = liveAngleStats
                    val kneeCurrent = AngleCalculator.calculateAngle(p.hip, p.knee, p.ankle)
                    val hipCurrent = AngleCalculator.calculateAngle(p.shoulder, p.hip, p.knee)
                    val elbowCurrent = AngleCalculator.calculateAngle(p.shoulder, p.elbow, p.wrist)
                    val shoulderCurrent = AngleCalculator.calculateAngle(p.hip, p.shoulder, p.elbow)

                    val placed = mutableListOf<android.graphics.RectF>()
                    val density = density
                    val baseOffset = 40f * density

                    fun drawBadge(anchor: Offset, a: Offset, b: Offset, c: Offset, current: Float, maxV: Float?, minV: Float?) {
                        // Биссектриса угла сустава, направленная наружу от сгиба.
                        val ba = Offset(a.x - b.x, a.y - b.y)
                        val bc = Offset(c.x - b.x, c.y - b.y)
                        val baLen = kotlin.math.sqrt(ba.x * ba.x + ba.y * ba.y).coerceAtLeast(1f)
                        val bcLen = kotlin.math.sqrt(bc.x * bc.x + bc.y * bc.y).coerceAtLeast(1f)
                        var bis = Offset(ba.x / baLen + bc.x / bcLen, ba.y / baLen + bc.y / bcLen)
                        val bisLen = kotlin.math.sqrt(bis.x * bis.x + bis.y * bis.y)
                        if (bisLen < 0.001f) bis = Offset(-1f, -1f) else bis = Offset(bis.x / bisLen, bis.y / bisLen)

                        val cardW = 54f * density
                        val cardH = 42f * density
                        var offset = baseOffset
                        var rect: android.graphics.RectF
                        var tries = 0
                        do {
                            val center = Offset(anchor.x + bis.x * offset, anchor.y + bis.y * offset)
                            val left = center.x - cardW / 2f
                            val top = center.y - cardH / 2f
                            rect = android.graphics.RectF(left, top, left + cardW, top + cardH)
                            val overlap = placed.any { android.graphics.RectF.intersects(it, rect) }
                            if (!overlap) break
                            offset += 22f * density
                            tries++
                        } while (tries < 6)
                        placed.add(rect)

                        // Выноска до сустава.
                        drawLine(
                            color = Color(0xCCFFFFFF),
                            start = anchor,
                            end = Offset(rect.centerX(), rect.centerY()),
                            strokeWidth = 2f
                        )
                        drawRoundRect(
                            color = Color(0xCC121417),
                            topLeft = Offset(rect.left, rect.top),
                            size = Size(rect.width(), rect.height()),
                            cornerRadius = CornerRadius(8f * density, 8f * density)
                        )
                        drawContext.canvas.nativeCanvas.apply {
                            val maxText = if (maxV != null) "\u25B2 ${maxV.toInt()}\u00B0" else "\u25B2 --"
                            val curText = "${current.toInt()}\u00B0"
                            val minText = if (minV != null) "\u25BC ${minV.toInt()}\u00B0" else "\u25BC --"
                            val paintMax = android.graphics.Paint().apply {
                                color = android.graphics.Color.parseColor("#4ADE80")
                                textSize = 10f * density
                                isAntiAlias = true
                            }
                            val paintCur = android.graphics.Paint().apply {
                                color = android.graphics.Color.WHITE
                                textSize = 13f * density
                                isFakeBoldText = true
                                isAntiAlias = true
                            }
                            val paintMin = android.graphics.Paint().apply {
                                color = android.graphics.Color.parseColor("#FACC15")
                                textSize = 10f * density
                                isAntiAlias = true
                            }
                            val cx = rect.centerX()
                            fun drawCentered(text: String, y: Float, paint: android.graphics.Paint) {
                                val tw = paint.measureText(text)
                                drawText(text, cx - tw / 2f, y, paint)
                            }
                            drawCentered(maxText, rect.top + 12f * density, paintMax)
                            drawCentered(curText, rect.top + 25f * density, paintCur)
                            drawCentered(minText, rect.top + 37f * density, paintMin)
                        }
                    }

                    val shoulderPt = mapPt(p.shoulder)
                    val elbowPt = mapPt(p.elbow)
                    val wristPt = mapPt(p.wrist)
                    val hipPt = mapPt(p.hip)
                    val kneePt = mapPt(p.knee)
                    val anklePt = mapPt(p.ankle)

                    drawBadge(kneePt, hipPt, kneePt, anklePt, kneeCurrent, stats?.knee?.maxDeg, stats?.knee?.minDeg)
                    drawBadge(hipPt, shoulderPt, hipPt, kneePt, hipCurrent, stats?.hip?.maxDeg, stats?.hip?.minDeg)
                    drawBadge(elbowPt, shoulderPt, elbowPt, wristPt, elbowCurrent, stats?.elbow?.maxDeg, stats?.elbow?.minDeg)
                    drawBadge(shoulderPt, hipPt, shoulderPt, elbowPt, shoulderCurrent, stats?.shoulder?.maxDeg, stats?.shoulder?.minDeg)
                }
            }

            // Фронт/тыл: сохраняем текущую проверку валидности (двусторонняя поза присутствует).
            if (frontRearValid) {
                val fr = frontRearPose!!
                val leftHip = mapPt(fr.leftHip)
                val rightHip = mapPt(fr.rightHip)
                val leftAnkle = mapPt(fr.leftAnkle)
                val rightAnkle = mapPt(fr.rightAnkle)
                val leftKnee = fr.leftKnee?.let(::mapPt)
                val rightKnee = fr.rightKnee?.let(::mapPt)
                val leftShoulder = fr.leftShoulder?.let(::mapPt)
                val rightShoulder = fr.rightShoulder?.let(::mapPt)

                val ptsLeft = listOfNotNull(leftShoulder, leftHip, leftKnee, leftAnkle)
                val ptsRight = listOfNotNull(rightShoulder, rightHip, rightKnee, rightAnkle)
                for (i in 0 until ptsLeft.lastIndex) {
                    drawLine(Color(0xFF00E676), ptsLeft[i], ptsLeft[i + 1], strokeWidth = 10f)
                }
                for (i in 0 until ptsRight.lastIndex) {
                    drawLine(Color(0xFF00E676), ptsRight[i], ptsRight[i + 1], strokeWidth = 10f)
                }
                drawLine(Color(0xFFFFFFFF), leftHip, leftAnkle, strokeWidth = 3f, alpha = 0.35f)
                drawLine(Color(0xFFFFFFFF), rightHip, rightAnkle, strokeWidth = 3f, alpha = 0.35f)
                drawLine(Color(0xFF00E676), leftHip, rightHip, strokeWidth = 8f)
                listOfNotNull(leftShoulder, rightShoulder, leftHip, rightHip, leftKnee, rightKnee, leftAnkle, rightAnkle).forEach {
                    drawCircle(Color.White, radius = 12f, center = it)
                }
            }
        }

        if (!personInFrame) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp, start = 12.dp, end = 12.dp),
                shape = RoundedCornerShape(16.dp),
                color = Color(0x99000000)
            ) {
                Text(
                    text = "Встаньте в кадр полностью, на расстоянии 2–2.5 м",
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}

@Composable
fun ReportScreen(
    state: BikeFitUiState,
    onRestart: () -> Unit,
    onEditProfile: () -> Unit,
    onBack: () -> Unit,
    onExportPdf: () -> Unit
) {
    ResponsiveScreen(modifier = Modifier.fillMaxSize(), contentMaxWidth = 720.dp) { _ ->
    Column(
        modifier = Modifier.fillMaxSize().imePadding().navigationBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "Результаты подгонки",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        state.errorMessage?.let { message ->
            Text(text = message, color = MaterialTheme.colorScheme.error)
        }

        if (state.recommendations.isEmpty() && state.errorMessage == null) {
            Text("Недостаточно данных для отчёта. Снимите хотя бы один ракурс.")
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(state.recommendations) { rec -> RecommendationCard(rec) }
        }

        WhatIfCalculator(state.recommendations)

        OutlinedButton(onClick = onExportPdf, modifier = Modifier.fillMaxWidth()) {
            Text("Скачать / Поделиться PDF")
        }
        Button(onClick = onRestart, modifier = Modifier.fillMaxWidth()) {
            Text("Повторить замер")
        }
        OutlinedButton(onClick = onEditProfile, modifier = Modifier.fillMaxWidth()) {
            Text("Изменить параметры велосипеда")
        }
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
            Text("Назад")
        }
    }
    }
}

/** Коэффициент прогноза колена: ° за 1 мм высоты седла. */
private const val KNEE_MM_TO_DEG = 0.4f

/** Коэффициент прогноза спины: ° изменения угла корпуса за 1 мм высоты руля/кольца. */
private const val SPINE_MM_TO_DEG = 0.4f

/** Раскрывающийся мини-калькулятор «Что если?» внизу отчёта. */
@Composable
fun WhatIfCalculator(recommendations: List<FitRecommendation>) {
    var expanded by remember { mutableStateOf(false) }
    var saddleDeltaMm by remember { mutableStateOf(0f) }
    var handlebarDeltaMm by remember { mutableStateOf(0f) }

    val currentKnee = recommendations
        .firstOrNull { it.title.startsWith("Высота седла") }?.measuredDeg?.toFloat() ?: 145f
    val currentSpine = recommendations
        .firstOrNull { it.title.contains("Спина") }?.measuredDeg?.toFloat() ?: 40f

    // Прогноз колена: 1 мм высоты седла ≈ KNEE_MM_TO_DEG° угла в нижней точке.
    val predictedKnee = currentKnee + saddleDeltaMm * KNEE_MM_TO_DEG
    // Прогноз изменения угла спины: подъём руля выпрямляет корпус (угол уменьшается).
    val predictedSpineDelta = -handlebarDeltaMm * SPINE_MM_TO_DEG
    val predictedSpine = currentSpine + predictedSpineDelta

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Что если?", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(if (expanded) "в–І" else "в–ј")
        }
        AnimatedVisibility(visible = expanded) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Изменение высоты седла: ${saddleDeltaMm.toInt()} мм",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = saddleDeltaMm,
                        onValueChange = { saddleDeltaMm = it },
                        valueRange = -20f..20f,
                        steps = 39
                    )
                    Text(
                        "Прогноз колена: ${"%.1f".format(predictedKnee)}° (сейчас ${currentKnee.toInt()}°)",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        "Изменение высоты руля (кольца): ${handlebarDeltaMm.toInt()} мм",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = handlebarDeltaMm,
                        onValueChange = { handlebarDeltaMm = it },
                        valueRange = -20f..20f,
                        steps = 39
                    )
                    Text(
                        "Прогноз спины: ${"%.1f".format(predictedSpine)}° " +
                            "(${if (predictedSpineDelta >= 0) "+" else ""}${"%.1f".format(predictedSpineDelta)}°, сейчас ${currentSpine.toInt()}°)",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
fun RecommendationCard(rec: FitRecommendation) {
    val borderColor = when (rec.status) {
        Status.OPTIMAL -> Color(0xFF2E7D32)
        Status.WARNING -> Color(0xFFF9A825)
        Status.CRITICAL -> Color(0xFFC62828)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = borderColor.copy(alpha = 0.1f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    rec.title,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "${rec.measuredDeg}° (норма ${rec.targetRange})",
                    color = borderColor,
                    fontWeight = FontWeight.Bold
                )
            }
            // Горизонтальный индикатор: зелёная зона целевого диапазона + точка измеренного угла.
            RangeIndicator(
                measuredDeg = rec.measuredDeg,
                targetRange = rec.targetRange,
                accentColor = borderColor,
                minTarget = rec.minTarget,
                maxTarget = rec.maxTarget
            )
            Text(rec.advice, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Парсит targetRange вида «140–150°» / «> 70°». null — диапазон не распознан. */
private fun parseTargetRange(range: String): Pair<Float, Float?>? {
    val cleaned = range.replace("°", "").trim()
    if (cleaned.startsWith(">")) {
        val v = cleaned.drop(1).trim().toFloatOrNull() ?: return null
        return v to null
    }
    val parts = cleaned.split("–", "-").map { it.trim() }
    if (parts.size == 2) {
        val a = parts[0].toFloatOrNull()
        val b = parts[1].toFloatOrNull()
        if (a != null && b != null) return a to b
    }
    return null
}

@Composable
fun RangeIndicator(
    measuredDeg: Int,
    targetRange: String,
    accentColor: Color,
    minTarget: Float? = null,
    maxTarget: Float? = null
) {
    val parsed = parseTargetRange(targetRange)
    val measured = measuredDeg.toFloat()
    val targetMin = minTarget ?: parsed?.first
    val targetMax = maxTarget ?: parsed?.second
    val green = Color(0xFF00E676)

    Canvas(modifier = Modifier.fillMaxWidth().height(24.dp)) {
        val trackH = 7f
        val cy = size.height / 2f
        // Масштаб строго targetMin - 15 .. targetMax + 15; измерение не расширяет шкалу.
        var lo = (targetMin ?: measured) - 15f
        var hi = (targetMax ?: targetMin ?: measured) + 15f
        if (hi - lo < 1f) { lo -= 10f; hi += 10f }
        fun x(v: Float) = ((v - lo) / (hi - lo) * size.width).coerceIn(0f, size.width)

        // Серая фоновая полоса.
        drawRoundRect(
            color = Color.Gray.copy(alpha = 0.3f),
            topLeft = Offset(0f, cy - trackH / 2f),
            size = Size(size.width, trackH),
            cornerRadius = CornerRadius(trackH / 2f, trackH / 2f)
        )
        // Зелёная зона целевого диапазона minTarget..maxTarget.
        if (targetMin != null) {
            val gMin = x(targetMin)
            val gMax = x(targetMax ?: hi - 15f)
            val left = kotlin.math.min(gMin, gMax)
            val right = kotlin.math.max(gMin, gMax)
            drawRoundRect(
                color = green.copy(alpha = 0.45f),
                topLeft = Offset(left, cy - trackH),
                size = Size((right - left).coerceAtLeast(2f), trackH * 2f),
                cornerRadius = CornerRadius(trackH, trackH)
            )
        }
        // Белый круг + обводка цвета статуса, позиция строго measuredDeg.
        val marker = Offset(x(measured), cy)
        drawCircle(color = Color.White, radius = 8f, center = marker)
        drawCircle(
            color = accentColor,
            radius = 6f,
            center = marker,
            style = Stroke(width = 3f)
        )
    }
}







