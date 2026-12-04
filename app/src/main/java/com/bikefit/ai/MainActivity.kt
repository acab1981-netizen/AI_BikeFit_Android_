package com.bikefit.ai

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.SensorManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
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
import com.bikefit.ai.data.settings.SettingsDataStore
import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.FitRecommendation
import com.bikefit.ai.domain.advisor.FlexibilityLevel
import com.bikefit.ai.domain.advisor.RiderBikeProfile
import com.bikefit.ai.domain.advisor.Status
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.FrontRearPose
import com.bikefit.ai.sensor.TiltSensor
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
    private var cameraProvider: ProcessCameraProvider? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var poseAnalyzer: PoseAnalyzer? = null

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
        billing = BillingManager()
        billing.enableFullAccessForTesting() // тестовый режим: полный доступ без платного замера

        viewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                return BikeFitViewModel(
                    VideoPoseProcessor(this@MainActivity.applicationContext),
                    BikeFitDatabase.get(this@MainActivity).riderProfileDao()
                ) as T
            }
        })[BikeFitViewModel::class.java]

        val sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        tiltSensor = TiltSensor(sensorManager) { tilt -> viewModel.calculateTiltFromSensor(tilt) }

        setContent {
            AI_BikeFit_Theme {
                AppRoot(
                    viewModel = viewModel,
                    settings = settings,
                    billing = billing,
                    onPreviewView = { previewView = it },
                    onOpenCamera = { openCamera() },
                    onSelectAngle = { angle ->
                        viewModel.selectAngle(angle)
                        if (cameraRequested) startCamera()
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
    private fun openCamera() {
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
                    val view = previewView ?: throw IllegalStateException("Предпросмотр камеры не готов")
                    p.setSurfaceProvider(view.surfaceProvider)
                }

                val analyzer = PoseAnalyzer(viewModel.uiState.value.selectedAngle) { pose, w, h ->
                    // В детектор попадают только кадры активного замера.
                    if (pose != null && viewModel.uiState.value.isRecording) {
                        viewModel.processPoseForCycleDetection(pose)
                    }
                    viewModel.onPoseDetected(pose, w, h)
                }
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
        tiltSensor.stop()
        cameraExecutor.shutdown()
    }
}

@Composable
fun AppRoot(
    viewModel: BikeFitViewModel,
    settings: SettingsDataStore,
    billing: BillingManager,
    onPreviewView: (PreviewView?) -> Unit,
    onOpenCamera: () -> Unit,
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
            billing = billing,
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

@Composable
fun MainScreen(
    viewModel: BikeFitViewModel,
    billing: BillingManager,
    onPreviewView: (PreviewView?) -> Unit,
    onOpenCamera: () -> Unit,
    onSelectAngle: (CameraAngle) -> Unit,
    onPickVideo: () -> Unit,
    onGenerateReport: () -> Unit,
    onStartMeasurement: () -> Boolean,
    onStop: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    var cameraOpen by remember { mutableStateOf(false) }

    val finished = cameraOpen && !state.isRecording && !state.isLoading &&
        state.recommendations.isNotEmpty()

    LaunchedEffect(finished) {
        if (finished) {
            cameraOpen = false
            onStop()
        }
    }

    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            state.errorMessage?.let { error ->
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 80.dp, start = 16.dp, end = 16.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(error, color = MaterialTheme.colorScheme.onErrorContainer)
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            viewModel.resetAnalysis()
                            cameraOpen = false
                            onStop()
                        }) { Text("Вернуться к вводу") }
                    }
                }
            }

            when {
                cameraOpen -> CameraAndAnalysisScreen(
                    state = state,
                    onPreviewView = onPreviewView,
                    onSelectAngle = onSelectAngle,
                    onPickVideo = onPickVideo,
                    onGenerateReport = onGenerateReport,
                    onStart = onStartMeasurement,
                    onStop = {
                        cameraOpen = false
                        onStop()
                    }
                )
                state.recommendations.isNotEmpty() || state.errorMessage != null -> ReportScreen(
                    state = state,
                    onRestart = {
                        viewModel.resetAnalysis()
                        cameraOpen = true
                        onOpenCamera()
                    },
                    onEditProfile = {
                        viewModel.resetAnalysis()
                        cameraOpen = false
                        onStop()
                    }
                )
                else -> InputAndStartScreen(
                    billing = billing,
                    initialProfile = viewModel.currentProfile,
                    onStart = { profile ->
                        viewModel.saveProfile(profile)
                        cameraOpen = true
                        onOpenCamera()
                    }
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
    onStart: (RiderBikeProfile) -> Unit
) {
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
    var bikeType by remember { mutableStateOf(initialProfile.bikeType) }
    var flexibility by remember { mutableStateOf(initialProfile.flexibility) }
    var validationError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("AI BikeFit Assistant", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Введите параметры райдера и велосипеда. Диапазоны проверяются автоматически.",
            style = MaterialTheme.typography.bodyMedium
        )

        NumericField(height, { height = it }, "Рост, мм (1400–2100)")
        NumericField(inseam, { inseam = it }, "Инсим, мм (600–1050)")
        NumericField(torso, { torso = it }, "Длина торса, мм (опц., 400–700)")
        NumericField(arm, { arm = it }, "Длина рук, мм (опц., 500–850)")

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

        NumericField(crank, { crank = it }, "Длина шатунов, мм (160–175)")
        NumericField(stack, { stack = it }, "Stack рамы, мм (опц., 480–640)")
        NumericField(reach, { reach = it }, "Reach рамы, мм (опц., 350–430)")
        NumericField(stem, { stem = it }, "Длина выноса, мм (60–140)")
        NumericField(stemAngle, { stemAngle = it }, "Угол выноса, ° (−17…17)")
        NumericField(spacers, { spacers = it }, "Кольца под выносом, мм (0–40)")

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
                        )
                    )
                } else {
                    validationError = errors.joinToString("; ")
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Перейти к камере")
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
    val number = value.toIntOrNull() ?: return "$name: введите целое число"
    return if (number in min..max) null else "$name: допустимо $min–$max"
}

