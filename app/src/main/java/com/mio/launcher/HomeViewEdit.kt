
package com.mio.launcher

import android.animation.ValueAnimator
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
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
import android.view.ViewConfiguration
import android.widget.Toast
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.hypot
import kotlin.math.abs

// Botón "−" de las apps en el modo de edición (Frosted Glass)

private fun badgeRadius(size: Float): Float = size * 0.19f

private fun badgeCx(left: Float, size: Float): Float = left + size * 0.04f

private fun badgeCy(top: Float, size: Float): Float = top + size * 0.04f

internal fun HomeView.drawEditBadge(
    c: Canvas,
    left: Float,
    top: Float,
    size: Float,
    ox: Float = 0f
) {
    val r = badgeRadius(size)
    val cx = badgeCx(left, size)
    val cy = badgeCy(top, size)

    // Cristal líquido; si no hay, el cristal plano de siempre
    val glass = drawGlass(
        c, cx - r, cy - r, cx + r, cy + r, r,
        glassKey(GLASS_KEY_EDIT_BADGE), ox = ox
    )

    if (!glass) drawEditBadgeFlat(c, cx, cy, r)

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

private fun HomeView.drawEditBadgeFlat(
    c: Canvas,
    cx: Float,
    cy: Float,
    r: Float
) {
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

            if (store.isWidgetSlot(pkg) || pkg == dragPkg) continue

            val left = gridLeft + ((i % cols) + 0.5f) * cellW -
                iconSize / 2f + offX

            val top = gridTop + (i / cols) * cellH +
                (cellH - iconSize - dp(18f)) / 2f

            drawEditBadge(c, left, top, iconSize)
        }
    }

    // Dock (sale de la pantalla junto con la página de Widgets)
    if (libProgress() > 0.01f) return

    val dockDx = dockShift()

    if (dockDx <= -width || dockDx >= width) return

    c.save()
    c.translate(dockDx, 0f)

    for (i in store.dock.indices) {
        val pkg = store.dock[i] ?: continue

        if (pkg == dragPkg) continue

        val left = dockLeft + (i + 0.5f) * dockPitch - dockIcon / 2f
        val top = dockRect.centerY() - dockIcon / 2f

        drawEditBadge(c, left, top, dockIcon, dockDx)
    }

    c.restore()
}

// Toque sobre el "−" de una app dentro de la carpeta abierta (modo edición)
internal fun HomeView.folderBadgeTap(
    x: Float,
    y: Float,
    folder: com.mio.launcher.models.AppFolder
): Boolean {
    val cellW = folderPanel.width() * 0.30f
    val icon = folderIconSize()
    val slack = dp(8f)

    for (i in 0 until 9) {
        val index = folderPage * 9 + i

        if (index >= folder.apps.size) break

        val pkg = folder.apps[index]

        if (!apps.containsKey(pkg)) continue

        val cx = folderPanel.left + folderPanel.width() * 0.20f +
            (i % 3) * cellW

        val left = cx - icon / 2f
        val top = folderGridTop() + (i / 3) * folderCellH()

        val d = hypot(
            x - badgeCx(left, icon),
            y - badgeCy(top, icon)
        )

        if (d <= badgeRadius(icon) + slack) {
            openRemoveAlert(pkg, true)

            return true
        }
    }

    return false
}

// Toque sobre el nombre de una app o carpeta en modo edición: abre el
// diálogo para cambiarlo
internal fun HomeView.editLabelTap(x: Float, y: Float): Boolean {
    if (libOnPage()) return false

    val page = store.pages.getOrNull(currentPage) ?: return false
    val idx = gridCellAt(x, y)

    if (idx < 0) return false

    val slot = page.getOrNull(idx) ?: return false

    if (store.isWidgetSlot(slot)) return false

    val yy = y + pageScrollY(currentPage)

    val iconTop = gridTop + (idx / cols) * cellH +
        (cellH - iconSize - dp(18f)) / 2f

    val labelTop = iconTop + iconSize
    val labelBottom = labelTop + dp(28f)

    if (yy < labelTop || yy > labelBottom) return false

    if (store.isFolderSlot(slot)) {
        val id = store.folderIdFromSlot(slot) ?: return false

        showRenameFolderDialog(id)

        return true
    }

    if (!apps.containsKey(slot)) return false

    showRenameAppDialog(slot)

    return true
}

