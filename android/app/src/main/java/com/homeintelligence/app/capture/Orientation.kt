package com.homeintelligence.app.capture

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class DeviceOrientation(val yawDeg: Double, val pitchDeg: Double, val rollDeg: Double)

/**
 * Orientación del teléfono con el sensor de vector de rotación (o "game rotation vector" si no hay brújula).
 * yaw = hacia dónde apunta la cámara trasera en el plano horizontal (0..360).
 * pitch = inclinación arriba/abajo de la cámara (0 = horizontal, + = hacia arriba).
 */
class OrientationTracker(context: Context) : SensorEventListener {
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        ?: sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    val available: Boolean get() = sensor != null
    private val _state = MutableStateFlow<DeviceOrientation?>(null)
    val state: StateFlow<DeviceOrientation?> = _state
    private val rot = FloatArray(9)

    fun start() {
        sensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    fun stop() = sm.unregisterListener(this)

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rot, event.values)
        // Dirección de la cámara trasera = -Z del dispositivo, expresada en el mundo (columna 2 negada).
        val cx = -rot[2].toDouble()
        val cy = -rot[5].toDouble()
        val cz = -rot[8].toDouble()
        val yaw = (Math.toDegrees(Math.atan2(cx, cy)) + 360.0) % 360.0
        val pitch = Math.toDegrees(Math.asin(cz.coerceIn(-1.0, 1.0)))
        // Giro sobre el eje de la cámara: ángulo del eje X del teléfono respecto de la horizontal.
        val roll = Math.toDegrees(Math.asin(rot[6].toDouble().coerceIn(-1.0, 1.0)))
        // Sólo se publica un cambio de al menos 1°: evita redibujar la pantalla con el ruido del sensor.
        val prev = _state.value
        if (prev == null || CaptureMath.angleDiff(prev.yawDeg, yaw) >= 1.0 ||
            Math.abs(prev.pitchDeg - pitch) >= 1.0 || Math.abs(prev.rollDeg - roll) >= 2.0) {
            _state.value = DeviceOrientation(Math.round(yaw).toDouble(), Math.round(pitch).toDouble(), Math.round(roll).toDouble())
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}

internal object CaptureMath {
    fun angleDiff(a: Double, b: Double): Double {
        val d = Math.abs((a - b) % 360.0)
        return if (d > 180) 360 - d else d
    }
}
