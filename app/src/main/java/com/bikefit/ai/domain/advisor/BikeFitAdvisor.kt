package com.bikefit.ai.domain.advisor

import com.bikefit.ai.domain.analysis.CycleMetrics
import kotlin.math.roundToInt

enum class BikeType { ROAD, GRAVEL, MTB }
enum class FlexibilityLevel { LOW, MEDIUM, HIGH }
enum class Status { OPTIMAL, WARNING, CRITICAL }

data class RiderBikeProfile(
    val heightMm: Int,
    val inseamMm: Int,
    val flexibility: FlexibilityLevel,
    val bikeType: BikeType,
    val crankLengthMm: Double,
    val frameStackMm: Int?,
    val frameReachMm: Int?,
    val stemLengthMm: Int,
    val spacersHeightMm: Int,
    // Дополнительные параметры из раздела 2 ТЗ (опциональные)
    val torsoMm: Int? = null,
    val armMm: Int? = null,
    val stemAngleDeg: Int = 0
)

data class FitRecommendation(
    val title: String,
    val measuredDeg: Int,
    val targetRange: String,
    val status: Status,
    val advice: String
)

object BikeFitAdvisor {
    fun evaluate(metrics: CycleMetrics, profile: RiderBikeProfile): List<FitRecommendation> {
        val list = mutableListOf<FitRecommendation>()
        val flexShift = when (profile.flexibility) {
            FlexibilityLevel.LOW -> 4f
            FlexibilityLevel.MEDIUM -> 0f
            FlexibilityLevel.HIGH -> -4f
        }

        // 1. Высота седла (Колено BDC)
        val (kMin, kMax) = when (profile.bikeType) {
            BikeType.ROAD -> 140f to 150f
            BikeType.GRAVEL -> 138f to 148f
            BikeType.MTB -> 135f to 145f
        }
        val knee = metrics.avgKneeBdc
        val kneeRec = when {
            metrics.pelvicRockingRatio > 0.045f && knee >= kMin -> {
                FitRecommendation("Высота седла (Раскачка таза)", knee.roundToInt(), "${kMin.toInt()}–${kMax.toInt()}°", Status.CRITICAL,
                    "Обнаружена раскачка таза при педалировании. Опустите седло на 8–10 мм, чтобы стабилизировать посадку.")
            }
            knee < kMin -> {
                val mm = ((kMin - knee) * 2.5f).roundToInt().coerceAtLeast(3)
                FitRecommendation("Высота седла", knee.roundToInt(), "${kMin.toInt()}–${kMax.toInt()}°",
                    if (kMin - knee > 6f) Status.CRITICAL else Status.WARNING,
                    "Седло слишком низко. Поднимите седло на ~$mm мм для разгрузки коленного сустава.")
            }
            knee > kMax -> {
                val mm = ((knee - kMax) * 2.5f).roundToInt().coerceAtLeast(3)
                FitRecommendation("Высота седла", knee.roundToInt(), "${kMin.toInt()}–${kMax.toInt()}°",
                    if (knee - kMax > 5f) Status.CRITICAL else Status.WARNING,
                    "Седло слишком высоко. Опустите седло на ~$mm мм во избежание перерастяжения связок.")
            }
            else -> FitRecommendation("Высота седла", knee.roundToInt(), "${kMin.toInt()}–${kMax.toInt()}°", Status.OPTIMAL,
                "Оптимальное разгибание ноги в нижней точке. Регулировка не требуется.")
        }
        list.add(kneeRec)

        // 2. Закрытый угол бедра (TDC) + проверка шатунов
        val hipMin = (if (profile.bikeType == BikeType.ROAD) 70f else 74f) + (flexShift * 0.5f)
        val hip = metrics.avgHipTdc
        // Рассчитываем идеальная длина шатуна: Инсим * 0.205
        val idealCrank = (profile.inseamMm * 0.205).roundToInt()
        val crankHint = if (profile.crankLengthMm - idealCrank >= 4.0) {
            " Также ваши шатуны (${profile.crankLengthMm} мм) длинноваты для инсима ${profile.inseamMm} мм — переход на 165–170 мм раскроет бедро."
        } else ""

        list.add(
            if (hip < hipMin) {
                FitRecommendation("Угол бедра в верхней точке", hip.roundToInt(), "> ${hipMin.toInt()}°", Status.WARNING,
                    "Слишком закрытый угол в верхней мертвой точке. Поднимите руль на 10 мм или сдвиньте седло чуть вперед.$crankHint")
            } else {
                FitRecommendation("Угол бедра в верхней точке", hip.roundToInt(), "> ${hipMin.toInt()}°", Status.OPTIMAL,
                    "Свободное прохождение верхней мертвой точки без пережатия.")
            }
        )

        // 3. Длина посадки (Плечо и Локоть)
        val (sMin, sMax) = when (profile.bikeType) {
            BikeType.ROAD -> 80f to 95f
            BikeType.GRAVEL -> 75f to 90f
            BikeType.MTB -> 70f to 85f
        }
        val shoulder = metrics.avgShoulder
        val elbow = metrics.avgElbow
        val reachAdvice = when {
            elbow > 168f || shoulder > sMax -> {
                val targetStem = (profile.stemLengthMm - 15).coerceAtLeast(60)
                FitRecommendation("Длина посадки (Кокпит)", shoulder.roundToInt(), "${sMin.toInt()}–${sMax.toInt()}°", Status.WARNING,
                    "Посадка растянута (локоть ${elbow.roundToInt()}°). Замените вынос ${profile.stemLengthMm} мм на ~$targetStem мм или сдвиньте седло вперед на 5–10 мм.")
            }
            shoulder < sMin -> {
                val targetStem = (profile.stemLengthMm + 15).coerceAtMost(140)
                val spacerNote = if (profile.spacersHeightMm >= 10) " или уберите 10–15 мм колец из-под выноса" else ""
                FitRecommendation("Длина посадки (Кокпит)", shoulder.roundToInt(), "${sMin.toInt()}–${sMax.toInt()}°", Status.WARNING,
                    "Посадка слишком короткая/вертикальная. Установите вынос ~$targetStem мм (сейчас ${profile.stemLengthMm} мм)$spacerNote.")
            }
            else -> FitRecommendation("Длина посадки (Кокпит)", shoulder.roundToInt(), "${sMin.toInt()}–${sMax.toInt()}°", Status.OPTIMAL,
                "Баланс длины выноса (${profile.stemLengthMm} мм) и сгиба локтя (${elbow.roundToInt()}°) в норме.")
        }
        list.add(reachAdvice)

        return list
    }
}
