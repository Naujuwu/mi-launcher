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
import android.graphics.SweepGradient
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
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
private const val PRESS_SWATCH = 100 // + 0..17
private const val PRESS_RING = 200
private const val PRESS_CLOSE = 201
private const val PRESS_EYE = 202
private const val PRESS_TAB = 210 // + 0..2
private const val PRESS_SAVED = 300 // + posición
private const val PRESS_PLUS = 399
private const val PRESS_PANEL = 500
private const val PRESS_OUTSIDE = 9000
private const val PRESS_SAMPLE = 9001

// Los que se arrastran (>= 2000)
private const val DRAG_BASE = 2000
private const val DRAG_SLIDER = 2000
private const val DRAG_SPECTRUM = 2001
private const val DRAG_GRID = 2002
private const val DRAG_RGB = 2010 // + 0..2

// Panel inferior
private const val SHEET_NONE = 0
private const val SHEET_CHOOSE = 1
private const val SHEET_PICKER = 2

// Lado mayor máximo de los bitmaps que se manejan
private const val WP_MAX_SIDE = 2400

private const val WP_SOURCE_FILE = "wallpaper_source.jpg"
private const val WP_PREFS = "wallpaper"

// 6 x 3 muestras del panel "Choose Color / Choose Gradient"
private val wpSwatches = intArrayOf(
    0xFF4FD8FF.toInt(), 0xFF6EA8FF.toInt(), 0xFFA78BFA.toInt(),
    0xFFC844FF.toInt(), 0xFFEC6FA0.toInt(), 0xFFFF8A7A.toInt(),
    0xFFFFA07A.toInt(), 0xFFFFC070.toInt(), 0xFFFFD56A.toInt(),
    0xFFFFF58E.toInt(), 0xFFEBF08A.toInt(), 0xFFB0DE8A.toInt(),
    0xFFB0C6AA.toInt(), 0xFF9DBBBF.toInt(), 0xFFB9A0BE.toInt(),
    0xFFB8AFA2.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt()
)

private val wpDefaultSaved = intArrayOf(
    0xFF000000.toInt(),
    0xFF0A68FF.toInt(),
    0xFF30C85A.toInt(),
    0xFFFFCC00.toInt(),
    0xFFFF3B30.toInt()
)

// Degradado de reserva (sin acceso al fondo del sistema)
private val wpFallback = intArrayOf(0xFF3A4A5C.toInt(), 0xFF222B36.toInt())

// Cuadrícula del selector: 12 columnas (tonos) x 10 filas
private val wpGridHues = floatArrayOf(
    195f, 220f, 250f, 280f, 330f, 5f, 22f, 40f, 50f, 58f, 68f, 105f
)

private val wpGridRows = arrayOf(
    floatArrayOf(1f, 0.30f),
    floatArrayOf(1f, 0.42f),
    floatArrayOf(1f, 0.58f),
    floatArrayOf(1f, 0.75f),
    floatArrayOf(1f, 1f),
    floatArrayOf(0.70f, 1f),
    floatArrayOf(0.45f, 1f),
    floatArrayOf(0.28f, 1f),
    floatArrayOf(0.14f, 1f)
)

private val wpGridColors: IntArray by lazy {
    val out = IntArray(12 * 10)

    for (col in 0 until 12) {
        // Fila 0: grises, de blanco a negro
        val g = (255f * (1f - col / 11f)).toInt().coerceIn(0, 255)

        out[col] = Color.rgb(g, g, g)

        for (r in 0 until 9) {
            out[(r + 1) * 12 + col] = Color.HSVToColor(
                floatArrayOf(wpGridHues[col], wpGridRows[r][0], wpGridRows[r][1])
            )
        }
    }

    out
}

// Espectro: matiz en horizontal, claro arriba y oscuro abajo
private val wpSpectrumBmp: Bitmap by lazy {
    val sw = 120
    val sh = 80
    val px = IntArray(sw * sh)

    for (y in 0 until sh) {
        for (x in 0 until sw) {
            px[y * sw + x] = wpSpectrumColor(
                (x + 0.5f) / sw,
                (y + 0.5f) / sh
            )
        }
    }

    Bitmap.createBitmap(px, sw, sh, Bitmap.Config.ARGB_8888)
}

private fun wpSpectrumColor(fx: Float, fy: Float): Int {
    val hue = (fx.coerceIn(0f, 0.9999f)) * 360f
    val t = fy.coerceIn(0f, 1f)

    val s: Float
    val v: Float

    if (t < 0.5f) {
        s = t * 2f
        v = 1f
    } else {
        s = 1f
        v = 1f - (t - 0.5f) * 2f
    }

    return Color.HSVToColor(floatArrayOf(hue, s, v))
}

