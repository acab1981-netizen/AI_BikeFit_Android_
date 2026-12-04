package com.bikefit.ai.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bikefit.ai.camera.PoseAnalyzer
import com.bikefit.ai.domain.advisor.BikeFitAdvisor
import com.bikefit.ai.domain.analysis.CycleDetector
import com.bikefit.ai.domain.advisor.BikeType
import com.bikefit.ai.domain.advisor.FlexibilityLevel
import com.bikefit.ai.domain.advisor.RiderBikeProfile
import com.bikefit.ai.domain.math.AngleCalculator
import com.google.mlkit.vision.pose.PoseLandmark
import com.bikefit.ai.data.db.RiderProfileDao
import com.bikefit.ai.data.db.toEntity
import com.bikefit.ai.data.db.toProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import android.graphics.PointF

data class BikeFitUiState(
    val isLoading: Boolean = false,
    val isRecording: Boolean = false,
    val currentTiltDegrees: Float = 0f, // Текущий угол наклона (из акселерометра/гироскопа)
    val secondsLeft: Int = 10,        // Таймер замера
    val lastPose: com.bikefit.ai.domain.analysis.FramePose? = null,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    val recommendations: List<com.bikefit.ai.domain.advisor.FitRecommendation> = emptyList(),
    val errorMessage: String? = null
)

