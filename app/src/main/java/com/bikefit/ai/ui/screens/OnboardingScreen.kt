package com.bikefit.ai.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private data class OnboardingSlide(val title: String, val body: String)

private val SLIDES = listOf(
    OnboardingSlide(
        "Поставьте телефон строго ровно",
        "Установите смартфон на штатив или устойчивую опору в 2–2.5 метрах сбоку от велосипеда на уровне седла/каретки.\n\n" +
            "Используйте встроенный уровень на экране камеры: запись начнется только при отклонении не более 2°, чтобы исключить искажение углов."
    ),
    OnboardingSlide(
        "Подготовьте освещение и форму",
        "Включите яркий фронтальный свет и избегайте контрового освещения из окна позади вас.\n\n" +
            "Наденьте облегающую велоформу (шорты/тайтсы и майку). Свободная одежда мешает нейросети точно находить коленный и тазобедренный суставы."
    ),
    OnboardingSlide(
        "Крутите педали 10 секунд",
        "Сядьте в привычную посадку, возьмитесь за руль (за пистолеты для шоссе/гравия или грипсы для МТБ) и крутите педали в комфортном рабочем темпе 10 секунд. Не смотрите в камеру — смотрите вперед."
    )
)

private const val DISCLAIMER_TITLE = "Важная информация перед началом"

private const val DISCLAIMER_TEXT =
    "Приложение AI BikeFit Assistant предназначено исключительно для информационных и ознакомительных целей. " +
        "Рекомендации по настройке велосипеда формируются автоматически на основе компьютерного зрения и усредненных биомеханических моделей.\n\n" +
        "Приложение не является медицинским изделием и не заменяет консультацию спортивного врача, травматолога или сертифицированного специалиста по байкфиту. " +
        "При наличии болей в коленях, спине или шее прекратите тренировки и обратитесь к врачу. " +
        "Нажимая «Принимаю», вы подтверждаете, что используете рекомендации на свой риск."

/**
 * Онбординг: 3 слайда + обязательное согласие с медицинским дисклеймером (ФЗ-323).
 */
@Composable
fun OnboardingScreen(onComplete: (accepted: Boolean) -> Unit) {
    var page by remember { mutableIntStateOf(0) }
    var accepted by remember { mutableStateOf(false) }

    val isDisclaimer = page == SLIDES.size

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 640.dp)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "AI BikeFit Assistant",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Text(
            text = "Шаг ${minOf(page + 1, SLIDES.size + 1)} из ${SLIDES.size + 1}",
            style = MaterialTheme.typography.labelLarge
        )

        if (isDisclaimer) {
            Text(DISCLAIMER_TITLE, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(DISCLAIMER_TEXT, style = MaterialTheme.typography.bodyMedium)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = accepted, onCheckedChange = { accepted = it })
                Text("Я прочитал(а) и принимаю дисклеймер")
            }
        } else {
            val slide = SLIDES[page]
            Text(slide.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(slide.body, style = MaterialTheme.typography.bodyMedium)
        }

        Spacer(Modifier.height(24.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (page > 0) {
                OutlinedButton(onClick = { page-- }, modifier = Modifier.weight(1f)) {
                    Text("Назад")
                }
            }
            Button(
                onClick = {
                    if (isDisclaimer) {
                        onComplete(accepted)
                    } else {
                        page++
                    }
                },
                enabled = !isDisclaimer || accepted,
                modifier = Modifier.weight(1f)
            ) {
                Text(if (isDisclaimer) "Принимаю" else "Далее")
            }
        }
    }
    }
}