private fun wpMix(a: Int, b: Int, f: Float): Int {
    val k = f.coerceIn(0f, 1f)

    return Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt()
    )
}

// v = 0: lo más claro; 0,5: el color tal cual; 1: casi negro
private fun wpShade(base: Int, v: Float): Int {
    val t = v.coerceIn(0f, 1f)

    return if (t < 0.5f) {
        wpMix(base, Color.WHITE, (0.5f - t) * 1.2f)
    } else {
        wpMix(base, Color.BLACK, (t - 0.5f) * 2f * 0.88f)
    }
}

// Arriba y abajo del degradado
private fun wpGradientColors(base: Int, v: Float): IntArray {
    val top = wpShade(base, v)

    return intArrayOf(top, wpMix(top, Color.BLACK, 0.28f))
}

internal class WallpaperEditState {
    var open = false

    // 0 = cerrada, 1 = abierta del todo
    var t = 0f
    var anim: ValueAnimator? = null

    // Lo que se está viendo
    var kind = WP_PAIR
    var blur = false
    var initialBlur = false

    // Color liso, y base + claridad (0..1) del degradado
    var color = 0xFFF9E87F.toInt()
    var gradBase = 0xFF6EA8FF.toInt()
    var gradV = 0.72f

    // Panel inferior: 0 = oculto, 1 = Choose Color/Gradient, 2 = Colors
    var sheet = SHEET_NONE
    var sheetT = 0f
    var pickerT = 0f
    var tab = 0
    var eyedrop = false
    var specX = -1f
    var specY = -1f

    // Colores guardados con "+"
    val saved = ArrayList<Int>()

    // Fondo actual del sistema y la foto elegida (y sus versiones difuminadas)
    var orig: Bitmap? = null
    var origBlur: Bitmap? = null
    var photo: Bitmap? = null
    var photoBlur: Bitmap? = null

    // Se incrementa al abrir y cerrar: descarta resultados de hilos viejos
    var gen = 0

    var pressId = 0
    var dragId = 0

    // Dónde empezó el toque (tolerancia de movimiento del dedo)
    var downX = 0f
    var downY = 0f

    // Zonas tocables de este fotograma (la última dibujada gana)
    val hitRects = ArrayList<RectF>()
    val hitIds = ArrayList<Int>()

    val panel = RectF()
    val area = RectF()
    val sliderRect = RectF()
    val rgbRects = Array(3) { RectF() }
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
    st.blur = false
    st.initialBlur = false
    st.color = 0xFFF9E87F.toInt()
    st.gradBase = 0xFF6EA8FF.toInt()
    st.gradV = 0.72f
    st.sheet = SHEET_NONE
    st.sheetT = 0f
    st.pickerT = 0f
    st.tab = 0
    st.eyedrop = false
    st.specX = -1f
    st.specY = -1f
    st.pressId = 0
    st.dragId = 0

    // Colores guardados con "+"
    st.saved.clear()

    val savedStr = act.getSharedPreferences(WP_PREFS, Context.MODE_PRIVATE)
        .getString("saved", null)

    if (savedStr != null) {
        for (part in savedStr.split(",")) {
            val v = part.toIntOrNull()

            if (v != null && st.saved.size < 10) st.saved.add(v)
        }
    }

    if (st.saved.isEmpty()) {
        for (v in wpDefaultSaved) st.saved.add(v)
    }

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

