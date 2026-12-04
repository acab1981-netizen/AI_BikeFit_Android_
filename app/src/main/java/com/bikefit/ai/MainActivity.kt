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

    // Р¤Р»Р°РіРё Р¶РёР·РЅРµРЅРЅРѕРіРѕ С†РёРєР»Р°: РєР°РјРµСЂР° РґРѕР»Р¶РЅР° РІРєР»СЋС‡Р°С‚СЊСЃСЏ С‚РѕР»СЊРєРѕ РЅР° СЌРєСЂР°РЅРµ Р·Р°РјРµСЂР°.
    private var cameraRequested = false
    private var paused = false
    private var cameraStartToken = 0

    private val requestCameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else viewModel.setErrorMessage("Р Р°Р·СЂРµС€РµРЅРёРµ РЅР° РєР°РјРµСЂСѓ РЅРµ РїРѕР»СѓС‡РµРЅРѕ")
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
        billing.enableFullAccessForTesting() // С‚РµСЃС‚РѕРІС‹Р№ СЂРµР¶РёРј: РїРѕР»РЅС‹Р№ РґРѕСЃС‚СѓРї Р±РµР· РїР»Р°С‚РЅРѕРіРѕ Р·Р°РјРµСЂР°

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
                        // Р•СЃР»Рё РєР°РјРµСЂР° РѕС‚РєСЂС‹Р»Р°СЃСЊ СЂР°РЅСЊС€Рµ AndroidView, РїСЂРѕР±СѓРµРј СЃРЅРѕРІР°, РєРѕРіРґР° Surface РіРѕС‚РѕРІ.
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
                        // РќРµ РїРµСЂРµСЃРѕР·РґР°С‘Рј РєР°РјРµСЂСѓ РїСЂРё СЃРјРµРЅРµ СЂР°РєСѓСЂСЃР°: С‚РѕР»СЊРєРѕ РѕР±РЅРѕРІР»СЏРµРј СЂРµР¶РёРј Р°РЅР°Р»РёР·Р°.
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
                            viewModel.setErrorMessage("Р›РёРјРёС‚ Р·Р°РјРµСЂРѕРІ РёСЃС‡РµСЂРїР°РЅ. РђРєС‚РёРІРёСЂСѓР№С‚Рµ РїСЂРµРјРёСѓРј РёР»Рё РєР»СЋС‡.")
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

    /** РџРµСЂРµС…РѕРґ СЃ С„РѕСЂРјС‹ РІРІРѕРґР° Рє РєР°РјРµСЂРµ: СЃРѕС…СЂР°РЅСЏРµРј РїСЂРѕС„РёР»СЊ Рё РІРєР»СЋС‡Р°РµРј СЃРµРЅСЃРѕСЂ. */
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
        cameraStartToken++ // РёРЅРІР°Р»РёРґРёСЂСѓРµРј РµС‰С‘ РЅРµ Р·Р°РІРµСЂС€РёРІС€РёР№СЃСЏ Р·Р°РїСѓСЃРє РєР°РјРµСЂС‹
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
                    // Surface РјРѕР¶РµС‚ РїРѕСЏРІРёС‚СЊСЃСЏ РїРѕСЃР»Рµ onOpenCamera; onPreviewView РїРѕРІС‚РѕСЂРёС‚ Р·Р°РїСѓСЃРє.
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
                viewModel.setErrorMessage("РћС€РёР±РєР° Р·Р°РїСѓСЃРєР° РєР°РјРµСЂС‹: ${e.message}")
                cameraRequested = false
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onPause() {
        super.onPause()
        paused = true
        // РџРѕРІРѕСЂРѕС‚/СЃРІРѕСЂР°С‡РёРІР°РЅРёРµ РЅРµ РґРѕР»Р¶РЅС‹ РѕСЃС‚Р°РІР»СЏС‚СЊ Р·Р°РјРµСЂ РёР»Рё РІРёРґРµРѕСЂР°Р·Р±РѕСЂ РІ С„РѕРЅРµ.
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

/** Р­РєСЂР°РЅС‹ РїСЂРёР»РѕР¶РµРЅРёСЏ: РёСЃРїРѕР»СЊР·СѓРµС‚СЃСЏ РґР»СЏ РёСЃС‚РѕСЂРёРё Рё РІРѕСЃСЃС‚Р°РЅРѕРІР»РµРЅРЅРѕРіРѕ РѕС‚С‡С‘С‚Р°. */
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

    // Р­РєСЃРїСЂРµСЃСЃ: РїРѕСЃР»Рµ 10-СЃРµРєСѓРЅРґРЅРѕРіРѕ Р·Р°РјРµСЂР° СЃСЂР°Р·Сѓ СЃС‚СЂРѕРёРј РѕС‚С‡С‘С‚ Р±РµР· СЂСѓС‡РЅРѕР№ РєРЅРѕРїРєРё.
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
                    title = { Text("AI BikeFit Assistant") },
                    actions = {
                        // РСЃС‚РѕСЂРёСЏ Р·Р°РјРµСЂРѕРІ Рё РїРµСЂРµРєР»СЋС‡Р°С‚РµР»СЊ С‚С‘РјРЅРѕР№ / СЃРІРµС‚Р»РѕР№ С‚РµРјС‹.
                        TextButton(onClick = { screen = AppScreen.HISTORY }) { Text("РСЃС‚РѕСЂРёСЏ Р·Р°РјРµСЂРѕРІ") }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (darkTheme) "РўС‘РјРЅР°СЏ С‚РµРјР°" else "РЎРІРµС‚Р»Р°СЏ С‚РµРјР°",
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
            // РћС€РёР±РєРё РёРјРїРѕСЂС‚Р° Рё Р·Р°РјРµСЂР° РїРѕРєР°Р·С‹РІР°РµРј РїРѕ С†РµРЅС‚СЂСѓ СЌРєСЂР°РЅР°, Р° РЅРµ РјРµР»РєРѕР№ РїР»Р°С€РєРѕР№.
            state.errorMessage?.let { error ->
                AlertDialog(
                    onDismissRequest = { viewModel.clearErrorMessage() },
                    title = { Text("РћС€РёР±РєР°") },
                    text = { Text(error) },
                    confirmButton = {
                        Button(onClick = { viewModel.clearErrorMessage() }) { Text("РћРљ") }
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
                                "РћС€РёР±РєР° СЌРєСЃРїРѕСЂС‚Р° PDF: ${e.message}",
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
                                "РћС€РёР±РєР° СЌРєСЃРїРѕСЂС‚Р° PDF: ${e.message}",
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
        Text("AI BikeFit Assistant", style = MaterialTheme.typography.headlineMedium)
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
            Text("в†ђ РќР°Р·Р°Рґ Рє РІС‹Р±РѕСЂСѓ СЂРµР¶РёРјР°")
        }
        Text(
            "Р’РІРµРґРёС‚Рµ РїР°СЂР°РјРµС‚СЂС‹ СЂР°Р№РґРµСЂР° Рё РІРµР»РѕСЃРёРїРµРґР°. Р”РёР°РїР°Р·РѕРЅС‹ РїСЂРѕРІРµСЂСЏСЋС‚СЃСЏ Р°РІС‚РѕРјР°С‚РёС‡РµСЃРєРё.",
            style = MaterialTheme.typography.bodyMedium
        )

        // Р¦РµР»СЊ РїРѕСЃР°РґРєРё: СЃРґРІРёРіР°РµС‚ РЅРѕСЂРјСѓ РЅР°РєР»РѕРЅР° СЃРїРёРЅС‹ (COMFORT +4В°, AERO -4В°).
        Text("Р¦РµР»СЊ РїРѕСЃР°РґРєРё", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = rideGoal == RideGoal.COMFORT,
                onClick = { rideGoal = RideGoal.COMFORT },
                label = { Text("РљРѕРјС„РѕСЂС‚ / Р”Р°Р»СЊРЅСЏРє") }
            )
            FilterChip(
                selected = rideGoal == RideGoal.BALANCED,
                onClick = { rideGoal = RideGoal.BALANCED },
                label = { Text("Р‘Р°Р»Р°РЅСЃ") }
            )
            FilterChip(
                selected = rideGoal == RideGoal.AERO,
                onClick = { rideGoal = RideGoal.AERO },
                label = { Text("РЎРїРѕСЂС‚ / РђСЌСЂРѕ") }
            )
        }

        NumericField(height, { height = it }, "Р РѕСЃС‚, РјРј (1400вЂ“2100)")
        // РРЅСЃРёРј + РїРѕРґСЃРєР°Р·РєР° В«?В» РєР°Рє Р·Р°РјРµСЂРёС‚СЊ.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.weight(1f)) {
                NumericField(inseam, { inseam = it }, "РРЅСЃРёРј, РјРј (600вЂ“1050)")
            }
            IconButton(onClick = { showInseamHelp = true }) {
                Text("?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        }
        if (showInseamHelp) {
            AlertDialog(
                onDismissRequest = { showInseamHelp = false },
                title = { Text("РљР°Рє РёР·РјРµСЂРёС‚СЊ РёРЅСЃРёРј") },
                text = {
                    Text("Р’СЃС‚Р°РЅСЊС‚Рµ СЃРїРёРЅРѕР№ Рє СЃС‚РµРЅРµ Р±РµР· РѕР±СѓРІРё, Р·Р°Р¶РјРёС‚Рµ РєРЅРёРіСѓ РјРµР¶РґСѓ РЅРѕРі РґРѕ СѓРїРѕСЂР° Рё РёР·РјРµСЂСЊС‚Рµ СЂР°СЃСЃС‚РѕСЏРЅРёРµ РѕС‚ РїРѕР»Р° РґРѕ РІРµСЂС…РЅРµРіРѕ РєСЂР°СЏ РєРЅРёРіРё.")
                },
                confirmButton = {
                    TextButton(onClick = { showInseamHelp = false }) { Text("РџРѕРЅСЏС‚РЅРѕ") }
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
                label = { Text("Р“РёР±РєРѕСЃС‚СЊ") },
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
                label = { Text("РўРёРї РІРµР»РѕСЃРёРїРµРґР°") },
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

        // Р‘С‹СЃС‚СЂС‹Р№ РІС‹Р±РѕСЂ РґР»РёРЅС‹ С€Р°С‚СѓРЅРѕРІ + СЃРІРѕС‘ Р·РЅР°С‡РµРЅРёРµ.
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            crankPresets.forEach { preset ->
                FilterChip(
                    selected = crank == preset,
                    onClick = { crank = preset },
                    label = { Text("$preset РјРј") }
                )
            }
            FilterChip(
                selected = crank !in crankPresets,
                onClick = { crank = "" },
                label = { Text("РЎРІРѕС‘") }
            )
        }
        NumericField(crank, { crank = it }, "Р”Р»РёРЅР° С€Р°С‚СѓРЅРѕРІ, РјРј (160вЂ“175)")

        // РЎРІРѕСЂР°С‡РёРІР°РµРјР°СЏ СЃРµРєС†РёСЏ РѕРїС†РёРѕРЅР°Р»СЊРЅС‹С… РїР°СЂР°РјРµС‚СЂРѕРІ СЂР°РјС‹ Рё РєРѕРєРїРёС‚Р°.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { geometryExpanded = !geometryExpanded }
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Р”РѕРїРѕР»РЅРёС‚РµР»СЊРЅС‹Рµ РїР°СЂР°РјРµС‚СЂС‹ СЂР°РјС‹ Рё РєРѕРєРїРёС‚Р° (РѕРїС†РёРѕРЅР°Р»СЊРЅРѕ)",
                style = MaterialTheme.typography.titleSmall
            )
            Text(if (geometryExpanded) "в–І" else "в–ј")
        }
        AnimatedVisibility(visible = geometryExpanded) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                NumericField(torso, { torso = it }, "Р”Р»РёРЅР° С‚РѕСЂСЃР°, РјРј (РѕРїС†., 400вЂ“700)")
                NumericField(arm, { arm = it }, "Р”Р»РёРЅР° СЂСѓРє, РјРј (РѕРїС†., 500вЂ“850)")
                NumericField(stack, { stack = it }, "Stack СЂР°РјС‹, РјРј (РѕРїС†., 480вЂ“640)")
                NumericField(reach, { reach = it }, "Reach СЂР°РјС‹, РјРј (РѕРїС†., 350вЂ“430)")
                NumericField(stem, { stem = it }, "Р”Р»РёРЅР° РІС‹РЅРѕСЃР°, РјРј (60вЂ“140)")
                NumericField(stemAngle, { stemAngle = it }, "РЈРіРѕР» РІС‹РЅРѕСЃР°, В° (в€’17вЂ¦17)")
                NumericField(spacers, { spacers = it }, "РљРѕР»СЊС†Р° РїРѕРґ РІС‹РЅРѕСЃРѕРј, РјРј (0вЂ“40)")
            }
        }

        validationError?.let { error ->
            Text(text = error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        Spacer(Modifier.height(4.dp))

        Button(
            onClick = {
                val errors = buildList {
                    checkInt(height, 1400, 2100, "Р РѕСЃС‚")?.let(::add)
                    checkInt(inseam, 600, 1050, "РРЅСЃРёРј")?.let(::add)
                    checkOptionalInt(torso, 400, 700, "РўРѕСЂСЃ")?.let(::add)
                    checkOptionalInt(arm, 500, 850, "Р СѓРєРё")?.let(::add)
                    checkDouble(crank, 160.0, 175.0, "РЁР°С‚СѓРЅС‹")?.let(::add)
                    checkOptionalInt(stack, 480, 640, "Stack")?.let(::add)
                    checkOptionalInt(reach, 350, 430, "Reach")?.let(::add)
                    checkInt(stem, 60, 140, "Р’С‹РЅРѕСЃ")?.let(::add)
                    checkInt(stemAngle, -17, 17, "РЈРіРѕР» РІС‹РЅРѕСЃР°")?.let(::add)
                    checkInt(spacers, 0, 40, "РљРѕР»СЊС†Р°")?.let(::add)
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
            Text("РџРµСЂРµР№С‚Рё Рє РєР°РјРµСЂРµ")
        }

        OutlinedButton(onClick = onHistory, modifier = Modifier.fillMaxWidth()) {
            Text("РСЃС‚РѕСЂРёСЏ Р·Р°РјРµСЂРѕРІ")
        }

        Spacer(Modifier.height(8.dp))
        Text("РњРѕРЅРµС‚РёР·Р°С†РёСЏ (Р·Р°РіР»СѓС€РєР° RuStore Pay)", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = licenseKey,
            onValueChange = { licenseKey = it },
            label = { Text("РљР»СЋС‡ Р°РєС‚РёРІР°С†РёРё BIKEFIT-XXXX-XXXX") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { premium = billing.activateKey(licenseKey) }) {
                Text("РђРєС‚РёРІРёСЂРѕРІР°С‚СЊ")
            }
            Text(
                text = if (premium) "РџСЂРµРјРёСѓРј Р°РєС‚РёРІРµРЅ" else if (billing.isTrialAvailable()) "Р”РѕСЃС‚СѓРїРµРЅ РїСЂРѕР±РЅС‹Р№ Р·Р°РјРµСЂ" else "РџСЂРѕР±РЅС‹Р№ Р·Р°РјРµСЂ РёСЃРїРѕР»СЊР·РѕРІР°РЅ",
                modifier = Modifier.align(Alignment.CenterVertically),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
    }
}

private fun flexibilityLabel(level: FlexibilityLevel): String = when (level) {
    FlexibilityLevel.LOW -> "РќРёР·РєР°СЏ"
    FlexibilityLevel.MEDIUM -> "РЎСЂРµРґРЅСЏСЏ"
    FlexibilityLevel.HIGH -> "Р’С‹СЃРѕРєР°СЏ"
}

private fun bikeTypeLabel(type: BikeType): String = when (type) {
    BikeType.ROAD -> "РЁРѕСЃСЃРµ"
    BikeType.GRAVEL -> "Р“СЂР°РІРёР№"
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
    expressMode: Boolean = false
) {
    val context = LocalContext.current
    val personInFrame = state.lastPose != null || state.lastFrontRearPose != null
    val isSideAngle = state.selectedAngle == CameraAngle.RIGHT_SIDE ||
        state.selectedAngle == CameraAngle.LEFT_SIDE
    val livePose = state.lastPose
    val kneeDeg = livePose?.let { AngleCalculator.calculateAngle(it.hip, it.knee, it.ankle) }
    val spineDeg = livePose?.let { AngleCalculator.calculateTorsoAngle(it.hip, it.shoulder) }
    var showAngles by remember { mutableStateOf(false) }
    BoxWithConstraints(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        // РђРІС‚Рѕ-Р°РґР°РїС‚Р°С†РёСЏ РїРѕРґ РѕСЂРёРµРЅС‚Р°С†РёСЋ/СЂР°Р·РјРµСЂ: РІ Р»Р°РЅРґС€Р°С„С‚Рµ РїР°РЅРµР»СЊ РґРµР№СЃС‚РІРёР№ СѓС…РѕРґРёС‚ РЅР° Р±РѕРє.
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
            pose = state.lastPose,
            frontRearPose = state.lastFrontRearPose,
            imageWidth = state.imageWidth,
            imageHeight = state.imageHeight,
            trackedPose = state.lastTrackedPose,
            liveAngleStats = state.liveAngleStats,
            showAngles = showAngles
        )

        // Р–РёРІРѕР№ HUD-СЃРїРёРґРѕРјРµС‚СЂ СѓРіР»РѕРІ (Р±РѕРєРѕРІРѕР№ СЂР°РєСѓСЂСЃ, С‡РµР»РѕРІРµРє РІ РєР°РґСЂРµ).
        if (personInFrame && isSideAngle && livePose != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 8.dp, end = 12.dp),
                shape = RoundedCornerShape(16.dp),
                color = Color(0x99000000)
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        text = "РљРѕР»РµРЅРѕ: ${kneeDeg?.toInt() ?: 0}В°",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = "РЎРїРёРЅР°: ${spineDeg?.toInt() ?: 0}В°",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }

        // РљРѕРјРїР°РєС‚РЅР°СЏ РїРѕРґСЃРєР°Р·РєР°; РїРѕР»РЅРѕС†РµРЅРЅР°СЏ РІРµСЂС…РЅСЏСЏ С€С‚РѕСЂРєР° РЅРµ РїРµСЂРµРєСЂС‹РІР°РµС‚ РєР°РјРµСЂСѓ.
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

        // РђРґР°РїС‚РёРІРЅР°СЏ РЅРёР¶РЅСЏСЏ РїР°РЅРµР»СЊ: РїСЂРё Р·Р°РјРµСЂРµ СЃРєСЂС‹РІР°РµРј РЅРµРѕР±СЏР·Р°С‚РµР»СЊРЅС‹Рµ РЅР°СЃС‚СЂРѕР№РєРё.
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
                                text = if (isLevelOk) "РЈСЂРѕРІРµРЅСЊ OK" else "РЈСЂРѕРІРµРЅСЊ ${"%.1f".format(state.currentTiltDegrees)}В°",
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
                                text = if (personInFrame) "Р’ РєР°РґСЂРµ" else "Р’СЃС‚Р°РЅСЊС‚Рµ РІ РєР°РґСЂ",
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
                                label = { Text(if (captured) "${index + 1}. ${angle.label} вњ“" else "${index + 1}. ${angle.label}") }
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
                        Text("РџРѕРґРіРѕС‚РѕРІРєР°", style = MaterialTheme.typography.labelSmall)
                        listOf(0, 5, 10, 15).forEach { sec ->
                            FilterChip(
                                selected = state.prepSeconds == sec,
                                onClick = { onSetPrepSeconds(sec) },
                                enabled = !state.isCountingDown && !state.isRecording,
                                label = { Text("$sec СЃ") }
                            )
                        }
                    }
                }

                if (captureActive) {
                    Text(
                        text = if (state.isCountingDown) {
                            "Р—Р°Р№РјРёС‚Рµ РїРѕСЃР°РґРєСѓ: ${state.prepSecondsLeft} СЃРµРє..."
                        } else {
                            "РљСЂСѓС‚РёС‚Рµ РїРµРґР°Р»Рё: ${state.secondsLeft} СЃРµРє..."
                        },
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                if (!importingVideo) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = showAngles,
                            onClick = { showAngles = !showAngles },
                            label = { Text("Углы") }
                        )
                    }
                }

                if (importingVideo) {
                    Text(
                        text = "РђРЅР°Р»РёР· РІРёРґРµРѕ: ${((state.importProgress ?: 0f) * 100).toInt()}%",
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
                                    "Р—Р°РјРµСЂ РЅРµ Р·Р°РїСѓС‰РµРЅ: РІСЃС‚Р°РЅСЊС‚Рµ РІ РєР°РґСЂ С†РµР»РёРєРѕРј, РІС‹СЂРѕРІРЅСЏР№С‚Рµ С‚РµР»РµС„РѕРЅ РёР»Рё РїСЂРѕРІРµСЂСЊС‚Рµ Р»РёРјРёС‚ Р·Р°РјРµСЂРѕРІ",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        enabled = isLevelOk && personInFrame,
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) { Text("РќР°С‡Р°С‚СЊ Р·Р°РјРµСЂ (10 СЃРµРє)") }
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
                        ) { Text(if (isLandscape) "Р’РёРґРµРѕ" else "РР· РіР°Р»РµСЂРµРё") }
                    }
                    OutlinedButton(onClick = onStop, modifier = Modifier.weight(1f)) {
                        Text(if (captureActive) "РЎС‚РѕРї" else "РќР°Р·Р°Рґ")
                    }
                }

                if (!expressMode && !captureActive && !importingVideo) {
                    Button(
                        onClick = onGenerateReport,
                        enabled = state.capturedAngles.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Р Р°СЃСЃС‡РёС‚Р°С‚СЊ РїРѕСЃР°РґРєСѓ (${state.capturedAngles.size}/4)")
                    }
                }
            }
        }
    }
}

