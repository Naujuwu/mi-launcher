
package com.mio.launcher

import android.animation.ValueAnimator
import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.VelocityTracker
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.core.view.ViewCompat
import android.content.Intent
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.hypot

// Botón "−" de las apps en el modo de edición (Frosted Glass)

private fun badgeRadius(size: Float): Float = size * 0.19f

private fun badgeCx(left: Float, size: Float): Float = left + size * 0.04f

private fun badgeCy(top: Float, size: Float): Float = top + size * 0.04f

private fun HomeView.drawEditBadge(
    c: Canvas,
    left: Float,
    top: Float,
    size: Float
) {
    val r = badgeRadius(size)
    val cx = badgeCx(left, size)
    val cy = badgeCy(top, size)

    // Cristal translúcido con un ligero tono frío
    menu.badgeFill.shader = LinearGradient(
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

    // Borde luminoso blanco con reflejo azulado
    menu.badgeRim.shader = LinearGradient(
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

    menu.badgeRim.strokeWidth = dp(1.7f)

    c.drawCircle(cx, cy, r, menu.badgeFill)
    c.drawCircle(cx, cy, r, menu.badgeRim)

    // Símbolo de eliminación
    val half = r * 0.46f

    menu.badgeMinus.strokeWidth = dp(2.3f)
    menu.badgeMinus.color = 0xFFFFFFFF.toInt()

    c.drawLine(
        cx - half,
        cy,
        cx + half,
        cy,
        menu.badgeMinus
    )
}

internal fun HomeView.drawEditBadges(c: Canvas) {
    if (libOnPage()) return

    // Páginas visibles
    for (p in (currentPage - 1)..(currentPage + 1)) {
        if (p !in store.pages.indices) continue

        val offX = (p - currentPage) * width + pageOffset

        if (offX <= -width || offX >= width) continue

        val page = store.pages[p]

        for (i in page.indices) {
            val pkg = page[i] ?: continue

            if (store.isFolderSlot(pkg) || pkg == dragPkg) continue

            val left = gridLeft + ((i % cols) + 0.5f) * cellW -
                iconSize / 2f + offX

            val top = gridTop + (i / cols) * cellH +
                (cellH - iconSize - dp(18f)) / 2f

            drawEditBadge(c, left, top, iconSize)
        }
    }

    // Dock
    if (libProgress() > 0.01f) return

    for (i in store.dock.indices) {
        val pkg = store.dock[i] ?: continue

        if (store.isFolderSlot(pkg) || pkg == dragPkg) continue

        val left = dockLeft + (i + 0.5f) * dockPitch - dockIcon / 2f
        val top = dockRect.centerY() - dockIcon / 2f

        drawEditBadge(c, left, top, dockIcon)
    }
}

// Toque sobre un "−": abre el diálogo de Remove App
internal fun HomeView.editBadgeTap(x: Float, y: Float): Boolean {
    if (libOnPage()) return false

    val slack = dp(8f)

    val page = store.pages.getOrNull(currentPage)

    if (page != null) {
        for (i in page.indices) {
            val pkg = page[i] ?: continue

            if (store.isFolderSlot(pkg)) continue

            val left = gridLeft + ((i % cols) + 0.5f) * cellW - iconSize / 2f

            val top = gridTop + (i / cols) * cellH +
                (cellH - iconSize - dp(18f)) / 2f

            val d = hypot(
                x - badgeCx(left, iconSize),
                y - badgeCy(top, iconSize)
            )

            if (d <= badgeRadius(iconSize) + slack) {
                openRemoveAlert(pkg, true)
                return true
            }
        }
    }

    for (i in store.dock.indices) {
        val pkg = store.dock[i] ?: continue

        if (store.isFolderSlot(pkg)) continue

        val left = dockLeft + (i + 0.5f) * dockPitch - dockIcon / 2f
        val top = dockRect.centerY() - dockIcon / 2f

        val d = hypot(
            x - badgeCx(left, dockIcon),
            y - badgeCy(top, dockIcon)
        )

        if (d <= badgeRadius(dockIcon) + slack) {
            openRemoveAlert(pkg, true)
            return true
        }
    }

    return false
}


// ───────────── Píldora "Edit" y su menú contextual ─────────────

private const val EM_ADD_WIDGET = 0
private const val EM_CUSTOMIZE = 1
private const val EM_WALLPAPER = 2
private const val EM_PAGES = 3

private val emLabels = arrayOf(
    "Add Widget",
    "Customize",
    "Edit Wallpaper",
    "Edit Pages"
)

private val emGlass = Paint(Paint.ANTI_ALIAS_FLAG)

private val emStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
    color = 0xFF111111.toInt()
}

private val emFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0xFF111111.toInt()
}

