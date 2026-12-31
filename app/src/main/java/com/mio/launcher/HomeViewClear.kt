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
import android.view.ViewGroup
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Estilo Clear de iOS 26 (Customize > Clear):
 *  - Iconos: cuadro de cristal que deja ver el fondo, con el dibujo en blanco.
 *  - Widgets: el cristal se dibuja en WidgetLayer (igual que el de los iconos);
 *    aquí solo se pasa el contenido a blanco monocromo.
 */
internal object ClearStyle {

    // true mientras el estilo Clear está activo (lo fija HomeView)
    @Volatile var enabled = false

    // true = variante Clear Dark (cristal oscurecido)
    @Volatile var dark = false

    // Color de Tinted (0 = Clear sin color)
    @Volatile var tint = 0

    // Fondo de Tinted para iconos, carpetas y widgets
    @Volatile var tintBg = 0

    // Cuadro o placa de Tinted: fondo del color y filo del mismo tono
    fun drawTinted(
        c: Canvas,
        path: Path,
        w: Float,
        h: Float,
        alpha: Float
    ) {
        val k = alpha.coerceIn(0f, 1f)

        tileFill.shader = null
        tileFill.color = a(tintBg, k)
        c.drawPath(path, tileFill)
        tileFill.color = Color.BLACK

        tileStroke.shader = null
        tileStroke.color = a(0x59000000 or (tint and 0x00FFFFFF), k)
        tileStroke.strokeWidth = (minOf(w, h) * 0.014f).coerceAtLeast(1f)
        c.drawPath(path, tileStroke)
        tileStroke.color = Color.BLACK
    }

