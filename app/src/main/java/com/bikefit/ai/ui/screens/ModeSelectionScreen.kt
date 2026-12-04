package com.bikefit.ai.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bikefit.ai.ui.ResponsiveScreen

/** Стартовый выбор из трёх режимов работы. */
@Composable
fun ModeSelectionScreen(
    onExpressFit: () -> Unit,
    onFull4dFit: () -> Unit,
    onArVideo: () -> Unit
) {
    ResponsiveScreen(modifier = Modifier.fillMaxSize(), contentMaxWidth = 720.dp) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Выберите режим",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Быстрая проверка, подробный анализ или видео с живым скелетом.",
                style = MaterialTheme.typography.bodyMedium
            )

            ModeCard(
                title = "Экспресс-байкфит (Быстрый)",
                subtitle = "Проверка высоты седла и кокпита за 10 секунд по 1 ракурсу",
                actionText = "Начать экспресс",
                onClick = onExpressFit
            )
            ModeCard(
                title = "Полный 4D-байкфит (4 ракурса)",
                subtitle = "Детальный анализ с 4 сторон, поиск асимметрии ног и экспорт в PDF",
                actionText = "Открыть полный режим",
                onClick = onFull4dFit
            )
            ModeCard(
                title = "AR-Видео с живыми углами",
                subtitle = "Запись видео в галерею со скелетом и углами суставов в реальном времени",
                actionText = "Открыть AR-видео",
                onClick = onArVideo
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ModeCard(
    title: String,
    subtitle: String,
    actionText: String,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium)
            Button(
                onClick = onClick,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 14.dp)
            ) { Text(actionText) }
        }
    }
}