// Toque sobre un "−": abre el diálogo de Remove App
internal fun HomeView.editBadgeTap(x: Float, y: Float): Boolean {
    if (libOnPage()) return false

    val slack = dp(8f)

    val page = store.pages.getOrNull(currentPage)

    if (page != null) {
        for (i in page.indices) {
            val pkg = page[i] ?: continue

            if (store.isWidgetSlot(pkg)) continue

            val left = gridLeft + ((i % cols) + 0.5f) * cellW - iconSize / 2f

            val top = gridTop + (i / cols) * cellH +
                (cellH - iconSize - dp(18f)) / 2f

            val d = hypot(
                x - badgeCx(left, iconSize),
                y - badgeCy(top, iconSize)
            )

            if (d <= badgeRadius(iconSize) + slack) {
                if (store.isFolderSlot(pkg)) {
                    openFolderRemoveAlert(pkg)
                } else {
                    openRemoveAlert(pkg, true)
                }

                return true
            }
        }
    }

    // El dock se desplaza (última página / página de Widgets): el toque se
    // pasa a sus coordenadas
    val dockDx = dockShift()

    if (dockDx <= -width || dockDx >= width) return false

    for (i in store.dock.indices) {
        val pkg = store.dock[i] ?: continue

        val left = dockLeft + (i + 0.5f) * dockPitch - dockIcon / 2f
        val top = dockRect.centerY() - dockIcon / 2f

        val d = hypot(
            x - dockDx - badgeCx(left, dockIcon),
            y - badgeCy(top, dockIcon)
        )

        if (d <= badgeRadius(dockIcon) + slack) {
            if (store.isFolderSlot(pkg)) {
                openFolderRemoveAlert(pkg)
            } else {
                openRemoveAlert(pkg, true)
            }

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
    if (!editControlsTop.isNaN()) return editControlsTop

    val iconTop = gridTop + (cellH - iconSize - dp(18f)) / 2f
    val clear = iconTop - dp(16f)
    val top = Math.max(dp(6f), clear / 2f - dp(16f))

    // Se calcula una sola vez al entrar en edición. Edit y Done comparten
    // esta coordenada fija hasta que se abandona el modo de edición.
    editControlsTop = top
    return top
}

// La barra de estado se oculta mientras se edita y vuelve al salir
internal fun HomeView.syncStatusBar() {
    // También se oculta mientras está abierta la pantalla Edit Stack
    val want = editMode || StackEditState.open

    if (want == statusHidden) return

    statusHidden = want

    val hide = want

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

// Separación de las píldoras Edit y Done respecto al borde de la pantalla.
// Más alto = más hacia el centro
internal const val EDIT_PILL_MARGIN_DP = 32f

// Color de los iconos de las píldoras (label: negro en claro, blanco en oscuro)
internal fun HomeView.pillGlyph(): Int = ios.label

// Tamaño (lado mayor, en dp) de cada icono de las píldoras. drawFit escala
// cada símbolo a este lado, así el pincel y el check se ven del mismo tamaño
internal const val EDIT_PILL_BRUSH_BOX = 16f
internal const val EDIT_PILL_CHECK_BOX = 13f

// Medida única de TODAS las píldoras (Edit, Done, Cancel...): la de los
// botones Cancel / Done de la pantalla de fondo de pantalla
internal fun HomeView.pillBtnW(): Float = width * 0.171f

internal fun HomeView.pillBtnH(): Float = width * 0.0695f

// Tamaño del texto dentro de las píldoras
internal fun HomeView.pillBtnText(): Float = width * 0.034f

// Píldora "Edit" (pincel): misma medida y altura que "Done", a la izquierda
internal fun HomeView.drawEditPill(c: Canvas) {
    val w = pillBtnW()
    val h = pillBtnH()

    val left = dp(EDIT_PILL_MARGIN_DP)
    val top = editPillTop()

    editPillRect.set(left, top, left + w, top + h)

    // Mientras el menú está abierto, la propia píldora se transforma en él
    if (editMenuProgress > 0.001f) return

    if (!drawGlassSurface(c, editPillRect, h / 2f)) {
        c.drawRoundRect(editPillRect, h / 2f, h / 2f, menu.panelFill)
        c.drawRoundRect(editPillRect, h / 2f, h / 2f, menu.panelBorder)
    }

    SfSymbols.drawFit(
        c,
        "paintbrush.fill",
        editPillRect.centerX(),
        editPillRect.centerY(),
        dp(EDIT_PILL_BRUSH_BOX),
        pillGlyph()
    )
}

private val emBox = RectF()

private fun HomeView.animateEditMenu(to: Float) {
    editMenuAnim?.cancel()

    val a = ValueAnimator.ofFloat(editMenuProgress, to)

    Motion.standard(a, entering = to > 0f)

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
        ios.menuGlassA,
        ios.menuGlassB,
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

    // Colores de los iconos según el modo claro / oscuro
    emStroke.color = ios.label
    emFill.color = ios.label

    // El "+" del icono de widget es el hueco: del color del panel
    emWhite.color = if (ios.dark) 0xFF2C2C2E.toInt() else 0xFFFFFFFF.toInt()

    // La píldora crece hasta ser el menú
    emBox.set(
        pill.left,
        pill.top,
        pill.right + (editMenuRect.right - pill.right) * p,
        pill.bottom + (editMenuRect.bottom - pill.bottom) * p
    )

    val rad = pill.height() / 2f + (dp(28f) - pill.height() / 2f) * p

    val gl = drawGlassSurface(c, emBox, rad)

    if (!gl) {
        c.drawRoundRect(emBox, rad, rad, menu.panelFill)
    }

    // Con cristal, un velo permite leer el texto del menú
    emGlass.alpha = (
        (if (gl) GLASS_VEIL_ALPHA else 255) * kotlin.math.min(1f, p * 2.5f)
        ).toInt()
    c.drawRoundRect(emBox, rad, rad, emGlass)

    if (!gl) {
        c.drawRoundRect(emBox, rad, rad, menu.panelBorder)
    }

    val fm = menu.text.fontMetrics

    // El icono del pincel se desvanece al empezar a crecer
    val labelAlpha = 1f - p * 3f

    if (labelAlpha > 0f) {
        SfSymbols.drawFit(
            c,
            "paintbrush.fill",
            pill.centerX(),
            pill.centerY(),
            dp(EDIT_PILL_BRUSH_BOX),
            pillGlyph(),
            (255 * labelAlpha).toInt()
        )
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
            EM_WALLPAPER -> openWallpaperEdit()

            EM_ADD_WIDGET -> {
                // El "+" normal añade el widget suelto, no a una pila
                StackEditState.addTarget = -1
                openWidgetSheet()
            }

            EM_PAGES -> openPagesEdit()

            EM_CUSTOMIZE -> openCustomize()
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
    typeface = SfFont.regular()
}

internal fun HomeView.widgetSheetTop(): Float = height * 0.14f

internal fun HomeView.widgetSheetH(): Float = height - widgetSheetTop()

private fun HomeView.animateWidgetSheet(to: Float, onEnd: (() -> Unit)?) {
    widgetSheetAnim?.cancel()

    val a = ValueAnimator.ofFloat(widgetSheetY, to)

    // Abrir: spring sin rebote; cerrar: salida estándar
    if (to == 0f) {
        Motion.spring(a, widgetSheetY, to)
    } else {
        Motion.standard(a, entering = false)
    }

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

    wsResetDetail()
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
    val label: String,   // nombre que ve el usuario (personalizado si lo cambió)
    val icon: Bitmap,
    val orig: String = label   // nombre original de la app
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

    // Ventana de detalle de una app (widgets, descripción y "Add Widget")
    var detailApp: WidgetApp? = null
    var infos: List<WInfo> = emptyList()
    var pagePos = 0f
    var detailOpen = false
    var detailClosing = false
    var detailY = 1e9f
    var detailAnim: ValueAnimator? = null
    var pageAnim: ValueAnimator? = null
    var dDownX = 0f
    var dDownY = 0f
    var dMode = 0
    var dStartPos = 0f
    var dStartY = 0f
    var dTracker: VelocityTracker? = null
    val closeRect = RectF()
    val addRect = RectF()

    var listTop = 0f
    var listBottom = 0f
}

private fun wsLerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private val wsRowText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF000000.toInt()
    typeface = SfFont.medium()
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

            // Respeta el nombre personalizado (modo edición)
            list.add(WidgetApp(pkg, appName(pkg), listIcon(pkg, a.icon), a.label))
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
            .filter {
                it.label.lowercase().contains(q) || it.orig.lowercase().contains(q)
            }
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

    Motion.quick(a)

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
        typeface = SfFont.regular()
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
    if (WS.detailOpen) {
        wsCloseDetail()
    } else if (WS.searching) {
        wsStopSearch()
    } else {
        closeWidgetSheet()
    }
}

// Píldora de cristal blanca (barra y botón "X")
private fun HomeView.wsGlass(
    c: Canvas,
    l: Float,
    t: Float,
    r: Float,
    b: Float,
    key: Int
) {
    val ph = b - t

    // Cristal líquido sobre la hoja blanca: lo que hay debajo es el color de
    // la hoja, no el inicio
    if (drawGlass(c, l, t, r, b, ph / 2f, key, GLASS_FULL, 0xFFF8F8F9.toInt())) {
        return
    }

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
        wsGlass(c, WS.xRect.left, pt, WS.xRect.right, pt + ph, GLASS_KEY_WS_X)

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
    wsGlass(c, pl, pt, pr, pt + ph, GLASS_KEY_WS_BAR)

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

    // Ventana de detalle encima de la búsqueda
    drawWidgetDetail(c)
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
                wsEllipsize(app.label, wsRowText, width - textX - dp(20f)),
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

    if (WS.detailOpen) return handleDetailTouch(e)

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
                        wsOpenDetail(WS.shown[idx])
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


// ───────────── Ventana de detalle de una app ─────────────

private class WInfo(
    val label: String,
    val desc: String,
    val preview: Drawable?,
    val cw: Int,
    val ch: Int,
    val provider: AppWidgetProviderInfo? = null
)

private val wsTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF000000.toInt()
    textAlign = Paint.Align.CENTER
    typeface = SfFont.bold()
}

private val wsDesc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFFAEAEB2.toInt()
    textAlign = Paint.Align.CENTER
    typeface = SfFont.regular()
}

private val wsName = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF000000.toInt()
    typeface = SfFont.medium()
}

private val wsStrip = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFFD9D9DB.toInt()
}

