package com.bikefit.ai.viewmodel

import android.graphics.PointF
import android.util.Log
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bikefit.ai.camera.VideoPoseProcessor
import com.bikefit.ai.data.db.FitSessionDao
import com.bikefit.ai.data.db.FitSessionEntity
import com.bikefit.ai.data.db.RiderProfileDao
import com.bikefit.ai.data.db.profileToJson
import com.bikefit.ai.data.db.recommendationsToJson
import com.bikefit.ai.data.db.toFitRecommendations
import com.bikefit.ai.data.db.toRiderBikeProfile
import com.bikefit.ai.data.db.toEntity
import com.bikefit.ai.data.db.toProfile
import com.bikefit.ai.domain.advisor.BikeFitAdvisor
import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.FitRecommendation
import com.bikefit.ai.domain.advisor.FlexibilityLevel
import com.bikefit.ai.domain.advisor.MultiAngleSession
import com.bikefit.ai.domain.advisor.RideGoal
import com.bikefit.ai.domain.advisor.RiderBikeProfile
import com.bikefit.ai.domain.analysis.AnglePose
import com.bikefit.ai.domain.analysis.CameraAngle
import com.bikefit.ai.domain.analysis.CycleDetector
import com.bikefit.ai.domain.analysis.FramePose
import com.bikefit.ai.domain.analysis.FrontRearPose
import com.bikefit.ai.domain.analysis.LiveAngleStats
import com.bikefit.ai.domain.analysis.TrackedSidePose
import com.bikefit.ai.domain.analysis.TrackerState
import com.bikefit.ai.voice.VoiceAssistant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Порог смещения плеча/бедра между кадрами, выше которого сглаживание не применяется. */
private const val MAX_SKELETON_SHIFT_PX = 40.0

data class BikeFitUiState(
    val isLoading: Boolean = false,
    /** Подготовка перед стартом: кадры ещё не идут в детектор. */
    val isCountingDown: Boolean = false,
    val prepSecondsLeft: Int = 10,
    val prepSeconds: Int = 10,
    val rideGoal: RideGoal = RideGoal.BALANCED,
    val isRecording: Boolean = false,
    val currentTiltDegrees: Float = 0f,
    val secondsLeft: Int = 10,
    val selectedAngle: CameraAngle = CameraAngle.RIGHT_SIDE,
    val capturedAngles: Set<CameraAngle> = emptySet(),
    val importProgress: Float? = null, // null — импорт не идёт
    val lastPose: FramePose? = null,
    val lastFrontRearPose: FrontRearPose? = null,
    val lastTrackedPose: TrackedSidePose? = null,
    val liveAngleStats: LiveAngleStats? = null,
    /** Каденс замера, зафиксированный в отчёте (актуально и для PDF). */
    val cadenceRpm: Int? = null,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    val recommendations: List<FitRecommendation> = emptyList(),
    /** Время сохранённого замера (для корректной даты в повторном PDF). */
    val reportTimestampMs: Long = 0L,
    val errorMessage: String? = null,
    /** Подсказка: в кадре виден другой бок, нужно переключить чип Право/Лево. */
    val wrongSideHint: String? = null
)