private val emWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    color = 0xFFFFFFFF.toInt()
}

private val emRect = RectF()
private val emPath = Path()

// Altura de las píldoras Edit/Done: a medio camino entre el borde superior
// y lo más alto que sobresale de la primera fila (botón "−" y burbujas),
// así no chocan con los iconos
internal fun HomeView.editPillTop(): Float {
    val iconTop = gridTop + (cellH - iconSize - dp(18f)) / 2f
    val clear = iconTop - dp(16f)

    return Math.max(dp(6f), clear / 2f - dp(16f))
}

// La barra de estado se oculta mientras se edita y vuelve al salir
internal fun HomeView.syncStatusBar() {
    if (editMode == statusHidden) return

    statusHidden = editMode

    val hide = editMode

    post {
        try {
            WindowCompat.getInsetsController(act.window, this)?.let { ctl ->
                if (hide) {
                    ctl.systemBarsBehavior =
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    ctl.hide(WindowInsetsCompat.Type.statusBars())
                } else {
                    ctl.show(WindowInsetsCompat.Type.statusBars())
                }
            }
        } catch (e: Exception) {
            // Sin control de barras: se deja como está
        }
    }
}

// Píldora "Edit": misma medida y altura que "Done", en la esquina izquierda
internal fun HomeView.drawEditPill(c: Canvas) {
    val w = dp(72f)
    val h = dp(32f)

    val left = dp(20f)
    val top = editPillTop()

    editPillRect.set(left, top, left + w, top + h)

    // Mientras el menú está abierto, la propia píldora se transforma en él
    if (editMenuProgress > 0.001f) return

    c.drawRoundRect(editPillRect, h / 2f, h / 2f, menu.panelFill)
    c.drawRoundRect(editPillRect, h / 2f, h / 2f, menu.panelBorder)

    val label = "Edit"
    val fm = menu.text.fontMetrics

    c.drawText(
        label,
        editPillRect.centerX() - menu.text.measureText(label) / 2f,
        editPillRect.centerY() - (fm.ascent + fm.descent) / 2f,
        menu.text
    )
}

private val emBox = RectF()

private fun HomeView.animateEditMenu(to: Float) {
    editMenuAnim?.cancel()

    val a = ValueAnimator.ofFloat(editMenuProgress, to)

    a.duration = if (to > 0f) 280L else 200L
    a.interpolator = DecelerateInterpolator(1.7f)

    a.addUpdateListener {
        editMenuProgress = it.animatedValue as Float
        invalidate()
    }

    editMenuAnim = a
    a.start()
}

internal fun HomeView.openEditMenu() {
    val rowH = dp(43f)
    val padV = dp(9.5f)
    val panelW = kotlin.math.min(width * 0.62f, dp(280f))
    val panelH = rowH * emLabels.size + padV * 2f

    // El menú nace en la propia píldora: misma esquina superior izquierda
    val left = editPillRect.left
    val top = editPillRect.top

    editMenuRect.set(left, top, left + panelW, top + panelH)

    editMenuRows.clear()

    for (i in emLabels.indices) {
        val y = top + padV + i * rowH

        editMenuRows.add(RectF(left, y, left + panelW, y + rowH))
    }

    // Mismo cristal que los menús de las apps
    emGlass.shader = LinearGradient(
        left,
        top,
        left + panelW,
        top + panelH,
        0xF4EEF3FF.toInt(),
        0xF2E3F3F2.toInt(),
        Shader.TileMode.CLAMP
    )

    editMenuOpen = true

    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    animateEditMenu(1f)
}

internal fun HomeView.closeEditMenu() {
    editMenuOpen = false
    animateEditMenu(0f)
}