// Color de marca de cada app (se calcula una vez desde su icono y se guarda)
private val wsBrandCache = HashMap<String, Int>()

private const val WS_DEFAULT_BRAND = 0xFF007AFF.toInt()

private fun wsBrandColor(pkg: String, icon: Bitmap): Int {
    wsBrandCache[pkg]?.let { return it }

    var color = WS_DEFAULT_BRAND

    try {
        val sz = 24
        val small = Bitmap.createScaledBitmap(icon, sz, sz, true)
        val px = IntArray(sz * sz)

        small.getPixels(px, 0, sz, 0, 0, sz, sz)

        if (small !== icon) small.recycle()

        val hsv = FloatArray(3)

        var sr = 0.0
        var sg = 0.0
        var sb = 0.0
        var sw = 0.0

        for (p in px) {
            if (Color.alpha(p) < 200) continue

            Color.colorToHSV(p, hsv)

            // Se ignoran blancos, grises y negros: solo cuenta lo colorido
            if (hsv[1] < 0.35f || hsv[2] < 0.30f) continue

            val w = (hsv[1] * hsv[1] * hsv[2]).toDouble()

            sr += Color.red(p) * w
            sg += Color.green(p) * w
            sb += Color.blue(p) * w
            sw += w
        }

        if (sw > 0.5) {
            color = Color.rgb(
                (sr / sw).toInt().coerceIn(0, 255),
                (sg / sw).toInt().coerceIn(0, 255),
                (sb / sw).toInt().coerceIn(0, 255)
            )

            // Se afina para que el botón se vea vivo y no apagado
            Color.colorToHSV(color, hsv)
            hsv[1] = hsv[1].coerceIn(0.55f, 1f)
            hsv[2] = hsv[2].coerceIn(0.62f, 1f)
            color = Color.HSVToColor(hsv)
        }
    } catch (_: Throwable) {
        color = WS_DEFAULT_BRAND
    }

    wsBrandCache[pkg] = color

    return color
}

