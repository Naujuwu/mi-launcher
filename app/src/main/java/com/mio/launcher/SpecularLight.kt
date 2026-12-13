package com.mio.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.mio.launcher.ui.IconRenderer
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Luz dinámica: brillos especulares en los bordes (y un reflejo suave en la
 * superficie) que se mueven con la inclinación del móvil, como si los
 * iconos, el dock y la barra Search fueran de cristal.
 *
 *  - Usa el sensor de gravedad (o el acelerómetro si no hay) solo mientras
 *    el launcher está a la vista (start/stop desde MainActivity).
 *  - La posición de reposo se adapta despacio: el brillo reacciona al
 *    movimiento, no a la postura en la que sueles sujetar el móvil.
 *  - Solo se redibuja cuando la inclinación cambia de verdad.
 */
internal class SpecularLight(private val home: HomeView) :
    SensorEventListener {

    companion object {
        // Para llegar al controlador desde cualquier archivo
        private val map = WeakHashMap<HomeView, SpecularLight>()

        fun of(home: HomeView): SpecularLight =
            map.getOrPut(home) { SpecularLight(home) }

        // Periodo del sensor en microsegundos (~10 Hz): cada cambio redibuja
        // el inicio entero (todos los iconos llevan destello), así que a
        // 20-30 Hz el temblor de la mano lo mantenía dibujando sin parar y
        // gastaba CPU y batería
        private const val PERIOD_US = 100_000

        // Cambio mínimo de inclinación para volver a dibujar, y tiempo mínimo
        // entre dos redibujos por el sensor
        private const val MIN_DELTA = 0.09f
        private const val MIN_GAP_MS = 90L

        // Cuánto se amplifica la inclinación (1 = unos 25° llegan al tope)
        private const val GAIN = 2.4f

        // Perfil de intensidad del borde a lo largo del eje de la luz:
        // dos destellos en extremos opuestos y casi nada en medio
        private val POS = floatArrayOf(0f, 0.16f, 0.34f, 0.50f, 0.66f, 0.84f, 1f)
        private val LEVEL = floatArrayOf(1.00f, 0.55f, 0.06f, 0.00f, 0.06f, 0.55f, 1.00f)
    }

    private val sm =
        home.act.getSystemService(android.content.Context.SENSOR_SERVICE)
            as? SensorManager

    private val sensor: Sensor? =
        sm?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var listening = false
    private var primed = false

    // Gravedad suavizada y posición de reposo (en g)
    private var sx = 0f
    private var sz = 0f
    private var bx = 0f
    private var bz = 0f

    // Inclinación actual (-1..1) y la usada en el último dibujo
    private var tx = 0f
    private var ty = 0f
    private var drawnTx = 0f
    private var drawnTy = 0f
    private var lastInvalidateAt = 0L

    fun start() {
        if (listening) return

        val s = sensor ?: return
        val m = sm ?: return

        primed = false

        listening = try {
            m.registerListener(this, s, PERIOD_US)
        } catch (e: Throwable) {
            false
        }
    }

    fun stop() {
        if (!listening) return

        try {
            sm?.unregisterListener(this)
        } catch (e: Throwable) {
            // Nada que hacer
        }

        listening = false
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        if (e.values.size < 3) return

        val gx = e.values[0] / SensorManager.GRAVITY_EARTH
        val gz = e.values[2] / SensorManager.GRAVITY_EARTH

        if (!primed) {
            primed = true
            sx = gx
            sz = gz
            bx = gx
            bz = gz
        }

        sx += (gx - sx) * 0.30f
        sz += (gz - sz) * 0.30f

        // El reposo sigue a la postura habitual con mucha lentitud
        bx += (sx - bx) * 0.003f
        bz += (sz - bz) * 0.003f

        tx = ((sx - bx) * GAIN).coerceIn(-1f, 1f)
        ty = ((sz - bz) * GAIN).coerceIn(-1f, 1f)

        val now = android.os.SystemClock.uptimeMillis()

        if (
            now - lastInvalidateAt >= MIN_GAP_MS &&
            hypot(tx - drawnTx, ty - drawnTy) >= MIN_DELTA
        ) {
            lastInvalidateAt = now
            drawnTx = tx
            drawnTy = ty
            home.postInvalidateOnAnimation()
        }
    }

    // Ángulo del eje de la luz: 45° (arriba-izquierda → abajo-derecha) en
    // reposo, girando con la inclinación
    private fun angle(): Float =
        Math.toRadians((45f + tx * 60f - ty * 28f).toDouble()).toFloat()

    // 0,55 en reposo hasta 1,3 con el móvil muy inclinado
    private fun strength(): Float =
        0.55f + 0.75f * minOf(1f, hypot(tx, ty))

    private fun colors(peak: Float): IntArray {
        val out = IntArray(LEVEL.size)

        for (i in LEVEL.indices) {
            val a = (LEVEL[i] * peak * 255f).toInt().coerceIn(0, 255)
            out[i] = Color.argb(a, 255, 255, 255)
        }

        return out
    }

    // ───────────── Iconos ─────────────

    private var builtSize = -1f
    private var builtTx = Float.NaN
    private var builtTy = Float.NaN

    private val fillPath = Path()
    private val haloPath = Path()
    private val linePath = Path()

    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private fun prepare(size: Float) {
        if (builtSize != size) {
            builtSize = size
            builtTx = Float.NaN

            fillPath.reset()
            fillPath.addPath(IconRenderer.buildSquircle(size, 5.0))

            // Los trazos van por dentro del borde: sin recortar
            val wHalo = size * 0.012f
            val wLine = size * 0.006f

            haloPath.reset()
            haloPath.addPath(
                IconRenderer.buildSquircle(size - wHalo, 5.0),
                wHalo / 2f,
                wHalo / 2f
            )

            linePath.reset()
            linePath.addPath(
                IconRenderer.buildSquircle(size - wLine, 5.0),
                wLine / 2f,
                wLine / 2f
            )

            haloPaint.strokeWidth = wHalo
            linePaint.strokeWidth = wLine
        }

        if (builtTx == tx && builtTy == ty) return

        builtTx = tx
        builtTy = ty

        val k = strength()
        val a = angle()
        val dx = cos(a)
        val dy = sin(a)

        // El eje abarca justo la proyección del cuadrado: los destellos
        // caen en las esquinas
        val half = size * 0.5f * (abs(dx) + abs(dy))
        val c = size / 2f

        fun axis(peak: Float) = LinearGradient(
            c - dx * half,
            c - dy * half,
            c + dx * half,
            c + dy * half,
            colors(peak),
            POS,
            Shader.TileMode.CLAMP
        )

        haloPaint.shader = axis(0.06f * k)
        linePaint.shader = axis(0.20f * k)

        // Reflejo suave de la superficie: se desplaza con la inclinación
        val sheenA = 0.5f + 0.5f * k

        sheenPaint.shader = RadialGradient(
            c + tx * size * 0.30f,
            c + ty * size * 0.30f,
            size * 0.85f,
            intArrayOf(
                Color.argb((0x14 * sheenA).toInt().coerceIn(0, 255), 255, 255, 255),
                Color.argb((0x07 * sheenA).toInt().coerceIn(0, 255), 255, 255, 255),
                0x00FFFFFF
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    // Brillo de un icono (o carpeta) ya dibujado en [left, top]
    fun drawIcon(c: Canvas, left: Float, top: Float, size: Float) {
        // Solo el tamaño normal: en animaciones de apertura no se dibuja
        if (abs(size - home.iconSize) > 0.75f) return

        prepare(size)

        c.save()
        c.translate(left, top)

        c.drawPath(fillPath, sheenPaint)
        c.drawPath(haloPath, haloPaint)
        c.drawPath(linePath, linePaint)

        c.restore()
    }

    // ───────────── Dock y barra Search ─────────────

    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    // Borde de cristal con destello móvil; [rect] ya es el contorno del trazo
    fun drawRoundRim(
        c: Canvas,
        rect: RectF,
        radius: Float,
        strokeW: Float
    ) {
        val k = strength()
        val a = angle()
        val dx = cos(a)
        val dy = sin(a)

        val half = 0.5f * (abs(dx) * rect.width() + abs(dy) * rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()

        rimPaint.strokeWidth = strokeW

        rimPaint.shader = LinearGradient(
            cx - dx * half,
            cy - dy * half,
            cx + dx * half,
            cy + dy * half,
            colors(0.30f * k),
            POS,
            Shader.TileMode.CLAMP
        )

        c.drawRoundRect(rect, radius, radius, rimPaint)

        rimPaint.shader = null
    }
}

internal val HomeView.specular: SpecularLight
    get() = SpecularLight.of(this)
