package com.bikefit.ai.ui.screens

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.camera.view.PreviewView
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.math.AngleCalculator
import com.bikefit.ai.ui.components.CameraHudOverlay
import com.bikefit.ai.ui.components.KeepScreenOn
import com.bikefit.ai.ui.components.SkeletonOverlay
import com.bikefit.ai.viewmodel.BikeFitUiState

/** Экран живой съёмки: CameraX (PreviewView + PoseAnalyzer), скелет, HUD и таймер замера. */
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
    KeepScreenOn()
    val sideLockedPose = state.lastTrackedPose?.takeIf { it.isLocked }
    val isSideAngle = state.selectedAngle == CameraAngle.RIGHT_SIDE ||
        state.selectedAngle == CameraAngle.LEFT_SIDE
    val hasSidePose = state.lastTrackedPose?.frame != null &&
        state.lastTrackedPose?.state != com.bikefit.ai.domain.analysis.TrackerState.LOST
    val personInFrame = if (isSideAngle) hasSidePose else state.lastFrontRearPose != null
    val livePose = sideLockedPose?.frame
    val kneeDeg = livePose?.let { AngleCalculator.calculateAngle(it.hip, it.knee, it.ankle) }
    val hipDeg = livePose?.let { AngleCalculator.calculateAngle(it.shoulder, it.hip, it.knee) }
    val spineDeg = livePose?.let { AngleCalculator.calculateTorsoAngle(it.hip, it.shoulder) }
    val hasValidAngles = listOfNotNull(kneeDeg, hipDeg, spineDeg).any { it > 0f }
    val angleHudVisible = sideLockedPose != null && sideLockedPose.isLocked &&
        isSideAngle && livePose != null && hasValidAngles
    var showAngles by remember { mutableStateOf(true) }

    // При смене шага 3D-замера (auto-advance) синхронизируем анализатор/ракурс.
    LaunchedEffect(state.selectedAngle) {
        onSelectAngle(state.selectedAngle)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        // Авто-адаптация под ориентацию/размер: в ландшафте панель действий уходит на бок.
        val isLandscape = maxWidth > maxHeight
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

        CameraHudOverlay(
            state = state,
            isLandscape = isLandscape,
            maxHeight = maxHeight,
            personInFrame = personInFrame,
            isLevelOk = com.bikefit.ai.sensor.TiltSensor.isLevel(state.currentTiltDegrees),
            angleHudVisible = angleHudVisible,
            kneeDeg = kneeDeg?.toInt(),
            hipDeg = hipDeg?.toInt(),
            spineDeg = spineDeg?.toInt(),
            showAngles = showAngles,
            onToggleAngles = { showAngles = !showAngles },
            onSelectAngle = onSelectAngle,
            onPickVideo = onPickVideo,
            onGenerateReport = onGenerateReport,
            onStart = onStart,
            onStop = onStop,
            onSetPrepSeconds = onSetPrepSeconds,
            onResetLiveStats = onResetLiveStats,
            expressMode = expressMode
        )
    }
}



