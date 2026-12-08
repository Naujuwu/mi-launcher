package com.mio.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// Pantalla "Edit Wallpaper" (se abre desde el menú de la píldora de edición):
// fondo negro, vista previa del inicio dentro de una tarjeta con el fondo
// elegido, Cancel / Done arriba y abajo Pair, Color, Gradient, Photo y Blur.

internal const val REQ_WALLPAPER_PHOTO = 7731

private const val WP_PAIR = 0
private const val WP_COLOR = 1
private const val WP_GRADIENT = 2
private const val WP_PHOTO = 3

// Identificadores de lo que se puede tocar
private const val PRESS_CANCEL = 1
private const val PRESS_DONE = 2
private const val PRESS_MODE = 10 // + 0..3
private const val PRESS_BLUR = 20
private const val PRESS_SWATCH = 100 // + posición

// Lado mayor máximo de los bitmaps que se manejan
private const val WP_MAX_SIDE = 2400

private const val WP_SOURCE_FILE = "wallpaper_source.jpg"
private const val WP_PREFS = "wallpaper"

private val wpColors = intArrayOf(
    0xFFF9E87F.toInt(), // amarillo
    0xFFFFA94D.toInt(), // naranja
    0xFFFF6B6B.toInt(), // rojo
    0xFFFF8FB8.toInt(), // rosa
    0xFFB57EDC.toInt(), // morado
    0xFF5B6CFF.toInt(), // índigo
    0xFF4FC3F7.toInt(), // azul
    0xFF7ED957.toInt(), // verde
    0xFF2C2C2E.toInt()  // grafito
)

// Arriba -> abajo
private val wpGradients = arrayOf(
    intArrayOf(0xFF3A4A5C.toInt(), 0xFF222B36.toInt()),
    intArrayOf(0xFFFFB75E.toInt(), 0xFFED8F03.toInt()),
    intArrayOf(0xFFFF9A8B.toInt(), 0xFFFF6A88.toInt()),
    intArrayOf(0xFF4FACFE.toInt(), 0xFF00C6E0.toInt()),
    intArrayOf(0xFFA18CD1.toInt(), 0xFFFBC2EB.toInt()),
    intArrayOf(0xFF11998E.toInt(), 0xFF38EF7D.toInt()),
    intArrayOf(0xFF414345.toInt(), 0xFF111214.toInt())
)

internal class WallpaperEditState {
    var open = false

    // 0 = cerrada, 1 = abierta del todo
    var t = 0f
    var anim: ValueAnimator? = null

    // 0 = fila de colores / degradados oculta, 1 = visible
    var rowT = 0f

    // Lo que se está viendo
    var kind = WP_PAIR
    var colorIdx = 0
    var gradIdx = 0
    var blur = false
    var initialBlur = false

    // Fondo actual del sistema y la foto elegida (y sus versiones difuminadas)
    var orig: Bitmap? = null
    var origBlur: Bitmap? = null
    var photo: Bitmap? = null
    var photoBlur: Bitmap? = null

    // Se incrementa al abrir y cerrar: descarta resultados de hilos viejos
    var gen = 0

    var pressId = 0

    val cancelRect = RectF()
    val doneRect = RectF()
    val modeRects = Array(4) { RectF() }
    val blurRect = RectF()
    val swatchRects = ArrayList<RectF>()
}

private val wpFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
}

private val wpStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
}

private val wpBmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

private val wpText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textAlign = Paint.Align.CENTER
}

private val wpPath = Path()
private val wpDrop = Path()
private val wpCard = RectF()
private val wpTmp = RectF()
private val wpSrc = Rect()

// ───────────── Apertura y cierre ─────────────

internal fun HomeView.openWallpaperEdit() {
    val st = wallpaperEdit

    if (st.open) return

    if (menu.open) closeAppMenu()

    st.open = true
    st.gen++

    st.kind = WP_PAIR
    st.colorIdx = 0
    st.gradIdx = 0
    st.blur = false
    st.initialBlur = false
    st.rowT = 0f
    st.pressId = 0

    st.orig = null
    st.origBlur = null
    st.photo = null
    st.photoBlur = null

    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

    loadWallpaperOriginal()
    animateWallpaperEdit(1f)
}

internal fun HomeView.closeWallpaperEdit() {
    val st = wallpaperEdit

    if (!st.open) return

    st.open = false
    st.gen++
    st.pressId = 0

    animateWallpaperEdit(0f)
}

