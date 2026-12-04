package com.bikefit.ai.domain.analysis

import android.graphics.PointF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class PoseTrackerEngine {
    companion object {
        const val ACQUISITION_CONFIDENCE = 0.65f
        const val LOCKED_CONFIDENCE = 0.45f
        private const val GRACE_PERIOD_MS = 400L
        private const val MAX_CYCLE_SHIFT_FOR_INIT = 4.0f
    }

    private var state: TrackerState = TrackerState.ACQUISITION
    private var lastValidFrame: FramePose? = null
    private var lastValidTimeMs: Long = 0L
    private var isGraceFrame: Boolean = false
    private val history = mutableListOf<FramePose>()

    fun reset() {
        state = TrackerState.ACQUISITION
        lastValidFrame = null
        lastValidTimeMs = 0L
        isGraceFrame = false
        history.clear()
    }

    fun process(
        frame: FramePose,
        confidence: PoseConfidence,
        timestampMs: Long,
        imageHeight: Int
    ): TrackedSidePose {
        val currentTime = if (timestampMs > 0) timestampMs else frame.timestampMs
        // Grace period check
        if (state == TrackerState.LOCKED && lastValidTimeMs > 0 && currentTime - lastValidTimeMs > GRACE_PERIOD_MS) {
            state = TrackerState.LOST
            isGraceFrame = true
            return TrackedSidePose(frame, TrackerState.LOST, false, true, currentTime)
        }

        val valid = when (state) {
            TrackerState.ACQUISITION -> isValidForAcquisition(frame, confidence, imageHeight)
            TrackerState.LOCKED -> isValidForLocked(frame, confidence, imageHeight)
            TrackerState.LOST -> isValidForAcquisition(frame, confidence, imageHeight)
        }

        history.add(frame)
        if (history.size > 3) history.removeAt(0)

        if (!valid) {
            return when (state) {
                TrackerState.ACQUISITION -> TrackedSidePose(frame, TrackerState.ACQUISITION, false, false, currentTime)
                TrackerState.LOCKED -> {
                    // Grace period: keep last valid frame briefly
                    isGraceFrame = true
                    TrackedSidePose(lastValidFrame ?: frame, TrackerState.LOCKED, true, true, currentTime)
                }
                TrackerState.LOST -> TrackedSidePose(frame, TrackerState.LOST, false, false, currentTime)
            }
        }

        // Valid frame
        lastValidFrame = frame
        lastValidTimeMs = currentTime
        isGraceFrame = false

        if (state == TrackerState.ACQUISITION) {
            // Require 3 valid frames + movement to lock
            val shift = calculateMaxShift()
            if (history.size >= 3 && shift >= MAX_CYCLE_SHIFT_FOR_INIT) {
                state = TrackerState.LOCKED
            }
        } else if (state == TrackerState.LOST) {
            state = TrackerState.ACQUISITION
        }

        return TrackedSidePose(frame, state, state == TrackerState.LOCKED, isGraceFrame, currentTime)
    }

    fun onFrameLost(timestampMs: Long = System.currentTimeMillis()): TrackedSidePose {
        val frame = lastValidFrame ?: FramePose(timestampMs, PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f))
        isGraceFrame = true
        // Grace period doesn't immediately drop to LOST if within window
        val newState = if (state == TrackerState.LOCKED && timestampMs - lastValidTimeMs <= GRACE_PERIOD_MS) {
            TrackerState.LOCKED
        } else {
            state = TrackerState.LOST
            TrackerState.LOST
        }
        return TrackedSidePose(frame, newState, newState == TrackerState.LOCKED, true, timestampMs)
    }

    private fun isValidForAcquisition(frame: FramePose, confidence: PoseConfidence, imageHeight: Int): Boolean {
        val shoulder = frame.shoulder ?: return false
        val hip = frame.hip ?: return false
        val knee = frame.knee ?: return false
        val ankle = frame.ankle ?: return false

        // Confidence thresholds: all six required joints must be reliable for ACQUISITION.
        if (confidence.shoulder < ACQUISITION_CONFIDENCE ||
            confidence.elbow < ACQUISITION_CONFIDENCE ||
            confidence.wrist < ACQUISITION_CONFIDENCE ||
            confidence.hip < ACQUISITION_CONFIDENCE ||
            confidence.knee < ACQUISITION_CONFIDENCE ||
            confidence.ankle < ACQUISITION_CONFIDENCE) return false

        // Anatomical Y order: shoulder < hip < knee < ankle (allow small tolerance)
        if (!(shoulder.y < hip.y && hip.y < knee.y && knee.y < ankle.y)) return false

        // Silhouette scale [0.35, 0.95]
        val height = if (imageHeight > 0) imageHeight.toFloat() else 1000f
        val silhouetteHeight = abs(ankle.y - shoulder.y)
        val ratio = silhouetteHeight / height
        if (ratio !in 0.35f..0.95f) return false

        return true
    }

    private fun isValidForLocked(frame: FramePose, confidence: PoseConfidence, imageHeight: Int): Boolean {
        val shoulder = frame.shoulder ?: return false
        val hip = frame.hip ?: return false
        val knee = frame.knee ?: return false
        val ankle = frame.ankle ?: return false

        // Relaxed confidence in LOCKED
        if (confidence.knee < LOCKED_CONFIDENCE || confidence.ankle < LOCKED_CONFIDENCE) return false
        if (confidence.shoulder < LOCKED_CONFIDENCE || confidence.hip < LOCKED_CONFIDENCE) return false

        // Anatomical Y order mandatory
        if (!(shoulder.y < hip.y && hip.y < knee.y && knee.y < ankle.y)) return false

        // Bone rigidity +/-30% vs previous
        lastValidFrame?.let { prev ->
            if (!checkBoneRigidity(prev, frame, 0.3f)) return false
        }

        return true
    }

    private fun checkBoneRigidity(prev: FramePose, curr: FramePose, tolerance: Float): Boolean {
        val prevThigh = dist(prev.hip, prev.knee)
        val currThigh = dist(curr.hip, curr.knee)
        if (prevThigh > 0.001f && abs(currThigh - prevThigh) / prevThigh > tolerance) return false

        val prevShin = dist(prev.knee, prev.ankle)
        val currShin = dist(curr.knee, curr.ankle)
        if (prevShin > 0.001f && abs(currShin - prevShin) / prevShin > tolerance) return false

        val prevTorso = dist(prev.shoulder, prev.hip)
        val currTorso = dist(curr.shoulder, curr.hip)
        if (prevTorso > 0.001f && abs(currTorso - prevTorso) / prevTorso > tolerance) return false

        return true
    }

    private fun dist(a: PointF?, b: PointF?): Float {
        if (a == null || b == null) return 0f
        val dx = a.x - b.x
        val dy = a.y - b.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private fun calculateMaxShift(): Float {
        if (history.size < 2) return 0f
        val first = history.first()
        val last = history.last()
        val kneeShift = dist(first.knee, last.knee)
        val ankleShift = dist(first.ankle, last.ankle)
        return max(kneeShift, ankleShift)
    }
}
