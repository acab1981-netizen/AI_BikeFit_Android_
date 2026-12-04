package com.bikefit.ai.sensor

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Считывает угол наклона телефона (pitch).
 *
 * Если есть датчик TYPE_GRAVITY (слияние акселерометра и гироскопа), используем его —
 * он гораздо стабильнее сырого акселерометра. Иначе усредняем акселерометр фильтром
 * нижних частот, чтобы вибрации велосипеда не заставляли индикатор «прыгать».
 */
class TiltSensor(
    private val sensorManager: SensorManager,
    private val onTiltChanged: (Float) -> Unit
) : SensorEventListener {

    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gravitySensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)

    private val gravity = FloatArray(3)
    private var initialized = false
    private var smoothedTilt = 0f

    fun start() {
        val sensor = gravitySensor ?: accelerometer ?: return
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop() {
        sensorManager.unregisterListener(this)
        initialized = false
        smoothedTilt = 0f
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY -> publish(pitchFrom(event.values[0], event.values[1], event.values[2]))
            Sensor.TYPE_ACCELEROMETER -> {
                if (!initialized) {
                    gravity[0] = event.values[0]
                    gravity[1] = event.values[1]
                    gravity[2] = event.values[2]
                    initialized = true
                    smoothedTilt = pitchFrom(gravity[0], gravity[1], gravity[2])
                } else {
                    // Фильтр нижних частот: отделяем гравитацию от вибраций/ускорений.
                    for (i in 0..2) {
                        gravity[i] = GRAVITY_ALPHA * gravity[i] + (1f - GRAVITY_ALPHA) * event.values[i]
                    }
                    val pitch = pitchFrom(gravity[0], gravity[1], gravity[2])
                    smoothedTilt += ANGLE_ALPHA * (pitch - smoothedTilt)
                }
                publish(smoothedTilt)
            }
            else -> Unit
        }
    }

    private fun pitchFrom(ax: Float, ay: Float, az: Float): Float {
        val rad = atan2(-ax.toDouble(), sqrt(ay * ay + az * az).toDouble())
        return Math.toDegrees(rad).toFloat()
    }

    private fun publish(angle: Float) = onTiltChanged(angle)

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        const val GRAVITY_ALPHA = 0.08f
        const val ANGLE_ALPHA = 0.15f
    }
}