private fun HomeView.animateWallpaperEdit(target: Float) {
    val st = wallpaperEdit

    st.anim?.cancel()

    val a = ValueAnimator.ofFloat(st.t, target)

    a.duration = 300
    a.interpolator = DecelerateInterpolator(1.6f)

    a.addUpdateListener {
        st.t = it.animatedValue as Float
        invalidate()
    }

    a.addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            // Ya cerrada del todo: se sueltan los bitmaps
            if (!st.open && st.t <= 0.001f) {
                st.orig = null
                st.origBlur = null
                st.photo = null
                st.photoBlur = null
                invalidate()
            }
        }
    })

    st.anim = a
    a.start()
}

// ───────────── Carga de bitmaps ─────────────

// Lee el fondo actual del sistema (o el original guardado si el actual lo
// hicimos nosotros con Blur) en un hilo aparte
private fun HomeView.loadWallpaperOriginal() {
    val st = wallpaperEdit
    val gen = st.gen

    Thread {
        var bmp: Bitmap? = null
        var wasBlur = false

        try {
            val wm = WallpaperManager.getInstance(act)
            val prefs = act.getSharedPreferences(WP_PREFS, Context.MODE_PRIVATE)
            val file = File(act.filesDir, WP_SOURCE_FILE)

            val savedId = prefs.getInt("id", -1)
            val curId = try {
                wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
            } catch (e: Throwable) {
                -2
            }

            // Si el fondo sigue siendo el que pusimos con Blur, el original
            // sin difuminar es el archivo guardado
            if (
                savedId != -1 &&
                savedId == curId &&
                prefs.getBoolean("blur", false) &&
                file.exists()
            ) {
                bmp = BitmapFactory.decodeFile(file.absolutePath)
                wasBlur = bmp != null
            }

            if (bmp == null) bmp = wpDrawableToBitmap(wm.drawable)
        } catch (e: Throwable) {
            // Sin acceso al fondo: la vista previa usa un degradado
        }

        val limited = bmp?.let { wpLimit(it, WP_MAX_SIDE) }

        ui.post {
            if (st.gen != gen || !st.open) return@post

            st.orig = limited
            st.blur = wasBlur
            st.initialBlur = wasBlur

            if (wasBlur) requestWallpaperBlur(false)

            invalidate()
        }
    }.start()
}

private fun wpDrawableToBitmap(d: Drawable?): Bitmap? {
    if (d == null) return null

    if (d is BitmapDrawable) {
        val b = d.bitmap

        if (b != null) return b
    }

    val w = d.intrinsicWidth
    val h = d.intrinsicHeight

    if (w <= 0 || h <= 0) return null

    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

    d.setBounds(0, 0, w, h)
    d.draw(Canvas(out))

    return out
}

// Bitmap de software (se puede leer) y con el lado mayor limitado
private fun wpLimit(src: Bitmap, maxSide: Int): Bitmap {
    var b = src

    if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        b.config == Bitmap.Config.HARDWARE
    ) {
        b = b.copy(Bitmap.Config.ARGB_8888, false) ?: return src
    }

    val side = max(b.width, b.height)

    if (side <= maxSide) return b

    val f = maxSide.toFloat() / side

    return Bitmap.createScaledBitmap(
        b,
        max(1, (b.width * f).toInt()),
        max(1, (b.height * f).toInt()),
        true
    )
}

// Recorta el bitmap (tipo "cover") a un tamaño exacto
private fun wpCropCover(src: Bitmap, w: Int, h: Int): Bitmap {
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

    wpCoverRect(src.width, src.height, w.toFloat() / h, wpSrc)

    Canvas(out).drawBitmap(
        src,
        wpSrc,
        Rect(0, 0, w, h),
        wpBmpPaint
    )

    return out
}

// Parte del bitmap que llena un destino de proporción dstRatio (ancho/alto)
private fun wpCoverRect(bw: Int, bh: Int, dstRatio: Float, out: Rect) {
    val srcRatio = bw.toFloat() / bh

    if (srcRatio > dstRatio) {
        val nw = (bh * dstRatio).toInt()
        val left = (bw - nw) / 2

        out.set(left, 0, left + nw, bh)
    } else {
        val nh = (bw / dstRatio).toInt()
        val top = (bh - nh) / 2

        out.set(0, top, bw, top + nh)
    }
}

// ───────────── Blur (se calcula aparte, sin RenderEffect) ─────────────

private fun HomeView.requestWallpaperBlur(forPhoto: Boolean) {
    val st = wallpaperEdit

    val src = (if (forPhoto) st.photo else st.orig) ?: return

    if ((if (forPhoto) st.photoBlur else st.origBlur) != null) return

    val gen = st.gen

    Thread {
        val out = try {
            wpBlurBitmap(src)
        } catch (e: Throwable) {
            null
        }

        ui.post {
            if (st.gen != gen || !st.open) return@post

            if (forPhoto) {
                if (st.photo === src) st.photoBlur = out
            } else {
                if (st.orig === src) st.origBlur = out
            }

            invalidate()
        }
    }.start()
}