class BikeFitViewModel(
    private val videoProcessor: VideoPoseProcessor? = null,
    private val profileDao: RiderProfileDao? = null,
    private val fitSessionDao: FitSessionDao? = null,
    /** Офлайн голосовой помощник; null в тестах. */
    private val voice: VoiceAssistant? = null
) : ViewModel() {
    private var importVideoJob: Job? = null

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
    private var totalFramesInMeasurement = 0
    private var validFramesInMeasurement = 0
    private var lastTiltUpdateMs = 0L
    private var lastTiltValue = Float.NaN

    private val _uiState = MutableStateFlow(BikeFitUiState())
    val uiState: StateFlow<BikeFitUiState> = _uiState

    /** История замеров для экрана HistoryScreen. */
    val history: Flow<List<FitSessionEntity>> = fitSessionDao?.getAllFlow() ?: flowOf(emptyList())

    private val cycleDetector = CycleDetector()
    private var lastAnglePose: AnglePose? = null

    fun onPoseDetected(
        pose: AnglePose?,
        width: Int,
        height: Int,
        wrongSideHint: String? = null,
        trackedSidePose: TrackedSidePose? = null
    ) {
        lastAnglePose = pose
        if (_uiState.value.isRecording) {
            totalFramesInMeasurement++
            if (pose != null) validFramesInMeasurement++
        }
        val side = (pose as? AnglePose.Side)?.frame
        val frontRear = (pose as? AnglePose.FrontRear)?.frame
        _uiState.value = _uiState.value.copy(
            lastPose = side,
            lastFrontRearPose = frontRear,
            lastTrackedPose = trackedSidePose,
            imageWidth = width,
            imageHeight = height,
            wrongSideHint = wrongSideHint
        )
    }

    /** Tilt from sensor. */
    fun calculateTiltFromSensor(tiltDegrees: Float) {
        val now = System.currentTimeMillis()
        if (abs(tiltDegrees - lastTiltValue) < 0.5f && now - lastTiltUpdateMs < 100) return
        lastTiltUpdateMs = now
        lastTiltValue = tiltDegrees
        _uiState.value = _uiState.value.copy(currentTiltDegrees = tiltDegrees)
    }

    fun setErrorMessage(message: String) {
        analysisCancelled = true
        _uiState.value = _uiState.value.copy(
            errorMessage = message,
            isLoading = false,
            isCountingDown = false,
            isRecording = false,
            importProgress = null
        )
    }

    /** Закрывает диалог ошибки, не сбрасывая остальное состояние. */
    fun clearErrorMessage() {
        _uiState.value = _uiState.value.copy(errorMessage = null)
    }

    fun stopAnalysis() {
        cancelVideoImport()
        analysisCancelled = true
        totalFramesInMeasurement = 0
        validFramesInMeasurement = 0
        cycleDetector.clear()
        _uiState.value = _uiState.value.copy(
            isCountingDown = false,
            isRecording = false,
            isLoading = false
        )
    }

    fun resetAnalysis() {
        analysisCancelled = false
        totalFramesInMeasurement = 0
        validFramesInMeasurement = 0
        cycleDetector.clear()
        lastAnglePose = null
        session = MultiAngleSession()
        _uiState.value = BikeFitUiState()
    }

    fun resetLiveStats() {
        cycleDetector.resetLiveStats()
        _uiState.value = _uiState.value.copy(liveAngleStats = null)
    }

    fun selectAngle(angle: CameraAngle) {
        if (_uiState.value.isRecording || _uiState.value.isCountingDown ||
            _uiState.value.importProgress != null
        ) return
        cycleDetector.clear()
        lastAnglePose = null
        _uiState.value = _uiState.value.copy(
            selectedAngle = angle,
            lastPose = null,
            lastFrontRearPose = null,
            recommendations = emptyList(),
            errorMessage = null,
            wrongSideHint = null
        )
    }

    /** AR/экспресс: обновить сторону без сброса текущего измерения. */
    fun updateAutoAngle(angle: CameraAngle) {
        if (_uiState.value.selectedAngle == angle) return
        _uiState.value = _uiState.value.copy(selectedAngle = angle, wrongSideHint = null)
    }

    fun setPrepSeconds(seconds: Int) {
        if (_uiState.value.isRecording || _uiState.value.isCountingDown) return
        _uiState.value = _uiState.value.copy(
            prepSeconds = seconds.coerceIn(0, 15),
            prepSecondsLeft = seconds.coerceIn(0, 15)
        )
    }

    fun setRideGoal(goal: RideGoal) {
        if (_uiState.value.isRecording || _uiState.value.isCountingDown) return
        _uiState.value = _uiState.value.copy(rideGoal = goal)
    }

    fun isLevelOk(): Boolean = com.bikefit.ai.sensor.TiltSensor.isLevel(_uiState.value.currentTiltDegrees)

    fun startAnalysis(): Boolean {
        val current = _uiState.value
        if (current.isRecording || current.isCountingDown ||
            current.importProgress != null || !isLevelOk()
        ) return false

        analysisCancelled = false
        cycleDetector.clear()
        lastAnglePose = null
        totalFramesInMeasurement = 0
        validFramesInMeasurement = 0
        _uiState.value = _uiState.value.copy(liveAngleStats = null)
        // Не записываем старые кадры предыдущего замера в новый ролик.
        val prep = current.prepSeconds
        _uiState.value = current.copy(
            isLoading = true,
            isCountingDown = prep > 0,
            prepSecondsLeft = prep,
            isRecording = false,
            secondsLeft = 10,
            recommendations = emptyList(),
            errorMessage = null,
            wrongSideHint = null,
            lastPose = null,
            lastFrontRearPose = null
        )

        viewModelScope.launch {
            // Фаза подготовки: пользователь садится на велосипед, кадры в детектор не идут.
            if (prep > 0) voice?.speakPreparation() // «Приготовьтесь, займите посадку»
            var left = prep
            while (left > 0 && !analysisCancelled) {
                delay(1000)
                if (analysisCancelled) return@launch
                left--
                _uiState.value = _uiState.value.copy(prepSecondsLeft = left)
                // За 3 секунды до старта — «Три, два, один, запись пошла».
                if (prep > 3 && left == 3) voice?.speakCountdown()
            }
            if (analysisCancelled) return@launch
            if (prep <= 3) voice?.speakCountdown() // короткая подготовка — сказать перед стартом

            _uiState.value = _uiState.value.copy(
                isCountingDown = false,
                isRecording = true,
                secondsLeft = 10
            )

            // Чистый 10-секундный замер.
            var count = 10
            while (count > 0 && _uiState.value.isRecording && !analysisCancelled) {
                delay(1000)
                if (analysisCancelled) return@launch
                count--
                _uiState.value = _uiState.value.copy(secondsLeft = count)
            }
            if (analysisCancelled) return@launch

            _uiState.value = _uiState.value.copy(isRecording = false)

            // В конце чистого замера — «Готово, замер завершён».
            voice?.speakFinished()

            // Менее половины валидных кадров — человек не был в кадре всё время замера.
            if (totalFramesInMeasurement == 0 ||
                validFramesInMeasurement.toFloat() / totalFramesInMeasurement < 0.5f
            ) {
                setErrorMessage("Человек потерян из кадра. Встаньте в полный рост на расстоянии 2–2.5 м")
                return@launch
            }

            if (count == 0) {
                val angle = _uiState.value.selectedAngle
                if (finalizeMetrics(angle)) {
                    captureAngle(angle)
                } else {
                    _uiState.value = _uiState.value.copy(isLoading = false)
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

        importVideoJob?.cancel()
        val angle = _uiState.value.selectedAngle
        analysisCancelled = false
        totalFramesInMeasurement = 0
        validFramesInMeasurement = 0
        cycleDetector.clear()
        _uiState.value = _uiState.value.copy(
            isLoading = true,
            importProgress = 0f,
            recommendations = emptyList(),
            errorMessage = null
        )

        importVideoJob = viewModelScope.launch {
            try {
                val result = processor.process(uri, angle) { progress ->
                    _uiState.value = _uiState.value.copy(importProgress = progress)
                }
                cycleDetector.clear()
                // Локальный анализ уже завершён; один повреждённый кадр не должен ломать список.
                result.frames.forEach { frame ->
                    try {
                        feedFrame(frame)
                    } catch (e: Exception) {
                        Log.w("BikeFitViewModel", "Пропущен повреждённый кадр видео", e)
                    }
                }

                if (result.frames.isNotEmpty() && finalizeMetrics(angle)) {
                    session = session.copy(hasImportedVideo = true)
                    captureAngle(angle)
                } else {
                    setErrorMessage(
                        result.failureReason ?: "Не удалось извлечь позы из видео"
                    )
                }
            } catch (e: CancellationException) {
                // Отмена при выходе/повороте/новом импорте не является ошибкой приложения.
                throw e
            } catch (e: Exception) {
                Log.e("BikeFitViewModel", "Ошибка обработки видео", e)
                setErrorMessage("Ошибка обработки видео: ${e.message}")
            } finally {
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    importProgress = null
                )
                importVideoJob = null
            }
        }
    }

    fun cancelVideoImport() {
        importVideoJob?.cancel()
        importVideoJob = null
        _uiState.value = _uiState.value.copy(isLoading = false, importProgress = null)
    }

    override fun onCleared() {
        cancelVideoImport()
        videoProcessor?.close()
        super.onCleared()
    }

    fun generateFinalReport() {
        if (_uiState.value.capturedAngles.isEmpty()) {
            setErrorMessage("Снимите хотя бы один ракурс перед расчётом")
            return
        }
        val recommendations = BikeFitAdvisor.evaluate(
            session,
            currentProfile,
            _uiState.value.rideGoal
        )
        val timestampMs = System.currentTimeMillis()
        _uiState.value = _uiState.value.copy(
            recommendations = recommendations,
            cadenceRpm = session.right?.cadenceRpm ?: session.left?.cadenceRpm,
            reportTimestampMs = timestampMs,
            errorMessage = null,
            isLoading = false,
            isRecording = false
        )

        // Автоматически сохраняем успешный замер в историю и не теряем ошибку записи.
        viewModelScope.launch(Dispatchers.IO) {
            val dao = fitSessionDao
            if (dao == null) {
                Log.e("BikeFitViewModel", "FitSessionDao is null; history session was not saved")
                return@launch
            }
            try {
                val insertedId = dao.insert(
                    FitSessionEntity(
                        timestampMs = timestampMs,
                        bikeType = currentProfile.bikeType.name,
                        kneeDeg = recommendations.angleOf("Высота седла"),
                        hipDeg = recommendations.angleOf("Угол бедра"),
                        shoulderDeg = recommendations.angleOf("Длина посадки"),
                        torsoDeg = recommendations.angleOf("Наклон корпуса"),
                        recommendationsJson = recommendations.recommendationsToJson(),
                        profileJson = currentProfile.profileToJson()
                    )
                )
                Log.i("BikeFitViewModel", "History session saved, id=$insertedId")
            } catch (e: Exception) {
                Log.e("BikeFitViewModel", "Failed to save history session", e)
                setErrorMessage("Отчёт готов, но не удалось сохранить его в историю: ${e.message}")
            }
        }
    }

    fun deleteSession(id: Long) {
        viewModelScope.launch { fitSessionDao?.deleteById(id) }
    }

    fun deleteAllSessions() {
        viewModelScope.launch { fitSessionDao?.deleteAll() }
    }

    /** Восстанавливает сохранённый замер и открывает экран отчёта (AppScreen.REPORT). */
    fun openSession(saved: FitSessionEntity) {
        currentProfile = runCatching { saved.profileJson.toRiderBikeProfile() }
            .getOrElse { buildDefaultProfile() }
        userProfileSet = true
        val recommendations = runCatching { saved.recommendationsJson.toFitRecommendations() }
            .getOrDefault(emptyList())
        _uiState.value = BikeFitUiState(
            recommendations = recommendations,
            reportTimestampMs = saved.timestampMs
        )
    }

    /** EMA-сглаживание скелета: prev * 0.5 + curr * 0.5 при небольшом смещении кадра. */
    private fun smoothFramePose(prev: FramePose?, current: FramePose): FramePose {
        if (prev == null) return current
        val shift = kotlin.math.hypot(
            (current.hip.x - prev.hip.x).toDouble(),
            (current.hip.y - prev.hip.y).toDouble()
        )
        if (shift > MAX_SKELETON_SHIFT_PX) return current
        return FramePose(
            timestampMs = current.timestampMs,
            shoulder = smoothPoint(prev.shoulder, current.shoulder),
            elbow = smoothPoint(prev.elbow, current.elbow),
            wrist = smoothPoint(prev.wrist, current.wrist),
            hip = smoothPoint(prev.hip, current.hip),
            knee = smoothPoint(prev.knee, current.knee),
            ankle = smoothPoint(prev.ankle, current.ankle)
        )
    }

    private fun smoothPoint(prev: PointF, current: PointF): PointF =
        PointF(prev.x * 0.5f + current.x * 0.5f, prev.y * 0.5f + current.y * 0.5f)

    private fun List<FitRecommendation>.angleOf(prefix: String): Int =
        firstOrNull { it.title.startsWith(prefix) }?.measuredDeg ?: 0

    fun processPoseForCycleDetection(pose: AnglePose?, trackedSidePose: TrackedSidePose? = null) {
        if (pose == null) return
        try {
            val isLockedSide = trackedSidePose?.state == TrackerState.LOCKED &&
                !trackedSidePose.isGraceFrame &&
                trackedSidePose.frame != null

            // Живые ▲/▼: обновляем максимумы/минимумы сразу при LOCKED, включая предпросмотр до старта 10-секундного таймера.
            if (!_uiState.value.isRecording) {
                if (isLockedSide) {
                    cycleDetector.addFrame(trackedSidePose!!.frame!!)
                }
                _uiState.value = _uiState.value.copy(liveAngleStats = cycleDetector.getLiveAngleStats())
                return
            }

            when (pose) {
                is AnglePose.Side -> {
                    val tracked = trackedSidePose ?: return
                    if (tracked.state == TrackerState.LOCKED && !tracked.isGraceFrame && tracked.frame != null) {
                        cycleDetector.addFrame(tracked.frame)
                    }
                }
                is AnglePose.FrontRear -> {
                    val tracked = trackedSidePose
                    val isLockedFrontRear = tracked?.state == TrackerState.LOCKED && !tracked.isGraceFrame
                    if (isLockedFrontRear) {
                        cycleDetector.addFrontRearFrame(tracked.frontRearFrame ?: pose.frame)
                    }
                }
            }
            _uiState.value = _uiState.value.copy(liveAngleStats = cycleDetector.getLiveAngleStats())
        } catch (e: Exception) {
            Log.w("BikeFitViewModel", "Pose frame skipped", e)
        }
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
                    val reason = cycleDetector.failureReason
                        ?: "Недостаточно данных для бокового ракурса"
                    _uiState.value = _uiState.value.copy(errorMessage = reason)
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
        // Полный замер состоит ровно из 3 шагов: бок (любая сторона), спереди, сзади.
        val next = CameraAngle.FULL_FIT.firstOrNull { step ->
            if (step == CameraAngle.RIGHT_SIDE) {
                CameraAngle.RIGHT_SIDE !in captured && CameraAngle.LEFT_SIDE !in captured
            } else {
                step !in captured
            }
        } ?: angle
        cycleDetector.clear()
        lastAnglePose = null
        _uiState.value = _uiState.value.copy(
            capturedAngles = captured,
            selectedAngle = next,
            lastPose = null,
            lastFrontRearPose = null,
            lastTrackedPose = null,
            liveAngleStats = null,
            isRecording = false,
            isLoading = false,
            importProgress = null,
            wrongSideHint = null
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



