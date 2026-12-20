package com.mio.launcher

import android.appwidget.AppWidgetHostView
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Modo "forzar layout" de los widgets (como en iOS: la tarjeta del widget
 * ocupa TODA la casilla, sin margen transparente alrededor).
 *
 * Muchos widgets de Android dibujan su tarjeta con un margen interno
 * transparente, y por eso se ven más pequeños que su casilla y dejan ver el
 * borde de cristal del Launcher alrededor.
 *
 * Cómo se fuerza:
 *  1. Se dibuja el contenido del widget en un bitmap pequeño y se mide dónde
 *     empieza a haber píxeles opacos (los márgenes transparentes).
 *  2. Solo si el widget es una tarjeta "sólida" (ocupa buena parte de la
 *     casilla y está casi llena) se agranda el contenido real hacia afuera
 *     justo esos márgenes, de modo que quedan fuera del recorte squircle.
 *  3. El widget sigue siendo una vista real: se vuelve a maquetar con el
 *     tamaño mayor, no se estira ni se deforma.
 *
 * Los widgets sin fondo (relojes, texto suelto) no se tocan.
 *
 * Para desactivarlo en todo el Launcher: WidgetFit.enabled = false
 */
internal object WidgetFit {
    @JvmField
    var enabled = true

    // Márgenes menores que esto (dp) se ignoran
    const val MIN_INSET_DP = 1.5f

    // Ningún lado puede agrandarse más que esta fracción del tamaño de la casilla
    const val MAX_INSET_FRACTION = 0.22f

    // La tarjeta debe ocupar al menos esta fracción de la casilla...
    const val MIN_AREA = 0.50f

    // ...y estar llena (así se distingue de texto suelto sin fondo)
    const val MIN_FILL = 0.80f

    // Alfa mínimo (0-255) para contar un píxel como parte de la tarjeta
    const val ALPHA_MIN = 64

    // Lado mayor del bitmap de medición (px)
    const val SAMPLE_MAX = 200

    // Número máximo de mediciones tras cada actualización del widget
    const val MAX_PASSES = 3
}

internal class FitAppWidgetHostView(context: Context) : AppWidgetHostView(context) {

    // Cuánto se agranda el contenido hacia afuera por cada lado (px)
    private var fitL = 0
    private var fitT = 0
    private var fitR = 0
    private var fitB = 0

    private var fitChild: View? = null
    private var pass = 0

    private val measureRunnable = Runnable { measureFit() }

    init {
        // AppWidgetHostView suele añadir insets propios alrededor del
        // RemoteViews: se mantienen en cero para aprovechar todo el rectángulo.
        setPadding(0, 0, 0, 0)
        clipToPadding = false
        clipChildren = true
    }

    private fun hasFit(): Boolean =
        WidgetFit.enabled && (fitL + fitT + fitR + fitB) > 0

    private fun clearFit() {
        if (fitL + fitT + fitR + fitB == 0) return

        fitL = 0
        fitT = 0
        fitR = 0
        fitB = 0

        requestLayout()
    }

    // Tamaño que se comunica al proveedor: la casilla más lo que se agranda,
    // para que elija el diseño que de verdad va a tener
    fun notifySize(wPx: Int, hPx: Int) {
        val d = resources.displayMetrics.density
        val extraW = if (hasFit()) fitL + fitR else 0
        val extraH = if (hasFit()) fitT + fitB else 0

        val wd = ((wPx + extraW) / d).roundToInt().coerceAtLeast(1)
        val hd = ((hPx + extraH) / d).roundToInt().coerceAtLeast(1)

        // Min y max iguales: el proveedor recibe el tamaño real del hueco
        updateAppWidgetSize(Bundle(), wd, hd, wd, hd)
    }

    override fun updateAppWidget(remoteViews: RemoteViews?) {
        super.updateAppWidget(remoteViews)

        // Estilo Clear: el contenido nuevo se vuelve a teñir
        if (ClearStyle.enabled) {
            ClearStyle.restyleNow(this)
            ClearStyle.scheduleWidget(this)
        }

        // Si el proveedor cambió de diseño (vista nueva), los márgenes
        // medidos ya no valen: se parte de cero
        val c = getChildAt(0)

        if (c !== fitChild) {
            fitChild = c
            clearFit()
        }

        scheduleFit()
    }

    private fun scheduleFit() {
        if (!WidgetFit.enabled) {
            clearFit()
            return
        }

        removeCallbacks(measureRunnable)
        pass = 0
        postDelayed(measureRunnable, 300L)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleFit()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(measureRunnable)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)

