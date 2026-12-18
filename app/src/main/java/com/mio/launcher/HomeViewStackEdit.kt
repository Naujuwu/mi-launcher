package com.mio.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.appwidget.AppWidgetHostView
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pantalla "Edit Stack" (estilo iOS 26).
 *
 * Se abre desde el menú de una pila de widgets ("Edit Stack"):
 *  - fondo desenfocado (blur real de la ventana en Android 12+)
 *  - botones "+" (añadir un widget a la pila) y "✓" (terminar) arriba
 *  - contenedor de cristal con los widgets de la pila en vertical,
 *    cada uno con su "−" para quitarlo y su nombre debajo
 *  - puntos de página a la derecha
 *  - "Smart Rotate" y "Widget Suggestions" abajo (se guardan, activado
 *    por defecto)
 *
 * Medidas tomadas de una captura de iOS de 1179 px de ancho; todo se
 * escala con s = ancho / 1179.
 *
 * Enlaces con HomeViewWidgets.kt:
 *  - editStack(leader)  → openStackEditor(leader)
 *  - finishAdd(...)     → stackEditorAfterAdd(item)
 *  - removeWidget y saveMeta pasan a ser internal
 * Y con HomeViewEdit.kt: el "+" normal borra StackEditState.addTarget.
 */

// Claves del cristal de Stack Edit (el contenedor y las píldoras + / ✓)
private const val SE_GLASS_BOX = 31
private const val SE_GLASS_PILL = 32

// Pila a la que irá el próximo widget que se añada desde el "+" de esta
// pantalla (−1 = ninguna, el widget va suelto a la página como siempre)
internal object StackEditState {
    var addTarget = -1

    // La pantalla está abierta (la barra de estado se oculta)
    var open = false

    // 0..1: cuánto está desenfocado el inicio de detrás
    var blur = 0f
}

// Desenfoca el inicio entero mientras se edita la pila: los iconos y el
// dock los desenfoca HomeView.onDraw (igual que con una carpeta abierta) y
// aquí se desenfocan los widgets y su capa de etiquetas
internal fun HomeWidgets.applyStackBlur(p: Float) {
    StackEditState.blur = p

    if (Build.VERSION.SDK_INT >= 31) {
        val fx = if (p > 0.01f) {
            val r = max(0.1f, home.dp(26f) * p)

            RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
        } else {
            null
        }

        layer.setRenderEffect(fx)
        root.dragOverlay.setRenderEffect(fx)
    }

    home.invalidate()
}

internal fun HomeWidgets.openStackEditor(leader: WidgetItem) {
    StackEditor(this, leader).show()
}

// Lo llama finishAdd tras crear un widget nuevo. Si venía del "+" de
// Edit Stack, lo mete en esa pila y vuelve a abrir la pantalla.
// Devuelve true si lo ha metido en la pila.
internal fun HomeWidgets.stackEditorAfterAdd(item: WidgetItem): Boolean {
    val targetId = StackEditState.addTarget

    StackEditState.addTarget = -1

    if (targetId < 0) return false

    val t = items[targetId] ?: return false

    if (t === item || t.stackLeader >= 0) return false

    val store = home.store
    val slot = store.widgetSlot(item.id)

    // El widget nuevo deja sus casillas: ahora vive en la pila
    for (cells in store.pages) {
        for (i in cells.indices) {
            if (cells[i] == slot) cells[i] = null
        }
    }

    if (t.stack.isEmpty()) t.stack.add(t.id)

    t.stack.add(item.id)
    t.active = t.stack.size - 1
    t.scroll = 0f

    // Todos los miembros de una pila tienen el tamaño de la pila
    item.cw = t.cw
    item.ch = t.ch
    item.stackLeader = t.id
    item.stack.clear()
    item.scroll = 0f

    home.currentPage = store.trimEmptyPages(home.currentPage)

    store.save()
    saveMeta()

    refreshPlacements()

    if (t.page >= 0 && t.page != home.currentPage) {
        home.animateToPage(t.page)
    }

    layer.invalidate()
    home.invalidate()

    home.postDelayed({ openStackEditor(t) }, 350L)

    return true
}

