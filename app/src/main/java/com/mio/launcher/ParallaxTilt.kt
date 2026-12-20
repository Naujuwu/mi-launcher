package com.mio.launcher

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs

/**
 * Parallax del fondo de pantalla con el giroscopio (efecto 3D tipo iOS).
 *
 * Al inclinar el teléfono el fondo se desplaza un poco respecto a los iconos,
 * y eso da sensación de profundidad. No dibuja nada: solo avisa con
 * onShift(nx, ny) (valores de -1 a 1). MainActivity se lo pasa a
 * LiquidGlass.setParallax(), así el cristal refracta el fondo ya movido.
 */
internal class ParallaxTilt(
    context: Context,
    private val onShift: (Float, Float) -> Unit
) : SensorEventListener {

    companion object {
        // Cuánto se agranda el fondo (por lado) para tener margen de movimiento.
        // 0.04 = 4 %. Súbelo para un efecto más fuerte.
        const val OVERSCAN = 0.04f

        // Inclinación que equivale al desplazamiento máximo (radianes, ~20°)
        private const val MAX_TILT = 0.35f

        // Suavizado: más bajo = más lento y fluido
        private const val SMOOTHING = 0.12f

        // Cambio mínimo para redibujar (evita redibujar por ruido del sensor)
        private const val MIN_DELTA = 0.002f

        // Pon true para invertir la dirección del movimiento
        private const val INVERT_X = false
        private const val INVERT_Y = false
    }

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private val sensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    private val rot = FloatArray(9)
    private val ori = FloatArray(3)

    private var refPitch = 0f
    private var refRoll = 0f
    private var hasRef = false

    private var curX = 0f
    private var curY = 0f
    private var sentX = 0f
    private var sentY = 0f

    private var running = false

    fun start() {
        if (running) return

        val s = sensor ?: return

        running = true
        hasRef = false

        sensorManager.registerListener(
            this, s, SensorManager.SENSOR_DELAY_GAME
        )
    }

    fun stop() {
        if (!running) return

        running = false
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!running) return

        SensorManager.getRotationMatrixFromVector(rot, event.values)
        SensorManager.getOrientation(rot, ori)

        val pitch = ori[1]
        val roll = ori[2]

        if (!hasRef) {
            refPitch = pitch
            refRoll = roll
            hasRef = true
        }

        // La referencia sigue despacio al teléfono: la postura en que lo
        // sostienes se convierte sola en el "centro"
        refPitch += (pitch - refPitch) * 0.01f
        refRoll += (roll - refRoll) * 0.01f

        var tx = ((roll - refRoll) / MAX_TILT).coerceIn(-1f, 1f)
        var ty = ((pitch - refPitch) / MAX_TILT).coerceIn(-1f, 1f)

        if (INVERT_X) tx = -tx
        if (INVERT_Y) ty = -ty

        curX += (tx - curX) * SMOOTHING
        curY += (ty - curY) * SMOOTHING

        if (abs(curX - sentX) > MIN_DELTA || abs(curY - sentY) > MIN_DELTA) {
            sentX = curX
            sentY = curY
            onShift(curX, curY)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