        if (abs(w - oldw) > 2 || abs(h - oldh) > 2) scheduleFit()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)

        if (!hasFit()) return

        val c = getChildAt(0) ?: return

        c.measure(
            View.MeasureSpec.makeMeasureSpec(
                measuredWidth + fitL + fitR,
                View.MeasureSpec.EXACTLY
            ),
            View.MeasureSpec.makeMeasureSpec(
                measuredHeight + fitT + fitB,
                View.MeasureSpec.EXACTLY
            )
        )
    }

    override fun onLayout(
        changed: Boolean,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) {
        super.onLayout(changed, left, top, right, bottom)

        // Algunos RemoteViews vuelven a aplicar padding al actualizarse.
        if (paddingLeft != 0 || paddingTop != 0 || paddingRight != 0 || paddingBottom != 0) {
            setPadding(0, 0, 0, 0)
        }

        if (!hasFit()) return

        // El contenido se extiende fuera de la casilla; el recorte (outline
        // squircle + clipChildren) deja visible solo lo que cae dentro.
        getChildAt(0)?.layout(
            -fitL,
            -fitT,
            (right - left) + fitR,
            (bottom - top) + fitB
        )
    }

    // ── Medición de márgenes ──

    private fun measureFit() {
        if (!WidgetFit.enabled) {
            clearFit()
            return
        }

        val c = getChildAt(0)
        val w = width
        val h = height

        if (c == null || w <= 0 || h <= 0 || c.width <= 0 || c.height <= 0) {
            retry()
            return
        }

        val res = scan(c, w, h)

        if (res == null) {
            retry()
            return
        }

        // res = [izq, arriba, der, abajo] de margen que aún queda dentro de
        // la casilla (px), o null-equivalente (−1) si no es una tarjeta sólida
        if (res[0] < 0) {
            // Widget sin tarjeta sólida (reloj, texto suelto...): sin cambios
            clearFit()
            return
        }

        val d = resources.displayMetrics.density
        val minPx = (WidgetFit.MIN_INSET_DP * d).roundToInt().coerceAtLeast(1)

        val capX = (w * WidgetFit.MAX_INSET_FRACTION).roundToInt()
        val capY = (h * WidgetFit.MAX_INSET_FRACTION).roundToInt()

        val nl = (fitL + if (res[0] >= minPx) res[0] else 0).coerceAtMost(capX)
        val nt = (fitT + if (res[1] >= minPx) res[1] else 0).coerceAtMost(capY)
        val nr = (fitR + if (res[2] >= minPx) res[2] else 0).coerceAtMost(capX)
        val nb = (fitB + if (res[3] >= minPx) res[3] else 0).coerceAtMost(capY)

        val changed = nl != fitL || nt != fitT || nr != fitR || nb != fitB

        if (changed) {
            fitL = nl
            fitT = nt
            fitR = nr
            fitB = nb

            requestLayout()

            // El proveedor recibe el nuevo tamaño real de su contenido
            notifySize(w, h)
        }

        // Otra pasada por si el widget carga imágenes o gráficas después
        if (changed || pass < WidgetFit.MAX_PASSES - 1) retry()
    }

    private fun retry() {
        if (pass >= WidgetFit.MAX_PASSES) return

        pass++
        removeCallbacks(measureRunnable)
        postDelayed(measureRunnable, if (pass == 1) 700L else 1500L)
    }

    /**
     * Dibuja el contenido en un bitmap pequeño y devuelve el margen
     * transparente que queda en cada lado de la casilla.
     * Devuelve intArrayOf(-1, ...) si no es una tarjeta sólida y null si no
     * se pudo medir.
     */
    private fun scan(c: View, w: Int, h: Int): IntArray? {
        val sc = min(1f, WidgetFit.SAMPLE_MAX.toFloat() / max(w, h).toFloat())
        val bw = max(1, (w * sc).roundToInt())
        val bh = max(1, (h * sc).roundToInt())

        val bmp = try {
            Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        } catch (e: Throwable) {
            return null
        }

        try {
            val cv = Canvas(bmp)

            cv.scale(sc, sc)

            // El hijo puede estar ya agrandado (left/top negativos): se
            // dibuja en coordenadas de la casilla
            cv.translate(c.left.toFloat(), c.top.toFloat())

            c.draw(cv)

            val px = IntArray(bw * bh)

            bmp.getPixels(px, 0, bw, 0, 0, bw, bh)

            var minX = bw
            var minY = bh
            var maxX = -1
            var maxY = -1
            var cnt = 0

            for (y in 0 until bh) {
                val row = y * bw

                for (x in 0 until bw) {
                    if ((px[row + x] ushr 24) >= WidgetFit.ALPHA_MIN) {
                        cnt++

                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }

            if (maxX < 0) return intArrayOf(-1, 0, 0, 0)

            val boxW = maxX - minX + 1
            val boxH = maxY - minY + 1

            val area = (boxW.toFloat() * boxH) / (bw.toFloat() * bh)
            val fill = cnt.toFloat() / (boxW.toFloat() * boxH)

            if (area < WidgetFit.MIN_AREA || fill < WidgetFit.MIN_FILL) {
                return intArrayOf(-1, 0, 0, 0)
            }

            return intArrayOf(
                (minX / sc).roundToInt(),
                (minY / sc).roundToInt(),
                ((bw - 1 - maxX) / sc).roundToInt(),
                ((bh - 1 - maxY) / sc).roundToInt()
            )
        } catch (e: Throwable) {
            // Contenido que no se puede dibujar por software (bitmaps de
            // hardware, TextureView...): el widget se queda como está
            return null
        } finally {
            bmp.recycle()
        }
    }
}
