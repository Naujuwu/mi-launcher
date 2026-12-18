package com.mio.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs

/**
 * Estilo Clear de iOS 26 (Customize > Clear):
 *  - Iconos: cuadro de cristal que deja ver el fondo, con el dibujo en blanco.
 *  - Widgets: cristal translúcido con el contenido en blanco monocromo.
 */
internal object ClearStyle {

    // true mientras el estilo Clear está activo (lo fija HomeView)
    @Volatile var enabled = false

    private val tileFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tileStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    // Cuadro de cristal debajo de un icono (flat, cuando no hay cristal real)
    fun drawTile(
        c: Canvas,
        path: android.graphics.Path,
        left: Float,
        top: Float,
        size: Float,
        realGlass: Boolean,
        alpha: Float
    ) {
        val k = alpha.coerceIn(0f, 1f)

        tileFill.shader = LinearGradient(
            0f, top, 0f, top + size,
            if (realGlass) {
                intArrayOf(a(0x30FFFFFF, k), a(0x1AFFFFFF, k))
            } else {
                intArrayOf(a(0x59FFFFFF, k), a(0x33FFFFFF, k))
            },
            null,
            Shader.TileMode.CLAMP
        )

        c.drawPath(path, tileFill)
        tileFill.shader = null

        // Filo de luz: más claro arriba-izquierda, sutil abajo-derecha
        tileStroke.strokeWidth = (size * 0.014f).coerceAtLeast(1f)
        tileStroke.shader = LinearGradient(
            left, top, left + size, top + size,
            intArrayOf(a(0xA6FFFFFF.toInt(), k), a(0x26FFFFFF, k), a(0x59FFFFFF, k)),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )

        c.drawPath(path, tileStroke)
        tileStroke.shader = null
    }

    private fun a(argb: Int, k: Float): Int {
        val al = ((argb ushr 24) * k).toInt().coerceIn(0, 255)

        return (al shl 24) or (argb and 0x00FFFFFF)
    }

    // ───────────── Widgets ─────────────

    // Fondo de cristal del widget (se recorta con el contorno del widget)
    private class TileDrawable : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onBoundsChange(b: Rect) {
            p.shader = LinearGradient(
                0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
                intArrayOf(0x40FFFFFF, 0x24FFFFFF),
                null,
                Shader.TileMode.CLAMP
            )
        }

        override fun draw(canvas: Canvas) {
            canvas.drawRect(bounds, p)
        }

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun lum(p: Int): Float =
        (0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)) / 255f

    /**
     * Pone o quita el estilo Clear de un widget real. El filtro va en el
     * contenido (primer hijo), no en el host, para que el cristal de fondo
     * y el filo del host no pasen por él.
     */
    fun applyWidget(host: ViewGroup) {
        val child = host.getChildAt(0)

        if (!enabled) {
            if (host.background is TileDrawable) host.background = null

            child?.setLayerType(View.LAYER_TYPE_NONE, null)
            return
        }

        if (host.background !is TileDrawable) host.background = TileDrawable()

        if (child == null) return

        val w = child.width
        val h = child.height

        if (w <= 0 || h <= 0) return

        // Se mide cómo es el contenido (software: no pasa por el filtro)
        val n = 24
        val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)

        child.setLayerType(View.LAYER_TYPE_NONE, null)

        try {
            cv.scale(n / w.toFloat(), n / h.toFloat())
            child.draw(cv)
        } catch (e: Throwable) {
            bmp.recycle()
            return
        }

        // Borde interior del contenido = fondo del widget
        val ring = ArrayList<Int>()

        for (i in 2 until n - 2) {
            ring.add(bmp.getPixel(i, 2))
            ring.add(bmp.getPixel(i, n - 3))
            ring.add(bmp.getPixel(2, i))
            ring.add(bmp.getPixel(n - 3, i))
        }

        bmp.recycle()

        val opaque = ring.filter { (it ushr 24) > 200 }
        val m = ColorMatrix()

        // Todo el contenido pasa a blanco
        val white = floatArrayOf(
            0f, 0f, 0f, 0f, 255f,
            0f, 0f, 0f, 0f, 255f,
            0f, 0f, 0f, 0f, 255f
        )

        if (opaque.size < ring.size / 2) {
            // Sin fondo propio: solo el dibujo, en blanco
            m.set(
                floatArrayOf(
                    white[0], white[1], white[2], white[3], white[4],
                    white[5], white[6], white[7], white[8], white[9],
                    white[10], white[11], white[12], white[13], white[14],
                    0f, 0f, 0f, 1f, 0f
                )
            )
        } else {
            val ls = opaque.map { lum(it) }.sorted()
            val bgL = ls[ls.size / 2]

            // Fondo oscuro: lo claro es dibujo. Fondo claro: lo oscuro lo es
            val s = if (bgL < 0.5f) 1f else -1f
            val g = 2.6f * s

            m.set(
                floatArrayOf(
                    white[0], white[1], white[2], white[3], white[4],
                    white[5], white[6], white[7], white[8], white[9],
                    white[10], white[11], white[12], white[13], white[14],
                    g * 0.299f, g * 0.587f, g * 0.114f, 0f, -g * bgL * 255f
                )
            )
        }

        val paint = Paint()

        paint.colorFilter = ColorMatrixColorFilter(m)

        child.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
    }

    // Reaplica varias veces: el contenido del widget tarda en estar listo
    fun scheduleWidget(host: ViewGroup) {
        host.post { applyWidget(host) }
        host.postDelayed({ applyWidget(host) }, 250L)
        host.postDelayed({ applyWidget(host) }, 1200L)
    }
}

// Cuadro de cristal bajo un icono en estilo Clear: refracta el fondo y lleva
// un velo claro con un filo de luz. Si no hay cristal real, queda el velo plano
internal fun HomeView.drawClearTile(
    c: android.graphics.Canvas,
    left: Float,
    top: Float,
    size: Float,
    alpha: Float
) {
    if (size < 8f || alpha <= 0.01f) return

    val glass = drawGlass(
        c, left, top, left + size, top + size, size * 0.24f,
        GLASS_KEY_CUSTOMIZE_CLEAR, GLASS_WALLPAPER, 0,
        squirclePath(left, top, size)
    )

    ClearStyle.drawTile(
        c, squirclePath(left, top, size), left, top, size, glass, alpha
    )
}