// Reduce, desenfoca con cajas (3 pasadas) y vuelve a ampliar
private fun wpBlurBitmap(src: Bitmap): Bitmap {
    val w0 = src.width
    val h0 = src.height

    val f = min(1f, 160f / max(w0, h0))
    val sw = max(1, (w0 * f).toInt())
    val sh = max(1, (h0 * f).toInt())

    val small = Bitmap.createScaledBitmap(src, sw, sh, true)

    val px = IntArray(sw * sh)

    small.getPixels(px, 0, sw, 0, 0, sw, sh)

    val tmp = IntArray(px.size)

    repeat(3) {
        wpBlurLine(px, tmp, sw, sh, 4, true)
        wpBlurLine(tmp, px, sw, sh, 4, false)
    }

    val blurred = Bitmap.createBitmap(px, sw, sh, Bitmap.Config.ARGB_8888)

    return Bitmap.createScaledBitmap(blurred, w0, h0, true)
}

private fun wpBlurLine(
    src: IntArray,
    dst: IntArray,
    w: Int,
    h: Int,
    r: Int,
    horizontal: Boolean
) {
    val len = if (horizontal) w else h
    val lines = if (horizontal) h else w
    val stride = if (horizontal) 1 else w
    val div = 2 * r + 1

    for (l in 0 until lines) {
        val start = if (horizontal) l * w else l

        var sr = 0
        var sg = 0
        var sb = 0

        for (k in -r..r) {
            val p = src[start + k.coerceIn(0, len - 1) * stride]

            sr += (p shr 16) and 255
            sg += (p shr 8) and 255
            sb += p and 255
        }

        for (i in 0 until len) {
            dst[start + i * stride] = (0xFF shl 24) or
                ((sr / div) shl 16) or
                ((sg / div) shl 8) or
                (sb / div)

            val add = src[start + min(i + r + 1, len - 1) * stride]
            val rem = src[start + max(i - r, 0) * stride]

            sr += ((add shr 16) and 255) - ((rem shr 16) and 255)
            sg += ((add shr 8) and 255) - ((rem shr 8) and 255)
            sb += (add and 255) - (rem and 255)
        }
    }
}

// ───────────── Foto de la galería ─────────────

private fun HomeView.pickWallpaperPhoto() {
    try {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }

        act.startActivityForResult(
            Intent.createChooser(intent, "Photo"),
            REQ_WALLPAPER_PHOTO
        )
    } catch (e: Exception) {
        Toast.makeText(
            act,
            "No se pudo abrir la galería",
            Toast.LENGTH_SHORT
        ).show()
    }
}

// La llama MainActivity.onActivityResult; true si el resultado era de aquí
internal fun HomeView.handleWallpaperResult(
    requestCode: Int,
    resultCode: Int,
    data: Intent?
): Boolean {
    if (requestCode != REQ_WALLPAPER_PHOTO) return false

    val st = wallpaperEdit
    val uri = data?.data

    if (resultCode != Activity.RESULT_OK || uri == null || !st.open) {
        return true
    }

    val gen = st.gen

    Thread {
        val bmp: Bitmap? = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(act.contentResolver, uri)

                ImageDecoder.decodeBitmap(source) { dec, info, _ ->
                    val side = max(info.size.width, info.size.height)

                    if (side > WP_MAX_SIDE) {
                        val f = WP_MAX_SIDE.toFloat() / side

                        dec.setTargetSize(
                            max(1, (info.size.width * f).toInt()),
                            max(1, (info.size.height * f).toInt())
                        )
                    }

                    dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                val bounds = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }

                act.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }

                var sample = 1

                while (max(bounds.outWidth, bounds.outHeight) / sample > WP_MAX_SIDE) {
                    sample *= 2
                }

                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                }

                act.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            }
        } catch (e: Throwable) {
            null
        }

        ui.post {
            if (st.gen != gen || !st.open) return@post

            if (bmp == null) {
                Toast.makeText(
                    act,
                    "No se pudo abrir la foto",
                    Toast.LENGTH_SHORT
                ).show()

                return@post
            }

            st.photo = bmp
            st.photoBlur = null
            st.kind = WP_PHOTO

            if (st.blur) requestWallpaperBlur(true)

            invalidate()
        }
    }.start()

    return true
}

// ───────────── Aplicar (Done) ─────────────