// Colores claros (amarillo, verde limón...) llevan texto negro, como Notes en iOS
private fun wsBrandIsLight(color: Int): Boolean {
    val l = 0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)
    return l > 165.0
}

private val wsGreen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF34C759.toInt()
}

private val wsGreenEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    color = 0x55FFFFFF
}

private val wsAddText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFFFFFFFF.toInt()
    typeface = SfFont.regular()
}

private val wsWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFFFFFFFF.toInt()
}

private val wsPlus = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    color = 0xFF34C759.toInt()
}

private val wsDot = Paint(Paint.ANTI_ALIAS_FLAG)

private val wsCard = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFFE3E3E8.toInt()
}

private val wsCardShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF000000.toInt()
}

private val wsCardRect = RectF()
private val wsCardPath = Path()

// Widgets que ofrece una app (nombre, descripción y vista previa)
private fun HomeView.wsLoadInfos(app: WidgetApp): List<WInfo> {
    val out = ArrayList<WInfo>()

    try {
        val pm = act.packageManager

        val providers = AppWidgetManager.getInstance(act)
            .getInstalledProvidersForPackage(app.pkg, null)

        for (info in providers) {
            var label = try {
                info.loadLabel(pm)?.toString() ?: app.label
            } catch (e: Throwable) {
                app.label
            }

            // Si el widget se llama igual que la app, usa el nombre personalizado
            if (label.equals(app.orig, ignoreCase = true)) label = app.label

            var desc = ""

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    desc = info.loadDescription(act)?.toString() ?: ""
                } catch (e: Throwable) {
                }
            }

            val preview = try {
                info.loadPreviewImage(act, 0)
            } catch (e: Throwable) {
                null
            }

            var cw = ((info.minWidth / resources.displayMetrics.density + 30f) / 70f).toInt()
            var ch = ((info.minHeight / resources.displayMetrics.density + 30f) / 70f).toInt()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (info.targetCellWidth > 0) cw = info.targetCellWidth
                if (info.targetCellHeight > 0) ch = info.targetCellHeight
            }

            out.add(
                WInfo(
                    label,
                    desc,
                    preview,
                    // Tamaños como en iOS: 2x2, 4x2 y 4x4
                    if (cw <= 2) 2 else 4,
                    if (ch <= 2) 2 else 4,
                    info
                )
            )
        }
    } catch (e: Throwable) {
        // Sin acceso: se muestra una tarjeta genérica
    }

    if (out.isEmpty()) out.add(WInfo(app.label, "", null, 2, 2))

    return out
}

