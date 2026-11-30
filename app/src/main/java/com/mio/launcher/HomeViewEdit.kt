
package com.mio.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.os.Build
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.VelocityTracker
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import kotlin.math.hypot

// Botón "−" de las apps en el modo de edición (Frosted Glass)

private fun badgeRadius(size: Float): Float = size * 0.135f

private fun badgeCx(left: Float, size: Float): Float = left + size * 0.04f

private fun badgeCy(top: Float, size: Float): Float = top + size * 0.04f

// Nodos reutilizables para el desenfoque de fondo de cada botón
private val badgeNodes = ArrayList<RenderNode>()
private var badgeNodeIdx = 0
private val badgeBlurPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
private val badgeBlurPath = Path()
private val badgeIconRect = RectF()

private fun HomeView.drawEditBadge(
    c: Canvas,
    left: Float,
    top: Float,
    size: Float,
    icon: Bitmap?
) {
    val r = badgeRadius(size)
    val cx = badgeCx(left, size)
    val cy = badgeCy(top, size)

    // Desenfoque de fondo: el icono que queda bajo el botón se ve borroso
    if (
        icon != null &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        c.isHardwareAccelerated
    ) {
        val big = r + dp(8f)
        val side = (big * 2f).toInt() + 1

        val node = if (badgeNodeIdx < badgeNodes.size) {
            badgeNodes[badgeNodeIdx]
        } else {
            RenderNode("badgeBlur").also { badgeNodes.add(it) }
        }

        badgeNodeIdx++

        val ox = cx - big
        val oy = cy - big

        node.setPosition(0, 0, side, side)
        node.setRenderEffect(
            RenderEffect.createBlurEffect(
                dp(4.5f),
                dp(4.5f),
                Shader.TileMode.CLAMP
            )
        )

        val rc = node.beginRecording()
        rc.translate(-ox, -oy)
        badgeIconRect.set(left, top, left + size, top + size)
        rc.drawBitmap(icon, null, badgeIconRect, badgeBlurPaint)
        node.endRecording()

        badgeBlurPath.reset()
        badgeBlurPath.addCircle(big, big, r, Path.Direction.CW)

        c.save()
        c.translate(ox, oy)
        c.clipPath(badgeBlurPath)
        c.drawRenderNode(node)
        c.restore()
    }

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

    menu.badgeRim.strokeWidth = dp(1.3f)

    c.drawCircle(cx, cy, r, menu.badgeFill)
    c.drawCircle(cx, cy, r, menu.badgeRim)

    // Símbolo de eliminación
    val half = r * 0.46f

    menu.badgeMinus.strokeWidth = dp(1.8f)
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
    badgeNodeIdx = 0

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

            drawEditBadge(c, left, top, iconSize, apps[pkg]?.icon)
        }
    }

    // Dock
    if (libProgress() > 0.01f) return

    for (i in store.dock.indices) {
        val pkg = store.dock[i] ?: continue

        if (store.isFolderSlot(pkg) || pkg == dragPkg) continue

        val left = dockLeft + (i + 0.5f) * dockPitch - dockIcon / 2f
        val top = dockRect.centerY() - dockIcon / 2f

        drawEditBadge(c, left, top, dockIcon, apps[pkg]?.icon)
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

// Píldora "Edit": misma medida y altura que "Done", en la esquina izquierda
internal fun HomeView.drawEditPill(c: Canvas) {
    val w = dp(72f)
    val h = dp(32f)

    val left = dp(20f)
    val top = topInset + dp(8f)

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
    color = 0xFFFFFFFF.toInt()
}

// Borde "glass": línea fina con degradado (brillo arriba, sombra suave abajo)
private val wsPillBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
}

// Reflejo interior sutil en la parte alta de la píldora
private val wsPillGloss = Paint(Paint.ANTI_ALIAS_FLAG)

private val wsPillPath = Path()

// Lista de apps con widgets
private val wsClipPath = Path()

// Geometría actual de la barra y de la "X" (para los toques)
private val wsPillRect = RectF()
private val wsXRect = RectF()
private var wsPrevSoftMode = 0

private val wsIconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

private val wsRowText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF000000.toInt()
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

private val wsSep = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    color = 0xFFD9D9DC.toInt()
}

