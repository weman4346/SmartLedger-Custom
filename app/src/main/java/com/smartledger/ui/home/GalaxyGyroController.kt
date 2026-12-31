package com.smartledger.ui.home

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.WindowManager
import kotlin.math.*

/** No Android dependencies. Inputs are radians and elapsed seconds between samples. */
internal class GyroTiltFilter {
    companion object {
        const val MAX_YAW = (5.5 * PI / 180.0).toFloat()
        const val MAX_PITCH = (4.5 * PI / 180.0).toFloat()
    }

    var yawRad = 0f
        private set
    var pitchRad = 0f
        private set
    private var neutralRoll = 0.0
    private var neutralPitch = 0.0
    private var initialized = false

    fun reset() {
        initialized = false
        yawRad = 0f
        pitchRad = 0f
    }

    private fun arc(delta: Double) = atan2(sin(delta), cos(delta))

    fun update(roll: Float, pitch: Float, dtSec: Float) {
        if (!roll.isFinite() || !pitch.isFinite() || !dtSec.isFinite()) return
        if (!initialized) {
            neutralRoll = roll.toDouble()
            neutralPitch = pitch.toDouble()
            initialized = true
            return
        }
        if (dtSec <= 0f) return
        val drift = 1.0 - exp(-dtSec / 12.0)
        val blend = (1.0 - exp(-dtSec / 0.105)).toFloat()
        neutralRoll += arc(roll - neutralRoll) * drift
        neutralPitch += arc(pitch - neutralPitch) * drift
        val yaw = (arc(roll - neutralRoll) * 0.42).toFloat().coerceIn(-MAX_YAW, MAX_YAW)
        val tilt = (arc(pitch - neutralPitch) * 0.38).toFloat().coerceIn(-MAX_PITCH, MAX_PITCH)
        yawRad += blend * (yaw - yawRad)
        pitchRad += blend * (tilt - pitchRad)
    }
}

internal class GalaxyGyroController(
    context: Context, private val onTiltChanged: (Float, Float) -> Unit
) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val window = context.getSystemService(WindowManager::class.java)
    private val filter = GyroTiltFilter()
    private val matrix = FloatArray(9)
    private var registered = false
    private var previous = 0L
    private var rotation = -1

    fun resume() {
        if (registered) return
        val sensors = manager ?: return
        for (type in intArrayOf(Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GRAVITY)) {
            val sensor = sensors.getDefaultSensor(type) ?: continue
            if (sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)) {
                registered = true
                break
            }
        }
    }

    fun pause() {
        if (registered) manager?.unregisterListener(this)
        registered = false
        previous = 0L
        filter.reset()
        onTiltChanged(0f, 0f)
    }

    @Suppress("DEPRECATION")
    override fun onSensorChanged(event: SensorEvent) {
        if (!registered) return
        // The last row is world up in device axes. Avoid magnetic heading and
        // the Euler roll singularity when the phone is held vertically.
        val gravity = event.sensor.type == Sensor.TYPE_GRAVITY
        if (!gravity) SensorManager.getRotationMatrixFromVector(matrix, event.values)
        val x = if (gravity) event.values[0] else matrix[6]
        val y = if (gravity) event.values[1] else matrix[7]
        val z = if (gravity) event.values[2] else matrix[8]
        val display = window?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        if (rotation != display) {
            rotation = display
            filter.reset()
        }
        val right = when (display) {
            Surface.ROTATION_90 -> y
            Surface.ROTATION_180 -> -x
            Surface.ROTATION_270 -> -y
            else -> x
        }
        val up = when (display) {
            Surface.ROTATION_90 -> -x
            Surface.ROTATION_180 -> -y
            Surface.ROTATION_270 -> x
            else -> y
        }
        val dt = if (previous == 0L) 0f else (event.timestamp - previous) * 1e-9f
        previous = event.timestamp
        filter.update(atan2(-right, hypot(up, z)), atan2(up, z), dt)
        onTiltChanged(filter.yawRad, filter.pitchRad)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
