package com.bikefit.ai.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.atan2

/** Читает угол завала горизонта (roll), учитывая текущий поворот экрана. */
class TiltSensor(
    private val sensorManager: SensorManager,
    private val context: Context? = null,
    private val displayRotationProvider: (() -> Int)? = null,
    private val onTiltChanged: (Float) -> Unit
) : SensorEventListener {

    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gravitySensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)

    private val gravity = FloatArray(3)
    private var initialized = false
    private var smoothedTilt = 0f
    private var lastRotation = Int.MIN_VALUE

    fun start() {
        val sensor = gravitySensor ?: accelerometer ?: return
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop() {
        sensorManager.unregisterListener(this)
        initialized = false
        smoothedTilt = 0f
        lastRotation = Int.MIN_VALUE
    }

    override fun onSensorChanged(event: SensorEvent) {
        val rotation = currentRotation()
        if (rotation != lastRotation) {
            lastRotation = rotation
            initialized = false
            smoothedTilt = 0f
        }

        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                gravity[0] = event.values[0]
                gravity[1] = event.values[1]
                gravity[2] = event.values[2]
                initialized = true
                publish(rollFrom(gravity, rotation))
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (!initialized) {
                    gravity[0] = event.values[0]
                    gravity[1] = event.values[1]
                    gravity[2] = event.values[2]
                    initialized = true
                    smoothedTilt = rollFrom(gravity, rotation)
                } else {
                    // Отделяем гравитацию от вибраций и ускорений.
                    for (i in 0..2) {
                        gravity[i] = GRAVITY_ALPHA * gravity[i] + (1f - GRAVITY_ALPHA) * event.values[i]
                    }
                    smoothedTilt += ANGLE_ALPHA * (rollFrom(gravity, rotation) - smoothedTilt)
                }
                publish(smoothedTilt)
            }
            else -> Unit
        }
    }

    private fun currentRotation(): Int {
        displayRotationProvider?.let { return it() }
        val display: Display? = when {
            context == null -> null
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> context.display
            else -> @Suppress("DEPRECATION")
            (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay
        }
        return display?.rotation ?: Surface.ROTATION_0
    }

    /** Возвращает градусы roll; `90` означает ошибку уровня. */
    private fun rollFrom(values: FloatArray, displayRotation: Int): Float {
        val ax = values[0]
        val ay = values[1]
        val az = values[2]

        // Нет полезной проекции гравитации на плоскость экрана или телефон лежит плашмя.
        val horizontalGravity = kotlin.math.hypot(ax.toDouble(), ay.toDouble()).toFloat()
        if (horizontalGravity < FLAT_GRAVITY_THRESHOLD || abs(az) >= FLAT_GRAVITY_THRESHOLD) {
            return LEVEL_ERROR_DEGREES
        }

        val rollRad = when (displayRotation) {
            Surface.ROTATION_90 ->
                atan2(-ay.toDouble(), ax.toDouble())
            Surface.ROTATION_180 ->
                atan2(-ax.toDouble(), -ay.toDouble())
            Surface.ROTATION_270 ->
                atan2(ay.toDouble(), -ax.toDouble())
            else ->
                atan2(ax.toDouble(), ay.toDouble())
        }
        return Math.toDegrees(rollRad).toFloat()
    }

    private fun publish(angle: Float) = onTiltChanged(angle)

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        private const val GRAVITY_ALPHA = 0.08f
        private const val ANGLE_ALPHA = 0.15f
        private const val FLAT_GRAVITY_THRESHOLD = 4.5f
        private const val LEVEL_ERROR_DEGREES = 90f

        /**
         * Отклонение от вертикального уровня.
         * Учитываем оба варианта: 0° (устройство уже отдаёт отклонение) и 90° (вертикальный портрет по оси roll).
         */
        fun deviationFromVertical(angleDegrees: Float): Float {
            val a = kotlin.math.abs(angleDegrees)
            return minOf(a, kotlin.math.abs(a - 90f))
        }

        fun isLevel(angleDegrees: Float, toleranceDeg: Float = 2f): Boolean =
            deviationFromVertical(angleDegrees) <= toleranceDeg
    }
}