internal fun HomeView.drawEditMenu(c: Canvas) {
    val p = editMenuProgress

    if (p <= 0.001f) return

    val pill = editPillRect

    // La píldora crece hasta ser el menú
    emBox.set(
        pill.left,
        pill.top,
        pill.right + (editMenuRect.right - pill.right) * p,
        pill.bottom + (editMenuRect.bottom - pill.bottom) * p
    )

    val rad = pill.height() / 2f + (dp(28f) - pill.height() / 2f) * p

    c.drawRoundRect(emBox, rad, rad, menu.panelFill)

    emGlass.alpha = (255 * kotlin.math.min(1f, p * 2.5f)).toInt()
    c.drawRoundRect(emBox, rad, rad, emGlass)

    c.drawRoundRect(emBox, rad, rad, menu.panelBorder)

    val fm = menu.text.fontMetrics

    // El texto "Edit" se desvanece al empezar a crecer
    val labelAlpha = 1f - p * 3f

    if (labelAlpha > 0f) {
        menu.text.alpha = (255 * labelAlpha).toInt()

        c.drawText(
            "Edit",
            pill.centerX() - menu.text.measureText("Edit") / 2f,
            pill.centerY() - (fm.ascent + fm.descent) / 2f,
            menu.text
        )

        menu.text.alpha = 255
    }

    // Las filas aparecen cuando el menú ya va tomando forma
    val rowsAlpha = ((p - 0.35f) / 0.65f).coerceIn(0f, 1f)

    if (rowsAlpha <= 0f) return

    c.save()

    emPath.reset()
    emPath.addRoundRect(emBox, rad, rad, Path.Direction.CW)
    c.clipPath(emPath)

    c.saveLayerAlpha(emBox, (255 * rowsAlpha).toInt())

    val s = dp(20f)

    for (i in emLabels.indices) {
        val row = editMenuRows[i]
        val cy = row.centerY()
        val ix = row.left + dp(34f)

        when (i) {
            EM_ADD_WIDGET -> drawIconAddWidget(c, ix, cy, s)
            EM_CUSTOMIZE -> drawIconCustomize(c, ix, cy, s)
            EM_WALLPAPER -> drawIconWallpaper(c, ix, cy, s)
            EM_PAGES -> drawIconPages(c, ix, cy, s)
        }

        c.drawText(
            emLabels[i],
            row.left + dp(62f),
            cy - (fm.ascent + fm.descent) / 2f,
            menu.text
        )
    }

    c.restore()
    c.restore()
}

