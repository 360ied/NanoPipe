package org.schabi.newpipe.sleep

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.core.content.getSystemService
import kotlin.math.sqrt

/** Calls [onShake] when the device is shaken between [start] and [stop]. */
class ShakeDetector(context: Context, private val onShake: () -> Unit) : SensorEventListener {

    private val sensorManager = context.getSystemService<SensorManager>()
    private var isRunning = false

    fun start() {
        val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (!isRunning && accelerometer != null) {
            isRunning = sensorManager.registerListener(
                this, accelerometer, SensorManager.SENSOR_DELAY_UI
            )
        }
    }

    fun stop() {
        if (isRunning) {
            sensorManager?.unregisterListener(this)
            isRunning = false
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val (x, y, z) = event.values
        val gForce = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
        // an event may still be queued when the listener is unregistered
        if (isRunning && gForce > SHAKE_G_FORCE) {
            onShake()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        /** Same as in AntennaPod: more than picking the phone up, less than a violent shake. */
        private const val SHAKE_G_FORCE = 2.25f

        fun isSupported(context: Context): Boolean = context.getSystemService<SensorManager>()
            ?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
    }
}
