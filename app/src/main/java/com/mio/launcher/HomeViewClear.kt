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
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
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

        tileFill.shader = LinearGradient(
            0f, top, 0f, top + h,
            if (realGlass) {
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
        // Sin cristal real hace falta el velo claro de siempre
        if (!realGlass) {
            drawTile(c, path, left, top, w, h, false, 1f, 1.7f)
            return
        }

        tileFill.shader = LinearGradient(
            0f, top, 0f, top + h,
            intArrayOf(0x1A000000, 0x26000000),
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

    private fun lum(p: Int): Float =
        (0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)) / 255f

    /**
     * Pone o quita el estilo Clear de un widget real. El filtro va en el
     * contenido (primer hijo), no en el host, para que el cristal de fondo
     * y el filo del host no pasen por él.
     */
    // Contenido del widget en blanco: lo que se aparta del color del fondo
    // del widget (por COLOR, no solo por luminosidad) se queda como dibujo;
    // así no desaparecen textos o iconos de color con la misma luminosidad
    // que el fondo
    private const val WIDGET_AGSL = """
        uniform shader content;
        uniform float3 bgCol;
        uniform float hasBg;
        uniform float R;
        uniform float2 size;

        float3 unp(float2 q, float3 bg) {
            half4 s = content.eval(q);
            float a = float(s.a);

            if (a < 0.003) return bg;

            return float3(s.rgb) / a;
        }

        half4 main(float2 p) {
            half4 c = content.eval(p);
            float a = float(c.a);

            if (a < 0.003) return half4(0.0);

            float3 u = float3(c.rgb) / a;

            float3 bg = bgCol;
            float hb = hasBg;

            // Respaldo: si la medición del fondo falló (el widget aún cargaba)
            // antes TODO lo dibujado se volvía blanco y el widget quedaba como
            // un bloque blanco. Ahora el fondo se lee aquí mismo, de 4 puntos
            // junto a los bordes: si son opacos y del mismo color, ese es el
            // fondo del widget
            if (hb < 0.5) {
                float ins = R * 0.9;

                half4 s0 = content.eval(float2(size.x * 0.5, ins));
                half4 s1 = content.eval(float2(size.x * 0.5, size.y - ins));
                half4 s2 = content.eval(float2(ins, size.y * 0.5));
                half4 s3 = content.eval(float2(size.x - ins, size.y * 0.5));

                float a0 = float(s0.a);
                float a1 = float(s1.a);
                float a2 = float(s2.a);
                float a3 = float(s3.a);

                if (min(min(a0, a1), min(a2, a3)) > 0.8) {
                    float3 c0 = float3(s0.rgb) / a0;
                    float3 c1 = float3(s1.rgb) / a1;
                    float3 c2 = float3(s2.rgb) / a2;
                    float3 c3 = float3(s3.rgb) / a3;
                    float3 m = (c0 + c1 + c2 + c3) / 4.0;

                    float dev = max(
                        max(distance(c0, m), distance(c1, m)),
                        max(distance(c2, m), distance(c3, m))
                    );

                    if (dev < 0.12) {
                        bg = m;
                        hb = 1.0;
                    }
                }
            }

            float k = 1.0;

            if (hb > 0.5) {
                float e = R * 0.7071;
                float3 avg = (
                    unp(p + float2(R, 0.0), bg) + unp(p - float2(R, 0.0), bg) +
                    unp(p + float2(0.0, R), bg) + unp(p - float2(0.0, R), bg) +
                    unp(p + float2(e, e), bg) + unp(p - float2(e, e), bg) +
                    unp(p + float2(e, -e), bg) + unp(p + float2(-e, e), bg)
                ) / 8.0;

                // Se aparta del fondo del widget Y de lo que tiene alrededor:
                // paneles grandes (gráficas...) quedan transparentes y solo
                // se ven sus marcas, textos e iconos
                float d1 = distance(u, bg);
                float d2 = distance(u, avg);

                k = smoothstep(0.07, 0.26, d1) * smoothstep(0.03, 0.14, d2);
            }

            float oa = clamp(a * k * 1.15, 0.0, 1.0);

            return half4(half3(oa), half(oa));
        }
    """

    // Último estilo aplicado a cada widget (por identidad del contenido: no
    // se guarda la vista, para no retener el widget en memoria)
    private class Applied(
        val childId: Int,
        val has: Boolean,
        val r: Float,
        val g: Float,
        val b: Float,
        val w: Int,
        val h: Int
    )

    private val applied = WeakHashMap<ViewGroup, Applied>()

    // PRUEBA: false = los widgets se ven con sus colores, sin el filtro Clear
    private const val WIDGET_FILTER = false

    private fun buildEffect(
        a: Applied,
        w: Int,
        h: Int,
        density: Float
    ): RenderEffect {
        val rs = RuntimeShader(WIDGET_AGSL)

        rs.setFloatUniform("bgCol", a.r, a.g, a.b)
        rs.setFloatUniform("hasBg", if (a.has) 1f else 0f)
        rs.setFloatUniform("size", w.toFloat(), h.toFloat())
        rs.setFloatUniform("R", density * 5f)

        return RenderEffect.createRuntimeShaderEffect(rs, "content")
    }

    /**
     * Cuando el proveedor actualiza el widget, Android cambia el contenido
     * por una vista NUEVA que no lleva el estilo Clear: se veía con sus
     * colores hasta que pasaba la comprobación retrasada. Aquí se le pone
     * al instante el último estilo conocido de ese widget.
     */
    fun restyleNow(host: ViewGroup) {
        if (!WIDGET_FILTER || !enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

        val old = applied[host] ?: return
        val child = host.getChildAt(0) ?: return
        val id = System.identityHashCode(child)

        if (id == old.childId) return

        val w = if (child.width > 0) child.width else host.width
        val h = if (child.height > 0) child.height else host.height

        if (w <= 0 || h <= 0) return

        try {
            child.setRenderEffect(
                buildEffect(old, w, h, child.resources.displayMetrics.density)
            )

            applied[host] = Applied(id, old.has, old.r, old.g, old.b, w, h)
        } catch (e: Throwable) {
            // La comprobación retrasada lo vuelve a intentar
        }
    }

    fun applyWidget(host: ViewGroup) {
        val child = host.getChildAt(0)

        if (!enabled || !WIDGET_FILTER) {
            applied.remove(host)

            child?.setLayerType(View.LAYER_TYPE_NONE, null)

            if (Build.VERSION_CODES.S <= Build.VERSION.SDK_INT) {
                child?.setRenderEffect(null)
            }

            return
        }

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

        // Solo el centro de cada lado: en las esquinas redondeadas del widget
        // no hay fondo y hacían creer que el widget no tenía fondo propio
        for (i in (n * 3 / 10)..(n * 7 / 10)) {
            ring.add(bmp.getPixel(i, 2))
            ring.add(bmp.getPixel(i, n - 3))
            ring.add(bmp.getPixel(2, i))
            ring.add(bmp.getPixel(n - 3, i))
        }

        bmp.recycle()

        // Cuenta como fondo propio aunque sea translúcido (muchos widgets
        // llevan un fondo con transparencia); con >200 se tomaba por "sin
        // fondo" y el fondo se pintaba de blanco encima del cristal
        val opaque = ring.filter { (it ushr 24) > 24 }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                val has = opaque.size >= ring.size / 2

                var r = 0f
                var g = 0f
                var b = 0f

                if (has) {
                    val rr = opaque.map { Color.red(it) }.sorted()
                    val gg = opaque.map { Color.green(it) }.sorted()
                    val bb = opaque.map { Color.blue(it) }.sorted()
                    val mid = opaque.size / 2

                    r = rr[mid] / 255f
                    g = gg[mid] / 255f
                    b = bb[mid] / 255f
                }

                val id = System.identityHashCode(child)
                val old = applied[host]

                // Mismo contenido, mismo fondo y mismo tamaño: no se vuelve a
                // crear el efecto (rehacerlo cada vez hacía parpadear el
                // widget y le quitaba fluidez)
                if (
                    old != null &&
                    old.childId == id &&
                    old.has == has &&
                    old.w == w &&
                    old.h == h &&
                    abs(old.r - r) < 0.02f &&
                    abs(old.g - g) < 0.02f &&
                    abs(old.b - b) < 0.02f
                ) {
                    return
                }

                val now = Applied(id, has, r, g, b, w, h)

                child.setLayerType(View.LAYER_TYPE_NONE, null)
                child.setRenderEffect(
                    buildEffect(now, w, h, child.resources.displayMetrics.density)
                )

                applied[host] = now

                return
            } catch (e: Throwable) {
                // Sigue con el filtro de color de siempre
            }
        }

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
            val g = 3.6f * s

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
