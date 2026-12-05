package com.bikefit.ai.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bikefit.ai.domain.advisor.FitRecommendation
import com.bikefit.ai.domain.advisor.Status

/** Карточка рекомендации со шкалой нормы (зелёный / жёлтый / красный индикатор). */
@Composable
fun RecommendationCard(rec: FitRecommendation) {
    val borderColor = when (rec.status) {
        Status.OPTIMAL -> Color(0xFF2E7D32)
        Status.WARNING -> Color(0xFFF9A825)
        Status.CRITICAL -> Color(0xFFC62828)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = borderColor.copy(alpha = 0.1f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    rec.title,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "${rec.measuredDeg}${rec.displayUnit} (норма ${rec.targetRange})",
                    color = borderColor,
                    fontWeight = FontWeight.Bold
                )
            }
            // Горизонтальный индикатор: зелёная зона целевого диапазона + точка измеренного угла.
            RangeIndicator(
                measuredDeg = rec.measuredDeg,
                targetRange = rec.targetRange,
                accentColor = borderColor,
                minTarget = rec.minTarget,
                maxTarget = rec.maxTarget
            )
            Text(rec.advice, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Парсит targetRange вида «140–150°» / «> 70°». null — диапазон не распознан. */
private fun parseTargetRange(range: String): Pair<Float, Float?>? {
    val cleaned = range.replace("°", "").trim()
    if (cleaned.startsWith(">")) {
        val v = cleaned.drop(1).trim().toFloatOrNull() ?: return null
        return v to null
    }
    val parts = cleaned.split("–", "-").map { it.trim() }
    if (parts.size == 2) {
        val a = parts[0].toFloatOrNull()
        val b = parts[1].toFloatOrNull()
        if (a != null && b != null) return a to b
    }
    return null
}

@Composable
fun RangeIndicator(
    measuredDeg: Int,
    targetRange: String,
    accentColor: Color,
    minTarget: Float? = null,
    maxTarget: Float? = null
) {
    val parsed = parseTargetRange(targetRange)
    val measured = measuredDeg.toFloat()
    val targetMin = minTarget ?: parsed?.first
    val targetMax = maxTarget ?: parsed?.second
    val green = Color(0xFF00E676)

    Canvas(modifier = Modifier.fillMaxWidth().height(24.dp)) {
        val trackH = 7f
        val cy = size.height / 2f
        // Масштаб строго targetMin - 15 .. targetMax + 15; измерение не расширяет шкалу.
        var lo = (targetMin ?: measured) - 15f
        var hi = (targetMax ?: targetMin ?: measured) + 15f
        if (hi - lo < 1f) { lo -= 10f; hi += 10f }
        fun x(v: Float) = ((v - lo) / (hi - lo) * size.width).coerceIn(0f, size.width)

        // Серая фоновая полоса.
        drawRoundRect(
            color = Color.Gray.copy(alpha = 0.3f),
            topLeft = Offset(0f, cy - trackH / 2f),
            size = Size(size.width, trackH),
            cornerRadius = CornerRadius(trackH / 2f, trackH / 2f)
        )
        // Зелёная зона целевого диапазона minTarget..maxTarget.
        if (targetMin != null) {
            val gMin = x(targetMin)
            val gMax = x(targetMax ?: hi - 15f)
            val left = kotlin.math.min(gMin, gMax)
            val right = kotlin.math.max(gMin, gMax)
            drawRoundRect(
                color = green.copy(alpha = 0.45f),
                topLeft = Offset(left, cy - trackH),
                size = Size((right - left).coerceAtLeast(2f), trackH * 2f),
                cornerRadius = CornerRadius(trackH, trackH)
            )
        }
        // Белый круг + обводка цвета статуса, позиция строго measuredDeg.
        val marker = Offset(x(measured), cy)
        drawCircle(color = Color.White, radius = 8f, center = marker)
        drawCircle(
            color = accentColor,
            radius = 6f,
            center = marker,
            style = Stroke(width = 3f)
        )
    }
}
