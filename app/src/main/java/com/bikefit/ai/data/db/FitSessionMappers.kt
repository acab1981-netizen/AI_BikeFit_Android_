package com.bikefit.ai.data.db

import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.FitRecommendation
import com.bikefit.ai.domain.advisor.FlexibilityLevel
import com.bikefit.ai.domain.advisor.RiderBikeProfile
import com.bikefit.ai.domain.advisor.Status
import org.json.JSONArray
import org.json.JSONObject

/** Сериализация отчёта и профиля в текст для сохранения в Room (без внешней зависимости). */

fun List<FitRecommendation>.recommendationsToJson(): String {
    val array = JSONArray()
    for (rec in this) {
        array.put(
            JSONObject()
                .put("title", rec.title)
                .put("measuredDeg", rec.measuredDeg)
                .put("targetRange", rec.targetRange)
                .put("status", rec.status.name)
                .put("advice", rec.advice)
                .put("minTarget", rec.minTarget ?: JSONObject.NULL)
                .put("maxTarget", rec.maxTarget ?: JSONObject.NULL)
                .put("displayUnit", rec.displayUnit)
        )
    }
    return array.toString()
}

fun String.toFitRecommendations(): List<FitRecommendation> {
    if (isBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(this)
        buildList {
            for (i in 0 until array.length()) {
                // Битая старая карточка не должна ломать остальные записи истории.
                runCatching {
                    val obj = array.getJSONObject(i)
                    add(
                        FitRecommendation(
                            title = obj.optString("title"),
                            measuredDeg = obj.optInt("measuredDeg"),
                            targetRange = obj.optString("targetRange"),
                            status = runCatching { Status.valueOf(obj.optString("status")) }
                                .getOrDefault(Status.WARNING),
                            advice = obj.optString("advice"),
                            minTarget = obj.optNullableFloat("minTarget"),
                            maxTarget = obj.optNullableFloat("maxTarget"),
                            displayUnit = obj.optString("displayUnit", "°")
                        )
                    )
                }
            }
        }
    }.getOrDefault(emptyList())
}

private fun JSONObject.optNullableFloat(key: String): Float? {
    if (!has(key) || isNull(key)) return null
    val value = optDouble(key, Double.NaN)
    return value.takeIf { !it.isNaN() }?.toFloat()
}

fun RiderBikeProfile.profileToJson(): String = JSONObject()
    .put("heightMm", heightMm)
    .put("inseamMm", inseamMm)
    .put("flexibility", flexibility.name)
    .put("bikeType", bikeType.name)
    .put("crankLengthMm", crankLengthMm)
    .put("frameStackMm", frameStackMm)
    .put("frameReachMm", frameReachMm)
    .put("stemLengthMm", stemLengthMm)
    .put("stemAngleDeg", stemAngleDeg)
    .put("spacersHeightMm", spacersHeightMm)
    .put("torsoMm", torsoMm)
    .put("armMm", armMm)
    .toString()

fun String.toRiderBikeProfile(): RiderBikeProfile {
    if (isBlank()) return RiderBikeProfile(
        heightMm = 1750, inseamMm = 820, flexibility = FlexibilityLevel.MEDIUM,
        bikeType = BikeType.ROAD, crankLengthMm = 172.5, frameStackMm = null,
        frameReachMm = null, stemLengthMm = 100, spacersHeightMm = 20
    )
    val obj = JSONObject(this)
    fun optNullableInt(key: String): Int? {
        val value = obj.opt(key)
        return when (value) {
            null, JSONObject.NULL -> null
            else -> value.toString().toIntOrNull()
        }
    }
    return RiderBikeProfile(
        heightMm = obj.optInt("heightMm", 1750),
        inseamMm = obj.optInt("inseamMm", 820),
        flexibility = runCatching { FlexibilityLevel.valueOf(obj.optString("flexibility")) }
            .getOrDefault(FlexibilityLevel.MEDIUM),
        bikeType = runCatching { BikeType.valueOf(obj.optString("bikeType")) }
            .getOrDefault(BikeType.ROAD),
        crankLengthMm = obj.optDouble("crankLengthMm", 172.5),
        frameStackMm = optNullableInt("frameStackMm"),
        frameReachMm = optNullableInt("frameReachMm"),
        stemLengthMm = obj.optInt("stemLengthMm", 100),
        spacersHeightMm = obj.optInt("spacersHeightMm", 20),
        torsoMm = optNullableInt("torsoMm"),
        armMm = optNullableInt("armMm"),
        stemAngleDeg = obj.optInt("stemAngleDeg", 0)
    )
}