// Toques con el menú de "Edit" abierto: tocar una fila la ejecuta,
// tocar fuera lo cierra
internal fun HomeView.handleEditMenuTouch(e: MotionEvent): Boolean {
    if (e.actionMasked == MotionEvent.ACTION_UP) {
        var picked = -1

        if (editMenuRect.contains(e.x, e.y)) {
            for (i in editMenuRows.indices) {
                if (editMenuRows[i].contains(e.x, e.y)) picked = i
            }
        }

        closeEditMenu()

        when (picked) {
            EM_WALLPAPER -> {
                try {
                    act.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SET_WALLPAPER),
                            "Edit Wallpaper"
                        )
                    )
                } catch (ex: Exception) {
                    Toast.makeText(
                        act,
                        "No se pudo abrir el fondo de pantalla",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            EM_ADD_WIDGET -> openWidgetSheet()

            EM_CUSTOMIZE,
            EM_PAGES -> {
                Toast.makeText(
                    act,
                    emLabels[picked] + ": próximamente",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    } else if (e.actionMasked == MotionEvent.ACTION_CANCEL) {
        closeEditMenu()
    }

    return true
}

// ───────────── Iconos del menú (trazos vectoriales) ─────────────

private fun HomeView.iconStroke(s: Float): Paint {
    emStroke.strokeWidth = s * 0.075f

    return emStroke
}

// Widget con un "+" en la esquina
private fun HomeView.drawIconAddWidget(
    c: Canvas,
    cx: Float,
    cy: Float,
    s: Float
) {
    val p = iconStroke(s)

    val l = cx - s * 0.50f
    val t = cy - s * 0.20f
    val bx = cx + s * 0.31f
    val by = cy - s * 0.31f
    val br = s * 0.19f

    // El cuerpo se recorta alrededor de la insignia
    c.save()

    emPath.reset()
    emPath.addCircle(bx, by, br + s * 0.09f, Path.Direction.CW)
    c.clipOutPath(emPath)

    emRect.set(l, t, l + s * 0.86f, t + s * 0.68f)
    c.drawRoundRect(emRect, s * 0.15f, s * 0.15f, p)

    c.restore()

    // Cuadrito interior
    emRect.set(l + s * 0.14f, t + s * 0.14f, l + s * 0.30f, t + s * 0.30f)
    c.drawRoundRect(emRect, s * 0.04f, s * 0.04f, emFill)

    // Insignia
    c.drawCircle(bx, by, br, emFill)

    emWhite.strokeWidth = s * 0.07f

    val h = br * 0.5f

    c.drawLine(bx - h, by, bx + h, by, emWhite)
    c.drawLine(bx, by - h, bx, by + h, emWhite)
}

// Pantalla de apps con una brocha
private fun HomeView.drawIconCustomize(
    c: Canvas,
    cx: Float,
    cy: Float,
    s: Float
) {
    val p = iconStroke(s)

    val l = cx - s * 0.12f
    val t = cy - s * 0.50f

    emRect.set(l, t, l + s * 0.62f, t + s * 1.0f)
    c.drawRoundRect(emRect, s * 0.10f, s * 0.10f, p)

    // Cuadrícula de puntos
    val d = s * 0.035f

    for (r in 0..2) {
        for (k in 0..2) {
            c.drawCircle(
                l + s * 0.19f + k * s * 0.12f,
                t + s * 0.19f + r * s * 0.12f,
                d,
                emFill
            )
        }
    }

    // Brocha
    emStroke.strokeWidth = s * 0.15f
    c.drawLine(
        cx - s * 0.04f,
        cy + s * 0.14f,
        cx - s * 0.20f,
        cy + s * 0.30f,
        emStroke
    )

    c.drawCircle(cx - s * 0.37f, cy + s * 0.40f, s * 0.10f, emFill)
}

// Flor de ocho pétalos
private fun HomeView.drawIconWallpaper(
    c: Canvas,
    cx: Float,
    cy: Float,
    s: Float
) {
    val p = iconStroke(s)

    for (i in 0 until 8) {
        c.save()
        c.rotate(i * 45f, cx, cy)

        emRect.set(
            cx - s * 0.11f,
            cy - s * 0.50f,
            cx + s * 0.11f,
            cy - s * 0.05f
        )

        c.drawOval(emRect, p)
        c.restore()
    }

    c.drawCircle(cx, cy, s * 0.06f, emFill)
}

// Dos pantallas superpuestas
private fun HomeView.drawIconPages(
    c: Canvas,
    cx: Float,
    cy: Float,
    s: Float
) {
    val p = iconStroke(s)

    val w = s * 0.56f
    val h = s * 0.84f

    val fl = cx - s * 0.50f
    val ft = cy - s * 0.50f

    // Pantalla de atrás, recortada por la de delante
    c.save()

    emRect.set(
        fl - s * 0.05f,
        ft - s * 0.05f,
        fl + w + s * 0.05f,
        ft + h + s * 0.05f
    )

    emPath.reset()
    emPath.addRoundRect(emRect, s * 0.12f, s * 0.12f, Path.Direction.CW)
    c.clipOutPath(emPath)

    emRect.set(fl + s * 0.44f, ft + s * 0.16f, fl + s * 0.44f + w, ft + s * 0.16f + h)
    c.drawRoundRect(emRect, s * 0.10f, s * 0.10f, p)

    c.restore()

    // Pantalla de delante con puntos
    emRect.set(fl, ft, fl + w, ft + h)
    c.drawRoundRect(emRect, s * 0.10f, s * 0.10f, p)

    val d = s * 0.032f

    for (r in 0..2) {
        for (k in 0..2) {
            c.drawCircle(
                fl + s * 0.16f + k * s * 0.12f,
                ft + s * 0.18f + r * s * 0.12f,
                d,
                emFill
            )
        }
    }
}


// ───────────── Hoja "Search Widgets" (sube desde abajo) ─────────────

private val wsDim = Paint().apply { color = 0xFF000000.toInt() }

private val wsFill = Paint(Paint.ANTI_ALIAS_FLAG)

private val wsGrabber = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFFBFBFC4.toInt()
}

private val wsPill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFFFBFBFB.toInt()
}

private val wsPillShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF000000.toInt()
}

// Borde como el de la píldora "Search": filo de luz que se apaga hacia abajo
private val wsEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
}

private val wsHair = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    color = 0x1A000000
}

private val wsRect = RectF()

private val wsText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF8E8E93.toInt()
    typeface = Typeface.create("sans-serif", Typeface.NORMAL)
}

internal fun HomeView.widgetSheetTop(): Float = height * 0.14f

internal fun HomeView.widgetSheetH(): Float = height - widgetSheetTop()

private fun HomeView.animateWidgetSheet(to: Float, onEnd: (() -> Unit)?) {
    widgetSheetAnim?.cancel()

    val a = ValueAnimator.ofFloat(widgetSheetY, to)

    a.duration = if (to == 0f) 380L else 260L
    a.interpolator = DecelerateInterpolator(1.9f)

    a.addUpdateListener {
        widgetSheetY = it.animatedValue as Float
        invalidate()
    }

    if (onEnd != null) {
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: android.animation.Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (!cancelled) {
                    onEnd()
                } else if (widgetSheetClosing) {
                    // Cierre interrumpido: se remata de inmediato
                    widgetSheetY = widgetSheetH()
                    onEnd()
                }
            }
        })
    }

    widgetSheetAnim = a
    a.start()
}

