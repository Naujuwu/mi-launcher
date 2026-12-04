package com.mio.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LightingColorFilter
import android.graphics.BlurMaskFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * WIDGETS DEL INICIO
 *
 * Todo lo de los widgets vive en este archivo:
 *
 *  - Los widgets son vistas reales (AppWidgetHostView) que están en una capa
 *    DETRÁS de HomeView. HomeView no dibuja nada en las casillas que ocupa un
 *    widget, así que se ven a través de él, y los menús, carpetas y la hoja
 *    "Search Widgets" quedan por encima sin trucos.
 *  - Cada casilla que ocupa un widget guarda "@widget:<id>" en store.pages.
 *    Así las apps nuevas y el arrastre ya saben que esa casilla está ocupada.
 *    Posición y página se leen de esas casillas, no se guardan aparte.
 *  - Aquí solo se guarda el id, el ancho y el alto de cada widget
 *    (SharedPreferences "layout", clave "widgets"). Las pilas se guardan en
 *    la misma clave: el líder ocupa las casillas y guarda la lista de ids;
 *    los demás miembros apuntan a él y no ocupan casillas.
 *  - Los toques sobre un widget se reparten en HomeRoot: lo que cae sobre un
 *    widget va a la capa; lo demás, a HomeView.
 *
 * Desde fuera solo se usa:
 *    HomeWidgets(activity, home)  → se crea en MainActivity
 *    HomeView.addWidgetFromPicker(...) → lo llama el botón "Add Widget"
 */

private const val WIDGET_HOST_ID = 1024
private const val REQ_WIDGET_BIND = 7001
private const val REQ_WIDGET_CONFIG = 7002
private const val REQ_WIDGET_EDIT = 7003

// Opciones del menú que sale al mantener pulsado un widget
private const val WM_CONFIG = 1
private const val WM_STACK = 2
private const val WM_EDIT_HOME = 3
private const val WM_REMOVE = 4

// Tamaño de las esquinas de un widget: proporcional al icono, como en iOS
private const val WIDGET_RADIUS = 0.515f

// Tirador: fracción de la curva de la esquina que se recorta por cada
// extremo (0 = esquina entera, más alto = tirador más corto)
private const val HANDLE_TRIM = 0.16

// Largo extra del tirador: >1 lo hace sobresalir de la esquina a lo largo de
// los dos bordes, como la cápsula de iOS
private const val HANDLE_LONG = 1.0

// Curvatura del tirador respecto a la esquina del widget: 1 = el mismo radio
// medio que la esquina; más alto = más recto, más bajo = más curvo
private const val HANDLE_CURVE = 1f

// Borde de cristal: grosor en dp
private const val WIDGET_RIM_DP = 0.8f

// Sombra muy suave bajo los widgets: elevación en dp y opacidad
private const val WIDGET_SHADOW_DP = 6f

// Forma de un widget: rectángulo con esquinas "squircle" de iOS (superelipse
// n=3: esquinas más redondas que las de los iconos, medidas sobre un iPhone real). Sirve igual para 2x2, 4x2 y 4x4, y el
// tamaño de las esquinas no cambia con las proporciones. Es convexa, así que
// se puede usar para recortar la vista del widget
private fun widgetShape(w: Float, h: Float, corner: Float): Path {
    val r = minOf(corner, w / 2f, h / 2f)
    val e = 2.0 / 3.0
    val steps = 24

    // Centro de cada esquina y ángulo de inicio:
    // arriba-derecha, abajo-derecha, abajo-izquierda, arriba-izquierda
    val cx = floatArrayOf(w - r, w - r, r, r)
    val cy = floatArrayOf(r, h - r, h - r, r)
    val a0 = doubleArrayOf(-Math.PI / 2, 0.0, Math.PI / 2, Math.PI)

    val path = Path()
    var first = true

    for (k in 0 until 4) {
        for (i in 0..steps) {
            val t = a0[k] + (Math.PI / 2) * i / steps
            val c = Math.cos(t)
            val s = Math.sin(t)

            val x = Math.signum(c) * Math.pow(Math.abs(c), e)
            val y = Math.signum(s) * Math.pow(Math.abs(s), e)

            val px = (cx[k] + x * r).toFloat()
            val py = (cy[k] + y * r).toFloat()

            if (first) {
                path.moveTo(px, py)
                first = false
            } else {
                path.lineTo(px, py)
            }
        }
    }

    path.close()

    return path
}