private fun HomeView.wsAnimateDetail(to: Float, onEnd: (() -> Unit)?) {
    WS.detailAnim?.cancel()

    val a = ValueAnimator.ofFloat(WS.detailY, to)

    if (to == 0f) {
        Motion.spring(a, WS.detailY, to)
    } else {
        Motion.standard(a, entering = false)
    }

    a.addUpdateListener {
        WS.detailY = it.animatedValue as Float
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
                } else if (WS.detailClosing) {
                    onEnd()
                }
            }
        })
    }

    WS.detailAnim = a
    a.start()
}

private fun HomeView.wsOpenDetail(app: WidgetApp) {
    if (WS.detailOpen) return

    WS.detailApp = app
    WS.infos = wsLoadInfos(app)
    WS.pagePos = 0f

    WS.detailClosing = false
    WS.detailOpen = true
    WS.detailY = widgetSheetH()

    // El campo de búsqueda queda oculto mientras se ve el detalle
    if (WS.edit != null) {
        wsHideKeyboard()
        WS.edit?.visibility = android.view.View.INVISIBLE
    }

    wsAnimateDetail(0f, null)
}

// Vuelve a la lista de "Search Widgets"
private fun HomeView.wsCloseDetail() {
    if (!WS.detailOpen || WS.detailClosing) return

    WS.detailClosing = true

    wsAnimateDetail(widgetSheetH()) {
        WS.detailOpen = false
        WS.detailClosing = false
        WS.detailY = 1e9f
        WS.edit?.visibility = android.view.View.VISIBLE
        invalidate()
    }
}

private fun HomeView.wsResetDetail() {
    WS.detailAnim?.cancel()
    WS.pageAnim?.cancel()

    WS.detailOpen = false
    WS.detailClosing = false
    WS.detailY = 1e9f
}

// Recorta con "…" si el texto no cabe en el ancho dado
private fun wsEllipsize(text: String, paint: Paint, maxW: Float): String {
    if (maxW <= 0f || paint.measureText(text) <= maxW) return text

    val n = paint.breakText(text, true, maxW - paint.measureText("…"), null)

    return text.substring(0, n.coerceAtLeast(0)).trimEnd() + "…"
}

// Separación entre widgets al deslizar: las tarjetas ya no se pegan
private fun HomeView.wsPageW(): Float = width * 0.92f

private fun wsWrap(text: String, paint: Paint, maxW: Float): List<String> {
    val lines = ArrayList<String>()
    var cur = ""

    for (word in text.split(" ")) {
        val test = if (cur.isEmpty()) word else "$cur $word"

        if (paint.measureText(test) <= maxW || cur.isEmpty()) {
            cur = test
        } else {
            lines.add(cur)
            cur = word
        }
    }

    if (cur.isNotEmpty()) lines.add(cur)

    return lines.take(3)
}

