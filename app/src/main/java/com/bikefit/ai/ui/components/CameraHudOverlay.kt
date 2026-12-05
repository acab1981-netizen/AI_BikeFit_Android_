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

/**
 * HUD предпросмотра: статусы уровня телефона и захвата позы, плашка текущих углов,
 * подсказка о неверной стороне и адаптивная панель управления замером.
 */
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
    // Левый и правый бок считаются одним шагом: трекер сам выбирает ближнюю сторону.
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
        // HUD с текущими углами: показываем только при захваченном трекере и валидных углах.
        if (angleHudVisible) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 8.dp, end = 12.dp),
                shape = RoundedCornerShape(16.dp),
                color = Color(0x99000000)
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        text = "Колено: ${kneeDeg ?: 0}°",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = "Бедро: ${hipDeg ?: 0}°",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = "Спина: ${spineDeg ?: 0}°",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge
                    )
                    if (hudCadence != null && hudCadence > 0) {
                        Text(
                            text = "Каденс: $hudCadence об/мин",
                            color = Color(0xFF00E676),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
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
                    Text(
                        text = "Шаг $currentStep из ${steps.size} — Полный 3D-замер",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        steps.forEachIndexed { index, angle ->
                            val captured = if (angle == CameraAngle.RIGHT_SIDE) {
                                state.capturedAngles.any { a -> CameraAngle.isSide(a) }
                            } else {
                                angle in state.capturedAngles
                            }
                            val selected = if (angle == CameraAngle.RIGHT_SIDE) {
                                CameraAngle.isSide(state.selectedAngle)
                            } else {
                                state.selectedAngle == angle
                            }
                            FilterChip(
                                selected = selected,
                                onClick = { onSelectAngle(angle) },
                                label = { Text(if (captured) "${index + 1}. ${angle.label} ✓" else "${index + 1}. ${angle.label}") }
                            )
                        }
                    }
                    if (currentStep == 1 && !CameraAngle.isSide(state.selectedAngle)) {
                        Text(
                            text = "Встаньте любым удобным боком к камере — трекер сам определит сторону",
                            style = MaterialTheme.typography.labelSmall
                        )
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
                            onClick = onToggleAngles,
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