private class StackEditor(
    private val w: HomeWidgets,
    leader: WidgetItem
) {
    private val home = w.home
    private val ctx: Context = home.act

    private val prefs =
        ctx.getSharedPreferences("layout", Context.MODE_PRIVATE)

    // Widgets de la pila, de arriba abajo
    private val ids = ArrayList<Int>(
        if (leader.stack.size > 1) leader.stack else listOf(leader.id)
    )

    private val snaps = HashMap<Int, Bitmap?>()
    private val startIndex = leader.active.coerceIn(0, max(0, ids.size - 1))

    // Widgets sugeridos para esta pila (HomeViewStackSmart.kt)
    private var sugg: List<StackSuggestion> = emptyList()

    private var smartRotate = prefs.getBoolean(KEY_ROTATE, true)
    private var suggestions = prefs.getBoolean(KEY_SUGGEST, true)

    private var dialog: Dialog? = null
    private var view: EditorView? = null
    private var closing = false

    // Velo negro, como el del menú contextual (MENU_SCRIM_ALPHA = 0x40)
    // Importante: empieza con alpha 0. Android decide si la ventana es
    // translúcida según la opacidad del fondo en el momento de ponerlo; con
    // un negro opaco la ventana salía opaca y todo se veía negro
    private val tintDrawable = ColorDrawable(Color.BLACK).apply { alpha = 0 }

    // Desenfoque real de lo que hay detrás (también el fondo de pantalla)
    private val blurOk: Boolean = Build.VERSION.SDK_INT >= 31 && try {
        (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
            .isCrossWindowBlurEnabled
    } catch (e: Throwable) {
        false
    }

    fun show() {
        if (ids.isEmpty()) return

        for (id in ids) snaps[id] = snapshot(w.items[id])

        sugg = try {
            leaderNow()?.let { w.stackSuggestions(it) } ?: emptyList()
        } catch (e: Throwable) {
            emptyList()
        }

        val d = Dialog(ctx, android.R.style.Theme_Translucent_NoTitleBar)
        val v = EditorView(ctx)

        d.setContentView(
            v,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        d.setCanceledOnTouchOutside(false)

        d.setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_BACK) {
                if (ev.action == KeyEvent.ACTION_UP) close()
                true
            } else {
                false
            }
        }

        val win = d.window

        if (win != null) {
            win.setFormat(PixelFormat.TRANSLUCENT)
            win.setBackgroundDrawable(tintDrawable)
            win.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            win.setWindowAnimations(0)
            // Sin estos flags Android ignora los colores y pinta las
            // barras de negro
            win.clearFlags(
                WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                    WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
            )
            win.addFlags(
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            )

            win.statusBarColor = Color.TRANSPARENT
            win.navigationBarColor = Color.TRANSPARENT

            if (Build.VERSION.SDK_INT >= 29) {
                win.isStatusBarContrastEnforced = false
                win.isNavigationBarContrastEnforced = false
            }

            // Iconos blancos de las barras sobre el velo oscuro
            WindowCompat.getInsetsController(win, win.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }

            if (Build.VERSION.SDK_INT >= 30) {
                win.setDecorFitsSystemWindows(false)
            } else {
                @Suppress("DEPRECATION")
                win.decorView.systemUiVisibility =
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            }

            if (Build.VERSION.SDK_INT >= 28) {
                val lp = win.attributes

                lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams
                        .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES

                win.attributes = lp
            }

            applyBackdrop(win, 0f)
        }

        dialog = d
        view = v

        StackEditState.open = true

        d.show()

        // La barra de estado se oculta mientras se muestra la pantalla
        if (win != null) {
            try {
                WindowCompat.getInsetsController(win, win.decorView).apply {
                    systemBarsBehavior =
                        WindowInsetsControllerCompat
                            .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.statusBars())
                }
            } catch (e: Throwable) {
                // Sin control de barras: se deja como está
            }
        }

        v.animateIn()

        for (delay in longArrayOf(300L, 900L, 2000L)) {
            v.postDelayed({ refreshSnapshots() }, delay)
        }
    }

    private fun applyBackdrop(win: Window, p: Float) {
        if (blurOk && Build.VERSION.SDK_INT >= 31) {
            // Blur de la ventana: desenfoca todo lo de detrás, fondo incluido,
            // con el velo suave del menú contextual
            tintDrawable.alpha = (MENU_SCRIM_ALPHA * p).roundToInt()
            win.setBackgroundBlurRadius((home.dp(40f) * p).roundToInt())
        } else {
            // Sin blur de ventana: se desenfoca el inicio por dentro
            // (HomeView.onDraw y la capa de widgets) y el velo es más oscuro
            tintDrawable.alpha = (0x66 * p).roundToInt()
            w.applyStackBlur(p)
        }
    }

    private fun close(after: (() -> Unit)? = null) {
        if (closing) return

        closing = true

        val v = view

        if (v == null) {
            finish(after)
            return
        }

        v.animateOut { finish(after) }
    }

    private fun finish(after: (() -> Unit)?) {
        try {
            dialog?.dismiss()
        } catch (e: Throwable) {
            // la ventana ya no estaba
        }

        dialog = null
        view = null

        StackEditState.open = false
        w.applyStackBlur(0f)

        for (b in snaps.values) b?.recycle()
        snaps.clear()

        w.layer.invalidate()
        home.invalidate()

        after?.invoke()
    }

    // El líder actual: al quitar widgets puede pasar a otro miembro
    private fun leaderNow(): WidgetItem? {
        for (id in ids) {
            val m = w.items[id] ?: continue

            if (m.stackLeader < 0) return m
        }

        for (id in ids) {
            val m = w.items[id] ?: continue

            return m
        }

        return null
    }

    // Foto del widget tal como se ve ahora (sirve aunque esté oculto en
    // la pila, porque sigue teniendo su tamaño)
    private val snapRect = RectF()

    // Foto del widget tal como se ve ahora (sirve aunque esté oculto en
    // la pila, porque sigue teniendo su tamaño). Un widget recién añadido
    // aún no tiene el tamaño del hueco (nace de 10 x 10 px), así que se mide
    // y se coloca aquí al tamaño real antes de fotografiarlo; si no, salía
    // una miniatura estirada y borrosa
    private fun snapshot(item: WidgetItem?): Bitmap? {
        item ?: return null

        val v = item.view ?: return null

        if (item.fallback) return null

        var tw = 0
        var th = 0

        val lead = leaderNow()

        if (lead != null && w.baseRect(lead, snapRect)) {
            tw = snapRect.width().roundToInt()
            th = snapRect.height().roundToInt()
        }

        if (tw <= 1 || th <= 1) {
            tw = v.width
            th = v.height
        }

        if (tw <= 1 || th <= 1) return null

        return try {
            if (v.width != tw || v.height != th) {
                v.measure(
                    View.MeasureSpec.makeMeasureSpec(tw, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(th, View.MeasureSpec.EXACTLY)
                )

                v.layout(0, 0, tw, th)

                if (v is AppWidgetHostView) {
                    val density = ctx.resources.displayMetrics.density
                    val wd = (tw / density).roundToInt().coerceAtLeast(1)
                    val hd = (th / density).roundToInt().coerceAtLeast(1)

                    v.updateAppWidgetSize(Bundle(), wd, hd, wd, hd)
                }
            }

            val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)

            v.draw(Canvas(bmp))

            bmp
        } catch (e: Throwable) {
            null
        }
    }

    // Vuelve a fotografiar los widgets: los recién añadidos tardan un
    // momento en cargar su contenido
    private fun refreshSnapshots() {
        if (closing || view == null) return

        for (id in ids) {
            val fresh = snapshot(w.items[id]) ?: continue

            snaps[id]?.recycle()
            snaps[id] = fresh
        }

        view?.invalidate()
    }

    private fun addToStack() {
        val l = leaderNow() ?: return

        StackEditState.addTarget = l.id

        close { home.openWidgetSheet() }
    }

    private fun toggleRotate() {
        smartRotate = !smartRotate

        prefs.edit().putBoolean(KEY_ROTATE, smartRotate).apply()
    }

    private fun toggleSuggest() {
        suggestions = !suggestions

        prefs.edit().putBoolean(KEY_SUGGEST, suggestions).apply()

        view?.onCountChanged()
    }

    // Tarjetas de la lista: los widgets de la pila y, con Widget Suggestions
    // activado, las sugerencias al final
    private fun cardCount(): Int =
        ids.size + (if (suggestions) sugg.size else 0)

    // "+" verde de una sugerencia: se añade a la pila con el mismo flujo que
    // el "+" de arriba (permiso de Android y configuración incluidos)
    private fun addSuggestion(sg: StackSuggestion) {
        val l = leaderNow() ?: return

        StackEditState.addTarget = l.id

        close { w.addFromProvider(sg.info, l.cw, l.ch) }
    }

    // ───────────── La pantalla ─────────────

    private inner class EditorView(c: Context) : View(c) {

        private var s = 1f

        private val plusRect = RectF()
        private val checkRect = RectF()
        private val box = RectF()
        private val boxPath = Path()
        private val cardPath = Path()

        // El bitmap del widget se pinta con un BitmapShader sobre la forma
        // squircle: el borde sale con antialias y sin capas intermedias
        private val shaderPaint = Paint(
            Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG
        )
        private val shaderMatrix = Matrix()
        private val srcRect = RectF()

        private var boxRad = 0f
        private var cardW = 0f
        private var cardH = 0f
        private var cardRad = 0f
        private var pitch = 0f
        private var padTop = 0f

        private var circleR = 0f
        private var circleY = 0f
        private var circle1X = 0f
        private var circle2X = 0f

        // Desplazamiento de la lista (0 = primer widget arriba)
        private var listY = 0f
        private var scrollAnim: ValueAnimator? = null

        // Aparición / cierre
        private var progress = 0f

        // Al quitar un widget: el que se desvanece y el hueco que se cierra
        private var removingIdx = -1
        private var removeP = 0f
        private var gapIndex = -1
        private var gapOff = 0f

        private val boxFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val boxRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val pillFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pillRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val bmpPaint = Paint(
            Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG
        )
        private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val minusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val iconRect = RectF()
        private val plusMark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val sugBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF34C759.toInt()
        }
        private val plusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val circleRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = SfFont.medium()
        }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = SfFont.bold()
        }
        private val stateText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE6FFFFFF.toInt()
            textAlign = Paint.Align.CENTER
            typeface = SfFont.regular()
        }
        private val holderText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF6B6B70.toInt()
            textAlign = Paint.Align.CENTER
            typeface = SfFont.medium()
        }

        private val tmp = RectF()

        private var downX = 0f
        private var downY = 0f
        private var lastY = 0f
        private var dragging = false
        private var tracker: VelocityTracker? = null
        private val slop = ViewConfiguration.get(c).scaledTouchSlop

        private fun maxScroll(): Float = max(0f, (cardCount() - 1) * pitch)

        fun onCountChanged() {
            if (listY > maxScroll()) scrollTo(maxScroll())

            invalidate()
        }

        override fun onSizeChanged(nw: Int, nh: Int, ow: Int, oh: Int) {
            super.onSizeChanged(nw, nh, ow, oh)

            s = nw / 1179f

            // Mismas medidas y altura que las píldoras Edit / Done del
            // modo de edición (72 x 32 dp, margen 32 dp)
            val iconTop = home.gridTop +
                (home.cellH - home.iconSize - home.dp(18f)) / 2f

            val clear = iconTop - home.dp(16f)

            val topY = if (!home.editControlsTop.isNaN()) {
                home.editControlsTop
            } else {
                max(home.dp(6f), clear / 2f - home.dp(16f))
            }

            val pw = home.dp(EDIT_PILL_WIDTH_DP)
            val ph = home.dp(EDIT_PILL_HEIGHT_DP)
            val pm = home.dp(EDIT_PILL_MARGIN_DP)

            plusRect.set(pm, topY, pm + pw, topY + ph)
            checkRect.set(nw - pm - pw, topY, nw - pm, topY + ph)

            // Tamaño de las tarjetas: como el widget de la pila. Se mide el
            // rectángulo real del widget en su página (baseRect); lastW y
            // lastH solo son el plan B, porque pueden valer -1 o estar
            // desfasados (widget oculto, recién añadido, página que no es
            // la actual) y entonces la tarjeta salía con otra proporción
            val l = leaderNow()

            var rw = 0f
            var rh = 0f

            if (l != null && w.baseRect(l, tmp)) {
                rw = tmp.width()
                rh = tmp.height()
            }

            if ((rw <= 1f || rh <= 1f) && l != null &&
                l.lastW > 0 && l.lastH > 0
            ) {
                rw = l.lastW.toFloat()
                rh = l.lastH.toFloat()
            }

            // Hasta aquí rw y rh son píxeles reales; el plan B de abajo solo
            // son casillas y no sirve para escalar la esquina
            val pxOk = rw > 1f && rh > 1f

            if (!pxOk) {
                rw = (l?.cw ?: 2).toFloat()
                rh = (l?.ch ?: 2).toFloat()
            }

            // Ancho = 4 columnas (4x2, 4x4) o cualquier widget claramente
            // apaisado: usa el contenedor grande de iOS
            val wide = (l?.cw ?: 2) >= 4 || rw / rh >= 1.3f

            // El contenedor siempre va centrado en el mismo punto; el de los
            // widgets anchos (4x2 y 4x4) es más grande, como en iOS
            val boxCy = nh * 0.3286f + 438f * s
            val boxW = (if (wide) 1030f else 876f) * s
            val boxH = (if (wide) 1031f else 876f) * s

            box.set(
                nw / 2f - boxW / 2f,
                boxCy - boxH / 2f,
                nw / 2f + boxW / 2f,
                boxCy + boxH / 2f
            )

            boxRad = 150f * s
            squircleInto(boxPath, box, boxRad)

            val ratio = rh / rw

            cardW = (if (wide) 888f else 487f) * s
            cardH = cardW * ratio

            val maxH = (if (wide) 640f else 540f) * s

            if (cardH > maxH) {
                cardH = maxH
                cardW = cardH / ratio
            }

            // Esquina del widget real (squircle de iOS) escalada igual que la
            // tarjeta, para que se vea idéntica a la del inicio y no un
            // redondeo circular de otro tamaño
            cardRad = if (pxOk && rw > 1f) {
                home.iconSize * WIDGET_RADIUS * (cardW / rw)
            } else {
                77f * s
            }

            cardRad = min(cardRad, 0.5f * min(cardW, cardH))

            // La tarjeta activa queda centrada en el contenedor
            padTop = (box.height() - cardH) / 2f
            pitch = cardH + (if (wide) 91f else 105f) * s

            circleR = 82f * s
            circleY = max(nh - 476f * s, box.bottom + circleR + 70f * s)
            circle1X = 368f * s
            circle2X = 815f * s

            boxFill.shader = LinearGradient(
                box.left, box.top, box.right, box.bottom,
                0x33FFFFFF, 0x14FFFFFF,
                Shader.TileMode.CLAMP
            )

            boxRim.strokeWidth = 2f * s
            boxRim.shader = LinearGradient(
                0f, box.top, 0f, box.bottom,
                0x88FFFFFF.toInt(), 0x26FFFFFF,
                Shader.TileMode.CLAMP
            )

            pillFill.color = 0x40FFFFFF
            pillRim.strokeWidth = 2f * s
            pillRim.color = 0x66FFFFFF

            cardPaint.color = Color.WHITE
            badgePaint.color = 0xF0DDD8D6.toInt()
            minusPaint.color = 0xFF2B2323.toInt()
            minusPaint.strokeWidth = 8f * s
            plusPaint.strokeWidth = 8f * s
            circleRim.strokeWidth = 3f * s

            labelPaint.textSize = 40f * s
            titlePaint.textSize = 40f * s
            stateText.textSize = 40f * s
            holderText.textSize = 42f * s

            listY = (startIndex * pitch).coerceIn(0f, maxScroll())
        }

        // Posición de arriba de la tarjeta i
        private fun cardTop(i: Int): Float {
            var t = box.top + padTop + i * pitch - listY

            if (gapIndex in 0..i) t += gapOff

            return t
        }

        private fun cardLeft(): Float = box.centerX() - cardW / 2f

        // ── Animaciones ──

        fun animateIn() {
            ValueAnimator.ofFloat(0f, 1f).apply {
                Motion.standard(this, entering = true)

                addUpdateListener {
                    setProgress(it.animatedValue as Float)
                }

                start()
            }
        }

        fun animateOut(end: () -> Unit) {
            ValueAnimator.ofFloat(progress, 0f).apply {
                Motion.standard(this, entering = false)

                addUpdateListener {
                    setProgress(it.animatedValue as Float)
                }

                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        end()
                    }
                })

                start()
            }
        }

        private fun setProgress(p: Float) {
            progress = p

            dialog?.window?.let { applyBackdrop(it, p) }

            invalidate()
        }

        private fun scrollTo(target: Float) {
            scrollAnim?.cancel()

            val a = ValueAnimator.ofFloat(listY, target)

            Motion.standard(a, entering = true)

            a.addUpdateListener {
                listY = it.animatedValue as Float
                invalidate()
            }

            scrollAnim = a
            a.start()
        }

        // Rectángulo con esquinas squircle (la misma forma que los widgets del
        // inicio) colocado en r
        private fun squircleInto(out: Path, r: RectF, corner: Float) {
            out.reset()
            out.addPath(
                widgetShape(r.width(), r.height(), corner),
                r.left,
                r.top
            )
        }

        // ── Dibujo ──

        override fun onDraw(c: Canvas) {
            if (width == 0) return

            val layerId = c.saveLayerAlpha(
                0f, 0f, width.toFloat(), height.toFloat(),
                (255 * progress).roundToInt().coerceIn(0, 255)
            )

            drawTopButtons(c)

            // Contenedor + widgets: crecen un poco al aparecer
            val sc = 0.92f + 0.08f * progress

            c.save()
            c.scale(sc, sc, box.centerX(), box.centerY())

            var boxGlass = false

            home.drawOverHomeScene(STACK_EDIT_SCENE_BLUR_DP) {
                boxGlass = home.drawGlass(
                    c,
                    box.left, box.top, box.right, box.bottom,
                    boxRad, SE_GLASS_BOX, GLASS_FULL, 0, boxPath
                )
            }

            if (!boxGlass) {
                c.drawPath(boxPath, boxFill)
                c.drawPath(boxPath, boxRim)
            }

            c.save()
            c.clipPath(boxPath)

            for (i in 0 until cardCount()) drawCard(c, i)

            c.restore()

            drawDots(c)

            c.restore()

            drawBottomButtons(c)

            c.restoreToCount(layerId)
        }

        // Píldora en Liquid Glass; sin cristal, la translúcida de siempre
        private fun glassPill(c: Canvas, rect: RectF, r: Float) {
            var ok = false

            home.drawOverHomeScene(STACK_EDIT_SCENE_BLUR_DP) {
                ok = home.drawGlass(
                    c,
                    rect.left, rect.top, rect.right, rect.bottom,
                    r, SE_GLASS_PILL, GLASS_FULL
                )
            }

            if (ok) return

            c.drawRoundRect(rect, r, r, pillFill)
            c.drawRoundRect(rect, r, r, pillRim)
        }

        private fun drawTopButtons(c: Canvas) {
            val r = plusRect.height() / 2f

            glassPill(c, plusRect, r)
            glassPill(c, checkRect, r)

            SfSymbols.drawFit(
                c, "plus",
                plusRect.centerX(), plusRect.centerY(),
                home.dp(14f), Color.WHITE, 255, 0.07f
            )

            SfSymbols.drawFit(
                c, "checkmark",
                checkRect.centerX(), checkRect.centerY(),
                home.dp(14f), Color.WHITE, 255, 0.10f
            )
        }

        private fun drawCard(c: Canvas, i: Int) {
            val top = cardTop(i)

            // Fuera de la vista
            if (top + cardH + 130f * s < box.top || top > box.bottom) return

            val left = cardLeft()

            tmp.set(left, top, left + cardW, top + cardH)

            val sg = if (i >= ids.size) sugg.getOrNull(i - ids.size) else null

            if (i >= ids.size && sg == null) return

            val id = if (sg == null) ids[i] else -1

            var alpha = 1f
            var sc = 1f

            if (i == removingIdx) {
                alpha = 1f - removeP
                sc = 1f - 0.15f * removeP
            }

            val save = c.save()

            if (sc != 1f) c.scale(sc, sc, tmp.centerX(), tmp.centerY())

            val layerId = c.saveLayerAlpha(
                tmp.left - 60f * s,
                tmp.top - 60f * s,
                tmp.right + 60f * s,
                tmp.bottom + 130f * s,
                (255 * alpha).roundToInt().coerceIn(0, 255)
            )

            // Widget (recortado con la esquina squircle del widget real)
            squircleInto(cardPath, tmp, cardRad)

            val bmp = if (sg == null) snaps[id] else null

            if (bmp != null && !bmp.isRecycled) {
                // Widget real: bitmap sobre la forma squircle, con antialias
                srcRect.set(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
                shaderMatrix.setRectToRect(srcRect, tmp, Matrix.ScaleToFit.FILL)

                val shader = BitmapShader(
                    bmp,
                    Shader.TileMode.CLAMP,
                    Shader.TileMode.CLAMP
                )

                shader.setLocalMatrix(shaderMatrix)
                shaderPaint.shader = shader

                c.drawPath(cardPath, shaderPaint)

                shaderPaint.shader = null
            } else {
                c.save()
                c.clipPath(cardPath)

                if (sg != null) {
                    drawSuggestion(c, sg)
                } else {
                    c.drawRect(tmp, cardPaint)

                    val name = w.items[id]?.label.orEmpty().ifEmpty { "Widget" }

                    c.drawText(
                        TextUtils.ellipsize(
                            name,
                            android.text.TextPaint(holderText),
                            cardW * 0.8f,
                            TextUtils.TruncateAt.END
                        ).toString(),
                        tmp.centerX(),
                        tmp.centerY() + holderText.textSize * 0.35f,
                        holderText
                    )
                }

                c.restore()
            }

            // Botón "−" (o "+" verde en las sugerencias)
            val bx = tmp.left + 18f * s
            val by = tmp.top + 18f * s
            val br = 38f * s

            val d = 19f * s

            if (sg != null) {
                c.drawCircle(bx, by, br, sugBadgePaint)

                c.drawLine(bx - d, by, bx + d, by, plusPaint)
                c.drawLine(bx, by - d, bx, by + d, plusPaint)
            } else {
                c.drawCircle(bx, by, br, badgePaint)

                c.drawLine(bx - d, by, bx + d, by, minusPaint)
            }

            // Nombre debajo
            val label = if (sg != null) {
                "Suggested · " + sg.label
            } else {
                w.items[id]?.label.orEmpty().ifEmpty { "Widget" }
            }

            c.drawText(
                TextUtils.ellipsize(
                    label,
                    android.text.TextPaint(labelPaint),
                    cardW,
                    TextUtils.TruncateAt.END
                ).toString(),
                tmp.centerX(),
                tmp.bottom + 56f * s,
                labelPaint
            )

            c.restoreToCount(layerId)
            c.restoreToCount(save)
        }

        // Vista previa del widget sugerido, recortada a la tarjeta
        private fun drawSuggestion(c: Canvas, sg: StackSuggestion) {
            c.drawRect(tmp, cardPaint)

            val pv = sg.preview

            if (pv != null) {
                try {
                    val iw = if (pv.intrinsicWidth > 0) {
                        pv.intrinsicWidth.toFloat()
                    } else {
                        cardW
                    }

                    val ih = if (pv.intrinsicHeight > 0) {
                        pv.intrinsicHeight.toFloat()
                    } else {
                        cardH
                    }

                    val k = max(cardW / iw, cardH / ih)
                    val dw = iw * k
                    val dh = ih * k

                    pv.setBounds(
                        (tmp.centerX() - dw / 2f).toInt(),
                        (tmp.centerY() - dh / 2f).toInt(),
                        (tmp.centerX() + dw / 2f).toInt(),
                        (tmp.centerY() + dh / 2f).toInt()
                    )

                    pv.draw(c)

                    return
                } catch (e: Throwable) {
                    // Sin vista previa: se pone el nombre
                }
            }

            c.drawText(
                TextUtils.ellipsize(
                    sg.label,
                    android.text.TextPaint(holderText),
                    cardW * 0.8f,
                    TextUtils.TruncateAt.END
                ).toString(),
                tmp.centerX(),
                tmp.centerY() + holderText.textSize * 0.35f,
                holderText
            )
        }

        private fun drawDots(c: Canvas) {
            val n = cardCount()

            if (n < 2) return

            val active = if (pitch > 0f) {
                (listY / pitch).roundToInt().coerceIn(0, n - 1)
            } else {
                0
            }

            val x = box.right + min(51f * s, (width - box.right) / 2f)
            val gap = 52f * s
            val r = 12f * s
            val startY = box.centerY() - (n - 1) * gap / 2f

            for (i in 0 until n) {
                dotPaint.color = if (i == active) {
                    Color.WHITE
                } else {
                    0x80FFFFFF.toInt()
                }

                c.drawCircle(x, startY + i * gap, r, dotPaint)
            }
        }

        private fun drawBottomButtons(c: Canvas) {
            drawToggle(
                c, circle1X, "rotate",
                "Smart Rotate", smartRotate
            )

            drawToggle(
                c, circle2X, "suggest",
                "Widget Suggestions", suggestions
            )
        }

        // Iconos reales de iOS (medidas en proporción al diámetro d del círculo)

        // Smart Rotate: tres barras crecientes; la alta, más brillante
        private fun drawRotateIcon(c: Canvas, cx: Float, cy: Float, d: Float) {
            val bw = floatArrayOf(0.099f * d, 0.099f * d, 0.122f * d)
            val bh = floatArrayOf(0.087f * d, 0.145f * d, 0.209f * d)
            val gap = 0.058f * d
            val total = bw[0] + bw[1] + bw[2] + gap * 2f
            val bottom = cy + 0.145f * d
            val rad = 0.018f * d

            var x = cx - total / 2f

            for (i in 0..2) {
                iconPaint.color = if (i == 2) 0xE6FFFFFF.toInt() else 0x59FFFFFF

                iconRect.set(x, bottom - bh[i], x + bw[i], bottom)

                c.drawRoundRect(iconRect, rad, rad, iconPaint)

                x += bw[i] + gap
            }
        }

        // Widget Suggestions: cuadrado translúcido con un "+" en un círculo
        // blanco arriba a la derecha
        private fun drawSuggestIcon(
            c: Canvas,
            cx: Float,
            cy: Float,
            d: Float,
            circleColor: Int
        ) {
            iconPaint.color = 0x59FFFFFF

            iconRect.set(
                cx - 0.160f * d,
                cy - 0.145f * d,
                cx + 0.150f * d,
                cy + 0.163f * d
            )

            val rad = 0.06f * d

            c.drawRoundRect(iconRect, rad, rad, iconPaint)

            val bx = cx + 0.134f * d
            val by = cy - 0.105f * d
            val br = 0.064f * d

            iconPaint.color = Color.WHITE

            c.drawCircle(bx, by, br, iconPaint)

            plusMark.color = circleColor
            plusMark.strokeWidth = 0.016f * d

            val arm = 0.032f * d

            c.drawLine(bx - arm, by, bx + arm, by, plusMark)
            c.drawLine(bx, by - arm, bx, by + arm, plusMark)
        }

        private fun drawToggle(
            c: Canvas,
            cx: Float,
            symbol: String,
            title: String,
            on: Boolean
        ) {
            circlePaint.color = if (on) 0xFF0A7AE4.toInt() else 0x59FFFFFF
            circleRim.color = if (on) 0xFF0868C8.toInt() else 0x40FFFFFF

            c.drawCircle(cx, circleY, circleR, circlePaint)
            c.drawCircle(cx, circleY, circleR - circleRim.strokeWidth / 2f, circleRim)

            if (symbol == "rotate") {
                drawRotateIcon(c, cx, circleY, circleR * 2f)
            } else {
                drawSuggestIcon(c, cx, circleY, circleR * 2f, circlePaint.color)
            }

            c.drawText(
                title,
                cx,
                circleY + 128f * s + titlePaint.textSize * 0.35f,
                titlePaint
            )

            c.drawText(
                if (on) "On" else "Off",
                cx,
                circleY + 177f * s + stateText.textSize * 0.35f,
                stateText
            )
        }

        // ── Toques ──

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    scrollAnim?.cancel()

                    downX = e.x
                    downY = e.y
                    lastY = e.y
                    dragging = false

                    tracker?.recycle()
                    tracker = VelocityTracker.obtain()
                    tracker?.addMovement(e)

                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(e)

                    if (!dragging &&
                        abs(e.y - downY) > slop &&
                        box.contains(downX, downY)
                    ) {
                        dragging = true
                    }

                    if (dragging) {
                        var dy = e.y - lastY

                        // Un poco de resistencia en los extremos
                        val out = listY < 0f || listY > maxScroll()

                        if (out) dy *= 0.35f

                        listY -= dy

                        invalidate()
                    }

                    lastY = e.y

                    return true
                }

                MotionEvent.ACTION_UP -> {
                    tracker?.addMovement(e)

                    if (dragging) {
                        tracker?.computeCurrentVelocity(1000)

                        val vy = tracker?.yVelocity ?: 0f
                        val projected = listY - vy * 0.12f

                        val idx = if (pitch > 0f) {
                            (projected / pitch).roundToInt()
                        } else {
                            0
                        }

                        val target = (idx * pitch).coerceIn(0f, maxScroll())

                        scrollTo(target)
                    } else if (progress > 0.9f) {
                        tap(e.x, e.y)
                    }

                    tracker?.recycle()
                    tracker = null

                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    tracker?.recycle()
                    tracker = null

                    if (dragging) {
                        scrollTo(listY.coerceIn(0f, maxScroll()))
                    }

                    return true
                }
            }

            return true
        }

        private fun tap(x: Float, y: Float) {
            if (closing) return

            if (plusRect.contains(x, y)) {
                addToStack()
                return
            }

            if (checkRect.contains(x, y)) {
                close()
                return
            }

            val hit = circleR + 16f * s

            if (hypot(x - circle1X, y - circleY) <= hit) {
                toggleRotate()
                invalidate()
                return
            }

            if (hypot(x - circle2X, y - circleY) <= hit) {
                toggleSuggest()
                invalidate()
                return
            }

            // Botón "−" de alguna tarjeta
            if (removingIdx >= 0) return

            val left = cardLeft()

            for (i in 0 until cardCount()) {
                val top = cardTop(i)
                val bx = left + 18f * s
                val by = top + 18f * s

                if (by < box.top || by > box.bottom) continue

                if (hypot(x - bx, y - by) <= 56f * s) {
                    if (i >= ids.size) {
                        sugg.getOrNull(i - ids.size)?.let { addSuggestion(it) }
                    } else {
                        removeAt(i)
                    }

                    return
                }
            }
        }

        private fun hypot(a: Float, b: Float): Float =
            kotlin.math.sqrt(a * a + b * b)

        // ── Quitar un widget de la pila ──

        private fun removeAt(i: Int) {
            if (removingIdx >= 0 || i !in ids.indices) return

            removingIdx = i

            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

            ValueAnimator.ofFloat(0f, 1f).apply {
                Motion.quick(this)

                addUpdateListener {
                    removeP = it.animatedValue as Float
                    invalidate()
                }

                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        finishRemove(i)
                    }
                })

                start()
            }
        }

        private fun finishRemove(i: Int) {
            removingIdx = -1
            removeP = 0f

            if (i !in ids.indices) return

            val id = ids[i]
            val item = w.items[id]

            snaps.remove(id)?.recycle()
            ids.removeAt(i)

            if (item != null) w.removeWidget(item)

            if (ids.isEmpty()) {
                close()
                return
            }

            // Los de abajo suben a ocupar el hueco
            gapIndex = i
            gapOff = pitch

            ValueAnimator.ofFloat(pitch, 0f).apply {
                Motion.standard(this, entering = false)

                addUpdateListener {
                    gapOff = it.animatedValue as Float
                    invalidate()
                }

                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        gapIndex = -1
                        gapOff = 0f
                        invalidate()
                    }
                })

                start()
            }

            if (listY > maxScroll()) scrollTo(maxScroll())
        }
    }

    private companion object {
        const val EDIT_PILL_WIDTH_DP = 72f
        const val EDIT_PILL_HEIGHT_DP = 32f
        const val KEY_ROTATE = "stackSmartRotate"
        const val KEY_SUGGEST = "stackWidgetSuggestions"
    }
}
