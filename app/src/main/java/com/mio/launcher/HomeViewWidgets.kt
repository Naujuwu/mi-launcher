package com.mio.launcher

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
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.hypot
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
 *    (SharedPreferences "layout", clave "widgets").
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

// Tamaño de las esquinas de un widget: proporcional al icono, como en iOS
private const val WIDGET_RADIUS = 0.58f

// Los widgets son un poco más grandes que el hueco de los iconos
// (crecen desde el centro, las etiquetas no cambian de tamaño)
private const val WIDGET_GROW = 1.06f

// Borde de cristal: grosor en dp
private const val WIDGET_RIM_DP = 1.7f

// Forma de un widget: rectángulo con esquinas "squircle" de iOS (superelipse
// n=4: esquinas más redondas que las de los iconos, como los widgets de iOS 26). Sirve igual para 2x2, 4x2 y 4x4, y el
// tamaño de las esquinas no cambia con las proporciones. Es convexa, así que
// se puede usar para recortar la vista del widget
private fun widgetShape(w: Float, h: Float, corner: Float): Path {
    val r = minOf(corner, w / 2f, h / 2f)
    val e = 2.0 / 4.0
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

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeW
    }

    private val path = Path()

    override fun onBoundsChange(b: android.graphics.Rect) {
        val inset = strokeW / 2f
        val w = b.width() - strokeW
        val h = b.height() - strokeW

        path.reset()

        if (w > 0f && h > 0f) {
            path.addPath(widgetShape(w, h, corner - inset))
            path.offset(b.left + inset, b.top + inset)
        }

        paint.shader = LinearGradient(
            0f,
            b.top.toFloat(),
            0f,
            b.bottom.toFloat(),
            intArrayOf(0xB3FFFFFF.toInt(), 0x40FFFFFF, 0x1AFFFFFF),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        if (!path.isEmpty) canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(cf: ColorFilter?) {
        paint.colorFilter = cf
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

// Botón "−" igual que el de las apps (proporciones de HomeViewEdit.kt)
private const val BADGE_R = 0.19f
private const val BADGE_OFF = 0.04f

// ───────────── Datos ─────────────

internal class WidgetItem(
    val id: Int,
    val cw: Int,
    val ch: Int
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

    // Última geometría aplicada a la vista
    var lastL = -1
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

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            target = if (w.wantsTouch(ev.x, ev.y)) w.layer else w.home
        }

        val t = target ?: return false

        val handled = t.dispatchTouchEvent(ev)

        if (
            ev.actionMasked == MotionEvent.ACTION_UP ||
            ev.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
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

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()

    private var downX = 0f
    private var downY = 0f
    private var downEvent: MotionEvent? = null
    private var downItem: WidgetItem? = null

    // El gesto se pasó a HomeView (deslizar para cambiar de página)
    private var toHome = false

    // Mantener pulsado ya activó el modo de edición
    private var longFired = false

    // Widget que se arrastra en modo de edición
    internal var dragItem: WidgetItem? = null
    internal var dragging = false
    internal var dragDx = 0f
    internal var dragDy = 0f

    private val longPress = Runnable { onLongPress() }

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
                return longFired
            }
        }

        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val home = w.home

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true

            MotionEvent.ACTION_MOVE -> {
                if (toHome) {
                    home.onTouchEvent(ev)
                } else if (home.editMode || longFired) {
                    editMove(ev)
                } else {
                    trackMove(ev)
                }

                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)

                if (toHome) {
                    home.onTouchEvent(ev)
                    toHome = false
                } else if (home.editMode) {
                    editUp(ev)
                }

                endGesture()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)

                if (toHome) {
                    home.onTouchEvent(ev)
                    toHome = false
                }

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

        dragItem = if (home.editMode) downItem else null
        dragging = false
        dragDx = 0f
        dragDy = 0f

        removeCallbacks(longPress)

        if (!home.editMode) {
            postDelayed(
                longPress,
                ViewConfiguration.getLongPressTimeout().toLong()
            )
        }
    }

    private fun endGesture() {
        dragItem?.let { w.root.restoreDraggedView(it) }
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
        if (toHome || longFired) return true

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

        return false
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

        home.editMode = true
        home.editJustEntered = true

        home.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

        // Se puede arrastrar sin soltar el dedo
        dragItem = item

        home.invalidate()
        invalidate()
    }

    // ── Modo de edición ──

    private fun editMove(ev: MotionEvent) {
        val item = dragItem ?: return

        val dx = ev.x - downX
        val dy = ev.y - downY

        if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
            dragging = true
            w.root.promoteDraggedView(item)
        }

        if (dragging) {
            dragDx = dx
            dragDy = dy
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
            home.renameEdit != null ||
            home.menu.alert
        ) return

        // Con el menú contextual abierto la etiqueta se queda, pero
        // oscurecida como el resto de etiquetas (el velo del menú se
        // dibuja debajo de esta capa) y solo si el panel no la tapa
        val menuOpen = home.menu.open

        for (item in w.items.values) {
            if (item.view == null || !w.baseRect(item, dr)) continue

            val shift = w.pageShift(item)
            if (abs(shift) >= home.width) continue

            val isDragged = item === dragItem && dragging
            val dx = if (isDragged) dragDx else 0f
            val dy = if (isDragged) dragDy else 0f

            val left = dr.left + shift + dx
            val top = dr.top + dy
            val right = dr.right + shift + dx
            val bottom = dr.bottom + dy

            val covered = menuOpen && home.menu.panel.intersects(
                left,
                bottom,
                right,
                bottom + home.dp(34f)
            )

            if (item.label.isNotEmpty() && !covered) {
                val prevFilter = home.labelPaint.colorFilter

                if (menuOpen) {
                    home.labelPaint.colorFilter =
                        LightingColorFilter(0xFFB3B3B3.toInt(), 0)
                }

                c.drawText(
                    home.fit(item.label, (right - left) - home.dp(6f)),
                    (left + right) / 2f,
                    bottom + home.dp(25f),
                    home.labelPaint
                )

                home.labelPaint.colorFilter = prevFilter
            }

            if (home.editMode && !menuOpen) drawBadge(c, left, top)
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
    private val mgr: AppWidgetManager = AppWidgetManager.getInstance(act)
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

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        sync()
        true
    }

    // ── Ciclo de vida (se llama desde MainActivity) ──

    fun attach() {
        if (attached) return

        attached = true

        HomeWidgetsRegistry.set(home, this)
        home.viewTreeObserver.addOnPreDrawListener(preDraw)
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
    }

    fun stop() {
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

            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue

                val id = o.optInt("id", -1)

                if (id < 0 || items.containsKey(id)) continue

                items[id] = WidgetItem(
                    id,
                    o.optInt("cw", 2).coerceIn(1, 4),
                    o.optInt("ch", 2).coerceIn(1, 4)
                )
            }
        } catch (_: Exception) {
            // Datos dañados: se empieza sin widgets
        }
    }

    private fun saveMeta() {
        val arr = JSONArray()

        for (item in items.values) {
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("cw", item.cw)
                    .put("ch", item.ch)
            )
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

        if (spot[0] != home.currentPage) {
            home.animateToPage(spot[0])
        }

        home.invalidate()
    }

    // Busca un hueco libre: primero en la página actual, luego en las demás
    // y, si no cabe en ninguna, en una página nueva. Devuelve [página, col, fila]
    private fun findSpot(cw: Int, ch: Int): IntArray {
        val store = home.store
        val pages = store.pages
        val cols = home.cols
        val rows = home.rows

        val first = if (home.currentPage in pages.indices) {
            home.currentPage
        } else {
            (pages.size - 1).coerceAtLeast(0)
        }

        val order = ArrayList<Int>()

        order.add(first)

        for (p in pages.indices) {
            if (p != first) order.add(p)
        }

        for (p in order) {
            val cells = pages.getOrNull(p) ?: continue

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

    // Suelta un widget arrastrado: se coloca en la casilla más cercana
    // de su misma página si está libre; si no, vuelve a su sitio
    fun dropWidget(item: WidgetItem, dx: Float, dy: Float): Boolean {
        if (!baseRect(item, tmp)) return false

        val padX = (home.cellW - home.iconSize) / 2f
        val padY = (home.cellH - home.iconSize - home.dp(18f)) / 2f

        val col = ((tmp.left + dx - home.gridLeft - padX) / home.cellW)
            .roundToInt()
            .coerceIn(0, home.cols - item.cw)

        val row = ((tmp.top + dy - home.gridTop - padY) / home.cellH)
            .roundToInt()
            .coerceIn(0, home.rows - item.ch)

        return moveWidget(item, col, row)
    }

    private fun moveWidget(item: WidgetItem, col: Int, row: Int): Boolean {
        val store = home.store
        val cells = store.pages.getOrNull(item.page) ?: return false
        val slot = store.widgetSlot(item.id)
        val cols = home.cols

        // Las casillas nuevas deben estar libres o ser del propio widget
        for (r in 0 until item.ch) {
            for (c in 0 until item.cw) {
                val s = cells[(row + r) * cols + col + c]

                if (s != null && s != slot) return false
            }
        }

        for (i in cells.indices) {
            if (cells[i] == slot) cells[i] = null
        }

        for (r in 0 until item.ch) {
            for (c in 0 until item.cw) {
                cells[(row + r) * cols + col + c] = slot
            }
        }

        store.save()
        home.invalidate()

        return true
    }

    fun confirmRemove(item: WidgetItem) {
        AlertDialog.Builder(act)
            .setTitle("Remove Widget")
            .setMessage("¿Quitar este widget del inicio?")
            .setPositiveButton("Remove") { _, _ ->
                removeWidget(item)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun removeWidget(item: WidgetItem) {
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

                outline.setConvexPath(
                    widgetShape(v.width.toFloat(), v.height.toFloat(), radius)
                )
            }
        }

        view.clipToOutline = true

        view.foreground = WidgetRimDrawable(
            radius,
            home.dp(WIDGET_RIM_DP)
        )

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

        // Medidas de widgets de iOS: el 4x2 ocupa todo el ancho de la fila de
        // iconos, el hueco entre widgets es ~6 % de ese ancho y el 2x2 es un
        // cuadrado que cabe dos veces en el 4x2 con ese hueco en medio.
        val baseFull = 3f * home.cellW + home.iconSize
        val baseGap = baseFull * 0.062f
        val baseSmall = (baseFull - baseGap) / 2f

        // Mismas medidas, un poco más grandes, centradas sobre el hueco
        val fullW = baseFull * WIDGET_GROW
        val gap = fullW * 0.062f
        val small = (fullW - gap) / 2f

        val units = item.ch / 2f
        val height = units * small + (units - 1f) * gap
        val baseHeight = units * baseSmall + (units - 1f) * baseGap

        val left = home.gridLeft + padX - (fullW - baseFull) / 2f +
            item.col * (small + gap) / 2f
        val top = home.gridTop + item.row * home.cellH + padY -
            (height - baseHeight) / 2f

        val width = if (item.cw >= 4) fullW else small

        out.set(left, top, left + width, top + height)

        return true
    }

    // Cuánto se ha movido su página respecto a la pantalla
    internal fun pageShift(item: WidgetItem): Float =
        (item.page - home.currentPage) * home.width.toFloat() + home.pageOffset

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

        return itemAt(x, y, slack) != null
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
            val t = tmp.top.roundToInt()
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

            val vis = if (abs(shift) >= home.width) {
                View.INVISIBLE
            } else {
                View.VISIBLE
            }

            if (v.visibility != vis) {
                v.visibility = vis
                overlayChanged = true
            }

            var tx = shift
            var ty = 0f
            var scale = 1f

            if (item === layer.dragItem && layer.dragging) {
                tx += layer.dragDx
                ty += layer.dragDy
                // Mantener escala 1:1 para que el widget, su etiqueta y el
                // botón de eliminar conserven exactamente la misma geometría.
                scale = 1f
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
        if (overlayChanged || editChanged || overlayStateChanged) {
            root.dragOverlay.invalidate()
        }
    }
}
