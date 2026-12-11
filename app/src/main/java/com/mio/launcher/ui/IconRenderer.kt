package com.mio.launcher.ui

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import kotlin.math.sign

object IconRenderer {

    /** Forma "squircle" de iOS (superelipse). Con n = 5 coincide con la silueta de iOS. */
    fun buildSquircle(size: Float, n: Double = 5.0): Path {
        val path = Path()
        val half = size / 2f
        val steps = 360
        for (i in 0 until steps) {
            val t = 2.0 * Math.PI * i / steps
            val ct = Math.cos(t)
            val st = Math.sin(t)
            val x = sign(ct) * absPow(ct, 2.0 / n)
            val y = sign(st) * absPow(st, 2.0 / n)
            val px = (half + x * half).toFloat()
            val py = (half + y * half).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        return path
    }

    private fun absPow(v: Double, exp: Double): Double =
        Math.pow(Math.abs(v), exp)

    /**
     * Devuelve el color de fondo que hace falta detrás del icono,
     * o null si ya llena la forma.
     */
    fun backingColor(px: IntArray): Int? {
        val counts = IntArray(4096)
        val sumR = LongArray(4096)
        val sumG = LongArray(4096)
        val sumB = LongArray(4096)
        var opaque = 0
        var lumSum = 0.0
        for (c in px) {
            if ((c ushr 24) < 200) continue
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val k = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
            counts[k]++
            sumR[k] += r.toLong()
            sumG[k] += g.toLong()
            sumB[k] += b.toLong()
            lumSum += 0.299 * r + 0.587 * g + 0.114 * b
            opaque++
        }
        if (opaque == 0) return 0xFFF2F2F7.toInt()
        val frac = opaque.toFloat() / px.size
        if (frac >= 0.97f) return null                  // ya llena toda la forma
        if (frac >= 0.60f) {
            // tiene fondo propio: extenderlo con su color dominante
            var best = 0
            for (k in counts.indices) if (counts[k] > counts[best]) best = k
            val n = counts[best].toLong()
            return Color.rgb(
                (sumR[best] / n).toInt(),
                (sumG[best] / n).toInt(),
                (sumB[best] / n).toInt()
            )
        }
        // solo un símbolo sobre transparente: fondo con buen contraste
        val avgLum = lumSum / opaque
        return if (avgLum > 150.0) 0xFF1C1C1E.toInt() else 0xFFF2F2F7.toInt()
    }

    // ───────────── Máscara universal ─────────────

    private class Box(
        val l: Int,
        val t: Int,
        val r: Int,
        val b: Int,
        val solid: Float
    )

    /** Caja que ocupa la parte opaca del icono y cuánto la llena. */
    private fun contentBox(px: IntArray, s: Int): Box? {
        var l = s
        var t = s
        var r = -1
        var b = -1
        var n = 0

        for (y in 0 until s) {
            val row = y * s

            for (x in 0 until s) {
                if ((px[row + x] ushr 24) < 200) continue

                n++

                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > b) b = y
            }
        }

        if (r < 0) return null

        val area = (r - l + 1).toLong() * (b - t + 1)

        return Box(l, t, r, b, n.toFloat() / area)
    }

    /** Color medio de una franja de píxeles a cierta profundidad del borde. */
    private fun bandColor(
        px: IntArray,
        s: Int,
        left: Float,
        top: Float,
        side: Float,
        depth: Float
    ): IntArray? {
        var sr = 0L
        var sg = 0L
        var sb = 0L
        var cnt = 0

        val d = depth * side

        for (edge in 0..3) {
            for (i in 0 until 12) {
                // Solo el tramo central de cada lado (sin esquinas)
                val u = (0.3f + 0.4f * i / 11f) * side

                val x: Float
                val y: Float

                when (edge) {
                    0 -> { x = left + u; y = top + d }
                    1 -> { x = left + u; y = top + side - 1f - d }
                    2 -> { x = left + d; y = top + u }
                    else -> { x = left + side - 1f - d; y = top + u }
                }

                val xi = x.toInt()
                val yi = y.toInt()

                if (xi !in 0 until s || yi !in 0 until s) continue

                val c = px[yi * s + xi]

                if ((c ushr 24) < 200) continue

                sr += (c shr 16) and 0xFF
                sg += (c shr 8) and 0xFF
                sb += c and 0xFF
                cnt++
            }
        }

        if (cnt < 8) return null

        return intArrayOf(
            (sr / cnt).toInt(),
            (sg / cnt).toInt(),
            (sb / cnt).toInt()
        )
    }

