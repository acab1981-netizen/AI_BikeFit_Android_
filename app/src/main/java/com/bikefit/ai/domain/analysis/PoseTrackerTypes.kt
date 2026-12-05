package com.bikefit.ai.domain.analysis

import android.graphics.PointF
import com.bikefit.ai.domain.analysis.CameraAngle

enum class TrackerState {
    ACQUISITION,
    LOCKED,
    LOST
}

data class PoseConfidence(
    val shoulder: Float,
    val elbow: Float,
    val wrist: Float,
    val hip: Float,
    val knee: Float,
    val ankle: Float,
    val head: Float = 0f
)

const val ACQUISITION_CONFIDENCE = 0.65f
const val LOCKED_CONFIDENCE = 0.45f


data class TrackedSidePose(
    val frame: FramePose,
    val state: TrackerState,
    val isLocked: Boolean = state == TrackerState.LOCKED,
    val isGraceFrame: Boolean = false,
    val timestampMs: Long = frame.timestampMs,
    val cameraAngle: CameraAngle = CameraAngle.RIGHT_SIDE,
    val frontRearFrame: FrontRearPose? = null
) {
    // Delegated getters for UI/drawing convenience
    val shoulder: PointF? get() = frame.shoulder
    val elbow: PointF? get() = frame.elbow
    val wrist: PointF? get() = frame.wrist
    val hip: PointF? get() = frame.hip
    val knee: PointF? get() = frame.knee
    val ankle: PointF? get() = frame.ankle

    fun getCurrentState(): TrackerState = state
}
