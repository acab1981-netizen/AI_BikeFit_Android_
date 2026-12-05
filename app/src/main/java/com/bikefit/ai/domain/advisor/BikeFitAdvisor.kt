package com.bikefit.ai.domain.advisor

import com.bikefit.ai.domain.analysis.CycleMetrics
import com.bikefit.ai.domain.analysis.FrontRearMetrics
import kotlin.math.abs
import kotlin.math.roundToInt

enum class BikeType { ROAD, GRAVEL, MTB }
enum class FlexibilityLevel { LOW, MEDIUM, HIGH }
enum class Status { OPTIMAL, WARNING, CRITICAL }

/** Цель посадки: сдвигает норму наклона спины. */
enum class RideGoal {
    COMFORT, // +4° — расслабленная посадка
    BALANCED,
    AERO     // -4° — низкая посадка
}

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
    val advice: String,
    /** Числовые границы целевой нормы для графической шкалы и PDF. */
    val minTarget: Float? = null,
    val maxTarget: Float? = null,
    /** Единица измерения в карточке и PDF: градусы по умолчанию, мм для KOPS. */
    val displayUnit: String = "°"
)

/** Контейнер метрик всех снятых/импортированных ракурсов. */
data class MultiAngleSession(
    val right: CycleMetrics? = null,
    val left: CycleMetrics? = null,
    val front: FrontRearMetrics? = null,
    val rear: FrontRearMetrics? = null,
    val hasImportedVideo: Boolean = false
)