/** РћРІРµСЂР»РµР№ СЃРєРµР»РµС‚Р° РїРѕ СЂР°Р·РґРµР»Сѓ 7 РўР—: Р±РѕРєРѕРІРѕР№ + С„СЂРѕРЅС‚Р°Р»СЊРЅС‹Р№/Р·Р°РґРЅРёР№, РјР°СЃС€С‚Р°Р± СЃ СѓС‡С‘С‚РѕРј FILL_CENTER. */
@Composable
fun SkeletonOverlay(
    pose: com.bikefit.ai.domain.analysis.FramePose?,
    frontRearPose: com.bikefit.ai.domain.analysis.FrontRearPose? = null,
    imageWidth: Int,
    imageHeight: Int,
    tiltDegrees: Float = 0f,
    secondsLeft: Int = 10,
    isRecording: Boolean = false,
    onStartClick: (() -> Boolean)? = null,
    trackedPose: TrackedSidePose? = null,
    liveAngleStats: LiveAngleStats? = null,
    showAngles: Boolean = false
) {
    val personInFrame = pose != null || frontRearPose != null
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

            pose?.let { p ->
                val armChain = listOf(p.wrist, p.elbow, p.shoulder).map(::mapPt)
                val bodyChain = listOf(p.shoulder, p.hip, p.knee, p.ankle).map(::mapPt)
                for (chain in listOf(armChain, bodyChain)) {
                    for (i in 0 until chain.lastIndex) {
                        drawLine(Color(0xFF00E676), chain[i], chain[i + 1], strokeWidth = 10f)
                    }
                }
                armChain.forEach { drawCircle(Color.White, radius = 14f, center = it) }
                bodyChain.drop(1).forEach { drawCircle(Color.White, radius = 14f, center = it) }

                if (showAngles && trackedPose != null) {
                    val stats = liveAngleStats
                    val kneeCurrent = AngleCalculator.calculateAngle(p.hip, p.knee, p.ankle)
                    val hipCurrent = AngleCalculator.calculateAngle(p.shoulder, p.hip, p.knee)
                    val elbowCurrent = AngleCalculator.calculateAngle(p.shoulder, p.elbow, p.wrist)
                    val shoulderCurrent = AngleCalculator.calculateAngle(p.hip, p.shoulder, p.elbow)

                    val placed = mutableListOf<android.graphics.RectF>()
                    val density = density
                    val baseOffset = 40f * density

                    fun drawBadge(anchor: Offset, a: Offset, b: Offset, c: Offset, label: String, current: Float, maxV: Float?, minV: Float?) {
                        // Bisector points outward from the joint bend.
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

                        // Leader line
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
                            val maxText = if (maxV != null) "▲ ${maxV.toInt()}°" else "▲ --"
                            val curText = "${current.toInt()}°"
                            val minText = if (minV != null) "▼ ${minV.toInt()}°" else "▼ --"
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

                    drawBadge(kneePt, hipPt, kneePt, anklePt, "Knee", kneeCurrent, stats?.knee?.maxDeg, stats?.knee?.minDeg)
                    drawBadge(hipPt, shoulderPt, hipPt, kneePt, "Hip", hipCurrent, stats?.hip?.maxDeg, stats?.hip?.minDeg)
                    drawBadge(elbowPt, shoulderPt, elbowPt, wristPt, "Elbow", elbowCurrent, stats?.elbow?.maxDeg, stats?.elbow?.minDeg)
                    drawBadge(shoulderPt, hipPt, shoulderPt, elbowPt, "Shoulder", shoulderCurrent, stats?.shoulder?.maxDeg, stats?.shoulder?.minDeg)
                }
            }

            frontRearPose?.let { fr ->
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
                    text = "Встаньте в кадр полностью на расстоянии 2–2.5 м",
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
            "Р РµР·СѓР»СЊС‚Р°С‚С‹ РїРѕРґРіРѕРЅРєРё",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        state.errorMessage?.let { message ->
            Text(text = message, color = MaterialTheme.colorScheme.error)
        }

        if (state.recommendations.isEmpty() && state.errorMessage == null) {
            Text("РќРµРґРѕСЃС‚Р°С‚РѕС‡РЅРѕ РґР°РЅРЅС‹С… РґР»СЏ РѕС‚С‡С‘С‚Р°. РЎРЅРёРјРёС‚Рµ С…РѕС‚СЏ Р±С‹ РѕРґРёРЅ СЂР°РєСѓСЂСЃ.")
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(state.recommendations) { rec -> RecommendationCard(rec) }
        }

        WhatIfCalculator(state.recommendations)

        OutlinedButton(onClick = onExportPdf, modifier = Modifier.fillMaxWidth()) {
            Text("РЎРєР°С‡Р°С‚СЊ / РџРѕРґРµР»РёС‚СЊСЃСЏ PDF")
        }
        Button(onClick = onRestart, modifier = Modifier.fillMaxWidth()) {
            Text("РџРѕРІС‚РѕСЂРёС‚СЊ Р·Р°РјРµСЂ")
        }
        OutlinedButton(onClick = onEditProfile, modifier = Modifier.fillMaxWidth()) {
            Text("РР·РјРµРЅРёС‚СЊ РїР°СЂР°РјРµС‚СЂС‹ РІРµР»РѕСЃРёРїРµРґР°")
        }
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
            Text("РќРђР—РђР”")
        }
    }
    }
}