    // Entrar: 280 ms; salir: 220 ms, con la curva común
    Motion.standard(a, entering = target > 0f)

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
    val color = st.color
    val grad = wpGradientColors(st.gradBase, st.gradV)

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

private fun WallpaperEditState.addHit(r: RectF, id: Int) {
    hitRects.add(r)
    hitIds.add(id)
}

private fun WallpaperEditState.addHit(r: RectF, id: Int, by: Float) {
    val c = RectF(r)

    c.inset(-by, -by)

    addHit(c, id)
}

private fun HomeView.wpCurrentColor(): Int {
    val st = wallpaperEdit

    return if (st.kind == WP_GRADIENT) st.gradBase else st.color
}

private fun HomeView.wpSetColor(c: Int) {
    val st = wallpaperEdit
    val solid = c or (0xFF shl 24)

    if (st.kind == WP_GRADIENT) st.gradBase = solid else st.color = solid
}

// El panel entra y sale suavemente
private fun HomeView.wpStepSheet() {
    val st = wallpaperEdit

    val showing = st.open &&
        st.sheet != SHEET_NONE &&
        (st.kind == WP_COLOR || st.kind == WP_GRADIENT) &&
        !st.eyedrop

    val sTarget = if (showing) 1f else 0f
    val pTarget = if (st.sheet == SHEET_PICKER) 1f else 0f

    if (st.sheetT != sTarget) {
        st.sheetT += (sTarget - st.sheetT) * 0.3f

        if (abs(sTarget - st.sheetT) < 0.01f) st.sheetT = sTarget

        invalidate()
    }

    if (st.pickerT != pTarget) {
        st.pickerT += (pTarget - st.pickerT) * 0.3f

        if (abs(pTarget - st.pickerT) < 0.01f) st.pickerT = pTarget

        invalidate()
    }
}

internal fun HomeView.drawWallpaperEdit(c: Canvas, t: Float) {
    val st = wallpaperEdit

    val w = width.toFloat()
    val h = height.toFloat()

    wpStepSheet()

    st.hitRects.clear()
    st.hitIds.clear()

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

    val cancelRect = RectF(
        w * 0.095f,
        pillTop,
        w * 0.095f + pillW,
        pillTop + pillH
    )

    val doneRect = RectF(
        w - w * 0.0905f - pillW,
        pillTop,
        w - w * 0.0905f,
        pillTop + pillH
    )

    drawWpPill(c, cancelRect, "Cancel")
    drawWpPill(c, doneRect, "Done")

    st.addHit(cancelRect, PRESS_CANCEL, dp(8f))
    st.addHit(doneRect, PRESS_DONE, dp(8f))

    // ── Barra inferior (medidas de la pantalla de iOS 27, 1179 px) ──
    val r = w * 0.05f
    val circY = h - w * 0.1908f
    val labelY = h - w * 0.109f
    val barTop = circY - r - w * 0.012f

    // ── Tarjeta con la vista previa ──
    val pillBottom = pillTop + pillH
    val topLim = pillBottom + w * 0.06f
    val bottomLim = barTop - w * 0.04f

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

    // ── Pair, Color, Gradient, Photo ──
    val barLive = st.sheetT < 0.5f && !st.eyedrop

    val xs = floatArrayOf(0.1705f, 0.3206f, 0.4716f, 0.6217f)
    val labels = arrayOf("Pair", "Color", "Gradient", "Photo")

    for (k in 0 until 4) {
        val cx = w * xs[k]
        val selected = st.kind == k

        drawWpModeCircle(c, k, cx, circY, r, selected)

        drawWpLabel(c, labels[k], cx, labelY, w, selected)

        if (barLive) {
            st.addHit(
                RectF(
                    cx - w * 0.07f,
                    circY - r - dp(4f),
                    cx + w * 0.07f,
                    labelY + w * 0.03f
                ),
                PRESS_MODE + k
            )
        }
    }

    // Separador
    wpStroke.strokeWidth = w * 0.0036f
    wpStroke.color = 0x66FFFFFF

    c.drawLine(w * 0.7248f, circY - r, w * 0.7248f, circY + r, wpStroke)

    // ── Blur ──
    val bx = w * 0.8295f

    drawWpBlurCircle(c, bx, circY, r, st.blur)

    drawWpLabel(c, "Blur", bx, labelY, w, st.blur)

    if (barLive) {
        st.addHit(
            RectF(
                bx - w * 0.07f,
                circY - r - dp(4f),
                bx + w * 0.07f,
                labelY + w * 0.03f
            ),
            PRESS_BLUR
        )
    }

    // ── Panel Choose Color / Choose Gradient / Colors ──
    drawWpSheet(c, w, h)

    // ── Cuentagotas ──
    if (st.eyedrop) {
        wpText.typeface = SfFont.bold()
        wpText.textSize = w * 0.04f
        wpText.color = Color.WHITE

        val fm = wpText.fontMetrics

        c.drawText(
            "Tap the wallpaper to pick a color",
            w / 2f,
            h - w * 0.12f - (fm.ascent + fm.descent) / 2f,
            wpText
        )
    }

    c.restoreToCount(layer)
}

// Anillo de arcoíris con el color actual dentro (abre "Colors")
private fun HomeView.drawWpRing(c: Canvas, cx: Float, cy: Float, w: Float, color: Int) {
    val r = w * 0.0407f

    wpStroke.shader = SweepGradient(
        cx,
        cy,
        intArrayOf(
            0xFFFF3B30.toInt(),
            0xFFFFCC00.toInt(),
            0xFF30D158.toInt(),
            0xFF32D4DE.toInt(),
            0xFF0A84FF.toInt(),
            0xFFBF5AF2.toInt(),
            0xFFFF3B30.toInt()
        ),
        null
    )

    wpStroke.strokeWidth = w * 0.0095f

    c.drawCircle(cx, cy, r, wpStroke)

    wpStroke.shader = null

    wpFill.shader = null
    wpFill.color = color

    c.drawCircle(cx, cy, r - w * 0.0095f, wpFill)
}

private fun HomeView.drawWpTitle(c: Canvas, text: String, cy: Float, w: Float) {
    wpText.typeface = SfFont.bold()
    wpText.textSize = w * 0.042f
    wpText.color = 0xFF111111.toInt()

    val fm = wpText.fontMetrics

    c.drawText(text, w / 2f, cy - (fm.ascent + fm.descent) / 2f, wpText)
}

private fun HomeView.drawWpSheet(c: Canvas, w: Float, h: Float) {
    val st = wallpaperEdit

    if (st.sheetT < 0.01f) return

    val live = st.sheetT > 0.5f
    val gradient = st.kind == WP_GRADIENT
    val pk = st.pickerT

    val chooseH = if (gradient) w * 0.814f else w * 0.62f
    val pickH = w * 1.389f
    val panelH = chooseH + (pickH - chooseH) * pk

    val baseBottom = h - w * 0.022f
    val slide = (1f - st.sheetT) * (panelH + w * 0.06f)

    val top = baseBottom - panelH + slide
    val bottom = baseBottom + slide
    val left = w * 0.0212f

    st.panel.set(left, top, w - left, bottom)

    val rad = w * 0.095f
    val cur = wpCurrentColor()

    // Cristal
    wpFill.color = Color.WHITE
    wpFill.shader = LinearGradient(
        0f,
        top,
        0f,
        bottom,
        0xF29A9DA8.toInt(),
        0xF2878787.toInt(),
        Shader.TileMode.CLAMP
    )

    c.drawRoundRect(st.panel, rad, rad, wpFill)

    wpFill.shader = null

    wpStroke.strokeWidth = dp(1.5f)
    wpStroke.color = 0x80FFFFFF.toInt()

    c.drawRoundRect(st.panel, rad, rad, wpStroke)

    if (live) st.addHit(st.panel, PRESS_PANEL)

    // ── Choose Color / Choose Gradient ──
    if (pk < 0.99f) {
        val layer = c.saveLayerAlpha(
            st.panel.left,
            st.panel.top,
            st.panel.right,
            st.panel.bottom,
            (255 * (1f - pk)).toInt().coerceIn(0, 255)
        )

        val ringCx = w * 0.1128f
        val ringCy = top + w * 0.0916f

        drawWpRing(c, ringCx, ringCy, w, cur)

        drawWpTitle(c, if (gradient) "Choose Gradient" else "Choose Color", ringCy, w)

        if (live && pk < 0.5f) {
            st.addHit(
                RectF(ringCx - w * 0.05f, ringCy - w * 0.05f, ringCx + w * 0.05f, ringCy + w * 0.05f),
                PRESS_RING
            )
        }

        val sr = w * 0.0407f

        for (i in wpSwatches.indices) {
            val cx = w * (0.1501f + 0.14f * (i % 6))
            val cy = top + w * (0.24f + 0.14f * (i / 6))

            wpFill.shader = null
            wpFill.color = wpSwatches[i]

            c.drawCircle(cx, cy, sr, wpFill)

            wpStroke.strokeWidth = dp(2f)
            wpStroke.color = wpMix(wpSwatches[i], Color.WHITE, 0.35f)

            c.drawCircle(cx, cy, sr - dp(1f), wpStroke)

            if (wpSwatches[i] == cur) {
                wpStroke.strokeWidth = dp(2.5f)
                wpStroke.color = Color.WHITE

                c.drawCircle(cx, cy, sr + dp(4f), wpStroke)
            }

            if (live && pk < 0.5f) {
                st.addHit(
                    RectF(cx - sr, cy - sr, cx + sr, cy + sr),
                    PRESS_SWATCH + i,
                    dp(5f)
                )
            }
        }

        // Claridad del degradado
        if (gradient) {
            val tl = w * 0.1086f
            val tr = w * 0.8914f
            val ty = top + w * 0.674f
            val th = w * 0.0373f

            st.sliderRect.set(tl, ty - th / 2f, tr, ty + th / 2f)

            wpFill.color = Color.WHITE
            wpFill.shader = LinearGradient(
                tl,
                0f,
                tr,
                0f,
                wpShade(st.gradBase, 0f),
                wpShade(st.gradBase, 1f),
                Shader.TileMode.CLAMP
            )

            c.drawRoundRect(st.sliderRect, th / 2f, th / 2f, wpFill)

            wpFill.shader = null

            val tx = tl + (tr - tl) * st.gradV

            wpFill.color = wpShade(st.gradBase, st.gradV)

            c.drawCircle(tx, ty, sr, wpFill)

            wpStroke.strokeWidth = dp(3.5f)
            wpStroke.color = Color.WHITE

            c.drawCircle(tx, ty, sr, wpStroke)

            if (live && pk < 0.5f) {
                st.addHit(
                    RectF(tl - sr, ty - sr * 1.3f, tr + sr, ty + sr * 1.3f),
                    DRAG_SLIDER
                )
            }
        }

        c.restoreToCount(layer)
    }

    // ── Colors (Grid / Spectrum / Sliders) ──
    if (pk > 0.01f) {
        val layer = c.saveLayerAlpha(
            st.panel.left,
            st.panel.top,
            st.panel.right,
            st.panel.bottom,
            (255 * pk).toInt().coerceIn(0, 255)
        )

        val pLive = live && pk > 0.5f

        val btnCy = top + w * 0.0924f
        val br = w * 0.0543f

        // Cerrar y cuentagotas
        for (side in 0..1) {
            val bcx = if (side == 0) w * 0.1128f else w - w * 0.1128f

            wpFill.shader = null
            wpFill.color = 0xCCE4E5E9.toInt()

            c.drawCircle(bcx, btnCy, br, wpFill)

            wpStroke.strokeWidth = dp(1f)
            wpStroke.color = 0x99FFFFFF.toInt()

            c.drawCircle(bcx, btnCy, br, wpStroke)

            SfSymbols.drawFit(
                c,
                if (side == 0) "xmark" else "eyedropper",
                bcx,
                btnCy,
                w * 0.05f,
                0xFF111111.toInt(),
                255,
                0.06f
            )

            if (pLive) {
                st.addHit(
                    RectF(bcx - br, btnCy - br, bcx + br, btnCy + br),
                    if (side == 0) PRESS_CLOSE else PRESS_EYE
                )
            }
        }

        drawWpTitle(c, "Colors", btnCy, w)

        // Pestañas
        val trackL = w * 0.0645f
        val trackR = w * 0.94f
        val trackH = w * 0.0780f
        val trackCy = top + w * 0.2087f
        val seg = (trackR - trackL) / 3f

        wpTmp.set(trackL, trackCy - trackH / 2f, trackR, trackCy + trackH / 2f)

        wpFill.color = 0x2E000000
        c.drawRoundRect(wpTmp, trackH / 2f, trackH / 2f, wpFill)

        val tabNames = arrayOf("Grid", "Spectrum", "Sliders")

        for (i in 0 until 3) {
            val tl = trackL + i * seg

            if (i == st.tab) {
                wpTmp.set(
                    tl + dp(2f),
                    trackCy - trackH / 2f + dp(2f),
                    tl + seg - dp(2f),
                    trackCy + trackH / 2f - dp(2f)
                )

                wpFill.color = Color.WHITE
                c.drawRoundRect(wpTmp, trackH / 2f, trackH / 2f, wpFill)
            }

            wpText.typeface = if (i == st.tab) SfFont.bold() else SfFont.regular()
            wpText.textSize = w * 0.036f
            wpText.color = 0xFF111111.toInt()

            val fm = wpText.fontMetrics

            c.drawText(
                tabNames[i],
                tl + seg / 2f,
                trackCy - (fm.ascent + fm.descent) / 2f,
                wpText
            )

            if (pLive) {
                st.addHit(
                    RectF(tl, trackCy - trackH / 2f, tl + seg, trackCy + trackH / 2f),
                    PRESS_TAB + i
                )
            }
        }

        // Zona principal
        st.area.set(w * 0.0594f, top + w * 0.285f, w * 0.9373f, top + w * 1.0178f)

        val ar = w * 0.045f
        val area = st.area

        when (st.tab) {
            0 -> {
                c.save()

                wpPath.reset()
                wpPath.addRoundRect(area, ar, ar, Path.Direction.CW)

                c.clipPath(wpPath)

                val cw = area.width() / 12f
                val ch = area.height() / 10f

                wpFill.shader = null

                val grid = wpGridColors

                for (row in 0 until 10) {
                    for (col in 0 until 12) {
                        wpFill.color = grid[row * 12 + col]

                        c.drawRect(
                            area.left + col * cw,
                            area.top + row * ch,
                            area.left + (col + 1) * cw + 1f,
                            area.top + (row + 1) * ch + 1f,
                            wpFill
                        )
                    }
                }

                c.restore()

                if (pLive) st.addHit(area, DRAG_GRID)
            }

            1 -> {
                c.save()

                wpPath.reset()
                wpPath.addRoundRect(area, ar, ar, Path.Direction.CW)

                c.clipPath(wpPath)

                wpSrc.set(0, 0, wpSpectrumBmp.width, wpSpectrumBmp.height)

                c.drawBitmap(wpSpectrumBmp, wpSrc, area, wpBmpPaint)

                c.restore()

                if (st.specX >= 0f) {
                    val mx = area.left + st.specX * area.width()
                    val my = area.top + st.specY * area.height()

                    wpFill.shader = null
                    wpFill.color = cur

                    c.drawCircle(mx, my, w * 0.03f, wpFill)

                    wpStroke.strokeWidth = dp(3f)
                    wpStroke.color = Color.WHITE

                    c.drawCircle(mx, my, w * 0.03f, wpStroke)
                }

                if (pLive) st.addHit(area, DRAG_SPECTRUM)
            }

            else -> {
                val names = arrayOf("Red", "Green", "Blue")
                val rowH = area.height() / 3f

                for (i in 0 until 3) {
                    val rt = area.top + i * rowH
                    val value = when (i) {
                        0 -> Color.red(cur)
                        1 -> Color.green(cur)
                        else -> Color.blue(cur)
                    }

                    wpText.typeface = SfFont.bold()
                    wpText.textSize = w * 0.038f
                    wpText.color = 0xFF111111.toInt()
                    wpText.textAlign = Paint.Align.LEFT

                    val fm = wpText.fontMetrics
                    val ly = rt + w * 0.08f - (fm.ascent + fm.descent) / 2f

                    c.drawText(names[i], area.left + w * 0.01f, ly, wpText)

                    wpText.textAlign = Paint.Align.RIGHT
                    wpText.typeface = SfFont.regular()

                    c.drawText(value.toString(), area.right - w * 0.01f, ly, wpText)

                    wpText.textAlign = Paint.Align.CENTER

                    val tl = area.left + w * 0.02f
                    val tr = area.right - w * 0.02f
                    val ty = rt + w * 0.19f
                    val th = w * 0.0373f

                    st.rgbRects[i].set(tl, ty - th / 2f, tr, ty + th / 2f)

                    val c0 = when (i) {
                        0 -> Color.rgb(0, Color.green(cur), Color.blue(cur))
                        1 -> Color.rgb(Color.red(cur), 0, Color.blue(cur))
                        else -> Color.rgb(Color.red(cur), Color.green(cur), 0)
                    }

                    val c1 = when (i) {
                        0 -> Color.rgb(255, Color.green(cur), Color.blue(cur))
                        1 -> Color.rgb(Color.red(cur), 255, Color.blue(cur))
                        else -> Color.rgb(Color.red(cur), Color.green(cur), 255)
                    }

                    wpFill.color = Color.WHITE
                    wpFill.shader = LinearGradient(
                        tl,
                        0f,
                        tr,
                        0f,
                        c0,
                        c1,
                        Shader.TileMode.CLAMP
                    )

                    c.drawRoundRect(st.rgbRects[i], th / 2f, th / 2f, wpFill)

                    wpFill.shader = null

                    val tx = tl + (tr - tl) * (value / 255f)
                    val tr2 = w * 0.0407f

                    wpFill.color = cur

                    c.drawCircle(tx, ty, tr2, wpFill)

                    wpStroke.strokeWidth = dp(3.5f)
                    wpStroke.color = Color.WHITE

                    c.drawCircle(tx, ty, tr2, wpStroke)

                    if (pLive) {
                        st.addHit(
                            RectF(tl - tr2, ty - tr2 * 1.3f, tr + tr2, ty + tr2 * 1.3f),
                            DRAG_RGB + i
                        )
                    }
                }
            }
        }

        // Separador
        wpStroke.strokeWidth = dp(1f)
        wpStroke.color = 0x33000000

        c.drawLine(
            w * 0.0594f,
            top + w * 1.0636f,
            w * 0.94f,
            top + w * 1.0636f,
            wpStroke
        )

        // Color actual
        wpTmp.set(
            w * 0.0594f,
            top + w * 1.117f,
            w * 0.2494f,
            top + w * 1.308f
        )

        wpFill.color = cur

        c.drawRoundRect(wpTmp, w * 0.047f, w * 0.047f, wpFill)

        // Colores guardados y "+"
        val sr = w * 0.0365f

        val total = if (st.saved.size < 10) st.saved.size + 1 else st.saved.size

        for (i in 0 until total) {
            val cx = w * (0.3808f + 0.117f * (i % 5))
            val cy = top + w * (1.1536f + 0.1009f * (i / 5))

            if (i < st.saved.size) {
                wpFill.color = st.saved[i]

                c.drawCircle(cx, cy, sr, wpFill)

                wpStroke.strokeWidth = dp(1f)
                wpStroke.color = 0x40FFFFFF

                c.drawCircle(cx, cy, sr, wpStroke)

                if (pLive) {
                    st.addHit(
                        RectF(cx - sr, cy - sr, cx + sr, cy + sr),
                        PRESS_SAVED + i,
                        dp(4f)
                    )
                }
            } else {
                wpFill.color = 0xFFE5E5EA.toInt()

                c.drawCircle(cx, cy, sr, wpFill)

                SfSymbols.drawFit(
                    c,
                    "plus",
                    cx,
                    cy,
                    sr * 0.9f,
                    0xFF111111.toInt(),
                    255,
                    0.08f
                )

                if (pLive) {
                    st.addHit(
                        RectF(cx - sr, cy - sr, cx + sr, cy + sr),
                        PRESS_PLUS,
                        dp(4f)
                    )
                }
            }
        }

        c.restoreToCount(layer)
    }
}

// Fondo de la tarjeta según lo elegido
private fun HomeView.drawWpBackground(c: Canvas, dest: RectF) {
    val st = wallpaperEdit

    // Con el cuentagotas se ve la imagen de la que se toma el color
    if (st.eyedrop) {
        val src = st.photo ?: st.orig

        if (src != null) {
            drawWpCover(c, src, dest)
            return
        }
    }

    when (st.kind) {
        WP_COLOR -> {
            wpFill.shader = null
            wpFill.color = st.color

            c.drawRect(dest, wpFill)
        }

        WP_GRADIENT -> {
            drawWpGradient(c, dest, wpGradientColors(st.gradBase, st.gradV))
        }

        else -> {
            val bmp = wpCurrentBitmap()

            if (bmp != null) {
                drawWpCover(c, bmp, dest)
            } else {
                // Sin acceso al fondo del sistema (o todavía cargando)
                drawWpGradient(c, dest, wpFallback)
            }
        }
    }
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
                    wpFallback[0],
                    wpFallback[1],
                    Shader.TileMode.CLAMP
                )