private fun HomeView.wsDrawPreview(
    c: Canvas,
    info: WInfo,
    app: WidgetApp,
    cx: Float,
    cy: Float,
    scale: Float,
    alpha: Float
) {
    val unit = dp(88f)

    var w = info.cw * unit
    var h = info.ch * unit

    val k = Math.min(
        1f,
        Math.min(width * 0.76f / w, widgetSheetH() * 0.34f / h)
    )

    w *= k * scale
    h *= k * scale

    val rad = dp(26f) * k * scale

    wsCardRect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)

    val layer = c.saveLayerAlpha(
        wsCardRect.left - dp(60f),
        wsCardRect.top - dp(40f),
        wsCardRect.right + dp(60f),
        wsCardRect.bottom + dp(90f),
        (255 * alpha).toInt()
    )

    val d = info.preview

    if (d != null) {
        // Vista previa real del widget, sin deformarla
        val iw = d.intrinsicWidth
        val ih = d.intrinsicHeight

        var l = wsCardRect.left
        var t = wsCardRect.top
        var r = wsCardRect.right
        var b = wsCardRect.bottom

        if (iw > 0 && ih > 0) {
            val fit = Math.min(w / iw, h / ih)
            val dw = iw * fit
            val dh = ih * fit

            l = cx - dw / 2f
            r = cx + dw / 2f
            t = cy - dh / 2f
            b = cy + dh / 2f
        }

        wsCardPath.reset()
        wsCardPath.addRoundRect(l, t, r, b, rad, rad, Path.Direction.CW)

        c.save()
        c.clipPath(wsCardPath)
        d.setBounds(l.toInt(), t.toInt(), r.toInt(), b.toInt())
        d.draw(c)
        c.restore()
    } else {
        // Sin vista previa: tarjeta con el icono de la app
        for (i in 1..10) {
            wsCardShadow.alpha = 6

            wsGlassRect.set(
                wsCardRect.left - i * dp(1.8f),
                wsCardRect.top + i * dp(2.6f),
                wsCardRect.right + i * dp(1.8f),
                wsCardRect.bottom + i * dp(2.6f)
            )

            c.drawRoundRect(wsGlassRect, rad + i * dp(1.8f), rad + i * dp(1.8f), wsCardShadow)
        }

        c.drawRoundRect(wsCardRect, rad, rad, wsCard)

        val isz = Math.min(w, h) * 0.42f

        wsIconRect.set(cx - isz / 2f, cy - isz / 2f, cx + isz / 2f, cy + isz / 2f)
        c.drawBitmap(app.icon, null, wsIconRect, wsBmp)
    }

    c.restoreToCount(layer)
}

