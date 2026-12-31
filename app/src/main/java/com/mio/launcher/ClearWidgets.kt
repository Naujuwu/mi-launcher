package com.mio.launcher

import android.appwidget.AppWidgetHostView
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Estilo Clear en widgets reales, como en iOS:
 *  1. Se quita el fondo del widget (así se ve el cristal de detrás).
 *  2. Las placas pequeñas (botones, fichas) quedan translúcidas.
 *  3. Textos, iconos y anillos pasan a blanco.
 * Las portadas y fotos conservan sus colores, aunque vengan pintadas dentro
 * de la misma imagen que el resto (KWGT). Los widgets ilustrados de
 * KEEP_COLORS no se tocan.
 * Todo se guarda para volver a Default / Dark sin recrear el widget.
 */
internal object ClearWidgets {

    // Una vista es "fondo" si cubre al menos esta parte del widget
    private const val BIG = 0.6f

    // Widgets que son una ilustración: se quedan tal cual. Añade paquetes aquí
    private val KEEP_COLORS = setOf("com.duolingo")

    // Tamaño de los bloques con los que se buscan fotos dentro de una imagen
    private const val BLOCK = 16

    private class Saved {
        var background: Drawable? = null
        var backgroundAlpha = 255
        var backgroundRemoved = false
        var image: Drawable? = null
        var cleared: Drawable? = null
        var imageAlpha = -1
        var textColors: ColorStateList? = null
        var filtered = false
    }

    private val saved = WeakHashMap<View, Saved>()
    private val elevations = WeakHashMap<View, Float>()

    // Color con el que se tiñó cada widget, para rehacerlo si cambia
    private val tints = WeakHashMap<View, Int>()

    private fun accent(): Int =
        if (ClearStyle.tint != 0) ClearStyle.tint else Color.WHITE

    // Como en iOS, Tinted tiñe todo el texto (respetando su transparencia);
    // Clear lo deja blanco
    private fun textTarget(original: Int): Int =
        if (ClearStyle.tint == 0) Color.WHITE
        else (ClearStyle.tint and 0x00FFFFFF) or
            (maxOf(Color.alpha(original), 0x99) shl 24)

    // Portadas, mapas y fotos en Tinted: su claridad en el color elegido
    private fun tintPixel(p: Int): Int {
        val l = 0.25f + 0.75f * (0.299f * Color.red(p) +
            0.587f * Color.green(p) + 0.114f * Color.blue(p)) / 255f
        val t = ClearStyle.tint

        return Color.argb(
            Color.alpha(p),
            (Color.red(t) * l).toInt(),
            (Color.green(t) * l).toInt(),
            (Color.blue(t) * l).toInt()
        )
    }

    fun apply(host: ViewGroup, on: Boolean) {
        val child = host.getChildAt(0) ?: return
        val pkg = (host as? AppWidgetHostView)
            ?.appWidgetInfo?.provider?.packageName

        // Ya no se usa un filtro sobre todo el widget (teñía las portadas)
        child.setLayerType(View.LAYER_TYPE_NONE, null)

        if (!on || pkg in KEEP_COLORS) {
            tints.remove(host)
            restore(child)
            elevations.remove(host)?.let { host.elevation = it }
            return
        }

        if (child.width <= 0 || child.height <= 0) return

        // La sombra exterior se vería a través del cristal
        if (host !in elevations) elevations[host] = host.elevation
        host.elevation = 0f

        val before = tints.put(host, ClearStyle.tint)

        // Cambió el color: se parte otra vez del widget original
        if (before != null && before != ClearStyle.tint) restore(child)

        style(child, child.width.toFloat() * child.height)
    }