                c.drawCircle(cx, cy, inner, wpFill)

                wpFill.shader = null
            }
        }

        WP_COLOR -> {
            wpFill.shader = null
            wpFill.color = st.color

            c.drawCircle(cx, cy, inner, wpFill)
        }

        WP_GRADIENT -> {
            val g = wpGradientColors(st.gradBase, st.gradV)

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

// ───────────── Toques ─────────────

// Qué hay bajo el dedo (incluye "fuera del panel" y "tarjeta" con el cuentagotas)
private fun HomeView.wpPressAt(x: Float, y: Float): Int {
    val st = wallpaperEdit

    for (i in st.hitRects.indices.reversed()) {
        if (st.hitRects[i].contains(x, y)) return st.hitIds[i]
    }

    // Sin acierto exacto: se acepta un toque que cayó muy cerca del borde de
    // un botón (el dedo es más grande que el botón dibujado)
    val m = dp(6f)

    for (i in st.hitRects.indices.reversed()) {
        val r = st.hitRects[i]

        if (
            x >= r.left - m && x <= r.right + m &&
            y >= r.top - m && y <= r.bottom + m
        ) {
            return st.hitIds[i]
        }
    }

    if (st.eyedrop) {
        return if (wpCard.contains(x, y)) PRESS_SAMPLE else PRESS_OUTSIDE
    }

    if (st.sheetT > 0.5f) return PRESS_OUTSIDE

    return 0
}

// Color del píxel de la imagen que hay bajo el dedo (cuentagotas)
private fun HomeView.wpSampleAt(x: Float, y: Float): Int? {
    val st = wallpaperEdit
    val bmp = st.photo ?: st.orig ?: return null

    wpCoverRect(bmp.width, bmp.height, wpCard.width() / wpCard.height(), wpSrc)

    val fx = ((x - wpCard.left) / wpCard.width()).coerceIn(0f, 0.999f)
    val fy = ((y - wpCard.top) / wpCard.height()).coerceIn(0f, 0.999f)

    val px = (wpSrc.left + fx * wpSrc.width()).toInt().coerceIn(0, bmp.width - 1)
    val py = (wpSrc.top + fy * wpSrc.height()).toInt().coerceIn(0, bmp.height - 1)

    return bmp.getPixel(px, py)
}

private fun HomeView.wpApplyDrag(id: Int, x: Float, y: Float) {
    val st = wallpaperEdit

    when {
        id == DRAG_SLIDER -> {
            val r = st.sliderRect

            st.gradV = ((x - r.left) / r.width()).coerceIn(0f, 1f)
        }

        id == DRAG_SPECTRUM -> {
            val a = st.area

            st.specX = ((x - a.left) / a.width()).coerceIn(0f, 1f)
            st.specY = ((y - a.top) / a.height()).coerceIn(0f, 1f)

            wpSetColor(wpSpectrumColor(st.specX, st.specY))
        }

        id == DRAG_GRID -> {
            val a = st.area

            val col = (((x - a.left) / a.width()) * 12f).toInt().coerceIn(0, 11)
            val row = (((y - a.top) / a.height()) * 10f).toInt().coerceIn(0, 9)

            wpSetColor(wpGridColors[row * 12 + col])
        }

        id >= DRAG_RGB && id < DRAG_RGB + 3 -> {
            val i = id - DRAG_RGB
            val r = st.rgbRects[i]
            val v = (((x - r.left) / r.width()) * 255f).toInt().coerceIn(0, 255)

            val cur = wpCurrentColor()

            val nr = if (i == 0) v else Color.red(cur)
            val ng = if (i == 1) v else Color.green(cur)
            val nb = if (i == 2) v else Color.blue(cur)

            wpSetColor(Color.rgb(nr, ng, nb))
        }
    }

    invalidate()
}

internal fun HomeView.handleWallpaperEditTouch(e: MotionEvent): Boolean {
    val st = wallpaperEdit

    // Un toque se mantiene aunque el dedo se mueva un poco: antes bastaba un
    // píxel fuera del botón para que el toque se perdiera
    val tapSlop = touchSlop * 2.5f

    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            st.pressId = 0
            st.dragId = 0
            st.downX = e.x
            st.downY = e.y

            if (st.open) {
                val id = wpPressAt(e.x, e.y)

                if (id >= DRAG_BASE && id < PRESS_OUTSIDE) {
                    st.dragId = id
                    wpApplyDrag(id, e.x, e.y)
                } else {
                    st.pressId = id
                }
            }
        }

        MotionEvent.ACTION_MOVE -> {
            if (st.dragId != 0) {
                wpApplyDrag(st.dragId, e.x, e.y)
            } else if (
                st.pressId != 0 &&
                (abs(e.x - st.downX) > tapSlop ||
                    abs(e.y - st.downY) > tapSlop)
            ) {
                // Solo si el dedo se aleja de verdad deja de ser un toque
                st.pressId = 0
            }
        }

        MotionEvent.ACTION_UP -> {
            val id = st.pressId

            st.pressId = 0
            st.dragId = 0

            if (
                st.open &&
                id != 0 &&
                abs(e.x - st.downX) <= tapSlop &&
                abs(e.y - st.downY) <= tapSlop
            ) {
                onWallpaperPress(id, st.downX, st.downY)
            }
        }

        MotionEvent.ACTION_CANCEL -> {
            st.pressId = 0
            st.dragId = 0
        }
    }

    return true
}