internal fun HomeView.drawWidgetDetail(c: Canvas) {
    val app = WS.detailApp ?: return

    val hh = widgetSheetH()
    val dy = WS.detailY

    if (!WS.detailOpen && dy >= hh - 1f) return

    val e = (1f - dy / hh).coerceIn(0f, 1f)
    val sheetTop = widgetSheetTop()
    val r = width * 0.085f

    // La hoja de búsqueda asoma detrás, un poco más arriba
    val stripTop = sheetTop - dp(10f) * e

    c.save()
    c.clipRect(0f, 0f, width.toFloat(), sheetTop + dp(1f))

    emBox.set(dp(24f), stripTop, width - dp(24f), stripTop + r * 3f)
    c.drawRoundRect(emBox, r * 0.9f, r * 0.9f, wsStrip)

    c.restore()

    // Hoja de detalle
    val top = sheetTop + dy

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

    // Cabecera: icono y nombre de la app
    val isz = dp(30.5f)
    val ix = dp(21.5f)
    val iy = top + dp(21.5f)

    wsIconRect.set(ix, iy, ix + isz, iy + isz)
    c.drawBitmap(app.icon, null, wsIconRect, wsBmp)

    wsName.textSize = dp(18f)

    val nfm = wsName.fontMetrics

    c.drawText(
        wsEllipsize(app.label, wsName, width - (ix + isz + dp(9f)) - dp(70f)),
        ix + isz + dp(9f),
        iy + isz / 2f - (nfm.ascent + nfm.descent) / 2f,
        wsName
    )

    // "X" de la esquina
    val xcx = width - dp(33f)
    val xcy = top + dp(32f)
    val xh = dp(8.5f)

    WS.closeRect.set(xcx - dp(26f), xcy - dp(26f), xcx + dp(26f), xcy + dp(26f))

    wsXPaint.strokeWidth = dp(2.4f)

    c.drawLine(xcx - xh, xcy - xh, xcx + xh, xcy + xh, wsXPaint)
    c.drawLine(xcx - xh, xcy + xh, xcx + xh, xcy - xh, wsXPaint)

    // Widgets (se desliza de uno a otro), con su título y descripción
    val n = WS.infos.size
    val pageW = wsPageW()
    val cyP = top + hh * 0.515f

    wsTitle.textSize = dp(30f)
    wsDesc.textSize = dp(17.5f)

    for (i in 0 until n) {
        val d = i - WS.pagePos
        val ad = Math.abs(d)

        if (ad > 1.6f) continue

        val info = WS.infos[i]

        wsDrawPreview(
            c,
            info,
            app,
            width / 2f + d * pageW,
            cyP,
            1f - 0.1f * Math.min(1f, ad),
            (1f - ad * 0.9f).coerceIn(0f, 1f)
        )

        val ta = (1f - ad * 1.5f).coerceIn(0f, 1f)

        if (ta > 0.02f) {
            wsTitle.alpha = (255 * ta).toInt()
            wsDesc.alpha = (255 * ta).toInt()

            // El título se reduce hasta caber; si aun así no cabe, termina en "…"
            val maxTitleW = width - dp(48f)
            var tSize = dp(30f)

            wsTitle.textSize = tSize

            while (tSize > dp(21f) && wsTitle.measureText(info.label) > maxTitleW) {
                tSize -= dp(1f)
                wsTitle.textSize = tSize
            }

            val titleText = wsEllipsize(info.label, wsTitle, maxTitleW)

            val tfm = wsTitle.fontMetrics

            c.drawText(
                titleText,
                width / 2f,
                top + dp(113f) - (tfm.ascent + tfm.descent) / 2f,
                wsTitle
            )

            val lines = wsWrap(info.desc, wsDesc, width - dp(52f))
            val dfm = wsDesc.fontMetrics

            for (li in lines.indices) {
                c.drawText(
                    lines[li],
                    width / 2f,
                    top + dp(145f) + li * dp(23f) - (dfm.ascent + dfm.descent) / 2f,
                    wsDesc
                )
            }

            wsTitle.alpha = 255
            wsDesc.alpha = 255
        }
    }

    // Puntos de página
    if (n > 1) {
        val dotY = height - dp(129f) + dy
        val cur = Math.round(WS.pagePos)

        for (i in 0 until n) {
            wsDot.color = if (i == cur) 0xFF000000.toInt() else 0xFF8E8E93.toInt()

            c.drawCircle(
                width / 2f + (i - (n - 1) / 2f) * dp(18f),
                dotY,
                dp(3.8f),
                wsDot
            )
        }
    }

    // Botón "Add Widget" con el color de la app
    val bl = width * 0.06f
    val br = width - bl
    val bcy = height - dp(85f) + dy
    val bh = dp(50f)

    WS.addRect.set(bl, bcy - bh / 2f, br, bcy + bh / 2f)

    val brand = wsBrandColor(app.pkg, app.icon)
    val light = wsBrandIsLight(brand)
    val onBrand = if (light) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()

    wsGreen.color = brand
    wsAddText.color = onBrand
    wsWhite.color = onBrand
    wsPlus.color = brand

    c.drawRoundRect(WS.addRect, bh / 2f, bh / 2f, wsGreen)

    wsGreenEdge.strokeWidth = dp(1f)

    wsGlassRect.set(
        WS.addRect.left + dp(0.5f),
        WS.addRect.top + dp(0.5f),
        WS.addRect.right - dp(0.5f),
        WS.addRect.bottom - dp(0.5f)
    )

    c.drawRoundRect(wsGlassRect, bh / 2f, bh / 2f, wsGreenEdge)

    wsAddText.textSize = dp(20f)

    val label = "Add Widget"
    val circ = dp(17f)
    val gap = dp(10f)
    val total = circ + gap + wsAddText.measureText(label)

    val sx = (bl + br) / 2f - total / 2f
    val ccx = sx + circ / 2f

    c.drawCircle(ccx, bcy, circ / 2f, wsWhite)

    wsPlus.strokeWidth = dp(2f)

    val ph = dp(4.5f)

    c.drawLine(ccx - ph, bcy, ccx + ph, bcy, wsPlus)
    c.drawLine(ccx, bcy - ph, ccx, bcy + ph, wsPlus)

    val afm = wsAddText.fontMetrics

    c.drawText(
        label,
        sx + circ + gap,
        bcy - (afm.ascent + afm.descent) / 2f,
        wsAddText
    )
}

