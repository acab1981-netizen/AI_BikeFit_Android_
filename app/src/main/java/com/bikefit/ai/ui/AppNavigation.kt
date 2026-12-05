package com.bikefit.ai.ui

import android.widget.Toast
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.bikefit.ai.billing.BillingManager
import com.bikefit.ai.data.db.toFitRecommendations
import com.bikefit.ai.data.db.toRiderBikeProfile
import com.bikefit.ai.data.settings.SettingsDataStore
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.report.ReportExporter
import com.bikefit.ai.ui.screens.ArVideoRecordScreen
import com.bikefit.ai.ui.screens.CameraAndAnalysisScreen
import com.bikefit.ai.ui.screens.ExpressStartScreen
import com.bikefit.ai.ui.screens.HistoryScreen
import com.bikefit.ai.ui.screens.InputAndStartScreen
import com.bikefit.ai.ui.screens.ModeSelectionScreen
import com.bikefit.ai.ui.screens.OnboardingScreen
import com.bikefit.ai.ui.screens.ReportScreen
import com.bikefit.ai.viewmodel.BikeFitViewModel
import com.bikefit.ai.voice.VoiceAssistant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Корень Compose-дерева: онбординг или основной граф навигации. */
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

/** Граф навигации между экранами приложения. */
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

    // Полный 3D-замер: после завершения всех 3 ракурсов (бок/спереди/сзади) сразу строим отчёт.
    LaunchedEffect(
        expressMode,
        state.capturedAngles.size,
        state.isRecording,
        state.isLoading,
        state.isCountingDown,
        state.recommendations.size
    ) {
        if (!expressMode && screen == AppScreen.CAMERA &&
            state.capturedAngles.size >= CameraAngle.FULL_FIT.size &&
            !state.isRecording && !state.isLoading && !state.isCountingDown &&
            state.recommendations.isEmpty()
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
                    billing = billing,
                    onExpressFit = { expressMode = true; screen = AppScreen.EXPRESS_INPUT },
                    onFull3dFit = { expressMode = false; screen = AppScreen.INPUT },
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
                                state.recommendations,
                                cadenceRpm = state.cadenceRpm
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