private fun HomeView.wpSaveColors() {
    val st = wallpaperEdit

    act.getSharedPreferences(WP_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString("saved", st.saved.joinToString(","))
        .apply()
}

private fun HomeView.onWallpaperPress(id: Int, x: Float, y: Float) {
    val st = wallpaperEdit

    when {
        id == PRESS_CANCEL -> closeWallpaperEdit()

        id == PRESS_DONE -> {
            applyWallpaper()
            closeWallpaperEdit()
        }

        id == PRESS_MODE + WP_PAIR -> {
            st.kind = WP_PAIR
            st.sheet = SHEET_NONE

            if (st.blur) requestWallpaperBlur(false)
        }

        id == PRESS_MODE + WP_COLOR -> {
            st.kind = WP_COLOR
            st.sheet = SHEET_CHOOSE
        }

        id == PRESS_MODE + WP_GRADIENT -> {
            st.kind = WP_GRADIENT
            st.sheet = SHEET_CHOOSE
        }

        id == PRESS_MODE + WP_PHOTO -> {
            st.sheet = SHEET_NONE
            pickWallpaperPhoto()
        }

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

        id == PRESS_RING -> st.sheet = SHEET_PICKER

        id == PRESS_CLOSE -> st.sheet = SHEET_CHOOSE

        id == PRESS_EYE -> {
            // Solo si hay una imagen de la que sacar el color
            if ((st.photo ?: st.orig) != null) st.eyedrop = true
        }

        id == PRESS_SAMPLE -> {
            val col = wpSampleAt(x, y)

            if (col != null) wpSetColor(col)

            st.eyedrop = false
        }

        id == PRESS_OUTSIDE -> {
            if (st.eyedrop) st.eyedrop = false else st.sheet = SHEET_NONE
        }

        id >= PRESS_TAB && id < PRESS_TAB + 3 -> st.tab = id - PRESS_TAB

        id >= PRESS_SAVED && id < PRESS_SAVED + 10 -> {
            val i = id - PRESS_SAVED

            if (i in st.saved.indices) wpSetColor(st.saved[i])
        }

        id == PRESS_PLUS -> {
            val cur = wpCurrentColor() or (0xFF shl 24)

            if (!st.saved.contains(cur) && st.saved.size < 10) {
                st.saved.add(cur)
                wpSaveColors()
            }
        }

        id >= PRESS_SWATCH && id < PRESS_SWATCH + wpSwatches.size -> {
            wpSetColor(wpSwatches[id - PRESS_SWATCH])
        }
    }

    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    invalidate()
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
