package com.mio.launcher

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Estilo Clear en widgets reales, como en iOS:
 *  1. Se quita el fondo del widget (así se ve el cristal de detrás).
 *  2. Las placas pequeñas (botones, fichas) quedan translúcidas.
 *  3. Textos, iconos y anillos pasan a blanco.
 * Las fotos a tamaño completo se dejan con sus colores.
 * Todo se guarda para volver a Default / Dark sin recrear el widget.
 */
internal object ClearWidgets {

    // Una vista es "fondo" si cubre al menos esta parte del widget
    private const val BIG = 0.6f

    private class Saved {
        var background: Drawable? = null
        var backgroundAlpha = 255
        var backgroundRemoved = false
        var image: Drawable? = null
        var cleared: Drawable? = null
        var imageAlpha = -1
    }

    private val saved = WeakHashMap<View, Saved>()
    private val elevations = WeakHashMap<View, Float>()

    fun apply(host: ViewGroup, on: Boolean) {
        val child = host.getChildAt(0) ?: return

        if (!on) {
            restore(child)
            child.setLayerType(View.LAYER_TYPE_NONE, null)
            elevations.remove(host)?.let { host.elevation = it }
            return
        }

        if (child.width <= 0 || child.height <= 0) return

        // La sombra exterior se vería a través del cristal
        if (host !in elevations) elevations[host] = host.elevation
        host.elevation = 0f

        val photo = strip(child, child.width.toFloat() * child.height)

        if (photo) {
            child.setLayerType(View.LAYER_TYPE_NONE, null)
            return
        }

        // Blanco: la opacidad sale de la original y de lo claro que era
        val m = ColorMatrix(
            floatArrayOf(
                0f, 0f, 0f, 0f, 255f,
                0f, 0f, 0f, 0f, 255f,
                0f, 0f, 0f, 0f, 255f,
                0.24f, 0.47f, 0.09f, 0.55f, 0f
            )
        )

        val paint = Paint()
        paint.colorFilter = ColorMatrixColorFilter(m)

        child.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
    }

    // Devuelve true si el widget es una foto (no se debe teñir)
    private fun strip(v: View, area: Float): Boolean {
        val big = v.width.toFloat() * v.height >= area * BIG
        var photo = false

        stripBackground(v, big)

        if (v is ImageView && big) photo = stripImage(v)

        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (strip(v.getChildAt(i), area)) photo = true
            }
        }

        return photo
    }

    private fun stripBackground(v: View, big: Boolean) {
        val bg = v.background ?: return
        val s = saved.getOrPut(v) { Saved() }

        if (big) {
            s.background = bg
            s.backgroundRemoved = true
            v.background = null
        } else if (s.background !== bg) {
            val d = bg.mutate()

            s.background = d
            s.backgroundAlpha = d.alpha
            d.alpha = 64
        }
    }

    private fun stripImage(v: ImageView): Boolean {
        val d = v.drawable ?: return false
        val s = saved.getOrPut(v) { Saved() }

        // Ya procesada en una pasada anterior
        if (d === s.cleared) return false

        val src = (d as? BitmapDrawable)?.bitmap

        // Forma o color plano usado como fondo
        if (src == null) {
            if (s.imageAlpha < 0) s.imageAlpha = v.imageAlpha
            v.imageAlpha = 0
            return false
        }

        val keyed = keyOut(src) ?: return true
        val out = BitmapDrawable(v.resources, keyed)

        s.image = d
        s.cleared = out
        v.setImageDrawable(out)

        return false
    }

    // Quita el fondo dibujado dentro de la imagen (liso o degradado vertical),
    // tomando el color del borde de cada fila. null = es una foto
    private fun keyOut(src: Bitmap): Bitmap? {
        val bmp = src.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)

        bmp.getPixels(px, 0, w, 0, 0, w, h)

        var opaque = 0
        var removed = 0

        for (y in 0 until h) {
            val row = y * w
            var x = 0

            while (x < w && Color.alpha(px[row + x]) < 200) x++

            if (x >= w) continue

            val bg = px[row + (x + 3).coerceAtMost(w - 1)]

            for (i in row until row + w) {
                val p = px[i]

                if (Color.alpha(p) == 0) continue

                opaque++

                val diff = abs(Color.red(p) - Color.red(bg)) +
                    abs(Color.green(p) - Color.green(bg)) +
                    abs(Color.blue(p) - Color.blue(bg))

                if (diff < 36) {
                    px[i] = 0
                    removed++
                }
            }
        }

        // Casi nada es fondo: es una foto. Muy pocos píxeles: nada que quitar
        if (opaque > 0 && removed < opaque * 0.3f) return null

        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun restore(v: View) {
        saved.remove(v)?.let { s ->
            val bg = s.background

            if (bg != null) {
                if (s.backgroundRemoved) {
                    val l = v.paddingLeft
                    val t = v.paddingTop
                    val r = v.paddingRight
                    val b = v.paddingBottom

                    v.background = bg
                    v.setPadding(l, t, r, b)
                } else {
                    bg.alpha = s.backgroundAlpha
                }
            }

            if (v is ImageView) {
                if (s.image != null && v.drawable === s.cleared) {
                    v.setImageDrawable(s.image)
                }

                if (s.imageAlpha >= 0) v.imageAlpha = s.imageAlpha
            }
        }

        if (v is ViewGroup) {
            for (i in 0 until v.childCount) restore(v.getChildAt(i))
        }
    }
}