// Borde de cristal de iOS 26: línea brillante arriba que se apaga abajo,
// dibujada encima del widget (foreground) y recortada por su misma forma
private class WidgetRimDrawable(
    private val corner: Float,
    private val strokeW: Float
) : Drawable() {

    private val paintA = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeW
    }

    private val paintB = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeW
    }

    private val path = Path()

    override fun onBoundsChange(b: Rect) {
        val inset = strokeW / 2f
        val w = b.width() - strokeW
        val h = b.height() - strokeW

        path.reset()

        if (w > 0f && h > 0f) {
            path.addPath(widgetShape(w, h, corner - inset))
            path.offset(b.left + inset, b.top + inset)
        }

        val l = b.left.toFloat()
        val t = b.top.toFloat()
        val r = b.right.toFloat()
        val bt = b.bottom.toFloat()

        // La luz solo entra por las esquinas: la línea es visible cerca de
        // ellas y desaparece a lo largo de los lados rectos.
        paintA.shader = LinearGradient(
            l, t, r, bt,
            intArrayOf(0x66FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x33FFFFFF),
            floatArrayOf(0f, 0.28f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )

        paintB.shader = LinearGradient(
            r, t, l, bt,
            intArrayOf(0x33FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x1FFFFFFF),
            floatArrayOf(0f, 0.28f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        if (path.isEmpty) return

        canvas.drawPath(path, paintA)
        canvas.drawPath(path, paintB)
    }

    override fun setAlpha(alpha: Int) {
        paintA.alpha = alpha
        paintB.alpha = alpha
    }

    override fun setColorFilter(cf: ColorFilter?) {
        paintA.colorFilter = cf
        paintB.colorFilter = cf
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

// Botón "−" igual que el de las apps (proporciones de HomeViewEdit.kt)
private const val BADGE_R = 0.19f
private const val BADGE_OFF = 0.04f

// Separación entre widgets de una pila mientras se desliza
private const val STACK_GAP_DP = 14f

// Duración (ms) del deslizamiento de un widget que se aparta para hacer sitio
private const val GLIDE_MS = 260L

// ───────────── Colocación en la página de Widgets ─────────────

// Desplazamiento (px) de los iconos que se apartan mientras se arrastra un
// widget; lo lee drawPage (HomeViewPages.kt) y se anima hasta 0
internal object IconGlide {
    val map = HashMap<String, FloatArray>()
}

// Dónde se veía cada widget e icono de una página antes de recolocarla
internal class GlideSnap(
    val widgets: HashMap<Int, FloatArray>,
    val icons: HashMap<String, FloatArray>
)

// Un widget de una página: tamaño en casillas y posición
internal class TodayEntry(
    val id: Int,
    val cw: Int,
    val ch: Int,
    val col: Int,
    val row: Int
)

// Lugar de la lista donde cae el widget arrastrado. others va ordenada por
// posición (fila y luego columna) y no incluye al arrastrado. origIdx es la
// casilla de la que salió (-1 si viene de otra página) y targetIdx la casilla
// sobre la que está ahora (fila * columnas + columna). Al avanzar, el
// arrastrado ocupa el sitio del widget que cruza, que se aparta hacia atrás;
// al retroceder, el widget cruzado se aparta hacia delante.
internal fun todayInsertIndex(
    others: List<TodayEntry>,
    cols: Int,
    origIdx: Int,
    targetIdx: Int
): Int {
    val forward = origIdx in 0 until targetIdx

    var n = 0

    for (o in others) {
        val oi = o.row * cols + o.col

        if (if (forward) oi <= targetIdx else oi < targetIdx) n++
    }

    return n
}

private fun todayFits(
    used: BooleanArray,
    cols: Int,
    x: Int,
    y: Int,
    cw: Int,
    ch: Int
): Boolean {
    for (yy in y until y + ch) {
        for (xx in x until x + cw) {
            if (used[yy * cols + xx]) return false
        }
    }

    return true
}

// Coloca los widgets en el orden dado: cada uno en el primer hueco libre a
// partir del anterior, de izquierda a derecha y de arriba abajo. Así el orden
// de la lista es el orden en pantalla. blocked marca casillas que no se
// pueden usar. Devuelve id -> (columna, fila), o null si algo no cabe.
internal fun packTodayOrder(
    order: List<TodayEntry>,
    cols: Int,
    rows: Int,
    blocked: BooleanArray
): HashMap<Int, IntArray>? {
    val used = blocked.copyOf()
    val out = HashMap<Int, IntArray>()

    var from = 0

    for (e in order) {
        if (e.cw < 1 || e.ch < 1 || e.cw > cols || e.ch > rows) return null

        var spot: IntArray? = null
        var y = from / cols

        scan@ while (y + e.ch <= rows) {
            var x = if (y == from / cols) from % cols else 0

            while (x + e.cw <= cols) {
                if (todayFits(used, cols, x, y, e.cw, e.ch)) {
                    spot = intArrayOf(x, y)
                    break@scan
                }

                x++
            }

            y++
        }

        val s = spot ?: return null

        for (yy in s[1] until s[1] + e.ch) {
            for (xx in s[0] until s[0] + e.cw) {
                used[yy * cols + xx] = true
            }
        }

        out[e.id] = s
        from = s[1] * cols + s[0]
    }

    return out
}

// ───────────── Datos ─────────────

internal class WidgetItem(
    val id: Int,
    var cw: Int,
    var ch: Int
) {
    var view: View? = null

    // Nombre de la app, se muestra debajo del widget
    var label = ""

    // Contorno ya calculado (para el borde)
    var shape: Path? = null
    var shapeW = -1f
    var shapeH = -1f

    // true si no se pudo crear el widget real (app desinstalada o actualizándose)
    var fallback = false

    // Posición leída de las casillas de store.pages (-1 = no está colocado)
    var page = -1
    var col = 0
    var row = 0

    // Pilas: el líder guarda la lista de ids (él incluido) y es quien ocupa
    // las casillas; los demás miembros apuntan a él con stackLeader
    var stackLeader = -1
    val stack = ArrayList<Int>()
    var active = 0

    // Desplazamiento vertical en píxeles mientras se desliza la pila
    var scroll = 0f
    var anim: ValueAnimator? = null

    // Deslizamiento al apartarse: desfase en píxeles respecto a su casilla
    // nueva. Arranca donde el widget se veía y se anima hasta 0
    var glideX = 0f
    var glideY = 0f

    // Escala actual del widget mientras su menú está abierto (se anima)
    var pop = 1f

    // Puntos de la pila: se ven mientras se toca, se edita o se desliza
    var touching = false
    var dotsUntil = 0L

    // Última geometría aplicada a la vista
    var lastL = -1

    // Desplazamiento vertical dentro de la pila (para recortar al hueco)
    var stackOffY = 0f
    var lastT = -1
    var lastW = -1
    var lastH = -1
}

// Para llegar al controlador desde HomeView sin tocar HomeView.kt
internal object HomeWidgetsRegistry {
    private val map = WeakHashMap<HomeView, WeakReference<HomeWidgets>>()

    fun set(home: HomeView, w: HomeWidgets?) {
        if (w == null) {
            map.remove(home)
        } else {
            map[home] = WeakReference(w)
        }
    }

    fun get(home: HomeView): HomeWidgets? = map[home]?.get()
}

// Lo llama el botón verde "Add Widget" de la hoja "Search Widgets"
internal fun HomeView.addWidgetFromPicker(
    info: AppWidgetProviderInfo,
    cw: Int,
    ch: Int
) {
    HomeWidgetsRegistry.get(this)?.addFromProvider(info, cw, ch)
}

// ───────────── Raíz: reparte los toques ─────────────

internal class HomeRoot(
    ctx: Context,
    private val w: HomeWidgets
) : FrameLayout(ctx) {

    private var target: View? = null

    internal val dragOverlay = object : FrameLayout(ctx) {
        init {
            clipChildren = false
            clipToPadding = false
            setWillNotDraw(false)
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            w.layer.drawOverlayDecorations(canvas)
            w.layer.drawWidgetMenu(canvas)
        }
    }

    internal fun promoteDraggedView(item: WidgetItem) {
        val view = item.view ?: return
        if (view.parent === dragOverlay) return

        (view.parent as? ViewGroup)?.removeView(view)
        val lp = (view.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(view.width, view.height)
        dragOverlay.addView(view, lp)
        // La etiqueta y el botón de eliminar se dibujan en esta misma capa.
        // Invalidarla aquí asegura que aparezcan junto al widget desde el
        // primer fotograma del arrastre.
        dragOverlay.invalidate()
        dragOverlay.postInvalidateOnAnimation()
    }

    internal fun restoreDraggedView(item: WidgetItem) {
        val view = item.view ?: return
        if (view.parent === w.layer) return

        (view.parent as? ViewGroup)?.removeView(view)
        val lp = (view.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(view.width, view.height)
        w.layer.addView(view, lp)
        w.layer.invalidate()
        dragOverlay.invalidate()
        dragOverlay.postInvalidateOnAnimation()
    }

    init {
        // Orden normal: widgets detrás del inicio.
        addView(
            w.layer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        addView(
            w.home,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Capa superior reservada exclusivamente para el widget que se arrastra.
        // Así no elevamos todos los widgets ni alteramos el resto del inicio.
        addView(
            dragOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    // El gesto empezó sobre un campo de texto que el inicio puso encima
    // (renombrar carpeta, buscador de la biblioteca, buscador de widgets)
    private var inputGesture = false

    // Esos campos son hijos de esta vista, pero el reparto de toques de
    // abajo solo enviaba los toques a la capa de widgets o al inicio: el
    // campo nunca los recibía y no funcionaban ni mantener pulsado, ni el
    // doble toque, ni colocar el cursor con el dedo
    private fun hasInput(v: View): Boolean {
        if (v is android.widget.EditText) return true

        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (hasInput(v.getChildAt(i))) return true
            }
        }

        return false
    }

    private fun hitsInputOverlay(x: Float, y: Float): Boolean {
        val first = indexOfChild(dragOverlay) + 1

        for (i in childCount - 1 downTo first) {
            val c = getChildAt(i)

            if (c.visibility != View.VISIBLE) continue

            if (x < c.left || x > c.right || y < c.top || y > c.bottom) continue

            if (hasInput(c)) return true
        }

        return false
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            inputGesture = hitsInputOverlay(ev.x, ev.y)
        }

        if (inputGesture) {
            val handledByInput = super.dispatchTouchEvent(ev)

            if (
                ev.actionMasked == MotionEvent.ACTION_UP ||
                ev.actionMasked == MotionEvent.ACTION_CANCEL
            ) {
                inputGesture = false
            }

            return handledByInput
        }

        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            target = if (w.menuLeader != null || w.wantsTouch(ev.x, ev.y)) {
                w.layer
            } else {
                w.home
            }
        }

        val t = target ?: return false

        val handled = t.dispatchTouchEvent(ev)

        if (
            ev.actionMasked == MotionEvent.ACTION_UP ||
            ev.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            // Si el propio widget consumió el toque, la capa no llega a
            // cerrar su gesto y los puntos de la pila se quedaban encendidos
            w.layer.clearTouching()

            target = null
        }

        return handled
    }
}

// ───────────── Capa con los widgets ─────────────

internal class WidgetLayer(
    ctx: Context,
    private val w: HomeWidgets
) : FrameLayout(ctx) {

    init {
        setWillNotDraw(false)
    }

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()

    // Tirador de la esquina inferior derecha (cambiar de tamaño)
    private var resizing = false
    internal var rzCw = 0
    internal var rzCh = 0

    private val plateFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x38FFFFFF
    }

    private val plateRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x99FFFFFF.toInt()
    }

    // Tirador de tamaño: cápsula curva de cristal que abraza la esquina
    private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    // Sombra suave bajo el tirador
    private val handleGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x2A000000
    }

    private val handleShine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val handleRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val handleLine = Path()
    private val handleShape = Path()
    private val handleGlowShape = Path()
    private val handleInner = Path()
    private val handleEdgeInner = Path()
    private val handleEdgeRing = Path()
    private val handleShineShape = Path()
    private val handleRingShape = Path()
    private val handleBounds = RectF()

    private val previewRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xE6FFFFFF.toInt()
    }

    private val previewRect = RectF()

    // Arrastrar un widget hasta el borde cambia de página, como con los iconos
    private var edgeDirW = 0

    private val edgeRun = Runnable {
        val home = w.home

        if (dragging) {
            if (edgeDirW > 0) {
                if (home.currentPage == home.store.pages.size - 1) {
                    home.store.pages.add(arrayOfNulls(home.perPage))
                }

                home.animateToPage(home.currentPage + 1)
            } else if (edgeDirW < 0 && home.currentPage > 0) {
                home.animateToPage(home.currentPage - 1)
            }
        }

        edgeDirW = 0
    }

    private fun checkEdge(x: Float) {
        val home = w.home

        val dir = when {
            x < home.dp(30f) -> -1
            x > home.width - home.dp(30f) -> 1
            else -> 0
        }

        if (dir != edgeDirW) {
            removeCallbacks(edgeRun)

            edgeDirW = dir

            if (dir != 0) postDelayed(edgeRun, 600L)
        }
    }
    private val arcRect = RectF()

    // En modo de edición, las pilas tienen una placa de cristal azul detrás
    override fun onDraw(c: Canvas) {
        super.onDraw(c)

        val home = w.home

        for (item in w.items.values) {
            if (item.stackLeader >= 0 || item.stack.size < 2) continue
            if (item.view == null || !w.baseRect(item, dr)) continue

            // Fuera de edición la placa solo se ve mientras la pila se desliza
            val sliding = item.scroll != 0f

            if (!home.editMode && !sliding) continue

            val plateA = if (home.editMode) {
                1f
            } else {
                (abs(item.scroll) / home.dp(STACK_GAP_DP)).coerceIn(0f, 1f)
            }

            val shift = w.pageShift(item)

            if (abs(shift) >= home.width) continue

            val isDragged = item === dragItem && dragging
            val dx = if (isDragged) dragDx else item.glideX
            val dy = if (isDragged) dragDy else item.glideY

            val inf = home.dp(5f)

            val left = dr.left + shift + dx - inf
            val top = dr.top + dy - inf
            val width = dr.width() + inf * 2f
            val height = dr.height() + inf * 2f

            val path = widgetShape(
                width,
                height,
                home.iconSize * WIDGET_RADIUS + inf
            )

            path.offset(left, top)

            plateRim.strokeWidth = home.dp(1.2f)

            val fillColor = plateFill.color
            val rimA = plateRim.alpha

            plateFill.alpha = (plateFill.alpha * plateA).toInt()
            plateRim.alpha = (rimA * plateA).toInt()

            c.drawPath(path, plateFill)
            c.drawPath(path, plateRim)

            plateFill.color = fillColor
            plateRim.alpha = rimA
        }
    }

    private var downX = 0f
    private var downY = 0f
    private var downEvent: MotionEvent? = null
    private var downItem: WidgetItem? = null

    // El gesto se pasó a HomeView (deslizar para cambiar de página)
    private var toHome = false

    // Mantener pulsado ya activó el modo de edición
    private var longFired = false

    // Deslizar en vertical sobre una pila cambia de widget
    private var stackDrag = false

    // El dedo que abrió el menú del widget sigue pulsado
    private var menuGesture = false
    private var lastMoveY = 0f
    private var lastMoveT = 0L
    private var velY = 0f

    // Widget que se arrastra en modo de edición
    internal var dragItem: WidgetItem? = null
    internal var dragging = false
    internal var dragDx = 0f
    internal var dragDy = 0f

    private val longPress = Runnable { onLongPress() }

    // En modo de edición, un widget solo empieza a moverse después
    // de mantener el dedo quieto. Un deslizamiento normal no lo arrastra.
    private val editDragLongPress = Runnable {
        if (
            w.home.editMode &&
            downItem != null &&
            !resizing &&
            !dragging
        ) {
            longFired = true
            w.home.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    private val dr = RectF()

    private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG)

    private val badgeRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val badgeMinus = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.WHITE
    }

    // ── Reparto de toques ──

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        // Con el menú abierto la capa se queda con todos los toques
        if (w.menuLeader != null && !menuGesture) return true

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                beginGesture(ev)

                // En modo de edición los widgets no reciben toques
                return w.home.editMode
            }

            MotionEvent.ACTION_MOVE -> return trackMove(ev)

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                removeCallbacks(editDragLongPress)
                return longFired
            }
        }

        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val home = w.home

        if (w.menuLeader != null && !menuGesture) {
            if (ev.actionMasked == MotionEvent.ACTION_UP) {
                w.menuTap(ev.x, ev.y)
            }

            return true
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true

            MotionEvent.ACTION_MOVE -> {
                if (toHome) {
                    home.onTouchEvent(ev)
                } else if (stackDrag) {
                    trackVelocity(ev)
                    downItem?.let { w.stackDragTo(it, ev.y - downY) }
                } else if (resizing) {
                    resizeMove(ev)
                } else if (menuGesture) {
                    menuMove(ev)
                } else if (home.editMode) {
                    val dx = ev.x - downX
                    val dy = ev.y - downY

                    if (longFired) {
                        editMove(ev)
                    } else if (abs(dx) > slop || abs(dy) > slop) {
                        // El dedo se deslizó antes de mantener pulsado:
                        // cancelar el arrastre para no mover el widget.
                        removeCallbacks(editDragLongPress)

                        // Un deslizamiento horizontal cambia de página,
                        // igual que sobre el espacio vacío
                        if (abs(dx) > slop && abs(dx) > abs(dy)) {
                            handOff(ev)
                        } else if (
                            home.currentPage == TODAY_PAGE &&
                            abs(dy) > slop &&
                            abs(dy) > abs(dx)
                        ) {
                            // Página de Widgets: desplazarla en vertical
                            handOff(ev)
                        }
                    }
                } else if (longFired) {
                    editMove(ev)
                } else {
                    trackMove(ev)
                }

                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                removeCallbacks(editDragLongPress)

                if (toHome) {
                    home.onTouchEvent(ev)
                    toHome = false
                } else if (stackDrag) {
                    downItem?.let { w.stackRelease(it, velY) }
                } else if (resizing) {
                    resizeUp()
                } else if (home.editMode) {
                    editUp(ev)
                }

                endGesture()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                removeCallbacks(editDragLongPress)

                if (toHome) {
                    home.onTouchEvent(ev)
                    toHome = false
                }

                if (stackDrag) downItem?.let { w.stackRelease(it, 0f) }

                endGesture()
                return true
            }
        }

        return true
    }

    private fun beginGesture(ev: MotionEvent) {
        val home = w.home

        downX = ev.x
        downY = ev.y

        downEvent?.recycle()
        downEvent = MotionEvent.obtain(ev)

        val slack = if (home.editMode) home.iconSize * BADGE_R else 0f
        downItem = w.itemAt(ev.x, ev.y, slack)

        toHome = false
        longFired = false

        stackDrag = false
        velY = 0f
        lastMoveY = ev.y
        lastMoveT = ev.eventTime

        val di = downItem

        // Los puntos de la pila se ven mientras se toca
        if (di != null && di.stack.size > 1) {
            di.touching = true
            di.dotsUntil = SystemClock.uptimeMillis() + 1500L
        }

        resizing = false

        if (home.editMode && di != null && w.handleHit(di, ev.x, ev.y)) {
            resizing = true
            rzCw = di.cw
            rzCh = di.ch
        }

        dragItem = if (home.editMode && !resizing) downItem else null
        dragging = false
        dragDx = 0f
        dragDy = 0f

        removeCallbacks(longPress)

        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()

        if (home.editMode) {
            if (di != null && !resizing) {
                postDelayed(editDragLongPress, longPressTimeout)
            }
        } else {
            postDelayed(longPress, longPressTimeout)
        }
    }

    // Apaga el estado "tocando" de todas las pilas y deja que sus puntos se
    // desvanezcan solos
    internal fun clearTouching() {
        var any = false

        for (item in w.items.values) {
            if (item.touching) {
                item.touching = false
                item.dotsUntil = SystemClock.uptimeMillis() + 1200L
                any = true
            }
        }

        if (any) w.root.dragOverlay.invalidate()
    }

    private fun endGesture() {
        removeCallbacks(autoScrollRun)
        removeCallbacks(edgeRun)
        removeCallbacks(longPress)
        removeCallbacks(editDragLongPress)
        edgeDirW = 0

        downItem?.let {
            if (it.touching) {
                it.touching = false
                it.dotsUntil = SystemClock.uptimeMillis() + 1200L
            }
        }

        resizing = false

        // Si el gesto se canceló a medias, la página vuelve a como estaba.
        // Tras soltar el widget la sesión ya terminó y esto no hace nada
        w.cancelDragSession()

        dragItem?.let { w.root.restoreDraggedView(w.activeOf(it)) }
        stackDrag = false
        menuGesture = false
        dragging = false
        dragDx = 0f
        dragDy = 0f
        dragItem = null
        w.syncAnimationFrame()

        downEvent?.recycle()
        downEvent = null

        invalidate()
        w.root.dragOverlay.invalidate()
    }

    // Fuera del modo de edición: si el dedo va de lado, el gesto es de
    // HomeView (cambiar de página); si se queda quieto, es un toque largo
    private fun trackMove(ev: MotionEvent): Boolean {
        if (toHome || longFired || stackDrag) return true

        val dx = ev.x - downX
        val dy = ev.y - downY

        if (abs(dx) > slop || abs(dy) > slop) {
            removeCallbacks(longPress)
        }

        if (
            !w.home.editMode &&
            abs(dx) > slop &&
            abs(dx) > abs(dy)
        ) {
            handOff(ev)
            return true
        }

        trackVelocity(ev)

        val st = downItem

        if (
            !w.home.editMode &&
            st != null &&
            st.stack.size > 1 &&
            !w.stackBusy(st) &&
            abs(dy) > slop &&
            abs(dy) > abs(dx)
        ) {
            stackDrag = true
            removeCallbacks(longPress)
            w.stackDragTo(st, dy)
            return true
        }

        // En la página de Widgets, un deslizamiento vertical mueve la página
        if (
            !w.home.editMode &&
            w.home.currentPage == TODAY_PAGE &&
            abs(dy) > slop &&
            abs(dy) > abs(dx)
        ) {
            handOff(ev)
            return true
        }

        return false
    }

    private fun trackVelocity(ev: MotionEvent) {
        val dt = ev.eventTime - lastMoveT

        if (dt > 0L) {
            val v = (ev.y - lastMoveY) / dt * 1000f
            velY = velY * 0.5f + v * 0.5f
        }

        lastMoveY = ev.y
        lastMoveT = ev.eventTime
    }

    // Se le entrega a HomeView el gesto como si hubiera empezado en él
    private fun handOff(ev: MotionEvent) {
        val first = downEvent ?: return

        toHome = true
        removeCallbacks(longPress)

        val home = w.home

        val down = MotionEvent.obtain(first)

        home.onTouchEvent(down)
        down.recycle()

        home.onTouchEvent(ev)
    }

    private fun onLongPress() {
        val home = w.home

        if (toHome || longFired || home.editMode) return

        val item = downItem ?: return

        if (!w.interactive()) return

        longFired = true
        menuGesture = true

        home.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

        // El widget crece un poco y sale el menú contextual
        w.openMenu(item)

        invalidate()
    }

    // ── Modo de edición ──

    // Posición del dedo mientras se arrastra un widget (desplazamiento automático)
    private var autoX = 0f
    private var autoY = 0f

    private val autoScrollRun = object : Runnable {
        override fun run() {
            val home = w.home

            if (!dragging || home.currentPage != TODAY_PAGE) return

            val zone = home.dp(90f)
            val top = home.topInset + zone
            val bottom = home.height - home.bottomInset - zone
            val speed = home.dp(10f)

            val d = when {
                autoY < top ->
                    -speed * ((top - autoY) / zone).coerceIn(0f, 1f)

                autoY > bottom ->
                    speed * ((autoY - bottom) / zone).coerceIn(0f, 1f)

                else -> 0f
            }

            if (d == 0f) return

            val applied = home.todayScrollBy(d)

            // La página se mueve y el widget sigue pegado al dedo
            if (applied != 0f) {
                dragDy += applied
                downY = autoY - dragDy

                // Con el dedo quieto en el borde, el widget también cruza
                // posiciones: los demás se apartan sin esperar a otro toque
                val item = dragItem

                if (item != null) {
                    val rebased = w.previewDragMove(item, dragDx, dragDy)

                    if (rebased != null) {
                        dragDx = rebased[0]
                        dragDy = rebased[1]
                        downX = autoX - dragDx
                        downY = autoY - dragDy
                    }
                }

                invalidate()
                w.root.dragOverlay.invalidate()
            }

            postOnAnimation(this)
        }
    }

    private fun editMove(ev: MotionEvent) {
        // Nunca iniciar un arrastre en modo de edición por un simple swipe.
        if (!longFired) return

        val item = dragItem ?: return

        val dx = ev.x - downX
        val dy = ev.y - downY

        if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
            dragging = true

            // Se guarda cómo estaba la página para poder reordenar sin
            // acumular cambios (y devolverla a su sitio si se cancela)
            w.beginDragSession(item)
            w.root.promoteDraggedView(w.activeOf(item))
        }

        if (dragging) {
            dragDx = dx
            dragDy = dy

            checkEdge(ev.x)

            // Página de Widgets: cerca del borde de arriba o de abajo se
            // desplaza sola para poder soltar el widget más lejos
            autoX = ev.x
            autoY = ev.y

            if (w.home.currentPage == TODAY_PAGE) {
                removeCallbacks(autoScrollRun)
                postOnAnimation(autoScrollRun)
            }

            // En la página Hoy, los widgets se apartan en cuanto el widget
            // arrastrado cruza a otra posición, no solamente al soltarlo.
            val rebased = w.previewDragMove(item, dragDx, dragDy)
            if (rebased != null) {
                dragDx = rebased[0]
                dragDy = rebased[1]
                downX = ev.x - dragDx
                downY = ev.y - dragDy
            }

            // El widget real se mueve como hijo de dragOverlay; la etiqueta
            // y el botón "−" se dibujan en dispatchDraw de esa misma capa.
            // Hay que invalidar ambas capas en cada fotograma.
            invalidate()
            w.root.dragOverlay.invalidate()
            w.root.dragOverlay.postInvalidateOnAnimation()
        }
    }

    private fun editUp(ev: MotionEvent) {
        val item = dragItem

        if (item == null) return

        if (dragging) {
            w.dropWidget(item, dragDx, dragDy)
        } else if (!longFired && w.badgeHit(item, ev.x, ev.y)) {
            w.confirmRemove(item)
        }
    }

    // Las etiquetas y los botones de widgets se dibujan siempre en la capa
    // superior de HomeRoot, nunca detrás de HomeView. Así permanecen visibles
    // y sincronizados durante los cambios de página y el arrastre.
    internal fun drawOverlayDecorations(c: Canvas) {
        val home = w.home

        // No dibujar etiquetas ni botones por encima de hojas y diálogos.
        if (
            home.openFolderId != null ||
            home.widgetSheetOpen ||
            home.editMenuOpen ||
            home.renameEdit != null
        ) return

        // Con un menú o un diálogo abierto las etiquetas se oscurecen igual
        // que el velo (el velo se dibuja debajo de esta capa) y solo se
        // omiten si el panel las tapa
        val menuOpen = home.menu.open
        val alertOpen = home.menu.alert

        val dimF = home.menuScrimFraction()
        val dimFilter = if (alertOpen) {
            // Mismo oscurecimiento que el fondo del diálogo (0x26 de alfa)
            val v = (255 * (1f - 0x26 / 255f)).toInt()
            LightingColorFilter(Color.rgb(v, v, v), 0)
        } else if (dimF > 0f) {
            val v = (255 * (1f - MENU_SCRIM_ALPHA / 255f * dimF)).toInt()
            LightingColorFilter(Color.rgb(v, v, v), 0)
        } else {
            null
        }

        val coverPanel = if (alertOpen) home.menu.alertPanel else home.menu.panel
        val panelRad = if (alertOpen) home.dp(32f) else home.dp(28f)
        val labelClip = Path()

        for (item in w.items.values) {
            if (item.stackLeader >= 0) continue
            if (item.view == null || !w.baseRect(item, dr)) continue

            val shift = w.pageShift(item)
            if (abs(shift) >= home.width) continue

            val isDragged = item === dragItem && dragging
            val dx = if (isDragged) dragDx else item.glideX
            val dy = if (isDragged) dragDy else item.glideY

            val left = dr.left + shift + dx
            val top = dr.top + dy
            val right = dr.right + shift + dx
            val bottom = dr.bottom + dy

            val labelText = if (w.menuLeader === item) "" else w.activeOf(item).label

            val shown = if (labelText.isNotEmpty()) {
                home.fit(labelText, (right - left) - home.dp(6f))
            } else {
                ""
            }

            // Ninguna etiqueta desaparece (salvo la del widget destacado):
            // si el panel del menú pasa por encima del texto, solo se
            // recorta la parte tapada, igual que en iOS.
            val halfText = home.labelPaint.measureText(shown) / 2f + home.dp(4f)
            val midX = (left + right) / 2f

            if (shown.isNotEmpty()) {
                val prevFilter = home.labelPaint.colorFilter

                if (dimFilter != null) {
                    home.labelPaint.colorFilter = dimFilter
                }

                val clipped = menuOpen && coverPanel.intersects(
                    midX - halfText,
                    bottom + home.dp(3f),
                    midX + halfText,
                    bottom + home.dp(22f)
                )

                val saved = if (clipped) c.save() else -1

                if (clipped) {
                    labelClip.reset()
                    labelClip.addRoundRect(
                        coverPanel,
                        panelRad,
                        panelRad,
                        Path.Direction.CW
                    )
                    c.clipOutPath(labelClip)
                }

                c.drawText(
                    shown,
                    midX,
                    bottom + home.dp(17f),
                    home.labelPaint
                )

                if (saved >= 0) c.restoreToCount(saved)

                home.labelPaint.colorFilter = prevFilter
            }

            if (item.stack.size > 1) {
                drawStackDots(c, item, right, top, bottom, shift + dx)
            }

            if (home.editMode && !menuOpen) {
                drawBadge(c, left, top)

                if (!isDragged) drawHandle(
                        c,
                        right,
                        bottom,
                        w.handleOutward(item)
                    )

                // Contorno del tamaño que se elegirá al soltar el tirador
                if (resizing && item === downItem &&
                    w.sizeRect(item, rzCw, rzCh, previewRect)
                ) {
                    previewRim.strokeWidth = home.dp(1.6f)

                    val pp = widgetShape(
                        previewRect.width(),
                        previewRect.height(),
                        home.iconSize * WIDGET_RADIUS
                    )

                    pp.offset(previewRect.left, previewRect.top)

                    c.drawPath(pp, previewRim)
                }
            }
        }
    }

    // Arrastrar el tirador: elige el tamaño más cercano al dedo
    private fun resizeMove(ev: MotionEvent) {
        val item = downItem ?: return

        val size = w.sizeForDrag(item, ev.x, ev.y)

        if (size[0] != rzCw || size[1] != rzCh) {
            rzCw = size[0]
            rzCh = size[1]

            w.home.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }

        w.root.dragOverlay.invalidate()
    }

    private fun resizeUp() {
        val item = downItem ?: return

        if (rzCw != item.cw || rzCh != item.ch) {
            w.resizeWidget(item, rzCw, rzCh)
        }
    }

    // Tirador de iOS: una cápsula curva y translúcida que sigue la curva de la
    // esquina inferior derecha del widget, con un filo de luz cian y blanco
    private fun drawHandle(c: Canvas, right: Float, bottom: Float, outward: Float) {
        val home = w.home

        val corner = home.iconSize * WIDGET_RADIUS

        // Centro de la esquina del widget; la línea central de la cápsula
        // sigue su misma superelipse, desplazada hacia afuera "outward"
        val cx = right - corner
        val cy = bottom - corner
        val rho = corner + outward
        val hh = home.dp(17f) / 2f

        val n = 36
        val px = FloatArray(n + 1)
        val py = FloatArray(n + 1)
        val nx = FloatArray(n + 1)
        val ny = FloatArray(n + 1)

        // La línea central del tirador es el propio contorno del widget (o de
        // la placa de la pila) en su esquina, de modo que los extremos
        // quedan sobre la línea, igual que el centro
        for (i in 0..n) {
            val t = (Math.PI / 2) *
                (HANDLE_TRIM + (1.0 - 2.0 * HANDLE_TRIM) * i / n)

            px[i] = (cx + Math.pow(Math.cos(t), 2.0 / 3.0) * rho).toFloat()
            py[i] = (cy + Math.pow(Math.sin(t), 2.0 / 3.0) * rho).toFloat()
        }

        // Normal hacia afuera en cada punto
        for (i in 0..n) {
            val a = maxOf(i - 1, 0)
            val b = minOf(i + 1, n)

            val tx = px[b] - px[a]
            val ty = py[b] - py[a]
            val len = hypot(tx, ty).coerceAtLeast(0.0001f)

            nx[i] = ty / len
            ny[i] = -tx / len
        }

        // Cada capa es el RELLENO de un único contorno cerrado. Los trazos
        // translúcidos sobre una polilínea dejaban una costura en cada
        // vértice, así que el filo y el brillo también son rellenos.
        fun capsule(out: Path, half: Float) {
            out.reset()

            out.moveTo(px[0] + nx[0] * half, py[0] + ny[0] * half)

            for (i in 1..n) {
                out.lineTo(px[i] + nx[i] * half, py[i] + ny[i] * half)
            }

            val aEnd = Math.toDegrees(
                Math.atan2(ny[n].toDouble(), nx[n].toDouble())
            ).toFloat()

            arcRect.set(px[n] - half, py[n] - half, px[n] + half, py[n] + half)
            out.arcTo(arcRect, aEnd, 180f)

            for (i in n - 1 downTo 0) {
                out.lineTo(px[i] - nx[i] * half, py[i] - ny[i] * half)
            }

            val aStart = Math.toDegrees(
                Math.atan2(-ny[0].toDouble(), -nx[0].toDouble())
            ).toFloat()

            arcRect.set(px[0] - half, py[0] - half, px[0] + half, py[0] + half)
            out.arcTo(arcRect, aStart, 180f)

            out.close()
        }

        val edgeW = home.dp(0.9f)
        val rimW = home.dp(1.4f)

        capsule(handleShape, hh)

        handleShape.computeBounds(handleBounds, true)

        val l = handleBounds.left
        val t = handleBounds.top
        val r = handleBounds.right
        val b = handleBounds.bottom

        // Sombra suave debajo
        if (handleGlow.maskFilter == null) {
            handleGlow.maskFilter = BlurMaskFilter(
                home.dp(3f),
                BlurMaskFilter.Blur.NORMAL
            )
        }

        capsule(handleGlowShape, hh)
        handleGlowShape.offset(home.dp(0.4f), home.dp(2f))

        c.drawPath(handleGlowShape, handleGlow)

        // Cristal translúcido: deja ver el widget y el fondo, más claro hacia
        // la esquina del widget
        handleFill.shader = LinearGradient(
            l, t, r, b,
            intArrayOf(0xA6FFFFFF.toInt(), 0x80F4F1EC.toInt(), 0x66E2DCD4.toInt()),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        c.drawPath(handleShape, handleFill)

        // Sombreado suave hacia el borde exterior (abajo a la derecha)
        handleShine.shader = LinearGradient(
            l, t, r, b,
            intArrayOf(0x00000000, 0x00000000, 0x2E2A2218),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

        c.drawPath(handleShape, handleShine)

        // Volumen de tubo: brillo suave desplazado hacia la luz (arriba izq.)
        c.save()
        c.clipPath(handleShape)

        capsule(handleShineShape, hh * 0.52f)
        handleShineShape.offset(-hh * 0.34f, -hh * 0.34f)

        handleShine.shader = LinearGradient(
            l, t, r, b,
            intArrayOf(0x66FFFFFF, 0x26FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP
        )

        c.drawPath(handleShineShape, handleShine)

        c.restore()

        // Contorno oscuro fino
        capsule(handleEdgeInner, hh - edgeW)

        handleEdgeRing.reset()
        handleEdgeRing.op(handleShape, handleEdgeInner, Path.Op.DIFFERENCE)

        handleRim.shader = LinearGradient(
            l, t, r, b,
            intArrayOf(0x302A2218, 0x552A2218, 0x8C2A2218.toInt()),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        c.drawPath(handleEdgeRing, handleRim)

        // Filo de luz justo dentro del contorno: fuerte abajo a la izquierda,
        // se apaga en el medio y vuelve un poco arriba a la derecha
        capsule(handleInner, hh - edgeW - rimW)

        handleRingShape.reset()
        handleRingShape.op(handleEdgeInner, handleInner, Path.Op.DIFFERENCE)

        handleRim.shader = LinearGradient(
            l, b, r, t,
            intArrayOf(0xF2FFF6E8.toInt(), 0x66FFFFFF, 0x00FFFFFF, 0x59FFFFFF),
            floatArrayOf(0f, 0.34f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )

        c.drawPath(handleRingShape, handleRim)

        handleRim.shader = null
    }

    // Si el dedo se mueve con el menú recién abierto, se cierra y el widget
    // pasa a arrastrarse en modo de edición
    private fun menuMove(ev: MotionEvent) {
        val home = w.home

        val dx = ev.x - downX
        val dy = ev.y - downY

        if (abs(dx) <= slop * 2f && abs(dy) <= slop * 2f) return

        w.closeMenu()
        menuGesture = false

        home.editMode = true
        home.editJustEntered = true

        dragItem = downItem

        home.invalidate()

        editMove(ev)
    }

    private val glyphFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF111111.toInt()
        style = Paint.Style.FILL
    }

    private val glyphThin = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF111111.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val glyphRect = RectF()

    private fun fitMenuText(text: String, p: Paint, maxW: Float): String {
        if (p.measureText(text) <= maxW) return text

        var t = text

        while (t.isNotEmpty() && p.measureText(t + "…") > maxW) {
            t = t.dropLast(1)
        }

        return t + "…"
    }

    // Icono de tamaño: 0 pequeño, 1 mediano, 2 grande
    private fun drawSizeGlyph(c: Canvas, cx: Float, cy: Float, i: Int) {
        val home = w.home

        val gw = home.dp(if (i == 0) 19f else if (i == 1) 31f else 26f)
        val gh = home.dp(if (i == 0) 19f else if (i == 1) 18f else 29f)

        glyphRect.set(cx - gw / 2f, cy - gh / 2f, cx + gw / 2f, cy + gh / 2f)

        glyphThin.strokeWidth = home.dp(1.8f)

        c.drawRoundRect(glyphRect, home.dp(4.5f), home.dp(4.5f), glyphThin)

        c.drawCircle(
            glyphRect.left + home.dp(5.5f),
            glyphRect.top + home.dp(5.5f),
            home.dp(1.9f),
            glyphFill
        )

        val lines = if (i == 0) 0 else if (i == 1) 1 else 3

        glyphThin.strokeWidth = home.dp(1.4f)

        for (k in 0 until lines) {
            val y = glyphRect.bottom - home.dp(4.5f) - k * home.dp(3.6f)

            c.drawLine(
                glyphRect.left + home.dp(4.5f),
                y,
                glyphRect.right - home.dp(4.5f),
                y,
                glyphThin
            )
        }
    }

    // Menú de cristal que sale al mantener pulsado un widget o una pila:
    // fila de tamaños y las opciones (Edit, Edit Stack, Edit Home Screen, Remove)
    internal fun drawWidgetMenu(c: Canvas) {
        val leader = w.menuLeader ?: return
        val home = w.home

        val p = w.mPanel
        val rad = home.dp(28f)
        val t = w.menuT
        val sc = 0.9f + 0.1f * t

        c.save()
        c.scale(sc, sc, w.mPivotX, w.mPivotY)

        c.drawRoundRect(p, rad, rad, w.mGlass)
        c.drawRoundRect(p, rad, rad, home.menu.panelBorder)

        // Fila de tamaños
        val sizes = arrayOf(intArrayOf(2, 2), intArrayOf(4, 2), intArrayOf(4, 4))

        for (i in 0 until 3) {
            val b = w.mSizeBtns[i]
            val selected = leader.cw == sizes[i][0] && leader.ch == sizes[i][1]

            if (selected) {
                val r = home.dp(14f)

                glyphFill.color = 0x594F8FE8
                c.drawRoundRect(b, r, r, glyphFill)
                glyphFill.color = 0xFF111111.toInt()
            }

            drawSizeGlyph(c, b.centerX(), b.centerY(), i)
        }

        // Opciones
        for (i in w.mRows.indices) {
            val row = w.mRows[i]
            val kind = w.mKinds[i]

            val red = kind == WM_REMOVE
            val tp = if (red) home.menu.textRed else home.menu.text
            val color = if (red) 0xFFE53935.toInt() else 0xFF111111.toInt()

            val cy = row.centerY()
            val ix = row.left + home.dp(36f)

            when (kind) {
                WM_CONFIG -> SfSymbols.draw(c, "info.circle", ix, cy, home.dp(21f), color)
                WM_STACK -> SfSymbols.draw(c, "square.stack", ix, cy, home.dp(21f), color)
                WM_EDIT_HOME -> SfSymbols.draw(c, "square.grid.2x2.fill", ix, cy, home.dp(20f), color)
                WM_REMOVE -> SfSymbols.draw(c, "minus.circle", ix, cy, home.dp(22f), color)
            }

            val fm = tp.fontMetrics

            c.drawText(
                fitMenuText(w.mLabels[i], tp, row.width() - home.dp(78f)),
                row.left + home.dp(62f),
                cy - (fm.ascent + fm.descent) / 2f,
                tp
            )
        }

        c.restore()
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun fade(color: Int, f: Float): Int {
        val a = (Color.alpha(color) * f).toInt().coerceIn(0, 255)

        return (color and 0x00FFFFFF) or (a shl 24)
    }

    // Puntos verticales de una pila: van por fuera del widget, a la derecha,
    // y solo se ven al tocar la pila, deslizarla o editar el inicio
    private fun drawStackDots(
        c: Canvas,
        item: WidgetItem,
        right: Float,
        top: Float,
        bottom: Float,
        offsetX: Float
    ) {
        val home = w.home

        val now = SystemClock.uptimeMillis()
        val rem = item.dotsUntil - now

        val show = home.editMode || item.touching || item.anim != null

        val alpha = if (show) {
            1f
        } else {
            (rem / 300f).coerceIn(0f, 1f)
        }

        // Seguir dibujando mientras se apagan
        if (!show && rem > 0L) {
            if (rem > 300L) {
                w.root.dragOverlay.postInvalidateDelayed(rem - 300L)
            } else {
                w.root.dragOverlay.postInvalidateOnAnimation()
            }
        }

        if (alpha <= 0f) return

        val n = item.stack.size
        val h = (bottom - top).coerceAtLeast(1f) + home.dp(STACK_GAP_DP)

        val cur = (item.active - item.scroll / h).roundToInt().coerceIn(0, n - 1)

        val r = home.dp(2.2f)
        val step = home.dp(8f)

        // El límite de pantalla se mueve con el widget (cambio de página o
        // arrastre), así los puntos no se quedan pegados al borde
        val cx = min(
            right + home.dp(11f),
            home.width - home.dp(8f) + offsetX
        )
        val startY = (top + bottom) / 2f - (n - 1) * step / 2f

        for (i in 0 until n) {
            dotPaint.color = fade(
                if (i == cur) 0xF2FFFFFF.toInt() else 0x80FFFFFF.toInt(),
                alpha
            )

            c.drawCircle(cx, startY + i * step, r, dotPaint)
        }
    }

    private fun drawBadge(c: Canvas, left: Float, top: Float) {
        val home = w.home
        val size = home.iconSize

        val r = size * BADGE_R
        val cx = left + size * BADGE_OFF
        val cy = top + size * BADGE_OFF

        // Cristal translúcido, como el "−" de las apps
        badgeFill.shader = LinearGradient(
            cx - r,
            cy - r,
            cx + r,
            cy + r,
            intArrayOf(
                0x99DDF5FF.toInt(),
                0x779BBED6.toInt(),
                0x6684A9C8.toInt()
            ),
            null,
            Shader.TileMode.CLAMP
        )

        badgeRim.shader = LinearGradient(
            cx,
            cy - r,
            cx,
            cy + r,
            intArrayOf(
                0xF2FFFFFF.toInt(),
                0xD9E9FFFF.toInt(),
                0xCCFFFFFF.toInt()
            ),
            null,
            Shader.TileMode.CLAMP
        )

        badgeRim.strokeWidth = home.dp(1.7f)
        badgeMinus.strokeWidth = home.dp(2.3f)

        c.drawCircle(cx, cy, r, badgeFill)
        c.drawCircle(cx, cy, r, badgeRim)

        val half = r * 0.46f

        c.drawLine(cx - half, cy, cx + half, cy, badgeMinus)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(longPress)
        super.onDetachedFromWindow()
    }
}

// AppWidgetHostView suele añadir insets propios alrededor del RemoteViews.
// Este host los mantiene en cero también después de que el proveedor actualice
// su contenido, para que el widget aproveche todo el rectángulo asignado.
private class EdgeToEdgeAppWidgetHostView(context: Context) : AppWidgetHostView(context) {
    init {
        setPadding(0, 0, 0, 0)
        clipToPadding = false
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
    }
}

// ───────────── Controlador ─────────────

internal class HomeWidgets(
    private val act: Activity,
    internal val home: HomeView
) {
    internal val mgr: AppWidgetManager = AppWidgetManager.getInstance(act)
    private val host = object : AppWidgetHost(act, WIDGET_HOST_ID) {
        override fun onCreateView(
            context: Context,
            appWidgetId: Int,
            appWidget: AppWidgetProviderInfo
        ): AppWidgetHostView {
            return EdgeToEdgeAppWidgetHostView(context)
        }
    }

    private val prefs =
        act.getSharedPreferences("layout", Context.MODE_PRIVATE)

    internal val items = LinkedHashMap<Int, WidgetItem>()

    // El orden importa: la raíz necesita que la capa ya exista
    internal val layer = WidgetLayer(act, this)
    internal val root = HomeRoot(act, this)

    private var metaLoaded = false
    private var listening = false
    private var attached = false
    private var lastEdit = false

    // Añadido que llegó antes de que HomeView cargara su diseño
    private var deferred: (() -> Unit)? = null

    private var shownAlpha = 1f
    private var lastOverlayBlocked = false

    private val tmp = RectF()
    private val tmp2 = RectF()

    // ── Menú contextual de un widget o pila ──
    internal var menuLeader: WidgetItem? = null
    internal var menuT = 0f
    internal val mPanel = RectF()
    internal val mSizeBtns = Array(3) { RectF() }
    internal val mRows = ArrayList<RectF>()
    internal val mKinds = ArrayList<Int>()
    internal val mLabels = ArrayList<String>()
    internal var mPivotX = 0f
    internal var mPivotY = 0f
    private var mPop = 1f

    internal val mGlass = Paint(Paint.ANTI_ALIAS_FLAG)

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        sync()
        true
    }

    // ── Ciclo de vida (se llama desde MainActivity) ──

    fun attach() {
        if (attached) return

        attached = true

        HomeWidgetsRegistry.set(home, this)
        home.scrimHole = { out -> menuHole(out) }
        home.viewTreeObserver.addOnPreDrawListener(preDraw)
    }

    private val holeRect = RectF()
    private val holeMatrix = Matrix()

    // Silueta (con su crecimiento) del widget o pila cuyo menú está abierto
    internal fun menuHole(out: Path): Boolean {
        val item = menuLeader ?: return false

        val lead = if (item.stackLeader >= 0) {
            items[item.stackLeader] ?: item
        } else {
            item
        }

        if (!baseRect(lead, holeRect)) return false

        val plate = if (lead.stack.size > 1) home.dp(5f) else 0f

        val shape = widgetShape(
            holeRect.width() + plate * 2f,
            holeRect.height() + plate * 2f,
            home.iconSize * WIDGET_RADIUS + plate
        )

        holeMatrix.reset()
        holeMatrix.postTranslate(holeRect.left - plate, holeRect.top - plate)
        holeMatrix.postScale(
            lead.pop,
            lead.pop,
            holeRect.centerX(),
            holeRect.centerY()
        )
        holeMatrix.postTranslate(pageShift(lead), 0f)

        shape.transform(holeMatrix)
        out.set(shape)

        return true
    }

    fun detach() {
        if (attached) {
            attached = false

            try {
                home.viewTreeObserver.removeOnPreDrawListener(preDraw)
            } catch (e: Throwable) {
                // La ventana ya no existe
            }
        }

        HomeWidgetsRegistry.set(home, null)
        home.scrimHole = null

        stop()
    }

    // Los widgets solo se actualizan mientras el inicio es visible
    fun start() {
        if (listening) return

        try {
            host.startListening()
            listening = true
        } catch (e: Throwable) {
            // Algunos móviles fallan aquí: los widgets se quedan como estaban
        }

        // Smart Rotate de las pilas (HomeViewStackSmart.kt)
        smartRotateStart()
    }

    fun stop() {
        smartRotateStop()

        if (!listening) return

        try {
            host.stopListening()
        } catch (e: Throwable) {
            // Nada que hacer
        }

        listening = false
    }

    // Se llama justo después de home.reloadApps()
    fun reload() {
        if (!metaLoaded) {
            loadMeta()
            metaLoaded = true
        }

        deferred?.let {
            deferred = null
            it()
        }

        val store = home.store
        var changed = false

        // Casillas de widgets que ya no existen: quedan libres
        for (cells in store.pages) {
            for (i in cells.indices) {
                val id = store.widgetIdFromSlot(cells[i]) ?: continue

                if (!items.containsKey(id)) {
                    cells[i] = null
                    changed = true
                }
            }
        }

        // Widgets a los que les falta alguna casilla: se eliminan
        refreshPlacements()

        val broken = ArrayList<WidgetItem>()

        for (item in items.values) {
            // Los miembros de una pila no ocupan casillas: solo hace falta
            // que su líder exista
            if (item.stackLeader >= 0) {
                if (!items.containsKey(item.stackLeader)) broken.add(item)
                continue
            }

            if (item.page < 0 || countCells(item) != item.cw * item.ch) {
                broken.add(item)
            }
        }

        for (item in broken) {
            dropItem(item)
            changed = true
        }

        // Vistas: se crean las que faltan y se reintentan las que fallaron
        for (item in items.values) {
            val v = item.view

            if (v == null) {
                buildView(item)
            } else if (item.fallback && providerInfo(item.id) != null) {
                buildView(item)
            }
        }

        if (changed) {
            val wasOnLibrary = home.currentPage >= store.pages.size

            home.currentPage = store.trimEmptyPages(home.currentPage)

            if (wasOnLibrary) home.currentPage = store.pages.size

            store.save()
            saveMeta()
        }

        home.invalidate()
    }

    // ── Persistencia ──

    private fun loadMeta() {
        val raw = prefs.getString("widgets", null) ?: return

        try {
            val arr = JSONArray(raw)

            val objs = ArrayList<JSONObject>()

            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue

                val id = o.optInt("id", -1)

                if (id < 0 || items.containsKey(id)) continue

                items[id] = WidgetItem(
                    id,
                    o.optInt("cw", 2).coerceIn(1, 4),
                    o.optInt("ch", 2).coerceIn(1, 4)
                )

                objs.add(o)
            }

            // Pilas: primero los líderes con su lista, luego sus miembros
            for (o in objs) {
                val leader = items[o.optInt("id", -1)] ?: continue
                val list = o.optJSONArray("stack") ?: continue

                for (k in 0 until list.length()) {
                    val m = list.optInt(k, -1)

                    if (items.containsKey(m) && !leader.stack.contains(m)) {
                        leader.stack.add(m)
                    }
                }

                if (leader.stack.size < 2 || !leader.stack.contains(leader.id)) {
                    leader.stack.clear()
                    continue
                }

                leader.active = o.optInt("active", 0)
                    .coerceIn(0, leader.stack.size - 1)

                for (m in leader.stack) {
                    if (m != leader.id) items[m]?.stackLeader = leader.id
                }
            }
        } catch (_: Exception) {
            // Datos dañados: se empieza sin widgets
        }
    }

    internal fun saveMeta() {
        val arr = JSONArray()

        for (item in items.values) {
            val o = JSONObject()
                .put("id", item.id)
                .put("cw", item.cw)
                .put("ch", item.ch)

            if (item.stackLeader >= 0) o.put("sl", item.stackLeader)

            if (item.stack.size > 1) {
                o.put("stack", JSONArray(item.stack))
                o.put("active", item.active)
            }

            arr.put(o)
        }

        prefs.edit().putString("widgets", arr.toString()).apply()
    }

    // ── Añadir ──

    // El añadido pasa por varias pantallas del sistema (permiso y
    // configuración), así que se apunta qué se estaba añadiendo
    private fun savePending(id: Int, cw: Int, ch: Int) {
        prefs.edit()
            .putInt("wPendId", id)
            .putInt("wPendCw", cw)
            .putInt("wPendCh", ch)
            .apply()
    }

    private fun pendingId(): Int = prefs.getInt("wPendId", -1)

    private fun clearPending() {
        prefs.edit().remove("wPendId").apply()
    }

    private fun toast(msg: String) {
        Toast.makeText(act, msg, Toast.LENGTH_SHORT).show()
    }

    fun addFromProvider(info: AppWidgetProviderInfo, cw: Int, ch: Int) {
        val id = try {
            host.allocateAppWidgetId()
        } catch (e: Throwable) {
            -1
        }

        if (id < 0) {
            toast("No se pudo crear el widget")
            return
        }

        // Tamaños como en iOS: pequeño 2x2, mediano 4x2 y grande 4x4
        savePending(id, if (cw <= 2) 2 else 4, if (ch <= 2) 2 else 4)

        val bound = try {
            mgr.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null)
        } catch (e: Throwable) {
            false
        }

        if (bound) {
            afterBind(id)
            return
        }

        // Android pide permiso al usuario la primera vez
        try {
            val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                .putExtra(
                    AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE,
                    info.profile
                )

            act.startActivityForResult(intent, REQ_WIDGET_BIND)
        } catch (e: Throwable) {
            cancelPending(id)
            toast("No se pudo añadir el widget")
        }
    }

    // Respuesta del permiso y de la pantalla de configuración
    fun handleResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQ_WIDGET_BIND && requestCode != REQ_WIDGET_CONFIG) {
            return false
        }

        val id = pendingId()

        if (id < 0) return true

        if (resultCode != Activity.RESULT_OK) {
            cancelPending(id)
            return true
        }

        if (requestCode == REQ_WIDGET_BIND) {
            afterBind(id)
        } else {
            finishFromPending(id)
        }

        return true
    }

    private fun afterBind(id: Int) {
        val info = providerInfo(id)

        if (info == null) {
            cancelPending(id)
            toast("El widget ya no está disponible")
            return
        }

        if (info.configure != null) {
            try {
                host.startAppWidgetConfigureActivityForResult(
                    act,
                    id,
                    0,
                    REQ_WIDGET_CONFIG,
                    null
                )

                return
            } catch (e: Throwable) {
                // No se pudo abrir la configuración: se añade tal cual
            }
        }

        finishFromPending(id)
    }

    private fun cancelPending(id: Int) {
        try {
            host.deleteAppWidgetId(id)
        } catch (e: Throwable) {
            // Ya no existía
        }

        clearPending()
    }

    private fun finishFromPending(id: Int) {
        val cw = prefs.getInt("wPendCw", 2)
        val ch = prefs.getInt("wPendCh", 2)

        clearPending()

        if (home.loaded) {
            finishAdd(id, cw, ch)
        } else {
            // La actividad se recreó: se coloca cuando HomeView ya cargó
            deferred = { finishAdd(id, cw, ch) }
        }
    }

    private fun finishAdd(id: Int, cw: Int, ch: Int) {
        val store = home.store
        val spot = findSpot(cw, ch)
        val slot = store.widgetSlot(id)

        val cells = store.pages[spot[0]]

        for (r in 0 until ch) {
            for (c in 0 until cw) {
                cells[(spot[2] + r) * home.cols + spot[1] + c] = slot
            }
        }

        val item = WidgetItem(id, cw, ch)

        items[id] = item

        store.save()
        saveMeta()

        refreshPlacements()
        buildView(item)

        // Si venía del "+" de Edit Stack, entra en esa pila
        val joined = stackEditorAfterAdd(item)

        if (!joined && spot[0] != home.currentPage) {
            home.animateToPage(spot[0])
        }

        // En la página de Widgets se baja hasta el widget recién añadido
        if (!joined && spot[0] == TODAY_PAGE) {
            home.todayReveal(spot[2], ch)
        }

        home.invalidate()
    }

    // Busca un hueco libre: primero en la página actual, luego en las demás
    // y, si no cabe en ninguna, en una página nueva. Devuelve [página, col, fila]
    private fun findSpot(cw: Int, ch: Int): IntArray {
        val store = home.store
        val pages = store.pages
        val cols = home.cols

        val first = if (home.currentPage in pages.indices) {
            home.currentPage
        } else {
            (pages.size - 1).coerceAtLeast(0)
        }

        val order = ArrayList<Int>()

        order.add(first)

        for (p in pages.indices) {
            // La página de Widgets solo se usa si es donde se está añadiendo
            if (p != first && p != TODAY_PAGE) order.add(p)
        }

        for (p in order) {
            val cells = pages.getOrNull(p) ?: continue
            val rows = home.rowsOf(p)

            for (row in 0..(rows - ch)) {
                for (col in 0..(cols - cw)) {
                    var free = true

                    for (r in 0 until ch) {
                        for (c in 0 until cw) {
                            if (cells[(row + r) * cols + col + c] != null) {
                                free = false
                            }
                        }
                    }

                    if (free) return intArrayOf(p, col, row)
                }
            }
        }

        pages.add(arrayOfNulls(home.perPage))

        return intArrayOf(pages.size - 1, 0, 0)
    }

    // ── Mover y quitar ──

    // ── Reordenar la página de Widgets mientras se arrastra ──
    //
    // Al empezar a arrastrar se guarda cómo estaba la página (dragSnap). Cada
    // vez que el widget cruza a otra casilla la disposición se calcula de
    // nuevo desde esa copia, no desde el estado actual: los widgets se apartan
    // al cruzarlos y vuelven a su sitio si el dedo regresa, sin que los
    // cambios se vayan acumulando. Nada se guarda hasta soltar.

    private var dragSnap: Array<String?>? = null
    private var dragSnapId = -1
    private var dragSnapPage = -1

    private val glideTmp = RectF()
    private var glideAnimator: ValueAnimator? = null

    internal fun beginDragSession(item: WidgetItem) {
        endDragSession()
        refreshPlacements()

        if (item.page < 0) return

        val cells = home.store.pages.getOrNull(item.page) ?: return

        dragSnap = cells.copyOf()
        dragSnapId = item.id
        dragSnapPage = item.page
    }

    internal fun endDragSession() {
        dragSnap = null
        dragSnapId = -1
        dragSnapPage = -1
    }

    // Devuelve la página a como estaba al empezar a arrastrar
    private fun restoreSnapshotLayout() {
        val snap = dragSnap ?: return
        val page = dragSnapPage
        val live = home.store.pages.getOrNull(page) ?: return

        if (snap.size != live.size || snap.contentEquals(live)) return

        val before = glideBegin(page)

        snap.copyInto(live)

        refreshPlacements()
        if (page == TODAY_PAGE) home.todayClamp()
        glideApply(before, null, page)
    }

    // El gesto se canceló: no se queda nada de lo que se iba previendo
    internal fun cancelDragSession() {
        if (dragSnap == null) return

        restoreSnapshotLayout()
        endDragSession()

        home.store.save()

        layer.invalidate()
        root.dragOverlay.invalidate()
        home.invalidate()
    }

    // Antes de recolocar una página: dónde se ve ahora cada widget y cada
    // icono (en píxeles, contando lo que ya estuvieran deslizando)
    private fun glideBegin(page: Int): GlideSnap {
        val widgets = HashMap<Int, FloatArray>()
        val icons = HashMap<String, FloatArray>()

        for (o in items.values) {
            if (o.stackLeader >= 0 || o.page != page) continue
            if (!baseRect(o, glideTmp)) continue

            widgets[o.id] = floatArrayOf(
                glideTmp.left + o.glideX,
                glideTmp.top + o.glideY
            )
        }

        val cells = home.store.pages.getOrNull(page)

        // La página de Widgets no tiene iconos
        if (cells != null && page != TODAY_PAGE) {
            for (i in cells.indices) {
                val v = cells[i] ?: continue

                if (home.store.isWidgetSlot(v)) continue

                val g = IconGlide.map[v]

                icons[v] = floatArrayOf(
                    (i % home.cols) * home.cellW + (g?.get(0) ?: 0f),
                    (i / home.cols) * home.cellH + (g?.get(1) ?: 0f)
                )
            }
        }

        return GlideSnap(widgets, icons)
    }

    // Después de recolocar: cada widget o icono que cambió de sitio arranca
    // donde se veía y se desliza hasta su casilla nueva. El widget que se
    // arrastra no se desliza: sigue al dedo
    private fun glideApply(before: GlideSnap, dragged: WidgetItem?, page: Int) {
        var any = false

        for (o in items.values) {
            if (o.stackLeader >= 0) continue

            val old = before.widgets[o.id]

            if (
                o === dragged ||
                old == null ||
                o.page != page ||
                !baseRect(o, glideTmp)
            ) {
                o.glideX = 0f
                o.glideY = 0f
                continue
            }

            val gx = old[0] - glideTmp.left
            val gy = old[1] - glideTmp.top

            if (abs(gx) < 1f && abs(gy) < 1f) {
                o.glideX = 0f
                o.glideY = 0f
                continue
            }

            o.glideX = gx
            o.glideY = gy
            any = true
        }

        IconGlide.map.clear()

        val cells = home.store.pages.getOrNull(page)

        if (cells != null && page != TODAY_PAGE) {
            for (i in cells.indices) {
                val v = cells[i] ?: continue

                if (home.store.isWidgetSlot(v)) continue

                val old = before.icons[v] ?: continue

                val gx = old[0] - (i % home.cols) * home.cellW
                val gy = old[1] - (i / home.cols) * home.cellH

                if (abs(gx) < 1f && abs(gy) < 1f) continue

                IconGlide.map[v] = floatArrayOf(gx, gy)
                any = true
            }
        }

        glideRun(any)
    }

    private fun glideRun(any: Boolean) {
        val prev = glideAnimator

        glideAnimator = null
        prev?.cancel()

        if (!any) return

        val moving = items.values.filter { it.glideX != 0f || it.glideY != 0f }
        val sx = FloatArray(moving.size) { moving[it].glideX }
        val sy = FloatArray(moving.size) { moving[it].glideY }

        val keys = ArrayList<String>(IconGlide.map.keys)
        val ix = FloatArray(keys.size) { IconGlide.map[keys[it]]?.get(0) ?: 0f }
        val iy = FloatArray(keys.size) { IconGlide.map[keys[it]]?.get(1) ?: 0f }

        val a = ValueAnimator.ofFloat(1f, 0f)

        a.duration = GLIDE_MS
        a.interpolator = DecelerateInterpolator(1.6f)

        a.addUpdateListener { va ->
            val f = va.animatedValue as Float

            for (i in moving.indices) {
                moving[i].glideX = sx[i] * f
                moving[i].glideY = sy[i] * f
            }

            for (i in keys.indices) {
                IconGlide.map[keys[i]] = floatArrayOf(ix[i] * f, iy[i] * f)
            }

            home.invalidate()
            root.dragOverlay.invalidate()
        }

        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(an: Animator) {
                // Si otra animación tomó el relevo, esta ya no manda
                if (glideAnimator !== a) return

                glideAnimator = null

                for (o in moving) {
                    o.glideX = 0f
                    o.glideY = 0f
                }

                for (k in keys) IconGlide.map.remove(k)

                home.invalidate()
                root.dragOverlay.invalidate()
            }
        })

        glideAnimator = a
        a.start()
    }

    // ¿El centro del widget arrastrado está sobre otro del mismo tamaño?
    // Entonces no se reordena: soltarlo ahí lo apila (tryStack)
    private fun overStackTarget(
        item: WidgetItem,
        page: Int,
        cx: Float,
        cy: Float
    ): Boolean {
        if (item.stack.size > 1 || item.stackLeader >= 0) return false

        for (o in items.values) {
            if (o === item || o.stackLeader >= 0 || o.page != page) continue
            if (o.cw != item.cw || o.ch != item.ch) continue
            if (!baseRect(o, glideTmp)) continue

            val insetX = glideTmp.width() * 0.22f
            val insetY = glideTmp.height() * 0.22f

            val l = glideTmp.left + o.glideX + insetX
            val r = glideTmp.right + o.glideX - insetX
            val t = glideTmp.top + o.glideY + insetY
            val b = glideTmp.bottom + o.glideY - insetY

            if (cx >= l && cx <= r && cy >= t && cy <= b) return true
        }

        return false
    }

    // Reordena en tiempo real al cruzar a otra casilla, en la página de
    // Widgets y en las de apps. Devuelve el nuevo desplazamiento del widget
    // para mantenerlo exactamente bajo el dedo después de que cambie su
    // posición base en la cuadrícula.
    internal fun previewDragMove(
        item: WidgetItem,
        dx: Float,
        dy: Float
    ): FloatArray? {
        val page = home.currentPage

        // Fuera de la página donde empezó el arrastre esta vuelve a su sitio
        if (dragSnapPage >= 0 && page != dragSnapPage) {
            restoreSnapshotLayout()
            return null
        }

        // Solo se reordena en la página del propio widget
        if (item.page != page) return null

        val live = home.store.pages.getOrNull(page) ?: return null

        if (dragSnapId != item.id) beginDragSession(item)

        if (!baseRect(item, tmp)) return null

        val oldLeft = tmp.left + dx
        val oldTop = tmp.top + dy

        // Sobre otro widget del mismo tamaño se espera: soltar ahí apila
        val cx = (tmp.left + tmp.right) / 2f + dx
        val cy = (tmp.top + tmp.bottom) / 2f + dy

        if (overStackTarget(item, page, cx, cy)) return null

        val padX = (home.cellW - home.iconSize) / 2f
        val padY = (home.cellH - home.iconSize - home.dp(18f)) / 2f

        val col = ((oldLeft - home.gridLeft - padX) / home.cellW)
            .roundToInt()
            .coerceIn(0, home.cols - item.cw)

        val row = ((oldTop + home.pageScrollY(page) -
            home.gridTop - padY) / home.cellH)
            .roundToInt()
            .coerceIn(0, home.rowsOf(page) - item.ch)

        // Si no hay sitio para todos, o algo no cuadra, no se toca nada
        val next = planLayout(item, col, row, page) ?: return null

        if (!layoutSound(next, live, item)) return null
        if (!commitCells(item, page, live, next)) return null
        if (!baseRect(item, tmp2)) return null

        return floatArrayOf(oldLeft - tmp2.left, oldTop - tmp2.top)
    }

    // Suelta un widget arrastrado: se coloca en la casilla más cercana
    // de su misma página si está libre; si no, vuelve a su sitio
    fun dropWidget(item: WidgetItem, dx: Float, dy: Float): Boolean {
        val ok = dropWidgetCore(item, dx, dy)

        endDragSession()

        // Lo previsto durante el arrastre no se guarda hasta aquí
        home.store.save()

        layer.invalidate()
        root.dragOverlay.invalidate()
        home.invalidate()

        return ok
    }

    private fun dropWidgetCore(item: WidgetItem, dx: Float, dy: Float): Boolean {
        // Si el widget salió de su página, esta vuelve a como estaba
        if (dragSnapPage >= 0 && home.currentPage != dragSnapPage) {
            restoreSnapshotLayout()
        }

        if (tryStack(item, dx, dy)) return true

        if (!baseRect(item, tmp)) return false

        val padX = (home.cellW - home.iconSize) / 2f
        val padY = (home.cellH - home.iconSize - home.dp(18f)) / 2f

        val col = ((tmp.left + dx - home.gridLeft - padX) / home.cellW)
            .roundToInt()
            .coerceIn(0, home.cols - item.cw)

        // tmp ya incluye el desplazamiento de la página de origen; la fila se
        // calcula sobre la página donde se suelta
        val row = ((tmp.top + dy + home.pageScrollY(home.currentPage) -
            home.gridTop - padY) / home.cellH)
            .roundToInt()
            .coerceIn(0, home.rowsOf(home.currentPage) - item.ch)

        // Se suelta en la página que se está viendo (puede ser otra distinta
        // de la de origen si se arrastró hasta el borde)
        return moveWidget(item, col, row, home.currentPage)
    }

    // Coloca el widget en (col, fila) de la página indicada. Los otros
    // widgets no se pueden pisar, pero los iconos se apartan: pasan al
    // primer hueco libre (en esa página, en las siguientes o en una nueva)
    private fun moveWidget(
        item: WidgetItem,
        col: Int,
        row: Int,
        page: Int
    ): Boolean {
        // Los demás widgets (y los iconos) se apartan para hacer sitio, igual
        // que durante el arrastre. Si no cabe todo, en las páginas de apps
        // queda el método de siempre (iconos a otras páginas; los widgets no
        // se pisan)
        if (movePlanned(item, col, row, page)) return true

        if (page == TODAY_PAGE) return false

        val store = home.store
        val pages = store.pages
        val target = pages.getOrNull(page) ?: return false
        val cols = home.cols

        if (col < 0 || row < 0) return false
        if (col + item.cw > cols || row + item.ch > home.rowsOf(page)) return false

        val slot = store.widgetSlot(item.id)

        val displaced = ArrayList<String>()

        for (r in 0 until item.ch) {
            for (c in 0 until item.cw) {
                val s = target[(row + r) * cols + col + c]

                if (s == null || s == slot) continue

                if (store.isWidgetSlot(s)) return false

                displaced.add(s)
            }
        }

        // Casillas antiguas del widget (en cualquier página)
        for (cells in pages) {
            for (i in cells.indices) {
                if (cells[i] == slot) cells[i] = null
            }
        }

        for (r in 0 until item.ch) {
            for (c in 0 until item.cw) {
                target[(row + r) * cols + col + c] = slot
            }
        }

        for (icon in displaced) relocateIcon(icon, page)

        home.currentPage = store.trimEmptyPages(home.currentPage)

        store.save()

        layer.invalidate()
        home.invalidate()

        return true
    }

    // Disposición de la página de Widgets si item se coloca en (col, fila).
    // Los demás widgets conservan su orden y se apartan: se vuelven a colocar
    // uno tras otro, así que arrastrar en vertical recoloca todo solo. Las
    // pilas viajan enteras con su líder (los miembros no ocupan casillas).
    // Devuelve null si no cabe todo o si algo no cuadra; entonces no se toca
    // ninguna posición.
    private fun planTodayLayout(
        item: WidgetItem,
        col: Int,
        row: Int
    ): Array<String?>? {
        val store = home.store
        val cols = home.cols
        val rows = home.rowsOf(TODAY_PAGE)
        val live = store.pages.getOrNull(TODAY_PAGE) ?: return null

        // Se parte de la copia del inicio del arrastre, si la hay
        val snap = dragSnap
        val useSnap = snap != null && dragSnapId == item.id &&
            dragSnapPage == TODAY_PAGE && snap.size == live.size

        val base: Array<String?> = if (useSnap && snap != null) snap else live

        if (base.size < cols * rows) return null
        if (col < 0 || row < 0) return null
        if (col + item.cw > cols || row + item.ch > rows) return null

        // Dónde está cada widget en la base: id -> [columna, fila, casillas]
        val found = LinkedHashMap<Int, IntArray>()
        val blocked = BooleanArray(base.size)

        for (i in base.indices) {
            val value = base[i] ?: continue
            val id = store.widgetIdFromSlot(value)

            if (id == null) {
                // Lo que no es un widget no se mueve ni se pisa
                blocked[i] = true
                continue
            }

            val f = found[id]

            if (f == null) {
                found[id] = intArrayOf(i % cols, i / cols, 1)
            } else {
                f[2]++
            }
        }

        val others = ArrayList<TodayEntry>()
        var dragged: TodayEntry? = null

        for ((id, f) in found) {
            val o = items[id] ?: return null

            if (o.stackLeader >= 0 || f[2] != o.cw * o.ch) return null

            val entry = TodayEntry(id, o.cw, o.ch, f[0], f[1])

            if (id == item.id) {
                dragged = entry
            } else {
                others.add(entry)
            }
        }

        others.sortWith(compareBy<TodayEntry> { it.row }.thenBy { it.col })

        val targetIdx = row * cols + col
        val origIdx = dragged?.let { it.row * cols + it.col } ?: -1
        val insertAt = todayInsertIndex(others, cols, origIdx, targetIdx)

        // Mismo orden que al empezar: todo queda exactamente como estaba
        if (dragged != null) {
            var origPos = 0

            for (o in others) {
                if (o.row * cols + o.col < origIdx) origPos++
            }

            if (insertAt == origPos) return base.copyOf()
        }

        val order = ArrayList<TodayEntry>(others)

        order.add(
            insertAt.coerceIn(0, order.size),
            TodayEntry(item.id, item.cw, item.ch, col, row)
        )

        val placed = packTodayOrder(order, cols, rows, blocked) ?: return null

        val next = arrayOfNulls<String>(base.size)

        for (i in base.indices) {
            val value = base[i]

            if (value != null && store.widgetIdFromSlot(value) == null) {
                next[i] = value
            }
        }

        for (e in order) {
            val p = placed[e.id] ?: return null
            val slot = store.widgetSlot(e.id)

            for (yy in p[1] until p[1] + e.ch) {
                for (xx in p[0] until p[0] + e.cw) {
                    next[yy * cols + xx] = slot
                }
            }
        }

        return next
    }

    // Comprobación final antes de escribir: no se pierde ni se duplica nada
    // (ni iconos, ni carpetas, ni widgets), ningún widget cambia de tamaño,
    // ninguna pila se rompe y el arrastrado queda entero
    private fun layoutSound(
        next: Array<String?>,
        live: Array<String?>,
        item: WidgetItem
    ): Boolean {
        val store = home.store

        if (next.size != live.size) return false

        val slot = store.widgetSlot(item.id)
        val before = HashMap<String, Int>()
        val after = HashMap<String, Int>()

        for (v in live) {
            if (v != null && v != slot) before[v] = (before[v] ?: 0) + 1
        }

        for (v in next) {
            if (v != null && v != slot) after[v] = (after[v] ?: 0) + 1
        }

        if (before != after) return false

        for ((v, n) in after) {
            val id = store.widgetIdFromSlot(v) ?: continue
            val o = items[id] ?: return false

            if (o.stackLeader >= 0 || n != o.cw * o.ch) return false
        }

        return next.count { it == slot } == item.cw * item.ch
    }

    // Aplica una disposición ya validada y desliza lo que se aparta.
    // Devuelve true si algo cambió.
    private fun commitCells(
        item: WidgetItem,
        page: Int,
        live: Array<String?>,
        next: Array<String?>
    ): Boolean {
        val pages = home.store.pages
        val slot = home.store.widgetSlot(item.id)
        val fromOtherPage = item.page != page

        if (!fromOtherPage && next.contentEquals(live)) return false

        val before = glideBegin(page)

        // Si venía de otra página, deja allí sus casillas
        if (fromOtherPage) {
            for (p in pages.indices) {
                if (p == page) continue

                val cells = pages[p]

                for (i in cells.indices) {
                    if (cells[i] == slot) cells[i] = null
                }
            }
        }

        next.copyInto(live)

        refreshPlacements()
        if (page == TODAY_PAGE) home.todayClamp()
        glideApply(before, item, page)

        return true
    }

    // Soltar un widget: se coloca y los demás se apartan. Devuelve false si
    // no hay sitio para todos (entonces no se toca ninguna posición)
    private fun movePlanned(
        item: WidgetItem,
        col: Int,
        row: Int,
        page: Int
    ): Boolean {
        val store = home.store
        val live = store.pages.getOrNull(page) ?: return false

        refreshPlacements()

        val next = planLayout(item, col, row, page) ?: return false

        if (!layoutSound(next, live, item)) return false

        commitCells(item, page, live, next)

        home.currentPage = store.trimEmptyPages(home.currentPage)
        store.save()

        layer.invalidate()
        root.dragOverlay.invalidate()
        home.invalidate()

        return true
    }

    private fun planLayout(
        item: WidgetItem,
        col: Int,
        row: Int,
        page: Int
    ): Array<String?>? =
        if (page == TODAY_PAGE) {
            planTodayLayout(item, col, row)
        } else {
            planPageLayout(item, col, row, page)
        }

    // Disposición de una página de apps si item se coloca en (col, fila): el
    // widget va exactamente donde se pide. Los widgets que estorban se van
    // al hueco libre más cercano (conservando su tamaño) y los iconos y
    // carpetas que tapaba, a la casilla libre más cercana. Lo demás no se
    // mueve. Devuelve null si no cabe todo en la página.
    private fun planPageLayout(
        item: WidgetItem,
        col: Int,
        row: Int,
        page: Int
    ): Array<String?>? {
        val store = home.store
        val cols = home.cols
        val rows = home.rowsOf(page)
        val live = store.pages.getOrNull(page) ?: return null

        val snap = dragSnap
        val useSnap = snap != null && dragSnapId == item.id &&
            dragSnapPage == page && snap.size == live.size

        val base: Array<String?> = if (useSnap && snap != null) snap else live

        val total = cols * rows

        if (base.size < total) return null
        if (col < 0 || row < 0) return null
        if (col + item.cw > cols || row + item.ch > rows) return null

        val draggedSlot = store.widgetSlot(item.id)

        // Dónde está cada widget (menos el arrastrado): id -> [col, fila, casillas]
        val found = LinkedHashMap<Int, IntArray>()
        var origCol = -1
        var origRow = -1

        for (i in 0 until total) {
            val v = base[i] ?: continue
            val id = store.widgetIdFromSlot(v) ?: continue

            if (id == item.id) {
                if (origCol < 0) {
                    origCol = i % cols
                    origRow = i / cols
                }

                continue
            }

            val f = found[id]

            if (f == null) {
                found[id] = intArrayOf(i % cols, i / cols, 1)
            } else {
                f[2]++
            }
        }

        // Misma casilla que al empezar: todo queda exactamente como estaba
        if (origCol == col && origRow == row) return base.copyOf()

        val used = BooleanArray(total)
        val next = arrayOfNulls<String>(base.size)

        // 1. El widget arrastrado ocupa su sitio
        for (yy in row until row + item.ch) {
            for (xx in col until col + item.cw) {
                used[yy * cols + xx] = true
                next[yy * cols + xx] = draggedSlot
            }
        }

        // 2. Los widgets que no estorban se quedan; los demás se apartan
        val movers = ArrayList<TodayEntry>()

        for ((id, f) in found) {
            val o = items[id] ?: return null

            if (o.stackLeader >= 0 || f[2] != o.cw * o.ch) return null

            val hits = f[0] < col + item.cw && f[0] + o.cw > col &&
                f[1] < row + item.ch && f[1] + o.ch > row

            if (hits) {
                movers.add(TodayEntry(id, o.cw, o.ch, f[0], f[1]))
                continue
            }

            val slot = store.widgetSlot(id)

            for (yy in f[1] until f[1] + o.ch) {
                for (xx in f[0] until f[0] + o.cw) {
                    used[yy * cols + xx] = true
                    next[yy * cols + xx] = slot
                }
            }
        }

        // 3. Iconos y carpetas: los que no quedan bajo el widget no se mueven
        val displaced = ArrayList<Pair<Int, String>>()

        for (i in 0 until total) {
            val v = base[i] ?: continue

            if (store.widgetIdFromSlot(v) != null) continue

            val x = i % cols
            val y = i / cols

            if (x >= col && x < col + item.cw && y >= row && y < row + item.ch) {
                displaced.add(Pair(i, v))
            } else {
                used[i] = true
                next[i] = v
            }
        }

        // 4. Cada widget apartado va al hueco libre más cercano
        movers.sortWith(compareBy<TodayEntry> { it.row }.thenBy { it.col })

        for (m in movers) {
            var bx = -1
            var by = -1
            var best = Int.MAX_VALUE

            for (y in 0..(rows - m.ch)) {
                for (x in 0..(cols - m.cw)) {
                    if (!todayFits(used, cols, x, y, m.cw, m.ch)) continue

                    val cost = abs(x - m.col) + abs(y - m.row)

                    if (cost < best) {
                        best = cost
                        bx = x
                        by = y
                    }
                }
            }

            if (bx < 0) return null

            val slot = store.widgetSlot(m.id)

            for (yy in by until by + m.ch) {
                for (xx in bx until bx + m.cw) {
                    used[yy * cols + xx] = true
                    next[yy * cols + xx] = slot
                }
            }
        }

        // 5. Cada icono tapado va a la casilla libre más cercana
        for ((idx, v) in displaced) {
            var bi = -1
            var best = Int.MAX_VALUE

            for (i in 0 until total) {
                if (used[i]) continue

                val cost = abs(i % cols - idx % cols) + abs(i / cols - idx / cols)

                if (cost < best) {
                    best = cost
                    bi = i
                }
            }

            if (bi < 0) return null

            used[bi] = true
            next[bi] = v
        }

        return next
    }

    // Busca sitio para un icono desplazado por un widget
    private fun relocateIcon(slot: String, from: Int) {
        val pages = home.store.pages

        val order = ArrayList<Int>()

        for (p in from until pages.size) order.add(p)
        for (p in 0 until from) order.add(p)

        for (p in order) {
            // La página de Widgets no admite iconos
            if (p == TODAY_PAGE) continue

            val cells = pages.getOrNull(p) ?: continue

            for (i in cells.indices) {
                if (cells[i] == null) {
                    cells[i] = slot
                    return
                }
            }
        }

        val fresh = arrayOfNulls<String>(home.perPage)

        fresh[0] = slot

        pages.add(fresh)
    }

    // ── Menú contextual ──

    // Abre el menú bajo el widget (o encima si no cabe). El widget crece solo
    // lo que cabe en el hueco entre widgets para no chocar con nada
    internal fun openMenu(item: WidgetItem) {
        refreshPlacements()

        if (!baseRect(item, tmp)) return

        val gap = (home.cellH + home.iconSize) * 0.1235f
        val pop = (1f + 0.8f * gap / tmp.width()).coerceAtMost(1.12f)

        val shift = pageShift(item)
        val cx = (tmp.left + tmp.right) / 2f + shift
        val cy = (tmp.top + tmp.bottom) / 2f
        val hw = tmp.width() * pop / 2f
        val hh = tmp.height() * pop / 2f

        val r = RectF(cx - hw, cy - hh, cx + hw, cy + hh)

        val stack = item.stack.size > 1
        val shown = activeOf(item)

        mKinds.clear()
        mLabels.clear()

        mKinds.add(WM_CONFIG)
        mLabels.add("Edit \u201c" + shown.label.ifEmpty { "Widget" } + "\u201d")

        if (stack) {
            mKinds.add(WM_STACK)
            mLabels.add("Edit Stack")
        }

        mKinds.add(WM_EDIT_HOME)
        mLabels.add("Edit Home Screen")

        mKinds.add(WM_REMOVE)
        mLabels.add(if (stack) "Remove Stack" else "Remove Widget")

        val rowH = home.dp(43f)
        val sizeH = home.dp(62f)
        val padV = home.dp(9.5f)
        val margin = home.dp(16f)
        val panelW = min(home.width * 0.62f, home.dp(280f))
        val panelH = padV * 2f + sizeH + rowH * mKinds.size

        var top = r.bottom + home.dp(12f)
        var below = true

        if (top + panelH > home.height - home.bottomInset - margin) {
            top = r.top - home.dp(12f) - panelH
            below = false
        }

        if (top < home.topInset + home.dp(8f)) {
            top = home.topInset + home.dp(8f)
        }

        val leftSide = r.centerX() < home.width * 0.45f

        var left = if (leftSide) r.left else r.right - panelW

        left = left.coerceIn(margin, home.width - margin - panelW)

        mPanel.set(left, top, left + panelW, top + panelH)

        mPivotX = if (leftSide) left else left + panelW
        mPivotY = if (below) top else top + panelH

        val inner = panelW - home.dp(24f)
        val each = inner / 3f

        for (i in 0 until 3) {
            val l = left + home.dp(12f) + i * each

            mSizeBtns[i].set(
                l + home.dp(8f),
                top + padV + home.dp(4f),
                l + each - home.dp(8f),
                top + padV + sizeH - home.dp(4f)
            )
        }

        mRows.clear()

        for (i in mKinds.indices) {
            val y = top + padV + sizeH + i * rowH

            mRows.add(RectF(left, y, left + panelW, y + rowH))
        }

        mGlass.shader = LinearGradient(
            left,
            top,
            left + panelW,
            top + panelH,
            0xF4EEF3FF.toInt(),
            0xF2E3F3F2.toInt(),
            Shader.TileMode.CLAMP
        )

        mPop = pop
        menuT = 0f
        menuLeader = item

        home.invalidate()
        root.dragOverlay.invalidate()
    }

    internal fun closeMenu() {
        if (menuLeader == null) return

        menuLeader = null
        menuT = 0f

        home.invalidate()
        layer.invalidate()
        root.dragOverlay.invalidate()
    }

    internal fun menuTap(x: Float, y: Float) {
        val leader = menuLeader ?: return

        if (!mPanel.contains(x, y)) {
            closeMenu()
            return
        }

        val sizes = arrayOf(intArrayOf(2, 2), intArrayOf(4, 2), intArrayOf(4, 4))

        for (i in 0 until 3) {
            if (mSizeBtns[i].contains(x, y)) {
                closeMenu()
                resizeWidget(leader, sizes[i][0], sizes[i][1])
                return
            }
        }

        for (i in mRows.indices) {
            if (!mRows[i].contains(x, y)) continue

            val kind = mKinds[i]

            closeMenu()

            when (kind) {
                WM_CONFIG -> editWidgetConfig(leader)

                WM_STACK -> editStack(leader)

                WM_EDIT_HOME -> {
                    home.editMode = true
                    home.editJustEntered = true
                    home.invalidate()
                }

                WM_REMOVE -> {
                    if (leader.stack.size > 1) {
                        confirmRemoveStack(leader)
                    } else {
                        confirmRemove(leader)
                    }
                }
            }

            return
        }
    }

    // Ajustes del widget que se está viendo (su pantalla de configuración)
    private fun editWidgetConfig(item: WidgetItem) {
        val a = activeOf(item)
        val info = providerInfo(a.id)

        if (info == null || info.configure == null) {
            toast("Este widget no tiene ajustes")
            return
        }

        try {
            host.startAppWidgetConfigureActivityForResult(
                act,
                a.id,
                0,
                REQ_WIDGET_EDIT,
                null
            )
        } catch (e: Throwable) {
            toast("No se pudo abrir los ajustes")
        }
    }

    // Pantalla "Edit Stack" (HomeViewStackEdit.kt)
    private fun editStack(leader: WidgetItem) {
        openStackEditor(leader)
    }

    private fun confirmRemoveStack(leader: WidgetItem) {
        home.openConfirmAlert(
            "Remove Stack?",
            "Removing this widget stack will not delete any apps or data.",
            "Remove"
        ) {
            val ids = ArrayList<Int>(leader.stack)

            for (id in ids.reversed()) {
                items[id]?.let { removeWidget(it) }
            }
        }
    }

    // Cambia el tamaño (2x2, 4x2 o 4x4) de un widget o de toda su pila
    // Rectángulo que ocuparía el widget con otro tamaño (para el tirador)
    internal fun sizeRect(item: WidgetItem, cw: Int, ch: Int, out: RectF): Boolean {
        if (!baseRect(item, tmp2)) return false

        val small = home.cellH + home.iconSize
        val gap = small * 0.1235f
        val fullW = 2f * small + gap

        val shift = pageShift(item)

        val width = if (cw >= 4) fullW else small
        val height = (ch - 1) * home.cellH + home.iconSize

        val left = if (cw >= 4) {
            (home.width - fullW) / 2f + shift
        } else {
            tmp2.left + shift
        }

        out.set(left, tmp2.top, left + width, tmp2.top + height)

        return true
    }

    // Cuánto se separa el tirador del borde del widget: centrado sobre el
    // contorno de la placa de la pila, o del propio widget si no es pila
    internal fun handleOutward(item: WidgetItem): Float {
        val plate = if (item.stack.size > 1) home.dp(5f) else 0f

        // Centro del tirador justo sobre la línea exterior de la placa si es
        // una pila; en un widget suelto, un poco fuera de su borde
        return if (plate > 0f) plate + home.dp(0.5f) else home.dp(2.5f)
    }

    // ¿El dedo toca el tirador de la esquina inferior derecha?
    internal fun handleHit(item: WidgetItem, x: Float, y: Float): Boolean {
        if (!baseRect(item, tmp)) return false

        // Centro de la cápsula: sobre la diagonal de la esquina
        val corner = home.iconSize * WIDGET_RADIUS
        val off = corner - 0.794f * (corner + handleOutward(item))

        val cx = tmp.right + pageShift(item) - off
        val cy = tmp.bottom - off

        return hypot(x - cx, y - cy) <= home.dp(32f)
    }

    // Tamaño (2x2, 4x2 o 4x4) cuya esquina inferior derecha está más cerca
    internal fun sizeForDrag(item: WidgetItem, x: Float, y: Float): IntArray {
        val cands = arrayOf(intArrayOf(2, 2), intArrayOf(4, 2), intArrayOf(4, 4))
        val r = RectF()

        var best = cands[0]
        var bestD = Float.MAX_VALUE

        for (cand in cands) {
            if (item.row + cand[1] > home.rowsOf(item.page)) continue
            if (!sizeRect(item, cand[0], cand[1], r)) continue

            val d = hypot(x - r.right, y - r.bottom)

            if (d < bestD) {
                bestD = d
                best = cand
            }
        }

        return best
    }

    internal fun resizeWidget(leader: WidgetItem, ncw: Int, nch: Int) {
        if (leader.cw == ncw && leader.ch == nch) return

        val store = home.store
        val cols = home.cols
        val rows = home.rowsOf(leader.page)
        val slot = store.widgetSlot(leader.id)

        val oldPage = leader.page
        val cells = store.pages.getOrNull(oldPage) ?: return

        for (i in cells.indices) {
            if (cells[i] == slot) cells[i] = null
        }

        fun fits(cs: Array<String?>, col: Int, row: Int): Boolean {
            if (col < 0 || row < 0) return false
            if (col + ncw > cols || row + nch > rows) return false

            for (r in 0 until nch) {
                for (c in 0 until ncw) {
                    if (cs[(row + r) * cols + col + c] != null) return false
                }
            }

            return true
        }

        var page = oldPage
        var col = leader.col.coerceIn(0, cols - ncw)
        var row = leader.row.coerceIn(0, rows - nch)

        if (!fits(cells, col, row)) {
            var found = false

            loop@ for (r in 0..(rows - nch)) {
                for (c in 0..(cols - ncw)) {
                    if (fits(cells, c, r)) {
                        col = c
                        row = r
                        found = true
                        break@loop
                    }
                }
            }

            if (!found) {
                val spot = findSpot(ncw, nch)

                page = spot[0]
                col = spot[1]
                row = spot[2]
            }
        }

        val target = store.pages[page]

        for (r in 0 until nch) {
            for (c in 0 until ncw) {
                target[(row + r) * cols + col + c] = slot
            }
        }

        leader.cw = ncw
        leader.ch = nch

        for (id in leader.stack) {
            items[id]?.let {
                it.cw = ncw
                it.ch = nch
            }
        }

        store.save()
        saveMeta()

        refreshPlacements()

        if (page != home.currentPage) home.animateToPage(page)

        layer.invalidate()
        home.invalidate()
    }

    // ── Pilas ──

    // Widget que se está viendo ahora (el propio item si no es una pila)
    internal fun activeOf(item: WidgetItem): WidgetItem {
        if (item.stack.size < 2) return item

        val id = item.stack.getOrNull(item.active) ?: return item

        return items[id] ?: item
    }

    internal fun stackBusy(item: WidgetItem): Boolean = item.anim != null

    // El dedo arrastra la pila: en los extremos hay un poco de resistencia
    internal fun stackDragTo(item: WidgetItem, dy: Float) {
        val h = item.lastH.toFloat().coerceAtLeast(1f) + home.dp(STACK_GAP_DP)

        var s = dy

        if (s < 0f && item.active >= item.stack.size - 1) s *= 0.25f
        if (s > 0f && item.active <= 0) s *= 0.25f

        item.scroll = s.coerceIn(-h, h)
        item.dotsUntil = SystemClock.uptimeMillis() + 1500L

        syncAnimationFrame()
        layer.invalidate()
    }

    // Al soltar: cambia de widget si se arrastró lo bastante o con un lanzamiento
    internal fun stackRelease(item: WidgetItem, vel: Float) {
        val h = item.lastH.toFloat().coerceAtLeast(1f) + home.dp(STACK_GAP_DP)
        val s = item.scroll

        var dir = 0

        if (
            s < 0f &&
            item.active < item.stack.size - 1 &&
            (s < -h * 0.25f || vel < -900f)
        ) {
            dir = 1
        } else if (
            s > 0f &&
            item.active > 0 &&
            (s > h * 0.25f || vel > 900f)
        ) {
            dir = -1
        }

        runStackAnim(item, dir, true)
    }

    // Anima el cambio de widget de la pila (dir: 1 = siguiente,
    // -1 = anterior, 0 = vuelve al sitio). manual = lo ha hecho el usuario
    // con el dedo; Smart Rotate aprende de esos cambios
    internal fun runStackAnim(item: WidgetItem, dir: Int, manual: Boolean) {
        val h = item.lastH.toFloat().coerceAtLeast(1f) + home.dp(STACK_GAP_DP)
        val s = item.scroll

        val to = when (dir) {
            1 -> -h
            -1 -> h
            else -> 0f
        }

        item.anim?.cancel()

        val anim = ValueAnimator.ofFloat(s, to)

        anim.duration = if (dir == 0) 180L else 240L
        anim.interpolator = DecelerateInterpolator()

        anim.addUpdateListener {
            item.scroll = it.animatedValue as Float
            syncAnimationFrame()
            layer.invalidate()
        }

        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: Animator) {
                item.anim = null

                if (dir != 0) {
                    item.active = (item.active + dir)
                        .coerceIn(0, item.stack.size - 1)

                    saveMeta()

                    if (manual) smartRotateLearn(item)
                }

                item.scroll = 0f
                item.dotsUntil = SystemClock.uptimeMillis() + 1200L

                syncAnimationFrame()
                layer.invalidate()
                home.invalidate()
            }
        })

        item.anim = anim
        anim.start()
    }

    // Soltar un widget sobre otro del mismo tamaño los junta en una pila
    private fun tryStack(item: WidgetItem, dx: Float, dy: Float): Boolean {
        if (item.stack.size > 1 || item.stackLeader >= 0) return false
        if (!baseRect(item, tmp)) return false

        val cx = (tmp.left + tmp.right) / 2f + dx
        val cy = (tmp.top + tmp.bottom) / 2f + dy

        var target: WidgetItem? = null

        for (o in items.values) {
            if (o === item || o.stackLeader >= 0) continue
            if (o.page != home.currentPage) continue
            if (o.cw != item.cw || o.ch != item.ch) continue
            if (!baseRect(o, tmp2)) continue

            if (
                cx >= tmp2.left && cx <= tmp2.right &&
                cy >= tmp2.top && cy <= tmp2.bottom
            ) {
                target = o
                break
            }
        }

        val t = target ?: return false

        val store = home.store
        val slot = store.widgetSlot(item.id)

        // El widget que llega deja sus casillas: ahora vive en la pila
        for (cells in store.pages) {
            for (i in cells.indices) {
                if (cells[i] == slot) cells[i] = null
            }
        }

        if (t.stack.isEmpty()) t.stack.add(t.id)

        t.stack.add(item.id)
        t.active = t.stack.size - 1
        t.scroll = 0f

        item.stackLeader = t.id
        item.stack.clear()
        item.scroll = 0f

        home.currentPage = store.trimEmptyPages(home.currentPage)

        store.save()
        saveMeta()

        refreshPlacements()

        layer.invalidate()
        home.invalidate()

        return true
    }

    // Deshace la pila: cada widget vuelve a ocupar un hueco libre
    private fun unstack(leader: WidgetItem) {
        val store = home.store
        val ids = ArrayList<Int>(leader.stack)

        leader.stack.clear()
        leader.active = 0
        leader.scroll = 0f

        for (id in ids) {
            if (id == leader.id) continue

            val m = items[id] ?: continue

            m.stackLeader = -1
            m.scroll = 0f

            val spot = findSpot(m.cw, m.ch)
            val slot = store.widgetSlot(m.id)
            val cells = store.pages[spot[0]]

            for (r in 0 until m.ch) {
                for (c in 0 until m.cw) {
                    cells[(spot[2] + r) * home.cols + spot[1] + c] = slot
                }
            }
        }

        store.save()
        saveMeta()

        refreshPlacements()

        layer.invalidate()
        home.invalidate()
    }

    fun confirmRemove(item: WidgetItem) {
        // Una pila se quita entera: "Remove Stack?"
        if (item.stack.size > 1) {
            confirmRemoveStack(item)

            return
        }

        val name = item.label

        home.openConfirmAlert(
            if (name.isEmpty()) {
                "Remove Widget?"
            } else {
                "Remove \u201c$name\u201d Widget?"
            },
            "Removing this widget will not delete any apps or data.",
            "Remove"
        ) {
            removeWidget(item)
        }
    }

    internal fun removeWidget(item: WidgetItem) {
        dropItem(item)

        val store = home.store

        val wasOnLibrary = home.currentPage >= store.pages.size

        home.currentPage = store.trimEmptyPages(home.currentPage)

        if (wasOnLibrary) home.currentPage = store.pages.size

        store.save()
        saveMeta()

        layer.invalidate()
        home.invalidate()
    }

    // Quita el widget: vista, casillas e id del sistema
    private fun dropItem(item: WidgetItem) {
        val store = home.store
        val slot = store.widgetSlot(item.id)

        item.anim?.cancel()

        if (item.stack.size > 1) {
            // El líder se va: otro miembro hereda las casillas y la pila
            val rest = ArrayList<Int>(item.stack)
            rest.remove(item.id)

            val nl = items[rest.firstOrNull() ?: -1]

            if (nl != null) {
                val newSlot = store.widgetSlot(nl.id)

                for (cells in store.pages) {
                    for (i in cells.indices) {
                        if (cells[i] == slot) cells[i] = newSlot
                    }
                }

                nl.stackLeader = -1
                nl.stack.clear()
                nl.scroll = 0f
                nl.active = 0

                if (rest.size > 1) {
                    nl.stack.addAll(rest)

                    for (m in rest) {
                        if (m != nl.id) items[m]?.stackLeader = nl.id
                    }
                }
            }
        } else if (item.stackLeader >= 0) {
            val l = items[item.stackLeader]

            if (l != null) {
                l.stack.remove(item.id)

                if (l.stack.size < 2) {
                    l.stack.clear()
                    l.active = 0
                } else if (l.active >= l.stack.size) {
                    l.active = l.stack.size - 1
                }

                l.scroll = 0f
            }
        }

        for (cells in store.pages) {
            for (i in cells.indices) {
                if (cells[i] == slot) cells[i] = null
            }
        }

        item.view?.let { (it.parent as? ViewGroup)?.removeView(it) }
        item.view = null

        items.remove(item.id)
        root.dragOverlay.invalidate()

        try {
            host.deleteAppWidgetId(item.id)
        } catch (e: Throwable) {
            // Ya no existía
        }
    }

    // ── Vistas ──

    private fun providerInfo(id: Int): AppWidgetProviderInfo? {
        return try {
            mgr.getAppWidgetInfo(id)
        } catch (e: Throwable) {
            null
        }
    }

    private fun buildView(item: WidgetItem) {
        item.view?.let { (it.parent as? ViewGroup)?.removeView(it) }

        val info = providerInfo(item.id)

        var real: View? = null

        if (info != null) {
            real = try {
                host.createView(act, item.id, info)
            } catch (e: Throwable) {
                null
            }
        }

        item.fallback = real == null
        item.label = if (info != null) appLabel(info) else ""

        val view = real ?: fallbackView()

        // Quita los insets del host para aprovechar todo el rectángulo.
        // El recorte squircle controla únicamente el límite exterior.
        if (view is AppWidgetHostView) {
            view.setPadding(0, 0, 0, 0)
            view.clipToPadding = false
            view.clipChildren = true
        }

        val radius = home.iconSize * WIDGET_RADIUS

        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                if (v.width <= 0 || v.height <= 0) return

                val own = widgetShape(v.width.toFloat(), v.height.toFloat(), radius)
                val off = item.stackOffY

                if (off == 0f) {
                    outline.setConvexPath(own)
                    return
                }

                // En una pila el widget solo existe dentro del hueco de la
                // pila: se recorta con la misma forma redondeada del hueco
                val cell = widgetShape(v.width.toFloat(), v.height.toFloat(), radius)
                cell.offset(0f, -off)

                val res = android.graphics.Path()

                try {
                    if (res.op(own, cell, android.graphics.Path.Op.INTERSECT) && !res.isEmpty) {
                        if (android.os.Build.VERSION.SDK_INT >= 30) {
                            outline.setPath(res)
                        } else {
                            outline.setConvexPath(res)
                        }
                    } else {
                        outline.setEmpty()
                    }
                } catch (e: Throwable) {
                    outline.setConvexPath(own)
                }
            }
        }

        view.clipToOutline = true

        view.foreground = WidgetRimDrawable(
            radius,
            home.dp(WIDGET_RIM_DP)
        )

        // Sombra muy suave para dar algo de profundidad por fuera
        view.elevation = home.dp(WIDGET_SHADOW_DP)

        if (Build.VERSION.SDK_INT >= 28) {
            view.outlineAmbientShadowColor = 0x1F000000
            view.outlineSpotShadowColor = 0x33000000
        }

        item.view = view

        item.lastL = -1
        item.lastT = -1
        item.lastW = -1
        item.lastH = -1

        layer.addView(view, FrameLayout.LayoutParams(10, 10))
        layer.invalidate()
        root.dragOverlay.invalidate()
    }

    private fun appLabel(info: AppWidgetProviderInfo): String {
        val pm = act.packageManager

        return try {
            pm.getApplicationLabel(
                pm.getApplicationInfo(info.provider.packageName, 0)
            ).toString()
        } catch (e: Throwable) {
            try {
                info.loadLabel(pm) ?: ""
            } catch (e2: Throwable) {
                ""
            }
        }
    }

    private fun fallbackView(): View {
        return TextView(act).apply {
            text = "Widget no disponible"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER

            background = GradientDrawable().apply {
                setColor(0x66000000)
                cornerRadius = home.iconSize * WIDGET_RADIUS
            }
        }
    }

    // ── Geometría ──

    // Lee de store.pages dónde está cada widget (su casilla de arriba a la izquierda)
    internal fun refreshPlacements() {
        for (item in items.values) item.page = -1

        if (items.isEmpty()) return

        val store = home.store
        val cols = home.cols
        val pages = store.pages

        for (p in pages.indices) {
            val cells = pages[p]

            for (i in cells.indices) {
                val s = cells[i] ?: continue

                if (!store.isWidgetSlot(s)) continue

                val id = store.widgetIdFromSlot(s) ?: continue
                val item = items[id] ?: continue

                if (item.page < 0) {
                    item.page = p
                    item.col = i % cols
                    item.row = i / cols
                }
            }
        }

        // Los miembros de una pila se colocan donde está su líder
        for (item in items.values) {
            if (item.stackLeader < 0) continue

            val l = items[item.stackLeader] ?: continue

            item.page = l.page
            item.col = l.col
            item.row = l.row
        }
    }

    private fun countCells(item: WidgetItem): Int {
        val cells = home.store.pages.getOrNull(item.page) ?: return 0
        val slot = home.store.widgetSlot(item.id)

        var n = 0

        for (s in cells) {
            if (s == slot) n++
        }

        return n
    }

    // Rectángulo del widget en su página (sin el desplazamiento de página).
    // Sus bordes coinciden con los de los iconos de las apps
    internal fun baseRect(item: WidgetItem, out: RectF): Boolean {
        if (item.page < 0 || home.cellW <= 0f || home.cellH <= 0f) return false

        val padX = (home.cellW - home.iconSize) / 2f
        val padY = (home.cellH - home.iconSize - home.dp(18f)) / 2f

        // Medidas tomadas de un iPhone real (captura de iOS, ancho 1179 px):
        //  - el 2x2 es un cuadrado de (separación entre filas + icono),
        //    unos 0,41 del ancho de pantalla
        //  - entre widgets hay un hueco de 0,1235 de ese lado (60 de 486 px)
        //  - el 4x2 son dos 2x2 más el hueco, centrado en la pantalla
        //  - el borde superior coincide con el de la fila de iconos y la
        //    altura es (filas - 1) * paso de fila + icono
        val small = home.cellH + home.iconSize
        val gap = small * 0.1235f
        val fullW = 2f * small + gap

        val left = (home.width - fullW) / 2f + item.col * (small + gap) / 2f
        val top = home.gridTop + item.row * home.cellH + padY -
            home.pageScrollY(item.page)

        val width = if (item.cw >= 4) fullW else small
        val height = (item.ch - 1) * home.cellH + home.iconSize

        out.set(left, top, left + width, top + height)

        return true
    }

    // Cuánto se ha movido su página respecto a la pantalla
    internal fun pageShift(item: WidgetItem): Float {
        val lead = if (item.stackLeader >= 0) {
            items[item.stackLeader] ?: item
        } else {
            item
        }

        // El widget que se arrastra sigue al dedo aunque cambie la página
        if (lead === layer.dragItem && layer.dragging) return 0f

        return (item.page - home.currentPage) * home.width.toFloat() + home.pageOffset
    }

    // Los widgets solo reciben toques cuando no hay nada encima
    internal fun interactive(): Boolean =
        home.openFolderId == null &&
            !home.folderClosing &&
            !home.menu.open &&
            !home.widgetSheetOpen &&
            !home.editMenuOpen &&
            home.renameEdit == null &&
            !home.libOnPage() &&
            home.mode == MODE_NONE

    // Widget bajo el dedo. slack amplía la zona arriba y a la izquierda
    // para alcanzar el botón "−", que sobresale del widget
    internal fun itemAt(x: Float, y: Float, slack: Float): WidgetItem? {
        refreshPlacements()

        var found: WidgetItem? = null

        for (item in items.values) {
            if (item.stackLeader >= 0) continue
            if (item.view == null || !baseRect(item, tmp)) continue

            val s = pageShift(item)

            if (
                x >= tmp.left + s - slack &&
                x <= tmp.right + s &&
                y >= tmp.top - slack &&
                y <= tmp.bottom
            ) {
                found = item
            }
        }

        return found
    }

    internal fun wantsTouch(x: Float, y: Float): Boolean {
        if (!interactive()) return false

        val slack = if (home.editMode) home.iconSize * BADGE_R else 0f

        val item = itemAt(x, y, slack) ?: return false

        if (!home.editMode) return true

        // En edición el margen extra solo sirve para alcanzar el "−";
        // el resto del espacio vacío es de HomeView (salir de edición, etc.)
        return itemAt(x, y, 0f) != null || badgeHit(item, x, y)
    }

    internal fun badgeHit(item: WidgetItem, x: Float, y: Float): Boolean {
        if (!baseRect(item, tmp)) return false

        val size = home.iconSize

        val cx = tmp.left + pageShift(item) + size * BADGE_OFF
        val cy = tmp.top + size * BADGE_OFF

        return hypot(x - cx, y - cy) <= size * BADGE_R + home.dp(8f)
    }

    // Llamado directamente por el animador de páginas para que las vistas
    // reales de Android sigan el mismo fotograma que el contenido dibujado.
    internal fun syncAnimationFrame() {
        sync()
        root.dragOverlay.invalidate()
    }

    // Se ejecuta antes de dibujar cada fotograma de HomeView: coloca los
    // widgets según la página y el desplazamiento de HomeView
    private fun sync() {
        if (home.width == 0 || !layer.isAttachedToWindow) return

        refreshPlacements()

        // El menú se cierra si algo más toma el control del inicio
        if (
            menuLeader != null &&
            (home.editMode || home.openFolderId != null || home.menu.open)
        ) {
            closeMenu()
        }

        if (menuLeader != null && menuT < 1f) {
            menuT += (1f - menuT) * 0.4f

            if (1f - menuT < 0.02f) menuT = 1f

            home.invalidate()
            root.dragOverlay.invalidate()
        }

        // Con una carpeta abierta el fondo se desenfoca y los widgets,
        // que están detrás, se desvanecen
        val target = if (home.openFolderId != null) 0f else 1f

        if (shownAlpha != target) {
            shownAlpha += (target - shownAlpha) * 0.4f

            if (abs(target - shownAlpha) < 0.02f) shownAlpha = target

            home.invalidate()
        }

        if (layer.alpha != shownAlpha) layer.alpha = shownAlpha
        if (root.dragOverlay.alpha != shownAlpha) root.dragOverlay.alpha = shownAlpha

        val editChanged = home.editMode != lastEdit
        if (editChanged) {
            lastEdit = home.editMode
            layer.invalidate()
        }

        val overlayBlocked = home.openFolderId != null ||
            home.menu.open ||
            home.widgetSheetOpen ||
            home.editMenuOpen ||
            home.renameEdit != null
        val overlayStateChanged = overlayBlocked != lastOverlayBlocked
        lastOverlayBlocked = overlayBlocked

        val density = home.resources.displayMetrics.density
        var overlayChanged = false

        for (item in items.values) {
            val v = item.view ?: continue

            if (!baseRect(item, tmp)) {
                if (v.visibility != View.INVISIBLE) {
                    v.visibility = View.INVISIBLE
                    overlayChanged = true
                }

                continue
            }

            val l = tmp.left.roundToInt()
            val t = (tmp.top + home.pageScrollY(item.page)).roundToInt()
            val wPx = tmp.width().roundToInt()
            val hPx = tmp.height().roundToInt()

            if (
                l != item.lastL ||
                t != item.lastT ||
                wPx != item.lastW ||
                hPx != item.lastH
            ) {
                item.lastL = l
                item.lastT = t
                item.lastW = wPx
                item.lastH = hPx
                overlayChanged = true

                val lp = (v.layoutParams as? FrameLayout.LayoutParams)
                    ?: FrameLayout.LayoutParams(wPx, hPx)

                lp.width = wPx
                lp.height = hPx
                lp.leftMargin = l
                lp.topMargin = t
                lp.gravity = Gravity.TOP or Gravity.LEFT

                v.layoutParams = lp

                // Para que el widget elija el diseño que mejor le cabe
                if (v is AppWidgetHostView) {
                    val wd = (wPx / density).roundToInt().coerceAtLeast(1)
                    val hd = (hPx / density).roundToInt().coerceAtLeast(1)

                    // Min y max iguales: el proveedor recibe el tamaño real
                    // del hueco, sin un rango ambiguo que provoque otro layout.
                    v.updateAppWidgetSize(Bundle(), wd, hd, wd, hd)
                }
            }

            val shift = pageShift(item)

            val lead = if (item.stackLeader >= 0) {
                items[item.stackLeader] ?: item
            } else {
                item
            }

            // Crecimiento animado mientras su menú está abierto
            if (item === lead) {
                val popTarget = if (menuLeader === lead) mPop else 1f

                if (lead.pop != popTarget) {
                    lead.pop += (popTarget - lead.pop) * 0.35f

                    if (abs(popTarget - lead.pop) < 0.002f) lead.pop = popTarget

                    home.invalidate()
                    overlayChanged = true
                }
            }

            // Pila: cada widget va desplazado según su posición respecto al
            // activo y solo se ve la parte que cae dentro del hueco
            val inStack = lead.stack.size > 1
            var stackY = 0f

            if (inStack) {
                val rel = lead.stack.indexOf(item.id) - lead.active
                stackY = rel * (hPx + home.dp(STACK_GAP_DP)) + lead.scroll
            }

            if (item.stackOffY != stackY) {
                item.stackOffY = stackY
                v.invalidateOutline()
            }

            val hiddenInStack = inStack && abs(stackY) >= hPx

            val vis = if (abs(shift) >= home.width || hiddenInStack) {
                View.INVISIBLE
            } else {
                View.VISIBLE
            }

            if (inStack && stackY != 0f) {
                val ct = maxOf(0f, -stackY).roundToInt()
                val cb = minOf(hPx.toFloat(), hPx - stackY).roundToInt()
                val cur = v.clipBounds

                if (
                    cur == null ||
                    cur.top != ct ||
                    cur.bottom != cb ||
                    cur.right != wPx
                ) {
                    v.clipBounds = Rect(0, ct, wPx, cb)
                }
            } else if (v.clipBounds != null) {
                v.clipBounds = null
            }

            if (v.visibility != vis) {
                v.visibility = vis
                overlayChanged = true
            }

            var tx = shift
            var ty = stackY - home.pageScrollY(item.page)
            var scale = lead.pop

            if (lead === layer.dragItem && layer.dragging) {
                tx += layer.dragDx
                ty += layer.dragDy
                // Mantener escala 1:1 para que el widget, su etiqueta y el
                // botón de eliminar conserven exactamente la misma geometría.
                scale = 1f
            } else {
                // Widget que se aparta: se desliza hasta su casilla nueva
                tx += lead.glideX
                ty += lead.glideY
            }

            if (v.translationX != tx) {
                v.translationX = tx
                overlayChanged = true
            }
            if (v.translationY != ty) {
                v.translationY = ty
                overlayChanged = true
            }
            if (v.scaleX != scale) {
                v.scaleX = scale
                v.scaleY = scale
                overlayChanged = true
            }
        }

        // Redibujar la capa superior solo cuando cambie la geometría. Durante
        // un swipe syncAnimationFrame() también la invalida en cada fotograma.
        if (home.editMode && (overlayChanged || editChanged)) layer.invalidate()

        if (overlayChanged || editChanged || overlayStateChanged) {
            root.dragOverlay.invalidate()
        }
    }
}
