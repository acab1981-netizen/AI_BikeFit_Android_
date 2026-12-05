package com.bikefit.ai.ui.components

import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.viewmodel.BikeFitUiState

@Composable
fun CameraHudOverlay(
    state: BikeFitUiState,
    isLandscape: Boolean,
    maxHeight: Dp,
    personInFrame: Boolean,
    isLevelOk: Boolean,
    angleHudVisible: Boolean,
    kneeDeg: Int?,
    hipDeg: Int?,
    spineDeg: Int?,
    showAngles: Boolean,
    onToggleAngles: () -> Unit,
    onSelectAngle: (CameraAngle) -> Unit,
    onPickVideo: () -> Unit,
    onGenerateReport: () -> Unit,
    onStart: () -> Boolean,
    onStop: () -> Unit,
    onSetPrepSeconds: (Int) -> Unit,
    onResetLiveStats: () -> Unit,
    expressMode: Boolean = false
) {
    val context = LocalContext.current
    val captureActive = state.isCountingDown || state.isRecording
    val importingVideo = state.importProgress != null
    val hudCadence = state.liveAngleStats?.cadenceRpm ?: state.cadenceRpm
    val steps = CameraAngle.FULL_FIT
    val capturedSteps = steps.count { step ->
        if (step == CameraAngle.RIGHT_SIDE) {
            state.capturedAngles.any { angle -> CameraAngle.isSide(angle) }
        } else {
            step in state.capturedAngles
        }
    }
    val currentStep = steps.indexOfFirst { step ->
        if (step == CameraAngle.RIGHT_SIDE) {
            CameraAngle.isSide(state.selectedAngle)
        } else {
            step == state.selectedAngle
        }
    } + 1

    Box(modifier = Modifier.fillMaxSize()) {
        if (angleHudVisible) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 8.dp, end = 12.dp),
                shape = RoundedCornerShape(16.dp),
                color = Color(0x99000000)
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(text = "Колено: ${kneeDeg ?: 0}°", color = Color.White, style = MaterialTheme.typography.labelLarge)
                    Text(text = "Бедро: ${hipDeg ?: 0}°", color = Color.White, style = MaterialTheme.typography.labelLarge)
                    Text(text = "Корпус: ${spineDeg ?: 0}°", color = Color.White, style = MaterialTheme.typography.labelLarge)
                    if (hudCadence != null && hudCadence > 0) {
                        Text(text = "Каденс: $hudCadence об/мин", color = Color(0xFF00E676), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        state.wrongSideHint?.let { hint ->
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp, start = 12.dp, end = 12.dp)
                    .widthIn(max = 560.dp),
                shape = RoundedCornerShape(12.dp),
                color = Color(0xCCB71C1C)
            ) {
                Text(text = hint, color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }

        // Компактная плавающая панель (не перекрывает велосипед/педали).
        Surface(
            modifier = Modifier
                .align(if (isLandscape) Alignment.CenterEnd else Alignment.BottomCenter)
                .widthIn(max = if (isLandscape) 320.dp else 760.dp)
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            shape = RoundedCornerShape(16.dp),
            color = Color.Black.copy(alpha = 0.45f),
            tonalElevation = 0.dp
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
                    Surface(shape = RoundedCornerShape(10.dp), color = if (isLevelOk) Color(0xAA1B5E20) else Color(0xAAB71C1C)) {
                        Text(
                            text = if (isLevelOk) "Уровень OK" else "Уровень ${"%.1f".format(state.currentTiltDegrees)}°",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Surface(shape = RoundedCornerShape(10.dp), color = if (personInFrame) Color(0xAA1B5E20) else Color(0xAAB71C1C)) {
                        Text(
                            text = if (personInFrame) "В кадре" else "Нет человека",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    if (!expressMode) {
                        Text(
                            text = "Шаг $currentStep/${steps.size}",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    if (captureActive) {
                        Text(
                            text = if (state.isCountingDown) "Старт ${state.prepSecondsLeft}с" else "Замер ${state.secondsLeft}с",
                            color = Color(0xFF80D8FF),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                if (!expressMode && !captureActive && !importingVideo) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        steps.forEachIndexed { index, angle ->
                            val captured = if (angle == CameraAngle.RIGHT_SIDE) {
                                state.capturedAngles.any { a -> CameraAngle.isSide(a) }
                            } else angle in state.capturedAngles
                            val selected = if (angle == CameraAngle.RIGHT_SIDE) {
                                CameraAngle.isSide(state.selectedAngle)
                            } else state.selectedAngle == angle
                            FilterChip(
                                selected = selected,
                                onClick = { onSelectAngle(angle) },
                                label = { Text(if (captured) "${index + 1}.${angle.label} ✓" else "${index + 1}.${angle.label}", style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.height(30.dp)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!captureActive && !importingVideo) {
                        listOf(0, 5, 10, 15).forEach { sec ->
                            FilterChip(
                                selected = state.prepSeconds == sec,
                                onClick = { onSetPrepSeconds(sec) },
                                enabled = !state.isCountingDown && !state.isRecording,
                                label = { Text("${sec}с", style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.height(30.dp)
                            )
                        }
                    }
                    FilterChip(
                        selected = showAngles,
                        onClick = onToggleAngles,
                        label = { Text("Углы", style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.height(30.dp)
                    )
                    OutlinedButton(
                        onClick = onResetLiveStats,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp)
                    ) { Text("Сброс", style = MaterialTheme.typography.labelSmall) }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!captureActive && !importingVideo) {
                        Button(
                            onClick = {
                                if (!onStart()) {
                                    Toast.makeText(context, "Проверьте уровень телефона и что человек в кадре", Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = isLevelOk && personInFrame,
                            modifier = Modifier.weight(1f).height(42.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) { Text("Начать замер", style = MaterialTheme.typography.labelMedium) }
                    } else {
                        OutlinedButton(
                            onClick = onStop,
                            modifier = Modifier.weight(1f).height(42.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) { Text(if (captureActive) "Стоп" else "Назад") }
                    }

                    if (!importingVideo && !captureActive) {
                        OutlinedButton(
                            onClick = onPickVideo,
                            modifier = Modifier.height(42.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) { Text("Из галереи", style = MaterialTheme.typography.labelSmall) }
                    }

                    OutlinedButton(
                        onClick = onStop,
                        modifier = Modifier.height(42.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text("Назад", style = MaterialTheme.typography.labelSmall) }
                }

                if (!expressMode && !captureActive && !importingVideo) {
                    Button(
                        onClick = onGenerateReport,
                        enabled = capturedSteps >= 3,
                        modifier = Modifier.fillMaxWidth().height(36.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) { Text("Сформировать отчёт (${capturedSteps}/3)", style = MaterialTheme.typography.labelSmall) }
                }

                if (importingVideo) {
                    Text(
                        text = "Импорт видео: ${((state.importProgress ?: 0f) * 100).toInt()}%",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
    }
}
