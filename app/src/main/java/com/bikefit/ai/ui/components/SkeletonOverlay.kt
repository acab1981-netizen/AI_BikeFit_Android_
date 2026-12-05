package com.bikefit.ai.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import com.bikefit.ai.domain.analysis.FrontRearPose
import com.bikefit.ai.domain.analysis.LiveAngleStats
import com.bikefit.ai.domain.analysis.TrackedSidePose
import com.bikefit.ai.domain.analysis.TrackerState
import com.bikefit.ai.domain.math.AngleCalculator

@Composable
fun SkeletonOverlay(
    frontRearPose: FrontRearPose? = null,
    imageWidth: Int,
    imageHeight: Int,
    tiltDegrees: Float = 0f,
    secondsLeft: Int = 10,
    isRecording: Boolean = false,
    onStartClick: (() -> Boolean)? = null,
    trackedPose: TrackedSidePose? = null,
    isSideAngle: Boolean = true,
    liveAngleStats: LiveAngleStats? = null,
    showAngles: Boolean = false
) {
    val trackerState = trackedPose?.state
    val sideAvailable = isSideAngle && trackedPose?.frame != null && trackerState != TrackerState.LOST
    val sideLocked = sideAvailable && trackerState == TrackerState.LOCKED
    val frontRearAvailable = !isSideAngle && frontRearPose != null && trackerState != TrackerState.LOST
    val frontRearLocked = frontRearAvailable && trackerState == TrackerState.LOCKED
    val personInFrame = sideAvailable || frontRearAvailable
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (!personInFrame) {
                val ghost = Color(0x88FFFFFF)
                val dash = PathEffect.dashPathEffect(floatArrayOf(16f, 12f), 0f)
                val zoneW = size.width * 0.55f
                val zoneH = size.height * 0.72f
                val zoneTopLeft = Offset((size.width - zoneW) / 2f, (size.height - zoneH) / 2f)
                drawRoundRect(
                    color = ghost,
                    topLeft = zoneTopLeft,
                    size = Size(zoneW, zoneH),
                    cornerRadius = CornerRadius(24f, 24f),
                    style = Stroke(width = 4f, pathEffect = dash)
                )
                val wheelR = zoneH * 0.18f
                val wheelY = zoneTopLeft.y + zoneH * 0.72f
                drawCircle(ghost, wheelR, Offset(zoneTopLeft.x + zoneW * 0.22f, wheelY), style = Stroke(width = 4f, pathEffect = dash))
                drawCircle(ghost, wheelR, Offset(zoneTopLeft.x + zoneW * 0.78f, wheelY), style = Stroke(width = 4f, pathEffect = dash))
                drawLine(
                    ghost,
                    Offset(zoneTopLeft.x + zoneW * 0.22f, wheelY),
                    Offset(zoneTopLeft.x + zoneW * 0.55f, zoneTopLeft.y + zoneH * 0.45f),
                    strokeWidth = 4f,
                    pathEffect = dash
                )
                drawLine(
                    ghost,
                    Offset(zoneTopLeft.x + zoneW * 0.78f, wheelY),
                    Offset(zoneTopLeft.x + zoneW * 0.55f, zoneTopLeft.y + zoneH * 0.45f),
                    strokeWidth = 4f,
                    pathEffect = dash
                )
            }

            if (imageWidth <= 0 || imageHeight <= 0) return@Canvas
            val sourceAspect = imageWidth.toFloat() / imageHeight
            val targetAspect = size.width / size.height
            val scaledWidth: Float
            val scaledHeight: Float
            if (sourceAspect > targetAspect) {
                scaledHeight = size.height
                scaledWidth = size.height * sourceAspect
            } else {
                scaledWidth = size.width
                scaledHeight = size.width / sourceAspect
            }
            val offsetX = (size.width - scaledWidth) / 2f
            val offsetY = (size.height - scaledHeight) / 2f
            fun mapPt(p: android.graphics.PointF) = Offset(
                offsetX + p.x / imageWidth * scaledWidth,
                offsetY + p.y / imageHeight * scaledHeight
            )

            // Side skeleton: show in ACQUISITION (dim) and LOCKED (bright).
            if (sideAvailable) {
                val p = trackedPose!!.frame!!
                val alpha = if (sideLocked) 1f else 0.45f
                val lineColor = Color(0xFF00E676).copy(alpha = alpha)
                val jointColor = Color.White.copy(alpha = if (sideLocked) 1f else 0.55f)
                val armChain = listOf(p.wrist, p.elbow, p.shoulder).map(::mapPt)
                val bodyChain = listOf(p.shoulder, p.hip, p.knee, p.ankle).map(::mapPt)
                for (chain in listOf(armChain, bodyChain)) {
                    for (i in 0 until chain.lastIndex) {
                        drawLine(lineColor, chain[i], chain[i + 1], strokeWidth = if (sideLocked) 10f else 7f)
                    }
                }
                armChain.forEach { drawCircle(jointColor, radius = if (sideLocked) 14f else 10f, center = it) }
                bodyChain.drop(1).forEach { drawCircle(jointColor, radius = if (sideLocked) 14f else 10f, center = it) }

                if (showAngles && sideLocked) {
                    val stats = liveAngleStats
                    val kneeCurrent = AngleCalculator.calculateAngle(p.hip, p.knee, p.ankle)
                    val hipCurrent = AngleCalculator.calculateAngle(p.shoulder, p.hip, p.knee)
                    val elbowCurrent = AngleCalculator.calculateAngle(p.shoulder, p.elbow, p.wrist)
                    val shoulderCurrent = AngleCalculator.calculateAngle(p.hip, p.shoulder, p.elbow)

                    val placed = mutableListOf<android.graphics.RectF>()
                    val density = density
                    val baseOffset = 40f * density

                    fun drawBadge(anchor: Offset, a: Offset, b: Offset, c: Offset, current: Float, maxV: Float?, minV: Float?) {
                        val ba = Offset(a.x - b.x, a.y - b.y)
                        val bc = Offset(c.x - b.x, c.y - b.y)
                        val baLen = kotlin.math.sqrt(ba.x * ba.x + ba.y * ba.y).coerceAtLeast(1f)
                        val bcLen = kotlin.math.sqrt(bc.x * bc.x + bc.y * bc.y).coerceAtLeast(1f)
                        var bis = Offset(ba.x / baLen + bc.x / bcLen, ba.y / baLen + bc.y / bcLen)
                        val bisLen = kotlin.math.sqrt(bis.x * bis.x + bis.y * bis.y)
                        if (bisLen < 0.001f) bis = Offset(-1f, -1f) else bis = Offset(bis.x / bisLen, bis.y / bisLen)

                        val cardW = 54f * density
                        val cardH = 42f * density
                        var offset = baseOffset
                        var rect: android.graphics.RectF
                        var tries = 0
                        do {
                            val center = Offset(anchor.x + bis.x * offset, anchor.y + bis.y * offset)
                            val left = center.x - cardW / 2f
                            val top = center.y - cardH / 2f
                            rect = android.graphics.RectF(left, top, left + cardW, top + cardH)
                            val overlap = placed.any { android.graphics.RectF.intersects(it, rect) }
                            if (!overlap) break
                            offset += 22f * density
                            tries++
                        } while (tries < 6)
                        placed.add(rect)

                        drawLine(
                            color = Color(0xCCFFFFFF),
                            start = anchor,
                            end = Offset(rect.centerX(), rect.centerY()),
                            strokeWidth = 2f
                        )
                        drawRoundRect(
                            color = Color(0xCC121417),
                            topLeft = Offset(rect.left, rect.top),
                            size = Size(rect.width(), rect.height()),
                            cornerRadius = CornerRadius(8f * density, 8f * density)
                        )
                        drawContext.canvas.nativeCanvas.apply {
                            val maxText = if (maxV != null) "\u25B2 ${maxV.toInt()}\u00B0" else "\u25B2 --"
                            val curText = "${current.toInt()}\u00B0"
                            val minText = if (minV != null) "\u25BC ${minV.toInt()}\u00B0" else "\u25BC --"
                            val paintMax = android.graphics.Paint().apply {
                                color = android.graphics.Color.parseColor("#4ADE80")
                                textSize = 10f * density
                                isAntiAlias = true
                            }
                            val paintCur = android.graphics.Paint().apply {
                                color = android.graphics.Color.WHITE
                                textSize = 13f * density
                                isFakeBoldText = true
                                isAntiAlias = true
                            }
                            val paintMin = android.graphics.Paint().apply {
                                color = android.graphics.Color.parseColor("#FACC15")
                                textSize = 10f * density
                                isAntiAlias = true
                            }
                            val cx = rect.centerX()
                            fun drawCentered(text: String, y: Float, paint: android.graphics.Paint) {
                                val tw = paint.measureText(text)
                                drawText(text, cx - tw / 2f, y, paint)
                            }
                            drawCentered(maxText, rect.top + 12f * density, paintMax)
                            drawCentered(curText, rect.top + 25f * density, paintCur)
                            drawCentered(minText, rect.top + 37f * density, paintMin)
                        }
                    }

                    val shoulderPt = mapPt(p.shoulder)
                    val elbowPt = mapPt(p.elbow)
                    val wristPt = mapPt(p.wrist)
                    val hipPt = mapPt(p.hip)
                    val kneePt = mapPt(p.knee)
                    val anklePt = mapPt(p.ankle)

                    drawBadge(kneePt, hipPt, kneePt, anklePt, kneeCurrent, stats?.knee?.maxDeg, stats?.knee?.minDeg)
                    drawBadge(hipPt, shoulderPt, hipPt, kneePt, hipCurrent, stats?.hip?.maxDeg, stats?.hip?.minDeg)
                    drawBadge(elbowPt, shoulderPt, elbowPt, wristPt, elbowCurrent, stats?.elbow?.maxDeg, stats?.elbow?.minDeg)
                    drawBadge(shoulderPt, hipPt, shoulderPt, elbowPt, shoulderCurrent, stats?.shoulder?.maxDeg, stats?.shoulder?.minDeg)
                }
            }

            // FRONT/REAR: draw both legs and pelvis/shoulder lines; dim in ACQUISITION.
            if (frontRearAvailable) {
                val fr = frontRearPose!!
                val alpha = if (frontRearLocked) 1f else 0.45f
                val lineColor = Color(0xFF00E676).copy(alpha = alpha)
                val jointColor = Color.White.copy(alpha = if (frontRearLocked) 1f else 0.55f)
                val leftHip = mapPt(fr.leftHip)
                val rightHip = mapPt(fr.rightHip)
                val leftAnkle = mapPt(fr.leftAnkle)
                val rightAnkle = mapPt(fr.rightAnkle)
                val leftKnee = fr.leftKnee?.let(::mapPt)
                val rightKnee = fr.rightKnee?.let(::mapPt)
                val leftShoulder = fr.leftShoulder?.let(::mapPt)
                val rightShoulder = fr.rightShoulder?.let(::mapPt)

                val ptsLeft = listOfNotNull(leftShoulder, leftHip, leftKnee, leftAnkle)
                val ptsRight = listOfNotNull(rightShoulder, rightHip, rightKnee, rightAnkle)
                for (i in 0 until ptsLeft.lastIndex) {
                    drawLine(lineColor, ptsLeft[i], ptsLeft[i + 1], strokeWidth = if (frontRearLocked) 10f else 7f)
                }
                for (i in 0 until ptsRight.lastIndex) {
                    drawLine(lineColor, ptsRight[i], ptsRight[i + 1], strokeWidth = if (frontRearLocked) 10f else 7f)
                }
                if (leftShoulder != null && rightShoulder != null) {
                    drawLine(lineColor, leftShoulder, rightShoulder, strokeWidth = if (frontRearLocked) 8f else 6f)
                }
                drawLine(lineColor, leftHip, rightHip, strokeWidth = if (frontRearLocked) 8f else 6f)
                listOfNotNull(leftShoulder, rightShoulder, leftHip, rightHip, leftKnee, rightKnee, leftAnkle, rightAnkle).forEach {
                    drawCircle(jointColor, radius = if (frontRearLocked) 12f else 9f, center = it)
                }
            }
        }

        if (!personInFrame) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp, start = 12.dp, end = 12.dp),
                shape = RoundedCornerShape(16.dp),
                color = Color(0x99000000)
            ) {
                Text(
                    text = "Встаньте в кадр полностью, на расстоянии 2–2.5 м",
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}