    /**
     * Zona cuadrada del dibujo que debe llenar la forma, o null si el
     * icono ya la llena. Los iconos que traen su propia silueta (tarjeta
     * redondeada o círculo dentro de un lienzo mayor) se recortan a su
     * contenido para que ocupen toda la máscara, sin deformarse.
     */
    private fun cropSquare(px: IntArray, s: Int): RectF? {
        val box = contentBox(px, s) ?: return null

        val bw = box.r - box.l + 1
        val bh = box.b - box.t + 1

        // Ya ocupa todo el lienzo
        if (bw >= s * 0.97f && bh >= s * 0.97f) return null

        // Solo un símbolo suelto sobre transparente: no se amplía
        if (box.solid < 0.74f) return null

        // Demasiado pequeño para ser un icono con silueta propia
        if (maxOf(bw, bh) < s * 0.45f) return null

        val side = maxOf(bw, bh).toFloat()
        val cx = (box.l + box.r + 1) / 2f
        val cy = (box.t + box.b + 1) / 2f

        val left = cx - side / 2f
        val top = cy - side / 2f

        // ¿Hay un borde o aro de otro color pegado al contorno? Se compara
        // cada franja exterior con el color del interior y se recorta hasta
        // donde llega el aro
        val ref = bandColor(px, s, left, top, side, 0.13f)

        var trim = 0.03f

        if (ref != null) {
            var d = 0.01f

            while (d <= 0.11f) {
                val band = bandColor(px, s, left, top, side, d)

                if (band != null) {
                    val dr = band[0] - ref[0]
                    val dg = band[1] - ref[1]
                    val db = band[2] - ref[2]

                    val dist = Math.sqrt((dr * dr + dg * dg + db * db).toDouble())

                    if (dist > 40.0) trim = d + 0.02f
                }

                d += 0.01f
            }
        }

        if (trim > 0.12f) trim = 0.12f

        val k = side * (1f - trim * 2f)

        return RectF(cx - k / 2f, cy - k / 2f, cx + k / 2f, cy + k / 2f)
    }

    /**
     * Rellena lo que queda fuera de la silueta propia del icono (las
     * esquinas redondeadas) con el color del borde más cercano, en vez de
     * un color de fondo cualquiera.
     */
    private fun fillOutside(px: IntArray, s: Int) {
        val src = px.copyOf()
        val c = (s - 1) / 2f

        for (y in 0 until s) {
            for (x in 0 until s) {
                if ((src[y * s + x] ushr 24) >= 250) continue

                val dx = c - x
                val dy = c - y
                val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()

                if (len < 1f) continue

                val ux = dx / len
                val uy = dy / len

                var found = 0
                var hit = false
                var step = 1

                while (step < s) {
                    val xi = Math.round(x + ux * step)
                    val yi = Math.round(y + uy * step)

                    if (xi !in 0 until s || yi !in 0 until s) break

                    if ((src[yi * s + xi] ushr 24) >= 250) {
                        // unos píxeles más adentro, para no tomar el borde suavizado
                        val xj = Math.round(x + ux * (step + 3))
                        val yj = Math.round(y + uy * (step + 3))

                        val pick = if (
                            xj in 0 until s &&
                            yj in 0 until s &&
                            (src[yj * s + xj] ushr 24) >= 250
                        ) {
                            src[yj * s + xj]
                        } else {
                            src[yi * s + xi]
                        }

                        found = pick
                        hit = true
                        break
                    }

                    step++
                }

                if (hit) px[y * s + x] = found or (0xFF shl 24)
            }
        }
    }

    // ───────────── Luz en las esquinas (iOS 26) ─────────────
    //
    // Medido sobre un icono real de iOS: el filo es una línea nítida de
    // ~1,5 % del tamaño que cae rápido hacia dentro, y su intensidad depende
    // de la dirección del borde: arriba-izquierda ~85 %, lados izquierdo y
    // superior ~57 %, abajo-derecha ~59 %, lados derecho e inferior ~20 %
    // y esquinas arriba-derecha / abajo-izquierda ~20 %.