private fun checkOptionalInt(value: String, min: Int, max: Int, name: String): String? {
    if (value.isBlank()) return null
    return checkInt(value, min, max, name)
}

private fun checkDouble(value: String, min: Double, max: Double, name: String): String? {
    val number = value.toDoubleOrNull() ?: return "$name: введите число"
    return if (number in min..max) null else "$name: допустимо ${min.toInt()}–${max.toInt()}"
}

@Composable
fun CameraAndAnalysisScreen(
    state: BikeFitUiState,
    onPreviewView: (PreviewView?) -> Unit,
    onSelectAngle: (CameraAngle) -> Unit,
    onPickVideo: () -> Unit,
    onGenerateReport: () -> Unit,
    onStart: () -> Boolean,
    onStop: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            factory = { context -> PreviewView(context).also(onPreviewView) },
            modifier = Modifier.fillMaxSize()
        )
        DisposableEffect(Unit) {
            onDispose { onPreviewView(null) }
        }

        SkeletonOverlay(
            pose = state.lastPose,
            frontRearPose = state.lastFrontRearPose,
            imageWidth = state.imageWidth,
            imageHeight = state.imageHeight,
            tiltDegrees = state.currentTiltDegrees,
            secondsLeft = state.secondsLeft,
            isRecording = state.isRecording,
            onStartClick = onStart
        )

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 92.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CameraAngle.values().forEachIndexed { index, angle ->
                FilterChip(
                    selected = state.selectedAngle == angle,
                    onClick = { onSelectAngle(angle) },
                    label = {
                        val text = if (angle in state.capturedAngles) "${index + 1}. ${angle.label} ✓" else "${index + 1}. ${angle.label}"
                        Text(text)
                    }
                )
            }
        }

        state.importProgress?.let { progress ->
            CircularProgressIndicator(
                progress = { progress },
                modifier = Modifier.align(Alignment.Center)
            )
        }

        if (state.isLoading && !state.isRecording) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        }

        if (state.isRecording) {
            Text(
                text = "Крутите педали: ${state.secondsLeft} сек...",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 76.dp)
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(onClick = onStop) {
                Text("Завершить")
            }
            Button(
                onClick = onPickVideo,
                enabled = !state.isRecording && state.importProgress == null
            ) {
                Text("Из галереи")
            }
            Button(
                onClick = onGenerateReport,
                enabled = state.capturedAngles.isNotEmpty()
            ) {
                Text("Рассчитать посадку")
            }
        }
    }
}