/** РљРѕСЌС„С„РёС†РёРµРЅС‚ РїСЂРѕРіРЅРѕР·Р° РєРѕР»РµРЅР°: В° Р·Р° 1 РјРј РІС‹СЃРѕС‚С‹ СЃРµРґР»Р°. */
private const val KNEE_MM_TO_DEG = 0.4f

/** РљРѕСЌС„С„РёС†РёРµРЅС‚ РїСЂРѕРіРЅРѕР·Р° СЃРїРёРЅС‹: В° РёР·РјРµРЅРµРЅРёСЏ СѓРіР»Р° РєРѕСЂРїСѓСЃР° Р·Р° 1 РјРј РІС‹СЃРѕС‚С‹ СЂСѓР»СЏ/РєРѕР»СЊС†Р°. */
private const val SPINE_MM_TO_DEG = 0.4f

/** Р Р°СЃРєСЂС‹РІР°СЋС‰РёР№СЃСЏ РјРёРЅРё-РєР°Р»СЊРєСѓР»СЏС‚РѕСЂ В«Р§С‚Рѕ РµСЃР»Рё?В» РІРЅРёР·Сѓ РѕС‚С‡С‘С‚Р°. */
@Composable
fun WhatIfCalculator(recommendations: List<FitRecommendation>) {
    var expanded by remember { mutableStateOf(false) }
    var saddleDeltaMm by remember { mutableStateOf(0f) }
    var handlebarDeltaMm by remember { mutableStateOf(0f) }

    val currentKnee = recommendations
        .firstOrNull { it.title.startsWith("Р’С‹СЃРѕС‚Р° СЃРµРґР»Р°") }?.measuredDeg?.toFloat() ?: 145f
    val currentSpine = recommendations
        .firstOrNull { it.title.contains("РЎРїРёРЅР°") }?.measuredDeg?.toFloat() ?: 40f

    // РџСЂРѕРіРЅРѕР· РєРѕР»РµРЅР°: 1 РјРј РІС‹СЃРѕС‚С‹ СЃРµРґР»Р° в‰€ KNEE_MM_TO_DEGВ° СѓРіР»Р° РІ РЅРёР¶РЅРµР№ С‚РѕС‡РєРµ.
    val predictedKnee = currentKnee + saddleDeltaMm * KNEE_MM_TO_DEG
    // РџСЂРѕРіРЅРѕР· РёР·РјРµРЅРµРЅРёСЏ СѓРіР»Р° СЃРїРёРЅС‹: РїРѕРґСЉС‘Рј СЂСѓР»СЏ РІС‹РїСЂСЏРјР»СЏРµС‚ РєРѕСЂРїСѓСЃ (СѓРіРѕР» СѓРјРµРЅСЊС€Р°РµС‚СЃСЏ).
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
            Text("Р§С‚Рѕ РµСЃР»Рё?", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(if (expanded) "в–І" else "в–ј")
        }
        AnimatedVisibility(visible = expanded) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "РР·РјРµРЅРµРЅРёРµ РІС‹СЃРѕС‚С‹ СЃРµРґР»Р°: ${saddleDeltaMm.toInt()} РјРј",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = saddleDeltaMm,
                        onValueChange = { saddleDeltaMm = it },
                        valueRange = -20f..20f,
                        steps = 39
                    )
                    Text(
                        "РџСЂРѕРіРЅРѕР· РєРѕР»РµРЅР°: ${"%.1f".format(predictedKnee)}В° (СЃРµР№С‡Р°СЃ ${currentKnee.toInt()}В°)",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        "РР·РјРµРЅРµРЅРёРµ РІС‹СЃРѕС‚С‹ СЂСѓР»СЏ (РєРѕР»СЊС†Р°): ${handlebarDeltaMm.toInt()} РјРј",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = handlebarDeltaMm,
                        onValueChange = { handlebarDeltaMm = it },
                        valueRange = -20f..20f,
                        steps = 39
                    )
                    Text(
                        "РџСЂРѕРіРЅРѕР· СЃРїРёРЅС‹: ${"%.1f".format(predictedSpine)}В° " +
                            "(${if (predictedSpineDelta >= 0) "+" else ""}${"%.1f".format(predictedSpineDelta)}В°, СЃРµР№С‡Р°СЃ ${currentSpine.toInt()}В°)",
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
                    "${rec.measuredDeg}В° (РЅРѕСЂРјР° ${rec.targetRange})",
                    color = borderColor,
                    fontWeight = FontWeight.Bold
                )
            }
            // Р“РѕСЂРёР·РѕРЅС‚Р°Р»СЊРЅС‹Р№ РёРЅРґРёРєР°С‚РѕСЂ: Р·РµР»С‘РЅР°СЏ Р·РѕРЅР° С†РµР»РµРІРѕРіРѕ РґРёР°РїР°Р·РѕРЅР° + С‚РѕС‡РєР° РёР·РјРµСЂРµРЅРЅРѕРіРѕ СѓРіР»Р°.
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