    // Ajuste rápido de la luz del borde (1f = igual que iOS; 0.6f más tenue)
    private const val CORNER_RIM_STRENGTH = 1f

    private const val RIM_STOPS = 90

    // Profundidad visible de cada franja (fracción del tamaño), de la más
    // fina a la más ancha, y la luz que debe tener cada una al sumarse
    private val rimBandDepth = floatArrayOf(0.0060f, 0.0090f, 0.0120f, 0.0155f)
    private val rimBandTarget = floatArrayOf(1.00f, 0.70f, 0.40f, 0.16f)

    /** Intensidad del filo según el ángulo (0 = derecha, sentido horario). */
    private fun rimIntensity(phi: Double): Float {
        val s = (Math.cos(phi) + Math.sin(phi)) / Math.sqrt(2.0)
        val tl = Math.max(0.0, -s) // hacia arriba-izquierda
        val br = Math.max(0.0, s)  // hacia abajo-derecha
        return (0.19 + 0.66 * Math.pow(tl, 1.6) + 0.40 * Math.pow(br, 6.0)).toFloat()
    }

    private fun buildRimAlpha(): Array<FloatArray> {
        val n = rimBandTarget.size
        val out = Array(n) { FloatArray(RIM_STOPS + 1) }

        for (i in 0..RIM_STOPS) {
            val phi = 2.0 * Math.PI * (i % RIM_STOPS) / RIM_STOPS
            val peak = (rimIntensity(phi) * CORNER_RIM_STRENGTH).coerceIn(0f, 0.98f)
            val comp = FloatArray(n) { rimBandTarget[it] * peak }

            // Alfa de cada capa para que, apiladas, den justo la luz objetivo
            for (k in n - 1 downTo 0) {
                out[k][i] = if (k == n - 1) {
                    comp[k]
                } else {
                    1f - (1f - comp[k]) / (1f - comp[k + 1])
                }
            }
        }

        return out
    }

    private val rimAlpha: Array<FloatArray> = buildRimAlpha()

    /**
     * Color de la luz del borde: el color medio del contorno del icono,
     * muy aclarado. Así el filo es casi blanco con un matiz del propio
     * icono y no un blanco puro que se ve añadido.
     */
    private fun rimTint(bmp: Bitmap, path: Path, s: Int): Int {
        val pm = PathMeasure(path, true)
        val len = pm.length
        if (len <= 0f) return 0xFFFFFFFF.toInt()

        val pos = FloatArray(2)
        val half = s / 2f
        var sr = 0L
        var sg = 0L
        var sb = 0L
        var n = 0
        val count = 64

        for (i in 0 until count) {
            pm.getPosTan(len * i / count, pos, null)

            // un poco hacia dentro para no leer el borde suavizado
            val x = (pos[0] + (half - pos[0]) * 0.07f).toInt().coerceIn(0, s - 1)
            val y = (pos[1] + (half - pos[1]) * 0.07f).toInt().coerceIn(0, s - 1)

            val px = bmp.getPixel(x, y)
            if (Color.alpha(px) < 200) continue

            sr += Color.red(px)
            sg += Color.green(px)
            sb += Color.blue(px)
            n++
        }

        if (n == 0) return 0xFFFFFFFF.toInt()

        val k = 0.80f // cuánto se acerca al blanco
        val r = (sr / n + (255 - sr / n) * k).toInt().coerceIn(0, 255)
        val g = (sg / n + (255 - sg / n) * k).toInt().coerceIn(0, 255)
        val b = (sb / n + (255 - sb / n) * k).toInt().coerceIn(0, 255)

        return Color.rgb(r, g, b)
    }

