package com.mio.launcher

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import com.mio.launcher.ui.IconRenderer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Efecto 3D de iOS 26 para iconos, carpetas y widgets.
 *
 * Una pieza de cristal de iOS parece tener espesor por cuatro cosas, que
 * aquí viven juntas para que iconos y widgets se vean iguales:
 *
 *  1. Sombra de apoyo: la pieza flota sobre el fondo (drawIconShadow).
 *  2. Oscurecimiento suave hacia abajo dentro de la pieza.
 *  3. Sombra interior en los bordes de abajo / derecha (el "grosor").
 *  4. Brillo interior en los bordes de arriba / izquierda.
 *
 * La línea nítida de luz del borde (el filo) sigue dibujándose aparte:
 * IconRenderer.cornerLight en iconos y WidgetRimDrawable en widgets.
 */
internal object IosDepth {

    // Cuánto sobresale el bitmap de sombra alrededor del icono (fracción del lado)
    private const val SHADOW_PAD = 0.22f

    private val shadowCache = HashMap<Int, Bitmap>()
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /**
     * Sombra de apoyo bajo un icono o carpeta (forma squircle de iOS).
     * [alpha] (0..1) debe seguir al icono: si el icono se desvanece, su
     * sombra también. El interior de la forma queda vacío, así que no se
     * transparenta a través de carpetas de cristal.
     */
    fun drawIconShadow(c: Canvas, left: Float, top: Float, size: Float, alpha: Float = 1f) {
        if (size < 8f || alpha <= 0.01f) return

        // Se agrupa de 4 en 4 px para no crear un bitmap por cada tamaño
        // intermedio de una animación
        val key = (max(8, (size / 4f).roundToInt() * 4))

        var bmp = shadowCache[key]

        if (bmp == null) {
            if (shadowCache.size > 16) {
                shadowCache.values.forEach { it.recycle() }
                shadowCache.clear()
            }

            bmp = buildShadow(key)
            shadowCache[key] = bmp
        }

        val pad = size * SHADOW_PAD

        shadowPaint.alpha = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()

        c.drawBitmap(
            bmp,
            null,
            android.graphics.RectF(left - pad, top - pad, left + size + pad, top + size + pad),
            shadowPaint
        )

        shadowPaint.alpha = 255
    }

    private fun buildShadow(size: Int): Bitmap {
        val pad = (size * SHADOW_PAD).roundToInt()
        val total = size + pad * 2

        val bmp = Bitmap.createBitmap(total, total, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)

        val shape = IconRenderer.buildSquircle(size.toFloat())

        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        // Sombra ancha y suave
        cv.save()
        cv.translate(pad.toFloat(), pad + size * 0.035f)
        p.color = 0x26000000
        p.maskFilter = BlurMaskFilter(size * 0.065f, BlurMaskFilter.Blur.NORMAL)
        cv.drawPath(shape, p)
        cv.restore()

        // Sombra de contacto, más pegada y más oscura
        cv.save()
        cv.translate(pad.toFloat(), pad + size * 0.010f)
        p.color = 0x1C000000
        p.maskFilter = BlurMaskFilter(size * 0.016f, BlurMaskFilter.Blur.NORMAL)
        cv.drawPath(shape, p)
        cv.restore()

        // Se vacía el interior: la sombra solo se ve por fuera de la forma
        val cut = Paint(Paint.ANTI_ALIAS_FLAG)
        cut.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        cut.color = 0xFF000000.toInt()

        cv.save()
        cv.translate(pad.toFloat(), pad.toFloat())
        cv.drawPath(shape, cut)
        cv.restore()

        return bmp
    }
}

/**
 * Volumen de cristal DENTRO de una forma: oscurecimiento hacia abajo,
 * sombra interior abajo/derecha y brillo interior arriba/izquierda.
 *
 * Uso: layout() cuando cambia el tamaño y draw() al dibujar. Se puede usar
 * en el lienzo de un bitmap (iconos) o en el foreground de un widget.
 *
 * [dark] oscurece más (iconos Dark). [power] escala toda la intensidad.
 */
internal class GlassVolume(
    private val dark: Boolean = false,
    private val power: Float = 1f
) {
    // Todo es muy sutil a propósito: en iOS el espesor del cristal se nota
    // por un filo fino de luz y un leve oscurecimiento abajo, no por marcos.
    private val bottom = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private var ready = false

    private fun a(argb: Int, k: Float): Int {
        val al = ((argb ushr 24) * k * power).roundToInt().coerceIn(0, 255)

        return (al shl 24) or (argb and 0x00FFFFFF)
    }

    fun layout(l: Float, t: Float, w: Float, h: Float, minSide: Float) {
        if (w <= 0f || h <= 0f) return

        val r = l + w
        val bt = t + h
        val k = if (dark) 1.2f else 1f

        // Oscurecimiento muy leve en la parte de abajo
        bottom.shader = LinearGradient(
            0f, t + h * 0.55f, 0f, bt,
            0x00000000,
            a(0x0E000000, k),
            Shader.TileMode.CLAMP
        )

        // Sombra interior: una línea fina solo en el borde de abajo
        shade.shader = LinearGradient(
            0f, t + h * 0.55f, 0f, bt,
            0x00000000,
            a(0x24000000, k),
            Shader.TileMode.CLAMP
        )
        shade.strokeWidth = minSide * 0.016f * 2f

        // Brillo interior: línea fina, más fuerte arriba-izquierda
        glow.shader = LinearGradient(
            l, t, r, bt,
            intArrayOf(
                a(0x38FFFFFF, if (dark) 0.6f else 1f),
                0x00FFFFFF,
                0x00FFFFFF,
                a(0x20FFFFFF, if (dark) 0.6f else 1f)
            ),
            floatArrayOf(0f, 0.30f, 0.70f, 1f),
            Shader.TileMode.CLAMP
        )
        glow.strokeWidth = minSide * 0.014f * 2f

        ready = true
    }

    /** [shape] está en las mismas coordenadas que las pasadas a layout(). */
    fun draw(c: Canvas, shape: Path) {
        if (!ready) return

        c.save()
        c.clipPath(shape)

        c.drawPath(shape, bottom)
        c.drawPath(shape, shade)
        c.drawPath(shape, glow)

        c.restore()
    }
}