internal fun HomeView.openWidgetSheet() {
    if (widgetSheetOpen) return

    widgetSheetOpen = true
    widgetSheetClosing = false
    widgetSheetY = widgetSheetH()

    WS.searchAnim?.cancel()
    WS.searching = false
    WS.searchP = 0f
    WS.query = ""
    WS.scroll = 0f

    wsLoadApps()

    animateWidgetSheet(0f, null)
}

internal fun HomeView.closeWidgetSheet() {
    if (!widgetSheetOpen || widgetSheetClosing) return

    wsStopSearch()

    widgetSheetClosing = true

    animateWidgetSheet(widgetSheetH()) {
        widgetSheetOpen = false
        widgetSheetClosing = false
        invalidate()
    }
}

// ───────────── Lista de apps con widgets y búsqueda ─────────────

private class WidgetApp(
    val pkg: String,
    val label: String,
    val icon: Bitmap
)

private object WS {
    var all: List<WidgetApp> = emptyList()
    var shown: List<WidgetApp> = emptyList()

    var query = ""
    var searching = false
    var searchP = 0f
    var searchAnim: ValueAnimator? = null
    var edit: EditText? = null
    var prevSoft = 0

    var scroll = 0f
    var maxScroll = 0f
    var lastY = 0f
    var onList = false
    var scrolling = false
    var tracker: VelocityTracker? = null
    var scroller: OverScroller? = null

    val xRect = RectF()
    val pillRect = RectF()

    var listTop = 0f
    var listBottom = 0f
}

private fun wsLerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private val wsRowText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF000000.toInt()
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

private val wsXPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    color = 0xFF111111.toInt()
}

private val wsSep = Paint().apply {
    color = 0xFFD9D9DC.toInt()
}

private val wsBmp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

private val wsGlassRect = RectF()
private val wsIconRect = RectF()

// Apps instaladas que ofrecen widgets
private fun HomeView.wsLoadApps() {
    val list = ArrayList<WidgetApp>()

    try {
        val pkgs = HashSet<String>()

        for (info in AppWidgetManager.getInstance(act).installedProviders) {
            pkgs.add(info.provider.packageName)
        }

        for (pkg in pkgs) {
            val a = apps[pkg] ?: continue

            list.add(WidgetApp(pkg, a.label, a.icon))
        }
    } catch (e: Throwable) {
        // Sin acceso a los widgets: la lista queda vacía
    }

    list.sortBy { it.label.lowercase() }

    WS.all = list
    wsFilter()
}

private fun wsFilter() {
    val q = WS.query.trim().lowercase()

    WS.shown = if (q.isEmpty()) {
        WS.all
    } else {
        WS.all
            .filter { it.label.lowercase().contains(q) }
            .sortedBy { if (it.label.lowercase().startsWith(q)) 0 else 1 }
    }
}

private fun HomeView.wsHideKeyboard() {
    try {
        val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE)
            as InputMethodManager

        imm.hideSoftInputFromWindow(WS.edit?.windowToken ?: windowToken, 0)
    } catch (e: Throwable) {
    }
}

private fun HomeView.wsAnimateSearch(to: Float, onEnd: (() -> Unit)?) {
    WS.searchAnim?.cancel()

    val a = ValueAnimator.ofFloat(WS.searchP, to)

    a.duration = 220L
    a.interpolator = DecelerateInterpolator(1.6f)

    a.addUpdateListener {
        WS.searchP = it.animatedValue as Float
        invalidate()
    }

    if (onEnd != null) {
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: android.animation.Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (!cancelled) onEnd()
            }
        })
    }

    WS.searchAnim = a
    a.start()
}

