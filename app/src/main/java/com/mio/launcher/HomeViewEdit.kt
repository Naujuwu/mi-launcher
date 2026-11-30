
package com.mio.launcher

import android.animation.ValueAnimator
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

    animateWidgetSheet(0f, null)
}

internal fun HomeView.closeWidgetSheet() {
    if (!widgetSheetOpen || widgetSheetClosing) return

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

    // Tirador
    val gw = dp(37f)
    val gh = dp(5f)
    val gy = top + dp(13f)

    emRect.set(width / 2f - gw / 2f, gy - gh / 2f, width / 2f + gw / 2f, gy + gh / 2f)
    c.drawRoundRect(emRect, gh / 2f, gh / 2f, wsGrabber)

    // Barra de búsqueda
    val pl = width * 0.065f
    val pr = width - pl
    val pt = top + dp(33f)
    val ph = dp(44f)

    // Sombra suave debajo de la píldora
    for (i in 1..8) {
        wsPillShadow.alpha = 7

        emRect.set(
            pl - i * dp(1.1f),
            pt + i * dp(1.5f),
            pr + i * dp(1.1f),
            pt + ph + i * dp(1.5f)
        )

        c.drawRoundRect(emRect, ph / 2f + i * dp(1.1f), ph / 2f + i * dp(1.1f), wsPillShadow)
    }

    emRect.set(pl, pt, pr, pt + ph)
    c.drawRoundRect(emRect, ph / 2f, ph / 2f, wsPill)

    // Borde exterior fino (para que se vea sobre el fondo claro)
    wsHair.strokeWidth = dp(0.6f)

    wsRect.set(emRect)
    wsRect.inset(dp(0.3f), dp(0.3f))
    c.drawRoundRect(wsRect, ph / 2f, ph / 2f, wsHair)

    // Filo de luz: fuerte arriba y suave abajo
    wsEdge.strokeWidth = dp(1.1f)

    wsEdge.shader = LinearGradient(
        0f,
        pt,
        0f,
        pt + ph,
        0xFFFFFFFF.toInt(),
        0x33FFFFFF,
        Shader.TileMode.CLAMP
    )

    wsRect.set(emRect)
    wsRect.inset(dp(0.85f), dp(0.85f))
    c.drawRoundRect(wsRect, ph / 2f, ph / 2f, wsEdge)

    wsEdge.shader = null

    // Lupa + "Search Widgets", centrados en la píldora
    wsText.textSize = dp(19f)

    val label = "Search Widgets"
    val iconW = dp(21f)
    val gap = dp(11f)
    val textW = wsText.measureText(label)

    val startX = (pl + pr) / 2f - (iconW + gap + textW) / 2f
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

    val fm = wsText.fontMetrics

    c.drawText(
        label,
        startX + iconW + gap,
        cy - (fm.ascent + fm.descent) / 2f,
        wsText
    )
}

// Tocar fuera de la hoja o arrastrarla hacia abajo la cierra
internal fun HomeView.handleWidgetSheetTouch(e: MotionEvent): Boolean {
    // Mientras se cierra no se atiende ningún toque: cancelar esa animación
    // dejaba la hoja a medias en pantalla
    if (widgetSheetClosing) return true

    val h = widgetSheetH()

    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            widgetSheetAnim?.cancel()

            wsDownY = e.y
            wsStartOffset = widgetSheetY
            wsDragging = false
        }

        MotionEvent.ACTION_MOVE -> {
            val dy = e.y - wsDownY

            if (Math.abs(dy) > touchSlop) wsDragging = true

            if (wsDragging && !widgetSheetClosing) {
                widgetSheetY = (wsStartOffset + dy).coerceIn(0f, h)
                invalidate()
            }
        }

        MotionEvent.ACTION_UP -> {
            if (widgetSheetClosing) return true

            if (!wsDragging) {
                if (wsDownY < widgetSheetTop() + widgetSheetY) {
                    closeWidgetSheet()
                }
            } else if (widgetSheetY > h * 0.2f) {
                closeWidgetSheet()
            } else {
                animateWidgetSheet(0f, null)
            }
        }

        MotionEvent.ACTION_CANCEL -> {
            if (!widgetSheetClosing) animateWidgetSheet(0f, null)
        }
    }

    return true
}