// Opacidad de las píldoras Edit/Done: 1 con la hoja cerrada, 0 cuando sube
internal fun HomeView.editPillsAlpha(): Float {
    if (!widgetSheetOpen) return 1f

    val h = widgetSheetH()
    if (h <= 0f) return 1f

    return ((widgetSheetY / h - 0.55f) / 0.45f).coerceIn(0f, 1f)
}

private val wsPillShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF000000.toInt()
}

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
                if (!cancelled) onEnd()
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

    // Apps que ofrecen widgets, ordenadas por nombre
    wsFling?.cancel()
    wsScroll = 0f

    wsApps = try {
        val pkgs = android.appwidget.AppWidgetManager
            .getInstance(act)
            .installedProviders
            .map { it.provider.packageName }
            .toSet()

        apps.values
            .filter { it.pkg in pkgs }
            .sortedBy { it.label.lowercase() }
    } catch (e: Exception) {
        emptyList()
    }

    wsShown = wsApps
    wsSearchP = 0f

    animateWidgetSheet(0f, null)
}

internal fun HomeView.closeWidgetSheet() {
    if (!widgetSheetOpen || widgetSheetClosing) return

    if (wsSearchActive) endWidgetSearch(false)

    widgetSheetClosing = true

    animateWidgetSheet(widgetSheetH()) {
        widgetSheetOpen = false
        widgetSheetClosing = false
        invalidate()
    }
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

    // Lista de apps con widgets (se desliza por debajo de la barra de búsqueda)
    drawWidgetList(c, top, r)

    // Tirador
    val gw = dp(37f)
    val gh = dp(5f)
    val gy = top + dp(13f)

    emRect.set(width / 2f - gw / 2f, gy - gh / 2f, width / 2f + gw / 2f, gy + gh / 2f)
    c.drawRoundRect(emRect, gh / 2f, gh / 2f, wsGrabber)

    // Barra de búsqueda: al buscar se encoge a la izquierda y aparece la "X"
    val sp = wsSearchP
    val pl = width * 0.065f
    val pr = width - pl
    val pt = top + dp(33f)
    val ph = dp(44f)
    val gap = width * 0.028f
    val pillR = pr - sp * (ph + gap)

    wsPillRect.set(pl, pt, pillR, pt + ph)
    drawGlassCapsule(c, pl, pt, pillR, pt + ph)

    if (sp > 0.01f) {
        wsXRect.set(pr - ph, pt, pr, pt + ph)

        val layer = c.saveLayerAlpha(
            wsXRect.left - dp(30f),
            pt - dp(20f),
            pr + dp(30f),
            pt + ph + dp(30f),
            (sp.coerceIn(0f, 1f) * 255).toInt()
        )

        val s0 = 0.7f + 0.3f * sp
        c.scale(s0, s0, wsXRect.centerX(), wsXRect.centerY())

        drawGlassCapsule(c, pr - ph, pt, pr, pt + ph)

        // "X"
        val d = ph * 0.17f
        val cx = wsXRect.centerX()
        val cy = wsXRect.centerY()

        wsXPaint.strokeWidth = dp(2.2f)
        c.drawLine(cx - d, cy - d, cx + d, cy + d, wsXPaint)
        c.drawLine(cx - d, cy + d, cx + d, cy - d, wsXPaint)

        c.restoreToCount(layer)
    }

    // Lupa + "Search Widgets": centrados en la píldora; al buscar van a la izquierda
    wsText.textSize = dp(19f)

    val label = "Search Widgets"
    val iconW = dp(21f)
    val gapIT = dp(11f)
    val textW = wsText.measureText(label)

    val centerStart = (pl + pillR) / 2f - (iconW + gapIT + textW) / 2f
    val leftStart = pl + width * 0.084f - iconW / 2f
    val startX = centerStart + (leftStart - centerStart) * sp
    val cyT = pt + ph / 2f

    SfSymbols.draw(
        c,
        "magnifyingglass",
        startX + iconW / 2f,
        cyT,
        dp(21f),
        0xFF8E8E93.toInt(),
        255,
        0.05f
    )

    val typed = wsSearchEdit?.text?.isNotEmpty() == true

    if (!typed) {
        val fm = wsText.fontMetrics

        c.drawText(
            label,
            startX + iconW + gapIT,
            cyT - (fm.ascent + fm.descent) / 2f,
            wsText
        )
    }
}