    /**
     * Luz de cristal estilo iOS, solo en el borde: un filo nítido que cae
     * rápido hacia dentro, más fuerte arriba-izquierda y abajo-derecha.
     * No ilumina el interior del icono. [path] ya está colocado en el
     * lienzo; [left]/[top]/[size] son su caja; [tint] es el color de la luz.
     */
    fun cornerLight(
        c: Canvas,
        path: Path,
        left: Float,
        top: Float,
        size: Float,
        tint: Int = 0xFFFFFFFF.toInt()
    ) {
        val rgb = tint and 0x00FFFFFF
        val cx = left + size / 2f
        val cy = top + size / 2f

        // Pincel propio: los iconos también se dibujan desde otro hilo
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        c.save()
        c.clipPath(path)

        // De la franja más ancha a la más fina. El recorte deja ver solo la
        // mitad interior del trazo, justo en el borde.
        for (k in rimBandDepth.indices.reversed()) {
            val al = rimAlpha[k]

            val cols = IntArray(al.size) {
                ((al[it] * 255f).toInt().coerceIn(0, 255) shl 24) or rgb
            }

            rimPaint.strokeWidth = size * rimBandDepth[k] * 2f
            rimPaint.shader = SweepGradient(cx, cy, cols, null)

            c.drawPath(path, rimPaint)
        }

        c.restore()
    }

    // ───────────── Profundidad 3D ─────────────