    /**
     * Dibujo de Tinted: la forma es la de Clear, pero cada zona conserva la
     * claridad del icono original, así se ven los detalles (pétalos, aros)
     * en tonos del mismo color en vez de una silueta plana.
     */
    fun tintedGlyph(colored: Bitmap, glyph: Bitmap, ink: Int): Bitmap {
        val w = glyph.width
        val h = glyph.height
        val g = IntArray(w * h)
        val s = IntArray(w * h)

        glyph.getPixels(g, 0, w, 0, 0, w, h)

        val src = if (colored.width == w && colored.height == h) colored
        else Bitmap.createScaledBitmap(colored, w, h, true)

        src.getPixels(s, 0, w, 0, 0, w, h)

        fun lum(p: Int): Float =
            (0.299f * Color.red(p) + 0.587f * Color.green(p) +
                0.114f * Color.blue(p)) / 255f

        var lo = 1f
        var hi = 0f

        for (i in g.indices) {
            if ((g[i] ushr 24) < 140) continue

            val l = lum(s[i])
            if (l < lo) lo = l
            if (l > hi) hi = l
        }

        val range = hi - lo

        for (i in g.indices) {
            val al = g[i] ushr 24

            if (al == 0) continue

            // Dibujo de un solo tono: color pleno
            val k = if (range < 0.15f) 1f
            else 0.55f + 0.45f * ((lum(s[i]) - lo) / range).coerceIn(0f, 1f)

            g[i] = Color.argb(
                (al * 1.25f).toInt().coerceAtMost(255),
                (Color.red(ink) * k).toInt(),
                (Color.green(ink) * k).toInt(),
                (Color.blue(ink) * k).toInt()
            )
        }

        return Bitmap.createBitmap(g, w, h, Bitmap.Config.ARGB_8888)
    }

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
        alpha: Float,
        veil: Float = 1f
    ) {
        val k = alpha.coerceIn(0f, 1f)
        val kv = k * veil

        if (tint != 0) {
            drawTinted(c, path, w, h, k)
            return
        }

        tileFill.shader = LinearGradient(
            0f, top, 0f, top + h,
            if (dark) {
                intArrayOf(a(0x59000000, k), a(0x73000000, k))
            } else if (realGlass) {
                intArrayOf(a(0x30FFFFFF, kv), a(0x1AFFFFFF, kv))
            } else {
                intArrayOf(a(0x59FFFFFF, kv), a(0x33FFFFFF, kv))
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

    // Placa de widget como en iOS: cristal ahumado, casi transparente (el
    // fondo se sigue viendo con su color) y filo de luz solo en las esquinas
    // de arriba-izquierda y abajo-derecha
    fun drawWidgetPlate(
        c: Canvas,
        path: Path,
        left: Float,
        top: Float,
        w: Float,
        h: Float,
        realGlass: Boolean
    ) {
        if (tint != 0) {
            drawTinted(c, path, w, h, 1f)
            return
        }

        // Sin cristal real hace falta el velo claro de siempre
        if (!realGlass) {
            drawTile(c, path, left, top, w, h, false, 1f, 1.7f)
            return
        }

        tileFill.shader = LinearGradient(
            0f, top, 0f, top + h,
            if (dark) intArrayOf(0x66000000, 0x80000000.toInt())
            else intArrayOf(0x1A000000, 0x26000000),
            null,
            Shader.TileMode.CLAMP
        )

        c.drawPath(path, tileFill)
        tileFill.shader = null

        // El recorte deja solo la mitad interior del trazo: filo fino y limpio
        tileStroke.strokeWidth = (minOf(w, h) * 0.016f).coerceAtLeast(2f)
        tileStroke.shader = LinearGradient(
            left, top, left + w, top + h,
            intArrayOf(
                0x99FFFFFF.toInt(), 0x1FFFFFFF, 0x14FFFFFF, 0x66FFFFFF
            ),
            floatArrayOf(0f, 0.32f, 0.70f, 1f),
            Shader.TileMode.CLAMP
        )

        c.save()
        c.clipPath(path)
        c.drawPath(path, tileStroke)
        c.restore()
        tileStroke.shader = null
    }

    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x59000000
    }

    fun drawVeil(c: Canvas, path: Path) {
        c.drawPath(path, veilPaint)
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

        // Color principal del dibujo (mediana): lo que se aparta de él son los
        // trazos interiores (líneas, pétalos, sobre del correo...) y esos se
        // dejan más transparentes para que se lean sobre el cuerpo blanco
        val gr = ArrayList<Int>()
        val gg = ArrayList<Int>()
        val gb = ArrayList<Int>()

        for (i in px.indices) {
            if (w[i] > 0.6f && ring[i] > 0.5f && (px[i] ushr 24) > 200) {
                gr.add(Color.red(px[i]))
                gg.add(Color.green(px[i]))
                gb.add(Color.blue(px[i]))
            }
        }

        gr.sort()
        gg.sort()
        gb.sort()

        val g0r = if (gr.isEmpty()) 1f else gr[gr.size / 2] / 255f
        val g0g = if (gg.isEmpty()) 1f else gg[gg.size / 2] / 255f
        val g0b = if (gb.isEmpty()) 1f else gb[gb.size / 2] / 255f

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
                val m = smooth((abs(l - medL) - 0.02f) / 0.22f)

                k = 0.96f + 0.04f * l
                oa = al * ring[i] * (0.10f + 0.90f * minOf(1f, m * 1.3f))
            } else {
                // Blanco casi puro y opaco, como en iOS; los trazos interiores
                // (distintos del color principal) quedan más transparentes y
                // así no se funden con el cuerpo del dibujo
                val dr = Color.red(p) / 255f - g0r
                val dg = Color.green(p) / 255f - g0g
                val db = Color.blue(p) / 255f - g0b

                val dd = Math.sqrt((dr * dr + dg * dg + db * db).toDouble()).toFloat()
                val detail = smooth(dd / 0.24f)

                k = 0.96f + 0.04f * l
                oa = al * minOf(1f, w[i] * 1.25f) * (1f - 0.62f * detail)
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

    // El estilo de los widgets reales está en ClearWidgets.kt
    fun restyleNow(host: ViewGroup) {
        if (enabled) ClearWidgets.apply(host, true)
    }

    fun applyWidget(host: ViewGroup) {
        ClearWidgets.apply(host, enabled)
    }

    // Reaplica varias veces: el contenido del widget tarda en estar listo
    fun scheduleWidget(host: ViewGroup) {
        host.post { applyWidget(host) }
        host.postDelayed({ applyWidget(host) }, 250L)
        host.postDelayed({ applyWidget(host) }, 1200L)
        host.postDelayed({ applyWidget(host) }, 3500L)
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