// Deslizar de lado cambia de widget; deslizar hacia abajo o la "X" vuelven
// a la lista de "Search Widgets"
private fun HomeView.handleDetailTouch(e: MotionEvent): Boolean {
    if (WS.detailClosing) return true

    val hh = widgetSheetH()
    val n = WS.infos.size
    val pageW = wsPageW()

    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            WS.detailAnim?.cancel()
            WS.pageAnim?.cancel()

            WS.dDownX = e.x
            WS.dDownY = e.y
            WS.dMode = 0
            WS.dStartPos = WS.pagePos
            WS.dStartY = WS.detailY

            WS.dTracker?.recycle()
            WS.dTracker = VelocityTracker.obtain().also { it.addMovement(e) }
        }

        MotionEvent.ACTION_MOVE -> {
            WS.dTracker?.addMovement(e)

            val dx = e.x - WS.dDownX
            val dy = e.y - WS.dDownY

            if (WS.dMode == 0 &&
                (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)
            ) {
                WS.dMode = if (Math.abs(dx) > Math.abs(dy)) 1 else 2
            }

            if (WS.dMode == 1 && n > 1) {
                WS.pagePos = (WS.dStartPos - dx / pageW).coerceIn(0f, (n - 1).toFloat())
                invalidate()
            } else if (WS.dMode == 2) {
                WS.detailY = (WS.dStartY + dy).coerceIn(0f, hh)
                invalidate()
            }
        }

        MotionEvent.ACTION_UP -> {
            WS.dTracker?.addMovement(e)
            WS.dTracker?.computeCurrentVelocity(1000)

            val vx = WS.dTracker?.xVelocity ?: 0f
            val vy = WS.dTracker?.yVelocity ?: 0f

            when (WS.dMode) {
                0 -> {
                    val sheetTop = widgetSheetTop() + WS.detailY

                    if (WS.closeRect.contains(e.x, e.y) || e.y < sheetTop) {
                        wsCloseDetail()
                    } else if (WS.addRect.contains(e.x, e.y)) {
                        val pick = WS.infos.getOrNull(
                            Math.round(WS.pagePos).coerceIn(0, Math.max(0, n - 1))
                        )
                        val provider = pick?.provider

                        if (pick == null || provider == null) {
                            Toast.makeText(
                                act,
                                (WS.detailApp?.label ?: "") + ": widget no disponible",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            val cw = pick.cw
                            val ch = pick.ch

                            closeWidgetSheet()

                            // Lo coloca y dibuja HomeViewWidgets.kt
                            addWidgetFromPicker(provider, cw, ch)
                        }
                    }
                }

                1 -> {
                    val target = Math.round(WS.pagePos - vx / (pageW * 4f))
                        .coerceIn(0, Math.max(0, n - 1))

                    // Spring en píxeles que sigue la velocidad del dedo
                    val pw = pageW.coerceAtLeast(1f)
                    val fromPx = WS.pagePos * pw
                    val toPx = target * pw

                    val a = ValueAnimator.ofFloat(fromPx, toPx)
                    Motion.spring(a, fromPx, toPx, -vx)

                    a.addUpdateListener {
                        WS.pagePos = (it.animatedValue as Float) / pw
                        invalidate()
                    }

                    WS.pageAnim = a
                    a.start()
                }

                else -> {
                    if (WS.detailY > hh * 0.2f || vy > 1500f) {
                        wsCloseDetail()
                    } else {
                        wsAnimateDetail(0f, null)
                    }
                }
            }

            WS.dTracker?.recycle()
            WS.dTracker = null
        }

        MotionEvent.ACTION_CANCEL -> {
            WS.dTracker?.recycle()
            WS.dTracker = null

            if (WS.dMode == 2) wsAnimateDetail(0f, null)
        }
    }

    return true
}

// Toque sobre las pills de edición. Es un gesto propio, independiente de las
// casillas, carpetas o widgets que haya debajo: si el dedo baja sobre la pill,
// todo el gesto es de la pill hasta que se suelta
internal fun HomeView.handleEditPillTouch(e: MotionEvent): Boolean {
    fun hit(r: RectF, m: Float): Boolean =
        !r.isEmpty &&
            e.x >= r.left - m && e.x <= r.right + m &&
            e.y >= r.top - m && e.y <= r.bottom + m

    when (e.actionMasked) {

        MotionEvent.ACTION_DOWN -> {
            editPillTouch = 0

            if (!editMode || editMenuOpen) return false

            val m = dp(4f)

            editPillTouch = when {
                hit(editPillRect, m) -> 1
                hit(editDoneRect, m) -> 2
                else -> 0
            }

            if (editPillTouch == 0) return false

            editPillDownX = e.x
            editPillDownY = e.y

            ui.removeCallbacks(longPress)
            ui.removeCallbacks(editHold)

            mode = MODE_NONE

            return true
        }

        MotionEvent.ACTION_MOVE -> return editPillTouch != 0

        MotionEvent.ACTION_UP -> {
            val which = editPillTouch

            if (which == 0) return false

            editPillTouch = 0

            val rect = if (which == 1) editPillRect else editDoneRect
            val slop = ViewConfiguration.get(act).scaledTouchSlop * 2f

            val still = abs(e.x - editPillDownX) <= slop &&
                abs(e.y - editPillDownY) <= slop

            if (still && hit(rect, dp(12f)) && editMode) {
                if (which == 1) {
                    openEditMenu()
                } else {
                    editMode = false
                    invalidate()
                }
            }

            return true
        }

        MotionEvent.ACTION_CANCEL -> {
            val was = editPillTouch != 0

            editPillTouch = 0

            return was
        }
    }

    return false
}
