package com.mio.launcher

import com.mio.launcher.ui.IconRenderer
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
import android.graphics.RenderEffect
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
private const val WM_UNSTACK = 5

// Mantener un widget encima de otro este tiempo crea la pila (si no, se
// intercambian de lugar al soltar)
private const val STACK_ARM_MS = 500L

// Tamaño de las esquinas de un widget: proporcional al icono, como en iOS
internal const val WIDGET_RADIUS = 0.44f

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

// Sombra muy suave bajo los widgets: elevación en dp y opacidad
private const val WIDGET_SHADOW_DP = 6f

// Forma de un widget: la "curva continua" de iOS (la de UIBezierPath de
// Apple), con sus mismas constantes. Cada esquina son tres curvas Bézier que
// arrancan 1.5287 radios antes del vértice, por eso no se nota dónde acaba la
// recta. El radio es fijo: igual en 2x2, 4x2 y 4x4. Es convexa, así que sirve
// para recortar la vista del widget
private const val IOS_CURVE_REACH = 1.52866483f

// Puntos de una esquina en unidades de radio (a lo largo del borde de
// entrada, a lo largo del de salida): inicio y luego los Bézier
private val IOS_CORNER = floatArrayOf(
    1.52866483f, 0f,
    1.08849299f, 0f, 0.86840701f, 0f, 0.66993427f, 0.06549600f,
    0.63149399f, 0.07491100f,
    0.37282392f, 0.16905899f, 0.16906013f, 0.37282401f, 0.07491176f, 0.63149399f,
    0.06549600f, 0.66993427f,
    0f, 0.86840701f, 0f, 1.08849299f, 0f, 1.52866483f
)

internal fun widgetShape(w: Float, h: Float, corner: Float): Path {
    val r = minOf(corner, minOf(w, h) / (2f * IOS_CURVE_REACH))
    val path = Path()
    val x = FloatArray(IOS_CORNER.size / 2)
    val y = FloatArray(IOS_CORNER.size / 2)

    // arriba-derecha, abajo-derecha, abajo-izquierda, arriba-izquierda
    for (k in 0 until 4) {
        for (i in x.indices) {
            val a = IOS_CORNER[i * 2] * r
            val b = IOS_CORNER[i * 2 + 1] * r

            x[i] = when (k) {
                0 -> w - a
                1 -> w - b
                2 -> a
                else -> b
            }
            y[i] = when (k) {
                0 -> b
                1 -> h - a
                2 -> h - b
                else -> a
            }
        }

        if (k == 0) path.moveTo(x[0], y[0]) else path.lineTo(x[0], y[0])

        path.cubicTo(x[1], y[1], x[2], y[2], x[3], y[3])
        path.lineTo(x[4], y[4])
        path.cubicTo(x[5], y[5], x[6], y[6], x[7], y[7])
        path.lineTo(x[8], y[8])
        path.cubicTo(x[9], y[9], x[10], y[10], x[11], y[11])
    }

    path.close()

    return path
}

