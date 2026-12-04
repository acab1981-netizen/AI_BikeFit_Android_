package com.bikefit.ai.domain.math

import android.graphics.PointF
import com.bikefit.ai.domain.analysis.FramePose
import com.bikefit.ai.domain.analysis.JointAngleStats
import com.bikefit.ai.domain.analysis.LiveAngleStats
import kotlin.math.abs
import kotlin.math.atan2

/**
 * Calculates angle (in degrees) between three consecutive points A, B, C where B is the joint.
 * The result is normalized to be between 0 and 180 degrees.
 */
object AngleCalculator {

    fun calculateAngle(a: PointF, b: PointF, c: PointF): Float {
        val rad1 = atan2((a.y - b.y).toDouble(), (a.x - b.x).toDouble())
        val rad2 = atan2((c.y - b.y).toDouble(), (c.x - b.x).toDouble())
        var deg = abs(Math.toDegrees(rad2 - rad1)).toFloat()
        if (deg > 180f) deg = 360f - deg
        return deg
    }

    /** Calculates the angle of the torso segment defined by Hip and Shoulder. */
    fun calculateTorsoAngle(hip: PointF, shoulder: PointF): Float {
        val dx = abs(shoulder.x - hip.x).toDouble()
        val dy = abs(shoulder.y - hip.y).toDouble() // Assuming Y increases downwards (standard Android coordinates)
        // Use hypot for a proper distance/angle calculation based on delta X and delta Y
        return Math.toDegrees(atan2(dy, dx)).toFloat()
    }

    /** Calculates JointAngleStats by analyzing the current pose's angles. */
    fun calculateJointStats(pose: FramePose, jointName: String): JointAngleStats? {
        return when (jointName) {
            "Knee" -> {
                val angle = calculateAngle(pose.hip, pose.knee, pose.ankle)
                JointAngleStats(angle, angle, angle)
            }
            "Hip" -> {
                // Hip uses Shoulder->Hip and Hip->Knee segments (Torso-Thigh approximation)
                val angle = calculateAngle(pose.shoulder, pose.hip, pose.knee)
                JointAngleStats(angle, angle, angle)
            }
            "Elbow" -> {
                // Elbow uses Shoulder->Elbow and Elbow->Wrist segments (UpperArm-Forearm approximation)
                val angle = calculateAngle(pose.shoulder, pose.elbow, pose.wrist)
                JointAngleStats(angle, angle, angle)
            }
            "Shoulder" -> {
                 // Shoulder uses Hip->Shoulder and Shoulder->Elbow segments (Pelvis-Arm approximation)
                val angle = calculateAngle(pose.hip, pose.shoulder, pose.elbow)
                JointAngleStats(angle, angle, angle)
            }
            else -> null
        }
    }

    /** Calculates LiveAngleStats by aggregating the current pose data. */
    fun calculateLiveAngleStats(pose: FramePose): LiveAngleStats? {
        // Since this is a single snapshot (no history), all stats are 'current'.
        // In a real system, this would query the CycleDetector's rolling average/min/max.
        return LiveAngleStats(
            knee = calculateJointStats(pose, "Knee") ?: JointAngleStats(),
            hip = calculateJointStats(pose, "Hip") ?: JointAngleStats(),
            elbow = calculateJointStats(pose, "Elbow") ?: JointAngleStats(),
            shoulder = calculateJointStats(pose, "Shoulder") ?: JointAngleStats()
        )
    }
}

/** Checks if any of the primary joints were successfully measured. */
fun LiveAngleStats.isAnyJointMeasured(): Boolean {
    return knee.currentDeg > 0f || hip.currentDeg > 0f || elbow.currentDeg > 0f || shoulder.currentDeg > 0f
}