    private fun style(v: View, area: Float) {
        val big = v.width.toFloat() * v.height >= area * BIG

        stripBackground(v, big)

        if (v is TextView) {
            val original = saved[v]?.textColors ?: v.textColors
            val target = textTarget(original.defaultColor)

            if (v.currentTextColor != target) {
                saved.getOrPut(v) { Saved() }.textColors = original
                v.setTextColor(target)
            }
        }

        if (v is ImageView) styleImage(v, big)

        if (v is ViewGroup) {
            for (i in 0 until v.childCount) style(v.getChildAt(i), area)
        }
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

            if (ClearStyle.tint != 0) {
                d.setColorFilter(ClearStyle.tint, PorterDuff.Mode.SRC_IN)
            }
        }
    }

    private fun styleImage(v: ImageView, big: Boolean) {
        val d = v.drawable ?: return
        val s = saved.getOrPut(v) { Saved() }

        // Ya procesada en una pasada anterior
        if (d === s.cleared) return

        val src = (d as? BitmapDrawable)?.bitmap

        if (src == null) {
            if (big) {
                // Forma o color plano usado como fondo
                if (s.imageAlpha < 0) s.imageAlpha = v.imageAlpha
                v.imageAlpha = 0
            } else {
                // Icono vectorial: a blanco, con su misma transparencia
                v.setColorFilter(accent(), PorterDuff.Mode.SRC_IN)
                s.filtered = true
            }
            return
        }

        val out = BitmapDrawable(v.resources, restyle(src, big) ?: return)

        s.image = d
        s.cleared = out
        v.setImageDrawable(out)
    }

    // Quita el fondo dibujado (si la imagen es grande) y pasa a blanco todo lo
    // que no sea una foto. null = no hay nada que cambiar
    private fun restyle(src: Bitmap, big: Boolean): Bitmap? {
        val bmp = src.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)

        bmp.getPixels(px, 0, w, 0, 0, w, h)

        val photos = findPhotos(px, w, h)

        // Toda la imagen es una foto
        val covered = photos.sumOf { it.width() * it.height() }
        if (covered > w * h * 0.7f && ClearStyle.tint == 0) return null

        val out = px.copyOf()

        for (y in 0 until h) {
            val row = y * w
            var bg: Int? = null

            if (big) {
                // Color del fondo de esta fila, tomado del borde
                var x = 0

                while (x < w && Color.alpha(px[row + x]) < 200) x++

                if (x < w) bg = px[row + (x + 3).coerceAtMost(w - 1)]
            }

            for (x in 0 until w) {
                val p = px[row + x]
                val a = Color.alpha(p)

                if (a == 0) continue

                val isBg = bg != null && diff(p, bg) < 36
                val photo = photos.firstOrNull { it.contains(x, y) }

                out[row + x] = if (photo != null) {
                    // Dentro de la portada solo se quita el fondo de las
                    // esquinas redondeadas
                    val edge = minOf(photo.width(), photo.height()) / 8
                    val corner =
                        (x - photo.left < edge || photo.right - x <= edge) &&
                            (y - photo.top < edge || photo.bottom - y <= edge)

                    if (corner && isBg) 0
                    else if (ClearStyle.tint != 0) tintPixel(p)
                    else p
                } else if (isBg) {
                    0
                } else {
                    val lum = (0.299f * Color.red(p) +
                        0.587f * Color.green(p) +
                        0.114f * Color.blue(p)) / 255f

                    val alpha = (a * (0.35f + 0.8f * lum).coerceAtMost(1f))

                    val c = accent()

                    Color.argb(
                        alpha.toInt(),
                        Color.red(c), Color.green(c), Color.blue(c)
                    )
                }
            }
        }

        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun diff(a: Int, b: Int): Int =
        abs(Color.red(a) - Color.red(b)) +
            abs(Color.green(a) - Color.green(b)) +
            abs(Color.blue(a) - Color.blue(b))

    // Zonas con muchos colores distintos y sin un color dominante: portadas y
    // fotos. El texto y los iconos planos no cumplen las dos cosas
    private fun findPhotos(px: IntArray, w: Int, h: Int): List<Rect> {
        val cols = w / BLOCK
        val rows = h / BLOCK
        val rich = BooleanArray(cols * rows)
        val count = HashMap<Int, Int>()

        for (i in rich.indices) {
            val x0 = (i % cols) * BLOCK
            val y0 = (i / cols) * BLOCK

            count.clear()

            for (y in y0 until y0 + BLOCK) {
                for (x in x0 until x0 + BLOCK) {
                    val p = px[y * w + x]

                    if (Color.alpha(p) < 200) continue

                    // 5 bits por canal
                    val key = p and 0x00F8F8F8

                    count[key] = (count[key] ?: 0) + 1
                }
            }

            val top = count.values.maxOrNull() ?: 0

            rich[i] = count.size > 24 && top < BLOCK * BLOCK * 0.35f
        }

        // Une los bloques vecinos en rectángulos
        val found = ArrayList<Rect>()

        for (start in rich.indices) {
            if (!rich[start]) continue

            rich[start] = false

            val stack = ArrayList<Int>()
            stack.add(start)

            val r = Rect(start % cols, start / cols, start % cols, start / cols)

            while (stack.isNotEmpty()) {
                val i = stack.removeAt(stack.size - 1)
                val x = i % cols
                val y = i / cols

                r.left = minOf(r.left, x)
                r.top = minOf(r.top, y)
                r.right = maxOf(r.right, x)
                r.bottom = maxOf(r.bottom, y)

                for (n in intArrayOf(i - 1, i + 1, i - cols, i + cols)) {
                    if (n !in rich.indices || !rich[n]) continue
                    if (abs(n % cols - x) > 1) continue

                    rich[n] = false
                    stack.add(n)
                }
            }

            // Manchas pequeñas (un logo, un degradado suelto) no cuentan
            if (r.width() >= 2 && r.height() >= 2) {
                found.add(
                    Rect(
                        r.left * BLOCK,
                        r.top * BLOCK,
                        ((r.right + 1) * BLOCK).coerceAtMost(w),
                        ((r.bottom + 1) * BLOCK).coerceAtMost(h)
                    )
                )
            }
        }

        return found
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
                    bg.clearColorFilter()
                }
            }

            if (v is ImageView) {
                if (s.image != null && v.drawable === s.cleared) {
                    v.setImageDrawable(s.image)
                }

                if (s.imageAlpha >= 0) v.imageAlpha = s.imageAlpha
                if (s.filtered) v.clearColorFilter()
            }

            if (v is TextView) {
                s.textColors?.let { v.setTextColor(it) }
            }
        }

        if (v is ViewGroup) {
            for (i in 0 until v.childCount) restore(v.getChildAt(i))
        }
    }
}
