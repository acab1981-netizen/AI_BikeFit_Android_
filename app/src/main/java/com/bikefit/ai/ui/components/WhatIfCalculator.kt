package com.bikefit.ai.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bikefit.ai.domain.advisor.FitRecommendation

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
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "Свернуть" else "Развернуть"
            )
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
