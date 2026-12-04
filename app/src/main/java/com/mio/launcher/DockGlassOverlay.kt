package com.naujuwu.launcher // <-- conserva el package que ya tienes en tu archivo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.AttributeSet
import android.view.View
import androidx.annotation.RequiresApi

/**
 * Vidrio del dock / carpetas / widgets SIN Dialog ni blur de ventana.
 *
 * Cómo funciona (cada frame):
 *  1. Se redibuja en un Bitmap del tamaño de la pantalla el fondo SIN vidrio
 *     (wallpaper + páginas) llamando a [BackdropSource.drawBackdrop].
 *  2. Ese bitmap se desenfoca UNA vez con RenderEffect.createBlurEffect (API 31+)
 *     dentro de un RenderNode (canvas fuera de pantalla).
 *  3. Se dibuja ese resultado recortado con el rectángulo ACTUAL de cada forma
 *     (rect + pageOffset). Si la página se mueve, el recorte se mueve.
 *  4. Encima va el tinte (0x38FFFFFF) y el borde (WidgetRimDrawable).
 *
 * Integración en HomeView:
 *  - Este overlay debe ocupar toda la pantalla (0,0) y estar por encima de wallpaper/páginas
 *    y por debajo de los iconos del dock, carpetas y widgets.
 *  - overlay.backdropSource = BackdropSource { canvas -> dibuja wallpaper + páginas aquí.
 *      NO dibujes el dock, las carpetas, los widgets ni este overlay (si no, se recursa). }
 *  - En cada scroll / animación de página: overlay.pageOffsetX = ...; (el setter invalida).
 *    Si algo se mueve sin tocar pageOffset, llama overlay.invalidate() en cada frame.
 */
class DockGlassOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** HomeView dibuja aquí el fondo (wallpaper + páginas, sin vidrio). */
    fun interface BackdropSource {
        fun drawBackdrop(canvas: Canvas)
    }

    /**
     * Una pieza de vidrio. [rect] en coordenadas de pantalla SIN pageOffset
     * (puedes mutarlo en cada layout). Si [followsPage] es true se le suma pageOffset;
     * pon false para piezas fijas (p. ej. el dock si no se desliza con la página).
     */
    class GlassShape(
        val rect: RectF,
        val cornerRadius: Float,
        val followsPage: Boolean = true
    ) {
        internal var rim: Drawable? = null
    }

    var backdropSource: BackdropSource? = null
        set(value) {
            field = value
            invalidate()
        }

    var pageOffsetX: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var pageOffsetY: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Radio del desenfoque en dp. */
    var blurRadiusDp: Float = 24f
        set(value) {
            field = value
            configureBlur()
            invalidate()
        }

    private var shapes: List<GlassShape> = emptyList()

    // Backdrop (se reutiliza, no se crea uno nuevo por frame)
    private var backdrop: Bitmap? = null
    private var backdropCanvas: Canvas? = null

    // Blur API 31+ (aislado para no cargar clases nuevas en APIs viejas)
    private var blurLayer: BlurLayer? = null

    // Fallback < API 31: mini-bitmap reescalado (desenfoque barato)
    private var smallBitmap: Bitmap? = null
    private var smallCanvas: Canvas? = null

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = TINT_COLOR
    }

    private val glassPath = Path()
    private val tmpRect = RectF()
    private val fullRect = Rect()
    private val smallRect = Rect()

    fun setShapes(newShapes: List<GlassShape>) {
        shapes = newShapes
        newShapes.forEach { it.rim = createRim(it.cornerRadius) }
        invalidate()
    }

    /**
     * Ajusta esta línea a la firma real de tu WidgetRimDrawable.
     * Es el borde: se queda tal cual, no forma parte del blur.
     */
    private fun createRim(cornerRadius: Float): Drawable =
        WidgetRimDrawable(context, cornerRadius)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        backdrop?.recycle()
        smallBitmap?.recycle()
        backdrop = null
        smallBitmap = null
        backdropCanvas = null
        smallCanvas = null
        if (w <= 0 || h <= 0) return

        val bw = (w * BITMAP_SCALE).toInt().coerceAtLeast(1)
        val bh = (h * BITMAP_SCALE).toInt().coerceAtLeast(1)
        backdrop = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also {
            backdropCanvas = Canvas(it)
        }
        smallBitmap = Bitmap.createBitmap(
            (w / FALLBACK_DOWNSAMPLE).coerceAtLeast(1),
            (h / FALLBACK_DOWNSAMPLE).coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        ).also { smallCanvas = Canvas(it) }

        fullRect.set(0, 0, w, h)
        smallRect.set(0, 0, smallBitmap!!.width, smallBitmap!!.height)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            blurLayer = BlurLayer()
            configureBlur()
        }
    }

    private fun configureBlur() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && width > 0 && height > 0) {
            blurLayer?.setup(width, height, blurRadiusDp * resources.displayMetrics.density)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val source = backdropSource ?: return
        val bmp = backdrop ?: return
        val bmpCanvas = backdropCanvas ?: return
        if (shapes.isEmpty()) return

        // 1) Fondo NUEVO cada frame (wallpaper + páginas en su posición actual, sin vidrio).
        bmpCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        bmpCanvas.save()
        bmpCanvas.scale(BITMAP_SCALE, BITMAP_SCALE)
        source.drawBackdrop(bmpCanvas)
        bmpCanvas.restore()

        // 2) Recorte actual = unión de todas las formas (rect + pageOffset).
        glassPath.rewind()
        for (s in shapes) {
            currentRect(s, tmpRect)
            glassPath.addRoundRect(tmpRect, s.cornerRadius, s.cornerRadius, Path.Direction.CW)
        }

        // 3) Blur una sola vez, recortado a las formas.
        canvas.save()
        canvas.clipPath(glassPath)
        val layer = blurLayer
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            layer != null && canvas.isHardwareAccelerated
        ) {
            layer.record(bmp, fullRect, bitmapPaint)
            layer.drawInto(canvas)
        } else {
            drawFallbackBlur(canvas, bmp)
        }
        canvas.restore()

        // 4) Tinte + borde (siguen igual).
        for (s in shapes) {
            currentRect(s, tmpRect)
            canvas.drawRoundRect(tmpRect, s.cornerRadius, s.cornerRadius, tintPaint)
            s.rim?.let { rim ->
                rim.setBounds(
                    tmpRect.left.toInt(),
                    tmpRect.top.toInt(),
                    tmpRect.right.toInt(),
                    tmpRect.bottom.toInt()
                )
                rim.draw(canvas)
            }
        }
    }

    private fun currentRect(s: GlassShape, out: RectF) {
        out.set(s.rect)
        if (s.followsPage) out.offset(pageOffsetX, pageOffsetY)
    }

    private fun drawFallbackBlur(canvas: Canvas, bmp: Bitmap) {
        val sb = smallBitmap ?: return
        val sc = smallCanvas ?: return
        sc.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        sc.drawBitmap(bmp, null, smallRect, bitmapPaint)
        canvas.drawBitmap(sb, null, fullRect, bitmapPaint)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        backdrop?.recycle()
        smallBitmap?.recycle()
        backdrop = null
        smallBitmap = null
        backdropCanvas = null
        smallCanvas = null
        blurLayer = null
    }

    private companion object {
        const val TINT_COLOR = 0x38FFFFFF
        /** 1f = tamaño de pantalla. Bájalo (p. ej. 0.5f) si necesitas más rendimiento. */
        const val BITMAP_SCALE = 1f
        const val FALLBACK_DOWNSAMPLE = 8
    }
}

/** RenderNode + RenderEffect (API 31+). El nodo desenfoca el bitmap completo una vez. */
@RequiresApi(Build.VERSION_CODES.S)
private class BlurLayer {
    private val node = RenderNode("dock-glass-blur")

    fun setup(width: Int, height: Int, radiusPx: Float) {
        node.setPosition(0, 0, width, height)
        node.setRenderEffect(
            RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
        )
    }

    fun record(bitmap: Bitmap, dst: Rect, paint: Paint) {
        val c = node.beginRecording(dst.width(), dst.height())
        c.drawBitmap(bitmap, null, dst, paint)
        node.endRecording()
    }

    fun drawInto(canvas: Canvas) {
        canvas.drawRenderNode(node)
    }
}