// Al tocar la barra: aparece la "X", el campo de texto real y el teclado
internal fun HomeView.wsStartSearch() {
    if (WS.searching || widgetSheetY > 1f) return

    val host = parent as? ViewGroup ?: return

    WS.searching = true

    val pl = width * 0.065f
    val ph = dp(44f)
    val pt = widgetSheetTop() + dp(33f)

    val textX = pl + dp(56f)
    val fieldRight = width - pl - ph - dp(12f) - dp(14f)

    val boxW = (fieldRight - textX).toInt().coerceAtLeast(dp(40f).toInt())

    WS.prevSoft = act.window.attributes.softInputMode

    act.window.setSoftInputMode(
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
    )

    val edit = EditText(act).apply {
        background = null
        alpha = 0f
        hint = "Search Widgets"
        setHintTextColor(0xFF8E8E93.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(19f))
        setTextColor(0xFF111111.toInt())
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setSingleLine(true)
        includeFontPadding = false
        setPadding(0, 0, 0, 0)
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            textCursorDrawable = GradientDrawable().apply {
                setColor(0xFF111111.toInt())
                setSize(dp(2f).toInt(), 0)
            }
        }

        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}

            override fun afterTextChanged(s: Editable?) {
                WS.query = s?.toString() ?: ""
                wsFilter()
                WS.scroll = 0f
                this@wsStartSearch.invalidate()
            }
        })

        setOnEditorActionListener { _, _, _ ->
            wsHideKeyboard()
            true
        }
    }

    host.addView(
        edit,
        FrameLayout.LayoutParams(boxW, ph.toInt()).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = (x + textX).toInt()
            topMargin = (y + pt).toInt()
        }
    )

    WS.edit = edit

    wsAnimateSearch(1f) {
        WS.edit?.alpha = 1f
    }

    edit.requestFocus()

    edit.post {
        try {
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE)
                as InputMethodManager

            imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        } catch (e: Throwable) {
        }
    }

    // El teclado sube con animación: se redibuja mientras tanto
    postInvalidateDelayed(120)
    postInvalidateDelayed(260)
    postInvalidateDelayed(450)
}

// "X": borra lo escrito, cierra el teclado y la barra vuelve a su sitio
internal fun HomeView.wsStopSearch() {
    val edit = WS.edit

    if (edit != null) {
        wsHideKeyboard()

        WS.edit = null

        (edit.parent as? ViewGroup)?.removeView(edit)

        try {
            act.window.setSoftInputMode(WS.prevSoft)
        } catch (e: Throwable) {
        }
    }

    WS.query = ""
    wsFilter()
    WS.scroll = 0f

    if (WS.searching) {
        WS.searching = false
        wsAnimateSearch(0f, null)
    }

    invalidate()
}

// Gesto atrás: primero sale de la búsqueda, luego cierra la hoja
internal fun HomeView.widgetSheetBack() {
    if (WS.searching) wsStopSearch() else closeWidgetSheet()
}

// Píldora de cristal blanca (barra y botón "X")
private fun HomeView.wsGlass(
    c: Canvas,
    l: Float,
    t: Float,
    r: Float,
    b: Float
) {
    val ph = b - t

    for (i in 1..8) {
        wsPillShadow.alpha = 7

        wsGlassRect.set(
            l - i * dp(1.1f),
            t + i * dp(1.5f),
            r + i * dp(1.1f),
            b + i * dp(1.5f)
        )

        c.drawRoundRect(
            wsGlassRect,
            ph / 2f + i * dp(1.1f),
            ph / 2f + i * dp(1.1f),
            wsPillShadow
        )
    }

    wsGlassRect.set(l, t, r, b)
    c.drawRoundRect(wsGlassRect, ph / 2f, ph / 2f, wsPill)

    // Borde exterior fino
    wsHair.strokeWidth = dp(0.6f)

    wsGlassRect.set(l + dp(0.3f), t + dp(0.3f), r - dp(0.3f), b - dp(0.3f))
    c.drawRoundRect(wsGlassRect, ph / 2f, ph / 2f, wsHair)

    // Filo de luz: fuerte arriba y suave abajo
    wsEdge.strokeWidth = dp(1.1f)

    wsEdge.shader = LinearGradient(
        0f,
        t,
        0f,
        b,
        0xFFFFFFFF.toInt(),
        0x33FFFFFF,
        Shader.TileMode.CLAMP
    )

    wsGlassRect.set(l + dp(0.85f), t + dp(0.85f), r - dp(0.85f), b - dp(0.85f))
    c.drawRoundRect(wsGlassRect, ph / 2f, ph / 2f, wsEdge)

    wsEdge.shader = null
}

