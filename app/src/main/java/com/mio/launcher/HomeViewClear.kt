package com.mio.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Estilo Clear de iOS 26 (Customize > Clear):
 *  - Iconos: cuadro de cristal que deja ver el fondo, con el dibujo en blanco.
 *  - Widgets: Liquid Glass real detrás y el contenido en blanco monocromo.
 */
internal object ClearStyle {

    // true mientras el estilo Clear está activo (lo fija HomeView)
    @Volatile var enabled = false

    // El inicio, para dibujar cristal líquido dentro de los widgets
    @Volatile var home: HomeView? = null

    // ¿El último cristal de widget se pudo dibujar de verdad?
    @Volatile var widgetGlassOk = true

    private val tileFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tileStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private fun a(argb: Int, k: Float): Int {
        val al = ((argb ushr 24) * k).toInt().coerceIn(0, 255)

        return (al shl 24) or (argb and 0x00FFFFFF)
    }

    // Velo claro y filo de luz sobre una forma (icono o widget)
    fun drawTile(
        c: Canvas,
        path: Path,
        left: Float,
        top: Float,
        w: Float,
        h: Float,
        realGlass: Boolean,
        alpha: Float
    ) {
        val k = alpha.coerceIn(0f, 1f)

        tileFill.shader = LinearGradient(
            0f, top, 0f, top + h,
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
        tileStroke.strokeWidth = (minOf(w, h) * 0.014f).coerceAtLeast(1f)
        tileStroke.shader = LinearGradient(
            left, top, left + w, top + h,
            intArrayOf(a(0xA6FFFFFF.toInt(), k), a(0x26FFFFFF, k), a(0x59FFFFFF, k)),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )

        c.drawPath(path, tileStroke)
        tileStroke.shader = null
    }

    // ───────────── Iconos ─────────────

    private fun smooth(x: Float): Float {
        val v = x.coerceIn(0f, 1f)

        return v * v * (3f - 2f * v)
    }

    // Mediana del color de unos puntos a la altura [fy]; null si no hay fondo
    private fun bgAt(px: IntArray, n: Int, fy: Float): FloatArray? {
        val rs = ArrayList<Int>()
        val gs = ArrayList<Int>()
        val bs = ArrayList<Int>()
        val y = (fy * (n - 1)).toInt()

        for (fx in floatArrayOf(0.30f, 0.50f, 0.70f)) {
            val p = px[y * n + (fx * (n - 1)).toInt()]

            if ((p ushr 24) > 200) {
                rs.add(Color.red(p))
                gs.add(Color.green(p))
                bs.add(Color.blue(p))
            }
        }

        if (rs.isEmpty()) return null

        rs.sort()
        gs.sort()
        bs.sort()

        val m = rs.size / 2

        return floatArrayOf(rs[m] / 255f, gs[m] / 255f, bs[m] / 255f)
    }

    /**
     * Icono Clear: separa el dibujo del fondo (el fondo puede ser un
     * degradado vertical) y lo deja en blanco con transparencia. Si el
     * icono es un dibujo completo sin fondo liso (juegos, fotos), se pasa
     * a monocromo por luminosidad en vez de quedar un bloque blanco.
     */
    fun glyph(src: Bitmap, n: Int): Bitmap {
        val bmp = if (src.width == n && src.height == n) {
            src
        } else {
            Bitmap.createScaledBitmap(src, n, n, true)
        }

        val px = IntArray(n * n)

        bmp.getPixels(px, 0, n, 0, 0, n, n)

        if (bmp !== src) bmp.recycle()

        val top = bgAt(px, n, 0.09f)
        val bot = bgAt(px, n, 0.91f)
        val t = top ?: bot ?: floatArrayOf(0.5f, 0.5f, 0.5f)
        val b = bot ?: t

        val w = FloatArray(n * n)
        val ring = FloatArray(n * n)

        var ringN = 0
        var ringMatch = 0
        val lums = ArrayList<Float>()

        for (i in px.indices) {
            val p = px[i]
            val al = (p ushr 24) / 255f

            ring[i] = 0f

            if (al <= 0f) continue

            val fy = (i / n) / (n - 1f)

            val dr = Color.red(p) / 255f - (t[0] + (b[0] - t[0]) * fy)
            val dg = Color.green(p) / 255f - (t[1] + (b[1] - t[1]) * fy)
            val db = Color.blue(p) / 255f - (t[2] + (b[2] - t[2]) * fy)

            val dist = Math.sqrt((dr * dr + dg * dg + db * db).toDouble()).toFloat()

            // El aro claro del borde del icono original no es dibujo
            val u = ((i % n) + 0.5f) / n * 2f - 1f
            val v = ((i / n) + 0.5f) / n * 2f - 1f

            val d = Math.pow(
                Math.pow(abs(u).toDouble(), 5.0) +
                    Math.pow(abs(v).toDouble(), 5.0),
                0.2
            ).toFloat()

            val rk = 1f - smooth((d - 0.86f) / 0.09f)

            ring[i] = rk
            w[i] = smooth((dist - 0.10f) / 0.26f) * rk

            // ¿El borde del icono coincide con el fondo liso / degradado?
            if (d in 0.70f..0.82f && al > 0.5f) {
                ringN++

                if (dist < 0.10f) ringMatch++
            }

            if (d < 0.80f && al > 0.5f) {
                lums.add(
                    (
                        0.299f * Color.red(p) +
                            0.587f * Color.green(p) +
                            0.114f * Color.blue(p)
                        ) / 255f
                )
            }
        }

        // Solo es "dibujo completo" (juegos, mapas...) si el borde NO es un
        // fondo liso. Los iconos claros con dibujo encima (Photos, Safari,
        // Calculator...) siguen el camino normal de dibujo sobre fondo
        val fullArt = ringN > 0 && ringMatch.toFloat() / ringN < 0.45f

        lums.sort()

        val medL = if (lums.isEmpty()) 0.5f else lums[lums.size / 2]

        for (i in px.indices) {
            val p = px[i]
            val al = (p ushr 24) / 255f

            if (al <= 0f) continue

            val l = (
                0.299f * Color.red(p) +
                    0.587f * Color.green(p) +
                    0.114f * Color.blue(p)
                ) / 255f

            val k: Float
            val oa: Float

            if (fullArt) {
                // Monocromo por contraste con el tono medio del icono: se
                // ven los detalles, no un bloque blanco
                val m = smooth((abs(l - medL) - 0.03f) / 0.28f)

                k = 0.96f + 0.04f * l
                oa = al * ring[i] * (0.14f + 0.86f * minOf(1f, m * 1.2f))
            } else {
                // Blanco casi puro y opaco, como en iOS: sin atenuar por tono
                k = 0.96f + 0.04f * l
                oa = al * minOf(1f, w[i] * 1.25f)
            }

            val c = (k * 255f).toInt().coerceIn(0, 255)

            px[i] = Color.argb(
                (oa.coerceIn(0f, 1f) * 255f).toInt(),
                c, c, c
            )
        }

        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)

        out.setPixels(px, 0, n, 0, 0, n, n)

        return out
    }

