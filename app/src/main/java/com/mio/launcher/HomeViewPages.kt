package com.mio.launcher

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import com.mio.launcher.ui.IconRenderer
import kotlin.math.min

// Desplazamiento horizontal del dock: se va con la última página y, en la
// página de Widgets, sale por la derecha. Es el mismo que usa drawHome; los
// "−" del modo edición deben moverse con él.
internal fun HomeView.dockShift(): Float =
    min(
        0f,
        ((store.pages.size - 1) - currentPage) * width + pageOffset
    ) + todayDockShift()

internal fun HomeView.drawHome(canvas: Canvas) {
    val libIndex = store.pages.size

    // Si se quitaron widgets, la página de Widgets no puede quedarse más abajo
    if (currentPage == TODAY_PAGE) todayClamp()

    // Con Liquid Glass las páginas se dibujan en un nodo para que el dock
    // pueda ver (y refractar) lo que tiene detrás.
    val glass = LiquidGlass.ready() && canvas.isHardwareAccelerated

    if (glass) {
        val node = LiquidGlass.pagesNode
            ?: RenderNode("glassPages").also { LiquidGlass.pagesNode = it }

        node.setPosition(0, 0, width, height)

        val rc = node.beginRecording()
        drawPagesLayer(rc, libIndex)
        node.endRecording()

        canvas.drawRenderNode(node)
    } else {
        drawPagesLayer(canvas, libIndex)
    }

    // El dock y la pill se mueven junto con la última página y salen con ella
    // En la página de Widgets no hay dock ni barra Search: salen por la derecha
    val shift = min(
        0f,
        ((libIndex - 1) - currentPage) * width + pageOffset
    ) + todayDockShift()

    if (shift > -width && shift < width) {
        canvas.save()
        canvas.translate(shift, 0f)

        drawPill(canvas)

        if (!(glass && drawLiquidDock(canvas, shift))) {
            drawDock(canvas)
        }

        canvas.restore()
    }

    drawFolderTarget(canvas)
    // El elemento arrastrado se dibuja en AppDragOverlayView, por encima de
    // HomeView, los widgets y las decoraciones de la capa superior.
}

internal fun HomeView.drawPagesLayer(canvas: Canvas, libIndex: Int) {
    for (p in (currentPage - 1)..(currentPage + 1)) {
        if (p < 0 || p > libIndex) continue

        val offX = (p - currentPage) * width + pageOffset

        if (offX <= -width || offX >= width) continue

        if (p == libIndex) {
            drawLibrary(canvas, offX)
        } else {
            drawPage(canvas, p, offX)
        }
    }

    // Barra de búsqueda fija encima de las categorías
    drawLibraryBar(canvas)
}

internal fun HomeView.fit(label: String, maxW: Float): String {
    if (labelPaint.measureText(label) <= maxW) {
        return label
    }

    var s = label

    while (
        s.isNotEmpty() &&
        labelPaint.measureText(s + "…") > maxW
    ) {
        s = s.dropLast(1)
    }

    return s + "…"
}

internal fun HomeView.drawPage(
    c: Canvas,
    p: Int,
    offX: Float
) {
    val cells = store.pages[p]

    for (i in 0 until perPage) {
        val slot = cells[i] ?: continue

        if (
            dragPkg != null &&
            !srcInDock &&
            srcPage == p &&
            srcIndex == i
        ) continue

        val col = i % cols
        val row = i / cols

        // Icono que se aparta para hacer sitio a un widget: se desliza
        val g = IconGlide.map[slot]

        val cx = offX + gridLeft + (col + 0.5f) * cellW + (g?.get(0) ?: 0f)

        val top = gridTop +
            row * cellH +
            (cellH - iconSize - dp(18f)) / 2f +
            (g?.get(1) ?: 0f)

        drawSlot(
            c,
            slot,
            cx - iconSize / 2f,
            top,
            iconSize,
            true
        )
    }
}

internal fun HomeView.drawSlot(
    c: Canvas,
    slot: String,
    left: Float,
    top: Float,
    size: Float,
    showLabel: Boolean
) {
    if (store.isFolderSlot(slot)) {
        drawFolderIcon(c, slot, left, top, size)

        if (showLabel) {
            val folder = store.getFolderFromSlot(slot)
            val name = folder?.name ?: "Carpeta"

            c.drawText(
                fit(name, cellW - dp(6f)),
                left + size / 2f,
                top + size + dp(17f),
                labelPaint
            )
        }
        return
    }

    val app = apps[slot] ?: return

    c.drawBitmap(
        app.icon,
        null,
        RectF(left, top, left + size, top + size),
        iconPaint
    )

    if (size >= iconSize * 0.8f) {
        drawBadge(c, slot, left, top)
    }

    if (showLabel) {
        val shown = app.shown ?: fit(
            app.label,
            cellW - dp(6f)
        ).also {
            app.shown = it
        }

        c.drawText(
            shown,
            left + size / 2f,
            top + size + dp(17f),
            labelPaint
        )
    }
}

// Icono cerrado de carpeta: cuadrícula 3x3

// Squircle: n=5 para iconos, n=9 (esquinas más cerradas) para el panel
internal fun HomeView.squirclePath(
    left: Float,
    top: Float,
    size: Float,
    n: Double = 5.0,
    stretchY: Float = 1f
): Path {
    if (sqBase == null || sqBaseSize != size || sqBaseN != n) {
        sqBase = IconRenderer.buildSquircle(size, n)
        sqBaseSize = size
        sqBaseN = n
    }

    sqMatrix.setScale(1f, stretchY)
    sqMatrix.postTranslate(left, top)

    sqTmp.reset()
    sqTmp.addPath(sqBase!!, sqMatrix)

    return sqTmp
}

internal fun HomeView.drawDragged(c: Canvas) {
    val slot = dragPkg ?: return

    c.save()

    c.scale(
        1.15f,
        1.15f,
        dragX,
        dragY
    )

    val left = dragX - iconSize / 2f
    val top = dragY - iconSize / 2f - dp(8f)

    if (store.isFolderSlot(slot)) {
        drawFolderIcon(
            c,
            slot,
            left,
            top,
            iconSize,
            false
        )
    } else {
        val app = apps[slot]

        if (app == null) {
            c.restore()
            return
        }

        iconPaint.alpha = 225

        c.drawBitmap(
            app.icon,
            left,
            top,
            iconPaint
        )

        iconPaint.alpha = 255
    }

    // El botón "−" pertenece al elemento: se dibuja en el mismo pase y con
    // la misma escala para que nunca quede detrás de widgets u otros overlays.
    if (editMode) {
        drawDraggedEditBadge(c, left, top, iconSize)
    }

    c.restore()
}

private fun HomeView.drawDraggedEditBadge(
    c: Canvas,
    left: Float,
    top: Float,
    size: Float
) {
    val r = size * 0.19f
    val cx = left + size * 0.04f
    val cy = top + size * 0.04f

    val glass = drawGlass(
        c,
        cx - r,
        cy - r,
        cx + r,
        cy + r,
        r,
        glassKey(GLASS_KEY_EDIT_BADGE)
    )

    if (!glass) {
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

    menu.badgeMinus.strokeWidth = dp(2.3f)
    menu.badgeMinus.color = 0xFFFFFFFF.toInt()

    val half = r * 0.46f
    c.drawLine(
        cx - half,
        cy,
        cx + half,
        cy,
        menu.badgeMinus
    )
}

// Eventos táctiles
