package com.bikefit.ai.report

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.FitRecommendation
import com.bikefit.ai.domain.advisor.FlexibilityLevel
import com.bikefit.ai.domain.advisor.RiderBikeProfile
import com.bikefit.ai.domain.advisor.Status
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Формирует отчёт замера в формате A4 средствами android.graphics.pdf.PdfDocument. */
class ReportExporter(private val context: Context) {

    fun export(
        timestampMs: Long,
        profile: RiderBikeProfile,
        recommendations: List<FitRecommendation>,
        cadenceRpm: Int? = null
    ): File {
        val document = PdfDocument()

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
        }
        val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(27, 94, 32)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(55, 55, 55)
            textSize = 11f
        }
        val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
        }
        val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GRAY
            textSize = 9f
        }

        var pageNumber = 1
        var pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
        var page = document.startPage(pageInfo)
        var canvas: Canvas = page.canvas
        var y = TOP_MARGIN

        fun nextPage() {
            document.finishPage(page)
            pageNumber++
            pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
            page = document.startPage(pageInfo)
            canvas = page.canvas
            y = TOP_MARGIN
        }

        fun line(text: String, paint: Paint, leading: Float = 16f) {
            if (y + leading > PAGE_HEIGHT - BOTTOM_MARGIN) nextPage()
            y += leading
            canvas.drawText(text, MARGIN, y, paint)
        }

        fun wrapped(text: String, paint: Paint, leading: Float = 15f) {
            var current = ""
            fun flush() {
                if (current.isNotEmpty()) {
                    line(current, paint, leading)
                    current = ""
                }
            }
            for (word in text.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (paint.measureText(candidate) <= CONTENT_WIDTH) {
                    current = candidate
                    continue
                }
                flush()
                if (paint.measureText(word) <= CONTENT_WIDTH) {
                    current = word
                } else {
                    var chunk = ""
                    for (ch in word) {
                        if (paint.measureText(chunk + ch) > CONTENT_WIDTH && chunk.isNotEmpty()) {
                            line(chunk, paint, leading)
                            chunk = ""
                        }
                        chunk += ch
                    }
                    current = chunk
                }
            }
            flush()
        }

        // --- Заголовок ---
        line("AI BikeFit Assistant — Отчет анализа посадки", titlePaint, 24f)
        line("Дата замера: ${formatDate(timestampMs)}", bodyPaint, 18f)
        line("Тип замера: Full 3D Fit — Полный замер (бок, спереди, сзади)", bodyPaint, 14f)
        y += 8f

        // --- Исходные параметры ---
        line("1. Исходные параметры райдера и велосипеда", sectionPaint, 20f)
        line("Тип велосипеда: ${bikeLabel(profile.bikeType)}", bodyPaint)
        line("Рост: ${profile.heightMm} мм | Инсим: ${profile.inseamMm} мм | Гибкость: ${flexibilityLabel(profile.flexibility)}", bodyPaint)
        line("Шатуны: ${formatMm(profile.crankLengthMm)} мм | Вынос: ${profile.stemLengthMm} мм | Кольца: ${profile.spacersHeightMm} мм", bodyPaint)
        val frameText = listOfNotNull(
            profile.frameStackMm?.let { "Stack $it мм" },
            profile.frameReachMm?.let { "Reach $it мм" },
            profile.torsoMm?.let { "Торс $it мм" },
            profile.armMm?.let { "Руки $it мм" }
        ).joinToString(" | ")
        if (frameText.isNotEmpty()) line(frameText, bodyPaint)
        line("Угол выноса: ${profile.stemAngleDeg}°", bodyPaint)
                val effectiveCadence = cadenceRpm ?: recommendations.firstNotNullOfOrNull { rec ->
            val source = "${rec.title} ${rec.advice} ${rec.targetRange}"
            Regex("""(\d{2,3})\s*об/мин""").find(source)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }
        val cadenceText = when {
            effectiveCadence == null || effectiveCadence <= 0 -> "Каденс во время замера: не определён"
            effectiveCadence < 65 -> "Каденс во время замера: $effectiveCadence об/мин (низкий — желательно прибавить нагрузку)"
            effectiveCadence > 110 -> "Каденс во время замера: $effectiveCadence об/мин (высокий — можно на ступень тяжелее)"
            else -> "Каденс во время замера: $effectiveCadence об/мин (норма 65–110)"
        }
        line(cadenceText, bodyPaint)
        y += 10f

        // --- Измерения и рекомендации ---
        line("2. Измеренные углы, нормы и рекомендации", sectionPaint, 20f)
        if (recommendations.isEmpty()) {
            line("Нет данных измерений.", bodyPaint)
        } else {
            recommendations.forEachIndexed { index, rec ->
                line("${index + 1}. ${rec.title}", boldPaint, 18f)
                line("Измерено: ${rec.measuredDeg}${rec.displayUnit} | Норма: ${rec.targetRange} | Статус: ${statusLabel(rec.status)}", bodyPaint)
                // Отделяем текст измерения от графической шкалы.
                y += 14f
                if (y > 760f) nextPage()
                drawRangeScale(canvas, rec, y, MARGIN, CONTENT_WIDTH, boldPaint)
                // Шкала + подпись градусов под маркером не перекрывают рекомендацию.
                y += 28f
                wrapped("Рекомендация: ${rec.advice}", bodyPaint)
                y += 8f
            }
        }

        y += 6f
        line("Отчёт сформирован приложением AI BikeFit Assistant", notePaint, 14f)

        document.finishPage(page)
        // Держим только один актуальный отчёт, чтобы кэш не разрастался.
        val dir = File(context.cacheDir, "reports").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "bikefit_report_${timestampMs}.pdf")
        try {
            FileOutputStream(file).use { document.writeTo(it) }
        } finally {
            document.close()
        }
        return file
    }

    /** Рисует такую же шкалу, как в карточке отчёта, внутри PDF A4. */
    private fun drawRangeScale(
        canvas: Canvas,
        rec: FitRecommendation,
        top: Float,
        left: Float,
        width: Float,
        labelPaint: Paint
    ) {
        val trackHeight = 8f
        val centerY = top + trackHeight / 2f
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E0E0E0") }
        val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#4CAF50") }
        val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when (rec.status) {
                Status.OPTIMAL -> Color.parseColor("#4CAF50")
                Status.WARNING -> Color.parseColor("#F9A825")
                Status.CRITICAL -> Color.parseColor("#C62828")
            }
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }

        val fallbackRange = parsePdfTargetRange(rec.targetRange)
        val targetMin = rec.minTarget ?: fallbackRange?.first
        val targetMax = rec.maxTarget ?: fallbackRange?.second
        val hasTarget = targetMin != null
        val lo = (targetMin ?: rec.measuredDeg.toFloat()) - 15f
        val hi = (targetMax ?: targetMin ?: rec.measuredDeg.toFloat()) + 15f
        val safeLo = if (hi - lo < 1f) lo - 10f else lo
        val safeHi = if (hi - lo < 1f) hi + 10f else hi
        fun x(value: Float) = (left + (value - safeLo) / (safeHi - safeLo) * width).coerceIn(left, left + width)

        canvas.drawRect(left, top, left + width, top + trackHeight, trackPaint)
        if (hasTarget) {
            val targetLeft = x(targetMin!!).coerceAtMost(x(targetMax ?: safeHi))
            val targetRight = x(targetMin!!).coerceAtLeast(x(targetMax ?: safeHi))
            canvas.drawRect(targetLeft, top, targetRight.coerceAtLeast(targetLeft + 2f), top + trackHeight, targetPaint)
        }

        val markerX = x(rec.measuredDeg.toFloat())
        canvas.drawLine(markerX, top - 3f, markerX, top + trackHeight + 3f, borderPaint)
        canvas.drawCircle(markerX, centerY, 5f, markerPaint)
        canvas.drawCircle(markerX, centerY, 5f, borderPaint)
        canvas.drawText("${rec.measuredDeg}${rec.displayUnit}", markerX + 7f, top + trackHeight + 15f, labelPaint)
    }

    private fun parsePdfTargetRange(range: String): Pair<Float, Float?>? {
        val cleaned = range.replace("°", "").replace("%", "").trim()
        if (cleaned.startsWith(">")) {
            return cleaned.drop(1).trim().toFloatOrNull()?.let { it to null }
        }
        val parts = cleaned.split("–", "-").map { it.trim() }
        if (parts.size == 2) {
            val min = parts[0].toFloatOrNull()
            val max = parts[1].toFloatOrNull()
            if (min != null && max != null) return min to max
        }
        return null
    }

    companion object {
        private const val PAGE_WIDTH = 595  // A4, 72 dpi
        private const val PAGE_HEIGHT = 842
        private const val MARGIN = 40f
        private const val TOP_MARGIN = 48f
        private const val BOTTOM_MARGIN = 48f
        private const val CONTENT_WIDTH = PAGE_WIDTH - 2 * MARGIN

        /** Открывает системный выбор приложения, чтобы сохранить в «Загрузки» или отправить. */
        fun sharePdf(context: Context, file: File) {
            try {
                val uri: Uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "AI BikeFit Assistant — отчёт анализа посадки")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(intent, "Сохранить или отправить PDF")
                )
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    "Ошибка экспорта PDF: ${e.message}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        private fun formatDate(timestampMs: Long): String =
            SimpleDateFormat("dd.MM.yyyy HH:mm", Locale("ru")).format(Date(timestampMs))

        private fun formatMm(value: Double): String =
            if (value % 1.0 == 0.0) value.toInt().toString() else value.toString()

        private fun statusLabel(status: Status): String = when (status) {
            Status.OPTIMAL -> "Норма"
            Status.WARNING -> "Внимание"
            Status.CRITICAL -> "Критично"
        }

        private fun bikeLabel(type: BikeType): String = when (type) {
            BikeType.ROAD -> "Шоссе"
            BikeType.GRAVEL -> "Гравий"
            BikeType.MTB -> "MTB"
        }

        private fun flexibilityLabel(level: FlexibilityLevel): String = when (level) {
            FlexibilityLevel.LOW -> "Низкая"
            FlexibilityLevel.MEDIUM -> "Средняя"
            FlexibilityLevel.HIGH -> "Высокая"
        }
    }
}

