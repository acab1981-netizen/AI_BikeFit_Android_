package com.bikefit.ai.sensor

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Считывает угол наклона телефона (pitch) с акселерометра.
 * Используется для учёта наклона велосипеда/положения телефона при биомеханическом анализе.
 */
class TiltSensor(
    private val sensorManager: SensorManager,
    private val onTiltChanged: (Float) -> Unit
) : SensorEventListener {

    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    fun start() {
        accelerometer?.let { sensor ->
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val ax = event.values[0]
        val ay = event.values[1]
        val az = event.values[2]

        // Угол между осью Y телефона и вектором гравитации (pitch) в градусах.
        val pitchRad = atan2(-ax.toDouble(), sqrt(ay * ay + az * az).toDouble())
        onTiltChanged(Math.toDegrees(pitchRad).toFloat())
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