private val wsXPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    color = 0xFF000000.toInt()
}

// Cápsula de cristal (sombra + cuerpo translúcido + reflejo + borde)
private fun HomeView.drawGlassCapsule(c: Canvas, l: Float, t: Float, r: Float, b: Float) {
    val ph = b - t
    val rad = ph / 2f

    // Sombra suave (con el interior recortado para que no se vea a través)
    wsPillPath.reset()
    wsPillPath.addRoundRect(l, t, r, b, rad, rad, Path.Direction.CW)

    c.save()
    c.clipPath(wsPillPath, android.graphics.Region.Op.DIFFERENCE)

    for (i in 1..8) {
        wsPillShadow.alpha = 7

        emRect.set(
            l - i * dp(1.1f),
            t + i * dp(1.5f),
            r + i * dp(1.1f),
            b + i * dp(1.5f)
        )

        c.drawRoundRect(emRect, rad + i * dp(1.1f), rad + i * dp(1.1f), wsPillShadow)
    }

    c.restore()

    // Cuerpo de cristal
    emRect.set(l, t, r, b)

    wsPill.shader = LinearGradient(
        0f, t, 0f, b,
        intArrayOf(0xB8FFFFFF.toInt(), 0x8CFFFFFF.toInt()),
        null,
        Shader.TileMode.CLAMP
    )
    c.drawRoundRect(emRect, rad, rad, wsPill)
    wsPill.shader = null

    // Reflejo interior
    val inset = dp(1f)
    emRect.set(l + inset, t + inset, r - inset, t + ph * 0.55f)

    wsPillGloss.shader = LinearGradient(
        0f, t, 0f, t + ph * 0.55f,
        intArrayOf(0x66FFFFFF, 0x00FFFFFF),
        null,
        Shader.TileMode.CLAMP
    )
    c.drawRoundRect(emRect, rad, rad, wsPillGloss)
    wsPillGloss.shader = null

    // Borde glass
    val bw = dp(1f)
    wsPillBorder.strokeWidth = bw
    wsPillBorder.shader = LinearGradient(
        0f, t, 0f, b,
        intArrayOf(0xFFFFFFFF.toInt(), 0x55FFFFFF, 0x1F000000, 0x33000000),
        floatArrayOf(0f, 0.35f, 0.8f, 1f),
        Shader.TileMode.CLAMP
    )
    emRect.set(l + bw / 2f, t + bw / 2f, r - bw / 2f, b - bw / 2f)
    c.drawRoundRect(emRect, rad - bw / 2f, rad - bw / 2f, wsPillBorder)
    wsPillBorder.shader = null
}

// ───────────── Búsqueda de widgets ─────────────

private fun HomeView.wsApplyFilter(q: String) {
    val query = q.trim()

    wsShown =
        if (query.isEmpty()) wsApps
        else wsApps.filter { it.label.contains(query, ignoreCase = true) }

    wsScroll = 0f
    invalidate()
}

private fun HomeView.hideWidgetKeyboard() {
    try {
        val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE)
            as InputMethodManager

        imm.hideSoftInputFromWindow(
            wsSearchEdit?.windowToken ?: windowToken,
            0
        )
    } catch (e: Throwable) {
    }
}