object BikeFitAdvisor {
    fun evaluate(
        metrics: CycleMetrics,
        profile: RiderBikeProfile,
        goal: RideGoal = RideGoal.BALANCED
    ): List<FitRecommendation> {
        val list = mutableListOf<FitRecommendation>()
        val cadenceHint = metrics.cadenceRpm?.let { rpm ->
            when {
                rpm < 65 -> " Каденс во время замера ${rpm} об/мин ниже 65: в нижней точке колено разгибается сильнее, поэтому оценку высоты седла стоит повторить в комфортном темпе."
                rpm > 110 -> " Каденс во время замера ${rpm} об/мин выше 110: нога не успевает полностью разгибаться, поэтому оценку высоты седла стоит повторить в спокойном темпе."
                else -> ""
            }
        } ?: ""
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
        list.add(kneeRec.copy(
            minTarget = kMin,
            maxTarget = kMax,
            advice = kneeRec.advice + cadenceHint
        ))

        // 1b. KOPS — положение колена относительно оси педали в фазе «3 часа».
        // Перевод в миллиметры через примерную длину голени (≈52% инсима).
        metrics.kopsOffsetRatio?.let { ratio ->
            val shinLengthMm = profile.inseamMm * 0.52f
            val offsetMm = (ratio * shinLengthMm).roundToInt()
            val shiftMm = abs(offsetMm).coerceIn(10, 25)
            val bikeNote = when (profile.bikeType) {
                BikeType.ROAD -> " Для шоссе держите колено чуть впереди оси педали."
                BikeType.GRAVEL -> " Для грэвела допустим чуть больший запас назад."
                BikeType.MTB -> " Для MTB важнее стабильность на подъёмах: не сдвигайте седло слишком вперёд."
            }
            list.add(
                when {
                    ratio > 0.05f -> FitRecommendation(
                        "Сдвиг седла (KOPS)", offsetMm, "-15..+15 мм", Status.WARNING,
                        "Колено на ${abs(offsetMm)} мм впереди оси педали (норма −15..+15 мм). " +
                            "Сдвиньте седло назад на ~$shiftMm мм.$bikeNote",
                        minTarget = -15f, maxTarget = 15f, displayUnit = "мм"
                    )
                    ratio < -0.04f -> FitRecommendation(
                        "Сдвиг седла (KOPS)", offsetMm, "-15..+15 мм", Status.WARNING,
                        "Колено на ${abs(offsetMm)} мм позади оси педали (норма −15..+15 мм). " +
                            "Сдвиньте седло вперёд на ~$shiftMm мм.$bikeNote",
                        minTarget = -15f, maxTarget = 15f, displayUnit = "мм"
                    )
                    else -> FitRecommendation(
                        "Сдвиг седла (KOPS)", offsetMm, "-15..+15 мм", Status.OPTIMAL,
                        "Колено в пределах нормы относительно оси педали. Сдвиг седла не требуется.$bikeNote",
                        minTarget = -15f, maxTarget = 15f, displayUnit = "мм"
                    )
                }
            )
        }

        // 2. Закрытый угол бедра (TDC) + проверка шатунов
        val hipMin = (if (profile.bikeType == BikeType.ROAD) 70f else 74f) + (flexShift * 0.5f)
        val hip = metrics.avgHipTdc
        // Рассчитываем идеальная длина шатуна: Инсим * 0.205
        val idealCrank = (profile.inseamMm * 0.205).roundToInt()
        val crankHint = if (profile.crankLengthMm - idealCrank >= 4.0) {
            " Также ваши шатуны (${profile.crankLengthMm} мм) длинноваты для инсима ${profile.inseamMm} мм — переход на 165–170 мм раскроет бедро."
        } else ""

        // Как именно поднять руль — зависит от колец и угла выноса.
        val raiseHint = buildString {
            if (profile.spacersHeightMm < 20) {
                append(" Добавьте 10 мм колец под вынос (сейчас ${profile.spacersHeightMm} мм).")
            }
            if (profile.stemAngleDeg < 0) {
                append(" Переверните вынос вверх или поставьте вынос с углом +6° (сейчас ${profile.stemAngleDeg}°).")
            }
            if (isEmpty()) append(" Поднимите руль на 10 мм или сдвиньте седло чуть вперед.")
        }

        list.add(
            if (hip < hipMin) {
                FitRecommendation("Угол бедра в верхней точке", hip.roundToInt(), "> ${hipMin.toInt()}°", Status.WARNING,
                    "Слишком закрытый угол в верхней мертвой точке.$raiseHint$crankHint",
                    minTarget = hipMin, maxTarget = 95f)
            } else {
                FitRecommendation("Угол бедра в верхней точке", hip.roundToInt(), "> ${hipMin.toInt()}°", Status.OPTIMAL,
                    "Свободное прохождение верхней мертвой точки без пережатия.",
                    minTarget = hipMin, maxTarget = 95f)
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

        // Сначала определяем наклон корпуса: советы по выносу не должны противоречить друг другу.
        val torso = metrics.avgTorso
        val tShift = when (profile.flexibility) {
            FlexibilityLevel.LOW -> 4f
            FlexibilityLevel.MEDIUM -> 0f
            FlexibilityLevel.HIGH -> -4f
        } + when (goal) {
            RideGoal.COMFORT -> 4f
            RideGoal.BALANCED -> 0f
            RideGoal.AERO -> -4f
        }
        val torsoRange = when (profile.bikeType) {
            BikeType.ROAD -> 35f..45f
            BikeType.GRAVEL -> 45f..55f
            BikeType.MTB -> 50f..65f
        }
        val torsoMin = torsoRange.start + tShift
        val torsoMax = torsoRange.endInclusive + tShift
        val isTorsoTooLow = metrics.avgTorso < torsoMin

        // Уточнение по опциональным параметрам рамы и антропометрии.
        val profileHint = buildString {
            val torso = profile.torsoMm
            val arm = profile.armMm
            val reach = profile.frameReachMm
            val stack = profile.frameStackMm
            if (torso != null && arm != null && reach != null) {
                val upper = torso + arm
                when {
                    upper - reach > 60 -> append(" Сумма торса и рук ${upper} мм больше reach рамы ${reach} мм — посадка растянута.")
                    reach - upper > 60 -> append(" Reach рамы ${reach} мм больше суммы торса и рук ${upper} мм — вынос может быть слишком длинным.")
                }
            }
            if (stack != null && reach != null && stack.toFloat() / reach < 1.3f) {
                append(" Stack ${stack} мм при reach ${reach} мм — низкая рама, проверьте перепад.")
            }
        }
        val reachAdvice = when {
            elbow > 168f || shoulder > sMax -> {
                val targetStem = (profile.stemLengthMm - 15).coerceAtLeast(60)
                FitRecommendation("Длина посадки (Кокпит)", shoulder.roundToInt(), "${sMin.toInt()}–${sMax.toInt()}°", Status.WARNING,
                    "Посадка растянута (локоть ${elbow.roundToInt()}°). Замените вынос ${profile.stemLengthMm} мм на ~$targetStem мм или сдвиньте седло вперед на 5–10 мм.$profileHint")
            }
            shoulder < sMin -> {
                val targetStem = (profile.stemLengthMm + 15).coerceAtMost(140)
                val spacerNote = if (!isTorsoTooLow && profile.spacersHeightMm >= 10) {
                    " или уберите 10–15 мм колец из-под выноса"
                } else ""
                FitRecommendation("Длина посадки (Кокпит)", shoulder.roundToInt(), "${sMin.toInt()}–${sMax.toInt()}°", Status.WARNING,
                    "Посадка слишком короткая/вертикальная. Установите вынос ~$targetStem мм (сейчас ${profile.stemLengthMm} мм)$spacerNote.$profileHint")
            }
            else -> FitRecommendation("Длина посадки (Кокпит)", shoulder.roundToInt(), "${sMin.toInt()}–${sMax.toInt()}°", Status.OPTIMAL,
                "Баланс длины выноса (${profile.stemLengthMm} мм) и сгиба локтя (${elbow.roundToInt()}°) в норме.")
        }
        list.add(reachAdvice.copy(minTarget = sMin, maxTarget = sMax))

        // Карточка 4 — наклон корпуса (спины).
        list.add(
            (when {
                torso > torsoMax -> {
                    val advice = if (profile.spacersHeightMm >= 10) {
                        "Спина слишком вертикальна. Уберите 10–15 мм колец из-под выноса."
                    } else if (profile.stemAngleDeg > -6) {
                        "Спина слишком вертикальна. Переверните вынос вниз или поставьте вынос с отрицательным углом (-6°...-17°)."
                    } else {
                        "Спина слишком вертикальна. Проверьте положение седла и высоту руля."
                    }
                    FitRecommendation("Наклон корпуса (Спина)", torso.roundToInt(), "${torsoMin.toInt()}–${torsoMax.toInt()}°", Status.WARNING, advice)
                }
                torso < torsoMin -> {
                    val advice = if (profile.spacersHeightMm <= 25) {
                        "Посадка слишком низкая/агрессивная. Добавьте 10–15 мм колец (если позволяет шток) или установите вынос с углом +6°...+17°."
                    } else {
                        "Посадка слишком низкая/агрессивная. Увеличьте угол выноса или поднимите руль."
                    }
                    FitRecommendation("Наклон корпуса (Спина)", torso.roundToInt(), "${torsoMin.toInt()}–${torsoMax.toInt()}°", Status.WARNING, advice)
                }
                else -> FitRecommendation("Наклон корпуса (Спина)", torso.roundToInt(), "${torsoMin.toInt()}–${torsoMax.toInt()}°", Status.OPTIMAL, "Наклон корпуса в целевом диапазоне.")
            }).copy(minTarget = torsoMin, maxTarget = torsoMax)
        )

        return list
    }

    /**
     * Мультиракурсная оценка. Высота седла считается по ноге с большим разгибанием,
     * чтобы не перерастянуть связки более слабой стороны.
     */
    fun evaluate(
        session: MultiAngleSession,
        profile: RiderBikeProfile,
        goal: RideGoal = RideGoal.BALANCED
    ): List<FitRecommendation> {
        val result = mutableListOf<FitRecommendation>()
        val primary = listOfNotNull(session.right, session.left).maxByOrNull { it.avgKneeBdc }
        if (primary != null) {
            result.addAll(evaluate(primary, profile, goal))
        } else {
            result.add(
                FitRecommendation(
                    "Протокол замера", 0, "Нужен боковой ракурс", Status.WARNING,
                    "Для расчёта высоты седла снимите правый или левый бок велосипеда."
                )
            )
        }

        val right = session.right
        val left = session.left
        if (right != null && left != null) {
            val kneeDiff = abs(right.avgKneeBdc - left.avgKneeBdc)
            if (kneeDiff >= 4f) {
                // Меньший угол разгибания (= более согнутая нога) считаем короткой — под неё и кладём шим.
                val shortLeg = if (right.avgKneeBdc > left.avgKneeBdc) "левую" else "правую"
                result.add(
                    FitRecommendation(
                        "Асимметрия разгибания ног", kneeDiff.roundToInt(), "< 4°", Status.WARNING,
                        "Право ${right.avgKneeBdc.roundToInt()}°, лево ${left.avgKneeBdc.roundToInt()}°. " +
                            "Под $shortLeg ногу добавьте шим 2–4 мм под шип или проверьте длину шатунов.",
                        minTarget = 0f, maxTarget = 4f
                    )
                )
            }
            val torsoDiff = abs(right.avgTorso - left.avgTorso)
            val shoulderDiff = abs(right.avgShoulder - left.avgShoulder)
            if (torsoDiff >= 5f || shoulderDiff >= 5f) {
                result.add(
                    FitRecommendation(
                        "Скручивание корпуса", maxOf(torsoDiff, shoulderDiff).roundToInt(), "< 5°", Status.WARNING,
                        "Разница наклона спины ${torsoDiff.roundToInt()}° и плеча ${shoulderDiff.roundToInt()}°. " +
                            "Проверьте симметрию посадки и положение таза на седле.",
                        minTarget = 0f, maxTarget = 5f
                    )
                )
            }
        }

        session.front?.let { fr ->
            val worst = maxOf(fr.leftKneeLateralDeviationRatio, fr.rightKneeLateralDeviationRatio)
            if (worst > 0.12f) {
                result.add(
                    FitRecommendation(
                        "Траектория коленей (Вальгус)", (worst * 100).roundToInt(), "< 12%", Status.WARNING,
                        "Колено уходит внутрь по отношению к линии бедро–голеностоп. " +
                            "Проверьте стельки/поддержку свода стопы, положение шипов или шайбы Q-фактора.",
                        minTarget = 0f, maxTarget = 12f
                    )
                )
            }
        }

        session.rear?.let { fr ->
            if (fr.pelvicTiltAmplitudeDeg > 5f) {
                result.add(
                    FitRecommendation(
                        "Перекос / раскачка таза (вид сзади)", fr.pelvicTiltAmplitudeDeg.roundToInt(), "< 5°", Status.CRITICAL,
                        "Опустите седло на 5–10 мм и проверьте ровность седла по линии leftHip–rightHip.",
                        minTarget = 0f, maxTarget = 5f
                    )
                )
            }
        }

        return result
    }
}
