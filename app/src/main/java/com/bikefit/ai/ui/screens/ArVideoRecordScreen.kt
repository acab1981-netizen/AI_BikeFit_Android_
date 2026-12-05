package com.bikefit.ai.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.bikefit.ai.camera.ArVideoRecorder
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.sensor.TiltSensor
import com.bikefit.ai.ui.components.KeepScreenOn
import com.bikefit.ai.ui.components.SkeletonOverlay
import com.bikefit.ai.domain.analysis.TrackedSidePose
import com.bikefit.ai.voice.VoiceAssistant
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ArVideoRecordScreen(onBack: () -> Unit) {
    KeepScreenOn()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val recorder = remember { ArVideoRecorder(context.applicationContext, lifecycleOwner) }
    val voice = remember { VoiceAssistant(context.applicationContext) }
    var previewView by remember { mutableStateOf<PreviewView?>(null) }

    val requiredPermissions = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }.toTypedArray()
    }
    var permissionsGranted by remember {
        mutableStateOf(requiredPermissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        })
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        permissionsGranted = requiredPermissions.all { result[it] == true }
    }
    LaunchedEffect(Unit) {
        if (!permissionsGranted) permissionLauncher.launch(requiredPermissions)
        recorder.resetTracking()
    }

    var tiltDegrees by remember { mutableStateOf(0f) }
    DisposableEffect(Unit) {
        val sensorManager = context.getSystemService(android.content.Context.SENSOR_SERVICE) as SensorManager
        val sensor = TiltSensor(sensorManager, context) { tiltDegrees = it }
        sensor.start()
        onDispose { sensor.stop() }
    }

    var isRecording by remember { mutableStateOf(false) }
    var prepSeconds by remember { mutableStateOf(10) }
    var countdown by remember { mutableStateOf(0) }
    var elapsedSeconds by remember { mutableStateOf(0) }
    var savedUri by remember { mutableStateOf<Uri?>(null) }
    var showSaved by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var countdownJob by remember { mutableStateOf<Job?>(null) }
    var selectedAngle by remember { mutableStateOf(CameraAngle.RIGHT_SIDE) }
    var trackedPose by remember { mutableStateOf<TrackedSidePose?>(null) }
    var poseImageWidth by remember { mutableStateOf(0) }
    var poseImageHeight by remember { mutableStateOf(0) }

    DisposableEffect(recorder) {
        recorder.onError = { message -> errorMessage = message }
        recorder.onVideoSaved = { uri ->
            savedUri = uri
            showSaved = true
            isRecording = false
            elapsedSeconds = 0
        }
        recorder.onRecordingChanged = { recording -> isRecording = recording }
        recorder.onTrackedPose = { pose, w, h ->
            trackedPose = pose
            poseImageWidth = w
            poseImageHeight = h
        }
        onDispose { recorder.release(); voice.shutdown() }
    }

    DisposableEffect(permissionsGranted, previewView) {
        val view = previewView
        if (permissionsGranted && view != null) recorder.bind(view)
        onDispose { }
    }

    LaunchedEffect(isRecording) {
        if (!isRecording) {
            elapsedSeconds = 0
        } else {
            while (true) {
                delay(1000)
                elapsedSeconds++
            }
        }
    }

        val tiltDeviation = TiltSensor.deviationFromVertical(tiltDegrees)
    val isLevelOk = TiltSensor.isLevel(tiltDegrees)
    var showAngles by remember { mutableStateOf(true) }
    var exposureLabel by remember { mutableStateOf("EV 0") }
    LaunchedEffect(showAngles) { recorder.showAngles = showAngles }

    Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
        Box(Modifier.fillMaxSize()) {
            AndroidView(
                factory = { ctx -> PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }.also { previewView = it } },
                modifier = Modifier.fillMaxSize()
            )

            SkeletonOverlay(
                frontRearPose = trackedPose?.frontRearFrame,
                imageWidth = poseImageWidth,
                imageHeight = poseImageHeight,
                trackedPose = trackedPose,
                isSideAngle = true,
                liveAngleStats = null,
                showAngles = showAngles
            )

            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                Surface(
                    modifier = Modifier.weight(1f),
                    color = if (isLevelOk) Color(0xCC1B5E20) else Color(0xCCB71C1C),
                    shape = MaterialTheme.shapes.medium
                ) {
                    Text(
                        text = if (isLevelOk) {
                            "Уровень OK ±2° (откл. ${"%.1f".format(tiltDeviation)}°)"
                        } else {
                            "Выровняйте телефон: откл. ${"%.1f".format(tiltDeviation)}° (нужно ±2°)"
                        },
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }

                if (isRecording) {
                    Surface(
                        color = Color(0xAAFF0000),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = "REC %02d:%02d".format(elapsedSeconds / 60, elapsedSeconds % 60),
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            if (countdown > 0) {
                Surface(modifier = Modifier.align(Alignment.Center), color = Color(0x99000000), shape = MaterialTheme.shapes.medium) {
                    Text(
                        text = "Старт через: $countdown",
                        color = Color.White,
                        style = MaterialTheme.typography.displaySmall,
                        modifier = Modifier.padding(24.dp)
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                color = Color.Black.copy(alpha = 0.45f),
                shape = MaterialTheme.shapes.large
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!isRecording && countdown == 0) {
                            listOf(0, 5, 10, 15).forEach { seconds ->
                                FilterChip(
                                    selected = prepSeconds == seconds,
                                    onClick = { prepSeconds = seconds },
                                    label = { Text("${seconds}с", style = MaterialTheme.typography.labelSmall) },
                                    modifier = Modifier.height(32.dp)
                                )
                            }
                        } else {
                            Text(
                                text = if (isRecording) "Запись..." else "Старт: $countdown",
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = showAngles,
                            onClick = { showAngles = !showAngles },
                            label = { Text("Углы", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.height(32.dp)
                        )
                        OutlinedButton(
                            onClick = { recorder.resetTracking() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(32.dp)
                        ) { Text("Сброс", style = MaterialTheme.typography.labelSmall) }
                        OutlinedButton(
                            onClick = {
                                val idx = recorder.toggleExposureBoost()
                                exposureLabel = "EV ${if (idx > 0) "+$idx" else "$idx"}"
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(32.dp)
                        ) { Text(exposureLabel, style = MaterialTheme.typography.labelSmall) }

                        Button(
                            modifier = Modifier.weight(1f).height(40.dp),
                            enabled = permissionsGranted && isLevelOk && countdown == 0,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            onClick = {
                                if (isRecording) {
                                    recorder.stopRecording()
                                    isRecording = false
                                } else {
                                    errorMessage = null
                                    countdownJob = scope.launch {
                                        recorder.resetTracking()
                                        voice.speakPreparation()
                                        if (prepSeconds > 0) {
                                            for (left in prepSeconds downTo 1) {
                                                countdown = left
                                                delay(1000)
                                                if (left == 3 || (prepSeconds <= 3 && left == 1)) {
                                                    voice.speakCountdown()
                                                }
                                            }
                                            countdown = 0
                                        }
                                        recorder.startRecording()
                                    }
                                }
                            }
                        ) {
                            Text(if (isRecording) "Стоп" else "Запись", fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = {
                                countdownJob?.cancel()
                                countdown = 0
                                if (isRecording) recorder.stopRecording()
                                onBack()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(40.dp)
                        ) { Text("Назад", style = MaterialTheme.typography.labelSmall) }
                    }

                    errorMessage?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                    }
                    if (!permissionsGranted) {
                        Text("Нужен доступ к камере", color = Color(0xFFFFCC80), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }

    if (showSaved) {
        AlertDialog(
            onDismissRequest = { showSaved = false },
            title = { Text("Видео сохранено") },
            text = { Text("Видео сохранено в Галерею (Movies/AI_BikeFit)") },
            confirmButton = {
                Button(onClick = {
                    val uri = savedUri
                    if (uri != null) {
                        try {
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "video/*")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(intent)
                        } catch (e: Exception) {
                            errorMessage = "Не удалось открыть видео: ${e.message}"
                        }
                    }
                }) { Text("Открыть видео") }
            },
            dismissButton = { TextButton(onClick = { showSaved = false }) { Text("Закрыть") } }
        )
    }
}