private fun HomeView.animateWidgetSearch(to: Float, onEnd: (() -> Unit)? = null) {
    wsSearchAnim?.cancel()

    val a = ValueAnimator.ofFloat(wsSearchP, to)

    a.duration = 300L
    a.interpolator = DecelerateInterpolator(1.8f)

    a.addUpdateListener {
        wsSearchP = it.animatedValue as Float
        wsSearchEdit?.alpha = wsSearchP.coerceIn(0f, 1f)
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

    wsSearchAnim = a
    a.start()
}

// Al tocar la barra: se encoge, aparece la "X" y se abre el teclado
internal fun HomeView.startWidgetSearch() {
    if (wsSearchActive || widgetSheetClosing) return

    val host = parent as? ViewGroup ?: return

    wsSearchActive = true

    wsPrevSoftMode = act.window.attributes.softInputMode
    act.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)

    val pl = width * 0.065f
    val pr = width - pl
    val ph = dp(44f)
    val gap = width * 0.028f
    val iconW = dp(21f)
    val gapIT = dp(11f)

    val textLeft = pl + width * 0.084f - iconW / 2f + iconW + gapIT
    val pillRFinal = pr - ph - gap
    val boxW = (pillRFinal - textLeft - dp(14f)).toInt()
    val boxTop = widgetSheetTop() + widgetSheetY + dp(33f)

    val edit = EditText(act).apply {
        background = null
        setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(19f))
        setTextColor(0xFF000000.toInt())
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setSingleLine(true)
        includeFontPadding = false
        setPadding(0, 0, 0, 0)
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        alpha = 0f

        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}

            override fun afterTextChanged(s: Editable?) {
                wsApplyFilter(s?.toString() ?: "")
            }
        })

        setOnEditorActionListener { _, _, _ ->
            hideWidgetKeyboard()
            true
        }
    }

    host.addView(
        edit,
        FrameLayout.LayoutParams(boxW, ph.toInt()).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = (x + textLeft).toInt()
            topMargin = (y + boxTop).toInt()
        }
    )

    wsSearchEdit = edit

    animateWidgetSearch(1f)

    edit.requestFocus()

    edit.post {
        try {
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE)
                as InputMethodManager

            imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        } catch (e: Throwable) {
        }
    }

    invalidate()
}

// Cierra el teclado y devuelve la barra a su tamaño anterior
internal fun HomeView.endWidgetSearch(animate: Boolean) {
    if (!wsSearchActive) return

    wsSearchActive = false

    hideWidgetKeyboard()

    val edit = wsSearchEdit
    wsSearchEdit = null

    if (edit != null) {
        edit.setText("")
        (edit.parent as? ViewGroup)?.removeView(edit)
    }

    try {
        act.window.setSoftInputMode(wsPrevSoftMode)
    } catch (e: Throwable) {
    }

    wsShown = wsApps
    wsScroll = 0f

    if (animate) {
        animateWidgetSearch(0f)
    } else {
        wsSearchAnim?.cancel()
        wsSearchP = 0f
    }

    invalidate()
}

// "X": borra lo escrito; si no hay nada, sale de la búsqueda
private fun HomeView.onWidgetSearchX() {
    val edit = wsSearchEdit

    if (edit != null && edit.text.isNotEmpty()) {
        edit.setText("")
    } else {
        endWidgetSearch(true)
    }
}

// Lista de apps con widgets, con el estilo de la hoja de iOS
private fun HomeView.drawWidgetList(c: Canvas, top: Float, r: Float) {
    val w = width.toFloat()

    val rowH = w * 0.179f
    val headerH = dp(33f) + dp(44f) + dp(14f)
    val listTop = top + headerH

    // Con el teclado abierto, la lista se puede desplazar hasta por encima de él
    val imeB = if (wsSearchActive) {
        ViewCompat.getRootWindowInsets(this)
            ?.getInsets(WindowInsetsCompat.Type.ime())
            ?.bottom ?: 0
    } else {
        0
    }

    val visibleH = height - (widgetSheetTop() + headerH) - imeB
    wsMaxScroll = maxOf(0f, wsShown.size * rowH - visibleH + dp(28f))
    wsScroll = wsScroll.coerceIn(0f, wsMaxScroll)

    if (wsShown.isEmpty()) return

    wsClipPath.reset()
    wsClipPath.addRoundRect(0f, top, w, height + r, r, r, Path.Direction.CW)

    c.save()
    c.clipPath(wsClipPath)

    val iconS = w * 0.118f
    val iconL = w * 0.066f
    val textX = w * 0.224f
    val maxTextW = w - textX - dp(18f)

    wsRowText.textSize = w * 0.04f
    wsSep.strokeWidth = maxOf(1f, dp(0.5f))

    val fm = wsRowText.fontMetrics
    val last = wsShown.size - 1

    for (i in wsShown.indices) {
        val y0 = listTop + i * rowH - wsScroll

        if (y0 + rowH < top || y0 > height) continue

        val app = wsShown[i]
        val cy = y0 + rowH / 2f

        emRect.set(iconL, cy - iconS / 2f, iconL + iconS, cy + iconS / 2f)
        c.drawBitmap(app.icon, null, emRect, wsIconPaint)

        var label = app.label
        val fit = wsRowText.breakText(label, true, maxTextW, null)

        if (fit < label.length) {
            label = label.substring(0, maxOf(0, fit - 1)).trimEnd() + "…"
        }

        c.drawText(
            label,
            textX,
            cy - (fm.ascent + fm.descent) / 2f,
            wsRowText
        )

        if (i < last) {
            val sy = y0 + rowH
            c.drawLine(textX, sy, w, sy, wsSep)
        }
    }

    c.restore()
}

