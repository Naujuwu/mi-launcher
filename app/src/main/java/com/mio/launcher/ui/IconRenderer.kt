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
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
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

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    // Ajustes rápidos del brillo (1f = valor base)
    private const val CORNER_RIM_STRENGTH = 1f   // filo de luz en el borde
    private const val CORNER_GLOW_STRENGTH = 1f  // resplandor interior

    // Posiciones a lo largo de la diagonal (arriba-izq = 0, abajo-der = 1)
    private val rimPos = floatArrayOf(
        0f, 0.07f, 0.17f, 0.30f,
        0.66f, 0.80f, 0.92f, 1f
    )

    // Intensidad relativa en cada posición: fuerte solo en las dos esquinas
    private val rimLevel = floatArrayOf(
        1.00f, 0.55f, 0.18f, 0f,
        0f, 0.15f, 0.50f, 0.78f
    )

    private fun rimColors(peak: Float): IntArray {
        val out = IntArray(rimLevel.size)
        for (i in rimLevel.indices) {
            val a = (rimLevel[i] * peak * 255f).toInt().coerceIn(0, 255)
            out[i] = (a shl 24) or 0x00FFFFFF
        }
        return out
    }

    /**
     * Brillo de cristal estilo iOS: un filo de luz fino y un halo suave
     * pegados al borde, solo en las esquinas superior izquierda e inferior
     * derecha, más un resplandor tenue hacia dentro. En medio de los lados
     * casi no hay luz, así que destaca sobre fondos oscuros sin tapar el icono.
     * [path] ya está colocado en el lienzo; [left]/[top]/[size] son su caja.
     */
    fun cornerLight(
        c: Canvas,
        path: Path,
        left: Float,
        top: Float,
        size: Float
    ) {
        c.save()
        c.clipPath(path)

        val g = CORNER_GLOW_STRENGTH
        val r = CORNER_RIM_STRENGTH

        // Resplandor suave hacia dentro desde las dos esquinas
        glowPaint.shader = RadialGradient(
            left + size * 0.07f,
            top + size * 0.07f,
            size * 0.56f,
            intArrayOf(
                ((0x22 * g).toInt() shl 24) or 0x00FFFFFF,
                ((0x0A * g).toInt() shl 24) or 0x00FFFFFF,
                0x00FFFFFF
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

        c.drawRect(left, top, left + size, top + size, glowPaint)

        glowPaint.shader = RadialGradient(
            left + size * 0.93f,
            top + size * 0.93f,
            size * 0.46f,
            intArrayOf(
                ((0x16 * g).toInt() shl 24) or 0x00FFFFFF,
                ((0x06 * g).toInt() shl 24) or 0x00FFFFFF,
                0x00FFFFFF
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

        c.drawRect(left, top, left + size, top + size, glowPaint)

        // Filo de luz: tres pasadas (halo ancho -> halo medio -> línea fina).
        // El recorte deja ver solo la mitad interior de cada trazo.
        val widths = floatArrayOf(0.080f, 0.046f, 0.022f)
        val peaks = floatArrayOf(0.20f, 0.38f, 0.62f)

        for (i in widths.indices) {
            rimPaint.strokeWidth = size * widths[i]

            rimPaint.shader = LinearGradient(
                left,
                top,
                left + size,
                top + size,
                rimColors((peaks[i] * r).coerceAtMost(1f)),
                rimPos,
                Shader.TileMode.CLAMP
            )

            c.drawPath(path, rimPaint)
        }

        glowPaint.shader = null
        rimPaint.shader = null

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
     * Volumen de cristal: solo aclara, nunca oscurece. Una luz suave desde
     * arriba y un brillo interior difuminado en todo el contorno, para que
     * el borde se vea grueso y suave. La luz de las esquinas se dibuja
     * después y queda por encima.
     */
    private fun depthShading(c: Canvas, path: Path, size: Float) {
        c.save()
        c.clipPath(path)

        depthPaint.shader = LinearGradient(
            0f,
            0f,
            0f,
            size * 0.55f,
            0x16FFFFFF,
            0x00FFFFFF,
            Shader.TileMode.CLAMP
        )

        c.drawRect(0f, 0f, size, size * 0.55f, depthPaint)

        depthPaint.shader = null

        edgePaint.strokeWidth = size * 0.07f
        edgePaint.color = 0x16FFFFFF
        edgePaint.maskFilter = BlurMaskFilter(
            size * 0.035f,
            BlurMaskFilter.Blur.NORMAL
        )

        c.drawPath(path, edgePaint)

        edgePaint.maskFilter = null

        c.restore()
    }

    fun roundedIcon(d: Drawable, iconPx: Int, squircle: Path): Bitmap {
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

        if (d is AdaptiveIconDrawable) {
            // las capas miden 108dp y solo se ven los 72dp centrales: ampliar para llenar
            val pad = (s * 0.25f).toInt()
            d.background?.let {
                it.setBounds(-pad, -pad, s + pad, s + pad)
                it.draw(rc)
            }
            d.foreground?.let {
                it.setBounds(-pad, -pad, s + pad, s + pad)

                // El primer plano flota sobre el fondo con su propia sombra
                val layer = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
                it.draw(Canvas(layer))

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

        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = BitmapShader(composed, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)

        val oc = Canvas(out)
        oc.drawPath(sq, p)

        // Volumen 3D de la base
        depthShading(oc, sq, s.toFloat())

        // Luz en las esquinas, como en iOS 26 (queda por encima del volumen)
        cornerLight(oc, sq, 0f, 0f, s.toFloat())

        composed.recycle()
        return out
    }
}