internal fun HomeView.drawWidgetSheet(c: Canvas) {
    val h = widgetSheetH()
    val y = widgetSheetY

    if (!widgetSheetOpen && y >= h - 1f) return

    val open = (1f - y / h).coerceIn(0f, 1f)

    // Oscurecido suave del inicio
    wsDim.alpha = (0x40 * open).toInt()
    c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), wsDim)

    val top = widgetSheetTop() + y
    val r = width * 0.085f

    // Hoja: esquinas superiores muy redondeadas, llega hasta abajo
    emBox.set(0f, top, width.toFloat(), height + r)

    wsFill.shader = LinearGradient(
        0f,
        top,
        0f,
        top + dp(260f),
        0xFFF8F8F9.toInt(),
        0xFFF4F4F5.toInt(),
        Shader.TileMode.CLAMP
    )

    c.drawRoundRect(emBox, r, r, wsFill)
    wsFill.shader = null

    // Tirador
    val gw = dp(37f)
    val gh = dp(5f)
    val gy = top + dp(13f)

    emRect.set(width / 2f - gw / 2f, gy - gh / 2f, width / 2f + gw / 2f, gy + gh / 2f)
    c.drawRoundRect(emRect, gh / 2f, gh / 2f, wsGrabber)

    // Geometría de la cabecera
    val p = WS.searchP

    val pl = width * 0.065f
    val prFull = width - pl
    val ph = dp(44f)
    val pt = top + dp(33f)

    val prSearch = width - pl - ph - dp(12f)
    val pr = wsLerp(prFull, prSearch, p)

    // Lista de apps (debajo de la cabecera)
    WS.listTop = pt + ph + dp(26f)
    drawWidgetList(c, pl)

    // Botón "X"
    if (p > 0.01f) {
        val layer = c.saveLayerAlpha(
            width - pl - ph - dp(20f),
            pt - dp(10f),
            width.toFloat(),
            pt + ph + dp(30f),
            (255 * p).toInt()
        )

        WS.xRect.set(width - pl - ph, pt, width - pl, pt + ph)
        wsGlass(c, WS.xRect.left, pt, WS.xRect.right, pt + ph)

        val cx = WS.xRect.centerX()
        val cy = pt + ph / 2f
        val hh = dp(7.5f)

        wsXPaint.strokeWidth = dp(2.4f)

        c.drawLine(cx - hh, cy - hh, cx + hh, cy + hh, wsXPaint)
        c.drawLine(cx - hh, cy + hh, cx + hh, cy - hh, wsXPaint)

        c.restoreToCount(layer)
    }

    // Barra "Search Widgets"
    WS.pillRect.set(pl, pt, pr, pt + ph)
    wsGlass(c, pl, pt, pr, pt + ph)

    wsText.textSize = dp(19f)

    val label = "Search Widgets"
    val iconW = dp(21f)
    val gap = dp(11f)
    val textW = wsText.measureText(label)

    // Centrados en reposo; a la izquierda al buscar
    val startC = (pl + prFull) / 2f - (iconW + gap + textW) / 2f
    val startS = pl + dp(24f)
    val startX = wsLerp(startC, startS, p)

    val cy = pt + ph / 2f

    SfSymbols.draw(
        c,
        "magnifyingglass",
        startX + iconW / 2f,
        cy,
        dp(21f),
        0xFF8E8E93.toInt(),
        255,
        0.05f
    )

    // Cuando el campo real ya está visible, el "hint" lo dibuja él
    if (p < 0.999f) {
        val fm = wsText.fontMetrics

        c.drawText(
            label,
            startX + iconW + gap,
            cy - (fm.ascent + fm.descent) / 2f,
            wsText
        )
    }
}

private fun HomeView.drawWidgetList(c: Canvas, pl: Float) {
    val ime = if (WS.edit != null) {
        (ViewCompat.getRootWindowInsets(this)
            ?.getInsets(WindowInsetsCompat.Type.ime())
            ?.bottom ?: 0).toFloat()
    } else {
        0f
    }

    WS.listBottom = height - ime

    val rowH = dp(73f)
    val viewport = WS.listBottom - WS.listTop

    WS.maxScroll = Math.max(0f, WS.shown.size * rowH - viewport + dp(24f))

    if (WS.scroll > WS.maxScroll) WS.scroll = WS.maxScroll

    c.save()
    c.clipRect(0f, WS.listTop, width.toFloat(), WS.listBottom)

    if (WS.shown.isEmpty()) {
        wsText.textSize = dp(19f)

        val msg = if (WS.query.isBlank()) "No Widgets" else "No Results"
        val fm = wsText.fontMetrics

        c.drawText(
            msg,
            width / 2f - wsText.measureText(msg) / 2f,
            WS.listTop + dp(60f) - (fm.ascent + fm.descent) / 2f,
            wsText
        )
    } else {
        val first = (WS.scroll / rowH).toInt().coerceAtLeast(0)
        val last = Math.min(WS.shown.size - 1, ((WS.scroll + viewport) / rowH).toInt())

        val isz = dp(49f)
        val textX = pl + dp(66f)

        wsRowText.textSize = dp(20f)

        val fm = wsRowText.fontMetrics

        for (i in first..last) {
            val app = WS.shown[i]
            val rt = WS.listTop - WS.scroll + i * rowH

            val iy = rt + (rowH - isz) / 2f

            wsIconRect.set(pl, iy, pl + isz, iy + isz)
            c.drawBitmap(app.icon, null, wsIconRect, wsBmp)

            c.drawText(
                app.label,
                textX,
                rt + rowH / 2f - (fm.ascent + fm.descent) / 2f,
                wsRowText
            )

            if (i < WS.shown.size - 1) {
                val sy = rt + rowH - dp(0.5f)

                c.drawRect(textX, sy, width.toFloat(), sy + dp(0.6f), wsSep)
            }
        }
    }

    c.restore()
}