private fun HomeView.endWidgetListScroll() {
    val vt = wsVelocity ?: return

    vt.computeCurrentVelocity(1000)
    val vy = vt.yVelocity

    vt.recycle()
    wsVelocity = null

    if (Math.abs(vy) < dp(200f)) return

    val start = wsScroll
    val target = (start - vy * 0.35f).coerceIn(0f, wsMaxScroll)

    if (target == start) return

    val a = ValueAnimator.ofFloat(start, target)

    a.duration = 450
    a.interpolator = DecelerateInterpolator()

    a.addUpdateListener {
        wsScroll = it.animatedValue as Float
        invalidate()
    }

    wsFling = a
    a.start()
}

private fun HomeView.releaseWidgetTracker() {
    wsVelocity?.recycle()
    wsVelocity = null
}

// Tocar fuera de la hoja la cierra; arrastrar la lista la desliza;
// arrastrar hacia abajo desde arriba del todo (o desde la barra) la cierra
internal fun HomeView.handleWidgetSheetTouch(e: MotionEvent): Boolean {
    val h = widgetSheetH()

    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            widgetSheetAnim?.cancel()
            wsFling?.cancel()

            releaseWidgetTracker()
            wsVelocity = VelocityTracker.obtain().also { it.addMovement(e) }

            wsDownY = e.y
            wsLastY = e.y
            wsStartOffset = widgetSheetY
            wsDragging = false
            wsMode = 0
        }

        MotionEvent.ACTION_MOVE -> {
            wsVelocity?.addMovement(e)

            val dy = e.y - wsDownY

            if (wsMode == 0 && Math.abs(dy) > touchSlop) {
                wsDragging = true

                val headerBottom =
                    widgetSheetTop() + widgetSheetY + dp(33f) + dp(44f) + dp(14f)

                wsMode = when {
                    wsSearchActive -> 1
                    wsDownY < headerBottom || (dy > 0f && wsScroll <= 0f) -> 2
                    else -> 1
                }

                wsLastY = e.y
            }

            when (wsMode) {
                1 -> {
                    val d = e.y - wsLastY
                    wsLastY = e.y

                    wsScroll = (wsScroll - d).coerceIn(0f, wsMaxScroll)
                    invalidate()
                }

                2 -> if (!widgetSheetClosing) {
                    widgetSheetY = (wsStartOffset + dy).coerceIn(0f, h)
                    invalidate()
                }
            }
        }

        MotionEvent.ACTION_UP -> {
            if (widgetSheetClosing) {
                releaseWidgetTracker()
                return true
            }

            when {
                !wsDragging -> {
                    releaseWidgetTracker()

                    when {
                        wsSearchActive && wsXRect.contains(e.x, e.y) ->
                            onWidgetSearchX()

                        !wsSearchActive && wsPillRect.contains(e.x, e.y) ->
                            startWidgetSearch()

                        wsDownY < widgetSheetTop() + widgetSheetY ->
                            if (wsSearchActive) endWidgetSearch(true)
                            else closeWidgetSheet()
                    }
                }

                wsMode == 1 -> endWidgetListScroll()

                else -> {
                    releaseWidgetTracker()

                    if (widgetSheetY > h * 0.2f) {
                        closeWidgetSheet()
                    } else {
                        animateWidgetSheet(0f, null)
                    }
                }
            }
        }

        MotionEvent.ACTION_CANCEL -> {
            releaseWidgetTracker()

            if (!widgetSheetClosing && wsMode != 1) {
                animateWidgetSheet(0f, null)
            }
        }
    }

    return true
}