class BikeFitViewModel(
    private val profileDao: RiderProfileDao? = null
) : ViewModel() {

    init {
        viewModelScope.launch {
            val loaded = profileDao?.getLatest()
            // Не перезаписываем профиль, который пользователь уже сохранил в этой сессии.
            if (loaded != null && !userProfileSet) currentProfile = loaded.toProfile()
        }
    }

    // Инициализация профиля пользователя и рамы из Room (или заглушка, если не настроен Room)
    // В продакшене сюда будет репозиторий данных.
    var currentProfile: RiderBikeProfile = buildDefaultProfile()

    private var userProfileSet = false
    private var analysisCancelled = false
    private var lastTiltUpdateMs = 0L
    private var lastTiltValue = Float.NaN

    private val _uiState = MutableStateFlow(BikeFitUiState())
    val uiState: StateFlow<BikeFitUiState> = _uiState

    // Состояние анализатора кадров
    private val cycleDetector = CycleDetector()
    
    // Поза, которую мы получаем от PoseAnalyzer в каждом цикле
    private var currentPose: com.bikefit.ai.domain.analysis.FramePose? = null

    fun onPoseDetected(pose: com.bikefit.ai.domain.analysis.FramePose?, width: Int, height: Int) {
        currentPose = pose
        // Обновляем UI состояние текущей позы для отрисовки скелета
        _uiState.value = _uiState.value.copy(lastPose = pose, imageWidth = width, imageHeight = height)
    }

    /**
     * Принимает угол наклона от физического сенсора (акселерометра).
     * Это второй входной поток (Physical) для объединения с данными камеры (Vision).
     */
    fun calculateTiltFromSensor(tiltDegrees: Float) {
        // Сенсор приходит ~50 раз/сек — не дёргаем рекомпозицию на каждое событие.
        val now = System.currentTimeMillis()
        val changedEnough = kotlin.math.abs(tiltDegrees - lastTiltValue) >= 0.5f
        if (!changedEnough && now - lastTiltUpdateMs < 100) return
        lastTiltUpdateMs = now
        lastTiltValue = tiltDegrees
        _uiState.value = _uiState.value.copy(currentTiltDegrees = tiltDegrees)
    }

    fun setErrorMessage(message: String) {
        _uiState.value = _uiState.value.copy(errorMessage = message, isLoading = false, isRecording = false)
    }

    fun stopAnalysis() {
        analysisCancelled = true
        _uiState.value = _uiState.value.copy(isRecording = false, isLoading = false)
    }

    fun resetAnalysis() {
        analysisCancelled = false
        cycleDetector.clear()
        currentPose = null
        _uiState.value = BikeFitUiState()
    }

    fun isLevelOk(): Boolean = abs(_uiState.value.currentTiltDegrees) <= 2.0f

    fun startAnalysis(): Boolean {
        if (_uiState.value.isRecording || !isLevelOk()) return false

        analysisCancelled = false
        cycleDetector.clear()
        currentPose = null

        // 1. Инициализация и установка таймера
        _uiState.value = _uiState.value.copy(
            isLoading = true, 
            isRecording = true, 
            secondsLeft = 10, 
            recommendations = emptyList(), // Сброс предыдущих результатов
            errorMessage = null
        )

        // Здесь должен быть запущен обратный отсчет (Таймер)
        viewModelScope.launch {
            var count = 10
            while (count > 0 && _uiState.value.isRecording && !analysisCancelled) {
                kotlinx.coroutines.delay(1000) // Имитация ожидания одного секунды для обновления таймера
                if (analysisCancelled) return@launch
                _uiState.value = _uiState.value.copy(secondsLeft = count - 1)
                count--
            }

            // Пользователь нажал «Завершить» — не считаем метрики по неполным данным.
            if (analysisCancelled) return@launch

            if (count == 0) {
                // 2. По окончании замера: Запускаем расчет биомеханики
                calculateMetricsAndRecommend()
                _uiState.value = _uiState.value.copy(isRecording = false, isLoading = false)
            } else if (currentPose == null) {
                 _uiState.value = _uiState.value.copy(errorMessage = "Ошибка захвата данных. Попробуйте снова.")
                 _uiState.value = _uiState.value.copy(isRecording = false, isLoading = false)
            } else {
                // Если по какой-то причине цикл прервался раньше 10 секунд
                 calculateMetricsAndRecommend()
            }
        }
        return true
    }

    private fun calculateMetricsAndRecommend() {
        val metrics = cycleDetector.analyze()
        if (metrics == null) {
             _uiState.value = _uiState.value.copy(errorMessage = "Не удалось вычислить метрики: недостаточно данных.")
             return
        }

        // 3. Получение рекомендаций от эксперта
        val recommendations = BikeFitAdvisor.evaluate(metrics, currentProfile)

        // Обновление UI с финальными результатами
        _uiState.value = _uiState.value.copy(
            isLoading = false,
            recommendations = recommendations,
            errorMessage = null
        )
    }

    /**
     * Эта функция должна вызываться в цикле кадра (ImageAnalysis.Analyzer), 
     * чтобы непрерывно подавать данные в CycleDetector.
     */
    fun processPoseForCycleDetection(pose: com.bikefit.ai.domain.analysis.FramePose?) {

        // Обновляем детектор кадра
        cycleDetector.addFrame(pose ?: return)
        
        // UI-состояние позы обновляет onPoseDetected — здесь только накапливаем кадры.

        // NOTE: Здесь может быть добавлена логика периодического обновления "прогресса"
        // или предварительная валидация данных, но пока оставим это на финальный этап.
    }

    /**
     * Метод для загрузки и сохранения профиля пользователя из Room (заглушка).
     */
    fun saveProfile(profile: RiderBikeProfile) {
        userProfileSet = true
        currentProfile = profile
        viewModelScope.launch {
            profileDao?.insert(profile.toEntity())
        }
    }

    private fun buildDefaultProfile(): RiderBikeProfile {
        return RiderBikeProfile(
            heightMm = 1750, // Заглушка
            inseamMm = 820, // Заглушка
            flexibility = FlexibilityLevel.MEDIUM, // Заглушка
            bikeType = BikeType.ROAD, // Заглушка
            crankLengthMm = 172.5, // Заглушка
            frameStackMm = null, // Заглушка
            frameReachMm = null, // Заглушка
            stemLengthMm = 100, // Заглушка
            spacersHeightMm = 20 // Заглушка
        )
    }
}