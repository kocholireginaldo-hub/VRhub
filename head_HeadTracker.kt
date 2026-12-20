package com.vrhub.proto

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import android.view.Surface

/**
 * Rastreamento de orientação da cabeça (3DoF) usando o vetor de rotação do aparelho.
 * Entrega uma matriz 3x3 (linha por linha) que leva coordenadas da tela do celular
 * (x direita, y cima, z saindo da tela) para o mundo (x leste, y norte, z cima).
 */
class HeadTracker(
    context: Context,
    private val rotationProvider: () -> Int
) : SensorEventListener {

    companion object {
        private const val TAG = "HeadTracker"
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val rawMatrix = FloatArray(9)
    private val mappedMatrix = FloatArray(9)

    @Volatile
    private var current = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

    val isAvailable: Boolean
        get() = sensor != null

    fun start() {
        val s = sensor ?: return
        try {
            sensorManager.registerListener(this, s, 5000)
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao registrar a 200 Hz, usando GAME", e)
            sensorManager.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    /** Copia a matriz de rotação atual (9 floats, linha por linha). */
    fun copyRotation(out: FloatArray) {
        System.arraycopy(current, 0, out, 0, 9)
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rawMatrix, event.values)
        val ok = when (rotationProvider()) {
            Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                rawMatrix, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, mappedMatrix
            )
            Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                rawMatrix, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, mappedMatrix
            )
            Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(
                rawMatrix, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, mappedMatrix
            )
            else -> {
                System.arraycopy(rawMatrix, 0, mappedMatrix, 0, 9)
                true
            }
        }
        if (ok) current = mappedMatrix.copyOf()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
