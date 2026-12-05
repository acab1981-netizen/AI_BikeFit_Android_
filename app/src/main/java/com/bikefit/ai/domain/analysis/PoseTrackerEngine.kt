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
        const val ACQUISITION_CONFIDENCE = 0.55f
        const val LOCKED_CONFIDENCE = 0.50f
        const val CORE_TORSO_CONFIDENCE = 0.55f
        private const val GRACE_PERIOD_MS = 900L
        private const val MIN_ACQUISITION_FRAMES = 5
        private const val MIN_ACQUISITION_MOTION_TORSO_RATIO = 0.08f
        private const val MIN_SIDE_ANKLE_RANGE_TORSO_RATIO = 0.06f
        private const val MIN_SIDE_KNEE_RANGE_TORSO_RATIO = 0.05f
        private const val MIN_FRONT_REAR_ANKLE_RANGE_TORSO_RATIO = 0.03f
        private const val SIDE_DEPTH_MARGIN = 0.05f
        private const val SIDE_MIN_SILHOUETTE = 0.28f
        private const val SIDE_MAX_SILHOUETTE = 0.96f
        private const val FRONT_REAR_MIN_SILHOUETTE = 0.28f
        private const val FRONT_REAR_MAX_SILHOUETTE = 0.96f
    }

    var lockedSide: Side? = null
        private set

    private var state: TrackerState = TrackerState.ACQUISITION
    private var lastValidFrame: FramePose? = null
    private var lastValidFrontRearFrame: FrontRearPose? = null
    private var lastValidTimeMs: Long = 0L
    private var isGraceFrame: Boolean = false
    private val history = mutableListOf<FramePose>()
    private val frontRearHistory = mutableListOf<FrontRearPose>()
    private var activeAngle: CameraAngle = CameraAngle.RIGHT_SIDE

    fun reset() {
        state = TrackerState.ACQUISITION
        lastValidFrame = null
        lastValidFrontRearFrame = null
        lastValidTimeMs = 0L
        isGraceFrame = false
        history.clear()
        frontRearHistory.clear()
        lockedSide = null
    }

    data class SideCandidate(
        val side: Side,
        val frame: FramePose,
        val confidence: PoseConfidence,
        val avgLikelihood: Float,
        val depthZ: Float,
        val headFacesCamera: Boolean,
        val coreTorsoCount: Int = 4
    )

    data class FrontRearConfidence(
        val leftShoulder: Float,
        val rightShoulder: Float,
        val leftHip: Float,
        val rightHip: Float,
        val leftKnee: Float,
        val rightKnee: Float,
        val leftAnkle: Float,
        val rightAnkle: Float,
        val nose: Float = 0f,
        val ear: Float = 0f,
        val headY: Float? = null
    )

    fun processAuto(
        left: SideCandidate?,
        right: SideCandidate?,
        timestampMs: Long,
        imageHeight: Int,
        cameraAngle: CameraAngle = CameraAngle.RIGHT_SIDE
    ): TrackedSidePose {
        activeAngle = cameraAngle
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
            val dummy = FramePose(timestampMs, PointF(), PointF(), PointF(), PointF(), PointF(), PointF())
            onFrameLost(timestampMs, cameraAngle)
        } else {
            val r = process(
                frame = chosen.frame,
                confidence = chosen.confidence,
                timestampMs = timestampMs,
                imageHeight = imageHeight,
                cameraAngle = cameraAngle,
                coreTorsoCount = chosen.coreTorsoCount
            )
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
        val lOk = left != null && left.avgLikelihood >= ACQUISITION_CONFIDENCE && left.coreTorsoCount >= 3
        val rOk = right != null && right.avgLikelihood >= ACQUISITION_CONFIDENCE && right.coreTorsoCount >= 3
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
        if (!lz.isNaN() && !rz.isNaN() && abs(lz - rz) > SIDE_DEPTH_MARGIN) {
            return if (lz < rz) Side.LEFT else Side.RIGHT
        }
        return if (l.avgLikelihood >= r.avgLikelihood) Side.LEFT else Side.RIGHT
    }

    fun process(
        frame: FramePose,
        confidence: PoseConfidence,
        timestampMs: Long,
        imageHeight: Int,
        cameraAngle: CameraAngle = CameraAngle.RIGHT_SIDE,
        coreTorsoCount: Int = 4,
        hasBothShoulders: Boolean = true,
        shoulderYDiffRatio: Float = 0f
    ): TrackedSidePose {
        activeAngle = cameraAngle
        val currentTime = if (timestampMs > 0) timestampMs else frame.timestampMs
        // Grace period check
        if (state == TrackerState.LOCKED && lastValidTimeMs > 0 && currentTime - lastValidTimeMs > GRACE_PERIOD_MS) {
            state = TrackerState.LOST
            lockedSide = null
            isGraceFrame = true
            return TrackedSidePose(frame, TrackerState.LOST, false, true, currentTime, cameraAngle, lastValidFrontRearFrame)
        }

        val valid = when (state) {
            TrackerState.ACQUISITION -> isValidForAcquisition(frame, confidence, imageHeight, cameraAngle, coreTorsoCount, hasBothShoulders, shoulderYDiffRatio)
            TrackerState.LOCKED -> isValidForLocked(frame, confidence, imageHeight, cameraAngle, coreTorsoCount, hasBothShoulders, shoulderYDiffRatio)
            TrackerState.LOST -> isValidForAcquisition(frame, confidence, imageHeight, cameraAngle, coreTorsoCount, hasBothShoulders, shoulderYDiffRatio)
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
                TrackerState.ACQUISITION -> TrackedSidePose(frame, TrackerState.ACQUISITION, false, false, currentTime, cameraAngle, lastValidFrontRearFrame)
                TrackerState.LOCKED -> {
                    // Grace period: keep last valid frame briefly
                    isGraceFrame = true
                    TrackedSidePose(lastValidFrame ?: frame, TrackerState.LOCKED, true, true, currentTime, cameraAngle, lastValidFrontRearFrame)
                }
                TrackerState.LOST -> TrackedSidePose(frame, TrackerState.LOST, false, false, currentTime, cameraAngle, lastValidFrontRearFrame)
            }
        }

        // Valid frame
        lastValidFrame = frame
        lastValidTimeMs = currentTime
        isGraceFrame = false

        if (state == TrackerState.ACQUISITION) {
            val motionOk = hasEnoughAcquisitionMotion(cameraAngle)
            if (history.size >= MIN_ACQUISITION_FRAMES && motionOk) {
                state = TrackerState.LOCKED
            }
        } else if (state == TrackerState.LOST) {
            state = TrackerState.ACQUISITION
            lockedSide = null
        }
        if (state != TrackerState.LOCKED) {
            // side may be re-selected during acquisition
            if (state == TrackerState.ACQUISITION && CameraAngle.isSide(cameraAngle)) lockedSide = null
        }

        return TrackedSidePose(frame, state, state == TrackerState.LOCKED, isGraceFrame, currentTime, cameraAngle, lastValidFrontRearFrame)
    }

    fun processFrontRear(
        frame: FrontRearPose,
        confidence: FrontRearConfidence,
        timestampMs: Long,
        imageHeight: Int,
        cameraAngle: CameraAngle
    ): TrackedSidePose {
        activeAngle = cameraAngle
        val currentTime = if (timestampMs > 0) timestampMs else frame.timestampMs
        if (state == TrackerState.LOCKED && lastValidTimeMs > 0 && currentTime - lastValidTimeMs > GRACE_PERIOD_MS) {
            state = TrackerState.LOST
            isGraceFrame = true
            val fallback = lastValidFrame ?: frontRearToFrame(frame)
            return TrackedSidePose(fallback, TrackerState.LOST, false, true, currentTime, cameraAngle, lastValidFrontRearFrame)
        }

        val valid = when (state) {
            TrackerState.ACQUISITION -> isValidFrontRearForAcquisition(frame, confidence, imageHeight, cameraAngle)
            TrackerState.LOCKED -> isValidFrontRearForLocked(frame, confidence, imageHeight, cameraAngle)
            TrackerState.LOST -> isValidFrontRearForAcquisition(frame, confidence, imageHeight, cameraAngle)
        }

        if (valid) {
            frontRearHistory.add(frame)
            if (frontRearHistory.size > MIN_ACQUISITION_FRAMES) frontRearHistory.removeAt(0)
        } else if (state != TrackerState.LOCKED) {
            if (frontRearHistory.size > MIN_ACQUISITION_FRAMES) frontRearHistory.removeAt(0)
        }

        if (!valid) {
            val fallback = lastValidFrame ?: frontRearToFrame(frame)
            return when (state) {
                TrackerState.ACQUISITION -> TrackedSidePose(fallback, TrackerState.ACQUISITION, false, false, currentTime, cameraAngle, lastValidFrontRearFrame)
                TrackerState.LOCKED -> {
                    isGraceFrame = true
                    TrackedSidePose(lastValidFrame ?: fallback, TrackerState.LOCKED, true, true, currentTime, cameraAngle, lastValidFrontRearFrame)
                }
                TrackerState.LOST -> TrackedSidePose(fallback, TrackerState.LOST, false, false, currentTime, cameraAngle, lastValidFrontRearFrame)
            }
        }

        val framePose = frontRearToFrame(frame)
        lastValidFrame = framePose
        lastValidFrontRearFrame = frame
        lastValidTimeMs = currentTime
        isGraceFrame = false

        if (state == TrackerState.ACQUISITION) {
            val motionOk = hasEnoughFrontRearMotion(cameraAngle)
            if (frontRearHistory.size >= MIN_ACQUISITION_FRAMES && motionOk) {
                state = TrackerState.LOCKED
            }
        } else if (state == TrackerState.LOST) {
            state = TrackerState.ACQUISITION
        }

        return TrackedSidePose(framePose, state, state == TrackerState.LOCKED, isGraceFrame, currentTime, cameraAngle, frame)
    }

    fun onFrameLost(timestampMs: Long = System.currentTimeMillis(), cameraAngle: CameraAngle = activeAngle): TrackedSidePose {
        val frame = lastValidFrame ?: FramePose(timestampMs, PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f))
        isGraceFrame = true
        // Grace period doesn't immediately drop to LOST if within window
        val newState = if (state == TrackerState.LOCKED && timestampMs - lastValidTimeMs <= GRACE_PERIOD_MS) {
            TrackerState.LOCKED
        } else {
            state = TrackerState.LOST
            TrackerState.LOST
        }
        return TrackedSidePose(frame, newState, newState == TrackerState.LOCKED, true, timestampMs, cameraAngle, lastValidFrontRearFrame)
    }

    private fun isValidForAcquisition(
        frame: FramePose,
        confidence: PoseConfidence,
        imageHeight: Int,
        cameraAngle: CameraAngle,
        coreTorsoCount: Int,
        hasBothShoulders: Boolean,
        shoulderYDiffRatio: Float
    ): Boolean {
        if (confidence.shoulder < ACQUISITION_CONFIDENCE ||
            confidence.elbow < ACQUISITION_CONFIDENCE ||
            confidence.wrist < ACQUISITION_CONFIDENCE ||
            confidence.hip < ACQUISITION_CONFIDENCE ||
            confidence.knee < ACQUISITION_CONFIDENCE ||
            confidence.ankle < ACQUISITION_CONFIDENCE
        ) return false

        if (coreTorsoCount < 2) return false
        if (!passesHeadOrRearShoulderCheck(frame, confidence, cameraAngle, hasBothShoulders, shoulderYDiffRatio, ACQUISITION_CONFIDENCE)) return false

        return passesAnatomyAndSilhouette(frame, confidence, imageHeight, ACQUISITION_CONFIDENCE, cameraAngle)
    }

    private fun isValidForLocked(
        frame: FramePose,
        confidence: PoseConfidence,
        imageHeight: Int,
        cameraAngle: CameraAngle,
        coreTorsoCount: Int,
        hasBothShoulders: Boolean,
        shoulderYDiffRatio: Float
    ): Boolean {
        if (confidence.knee < LOCKED_CONFIDENCE || confidence.ankle < LOCKED_CONFIDENCE) return false
        if (confidence.shoulder < LOCKED_CONFIDENCE || confidence.hip < LOCKED_CONFIDENCE) return false
        if (coreTorsoCount < 2) return false
        if (!passesHeadOrRearShoulderCheck(frame, confidence, cameraAngle, hasBothShoulders, shoulderYDiffRatio, LOCKED_CONFIDENCE)) return false

        if (!passesAnatomyAndSilhouette(frame, confidence, imageHeight, LOCKED_CONFIDENCE, cameraAngle)) return false

        // Bone rigidity vs previous (shin tighter to prevent front-wheel jumps)
        lastValidFrame?.let { prev ->
            val tolerance = if (CameraAngle.isSide(cameraAngle)) 0.30f else 0.45f
            val shinTolerance = if (CameraAngle.isSide(cameraAngle)) 0.22f else 0.45f
            if (!checkBoneRigidity(prev, frame, tolerance, shinTolerance)) return false
        }

        return true
    }

    private fun passesHeadOrRearShoulderCheck(
        frame: FramePose,
        confidence: PoseConfidence,
        cameraAngle: CameraAngle,
        hasBothShoulders: Boolean,
        shoulderYDiffRatio: Float,
        headThreshold: Float
    ): Boolean {
        val torso = dist(frame.shoulder, frame.hip).coerceAtLeast(1f)
        return if (cameraAngle == CameraAngle.REAR) {
            hasBothShoulders && shoulderYDiffRatio <= 0.30f && confidence.shoulder >= CORE_TORSO_CONFIDENCE
        } else {
            val head = frame.head ?: return false
            confidence.head >= headThreshold && head.y < frame.shoulder.y - torso * 0.12f
        }
    }

    private fun passesAnatomyAndSilhouette(
        frame: FramePose,
        confidence: PoseConfidence,
        imageHeight: Int,
        headThreshold: Float,
        cameraAngle: CameraAngle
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
        val propMin = if (CameraAngle.isSide(cameraAngle)) 0.55f else 0.45f
        val propMax = if (CameraAngle.isSide(cameraAngle)) 1.45f else 1.65f
        val shinPropMin = if (CameraAngle.isSide(cameraAngle)) 0.65f else 0.55f
        val shinPropMax = if (CameraAngle.isSide(cameraAngle)) 1.35f else 1.55f
        if (thighToTorso !in propMin..propMax) return false
        if (shinToTorso !in propMin..propMax) return false
        if (shinToThigh !in shinPropMin..shinPropMax) return false

        // Cyclist joint angles.
        val hipAngle = AngleCalculator.calculateAngle(shoulder, hip, knee)
        val kneeAngle = AngleCalculator.calculateAngle(hip, knee, ankle)
        val hipRange = if (CameraAngle.isSide(cameraAngle)) 40f..140f else 110f..180f
        val kneeRange = if (CameraAngle.isSide(cameraAngle)) 55f..168f else 125f..180f
        if (hipAngle !in hipRange) return false
        if (kneeAngle !in kneeRange) return false

        // Silhouette scale
        val height = if (imageHeight > 0) imageHeight.toFloat() else 1000f
        val silhouetteHeight = abs(ankle.y - shoulder.y)
        val ratio = silhouetteHeight / height
        val minScale = if (CameraAngle.isSide(cameraAngle)) SIDE_MIN_SILHOUETTE else FRONT_REAR_MIN_SILHOUETTE
        val maxScale = if (CameraAngle.isSide(cameraAngle)) SIDE_MAX_SILHOUETTE else FRONT_REAR_MAX_SILHOUETTE
        if (ratio !in minScale..maxScale) return false

        // Anti-front-wheel / handlebar clamp (SIDE): reject impossible forward jumps.
        if (CameraAngle.isSide(cameraAngle)) {
            val headX = frame.head?.x
            val dir = when {
                headX != null && headX >= hip.x -> 1f
                headX != null -> -1f
                shoulder.x >= hip.x -> 1f
                else -> -1f
            }
            val ankleAheadOfKnee = (ankle.x - knee.x) * dir
            if (ankleAheadOfKnee > 0.45f * shin) return false
            val shoulderForward = (shoulder.x - hip.x) * dir
            if (shoulderForward > torso * 0.95f && shoulder.y > hip.y - torso * 0.35f) return false
        }

        return true
    }

    private fun hasEnoughAcquisitionMotion(cameraAngle: CameraAngle): Boolean {
        if (history.size < 2) return false
        val first = history.first()
        val last = history.last()
        val kneeShift = dist(first.knee, last.knee)
        val ankleShift = dist(first.ankle, last.ankle)
        val maxShift = max(kneeShift, ankleShift)
        val torso = dist(last.shoulder, last.hip).coerceAtLeast(1f)
        val minShift = torso * MIN_ACQUISITION_MOTION_TORSO_RATIO

        val ankleRange = (history.maxOf { it.ankle.y } - history.minOf { it.ankle.y })
        val kneeRange = (history.maxOf { it.knee.y } - history.minOf { it.knee.y })
        val ankleRangeX = (history.maxOf { it.ankle.x } - history.minOf { it.ankle.x })
        val ankleRangeYOk = ankleRange >= torso * if (CameraAngle.isSide(cameraAngle)) MIN_SIDE_ANKLE_RANGE_TORSO_RATIO else MIN_FRONT_REAR_ANKLE_RANGE_TORSO_RATIO
        val ankleRangeXOk = ankleRangeX >= torso * 0.05f
        val kneeRangeOk = kneeRange >= torso * if (CameraAngle.isSide(cameraAngle)) MIN_SIDE_KNEE_RANGE_TORSO_RATIO else (MIN_SIDE_KNEE_RANGE_TORSO_RATIO * 0.6f)
        val rangeOk = if (CameraAngle.isSide(cameraAngle)) (ankleRangeYOk || ankleRangeXOk) else (ankleRangeYOk || ankleRangeXOk || kneeRangeOk)
        return maxShift >= minShift && rangeOk
    }


    private fun isValidFrontRearForAcquisition(
        frame: FrontRearPose,
        confidence: FrontRearConfidence,
        imageHeight: Int,
        cameraAngle: CameraAngle
    ): Boolean {
        val coreCount = listOf(confidence.leftShoulder, confidence.rightShoulder, confidence.leftHip, confidence.rightHip)
            .count { it >= CORE_TORSO_CONFIDENCE }
        if (coreCount < 3) return false
        if (!passesFrontRearHeadOrRearShoulder(frame, confidence, cameraAngle, ACQUISITION_CONFIDENCE)) return false
        if (!passesFrontRearGeometry(frame, confidence, imageHeight, cameraAngle)) return false
        return true
    }

    private fun isValidFrontRearForLocked(
        frame: FrontRearPose,
        confidence: FrontRearConfidence,
        imageHeight: Int,
        cameraAngle: CameraAngle
    ): Boolean {
        val coreCount = listOf(confidence.leftShoulder, confidence.rightShoulder, confidence.leftHip, confidence.rightHip)
            .count { it >= CORE_TORSO_CONFIDENCE }
        if (coreCount < 3) return false
        if (confidence.leftKnee < LOCKED_CONFIDENCE || confidence.rightKnee < LOCKED_CONFIDENCE) return false
        if (confidence.leftAnkle < LOCKED_CONFIDENCE || confidence.rightAnkle < LOCKED_CONFIDENCE) return false
        if (!passesFrontRearHeadOrRearShoulder(frame, confidence, cameraAngle, LOCKED_CONFIDENCE)) return false
        if (!passesFrontRearGeometry(frame, confidence, imageHeight, cameraAngle)) return false

        lastValidFrontRearFrame?.let { prev ->
            if (!checkFrontRearBoneRigidity(prev, frame, 0.45f)) return false
        }
        return true
    }

    private fun passesFrontRearHeadOrRearShoulder(
        frame: FrontRearPose,
        confidence: FrontRearConfidence,
        cameraAngle: CameraAngle,
        headThreshold: Float
    ): Boolean {
        val shoulderY = avgY(frame.leftShoulder, frame.rightShoulder) ?: return false
        val hipY = avgY(frame.leftHip, frame.rightHip) ?: return false
        val torso = abs(hipY - shoulderY).coerceAtLeast(1f)
        if (cameraAngle == CameraAngle.REAR) {
            val ls = frame.leftShoulder
            val rs = frame.rightShoulder
            if (ls == null || rs == null) return false
            if (confidence.leftShoulder < CORE_TORSO_CONFIDENCE || confidence.rightShoulder < CORE_TORSO_CONFIDENCE) return false
            val shoulderWidth = abs(rs.x - ls.x).coerceAtLeast(1f)
            return abs(ls.y - rs.y) <= shoulderWidth * 0.30f
        }
        val headConfidence = max(confidence.nose, confidence.ear)
        val headY = confidence.headY
        return headConfidence >= headThreshold && headY != null && headY < shoulderY - torso * 0.12f
    }

    private fun passesFrontRearGeometry(
        frame: FrontRearPose,
        confidence: FrontRearConfidence,
        imageHeight: Int,
        cameraAngle: CameraAngle
    ): Boolean {
        val leftHip = frame.leftHip
        val rightHip = frame.rightHip
        val leftKnee = frame.leftKnee
        val rightKnee = frame.rightKnee
        val leftAnkle = frame.leftAnkle
        val rightAnkle = frame.rightAnkle
        val leftShoulder = frame.leftShoulder
        val rightShoulder = frame.rightShoulder

        if (leftKnee == null || rightKnee == null) return false
        if (leftShoulder == null || rightShoulder == null) return false

        // Y order per side
        if (!(leftShoulder.y < leftHip.y && leftHip.y < leftKnee.y && leftKnee.y < leftAnkle.y)) return false
        if (!(rightShoulder.y < rightHip.y && rightHip.y < rightKnee.y && rightKnee.y < rightAnkle.y)) return false

        val leftTorso = dist(leftShoulder, leftHip)
        val rightTorso = dist(rightShoulder, rightHip)
        val leftThigh = dist(leftHip, leftKnee)
        val rightThigh = dist(rightHip, rightKnee)
        val leftShin = dist(leftKnee, leftAnkle)
        val rightShin = dist(rightKnee, rightAnkle)
        if (minOf(leftTorso, rightTorso, leftThigh, rightThigh, leftShin, rightShin) <= 20f) return false

        // Angles for both legs (front/rear ranges)
        val leftKneeAngle = AngleCalculator.calculateAngle(leftHip, leftKnee, leftAnkle)
        val rightKneeAngle = AngleCalculator.calculateAngle(rightHip, rightKnee, rightAnkle)
        val leftHipAngle = AngleCalculator.calculateAngle(leftShoulder, leftHip, leftKnee)
        val rightHipAngle = AngleCalculator.calculateAngle(rightShoulder, rightHip, rightKnee)
        val kneeRange = 125f..180f
        val hipRange = 110f..180f
        if (leftKneeAngle !in kneeRange || rightKneeAngle !in kneeRange) return false
        if (leftHipAngle !in hipRange || rightHipAngle !in hipRange) return false

        val height = if (imageHeight > 0) imageHeight.toFloat() else 1000f
        val silhouette = (abs(avgY(leftAnkle, rightAnkle)!! - avgY(leftShoulder, rightShoulder)!!)) / height
        if (silhouette !in FRONT_REAR_MIN_SILHOUETTE..FRONT_REAR_MAX_SILHOUETTE) return false

        // Ensure pelvis width is reasonable (protects from bogus single-column points)
        val pelvisWidth = abs(rightHip.x - leftHip.x)
        if (pelvisWidth < height * 0.03f) return false

        // Proportions relaxed for front/rear perspective
        fun propOk(torso: Float, thigh: Float, shin: Float): Boolean {
            val thighToTorso = thigh / torso
            val shinToTorso = shin / torso
            val shinToThigh = shin / thigh
            return thighToTorso in 0.45f..1.65f && shinToTorso in 0.45f..1.65f && shinToThigh in 0.55f..1.55f
        }
        if (!propOk(leftTorso, leftThigh, leftShin) || !propOk(rightTorso, rightThigh, rightShin)) return false

        return true
    }

    private fun hasEnoughFrontRearMotion(cameraAngle: CameraAngle): Boolean {
        if (frontRearHistory.size < 2) return false
        val first = frontRearHistory.first()
        val last = frontRearHistory.last()
        val leftAnkleShift = dist(first.leftAnkle, last.leftAnkle)
        val rightAnkleShift = dist(first.rightAnkle, last.rightAnkle)
        val leftKneeShift = dist(first.leftKnee, last.leftKnee)
        val rightKneeShift = dist(first.rightKnee, last.rightKnee)
        val maxShift = max(max(leftAnkleShift, rightAnkleShift), max(leftKneeShift ?: 0f, rightKneeShift ?: 0f))

        val torso = dist(avgPoint(last.leftShoulder, last.rightShoulder), avgPoint(last.leftHip, last.rightHip)).coerceAtLeast(1f)
        val minShift = torso * MIN_ACQUISITION_MOTION_TORSO_RATIO
        val ankleRangeY = max(
            (frontRearHistory.maxOf { it.leftAnkle.y } - frontRearHistory.minOf { it.leftAnkle.y }),
            (frontRearHistory.maxOf { it.rightAnkle.y } - frontRearHistory.minOf { it.rightAnkle.y })
        )
        val ankleRangeX = max(
            (frontRearHistory.maxOf { it.leftAnkle.x } - frontRearHistory.minOf { it.leftAnkle.x }),
            (frontRearHistory.maxOf { it.rightAnkle.x } - frontRearHistory.minOf { it.rightAnkle.x })
        )
        val kneeRange = max(
            ((frontRearHistory.mapNotNull { it.leftKnee?.y }.maxOrNull() ?: 0f) - (frontRearHistory.mapNotNull { it.leftKnee?.y }.minOrNull() ?: 0f)),
            ((frontRearHistory.mapNotNull { it.rightKnee?.y }.maxOrNull() ?: 0f) - (frontRearHistory.mapNotNull { it.rightKnee?.y }.minOrNull() ?: 0f))
        )
        val ankleRangeOk = ankleRangeY >= torso * MIN_FRONT_REAR_ANKLE_RANGE_TORSO_RATIO || ankleRangeX >= torso * 0.05f
        val kneeRangeOk = kneeRange >= torso * (MIN_FRONT_REAR_ANKLE_RANGE_TORSO_RATIO * 0.8f)
        return maxShift >= minShift && (ankleRangeOk || kneeRangeOk)
    }

    private fun checkBoneRigidity(prev: FramePose, curr: FramePose, tolerance: Float, shinTolerance: Float = tolerance): Boolean {
        val prevThigh = dist(prev.hip, prev.knee)
        val currThigh = dist(curr.hip, curr.knee)
        if (prevThigh > 0.001f && abs(currThigh - prevThigh) / prevThigh > tolerance) return false

        val prevShin = dist(prev.knee, prev.ankle)
        val currShin = dist(curr.knee, curr.ankle)
        if (prevShin > 0.001f && abs(currShin - prevShin) / prevShin > shinTolerance) return false

        val prevTorso = dist(prev.shoulder, prev.hip)
        val currTorso = dist(curr.shoulder, curr.hip)
        if (prevTorso > 0.001f && abs(currTorso - prevTorso) / prevTorso > tolerance) return false

        return true
    }

    private fun checkFrontRearBoneRigidity(prev: FrontRearPose, curr: FrontRearPose, tolerance: Float): Boolean {
        fun check(a1: PointF?, a2: PointF?, b1: PointF?, b2: PointF?): Boolean {
            if (a1 == null || a2 == null || b1 == null || b2 == null) return true
            val d1 = dist(a1, a2)
            val d2 = dist(b1, b2)
            if (d1 <= 0.001f) return true
            return abs(d2 - d1) / d1 <= tolerance
        }
        return check(prev.leftHip, prev.leftKnee, curr.leftHip, curr.leftKnee) &&
            check(prev.rightHip, prev.rightKnee, curr.rightHip, curr.rightKnee) &&
            check(prev.leftKnee, prev.leftAnkle, curr.leftKnee, curr.leftAnkle) &&
            check(prev.rightKnee, prev.rightAnkle, curr.rightKnee, curr.rightAnkle) &&
            check(prev.leftShoulder, prev.leftHip, curr.leftShoulder, curr.leftHip) &&
            check(prev.rightShoulder, prev.rightHip, curr.rightShoulder, curr.rightHip)
    }

    private fun frontRearToFrame(frame: FrontRearPose): FramePose {
        val shoulder = avgPoint(frame.leftShoulder, frame.rightShoulder) ?: frame.leftShoulder ?: frame.rightShoulder ?: PointF()
        val hip = avgPoint(frame.leftHip, frame.rightHip) ?: PointF()
        val knee = avgPoint(frame.leftKnee, frame.rightKnee) ?: frame.leftKnee ?: frame.rightKnee ?: PointF()
        val ankle = avgPoint(frame.leftAnkle, frame.rightAnkle) ?: PointF()
        return FramePose(
            timestampMs = frame.timestampMs,
            shoulder = shoulder,
            elbow = shoulder, // not used for front/rear overlay angles
            wrist = shoulder,
            hip = hip,
            knee = knee,
            ankle = ankle,
            head = null
        )
    }

    private fun avgPoint(a: PointF?, b: PointF?): PointF? {
        if (a == null && b == null) return null
        if (a == null) return b
        if (b == null) return a
        return PointF((a.x + b.x) / 2f, (a.y + b.y) / 2f)
    }

    private fun avgY(a: PointF?, b: PointF?): Float? = avgPoint(a, b)?.y

    private fun dist(a: PointF?, b: PointF?): Float {
        if (a == null || b == null) return 0f
        val dx = a.x - b.x
        val dy = a.y - b.y
        return sqrt(dx * dx + dy * dy)
    }
}







