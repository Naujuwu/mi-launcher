package com.example.launcher // TODO: cambia al package de tu Launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import androidx.annotation.DrawableRes
import kotlin.math.max
import kotlin.math.sin

/**
 * Wallpaper con efecto 3D (parallax por capas) controlado por el giroscopio.
 *
 * Cómo funciona:
 *  - El wallpaper se separa en capas PNG (fondo de estrellas, nebulosa, Tierra...).
 *  - Al inclinar el teléfono cada capa se desplaza distinto según su "profundidad":
 *    la capa lejana casi no se mueve y la cercana se mueve más. Eso da la sensación 3D.
 *  - El movimiento se suaviza (interpolación) para que se sienta fluido, como en iOS.
 *
 * Uso básico (en tu HomeScreen / Activity):
 *
 *   val wallpaper = ParallaxWallpaperView(context)
 *   wallpaper.setLayers(
 *       ParallaxWallpaperView.loadLayers(
 *           context,
 *           listOf(
 *               R.drawable.space_stars  to 0.15f,  // fondo, casi quieto
 *               R.drawable.space_nebula to 0.45f,  // capa media
 *               R.drawable.space_earth  to 1.00f   // frente, se mueve más
 *           )
 *       )
 *   )
 *   rootLayout.addView(wallpaper, 0)  // detrás de todo
 *
 *   override fun onResume() { super.onResume(); wallpaper.start() }
 *   override fun onPause()  { super.onPause();  wallpaper.stop()  }
 *
 * En Jetpack Compose:
 *   AndroidView(factory = { ParallaxWallpaperView(it).apply { setLayers(...) } },
 *               onRelease = { it.stop() })
 *   y llama start()/stop() con un LifecycleEventEffect.
 */
class ParallaxWallpaperView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), SensorEventListener {

    /** depth: 0f = fondo lejano (casi no se mueve) … 1f = primer plano (se mueve más). */
    class Layer(val bitmap: Bitmap, val depth: Float)

    // ---- Ajustes ----------------------------------------------------------
    /** Cuánto se agranda cada capa para que nunca se vean los bordes (4% por lado). */
    var overscan = 0.04f
    /** Inclinación máxima (en radianes) que se traduce en desplazamiento total (~20°). */
    var maxTilt = 0.35f
    /** Suavizado: más bajo = más lento y suave, más alto = más reactivo. */
    var smoothing = 0.10f
    /** Si no hay sensor (o está desactivado) hace un balanceo lento automático. */
    var idleDrift = true
    /** Invierte la dirección del movimiento si lo prefieres al revés. */
    var invertX = false
    var invertY = false

    // ---- Estado interno ---------------------------------------------------
    private var layers: List<Layer> = emptyList()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val matrix = Matrix()

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    private val rotationMatrix = FloatArray(9)
    private val orientation = FloatArray(3)

    // Inclinación de referencia (se re-centra sola despacio, así la posición
    // en que sostienes el teléfono siempre es el "centro").
    private var refPitch = 0f
    private var refRoll = 0f
    private var hasRef = false

    private var targetX = 0f // -1..1
    private var targetY = 0f // -1..1
    private var currentX = 0f
    private var currentY = 0f

    private var running = false
    private var hasSensorData = false
    private var startNanos = 0L

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (startNanos == 0L) startNanos = frameTimeNanos

            if (!hasSensorData && idleDrift) {
                val t = (frameTimeNanos - startNanos) / 1_000_000_000f
                targetX = sin(t * 0.55f) * 0.55f
                targetY = sin(t * 0.37f + 1.2f) * 0.35f
            }

            currentX += (targetX - currentX) * smoothing
            currentY += (targetY - currentY) * smoothing
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    // ---- API pública ------------------------------------------------------
    fun setLayers(newLayers: List<Layer>) {
        layers = newLayers.sortedBy { it.depth } // dibuja primero el fondo
        invalidate()
    }

    /** Vuelve a tomar la posición actual del teléfono como centro. */
    fun recenter() {
        hasRef = false
    }

    fun start() {
        if (running) return
        running = true
        startNanos = 0L
        hasSensorData = false
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    fun stop() {
        running = false
        sensorManager.unregisterListener(this)
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    // ---- Sensor -----------------------------------------------------------
    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_GAME_ROTATION_VECTOR) return
        hasSensorData = true

        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
        SensorManager.getOrientation(rotationMatrix, orientation)
        val pitch = orientation[1] // inclinación adelante/atrás
        val roll = orientation[2]  // inclinación izquierda/derecha

        if (!hasRef) {
            refPitch = pitch
            refRoll = roll
            hasRef = true
        }
        // La referencia sigue lentamente al teléfono → se re-centra con el tiempo.
        refPitch += (pitch - refPitch) * 0.01f
        refRoll += (roll - refRoll) * 0.01f

        var nx = ((roll - refRoll) / maxTilt).coerceIn(-1f, 1f)
        var ny = ((pitch - refPitch) / maxTilt).coerceIn(-1f, 1f)
        if (invertX) nx = -nx
        if (invertY) ny = -ny
        targetX = nx
        targetY = ny
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // ---- Dibujo -----------------------------------------------------------
    override fun onDraw(canvas: Canvas) {
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw == 0f || vh == 0f) return

        for (layer in layers) {
            val bmp = layer.bitmap
            // "Center crop" + overscan para tener margen de movimiento.
            val base = max(vw / bmp.width, vh / bmp.height) * (1f + overscan * 2f)
            val drawW = bmp.width * base
            val drawH = bmp.height * base

            // Desplazamiento máximo = margen sobrante por lado, multiplicado por la profundidad.
            val maxShiftX = overscan * vw
            val maxShiftY = overscan * vh
            val dx = (vw - drawW) / 2f - currentX * maxShiftX * layer.depth
            val dy = (vh - drawH) / 2f - currentY * maxShiftY * layer.depth

            matrix.reset()
            matrix.postScale(base, base)
            matrix.postTranslate(dx, dy)
            canvas.drawBitmap(bmp, matrix, paint)
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    companion object {
        /**
         * Carga capas desde drawables. Cada par es (recurso, profundidad).
         * Usa PNG con transparencia para las capas que van encima del fondo.
         * [reqWidth] limita el tamaño en memoria (1080 es suficiente en la mayoría).
         */
        fun loadLayers(
            context: Context,
            items: List<Pair<@receiver:DrawableRes Int, Float>>,
            reqWidth: Int = 1080
        ): List<Layer> = items.map { (res, depth) ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeResource(context.resources, res, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= reqWidth) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            Layer(BitmapFactory.decodeResource(context.resources, res, opts), depth)
        }
    }
}