private fun HomeView.wsFlingStep() {
    val sc = WS.scroller ?: return

    if (!widgetSheetOpen) return

    if (sc.computeScrollOffset()) {
        WS.scroll = sc.currY.toFloat().coerceIn(0f, WS.maxScroll)
        invalidate()

        postOnAnimation { wsFlingStep() }
    }
}

// Tocar fuera de la hoja o arrastrar su cabecera la cierra; la lista se desplaza
internal fun HomeView.handleWidgetSheetTouch(e: MotionEvent): Boolean {
    // Mientras se cierra no se atiende ningún toque: cancelar esa animación
    // dejaba la hoja a medias en pantalla
    if (widgetSheetClosing) return true

    val h = widgetSheetH()

    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            widgetSheetAnim?.cancel()
            WS.scroller?.forceFinished(true)

            wsDownY = e.y
            wsStartOffset = widgetSheetY
            wsDragging = false

            WS.lastY = e.y
            WS.scrolling = false
            WS.onList = widgetSheetY < 1f && e.y >= WS.listTop

            WS.tracker?.recycle()
            WS.tracker = VelocityTracker.obtain().also { it.addMovement(e) }
        }

        MotionEvent.ACTION_MOVE -> {
            WS.tracker?.addMovement(e)

            val dy = e.y - wsDownY

            if (WS.onList) {
                if (!WS.scrolling && Math.abs(dy) > touchSlop) {
                    WS.scrolling = true

                    // Al desplazar la lista el teclado se esconde
                    if (WS.edit != null) wsHideKeyboard()
                }

                if (WS.scrolling) {
                    WS.scroll = (WS.scroll - (e.y - WS.lastY)).coerceIn(0f, WS.maxScroll)
                    invalidate()
                }

                WS.lastY = e.y
            } else {
                if (Math.abs(dy) > touchSlop) wsDragging = true

                if (wsDragging && !widgetSheetClosing) {
                    // El campo de texto no acompaña a la hoja: se cierra la búsqueda
                    if (WS.searching) wsStopSearch()

                    widgetSheetY = (wsStartOffset + dy).coerceIn(0f, h)
                    invalidate()
                }
            }
        }

        MotionEvent.ACTION_UP -> {
            WS.tracker?.addMovement(e)

            if (WS.onList) {
                if (WS.scrolling) {
                    WS.tracker?.computeCurrentVelocity(1000)

                    val vy = WS.tracker?.yVelocity ?: 0f

                    val sc = OverScroller(act)

                    sc.fling(
                        0,
                        WS.scroll.toInt(),
                        0,
                        (-vy).toInt(),
                        0,
                        0,
                        0,
                        WS.maxScroll.toInt()
                    )

                    WS.scroller = sc
                    wsFlingStep()
                } else {
                    val rowH = dp(73f)
                    val idx = ((e.y - WS.listTop + WS.scroll) / rowH).toInt()

                    if (idx in WS.shown.indices && e.y < WS.listBottom) {
                        Toast.makeText(
                            act,
                            WS.shown[idx].label + ": widgets próximamente",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } else if (!wsDragging) {
                val sheetTop = widgetSheetTop() + widgetSheetY

                if (e.y < sheetTop) {
                    closeWidgetSheet()
                } else if (WS.searching && WS.xRect.contains(e.x, e.y)) {
                    wsStopSearch()
                } else if (!WS.searching && WS.pillRect.contains(e.x, e.y)) {
                    wsStartSearch()
                }
            } else if (widgetSheetY > h * 0.2f) {
                closeWidgetSheet()
            } else {
                animateWidgetSheet(0f, null)
            }

            WS.tracker?.recycle()
            WS.tracker = null
        }

        MotionEvent.ACTION_CANCEL -> {
            WS.tracker?.recycle()
            WS.tracker = null

            if (!widgetSheetClosing && !WS.onList) animateWidgetSheet(0f, null)
        }
    }

    return true
}