private fun HomeView.applyWallpaper() {
    val st = wallpaperEdit

    val kind = st.kind
    val blur = st.blur
    val orig = st.orig
    val photo = st.photo
    val color = wpColors[st.colorIdx.coerceIn(0, wpColors.size - 1)]
    val grad = wpGradients[st.gradIdx.coerceIn(0, wpGradients.size - 1)]

    // Pair sin cambios (misma imagen, mismo Blur): no se toca nada
    if (kind == WP_PAIR && blur == st.initialBlur) return

    if (kind == WP_PAIR && orig == null) return

    val sw = width
    val sh = height

    if (sw <= 0 || sh <= 0) return

    Thread {
        try {
            var source: Bitmap? = null

            val out: Bitmap = when (kind) {
                WP_COLOR -> {
                    val b = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)

                    Canvas(b).drawColor(color)

                    b
                }

                WP_GRADIENT -> {
                    val b = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
                    val p = Paint(Paint.ANTI_ALIAS_FLAG)

                    p.shader = LinearGradient(
                        0f,
                        0f,
                        0f,
                        sh.toFloat(),
                        grad[0],
                        grad[1],
                        Shader.TileMode.CLAMP
                    )

                    Canvas(b).drawRect(0f, 0f, sw.toFloat(), sh.toFloat(), p)

                    b
                }

                WP_PHOTO -> {
                    val cropped = wpCropCover(photo ?: return@Thread, sw, sh)

                    source = cropped

                    if (blur) wpBlurBitmap(cropped) else cropped
                }

                else -> {
                    val o = orig ?: return@Thread

                    source = o

                    if (blur) wpBlurBitmap(o) else o
                }
            }

            val wm = WallpaperManager.getInstance(act)

            val id = wm.setBitmap(
                out,
                null,
                true,
                WallpaperManager.FLAG_SYSTEM
            )

            // Se guarda el original sin difuminar para poder quitar Blur
            // después (solo vale mientras el fondo siga siendo este)
            val prefs = act.getSharedPreferences(WP_PREFS, Context.MODE_PRIVATE)
            val file = File(act.filesDir, WP_SOURCE_FILE)

            val keep = source

            if (keep != null && blur) {
                FileOutputStream(file).use {
                    keep.compress(Bitmap.CompressFormat.JPEG, 92, it)
                }

                prefs.edit()
                    .putInt("id", id)
                    .putBoolean("blur", true)
                    .apply()
            } else {
                prefs.edit()
                    .putInt("id", id)
                    .putBoolean("blur", false)
                    .apply()
            }
        } catch (e: Throwable) {
            ui.post {
                Toast.makeText(
                    act,
                    "No se pudo cambiar el fondo de pantalla",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }.start()
}

// ───────────── Dibujo ─────────────

internal fun HomeView.drawWallpaperEdit(c: Canvas, t: Float) {
    val st = wallpaperEdit

    val w = width.toFloat()
    val h = height.toFloat()

    // La fila de colores / degradados entra y sale suavemente
    val rowTarget =
        if (st.open && (st.kind == WP_COLOR || st.kind == WP_GRADIENT)) 1f else 0f

    if (st.rowT != rowTarget) {
        st.rowT += (rowTarget - st.rowT) * 0.3f

        if (abs(rowTarget - st.rowT) < 0.01f) st.rowT = rowTarget

        invalidate()
    }

    val layer = c.saveLayerAlpha(
        0f,
        0f,
        w,
        h,
        (255 * t).toInt().coerceIn(0, 255)
    )

    c.drawColor(Color.BLACK)

    // ── Cancel / Done ──
    val pillH = w * 0.0695f
    val pillW = w * 0.171f
    val pillTop = topInset + dp(6f)

    st.cancelRect.set(
        w * 0.095f,
        pillTop,
        w * 0.095f + pillW,
        pillTop + pillH
    )

    st.doneRect.set(
        w - w * 0.0905f - pillW,
        pillTop,
        w - w * 0.0905f,
        pillTop + pillH
    )

    drawWpPill(c, st.cancelRect, "Cancel")
    drawWpPill(c, st.doneRect, "Done")

    // ── Barra inferior (medidas de la pantalla de iOS 27, 1179 px) ──
    val r = w * 0.05f
    val circY = h - w * 0.1908f
    val labelY = h - w * 0.109f
    val barTop = circY - r - w * 0.012f

    // ── Fila de colores / degradados ──
    val sw = w * 0.085f
    val rowSpace = st.rowT * (sw + w * 0.05f)

    // ── Tarjeta con la vista previa ──
    val pillBottom = pillTop + pillH
    val topLim = pillBottom + w * 0.06f
    val bottomLim = barTop - w * 0.04f - rowSpace

    var s = 0.698f
    val maxH = bottomLim - topLim

    if (h * s > maxH) s = maxH / h

    val cardW = w * s
    val cardH = h * s
    val cl = (w - cardW) / 2f
    val ct = topLim + (maxH - cardH) / 2f

    wpCard.set(cl, ct, cl + cardW, ct + cardH)

    val rad = cardW * 0.135f

    wpPath.reset()
    wpPath.addRoundRect(wpCard, rad, rad, Path.Direction.CW)

    c.save()
    c.clipPath(wpPath)

    drawWpBackground(c, wpCard)

    // Miniatura exacta del inicio: mismo dibujo, a escala
    c.save()
    c.translate(cl, ct)
    c.scale(s, s)

    drawWpMiniHome(c)

    c.restore()
    c.restore()

    wpStroke.strokeWidth = dp(1.5f)
    wpStroke.color = 0x59FFFFFF
    wpStroke.shader = null

    c.drawRoundRect(wpCard, rad, rad, wpStroke)

    // ── Fila de muestras ──
    st.swatchRects.clear()

    if (st.rowT > 0.01f) {
        val n = if (st.kind == WP_COLOR) wpColors.size else wpGradients.size
        val gap = w * 0.022f
        val total = n * sw + (n - 1) * gap
        val x0 = (w - total) / 2f
        val cy = barTop - w * 0.04f - sw / 2f + (1f - st.rowT) * dp(14f)

        val rowLayer = c.saveLayerAlpha(
            0f,
            cy - sw,
            w,
            cy + sw,
            (255 * st.rowT).toInt().coerceIn(0, 255)
        )

        for (i in 0 until n) {
            val cx = x0 + i * (sw + gap) + sw / 2f

            if (st.kind == WP_COLOR) {
                wpFill.shader = null
                wpFill.color = wpColors[i]
            } else {
                wpFill.color = Color.WHITE
                wpFill.shader = LinearGradient(
                    0f,
                    cy - sw / 2f,
                    0f,
                    cy + sw / 2f,
                    wpGradients[i][0],
                    wpGradients[i][1],
                    Shader.TileMode.CLAMP
                )
            }

            c.drawCircle(cx, cy, sw / 2f, wpFill)

            wpFill.shader = null

            val selected = if (st.kind == WP_COLOR) {
                i == st.colorIdx
            } else {
                i == st.gradIdx
            }

            if (selected) {
                wpStroke.strokeWidth = dp(2f)
                wpStroke.color = Color.WHITE

                c.drawCircle(cx, cy, sw / 2f + dp(4f), wpStroke)
            }

            st.swatchRects.add(
                RectF(
                    cx - sw / 2f - dp(5f),
                    cy - sw / 2f - dp(5f),
                    cx + sw / 2f + dp(5f),
                    cy + sw / 2f + dp(5f)
                )
            )
        }

        c.restoreToCount(rowLayer)
    }

    // ── Pair, Color, Gradient, Photo ──
    val xs = floatArrayOf(0.1705f, 0.3206f, 0.4716f, 0.6217f)
    val labels = arrayOf("Pair", "Color", "Gradient", "Photo")

    for (k in 0 until 4) {
        val cx = w * xs[k]
        val selected = st.kind == k

        drawWpModeCircle(c, k, cx, circY, r, selected)

        drawWpLabel(c, labels[k], cx, labelY, w, selected)

        st.modeRects[k].set(
            cx - w * 0.07f,
            circY - r - dp(4f),
            cx + w * 0.07f,
            labelY + w * 0.03f
        )
    }

    // Separador
    wpStroke.strokeWidth = w * 0.0036f
    wpStroke.color = 0x66FFFFFF

    c.drawLine(w * 0.7248f, circY - r, w * 0.7248f, circY + r, wpStroke)

    // ── Blur ──
    val bx = w * 0.8295f

    drawWpBlurCircle(c, bx, circY, r, st.blur)

    drawWpLabel(c, "Blur", bx, labelY, w, st.blur)

    st.blurRect.set(
        bx - w * 0.07f,
        circY - r - dp(4f),
        bx + w * 0.07f,
        labelY + w * 0.03f
    )

    c.restoreToCount(layer)
}

private fun HomeView.drawWpPill(c: Canvas, rect: RectF, label: String) {
    val rad = rect.height() / 2f

    wpFill.shader = null
    wpFill.color = 0xCC2C2C2E.toInt()

    c.drawRoundRect(rect, rad, rad, wpFill)

    wpStroke.strokeWidth = dp(1f)
    wpStroke.color = 0x40FFFFFF

    c.drawRoundRect(rect, rad, rad, wpStroke)

    wpText.typeface = SfFont.bold()
    wpText.textSize = width * 0.034f
    wpText.color = Color.WHITE

    val fm = wpText.fontMetrics

    c.drawText(
        label,
        rect.centerX(),
        rect.centerY() - (fm.ascent + fm.descent) / 2f,
        wpText
    )
}

private fun HomeView.drawWpLabel(
    c: Canvas,
    text: String,
    cx: Float,
    cy: Float,
    w: Float,
    selected: Boolean
) {
    wpText.typeface = if (selected) SfFont.bold() else SfFont.regular()
    wpText.textSize = w * 0.0335f
    wpText.color = Color.WHITE

    val fm = wpText.fontMetrics

    c.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2f, wpText)
}

// Fondo de la tarjeta según lo elegido
private fun HomeView.drawWpBackground(c: Canvas, dest: RectF) {
    val st = wallpaperEdit

    when (st.kind) {
        WP_COLOR -> {
            wpFill.shader = null
            wpFill.color = wpColors[st.colorIdx.coerceIn(0, wpColors.size - 1)]

            c.drawRect(dest, wpFill)
        }

        WP_GRADIENT -> {
            val g = wpGradients[st.gradIdx.coerceIn(0, wpGradients.size - 1)]

            drawWpGradient(c, dest, g)
        }

        else -> {
            val bmp = wpCurrentBitmap()

            if (bmp != null) {
                drawWpCover(c, bmp, dest)
            } else {
                // Sin acceso al fondo del sistema (o todavía cargando)
                drawWpGradient(c, dest, wpGradients[0])
            }
        }
    }
}

// Bitmap que se ve ahora (difuminado si Blur está activo y ya está listo)
private fun HomeView.wpCurrentBitmap(): Bitmap? {
    val st = wallpaperEdit

    return if (st.kind == WP_PHOTO) {
        if (st.blur) st.photoBlur ?: st.photo else st.photo
    } else {
        if (st.blur) st.origBlur ?: st.orig else st.orig
    }
}

private fun drawWpGradient(c: Canvas, dest: RectF, g: IntArray) {
    wpFill.color = Color.WHITE
    wpFill.shader = LinearGradient(
        0f,
        dest.top,
        0f,
        dest.bottom,
        g[0],
        g[1],
        Shader.TileMode.CLAMP
    )

    c.drawRect(dest, wpFill)

    wpFill.shader = null
}

private fun drawWpCover(c: Canvas, bmp: Bitmap, dest: RectF) {
    wpCoverRect(bmp.width, bmp.height, dest.width() / dest.height(), wpSrc)

    c.drawBitmap(bmp, wpSrc, dest, wpBmpPaint)
}

// Bitmap recortado en un círculo (miniaturas de Pair y Photo)
private fun drawWpCircleBitmap(
    c: Canvas,
    bmp: Bitmap,
    cx: Float,
    cy: Float,
    r: Float
) {
    c.save()

    wpPath.reset()
    wpPath.addCircle(cx, cy, r, Path.Direction.CW)

    c.clipPath(wpPath)

    wpTmp.set(cx - r, cy - r, cx + r, cy + r)

    drawWpCover(c, bmp, wpTmp)

    c.restore()
}

private fun HomeView.drawWpModeCircle(
    c: Canvas,
    k: Int,
    cx: Float,
    cy: Float,
    r: Float,
    selected: Boolean
) {
    val st = wallpaperEdit

    val inner = if (selected) r * 0.84f else r

    if (selected) {
        wpStroke.strokeWidth = width * 0.0055f
        wpStroke.color = Color.WHITE

        c.drawCircle(cx, cy, r * 0.96f, wpStroke)
    }

    when (k) {
        WP_PAIR -> {
            val bmp = st.orig

            if (bmp != null) {
                drawWpCircleBitmap(c, bmp, cx, cy, inner)
            } else {
                wpFill.color = Color.WHITE
                wpFill.shader = LinearGradient(
                    0f,
                    cy - inner,
                    0f,
                    cy + inner,
                    wpGradients[0][0],
                    wpGradients[0][1],
                    Shader.TileMode.CLAMP
                )

                c.drawCircle(cx, cy, inner, wpFill)

                wpFill.shader = null
            }
        }

        WP_COLOR -> {
            wpFill.shader = null
            wpFill.color = wpColors[st.colorIdx.coerceIn(0, wpColors.size - 1)]

            c.drawCircle(cx, cy, inner, wpFill)
        }

        WP_GRADIENT -> {
            val g = wpGradients[st.gradIdx.coerceIn(0, wpGradients.size - 1)]

            wpFill.color = Color.WHITE
            wpFill.shader = LinearGradient(
                0f,
                cy - inner,
                0f,
                cy + inner,
                g[0],
                g[1],
                Shader.TileMode.CLAMP
            )

            c.drawCircle(cx, cy, inner, wpFill)

            wpFill.shader = null
        }

        else -> {
            val bmp = st.photo

            if (bmp != null) {
                drawWpCircleBitmap(c, bmp, cx, cy, inner)
            } else {
                wpFill.shader = null
                wpFill.color = 0xFF2C2C2E.toInt()

                c.drawCircle(cx, cy, inner, wpFill)

                SfSymbols.drawFit(
                    c,
                    "photo.on.rectangle",
                    cx,
                    cy,
                    r * 0.78f,
                    Color.WHITE
                )
            }
        }
    }
}

private fun HomeView.drawWpBlurCircle(
    c: Canvas,
    cx: Float,
    cy: Float,
    r: Float,
    on: Boolean
) {
    val inner = if (on) r * 0.84f else r

    if (on) {
        wpStroke.strokeWidth = width * 0.0055f
        wpStroke.color = Color.WHITE

        c.drawCircle(cx, cy, r * 0.96f, wpStroke)
    }

    wpFill.shader = null
    wpFill.color = 0xFF2C2C2E.toInt()

    c.drawCircle(cx, cy, inner, wpFill)

    // Gota: círculo abajo y punta arriba (tangentes al círculo)
    val u = r * 0.46f
    val rr = u * 0.78f
    val ccy = cy + u * 0.22f
    val tipY = cy - u * 1.05f
    val d = ccy - tipY

    val theta = acos((rr / d).coerceIn(0f, 1f))
    val lx = cx - rr * sin(theta)
    val rx = cx + rr * sin(theta)
    val ty = ccy - rr * cos(theta)

    val thetaDeg = Math.toDegrees(theta.toDouble()).toFloat()
    val startDeg = Math.toDegrees(
        atan2((-cos(theta)).toDouble(), (-sin(theta)).toDouble())
    ).toFloat()

    wpDrop.reset()
    wpDrop.moveTo(cx, tipY)
    wpDrop.lineTo(lx, ty)

    wpTmp.set(cx - rr, ccy - rr, cx + rr, ccy + rr)

    wpDrop.arcTo(wpTmp, startDeg, -(360f - 2f * thetaDeg), false)
    wpDrop.lineTo(rx, ty)
    wpDrop.close()

    wpFill.color = Color.WHITE

    c.drawPath(wpDrop, wpFill)
}

// Miniatura del inicio dentro de la tarjeta (coordenadas de pantalla)
private fun HomeView.drawWpMiniHome(c: Canvas) {
    val idx = if (currentPage in 1 until store.pages.size) currentPage else 1
    val cells = store.pages.getOrNull(idx)

    if (cells != null) drawWpPageContent(c, cells)

    // Dock
    val rad = dockCornerRadius()

    glassPaint.style = Paint.Style.FILL
    glassPaint.color = Color.WHITE
    glassPaint.shader = dockShader

    c.drawRoundRect(dockRect, rad, rad, glassPaint)

    glassPaint.shader = null

    drawDockRim(c, dockRect, rad)
    drawDockIcons(c)

    drawWpSearchPill(c)
}

// Iconos, carpetas y widgets reales de la página (como en "Editar páginas")
private fun HomeView.drawWpPageContent(c: Canvas, cells: Array<String?>) {
    val padY = (cellH - iconSize - dp(18f)) / 2f

    val boxes = HashMap<String, IntArray>()

    for (i in cells.indices) {
        val slot = cells[i] ?: continue

        if (!store.isWidgetSlot(slot)) continue

        val col = i % cols
        val row = i / cols

        val b = boxes.getOrPut(slot) { intArrayOf(col, row, col, row) }

        if (col < b[0]) b[0] = col
        if (row < b[1]) b[1] = row
        if (col > b[2]) b[2] = col
        if (row > b[3]) b[3] = row
    }

    val widgets = HomeWidgetsRegistry.get(this)

    // Misma geometría que HomeWidgets.baseRect para páginas normales
    val base = cellH + iconSize
    val gap = base * 0.1235f
    val fullW = 2f * base + gap

    for ((slot, b) in boxes) {
        val id = store.widgetIdFromSlot(slot)
        val item = if (id != null) widgets?.items?.get(id) else null

        val cw = item?.cw ?: (b[2] - b[0] + 1)
        val ch = item?.ch ?: (b[3] - b[1] + 1)

        val wl = (width - fullW) / 2f + b[0] * (base + gap) / 2f
        val wt = gridTop + b[1] * cellH + padY
        val ww = if (cw >= 4) fullW else base
        val wh = (ch - 1) * cellH + iconSize

        if (id != null && widgets != null && item != null) {
            widgets.drawThumb(c, id, wl, wt, ww, wh)
        } else {
            wpTmp.set(wl, wt, wl + ww, wt + wh)

            val rr = iconSize * 0.5f

            wpFill.shader = null
            wpFill.color = 0xB8FFFFFF.toInt()

            c.drawRoundRect(wpTmp, rr, rr, wpFill)
        }
    }

    for (i in cells.indices) {
        val slot = cells[i] ?: continue

        if (store.isWidgetSlot(slot)) continue

        val col = i % cols
        val row = i / cols

        val cx = gridLeft + (col + 0.5f) * cellW
        val top = gridTop + row * cellH + padY

        drawSlot(
            c,
            slot,
            cx - iconSize / 2f,
            top,
            iconSize,
            false
        )
    }
}

// Pill "Search" encima del Dock (mismas medidas que la real)
private fun HomeView.drawWpSearchPill(c: Canvas) {
    val label = "Search"

    wpText.typeface = SfFont.regular()
    wpText.textSize = pillH * 0.41f
    wpText.textAlign = Paint.Align.LEFT
    wpText.color = Color.WHITE

    val tw = wpText.measureText(label)
    val iconW = pillH * 0.30f
    val gap = pillH * 0.18f
    val padH = pillH * 0.88f

    val pw = iconW + gap + tw + padH
    val cx = width / 2f
    val cy = pillTop + pillH / 2f

    wpTmp.set(cx - pw / 2f, pillTop, cx + pw / 2f, pillTop + pillH)

    val radius = pillH / 2f

    wpFill.shader = null
    wpFill.color = 0x26FFFFFF

    c.drawRoundRect(wpTmp, radius, radius, wpFill)

    val half = pillBorder.strokeWidth / 2f

    wpTmp.inset(half, half)

    c.drawRoundRect(wpTmp, radius, radius, pillBorder)

    val startX = cx - (iconW + gap + tw) / 2f

    SfSymbols.drawFit(
        c,
        "magnifyingglass",
        startX + iconW / 2f,
        cy,
        iconW,
        Color.WHITE
    )

    val fm = wpText.fontMetrics

    c.drawText(
        label,
        startX + iconW + gap,
        cy - (fm.ascent + fm.descent) / 2f,
        wpText
    )

    wpText.textAlign = Paint.Align.CENTER
}

// ───────────── Toques ─────────────

private fun HomeView.wpHit(x: Float, y: Float): Int {
    val st = wallpaperEdit

    wpTmp.set(st.cancelRect)
    wpTmp.inset(-dp(8f), -dp(8f))

    if (wpTmp.contains(x, y)) return PRESS_CANCEL

    wpTmp.set(st.doneRect)
    wpTmp.inset(-dp(8f), -dp(8f))

    if (wpTmp.contains(x, y)) return PRESS_DONE

    if (st.blurRect.contains(x, y)) return PRESS_BLUR

    for (k in 0 until 4) {
        if (st.modeRects[k].contains(x, y)) return PRESS_MODE + k
    }

    if (st.rowT > 0.5f) {
        for (i in st.swatchRects.indices) {
            if (st.swatchRects[i].contains(x, y)) return PRESS_SWATCH + i
        }
    }

    return 0
}

internal fun HomeView.handleWallpaperEditTouch(e: MotionEvent): Boolean {
    val st = wallpaperEdit

    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            st.pressId = if (st.open) wpHit(e.x, e.y) else 0
        }

        MotionEvent.ACTION_MOVE -> {
            // Si el dedo se sale del botón, ya no cuenta como toque
            if (st.pressId != 0 && wpHit(e.x, e.y) != st.pressId) {
                st.pressId = 0
            }
        }

        MotionEvent.ACTION_UP -> {
            val id = st.pressId

            st.pressId = 0

            if (st.open && id != 0 && wpHit(e.x, e.y) == id) {
                onWallpaperPress(id)
            }
        }

        MotionEvent.ACTION_CANCEL -> st.pressId = 0
    }

    return true
}

