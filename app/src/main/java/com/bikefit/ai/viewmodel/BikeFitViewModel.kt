package com.bikefit.ai.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bikefit.ai.camera.VideoPoseProcessor
import com.bikefit.ai.data.db.RiderProfileDao
import com.bikefit.ai.data.db.toEntity
import com.bikefit.ai.data.db.toProfile
import com.bikefit.ai.domain.advisor.BikeFitAdvisor
import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.FitRecommendation
import com.bikefit.ai.domain.advisor.FlexibilityLevel
import com.bikefit.ai.domain.advisor.MultiAngleSession
import com.bikefit.ai.domain.advisor.RiderBikeProfile
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.CycleDetector
import com.bikefit.ai.domain.analysis.FramePose
import com.bikefit.ai.domain.analysis.FrontRearPose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

data class BikeFitUiState(
    val isLoading: Boolean = false,
    val isRecording: Boolean = false,
    val currentTiltDegrees: Float = 0f,
    val secondsLeft: Int = 10,
    val selectedAngle: CameraAngle = CameraAngle.RIGHT_SIDE,
    val capturedAngles: Set<CameraAngle> = emptySet(),
    val importProgress: Float? = null, // null — импорт не идёт
    val lastPose: FramePose? = null,
    val lastFrontRearPose: FrontRearPose? = null,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    val recommendations: List<FitRecommendation> = emptyList(),
    val errorMessage: String? = null
)

