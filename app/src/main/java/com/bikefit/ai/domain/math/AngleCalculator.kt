package com.bikefit.ai.domain.math

import android.graphics.PointF
import kotlin.math.abs
import kotlin.math.atan2

object AngleCalculator {
    fun calculateAngle(a: PointF, b: PointF, c: PointF): Float {
        val rad1 = atan2((a.y - b.y).toDouble(), (a.x - b.x).toDouble())
        val rad2 = atan2((c.y - b.y).toDouble(), (c.x - b.x).toDouble())
        var deg = abs(Math.toDegrees(rad2 - rad1)).toFloat()
        if (deg > 180f) deg = 360f - deg
        return deg
    }

    fun calculateTorsoAngle(hip: PointF, shoulder: PointF): Float {
        val dx = abs(shoulder.x - hip.x).toDouble()
        val dy = abs(hip.y - shoulder.y).toDouble() // Y растет вниз
        return Math.toDegrees(atan2(dy, dx)).toFloat()
    }
}