    // Sombra de apoyo del dibujo: lo separa del cristal y le da el contraste
    // que tiene en iOS (negro suave, desplazado hacia abajo)
    private val glyphShadow = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(
            ColorMatrix().apply { setScale(0f, 0f, 0f, 0.30f) }
        )
    }

    fun drawGlyph(c: Canvas, bmp: Bitmap, r: android.graphics.RectF, paint: Paint) {
        val h = r.height()
        val a = paint.alpha

        glyphShadow.alpha = a

        val r1 = android.graphics.RectF(r)

        r1.offset(0f, h * 0.012f)
        c.drawBitmap(bmp, null, r1, glyphShadow)

        glyphShadow.alpha = (a * 0.6f).toInt()

        val r2 = android.graphics.RectF(r)

        r2.offset(0f, h * 0.028f)
        c.drawBitmap(bmp, null, r2, glyphShadow)

        c.drawBitmap(bmp, null, r, paint)
    }

    // Versión reducida de un icono para los minis de una carpeta: se baja
    // por mitades para que los trazos finos no se pierdan ni se piquen
    private val miniCache = WeakHashMap<Bitmap, HashMap<Int, Bitmap>>()

    fun mini(src: Bitmap, targetPx: Float): Bitmap {
        val target = ((targetPx / 8f).toInt() + 1) * 8

        if (target <= 0 || src.width <= target + target / 2) return src

        val perSrc = miniCache.getOrPut(src) { HashMap() }

        perSrc[target]?.let { if (!it.isRecycled) return it }

        if (perSrc.size > 3) perSrc.clear()

        var cur = src

        try {
            while (cur.width / 2 >= target) {
                val next = Bitmap.createScaledBitmap(
                    cur, cur.width / 2, cur.height / 2, true
                )

                if (cur !== src) cur.recycle()

                cur = next
            }

            if (cur.width != target) {
                val next = Bitmap.createScaledBitmap(cur, target, target, true)

                if (cur !== src) cur.recycle()

                cur = next
            }
        } catch (e: Throwable) {
            return src
        }

        perSrc[target] = cur

        return cur
    }

    // ───────────── Widgets ─────────────

    /**
     * Fondo de un widget en estilo Clear: Liquid Glass (refracta el fondo de
     * pantalla) con un velo claro y el filo de luz. Va en el host, debajo del
     * contenido, que es lo único que pasa por el filtro blanco.
     */
    private class WidgetGlass(
        private val host: View
    ) : Drawable() {

        override fun draw(canvas: Canvas) {
            val home = home ?: return
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()

            if (w < 2f || h < 2f) return

            val radius = home.iconSize * WIDGET_RADIUS
            val path = widgetShape(w, h, radius)

            path.offset(b.left.toFloat(), b.top.toFloat())

            // Posición real del widget en el inicio (página y desplazamiento)
            val ox = host.left + host.translationX
            val oy = host.top + host.translationY

            val ok = home.drawGlass(
                canvas,
                b.left.toFloat(), b.top.toFloat(),
                b.left + w, b.top + h,
                radius,
                GLASS_KEY_CUSTOMIZE_CLEAR, GLASS_WALLPAPER, 0, path,
                true, ox, oy
            )

            widgetGlassOk = ok

            drawTile(canvas, path, b.left.toFloat(), b.top.toFloat(), w, h, ok, 1f)
        }

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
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
            if (host.background is WidgetGlass) host.background = null

            child?.setLayerType(View.LAYER_TYPE_NONE, null)
            return
        }

        if (host.background !is WidgetGlass) host.background = WidgetGlass(host)

        host.invalidate()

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

        if (opaque.size < ring.size / 2) {
            // Sin fondo propio: solo el dibujo, en blanco
            m.set(
                floatArrayOf(
                    0f, 0f, 0f, 0f, 255f,
                    0f, 0f, 0f, 0f, 255f,
                    0f, 0f, 0f, 0f, 255f,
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
                    0f, 0f, 0f, 0f, 255f,
                    0f, 0f, 0f, 0f, 255f,
                    0f, 0f, 0f, 0f, 255f,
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
    c: Canvas,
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
        c, squirclePath(left, top, size), left, top, size, size, glass, alpha
    )
}

// Cuadro de cristal plano (velo claro y filo de luz) para iconos que se
// dibujan sobre otro cristal o fuera de las páginas (carpeta abierta, App
// Library): así los bordes de las apps se ven definidos en estilo Clear
internal fun HomeView.drawClearIconTile(
    c: Canvas,
    left: Float,
    top: Float,
    size: Float
) {
    if (!clearIcons || size < 8f) return

    ClearStyle.drawTile(
        c, squirclePath(left, top, size), left, top, size, size, true, 1f
    )
}