// Filo de los widgets como en iOS: una línea finísima que solo se insinúa
// en la esquina de arriba-izquierda y en la de abajo-derecha. Sin marco en
// los lados, sin bisel y sin sombra interior.
private class WidgetRimDrawable(
    private val corner: Float,
    private val iconSide: () -> Float
) : Drawable() {

    private val shapePath = Path()
    private var strength = 1f

    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    override fun onBoundsChange(b: Rect) {
        shapePath.reset()

        if (b.width() > 0 && b.height() > 0) {
            shapePath.addPath(
                widgetShape(b.width().toFloat(), b.height().toFloat(), corner)
            )
            shapePath.offset(b.left.toFloat(), b.top.toFloat())

            rim.shader = LinearGradient(
                b.left.toFloat(),
                b.top.toFloat(),
                b.right.toFloat(),
                b.bottom.toFloat(),
                intArrayOf(0x30FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x1CFFFFFF),
                floatArrayOf(0f, 0.30f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun draw(canvas: Canvas) {
        if (shapePath.isEmpty) return

        // El recorte deja ver solo la mitad interior del trazo
        rim.strokeWidth = iconSide() * 0.018f
        rim.alpha = (strength * 255f).toInt().coerceIn(0, 255)

        canvas.save()
        canvas.clipPath(shapePath)
        canvas.drawPath(shapePath, rim)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        strength = alpha / 255f
        invalidateSelf()
    }

    override fun setColorFilter(cf: ColorFilter?) {}

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

// Botón "−" igual que el de las apps (proporciones de HomeViewEdit.kt)
private const val BADGE_R = 0.19f
private const val BADGE_OFF = 0.04f

// En la página de Widgets no hay etiquetas bajo los widgets: se hacen un
// poco más grandes y el hueco entre ellos se acorta
private const val TODAY_SCALE = 1.05f
private const val TODAY_GAP = 0.11f

// Separación entre widgets de una pila mientras se desliza
private const val STACK_GAP_DP = 14f

// Cuánto sobresale la placa de una pila alrededor de su widget
private const val STACK_PLATE_DP = 3.5f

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

    // Último tamaño comunicado al proveedor del widget
    var notifiedW = -1
    var notifiedH = -1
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
            // Al grabar la escena del cristal solo van las vistas de widgets
            // (sin etiquetas ni menú, que son lo que se dibuja encima)
            if (w.sceneCapture) {
                super.dispatchDraw(canvas)
                return
            }

            // Con el panel "Customize" nada de esta capa (etiquetas, "−",
            // tiradores) se pinta encima de él
            val keep = canvas.save()
            w.home.clipOutCustomizePanel(canvas)

            // Paso 1: lo de los demás widgets (etiquetas, puntos, botones)
            w.layer.drawOverlayDecorations(canvas, false)

            // Paso 2: fondo de pila del widget sujeto
            w.layer.drawHeldPlate(canvas)

            // Paso 3: la vista del widget sujeto (promovida a esta capa)
            super.dispatchDraw(canvas)

            // Paso 4: todo lo del widget sujeto va por encima del resto
            w.layer.drawOverlayDecorations(canvas, true)

            canvas.restoreToCount(keep)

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
            // Las pills van siempre primero: da igual qué haya debajo
            target = if (
                w.home.customize.open ||
                w.home.customize.t > 0.001f ||
                w.pillCovers(ev.x, ev.y)
            ) {
                w.home
            } else if (w.menuLeader != null || w.wantsTouch(ev.x, ev.y)) {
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

    // Widget que el dedo tiene sujeto (arrastrándolo o con su menú abierto):
    // todo lo suyo se dibuja por encima del resto de la pantalla
    internal fun heldItem(): WidgetItem? {
        val d = dragItem

        if (d != null && dragging) return d

        return w.menuLeader
    }

    // Con una carpeta abierta las etiquetas, puntos de pila y botones se
    // dibujan aquí (detrás del inicio y del panel) en vez de en la capa
    // superior: así no desaparecen y reciben el mismo desenfoque que los
    // widgets (RenderEffect de esta capa, HomeWidgets.sync)
    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)

        if (w.home.openFolderId != null) {
            drawOverlayDecorations(c, false, behind = true)
            drawOverlayDecorations(c, true, behind = true)
        }
    }

    // Los widgets no sujetos dibujan aquí su placa de pila (detrás de todo)
    override fun onDraw(c: Canvas) {
        super.onDraw(c)

        val held = heldItem()

        for (item in w.items.values) {
            if (item === held) continue

            drawStackPlate(c, item)
            drawClearPlate(c, item)
        }

        drawStackArm(c)
    }

    // La placa del widget sujeto se dibuja en la capa superior, justo
    // debajo de su vista, para que quede encima de cualquier otra cosa
    internal fun drawHeldPlate(c: Canvas) {
        val held = heldItem() ?: return

        // Con una hoja o un diálogo encima no se dibuja nada por encima
        val home = w.home

        if (
            home.openFolderId != null ||
            home.widgetSheetOpen ||
            home.editMenuOpen ||
            home.renameEdit != null
        ) return

        drawStackPlate(c, held)
        drawClearPlate(c, held)
    }

    // Estilo Clear: Liquid Glass detrás de cada widget, con la misma llamada,
    // los mismos parámetros y el mismo sistema de coordenadas que el cristal
    // de los iconos (así refracta y desenfoca igual)
    private fun drawClearPlate(c: Canvas, item: WidgetItem) {
        if (!ClearStyle.enabled) return

        val home = w.home

        if (item.stackLeader >= 0) return

        // La placa es de la pila entera: antes solo se dibujaba si el widget
        // visible era el líder, y al mostrar otro miembro de la pila (p. ej.
        // SleepTime o Explore) se quedaba sin fondo de cristal
        var a = 0f

        if (item.stack.size > 1) {
            // No depende de qué miembro esté visible ni de su alfa: la placa
            // es de la pila y siempre se dibuja entera
            a = 1f
        } else {
            val sv = item.view

            if (sv != null && sv.visibility == View.VISIBLE) a = sv.alpha
        }

        if (a < 0.02f) return
        if (!w.baseRect(item, dr)) return

        val shift = w.pageShift(item)

        if (abs(shift) >= home.width) return

        val isDragged = item === dragItem && dragging
        val dx = if (isDragged) dragDx else 0f
        val dy = if (isDragged) dragDy else 0f

        val left = dr.left + shift + dx
        val top = dr.top + dy
        val width = dr.width()
        val height = dr.height()

        if (width < 2f || height < 2f) return

        val radius = home.iconSize * WIDGET_RADIUS
        val path = widgetShape(width, height, radius)

        path.offset(left, top)

        val layer = if (a < 0.99f) {
            c.saveLayerAlpha(
                left, top, left + width, top + height,
                (255 * a).toInt().coerceIn(0, 255)
            )
        } else {
            -1
        }

        val ok = home.drawGlass(
            c,
            left, top, left + width, top + height,
            radius,
            GLASS_KEY_CUSTOMIZE_CLEAR, GLASS_WALLPAPER, 0, path
        )

        // Velo ahumado y filo de luz propios de los widgets (ref. iOS)
        ClearStyle.drawWidgetPlate(c, path, left, top, width, height, ok)

        if (layer >= 0) c.restoreToCount(layer)
    }

    // En modo de edición, las pilas tienen una placa de cristal azul detrás
    private fun drawStackPlate(c: Canvas, item: WidgetItem) {
        val home = w.home

        if (item.stackLeader >= 0 || item.stack.size < 2) return
        if (item.view == null || !w.baseRect(item, dr)) return

        // Fuera de edición la placa solo se ve mientras la pila se desliza
        val sliding = item.scroll != 0f

        if (!home.editMode && !sliding) return

        val plateA = if (home.editMode) {
            1f
        } else {
            (abs(item.scroll) / home.dp(STACK_GAP_DP)).coerceIn(0f, 1f)
        }

        val shift = w.pageShift(item)

        if (abs(shift) >= home.width) return

        val isDragged = item === dragItem && dragging
        val dx = if (isDragged) dragDx else 0f
        val dy = if (isDragged) dragDy else 0f

        val inf = home.dp(STACK_PLATE_DP)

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

        // Liquid Glass: la placa refracta el fondo. Con la animación de
        // entrada/salida se atenúa entera con una capa
        val layer = if (plateA < 1f) {
            c.saveLayerAlpha(
                left, top, left + width, top + height,
                (255 * plateA).toInt().coerceIn(0, 255)
            )
        } else {
            -1
        }

        val glassOk = home.drawGlass(
            c,
            left, top, left + width, top + height,
            home.iconSize * WIDGET_RADIUS + inf,
            GLASS_KEY_STACK_PLATE, GLASS_WALLPAPER, 0, path
        )

        if (layer >= 0) c.restoreToCount(layer)

        if (glassOk) return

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

    // Widget sobre el que está el arrastrado y si ya se mantuvo lo bastante
    // para formar pila (con resalte)
    internal var stackTarget: WidgetItem? = null
    internal var stackArmed = false

    private val stackArmRun = Runnable {
        if (dragging && stackTarget != null) {
            stackArmed = true
            w.home.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            invalidate()
            w.root.dragOverlay.invalidate()
        }
    }

    // Actualiza el widget de debajo; al cambiar, el tiempo vuelve a empezar
    private fun updateStackHover(item: WidgetItem) {
        val t = w.hoverTarget(item, dragDx, dragDy)

        if (t === stackTarget) return

        removeCallbacks(stackArmRun)
        stackTarget = t
        stackArmed = false

        if (t != null && w.canStack(item, t)) {
            postDelayed(stackArmRun, STACK_ARM_MS)
        }

        invalidate()
    }

    private fun clearStackHover() {
        removeCallbacks(stackArmRun)
        stackTarget = null
        stackArmed = false
    }

    private val armPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(200, 255, 255, 255)
    }

    private val armFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(46, 255, 255, 255)
    }

    private val armRect = RectF()

    // Resalte del widget que recibirá la pila (detrás de su vista)
    private fun drawStackArm(c: Canvas) {
        val t = stackTarget ?: return

        if (!stackArmed || !dragging) return
        if (!w.baseRect(t, armRect)) return

        armRect.offset(w.pageShift(t), 0f)

        val pad = w.home.dp(6f)
        armRect.inset(-pad, -pad)

        val r = w.home.iconSize * WIDGET_RADIUS + pad

        armPaint.strokeWidth = w.home.dp(2.5f)

        c.drawRoundRect(armRect, r, r, armFill)
        c.drawRoundRect(armRect, r, r, armPaint)
    }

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

    // Un widget real (lista, scroll...) pedía que nadie le quitara el gesto y
    // así un deslizamiento nunca llegaba a la capa: la capa decide siempre
    // si es toque, deslizamiento o mantener pulsado
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
    }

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

        dragItem?.let { w.root.restoreDraggedView(w.activeOf(it)) }
        clearStackHover()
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
            w.root.promoteDraggedView(w.activeOf(item))
        }

        if (dragging) {
            dragDx = dx
            dragDy = dy

            checkEdge(ev.x)
            updateStackHover(item)

            // Página de Widgets: cerca del borde de arriba o de abajo se
            // desplaza sola para poder soltar el widget más lejos
            autoY = ev.y

            if (w.home.currentPage == TODAY_PAGE) {
                removeCallbacks(autoScrollRun)
                postOnAnimation(autoScrollRun)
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

        if (item == null) {
            // Toque (sin arrastrar) sobre el nombre de un widget: renombrar
            if (
                !dragging &&
                !longFired &&
                abs(ev.x - downX) <= slop &&
                abs(ev.y - downY) <= slop
            ) {
                w.labelItemAt(ev.x, ev.y)?.let { w.renameWidget(it) }
            }

            return
        }

        if (dragging) {
            w.dropWidget(item, dragDx, dragDy)
        } else if (!longFired && w.badgeHit(item, ev.x, ev.y)) {
            w.confirmRemove(item)
        }
    }

    // Las etiquetas y los botones de widgets se dibujan siempre en la capa
    // superior de HomeRoot, nunca detrás de HomeView. Así permanecen visibles
    // y sincronizados durante los cambios de página y el arrastre.
    // heldPass = false: widgets no sujetos (van debajo del sujeto);
    // heldPass = true: solo el widget sujeto (va encima de todo)
    internal fun drawOverlayDecorations(
        c: Canvas,
        heldPass: Boolean,
        behind: Boolean = false
    ) {
        val home = w.home

        val held = heldItem()

        if (behind) {
            // Capa de los widgets (detrás del inicio): solo con carpeta abierta
            if (home.openFolderId == null) return
        } else if (
            // No dibujar etiquetas ni botones por encima de hojas y diálogos;
            // con carpeta abierta las dibuja la capa de los widgets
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
            if ((item === held) != heldPass) continue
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

            // Sin etiquetas en la página de Widgets
            val labelText = if (w.menuLeader === item || item.page == TODAY_PAGE) {
                ""
            } else {
                w.nameOf(w.activeOf(item))
            }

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

                val la = home.labelAlphaInt()

                if (la > 0) {
                    home.labelPaint.alpha = la

                    c.drawText(
                        shown,
                        midX,
                        bottom + home.dp(17f),
                        home.labelPaint
                    )

                    home.labelPaint.alpha = 255
                }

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

    private fun fitMenuText(text: String, p: Paint, maxW: Float): String {
        if (p.measureText(text) <= maxW) return text

        var t = text

        while (t.isNotEmpty() && p.measureText(t + "…") > maxW) {
            t = t.dropLast(1)
        }

        return t + "…"
    }

    // Menú de cristal que sale al mantener pulsado un widget o una pila:
    // fila de tamaños y las opciones (Edit, Edit Stack, Edit Home Screen, Remove)
    internal fun drawWidgetMenu(c: Canvas) {
        val leader = w.menuLeader
        val home = w.home

        if (leader == null && !w.mClosing) return

        if (leader != null) {
            w.mSelKind = when {
                leader.cw == 2 && leader.ch == 2 -> SZ_SMALL
                leader.cw == 4 && leader.ch == 2 -> SZ_MEDIUM
                leader.cw == 4 && leader.ch == 4 -> SZ_LARGE
                else -> -1
            }
        }

        home.drawMorph(
            c, w.menuT, w.mSource, w.mPanel, w.mBox, w.mPath,
            { cv, rad -> drawWidgetMenuSurface(cv, rad) }
        ) { cv -> drawWidgetMenuContent(cv) }
    }

    private fun drawWidgetMenuSurface(c: Canvas, rad: Float) {
        val home = w.home
        val p = w.mBox

        // Cristal líquido sobre el inicio y los widgets de debajo; sin escena,
        // el panel plano de siempre
        // Se usa la última escena del inicio: el menú se redibuja a veces sin
        // que el inicio se redibuje (toques, animación) y con la escena "de
        // este fotograma" caía al panel plano
        var menuGlass = false

        home.drawOverHomeScene {
            menuGlass = home.drawSceneGlassSurface(c, p, rad)
        }

        if (menuGlass) {
            val oldAlpha = w.mGlass.alpha

            w.mGlass.alpha = GLASS_VEIL_ALPHA
            c.drawRoundRect(p, rad, rad, w.mGlass)
            w.mGlass.alpha = oldAlpha
        } else {
            c.drawRoundRect(p, rad, rad, w.mGlass)
            c.drawRoundRect(p, rad, rad, home.menu.panelBorder)
        }

    }

    private fun drawWidgetMenuContent(c: Canvas) {
        val home = w.home

        // Fila de tamaños (con la app primero, si el widget tiene app)
        home.drawSizeRow(c, w.mSizeBtns, w.mSizeKinds, w.mSelKind)

        // Opciones
        for (i in w.mRows.indices) {
            val row = w.mRows[i]
            val kind = w.mKinds[i]

            val red = kind == WM_REMOVE
            val tp = if (red) home.menu.textRed else home.menu.text
            val color = if (red) home.ios.red else home.ios.label

            val cy = row.centerY()
            val ix = row.left + home.dp(36f)

            when (kind) {
                WM_CONFIG -> SfSymbols.drawMenu(c, "info.circle", ix, cy, home.dp(20f), color)
                WM_STACK -> SfSymbols.drawMenu(c, "square.stack", ix, cy, home.dp(20f), color)
                WM_UNSTACK -> SfSymbols.drawMenu(c, "rectangle.stack.badge.minus", ix, cy, home.dp(20f), color)
                WM_EDIT_HOME -> SfSymbols.drawMenu(c, "square.grid.2x2.fill", ix, cy, home.dp(20f), color)
                WM_REMOVE -> SfSymbols.drawMenu(c, "minus.circle", ix, cy, home.dp(20f), color)
            }

            val fm = tp.fontMetrics

            c.drawText(
                fitMenuText(w.mLabels[i], tp, row.width() - home.dp(78f)),
                row.left + home.dp(62f),
                cy - (fm.ascent + fm.descent) / 2f,
                tp
            )
        }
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
            return FitAppWidgetHostView(context)
        }
    }

    private val prefs =
        act.getSharedPreferences("layout", Context.MODE_PRIVATE)

    internal val items = LinkedHashMap<Int, WidgetItem>()

    // El orden importa: la raíz necesita que la capa ya exista
    internal val layer = WidgetLayer(act, this)
    internal val root = HomeRoot(act, this)

    // true mientras el cristal graba lo que hay debajo (ver captureScene)
    internal var sceneCapture = false

    /**
     * Dibuja las vistas de los widgets (la capa de detrás del inicio y el
     * widget sujeto, que pasa a la capa superior) en el canvas de una escena
     * de cristal. Devuelve false si algo falla: el cristal no se dibuja.
     */
    internal fun captureScene(c: Canvas): Boolean {
        if (sceneCapture) return false

        sceneCapture = true

        return try {
            layer.draw(c)
            root.dragOverlay.draw(c)
            true
        } catch (e: Throwable) {
            false
        } finally {
            sceneCapture = false
        }
    }

    private var metaLoaded = false
    private var listening = false
    private var attached = false
    private var lastEdit = false

    // Añadido que llegó antes de que HomeView cargara su diseño
    private var deferred: (() -> Unit)? = null

    private var shownAlpha = 1f

    // Radio de desenfoque aplicado a los widgets por una carpeta abierta
    private var folderBlurApplied = 0f
    private var lastOverlayBlocked = false

    private val tmp = RectF()
    private val tmp2 = RectF()

    // ── Menú contextual de un widget o pila ──
    internal var menuLeader: WidgetItem? = null
    internal var menuT = 0f
    internal var mClosing = false
    internal var mSelKind = -1
    internal val mSource = RectF()
    internal val mBox = RectF()
    internal val mPath = Path()
    private var mAnim: android.animation.ValueAnimator? = null
    internal val mPanel = RectF()
    internal val mSizeBtns = ArrayList<RectF>()
    internal val mSizeKinds = ArrayList<Int>()

    // App del widget del menú (si tiene): su botón convierte el widget en app
    internal var mMenuApp: String? = null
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

        val plate = if (lead.stack.size > 1) home.dp(STACK_PLATE_DP) else 0f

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

    // Dibuja el widget (o el activo de su pila) tal como se ve, con su forma
    // real, para la miniatura de "Editar páginas". Las coordenadas son las de
    // la página (el llamador ya aplicó la escala de la miniatura)
    internal fun drawThumb(
        c: Canvas,
        id: Int,
        left: Float,
        top: Float,
        w: Float,
        h: Float
    ) {
        val lead = items[id]

        val shown = if (lead != null && lead.stack.size > 1) {
            items[lead.stack.getOrNull(lead.active) ?: id] ?: lead
        } else {
            lead
        }

        val shape = widgetShape(w, h, home.iconSize * WIDGET_RADIUS)

        c.save()
        c.translate(left, top)
        c.clipPath(shape)

        val v = shown?.view

        if (v != null && v.width > 0 && v.height > 0) {
            c.scale(w / v.width, h / v.height)

            try {
                v.draw(c)
            } catch (e: Exception) {
                // Si el widget no se puede dibujar queda su silueta
            }
        } else {
            c.drawColor(0xB8FFFFFF.toInt())
        }

        c.restore()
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

            // Un widget en una página oculta no está roto: solo no se ve
            if (item.page < 0 && store.hiddenHasWidget(item.id)) continue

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
    private fun savePending(
        id: Int,
        cw: Int,
        ch: Int,
        from: String? = null,
        fromPage: Int = -1,
        fromIdx: Int = -1
    ) {
        val e = prefs.edit()
            .putInt("wPendId", id)
            .putInt("wPendCw", cw)
            .putInt("wPendCh", ch)

        // Si el widget sustituye a un icono, se recuerda cuál (y dónde estaba)
        if (from != null) {
            e.putString("wPendFrom", from)
                .putInt("wPendFromPage", fromPage)
                .putInt("wPendFromIdx", fromIdx)
        } else {
            e.remove("wPendFrom")
                .remove("wPendFromPage")
                .remove("wPendFromIdx")
        }

        e.apply()
    }

    private fun pendingId(): Int = prefs.getInt("wPendId", -1)

    private fun clearPending() {
        prefs.edit()
            .remove("wPendId")
            .remove("wPendFrom")
            .remove("wPendFromPage")
            .remove("wPendFromIdx")
            .apply()
    }

    private fun toast(msg: String) {
        Toast.makeText(act, msg, Toast.LENGTH_SHORT).show()
    }

    fun addFromProvider(
        info: AppWidgetProviderInfo,
        cw: Int,
        ch: Int,
        from: String? = null,
        fromPage: Int = -1,
        fromIdx: Int = -1
    ) {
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
        savePending(
            id,
            if (cw <= 2) 2 else 4,
            if (ch <= 2) 2 else 4,
            from,
            fromPage,
            fromIdx
        )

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

        val from = prefs.getString("wPendFrom", null)
        val fromPage = prefs.getInt("wPendFromPage", -1)
        val fromIdx = prefs.getInt("wPendFromIdx", -1)

        clearPending()

        if (home.loaded) {
            finishAdd(id, cw, ch, from, fromPage, fromIdx)
        } else {
            // La actividad se recreó: se coloca cuando HomeView ya cargó
            deferred = { finishAdd(id, cw, ch, from, fromPage, fromIdx) }
        }
    }

    private fun finishAdd(
        id: Int,
        cw: Int,
        ch: Int,
        from: String? = null,
        fromPage: Int = -1,
        fromIdx: Int = -1
    ) {
        val store = home.store
        val slot = store.widgetSlot(id)

        // Si viene de un icono, ocupa su sitio (o el más cercano de su página)
        val placed = if (from != null) {
            placeOverIcon(slot, from, fromPage, fromIdx, cw, ch)
        } else {
            null
        }

        val spot: IntArray = placed ?: run {
            val free = findSpot(cw, ch)
            val cells = store.pages[free[0]]

            for (r in 0 until ch) {
                for (c in 0 until cw) {
                    cells[(free[2] + r) * home.cols + free[1] + c] = slot
                }
            }

            free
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

        // La app que se volvió widget deja de estar en el inicio (sigue en la
        // biblioteca); si tenía más copias en el inicio, se respetan
        if (from != null && !appStillOnHome(from)) {
            home.libRemoveFromHome(from)
        }
    }

    // ── App ↔ widget (menú de pulsación larga) ──

    // Tamaños de widget (0 = 2x2, 1 = 4x2, 2 = 4x4)
    private fun sizeDims(k: Int): IntArray = when (k) {
        0 -> intArrayOf(2, 2)
        1 -> intArrayOf(4, 2)
        else -> intArrayOf(4, 4)
    }

    private fun providersOf(pkg: String): List<AppWidgetProviderInfo> {
        return try {
            mgr.getInstalledProvidersForPackage(pkg, null)
        } catch (e: Throwable) {
            emptyList()
        }
    }

    // Tamaño de origen del widget, agrupado como en el selector (2 o 4)
    private fun baseSize(info: AppWidgetProviderInfo): IntArray {
        val d = act.resources.displayMetrics.density

        var cw = ((info.minWidth / d + 30f) / 70f).toInt()
        var ch = ((info.minHeight / d + 30f) / 70f).toInt()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (info.targetCellWidth > 0) cw = info.targetCellWidth
            if (info.targetCellHeight > 0) ch = info.targetCellHeight
        }

        return intArrayOf(if (cw <= 2) 2 else 4, if (ch <= 2) 2 else 4)
    }

    private fun supportsSize(info: AppWidgetProviderInfo, k: Int): Boolean {
        val b = baseSize(info)
        val d = sizeDims(k)

        if (d[0] < b[0] || d[1] < b[1]) return false

        val horiz = (info.resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL) != 0
        val vert = (info.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL) != 0

        if (d[0] > b[0] && !horiz) return false
        if (d[1] > b[1] && !vert) return false

        return true
    }

    // Qué tamaños (2x2, 4x2, 4x4) ofrece la app con sus widgets
    internal fun sizesFor(pkg: String): BooleanArray {
        val out = BooleanArray(3)

        for (info in providersOf(pkg)) {
            for (k in 0 until 3) {
                if (supportsSize(info, k)) out[k] = true
            }
        }

        return out
    }

    private fun pickProvider(pkg: String, k: Int): AppWidgetProviderInfo? {
        val d = sizeDims(k)
        val list = providersOf(pkg).filter { supportsSize(it, k) }

        return list.firstOrNull {
            val b = baseSize(it)

            b[0] == d[0] && b[1] == d[1]
        } ?: list.firstOrNull()
    }

    // El icono de la app se convierte en un widget del tamaño elegido
    internal fun convertAppToWidget(pkg: String, page: Int, idx: Int, k: Int) {
        val info = pickProvider(pkg, k)

        if (info == null) {
            toast("Esta app no tiene widgets de ese tamaño")
            return
        }

        val d = sizeDims(k)

        addFromProvider(info, d[0], d[1], pkg, page, idx)
    }

    private fun appStillOnHome(pkg: String): Boolean {
        val store = home.store

        for (p in store.pages) if (p.contains(pkg)) return true
        for (h in store.hiddenPages) if (h.cells.contains(pkg)) return true
        if (store.dock.contains(pkg)) return true
        for (f in store.folders.values) if (f.apps.contains(pkg)) return true

        return false
    }

    // Coloca el widget donde estaba el icono. Los iconos de debajo se apartan;
    // otros widgets no se pisan. Devuelve [página, col, fila] o null
    private fun placeOverIcon(
        slot: String,
        pkg: String,
        page: Int,
        idx: Int,
        cw: Int,
        ch: Int
    ): IntArray? {
        val store = home.store
        val cells = store.pages.getOrNull(page) ?: return null

        if (page == TODAY_PAGE || idx !in cells.indices || cells[idx] != pkg) {
            return null
        }

        val cols = home.cols
        val rows = home.rowsOf(page)

        val ic = idx % cols
        val ir = idx / cols

        var bestCol = -1
        var bestRow = -1
        var best = Int.MAX_VALUE

        for (row in 0..(rows - ch)) {
            for (col in 0..(cols - cw)) {
                if (col != snapCol(cw, col)) continue

                var ok = true

                for (r in 0 until ch) {
                    for (c in 0 until cw) {
                        if (store.isWidgetSlot(cells[(row + r) * cols + col + c])) {
                            ok = false
                        }
                    }
                }

                if (!ok) continue

                val dc = maxOf(0, col - ic, ic - (col + cw - 1))
                val dr = maxOf(0, row - ir, ir - (row + ch - 1))

                val score = (dc + dr) * 1000 + abs(row - ir) * 10 + abs(col - ic)

                if (score < best) {
                    best = score
                    bestCol = col
                    bestRow = row
                }
            }
        }

        if (bestCol < 0) return null

        // El icono sustituido se va; los demás de la zona se apartan
        cells[idx] = null

        val displaced = ArrayList<String>()

        for (r in 0 until ch) {
            for (c in 0 until cw) {
                val i = (bestRow + r) * cols + bestCol + c
                val s = cells[i]

                if (s != null) displaced.add(s)

                cells[i] = slot
            }
        }

        for (d in displaced) relocateIcon(d, page)

        return intArrayOf(page, bestCol, bestRow)
    }

    // El widget se convierte en el icono de su app, en su misma casilla
    internal fun convertWidgetToApp(item: WidgetItem, pkg: String) {
        val store = home.store
        val page = item.page
        val idx = item.row * home.cols + item.col

        dropItem(item)

        val cells = store.pages.getOrNull(page)

        if (page != TODAY_PAGE && cells != null && idx in cells.indices && cells[idx] == null) {
            cells[idx] = pkg
        } else {
            // En la página de Widgets no caben iconos: va al primer hueco libre
            relocateIcon(pkg, 1)

            toast("La app se añadió a la pantalla de inicio")
        }

        // Los widgets de abajo suben a tapar el hueco
        compactToday()

        val wasOnLibrary = home.currentPage >= store.pages.size

        home.currentPage = store.trimEmptyPages(home.currentPage)

        if (wasOnLibrary) home.currentPage = store.pages.size

        store.save()
        saveMeta()

        layer.invalidate()
        home.invalidate()

        // Si estaba oculta o fuera del inicio, vuelve a mostrarse
        home.libAddToHome(pkg)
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
                for (col in 0..(cols - cw) step colStep(cw)) {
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
        val target = hoverTarget(item, dx, dy)

        if (target != null) {
            // Se mantuvo encima: pila. Soltado rápido: intercambio de lugar
            if (
                layer.stackArmed &&
                layer.stackTarget === target &&
                canStack(item, target)
            ) {
                stackOnto(item, target)
                return true
            }

            if (swapWidgets(item, target)) return true

            // Tamaños distintos: no hay intercambio posible. Se intenta
            // colocar donde se soltó y los widgets pisados se recolocan
        }

        if (!baseRect(item, tmp)) return false

        val padX = (home.cellW - home.iconSize) / 2f
        val padY = (home.cellH - home.iconSize - home.dp(18f)) / 2f

        val col = snapCol(
            item.cw,
            ((tmp.left + dx - home.gridLeft - padX) / home.cellW)
                .roundToInt()
                .coerceIn(0, home.cols - item.cw)
        )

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
        val store = home.store
        val pages = store.pages
        val target = pages.getOrNull(page) ?: return false
        val cols = home.cols

        if (col < 0 || row < 0) return false
        if (col + item.cw > cols || row + item.ch > home.rowsOf(page)) return false
        if (col != snapCol(item.cw, col)) return false

        val slot = store.widgetSlot(item.id)

        val displaced = ArrayList<String>()
        val pushed = LinkedHashSet<String>()

        for (r in 0 until item.ch) {
            for (c in 0 until item.cw) {
                val s = target[(row + r) * cols + col + c]

                if (s == null || s == slot) continue

                if (store.isWidgetSlot(s)) {
                    pushed.add(s)
                    continue
                }

                displaced.add(s)
            }
        }

        // Hay widgets en el camino: se recolocan en el hueco que deja este
        if (pushed.isNotEmpty()) {
            return moveWidgetPushing(item, col, row, page, pushed, displaced)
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

    // Coloca [item] en (col, fila) aunque pise otros widgets: estos pasan a
    // ocupar el hueco que deja [item] (si estaba en la misma página) o, si
    // no, el primer hueco libre de la página. Si alguno no cabe, no se
    // mueve nada
    private fun moveWidgetPushing(
        item: WidgetItem,
        col: Int,
        row: Int,
        page: Int,
        pushed: Set<String>,
        displaced: List<String>
    ): Boolean {
        val store = home.store
        val pages = store.pages
        val target = pages.getOrNull(page) ?: return false
        val cols = home.cols
        val rows = home.rowsOf(page)

        val slot = store.widgetSlot(item.id)

        val movers = ArrayList<WidgetItem>()

        for (s in pushed) {
            val w = items.values.firstOrNull {
                it.stackLeader < 0 && store.widgetSlot(it.id) == s
            } ?: return false

            movers.add(w)
        }

        val oldPage = item.page
        val oldCol = item.col
        val oldRow = item.row

        val snap = pages.map { it.copyOf() }

        // Quita al widget y a los pisados de todas las páginas
        for (cells in pages) {
            for (i in cells.indices) {
                val v = cells[i]

                if (v == slot || (v != null && v in pushed)) cells[i] = null
            }
        }

        // Los iconos bajo el nuevo sitio se apartan después
        for (r in 0 until item.ch) {
            for (c in 0 until item.cw) {
                target[(row + r) * cols + col + c] = null
            }
        }

        for (r in 0 until item.ch) {
            for (c in 0 until item.cw) {
                target[(row + r) * cols + col + c] = slot
            }
        }

        fun free(c0: Int, r0: Int, cw: Int, ch: Int): Boolean {
            for (r in 0 until ch) {
                for (c in 0 until cw) {
                    if (target[(r0 + r) * cols + c0 + c] != null) return false
                }
            }

            return true
        }

        var ok = true

        movers.sortWith(compareBy({ it.row }, { it.col }))

        for (m in movers) {
            var done = false

            // Primero el hueco que dejó el widget movido; luego cualquiera
            for (pass in 0..1) {
                if (done) break
                if (pass == 0 && oldPage != page) continue

                loop@ for (r in 0..(rows - m.ch)) {
                    for (c in 0..(cols - m.cw)) {
                        if (c != snapCol(m.cw, c)) continue

                        if (pass == 0) {
                            val inside = c >= oldCol &&
                                c + m.cw <= oldCol + item.cw &&
                                r >= oldRow &&
                                r + m.ch <= oldRow + item.ch

                            if (!inside) continue
                        }

                        if (!free(c, r, m.cw, m.ch)) continue

                        val ms = store.widgetSlot(m.id)

                        for (rr in 0 until m.ch) {
                            for (cc in 0 until m.cw) {
                                target[(r + rr) * cols + c + cc] = ms
                            }
                        }

                        done = true
                        break@loop
                    }
                }
            }

            if (!done) {
                ok = false
                break
            }
        }

        if (!ok) {
            for (i in snap.indices) {
                System.arraycopy(snap[i], 0, pages[i], 0, snap[i].size)
            }

            refreshPlacements()
            layer.invalidate()
            home.invalidate()

            return false
        }

        for (icon in displaced.distinct()) relocateIcon(icon, page)

        home.currentPage = store.trimEmptyPages(home.currentPage)

        store.save()
        saveMeta()

        refreshPlacements()

        layer.invalidate()
        home.invalidate()

        return true
    }

    // Busca sitio para un icono desplazado por un widget
    private fun relocateIcon(slot: String, from: Int): Int {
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
                    return p
                }
            }
        }

        val fresh = arrayOfNulls<String>(home.perPage)

        fresh[0] = slot

        pages.add(fresh)

        return pages.size - 1
    }

    // ── Menú contextual ──

    // Abre el menú bajo el widget (o encima si no cabe). El widget crece solo
    // lo que cabe en el hueco entre widgets para no chocar con nada
    internal fun openMenu(item: WidgetItem) {
        refreshPlacements()

        if (!baseRect(item, tmp)) return

        val gap = (home.cellH + home.iconSize) *
            (if (item.page == TODAY_PAGE) TODAY_GAP else 0.1235f)
        val pop = (1f + 0.8f * gap / tmp.width()).coerceAtMost(1.12f)

        val shift = pageShift(item)
        val cx = (tmp.left + tmp.right) / 2f + shift
        val cy = (tmp.top + tmp.bottom) / 2f
        val hw = tmp.width() * pop / 2f
        val hh = tmp.height() * pop / 2f

        val r = RectF(cx - hw, cy - hh, cx + hw, cy + hh)

        val stack = item.stack.size > 1
        val shown = activeOf(item)

        // Un widget suelto de una app instalada también ofrece la app
        mMenuApp = if (stack) {
            null
        } else {
            providerInfo(shown.id)?.provider?.packageName
                ?.takeIf { home.apps.containsKey(it) }
        }

        mSizeKinds.clear()

        if (mMenuApp != null) mSizeKinds.add(SZ_APP)

        mSizeKinds.add(SZ_SMALL)
        mSizeKinds.add(SZ_MEDIUM)
        mSizeKinds.add(SZ_LARGE)

        mKinds.clear()
        mLabels.clear()

        mKinds.add(WM_CONFIG)
        mLabels.add("Edit \u201c" + nameOf(shown).ifEmpty { "Widget" } + "\u201d")

        if (stack) {
            mKinds.add(WM_STACK)
            mLabels.add("Edit Stack")

            // Saca de la pila el widget que se está viendo, sin eliminarlo
            mKinds.add(WM_UNSTACK)
            mLabels.add("Remove from Stack")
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
        val n = mSizeKinds.size
        val each = inner / n
        val inset = if (n >= 4) home.dp(4f) else home.dp(8f)

        mSizeBtns.clear()

        for (i in 0 until n) {
            val l = left + home.dp(12f) + i * each

            mSizeBtns.add(
                RectF(
                    l + inset,
                    top + padV + home.dp(4f),
                    l + each - inset,
                    top + padV + sizeH - home.dp(4f)
                )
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
            home.ios.menuGlassA,
            home.ios.menuGlassB,
            Shader.TileMode.CLAMP
        )

        // La gota nace en el borde del panel pegado al widget
        val half = home.iconSize / 2f
        val sx = if (leftSide) left + half else left + panelW - half
        val sy = if (below) top - half / 2f else top + panelH + half / 2f
        mSource.set(sx - half, sy - half, sx + half, sy + half)

        mPop = pop
        menuT = 0f
        menuLeader = item
        animateMenu(true)

        // El widget (y todo lo suyo) pasa por encima del resto de la pantalla
        root.promoteDraggedView(activeOf(item))
        layer.invalidate()

        home.invalidate()
        root.dragOverlay.invalidate()
    }

    private fun animateMenu(opening: Boolean) {
        val from = if (opening) 0f else menuT
        val to = if (opening) 1f else 0f

        mAnim?.cancel()
        mClosing = false
        menuT = to

        if (!Motion.enabled()) return

        mClosing = !opening
        menuT = from

        val a = android.animation.ValueAnimator.ofFloat(from, to)
        a.duration = if (opening) MORPH_OPEN_MS else MORPH_CLOSE_MS
        a.interpolator = android.view.animation.LinearInterpolator()

        a.addUpdateListener {
            menuT = it.animatedValue as Float
            if (menuT <= 0f) mClosing = false
            root.dragOverlay.invalidate()
        }

        mAnim = a
        a.start()
    }

    internal fun closeMenu() {
        val leaving = menuLeader ?: return

        menuLeader = null
        animateMenu(false)

        root.restoreDraggedView(activeOf(leaving))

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

        for (i in mSizeBtns.indices) {
            if (!mSizeBtns[i].contains(x, y)) continue

            val kind = mSizeKinds[i]
            val app = mMenuApp

            closeMenu()

            when (kind) {
                SZ_APP -> if (app != null) convertWidgetToApp(leader, app)
                SZ_SMALL -> resizeWidget(leader, 2, 2)
                SZ_MEDIUM -> resizeWidget(leader, 4, 2)
                SZ_LARGE -> resizeWidget(leader, 4, 4)
            }

            return
        }

        for (i in mRows.indices) {
            if (!mRows[i].contains(x, y)) continue

            val kind = mKinds[i]

            closeMenu()

            when (kind) {
                WM_CONFIG -> editWidgetConfig(leader)

                WM_STACK -> editStack(leader)

                WM_UNSTACK -> removeFromStack(leader)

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

        val base = home.cellH + home.iconSize
        val today = item.page == TODAY_PAGE
        val small = if (today) base * TODAY_SCALE else base
        val gap = base * (if (today) TODAY_GAP else 0.1235f)
        val fullW = 2f * small + gap

        val shift = pageShift(item)

        val width = if (cw >= 4) fullW else small
        val height = (ch - 1) * home.cellH + home.iconSize +
            (small - base) * ch / 2f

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
        val plate = if (item.stack.size > 1) home.dp(STACK_PLATE_DP) else 0f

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
        var col = snapCol(ncw, leader.col.coerceIn(0, cols - ncw))
        var row = leader.row.coerceIn(0, rows - nch)

        if (!fits(cells, col, row)) {
            var found = false

            loop@ for (r in 0..(rows - nch)) {
                for (c in 0..(cols - ncw) step colStep(ncw)) {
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

        // Los widgets de abajo suben a tapar el hueco
        compactToday()

        if (page != home.currentPage) home.animateToPage(page)

        layer.invalidate()
        home.invalidate()
    }

    // Página de Widgets: los widgets suben para tapar los huecos que dejan
    // al achicarlos o quitarlos. Mantienen su orden de lectura (fila y columna)
    internal fun compactToday() {
        val store = home.store
        val cells = store.pages.getOrNull(TODAY_PAGE) ?: return
        val cols = home.cols

        if (cols <= 0) return

        val rows = cells.size / cols

        refreshPlacements()

        val lead = items.values
            .filter { it.stackLeader < 0 && it.page == TODAY_PAGE }
            .sortedWith(compareBy({ it.row }, { it.col }))

        if (lead.isEmpty()) return

        val old = cells.copyOf()

        for (i in cells.indices) {
            if (store.isWidgetSlot(cells[i])) cells[i] = null
        }

        var changed = false

        for (wi in lead) {
            var done = false

            loop@ for (r in 0..(rows - wi.ch)) {
                for (c in 0..(cols - wi.cw) step colStep(wi.cw)) {
                    var free = true

                    for (rr in 0 until wi.ch) {
                        for (cc in 0 until wi.cw) {
                            if (cells[(r + rr) * cols + c + cc] != null) free = false
                        }
                    }

                    if (!free) continue

                    val slot = store.widgetSlot(wi.id)

                    for (rr in 0 until wi.ch) {
                        for (cc in 0 until wi.cw) {
                            cells[(r + rr) * cols + c + cc] = slot
                        }
                    }

                    if (r != wi.row || c != wi.col) changed = true

                    done = true
                    break@loop
                }
            }

            if (!done) {
                // No cabe todo: se deja la página como estaba
                for (i in cells.indices) cells[i] = old[i]

                return
            }
        }

        if (!changed) return

        store.save()
        saveMeta()

        refreshPlacements()
        home.todayClamp()

        layer.invalidate()
        home.invalidate()
    }

    // Un widget de 2 columnas solo puede ir en el lado izquierdo o derecho,
    // nunca en el medio
    private fun snapCol(cw: Int, col: Int): Int {
        val cols = home.cols

        if (cw >= cols) return 0

        return if (col < cols / 2) 0 else cols / 2
    }

    private fun colStep(cw: Int): Int = if (cw >= home.cols) 1 else home.cols / 2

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

        // Volver a su sitio: respuesta rápida; cambiar de widget: estándar
        if (dir == 0) Motion.quick(anim) else Motion.standard(anim, entering = true)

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
    // Widget (o pila) de la página actual bajo el centro del arrastrado
    internal fun hoverTarget(item: WidgetItem, dx: Float, dy: Float): WidgetItem? {
        if (!baseRect(item, tmp)) return null

        val cx = (tmp.left + tmp.right) / 2f + dx
        val cy = (tmp.top + tmp.bottom) / 2f + dy

        for (o in items.values) {
            if (o === item || o.stackLeader >= 0) continue
            if (o.page != home.currentPage) continue
            if (!baseRect(o, tmp2)) continue

            if (
                cx >= tmp2.left && cx <= tmp2.right &&
                cy >= tmp2.top && cy <= tmp2.bottom
            ) {
                return o
            }
        }

        return null
    }

    // Solo un widget suelto del mismo tamaño puede unirse a otro o a su pila
    internal fun canStack(item: WidgetItem, target: WidgetItem): Boolean =
        item.stack.size <= 1 &&
            item.stackLeader < 0 &&
            target.stackLeader < 0 &&
            item.cw == target.cw &&
            item.ch == target.ch

    private fun stackOnto(item: WidgetItem, t: WidgetItem) {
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
    }

    // ¿Cabe [item] en (col, fila) de la página sin pisar otro widget?
    // Los iconos que haya debajo se apuntan en [displaced]
    private fun fitsAt(
        item: WidgetItem,
        page: Int,
        col: Int,
        row: Int,
        displaced: ArrayList<String>
    ): Boolean {
        val cells = home.store.pages.getOrNull(page) ?: return false
        val cols = home.cols

        if (col < 0 || row < 0) return false
        if (col + item.cw > cols || row + item.ch > home.rowsOf(page)) return false
        if (col != snapCol(item.cw, col)) return false

        for (r in 0 until item.ch) {
            for (c in 0 until item.cw) {
                val s = cells[(row + r) * cols + col + c] ?: continue

                if (home.store.isWidgetSlot(s)) return false

                displaced.add(s)
            }
        }

        return true
    }

    private fun placeAt(item: WidgetItem, page: Int, col: Int, row: Int) {
        val cells = home.store.pages[page]
        val slot = home.store.widgetSlot(item.id)
        val cols = home.cols

        for (r in 0 until item.ch) {
            for (c in 0 until item.cw) {
                cells[(row + r) * cols + col + c] = slot
            }
        }
    }

    // Intercambia dos widgets (o pilas). Con tamaños distintos solo se hace
    // si cada uno cabe en el hueco del otro; si no, todo queda como estaba
    private fun swapWidgets(item: WidgetItem, t: WidgetItem): Boolean {
        val store = home.store
        val pages = store.pages

        val ip = item.page
        val ic = item.col
        val ir = item.row
        val tp = t.page
        val tc = t.col
        val tr = t.row

        if (ip < 0 || tp < 0) return false

        // Copia para poder deshacer si algo no cabe
        val snap = pages.map { it.copyOf() }

        val iSlot = store.widgetSlot(item.id)
        val tSlot = store.widgetSlot(t.id)

        for (cells in pages) {
            for (i in cells.indices) {
                if (cells[i] == iSlot || cells[i] == tSlot) cells[i] = null
            }
        }

        val displaced = ArrayList<String>()

        // El arrastrado va donde estaba el otro (alineado a su esquina)
        val ok1 = fitsAt(item, tp, snapCol(item.cw, tc), tr, displaced)
        if (ok1) placeAt(item, tp, snapCol(item.cw, tc), tr)

        val ok2 = ok1 && fitsAt(t, ip, snapCol(t.cw, ic), ir, displaced)
        if (ok2) placeAt(t, ip, snapCol(t.cw, ic), ir)

        if (!ok2) {
            for (i in snap.indices) {
                System.arraycopy(snap[i], 0, pages[i], 0, snap[i].size)
            }

            refreshPlacements()
            layer.invalidate()
            home.invalidate()

            return false
        }

        // Los iconos que quedaban debajo buscan otro hueco
        for (icon in displaced.distinct()) {
            if (pages.none { cells -> cells.contains(icon) }) {
                relocateIcon(icon, tp)
            }
        }

        home.currentPage = store.trimEmptyPages(home.currentPage)

        store.save()
        refreshPlacements()

        layer.invalidate()
        home.invalidate()

        return true
    }

    // Saca de la pila el widget que se está viendo y lo coloca en el primer
    // hueco libre (sin eliminarlo). Si era el líder, otro toma su lugar
    private fun removeFromStack(leader: WidgetItem) {
        if (leader.stack.size < 2) return

        val outId = leader.stack.getOrNull(leader.active) ?: return
        val out = items[outId] ?: return
        val store = home.store

        var lead = leader

        if (outId == leader.id) {
            val nlId = leader.stack.firstOrNull { it != leader.id } ?: return
            val nl = items[nlId] ?: return

            val oldSlot = store.widgetSlot(leader.id)
            val newSlot = store.widgetSlot(nl.id)

            for (cells in store.pages) {
                for (i in cells.indices) {
                    if (cells[i] == oldSlot) cells[i] = newSlot
                }
            }

            nl.stack.clear()
            nl.stack.addAll(leader.stack)
            nl.stackLeader = -1

            for (id in nl.stack) {
                if (id != nl.id) items[id]?.stackLeader = nl.id
            }

            leader.stack.clear()
            lead = nl
        }

        lead.stack.remove(outId)

        if (lead.stack.size < 2) lead.stack.clear()

        lead.active = 0
        lead.scroll = 0f

        out.stackLeader = -1
        out.stack.clear()
        out.active = 0
        out.scroll = 0f

        val spot = findSpot(out.cw, out.ch)
        placeAt(out, spot[0], spot[1], spot[2])

        store.save()
        saveMeta()

        refreshPlacements()

        // Si no cupo en esta página, se va a donde quedó
        if (spot[0] != home.currentPage) home.animateToPage(spot[0])

        layer.invalidate()
        home.invalidate()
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

        val name = nameOf(item)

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
        home.store.widgetNames.remove(item.id)

        dropItem(item)

        // Los widgets de abajo suben a tapar el hueco
        compactToday()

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

        view.foreground = WidgetRimDrawable(radius) { home.iconSize }

        // Sombra muy suave para dar algo de profundidad por fuera
        view.elevation = home.dp(WIDGET_SHADOW_DP)

        if (Build.VERSION.SDK_INT >= 28) {
            view.outlineAmbientShadowColor = 0x1F000000
            view.outlineSpotShadowColor = 0x38000000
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

    // Estilo Clear: (des)activa el cristal y el blanco en todos los widgets
    internal fun applyClear() {
        for (item in items.values) {
            val v = item.view as? AppWidgetHostView ?: continue

            ClearStyle.scheduleWidget(v)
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
        val base = home.cellH + home.iconSize
        val today = item.page == TODAY_PAGE
        val small = if (today) base * TODAY_SCALE else base
        val gap = base * (if (today) TODAY_GAP else 0.1235f)
        val fullW = 2f * small + gap

        val left = (home.width - fullW) / 2f + item.col * (small + gap) / 2f
        val top = home.gridTop + item.row * home.cellH + padY -
            home.pageScrollY(item.page)

        val width = if (item.cw >= 4) fullW else small
        val height = (item.ch - 1) * home.cellH + home.iconSize +
            (small - base) * item.ch / 2f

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
            !home.search.open &&
            home.search.t <= 0.001f &&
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

    // Las pills (editar, Done, puntos de página / Search) se dibujan encima de
    // los widgets: si el dedo cae sobre una, el toque es de HomeView aunque
    // haya un widget debajo
    internal fun pillCovers(x: Float, y: Float): Boolean {
        val m = home.dp(8f)

        fun hit(r: RectF): Boolean =
            !r.isEmpty &&
                x >= r.left - m && x <= r.right + m &&
                y >= r.top - m && y <= r.bottom + m

        if (home.editMode && (hit(home.editPillRect) || hit(home.editDoneRect))) {
            return true
        }

        return hit(home.pillRect)
    }

    internal fun wantsTouch(x: Float, y: Float): Boolean {
        if (!interactive()) return false

        if (pillCovers(x, y)) return false

        val slack = if (home.editMode) home.iconSize * BADGE_R else 0f

        val item = itemAt(x, y, slack)
            ?: return home.editMode && labelItemAt(x, y) != null

        if (!home.editMode) return true

        // En edición el margen extra solo sirve para alcanzar el "−";
        // el resto del espacio vacío es de HomeView (salir de edición, etc.)
        return itemAt(x, y, 0f) != null || badgeHit(item, x, y)
    }

    // Nombre que se muestra del widget: el personalizado o el de la app
    internal fun nameOf(item: WidgetItem): String =
        home.store.widgetNames[item.id] ?: item.label

    // Widget cuyo nombre (bajo el widget) está en (x, y). No hay nombres en
    // la página de Widgets
    internal fun labelItemAt(x: Float, y: Float): WidgetItem? {
        refreshPlacements()

        for (item in items.values) {
            if (item.stackLeader >= 0 || item.page == TODAY_PAGE) continue
            if (item.view == null || !baseRect(item, tmp)) continue
            if (nameOf(activeOf(item)).isEmpty()) continue

            val s = pageShift(item)

            if (
                x >= tmp.left + s &&
                x <= tmp.right + s &&
                y >= tmp.bottom + home.dp(2f) &&
                y <= tmp.bottom + home.dp(28f)
            ) {
                return item
            }
        }

        return null
    }

    internal fun renameWidget(item: WidgetItem) {
        val shown = activeOf(item)

        val pkg = providerInfo(shown.id)?.provider?.packageName

        home.showRenameLabelDialog(
            shown.label.ifEmpty { "Widget" },
            "Widget",
            pkg?.let { p -> home.apps[p]?.let { home.listIcon(p, it.icon) } },
            nameOf(shown),
            shown.label.ifEmpty { "Widget" },
            home.store.widgetNames.containsKey(shown.id)
        ) { name ->
            home.store.setWidgetName(shown.id, name)

            layer.invalidate()
            root.dragOverlay.invalidate()
            home.invalidate()
        }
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

        // Con Editar páginas / Edit Wallpaper los widgets se desvanecen; con una
        // carpeta abierta no: se desenfocan como el resto del inicio (abajo)
        val target = if (
            home.pagesEdit.open ||
            home.pagesEdit.t > 0.001f ||
            home.wallpaperEdit.open ||
            home.wallpaperEdit.t > 0.001f
        ) 0f else 1f

        if (shownAlpha != target) {
            shownAlpha += (target - shownAlpha) * 0.4f

            if (abs(target - shownAlpha) < 0.02f) shownAlpha = target

            home.invalidate()
        }

        if (layer.alpha != shownAlpha) layer.alpha = shownAlpha
        if (root.dragOverlay.alpha != shownAlpha) root.dragOverlay.alpha = shownAlpha

        // Panel "Customize": los widgets no se dibujan encima del panel
        if (home.customize.t > 0.001f) {
            val ct = home.customizeTop().toInt().coerceIn(0, layer.height)
            val cur = layer.clipBounds

            if (cur == null || cur.bottom != ct || cur.right != layer.width) {
                layer.clipBounds = Rect(0, 0, layer.width, ct)
                // El recorte de la capa de arriba sigue al panel
                root.dragOverlay.invalidate()
            }
        } else if (layer.clipBounds != null) {
            layer.clipBounds = null
            root.dragOverlay.invalidate()
        }

        // Carpeta abierta: mismo radio que el desenfoque del resto del inicio
        // (HomeView.onDraw) y crece / baja con folderProgress. Edit Stack tiene
        // su propio desenfoque (applyStackBlur), así que no se pisa.
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            StackEditState.blur <= 0.01f
        ) {
            // Search desenfoca los widgets igual que las carpetas
            val folderR = if (home.openFolderId != null) {
                home.dp(FOLDER_BLUR_DP) * home.folderProgress.coerceIn(0f, 1f)
            } else {
                0f
            }

            val r = maxOf(
                folderR,
                home.dp(FOLDER_BLUR_DP) * home.search.t.coerceIn(0f, 1f)
            )

            if (r != folderBlurApplied) {
                folderBlurApplied = r

                val fx = if (r > 0.1f) {
                    RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
                } else {
                    null
                }

                layer.setRenderEffect(fx)
                root.dragOverlay.setRenderEffect(fx)
            }
        }

        val editChanged = home.editMode != lastEdit
        if (editChanged) {
            lastEdit = home.editMode
            layer.invalidate()
        }

        val overlayBlocked = home.openFolderId != null ||
            home.pagesEdit.open ||
            home.pagesEdit.t > 0.001f ||
            home.wallpaperEdit.open ||
            home.wallpaperEdit.t > 0.001f ||
            home.search.open ||
            home.search.t > 0.001f ||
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

            }

            // Para que el widget elija el diseño que mejor le cabe. Mientras
            // los iconos grandes se animan no se avisa en cada fotograma: se
            // avisa una vez al terminar
            if (
                v is AppWidgetHostView &&
                !home.scaleAnimating &&
                (wPx != item.notifiedW || hPx != item.notifiedH)
            ) {
                item.notifiedW = wPx
                item.notifiedH = hPx

                val wd = (wPx / density).roundToInt().coerceAtLeast(1)
                val hd = (hPx / density).roundToInt().coerceAtLeast(1)

                // Min y max iguales: el proveedor recibe el tamaño real
                // del hueco, sin un rango ambiguo que provoque otro layout.
                if (v is FitAppWidgetHostView) {
                    // Suma lo que el modo "forzar layout" agranda por fuera
                    v.notifySize(wPx, hPx)
                } else {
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

            // Motion Engine: oscilación de edición, igual que los iconos.
            // Toda la pila oscila junta; el que se arrastra se queda quieto.
            // El ángulo se reduce con el tamaño para que el borde se mueva
            // lo mismo que el de un icono.
            val wiggle = if (
                home.editMode &&
                !(lead === layer.dragItem && layer.dragging)
            ) {
                val big = maxOf(wPx, hPx).toFloat().coerceAtLeast(1f)
                val k = (home.iconSize / big).coerceIn(0.2f, 1f)

                Motion.wiggle("widget:" + lead.id, SystemClock.uptimeMillis()) * k
            } else {
                0f
            }

            // Solo cambia una propiedad de la vista: no rehace su contenido
            if (v.rotation != wiggle) v.rotation = wiggle
        }

        // Redibujar la capa superior solo cuando cambie la geometría. Durante
        // un swipe syncAnimationFrame() también la invalida en cada fotograma.
        // Clear: el cristal de los widgets se dibuja en esta capa y debe seguir
        // al widget cuando se mueve
        if (
            (home.editMode || ClearStyle.enabled) &&
            (overlayChanged || editChanged)
        ) layer.invalidate()

        if (overlayChanged || editChanged || overlayStateChanged) {
            root.dragOverlay.invalidate()
        }

        // Las etiquetas pasan de una capa a otra al abrir / cerrar carpeta;
        // con la carpeta abierta se mueven junto con los widgets
        if (
            overlayStateChanged ||
            (home.openFolderId != null && (overlayChanged || editChanged))
        ) {
            layer.invalidate()
        }
    }
}