class BikeFitViewModel(
    private val videoProcessor: VideoPoseProcessor? = null,
    private val profileDao: RiderProfileDao? = null
) : ViewModel() {

    init {
        viewModelScope.launch {
            val loaded = profileDao?.getLatest()
            if (loaded != null && !userProfileSet) currentProfile = loaded.toProfile()
        }
    }

    var currentProfile: RiderBikeProfile = buildDefaultProfile()
        private set

    var session: MultiAngleSession = MultiAngleSession()
        private set

    private var userProfileSet = false
    private var analysisCancelled = false
    private var lastTiltUpdateMs = 0L
    private var lastTiltValue = Float.NaN

    private val _uiState = MutableStateFlow(BikeFitUiState())
    val uiState: StateFlow<BikeFitUiState> = _uiState

    private val cycleDetector = CycleDetector()
    private var lastAnglePose: AnglePose? = null

    fun onPoseDetected(pose: AnglePose?, width: Int, height: Int) {
        lastAnglePose = pose
        val side = (pose as? AnglePose.Side)?.frame
        val frontRear = (pose as? AnglePose.FrontRear)?.frame
        _uiState.value = _uiState.value.copy(
            lastPose = side,
            lastFrontRearPose = frontRear,
            imageWidth = width,
            imageHeight = height
        )
    }

    /** Угол наклона телефона из сенсора (второй входной поток). */
    fun calculateTiltFromSensor(tiltDegrees: Float) {
        val now = System.currentTimeMillis()
        if (abs(tiltDegrees - lastTiltValue) < 0.5f && now - lastTiltUpdateMs < 100) return
        lastTiltUpdateMs = now
        lastTiltValue = tiltDegrees
        _uiState.value = _uiState.value.copy(currentTiltDegrees = tiltDegrees)
    }

    fun setErrorMessage(message: String) {
        _uiState.value = _uiState.value.copy(
            errorMessage = message,
            isLoading = false,
            isRecording = false,
            importProgress = null
        )
    }

    fun stopAnalysis() {
        analysisCancelled = true
        cycleDetector.clear()
        _uiState.value = _uiState.value.copy(isRecording = false, isLoading = false)
    }

    fun resetAnalysis() {
        analysisCancelled = false
        cycleDetector.clear()
        lastAnglePose = null
        session = MultiAngleSession()
        _uiState.value = BikeFitUiState()
    }

    fun selectAngle(angle: CameraAngle) {
        if (_uiState.value.isRecording || _uiState.value.importProgress != null) return
        cycleDetector.clear()
        lastAnglePose = null
        _uiState.value = _uiState.value.copy(
            selectedAngle = angle,
            lastPose = null,
            lastFrontRearPose = null,
            recommendations = emptyList(),
            errorMessage = null
        )
    }

    fun isLevelOk(): Boolean = abs(_uiState.value.currentTiltDegrees) <= 2.0f

    fun startAnalysis(): Boolean {
        if (_uiState.value.isRecording || _uiState.value.importProgress != null || !isLevelOk()) return false

        analysisCancelled = false
        cycleDetector.clear()
        lastAnglePose = null

        _uiState.value = _uiState.value.copy(
            isLoading = true,
            isRecording = true,
            secondsLeft = 10,
            recommendations = emptyList(),
            errorMessage = null
        )

        viewModelScope.launch {
            var count = 10
            while (count > 0 && _uiState.value.isRecording && !analysisCancelled) {
                delay(1000)
                if (analysisCancelled) return@launch
                _uiState.value = _uiState.value.copy(secondsLeft = count - 1)
                count--
            }
            if (analysisCancelled) return@launch

            if (count == 0 && _uiState.value.isRecording) {
                val angle = _uiState.value.selectedAngle
                if (finalizeMetrics(angle)) {
                    captureAngle(angle)
                } else {
                    _uiState.value = _uiState.value.copy(isLoading = false, isRecording = false)
                }
            }
        }
        return true
    }

    /** Анализ видео из галереи: нет контроля уровня, прогресс приходит в UI. */
    fun importVideo(uri: Uri) {
        val processor = videoProcessor ?: run {
            setErrorMessage("Обработка видео недоступна")
            return
        }
        if (_uiState.value.isRecording || _uiState.value.importProgress != null) return

        val angle = _uiState.value.selectedAngle
        _uiState.value = _uiState.value.copy(
            isLoading = true,
            importProgress = 0f,
            recommendations = emptyList(),
            errorMessage = null
        )

        viewModelScope.launch {
            try {
                val result = processor.process(uri, angle) { progress ->
                    _uiState.value = _uiState.value.copy(importProgress = progress)
                }
                cycleDetector.clear()
                result.frames.forEach(::feedFrame)

                if (result.frames.isNotEmpty() && finalizeMetrics(angle)) {
                    session = session.copy(hasImportedVideo = true)
                    captureAngle(angle)
                } else {
                    setErrorMessage("Не удалось извлечь позы из видео")
                }
            } catch (e: Exception) {
                setErrorMessage("Ошибка обработки видео: ${e.message}")
            }
        }
    }

    fun generateFinalReport() {
        if (_uiState.value.capturedAngles.isEmpty()) {
            setErrorMessage("Снимите хотя бы один ракурс перед расчётом")
            return
        }
        val recommendations = BikeFitAdvisor.evaluate(session, currentProfile)
        _uiState.value = _uiState.value.copy(
            recommendations = recommendations,
            errorMessage = null,
            isLoading = false,
            isRecording = false
        )
    }

    fun processPoseForCycleDetection(pose: AnglePose?) {
        if (!_uiState.value.isRecording || pose == null) return
        feedFrame(pose)
    }

    private fun feedFrame(pose: AnglePose) {
        when (pose) {
            is AnglePose.Side -> cycleDetector.addFrame(pose.frame)
            is AnglePose.FrontRear -> cycleDetector.addFrontRearFrame(pose.frame)
        }
    }

    /** Сохраняет метрики текущего ракурса в сессию. */
    private fun finalizeMetrics(angle: CameraAngle): Boolean {
        when (angle) {
            CameraAngle.RIGHT_SIDE, CameraAngle.LEFT_SIDE -> {
                val metrics = cycleDetector.analyze() ?: run {
                    _uiState.value = _uiState.value.copy(
                        errorMessage = "Недостаточно данных для бокового ракурса"
                    )
                    return false
                }
                session = if (angle == CameraAngle.RIGHT_SIDE) {
                    session.copy(right = metrics)
                } else {
                    session.copy(left = metrics)
                }
            }
            CameraAngle.FRONT, CameraAngle.REAR -> {
                val metrics = cycleDetector.analyzeFrontRear() ?: run {
                    _uiState.value = _uiState.value.copy(
                        errorMessage = "Недостаточно данных для фронтального ракурса"
                    )
                    return false
                }
                session = if (angle == CameraAngle.FRONT) {
                    session.copy(front = metrics)
                } else {
                    session.copy(rear = metrics)
                }
            }
        }
        return true
    }

    private fun captureAngle(angle: CameraAngle) {
        val captured = _uiState.value.capturedAngles + angle
        val next = CameraAngle.values().firstOrNull { it !in captured } ?: angle
        _uiState.value = _uiState.value.copy(
            capturedAngles = captured,
            selectedAngle = next,
            lastPose = null,
            lastFrontRearPose = null,
            isRecording = false,
            isLoading = false,
            importProgress = null
        )
    }

    fun saveProfile(profile: RiderBikeProfile) {
        userProfileSet = true
        currentProfile = profile
        viewModelScope.launch {
            profileDao?.insert(profile.toEntity())
        }
    }

    private fun buildDefaultProfile(): RiderBikeProfile = RiderBikeProfile(
        heightMm = 1750,
        inseamMm = 820,
        flexibility = FlexibilityLevel.MEDIUM,
        bikeType = BikeType.ROAD,
        crankLengthMm = 172.5,
        frameStackMm = null,
        frameReachMm = null,
        stemLengthMm = 100,
        spacersHeightMm = 20
    )
}