/** Оверлей скелета по разделу 7 ТЗ: только ближняя сторона, масштаб кадра, уровень ±2°. */
@Composable
fun SkeletonOverlay(
    pose: com.bikefit.ai.domain.analysis.FramePose?,
    frontRearPose: com.bikefit.ai.domain.analysis.FrontRearPose? = null,
    imageWidth: Int,
    imageHeight: Int,
    tiltDegrees: Float,
    secondsLeft: Int,
    isRecording: Boolean,
    onStartClick: (() -> Boolean)? = null
) {
    val isLevelOk = kotlin.math.abs(tiltDegrees) <= 2.0f
    val context = LocalContext.current

    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (imageWidth > 0 && imageHeight > 0) {
                // PreviewView по умолчанию использует FILL_CENTER — учитываем обрезку кадра.
                val sourceAspect = imageWidth.toFloat() / imageHeight
                val targetAspect = size.width / size.height
                val scaledWidth: Float
                val scaledHeight: Float
                if (sourceAspect > targetAspect) {
                    // Источник шире экрана — обрезаем по X.
                    scaledHeight = size.height
                    scaledWidth = size.height * sourceAspect
                } else {
                    // Источник уже экрана — обрезаем по Y.
                    scaledWidth = size.width
                    scaledHeight = size.width / sourceAspect
                }
                val offsetX = (size.width - scaledWidth) / 2f
                val offsetY = (size.height - scaledHeight) / 2f
                fun mapPt(p: android.graphics.PointF) = Offset(
                    offsetX + p.x / imageWidth * scaledWidth,
                    offsetY + p.y / imageHeight * scaledHeight
                )

                val pts = pose?.let { listOf(it.wrist, it.elbow, it.shoulder, it.hip, it.knee, it.ankle).map(::mapPt) }
                if (pts != null) {
                    for (i in 0 until pts.lastIndex) {
                        drawLine(Color(0xFF00E676), pts[i], pts[i + 1], strokeWidth = 10f)
                    }
                    pts.forEach { drawCircle(Color.White, radius = 14f, center = it) }
                }

                val fr = frontRearPose
                if (fr != null) {
                    val hips = listOf(fr.leftHip, fr.rightHip).map(::mapPt)
                    drawLine(Color(0xFF00E676), hips[0], hips[1], strokeWidth = 10f)
                    drawCircle(Color.White, radius = 14f, center = hips[0])
                    drawCircle(Color.White, radius = 14f, center = hips[1])

                    listOf(
                        fr.leftHip to fr.leftAnkle,
                        fr.rightHip to fr.rightAnkle
                    ).forEach { (hip, ankle) ->
            val leg = listOf(hip, ankle).map(::mapPt)
            drawLine(Color(0xFF00E676), leg[0], leg[1], strokeWidth = 10f)
            drawCircle(Color.White, radius = 14f, center = leg[0])
            drawCircle(Color.White, radius = 14f, center = leg[1])
        }
                }
            }
        }

        Surface(
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp),
            shape = RoundedCornerShape(20.dp),
            color = if (isLevelOk) Color(0xCC1B5E20) else Color(0xCCB71C1C)
        ) {
            Text(
                text = if (isLevelOk) {
                    "Уровень OK (${"%.1f".format(tiltDegrees)}°)"
                } else {
                    "Выровняйте телефон: ${"%.1f".format(tiltDegrees)}°"
                },
                color = Color.White,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }

        if (isRecording) {
            Text(
                text = "Крутите педали: $secondsLeft сек...",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 76.dp)
            )
        }

        if (onStartClick != null) {
            Button(
                onClick = {
                    if (!onStartClick()) {
                        Toast.makeText(
                            context,
                            "Замер не запущен: выровняйте телефон или проверьте лимит замеров",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                enabled = isLevelOk && !isRecording,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 120.dp)
                    .height(56.dp)
            ) {
                Text(if (isRecording) "Идет замер..." else "Начать замер (10 сек)")
            }
        }
    }
}

@Composable
fun ReportScreen(
    state: BikeFitUiState,
    onRestart: () -> Unit,
    onEditProfile: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "Результаты анализа посадки",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        state.errorMessage?.let { message ->
            Text(text = message, color = MaterialTheme.colorScheme.error)
        }

        state.importProgress?.let { progress ->
            Text(
                text = "Анализ видео: ${(progress * 100).toInt()}%",
                style = MaterialTheme.typography.titleMedium
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(state.recommendations) { rec -> RecommendationCard(rec) }
        }

        Button(onClick = onRestart, modifier = Modifier.fillMaxWidth()) {
            Text("Сделать контрольный замер")
        }
        OutlinedButton(onClick = onEditProfile, modifier = Modifier.fillMaxWidth()) {
            Text("Изменить параметры велосипеда")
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
                Text(rec.title, fontWeight = FontWeight.Bold)
                Text(
                    "${rec.measuredDeg}° (норма ${rec.targetRange})",
                    color = borderColor,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(rec.advice, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
