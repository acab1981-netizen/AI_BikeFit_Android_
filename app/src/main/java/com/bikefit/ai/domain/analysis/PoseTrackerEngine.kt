package com.bikefit.ai.domain.analysis

import android.graphics.PointF
import com.bikefit.ai.domain.math.AngleCalculator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class PoseTrackerEngine {
    enum class Side { LEFT, RIGHT }

    companion object {
        const val ACQUISITION_CONFIDENCE = 0.78f
        const val LOCKED_CONFIDENCE = 0.45f
        private const val GRACE_PERIOD_MS = 400L
        private const val MIN_ACQUISITION_FRAMES = 5
        private const val MIN_ACQUISITION_MOTION_TORSO_RATIO = 0.08f
        private const val SIDE_DEPTH_MARGIN = 0.05f
    }

    var lockedSide: Side? = null
        private set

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
        lockedSide = null
    }

    data class SideCandidate(
        val side: Side,
        val frame: FramePose,
        val confidence: PoseConfidence,
        val avgLikelihood: Float,
        val depthZ: Float,
        val headFacesCamera: Boolean
    )

    fun processAuto(
        left: SideCandidate?,
        right: SideCandidate?,
        timestampMs: Long,
        imageHeight: Int
    ): TrackedSidePose {
        val chosenSide = when {
            lockedSide == Side.LEFT -> Side.LEFT
            lockedSide == Side.RIGHT -> Side.RIGHT
            else -> chooseAcquisitionSide(left, right)
        }
        val chosen = when (chosenSide) {
            Side.LEFT -> left
            Side.RIGHT -> right
            null -> null
        }
        val result = if (chosen == null) {
            val dummy = FramePose(timestampMs, android.graphics.PointF(), android.graphics.PointF(), android.graphics.PointF(), android.graphics.PointF(), android.graphics.PointF(), android.graphics.PointF())
            onFrameLost(timestampMs)
        } else {
            val r = process(chosen.frame, chosen.confidence, timestampMs, imageHeight)
            if (r.isLocked && lockedSide == null) {
                lockedSide = chosenSide
            }
            if (!r.isLocked && r.state == TrackerState.ACQUISITION) {
                // keep searching side until lock
                lockedSide = null
            }
            r
        }
        return result
    }

    private fun chooseAcquisitionSide(left: SideCandidate?, right: SideCandidate?): Side? {
        val lOk = left != null && left.avgLikelihood >= ACQUISITION_CONFIDENCE
        val rOk = right != null && right.avgLikelihood >= ACQUISITION_CONFIDENCE
        if (!lOk && !rOk) return if ((left?.avgLikelihood ?: -1f) >= (right?.avgLikelihood ?: -1f)) left?.side else right?.side
        if (lOk && !rOk) return Side.LEFT
        if (!lOk && rOk) return Side.RIGHT
        val l = left!!
        val r = right!!
        // Prefer head direction cue when available
        if (l.headFacesCamera != r.headFacesCamera) return if (l.headFacesCamera) Side.LEFT else Side.RIGHT
        // Prefer closer depth (smaller z is closer in ML Kit); if NaN, ignore
        val lz = l.depthZ
        val rz = r.depthZ
        if (!lz.isNaN() && !rz.isNaN() && kotlin.math.abs(lz - rz) > SIDE_DEPTH_MARGIN) {
            return if (lz < rz) Side.LEFT else Side.RIGHT
        }
        return if (l.avgLikelihood >= r.avgLikelihood) Side.LEFT else Side.RIGHT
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
            lockedSide = null
            isGraceFrame = true
            return TrackedSidePose(frame, TrackerState.LOST, false, true, currentTime)
        }

        val valid = when (state) {
            TrackerState.ACQUISITION -> isValidForAcquisition(frame, confidence, imageHeight)
            TrackerState.LOCKED -> isValidForLocked(frame, confidence, imageHeight)
            TrackerState.LOST -> isValidForAcquisition(frame, confidence, imageHeight)
        }

        if (valid) {
            history.add(frame)
            if (history.size > MIN_ACQUISITION_FRAMES) history.removeAt(0)
        } else if (state != TrackerState.LOCKED) {
            // Keep history small but don't accumulate invalid frames.
            if (history.size > MIN_ACQUISITION_FRAMES) history.removeAt(0)
        }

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
            // Require N valid frames + movement relative to torso length.
            val shift = calculateMaxShift()
            val torso = dist(frame.shoulder, frame.hip)
            val minShift = torso * MIN_ACQUISITION_MOTION_TORSO_RATIO
            if (history.size >= MIN_ACQUISITION_FRAMES && shift >= minShift) {
                state = TrackerState.LOCKED
            }
        } else if (state == TrackerState.LOST) {
            state = TrackerState.ACQUISITION
            lockedSide = null
        }
        if (state != TrackerState.LOCKED) {
            // side may be re-selected during acquisition
            if (state == TrackerState.ACQUISITION) lockedSide = null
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
        if (confidence.shoulder < ACQUISITION_CONFIDENCE ||
            confidence.elbow < ACQUISITION_CONFIDENCE ||
            confidence.wrist < ACQUISITION_CONFIDENCE ||
            confidence.hip < ACQUISITION_CONFIDENCE ||
            confidence.knee < ACQUISITION_CONFIDENCE ||
            confidence.ankle < ACQUISITION_CONFIDENCE
        ) return false

        return passesAnatomyAndSilhouette(frame, confidence, imageHeight, ACQUISITION_CONFIDENCE)
    }

    private fun isValidForLocked(frame: FramePose, confidence: PoseConfidence, imageHeight: Int): Boolean {
        if (confidence.knee < LOCKED_CONFIDENCE || confidence.ankle < LOCKED_CONFIDENCE) return false
        if (confidence.shoulder < LOCKED_CONFIDENCE || confidence.hip < LOCKED_CONFIDENCE) return false

        if (!passesAnatomyAndSilhouette(frame, confidence, imageHeight, LOCKED_CONFIDENCE)) return false

        // Bone rigidity +/-30% vs previous
        lastValidFrame?.let { prev ->
            if (!checkBoneRigidity(prev, frame, 0.3f)) return false
        }

        return true
    }

    private fun passesAnatomyAndSilhouette(
        frame: FramePose,
        confidence: PoseConfidence,
        imageHeight: Int,
        headThreshold: Float
    ): Boolean {
        val shoulder = frame.shoulder
        val hip = frame.hip
        val knee = frame.knee
        val ankle = frame.ankle

        // Anatomical Y order: shoulder < hip < knee < ankle
        if (!(shoulder.y < hip.y && hip.y < knee.y && knee.y < ankle.y)) return false

        val torso = dist(shoulder, hip)
        val thigh = dist(hip, knee)
        val shin = dist(knee, ankle)
        if (torso <= 20f || thigh <= 20f || shin <= 20f) return false

        // Segment proportions (reject hand/arm-like false skeletons).
        val thighToTorso = thigh / torso
        val shinToTorso = shin / torso
        val shinToThigh = shin / thigh
        if (thighToTorso !in 0.55f..1.45f) return false
        if (shinToTorso !in 0.55f..1.45f) return false
        if (shinToThigh !in 0.65f..1.35f) return false

        // Cyclist joint angles.
        val hipAngle = AngleCalculator.calculateAngle(shoulder, hip, knee)
        val kneeAngle = AngleCalculator.calculateAngle(hip, knee, ankle)
        if (hipAngle !in 40f..140f) return false
        if (kneeAngle !in 55f..168f) return false

        // Head check: when head is provided, require it above shoulder.
        // (Legacy callers that don't provide head still pass proportion/angle gates above.)
        val head = frame.head
        if (head != null) {
            val headOk = confidence.head >= headThreshold && head.y < shoulder.y - torso * 0.12f
            if (!headOk) return false
        }

        // Silhouette scale [0.35, 0.95]
        val height = if (imageHeight > 0) imageHeight.toFloat() else 1000f
        val silhouetteHeight = abs(ankle.y - shoulder.y)
        val ratio = silhouetteHeight / height
        if (ratio !in 0.35f..0.95f) return false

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
        return sqrt(dx * dx + dy * dy)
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