    private val depthPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val shadowBlurPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val shadowDrawPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x2E000000
    }

    /**
     * Sombra suave del dibujo sobre el fondo: el símbolo parece flotar
     * por encima de la base del icono.
     */
    private fun dropShadow(c: Canvas, src: Bitmap, s: Int) {
        shadowBlurPaint.maskFilter = BlurMaskFilter(
            s * 0.04f,
            BlurMaskFilter.Blur.NORMAL
        )

        val off = IntArray(2)
        val alpha = src.extractAlpha(shadowBlurPaint, off)

        c.drawBitmap(
            alpha,
            off[0].toFloat(),
            off[1].toFloat() + s * 0.028f,
            shadowDrawPaint
        )

        alpha.recycle()
    }

    /**
     * Volumen de cristal: solo aclara, nunca oscurece. Una luz muy leve
     * desde arriba. La luz del borde (cornerLight) se dibuja después.
     */
    private fun depthShading(c: Canvas, path: Path, size: Float) {
        c.save()
        c.clipPath(path)

        depthPaint.shader = LinearGradient(
            0f,
            0f,
            0f,
            size * 0.55f,
            0x10FFFFFF,
            0x00FFFFFF,
            Shader.TileMode.CLAMP
        )

        c.drawRect(0f, 0f, size, size * 0.55f, depthPaint)

        depthPaint.shader = null

        c.restore()
    }

    // ───────────── Modo oscuro (Customize > Dark) ─────────────
    //
    // Solo cambia el fondo del icono: pasa a ser casi negro. El dibujo se
    // queda con sus colores; únicamente el dibujo blanco o gris (que en el
    // icono original iba sobre un fondo de color) toma ese color del fondo.

    private const val DARK_TOP = 0xFF1B1B1D.toInt()
    private const val DARK_BOTTOM = 0xFF0B0B0C.toInt()

    private fun mixf(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun smooth(x: Float): Float {
        val v = x.coerceIn(0f, 1f)
        return v * v * (3f - 2f * v)
    }

    private fun darkBgColor(t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val r = mixf(Color.red(DARK_TOP).toFloat(), Color.red(DARK_BOTTOM).toFloat(), k)
        val g = mixf(Color.green(DARK_TOP).toFloat(), Color.green(DARK_BOTTOM).toFloat(), k)
        val b = mixf(Color.blue(DARK_TOP).toFloat(), Color.blue(DARK_BOTTOM).toFloat(), k)
        return Color.rgb(r.toInt(), g.toInt(), b.toInt())
    }

    /** Color del dibujo recoloreado (r, g, b en 0..1 y si el fondo era claro). */
    private fun accentFromBg(r: Float, g: Float, b: Float): FloatArray {
        val l = 0.299f * r + 0.587f * g + 0.114f * b

        return if (l > 0.85f) {
            floatArrayOf(0.92f, 0.92f, 0.94f, 1f)
        } else {
            floatArrayOf(
                mixf(r, 1f, 0.45f),
                mixf(g, 1f, 0.45f),
                mixf(b, 1f, 0.45f),
                if (l > 0.6f) 1f else 0f
            )
        }
    }

    /** Color medio (aclarado) del fondo original dibujado en [bmp]. */
    private fun accentOf(bmp: Bitmap, s: Int): FloatArray {
        var sr = 0L
        var sg = 0L
        var sb = 0L
        var n = 0
        val step = maxOf(1, s / 24)

        var y = 0
        while (y < s) {
            var x = 0
            while (x < s) {
                val c = bmp.getPixel(x, y)

                if (Color.alpha(c) >= 200) {
                    sr += Color.red(c)
                    sg += Color.green(c)
                    sb += Color.blue(c)
                    n++
                }

                x += step
            }

            y += step
        }

        if (n == 0) return floatArrayOf(0.92f, 0.92f, 0.94f, 1f)

        return accentFromBg(sr / n / 255f, sg / n / 255f, sb / n / 255f)
    }

    /** Fracción de píxeles casi opacos. */
    private fun opaqueFraction(bmp: Bitmap, s: Int): Float {
        val px = IntArray(s * s)
        bmp.getPixels(px, 0, s, 0, 0, s, s)

        var n = 0
        for (c in px) if ((c ushr 24) >= 200) n++

        return n.toFloat() / px.size
    }

    /**
     * Color de un píxel del dibujo en modo oscuro: lo colorido se queda
     * como está y lo blanco/gris toma el color de acento. Devuelve r, g, b
     * en 0..1.
     */
    private fun darkGlyph(
        r: Float,
        g: Float,
        b: Float,
        acc: FloatArray,
        out: FloatArray
    ) {
        val mx = maxOf(r, maxOf(g, b))
        val mn = minOf(r, minOf(g, b))
        val sat = if (mx > 0.001f) (mx - mn) / mx else 0f
        val l = 0.299f * r + 0.587f * g + 0.114f * b

        val rec = 1f - smooth((sat - 0.22f) / 0.4f)

        // Sobre un fondo claro el dibujo era oscuro: se aclara
        val t = if (acc[3] > 0.5f) 1f - l else l
        val k = 0.82f + 0.18f * t

        out[0] = mixf(r, acc[0] * k, rec)
        out[1] = mixf(g, acc[1] * k, rec)
        out[2] = mixf(b, acc[2] * k, rec)
    }

    /** Recolorea la capa del primer plano (dibujo sobre transparente). */
    private fun darkForeground(layer: Bitmap, s: Int, acc: FloatArray) {
        val px = IntArray(s * s)
        layer.getPixels(px, 0, s, 0, 0, s, s)

        val o = FloatArray(3)

        for (i in px.indices) {
            val p = px[i]
            val a = p ushr 24

            if (a == 0) continue

            darkGlyph(
                Color.red(p) / 255f,
                Color.green(p) / 255f,
                Color.blue(p) / 255f,
                acc,
                o
            )

            px[i] = (a shl 24) or
                ((o[0] * 255f).toInt().coerceIn(0, 255) shl 16) or
                ((o[1] * 255f).toInt().coerceIn(0, 255) shl 8) or
                (o[2] * 255f).toInt().coerceIn(0, 255)
        }

        layer.setPixels(px, 0, s, 0, 0, s, s)
    }

    /**
     * Para iconos sin capas (o con un primer plano que ya trae su fondo):
     * separa fondo y dibujo por la distancia al color del borde y pone el
     * fondo oscuro.
     */
    private fun darkRecolorFull(src: Bitmap, s: Int): Bitmap {
        val px = IntArray(s * s)
        src.getPixels(px, 0, s, 0, 0, s, s)

        val fx = floatArrayOf(0.10f, 0.5f, 0.90f, 0.08f, 0.92f, 0.10f, 0.5f, 0.90f)
        val fy = floatArrayOf(0.10f, 0.08f, 0.10f, 0.5f, 0.5f, 0.90f, 0.92f, 0.90f)

        // Color del borde en 8 puntos (null si es transparente)
        val sm = arrayOfNulls<FloatArray>(fx.size)

        for (k in fx.indices) {
            val p = px[(fy[k] * (s - 1)).toInt() * s + (fx[k] * (s - 1)).toInt()]

            if ((p ushr 24) > 200) {
                sm[k] = floatArrayOf(
                    Color.red(p) / 255f,
                    Color.green(p) / 255f,
                    Color.blue(p) / 255f
                )
            }
        }

        // Color del fondo arriba, en medio y abajo (mediana de cada grupo)
        fun group(vararg idx: Int): FloatArray? {
            val v = idx.toList().mapNotNull { sm[it] }
            if (v.isEmpty()) return null

            fun med(c: Int): Float {
                val l = v.map { it[c] }.sorted()
                return l[l.size / 2]
            }

            return floatArrayOf(med(0), med(1), med(2))
        }

        fun dist3(x: FloatArray, y: FloatArray): Float {
            val d0 = x[0] - y[0]
            val d1 = x[1] - y[1]
            val d2 = x[2] - y[2]
            return Math.sqrt((d0 * d0 + d1 * d1 + d2 * d2).toDouble()).toFloat()
        }

        val top = group(0, 1, 2)
        val mid = group(3, 4)
        val bot = group(5, 6, 7)

        val any = top ?: mid ?: bot

        // Si el borde cambia de lado a lado (fotos, texturas) no se puede
        // separar fondo y dibujo sin deformar el icono: solo se atenúa
        var uneven = any == null

        fun check(x: Int, y: Int) {
            val u = sm[x]
            val v = sm[y]
            if (u != null && v != null && dist3(u, v) > 0.22f) uneven = true
        }

        check(0, 2)
        check(3, 4)
        check(5, 7)

        if (uneven) {
            for (i in px.indices) {
                val p = px[i]
                val a = p ushr 24

                if (a == 0) continue

                val r = (Color.red(p) * 0.45f).toInt()
                val g = (Color.green(p) * 0.45f).toInt()
                val b = (Color.blue(p) * 0.45f).toInt()

                px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }

            val dimmed = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            dimmed.setPixels(px, 0, s, 0, 0, s, s)

            return dimmed
        }

        val cTop = top ?: mid ?: bot!!
        val cMid = mid ?: top ?: bot!!
        val cBot = bot ?: mid ?: top!!

        // El fondo puede ser un degradado vertical: se calcula por fila
        fun bgAt(y: Int, c: Int): Float {
            val t = y / (s - 1f)

            return if (t < 0.5f) {
                mixf(cTop[c], cMid[c], t * 2f)
            } else {
                mixf(cMid[c], cBot[c], (t - 0.5f) * 2f)
            }
        }

        val acc = accentFromBg(cMid[0], cMid[1], cMid[2])
        val o = FloatArray(3)

        for (i in px.indices) {
            val p = px[i]
            val a = p ushr 24

            if (a == 0) continue

            val r = Color.red(p) / 255f
            val g = Color.green(p) / 255f
            val b = Color.blue(p) / 255f

            val row = i / s
            val dr = r - bgAt(row, 0)
            val dg = g - bgAt(row, 1)
            val db = b - bgAt(row, 2)

            val dist = Math.sqrt((dr * dr + dg * dg + db * db).toDouble()).toFloat()
            val w = smooth((dist - 0.10f) / 0.26f)

            darkGlyph(r, g, b, acc, o)

            val bgc = darkBgColor((i / s) / (s - 1f))

            val outR = mixf(Color.red(bgc) / 255f, o[0], w)
            val outG = mixf(Color.green(bgc) / 255f, o[1], w)
            val outB = mixf(Color.blue(bgc) / 255f, o[2], w)

            px[i] = (a shl 24) or
                ((outR * 255f).toInt().coerceIn(0, 255) shl 16) or
                ((outG * 255f).toInt().coerceIn(0, 255) shl 8) or
                (outB * 255f).toInt().coerceIn(0, 255)
        }

        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, s, 0, 0, s, s)

        return out
    }

    /** Sustituye lo dibujado en [c] por el fondo oscuro. */
    private fun drawDarkBackground(c: Canvas, s: Int) {
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(
            0f,
            0f,
            0f,
            s.toFloat(),
            DARK_TOP,
            DARK_BOTTOM,
            Shader.TileMode.CLAMP
        )

        c.drawRect(0f, 0f, s.toFloat(), s.toFloat(), p)
    }

    /**
     * [dark] = true: fondo oscuro con el dibujo en sus colores (modo Dark
     * de Customize). Se sincroniza porque los iconos se preparan también
     * desde otro hilo y comparten pinceles.
     */
    @Synchronized
    fun roundedIcon(
        d: Drawable,
        iconPx: Int,
        squircle: Path,
        dark: Boolean = false
    ): Bitmap {
        val s = iconPx

        // La silueta se ajusta siempre al tamaño real del icono
        val sq = Path(squircle)
        val sb = RectF()
        squircle.computeBounds(sb, true)

        if (sb.width() > 0f && sb.height() > 0f) {
            val m = Matrix()
            m.setRectToRect(sb, RectF(0f, 0f, s.toFloat(), s.toFloat()), Matrix.ScaleToFit.FILL)
            sq.transform(m)
        }

        val raw = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val rc = Canvas(raw)

        // Modo oscuro: true si el icono se recolorea entero (sin capas que
        // se puedan separar)
        var darkFull = dark

        if (d is AdaptiveIconDrawable) {
            // las capas miden 108dp y solo se ven los 72dp centrales: ampliar para llenar
            val pad = (s * 0.25f).toInt()

            d.background?.let {
                it.setBounds(-pad, -pad, s + pad, s + pad)
                it.draw(rc)
            }

            val layer = d.foreground?.let {
                val l = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
                it.setBounds(-pad, -pad, s + pad, s + pad)
                it.draw(Canvas(l))
                l
            }

            if (dark) {
                if (layer != null && opaqueFraction(layer, s) > 0.85f) {
                    // El primer plano ya trae su propio fondo
                    darkFull = true
                } else {
                    val acc = accentOf(raw, s)

                    drawDarkBackground(rc, s)

                    if (layer != null) darkForeground(layer, s, acc)

                    darkFull = false
                }
            }

            if (layer != null) {
                // El primer plano flota sobre el fondo con su propia sombra
                dropShadow(rc, layer, s)
                rc.drawBitmap(layer, 0f, 0f, null)

                layer.recycle()
            }
        } else {
            // Se respeta la proporción del dibujo: nunca se estira
            val iw = d.intrinsicWidth
            val ih = d.intrinsicHeight

            if (iw > 0 && ih > 0 && iw != ih) {
                val k = minOf(s.toFloat() / iw, s.toFloat() / ih)
                val w = iw * k
                val h = ih * k
                val l = (s - w) / 2f
                val t = (s - h) / 2f

                d.setBounds(
                    l.toInt(),
                    t.toInt(),
                    (l + w).toInt(),
                    (t + h).toInt()
                )
            } else {
                d.setBounds(0, 0, s, s)
            }

            d.draw(rc)
        }

        val rawPx = IntArray(s * s)
        raw.getPixels(rawPx, 0, s, 0, 0, s, s)

        // Recorte uniforme: el contenido llena toda la forma
        var source = raw
        val crop = cropSquare(rawPx, s)

        if (crop != null) {
            val cropped = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val m = Matrix()

            m.setRectToRect(
                crop,
                RectF(0f, 0f, s.toFloat(), s.toFloat()),
                Matrix.ScaleToFit.FILL
            )

            Canvas(cropped).drawBitmap(
                raw,
                m,
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            )

            source = cropped
        }

        val px = IntArray(s * s)
        source.getPixels(px, 0, s, 0, 0, s, s)

        // Iconos con silueta propia: las esquinas se rellenan con el color
        // del borde, no con el color dominante del icono
        if (crop != null) {
            fillOutside(px, s)
            source.setPixels(px, 0, s, 0, 0, s, s)
        }

        val back = backingColor(px)

        val composed = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val cc = Canvas(composed)
        if (back != null) cc.drawColor(back)

        // Ampliación ligera desde el centro: la imagen cubre toda la forma
        // y no quedan bordes ni esquinas sin rellenar
        val zoom = if (crop != null) 1.06f else 1.03f

        cc.save()
        cc.scale(zoom, zoom, s / 2f, s / 2f)

        // Iconos sin capas: el símbolo también flota sobre la base
        if (back != null && d !is AdaptiveIconDrawable) dropShadow(cc, source, s)

        cc.drawBitmap(
            source,
            0f,
            0f,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )

        cc.restore()

        if (source !== raw) source.recycle()
        raw.recycle()

        // Modo oscuro sin capas: se recolorea el icono ya compuesto
        val shaded = if (darkFull) {
            val dk = darkRecolorFull(composed, s)
            composed.recycle()
            dk
        } else {
            composed
        }

        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = BitmapShader(shaded, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)

        val oc = Canvas(out)
        oc.drawPath(sq, p)

        // Volumen 3D de la base
        depthShading(oc, sq, s.toFloat())

        // Luz en las esquinas, como en iOS 26 (queda por encima del volumen)
        cornerLight(oc, sq, 0f, 0f, s.toFloat(), rimTint(shaded, sq, s))

        shaded.recycle()
        return out
    }
}