/** РџР°СЂСЃРёС‚ targetRange РІРёРґР° В«140вЂ“150В°В» / В«> 70В°В». null вЂ” РґРёР°РїР°Р·РѕРЅ РЅРµ СЂР°СЃРїРѕР·РЅР°РЅ. */
private fun parseTargetRange(range: String): Pair<Float, Float?>? {
    val cleaned = range.replace("В°", "").trim()
    if (cleaned.startsWith(">")) {
        val v = cleaned.drop(1).trim().toFloatOrNull() ?: return null
        return v to null
    }
    val parts = cleaned.split("вЂ“", "-").map { it.trim() }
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
        // РњР°СЃС€С‚Р°Р± СЃС‚СЂРѕРіРѕ targetMin - 15 .. targetMax + 15; РёР·РјРµСЂРµРЅРёРµ РЅРµ СЂР°СЃС€РёСЂСЏРµС‚ С€РєР°Р»Сѓ.
        var lo = (targetMin ?: measured) - 15f
        var hi = (targetMax ?: targetMin ?: measured) + 15f
        if (hi - lo < 1f) { lo -= 10f; hi += 10f }
        fun x(v: Float) = ((v - lo) / (hi - lo) * size.width).coerceIn(0f, size.width)

        // РЎРµСЂР°СЏ С„РѕРЅРѕРІР°СЏ РїРѕР»РѕСЃР°.
        drawRoundRect(
            color = Color.Gray.copy(alpha = 0.3f),
            topLeft = Offset(0f, cy - trackH / 2f),
            size = Size(size.width, trackH),
            cornerRadius = CornerRadius(trackH / 2f, trackH / 2f)
        )
        // Р—РµР»С‘РЅР°СЏ Р·РѕРЅР° С†РµР»РµРІРѕРіРѕ РґРёР°РїР°Р·РѕРЅР° minTarget..maxTarget.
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
        // Р‘РµР»С‹Р№ РєСЂСѓРі + РѕР±РІРѕРґРєР° С†РІРµС‚Р° СЃС‚Р°С‚СѓСЃР°, РїРѕР·РёС†РёСЏ СЃС‚СЂРѕРіРѕ measuredDeg.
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







