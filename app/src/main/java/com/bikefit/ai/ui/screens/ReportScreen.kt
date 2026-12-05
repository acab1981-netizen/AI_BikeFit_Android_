package com.bikefit.ai.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bikefit.ai.ui.ResponsiveScreen
import com.bikefit.ai.ui.components.RecommendationCard
import com.bikefit.ai.ui.components.WhatIfCalculator
import com.bikefit.ai.viewmodel.BikeFitUiState

/** Экран «Результаты подгонки»: карточки рекомендаций, «Что если?» и экспорт PDF. */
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

            state.cadenceRpm?.let { rpm ->
                val cadenceStatus = when {
                    rpm < 65 -> "низкий — колено разгибается сильнее"
                    rpm > 110 -> "высокий — колено не успевает разгибаться"
                    else -> "в норме"
                }
                Text(
                    text = "Каденс во время замера: $rpm об/мин ($cadenceStatus)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (rpm in 65..110) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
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