private fun HomeView.onWallpaperPress(id: Int) {
    val st = wallpaperEdit

    when {
        id == PRESS_CANCEL -> closeWallpaperEdit()

        id == PRESS_DONE -> {
            applyWallpaper()
            closeWallpaperEdit()
        }

        id == PRESS_MODE + WP_PAIR -> {
            st.kind = WP_PAIR

            if (st.blur) requestWallpaperBlur(false)
        }

        id == PRESS_MODE + WP_COLOR -> st.kind = WP_COLOR

        id == PRESS_MODE + WP_GRADIENT -> st.kind = WP_GRADIENT

        id == PRESS_MODE + WP_PHOTO -> pickWallpaperPhoto()

        id == PRESS_BLUR -> {
            st.blur = !st.blur

            if (st.blur) {
                if (st.kind == WP_PHOTO) {
                    requestWallpaperBlur(true)
                } else if (st.kind == WP_PAIR) {
                    requestWallpaperBlur(false)
                }
            }
        }

        id >= PRESS_SWATCH -> {
            val i = id - PRESS_SWATCH

            if (st.kind == WP_COLOR && i in wpColors.indices) {
                st.colorIdx = i
            } else if (st.kind == WP_GRADIENT && i in wpGradients.indices) {
                st.gradIdx = i
            }
        }
    }

    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    invalidate()
}
