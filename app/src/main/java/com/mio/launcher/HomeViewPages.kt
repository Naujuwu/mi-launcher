package com.mio.launcher

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.SystemClock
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

        // Mientras se graba, las superficies de cristal que se dibujan dentro
        // de las páginas no pueden leer la propia escena
        LiquidGlass.recording = true

        val rc = node.beginRecording()

        try {
            drawPagesLayer(rc, libIndex)
        } finally {
            LiquidGlass.recording = false
            node.endRecording()
        }

        canvas.drawRenderNode(node)

        // Escena válida en este fotograma: el cristal de encima la refracta
        LiquidGlass.sceneStamp = drawingTime

        // La barra de la biblioteca va fuera del nodo para ver las tarjetas
        drawLibraryBar(canvas)
    } else {
        drawPagesLayer(canvas, libIndex)
        drawLibraryBar(canvas)
    }

    // El dock y la pill se mueven junto con la última página y salen con ella
    // En la página de Widgets no hay dock ni barra Search: salen por la derecha
    val shift = dockShift()

    if (shift > -width && shift < width) {
        canvas.save()
        canvas.translate(shift, 0f)

        drawPill(canvas)

        slotMotion = true

        if (!(glass && drawLiquidDock(canvas, shift))) {
            drawDock(canvas)
        }

        slotMotion = false

        canvas.restore()
    }

    drawFolderTarget(canvas)
    drawDragged(canvas)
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

    // La barra de búsqueda de la biblioteca se dibuja en drawHome, encima
    // de las páginas (así su cristal puede ver las tarjetas)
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

    // Solo los iconos del inicio y del dock oscilan y aterrizan
    slotMotion = true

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

        val cx = offX + gridLeft + (col + 0.5f) * cellW

        val top = gridTop +
            row * cellH +
            (cellH - iconSize - dp(18f)) / 2f

        drawSlot(
            c,
            slot,
            cx - iconSize / 2f,
            top,
            iconSize,
            true
        )
    }

    slotMotion = false
}

// Dock y pill de Search tal como están en pantalla, para que el cristal que
// se dibuja encima (menús, Customize...) los vea, los desenfoque y los
// refracte. l/t/r/b = zona de la escena que se graba (coordenadas del inicio).
internal fun HomeView.drawDockPillScene(
    rc: Canvas,
    l: Float,
    t: Float,
    r: Float,
    b: Float
) {
    val shift = dockShift()

    if (shift <= -width || shift >= width) return

    val dockHit = dockRect.right + shift > l &&
        dockRect.left + shift < r &&
        dockRect.bottom > t &&
        dockRect.top < b

    val pillHit = pillRect.right + shift > l &&
        pillRect.left + shift < r &&
        pillRect.bottom > t &&
        pillRect.top < b

    if (!dockHit && !pillHit) return

    // Dentro de la escena no se dibuja cristal con escena (evita bucles)
    val wasRecording = LiquidGlass.recording

    LiquidGlass.recording = true

    val saved = rc.save()

    rc.translate(shift, 0f)

    try {
        if (pillHit) drawPill(rc)

        if (dockHit) {
            slotMotion = true

            if (!drawLiquidDock(rc, shift)) drawDock(rc)

            slotMotion = false
        }
    } finally {
        slotMotion = false
        rc.restoreToCount(saved)
        LiquidGlass.recording = wasRecording
    }
}

// true mientras se dibujan las páginas del inicio y el dock (no menús,
// biblioteca ni miniaturas de Editar páginas)
private var slotMotion = false

// true mientras se dibujan los iconos de la búsqueda: sin contador de avisos
internal var slotNoBadge = false

internal fun HomeView.drawSlot(
    c: Canvas,
    slot: String,
    left: Float,
    top: Float,
    size: Float,
    showLabel: Boolean
) {
    if (!slotMotion) {
        drawSlotContent(c, slot, left, top, size, showLabel)
        return
    }

    // Motion Engine: oscilación en edición y aterrizaje al volver de una app.
    // Solo transforma el canvas: no recalcula sombras ni bitmaps.
    val land = landingScaleFor(slot)
    val angle = if (editMode) {
        Motion.wiggle(slot, SystemClock.uptimeMillis())
    } else {
        0f
    }

    if (land == 1f && angle == 0f) {
        drawSlotContent(c, slot, left, top, size, showLabel)
        return
    }

    val cx = left + size / 2f
    val cy = top + size / 2f

    c.save()
    c.rotate(angle, cx, cy)
    c.scale(land, land, cx, cy)

    drawSlotContent(c, slot, left, top, size, showLabel)

    c.restore()
}

private fun HomeView.drawSlotContent(
    c: Canvas,
    slot: String,
    left: Float,
    top: Float,
    size: Float,
    showLabel: Boolean
) {
    if (store.isFolderSlot(slot)) {
        drawFolderIcon(c, slot, left, top, size)

        if (showLabel && labelAlphaInt() > 0) {
            val folder = store.getFolderFromSlot(slot)
            val name = folder?.name ?: "Carpeta"

            labelPaint.alpha = labelAlphaInt()

            // Nombre de carpeta: siempre al mismo tamaño; si no cabe, se
            // recorta con "…" (como en iOS), sin encoger la letra
            val maxW = cellW + dp(6f)

            c.drawText(
                fit(name, maxW),
                left + size / 2f,
                top + size + dp(17f),
                labelPaint
            )

            labelPaint.alpha = 255
        }
        return
    }

    val app = apps[slot] ?: return

    // Sombra de apoyo: el icono flota sobre el fondo, como en iOS
    IosDepth.drawIconShadow(c, left, top, size, iconPaint.alpha / 255f)

    // Clear: cuadro de cristal bajo el dibujo blanco
    if (clearIcons) drawClearTile(c, left, top, size, iconPaint.alpha / 255f)

    if (clearIcons) {
        ClearStyle.drawGlyph(
            c, app.icon, RectF(left, top, left + size, top + size), iconPaint
        )
    } else {
        c.drawBitmap(
            app.icon,
            null,
            RectF(left, top, left + size, top + size),
            iconPaint
        )
    }

    // Descargando o actualizándose: velo y círculo de progreso
    drawInstallOverlay(c, slot, left, top, size)

    if (!slotNoBadge && size >= iconSize * 0.8f) {
        drawBadge(c, slot, left, top, limited = true)
    }

    if (showLabel && labelAlphaInt() > 0) {
        val shown = app.shown ?: fit(
            appName(slot),
            cellW - dp(6f)
        ).also {
            app.shown = it
        }

        labelPaint.alpha = labelAlphaInt()

        c.drawText(
            shown,
            left + size / 2f,
            top + size + dp(17f),
            labelPaint
        )

        labelPaint.alpha = 255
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

    // La carpeta se agranda cambiando su tamaño y posición, no la escala del
    // canvas: así el cristal sigue alineado con el fondo
    if (store.isFolderSlot(slot)) {
        val k = 1.15f

        // Refracta lo que va pasando por debajo, no solo el wallpaper
        GlassDraw.dragging = true

        try {
            drawFolderIcon(
                c,
                slot,
                dragX - iconSize * k / 2f,
                dragY + k * (-iconSize / 2f - dp(8f)),
                iconSize * k
            )
        } finally {
            GlassDraw.dragging = false
        }

        return
    }

    // Icono Clear: igual que la carpeta, crece por tamaño (sin escalar el
    // canvas) para que el cristal quede alineado con lo que hay debajo
    val clearApp = if (clearIcons) apps[slot] else null

    if (clearApp != null) {
        val sz = iconSize * 1.15f
        val l = dragX - sz / 2f
        val t = dragY + 1.15f * (-iconSize / 2f - dp(8f))
        val path = squirclePath(l, t, sz)

        GlassDraw.dragging = true

        val glass = try {
            drawGlass(
                c, l, t, l + sz, t + sz, sz * 0.24f,
                GLASS_KEY_CUSTOMIZE_CLEAR, GLASS_WALLPAPER, 0, path
            )
        } finally {
            GlassDraw.dragging = false
        }

        iconPaint.alpha = 225

        ClearStyle.drawTile(c, path, l, t, sz, sz, glass, 0.9f)

        ClearStyle.drawGlyph(
            c, clearApp.icon, RectF(l, t, l + sz, t + sz), iconPaint
        )

        iconPaint.alpha = 255

        return
    }

    c.save()

    c.scale(
        1.15f,
        1.15f,
        dragX,
        dragY
    )

    run {
        val app = apps[slot]

        if (app == null) {
            // Sin esto el canvas se quedaba escalado y los "−" de edición
            // (dibujados después) salían agrandados y desplazados
            c.restore()
            return
        }

        iconPaint.alpha = 225

        if (clearIcons) {
            // Clear: al arrastrar se conserva el cuadro de cristal con su
            // borde (antes solo quedaba el dibujo blanco)
            val sz = iconSize.toFloat()
            val l = dragX - sz / 2f
            val t = dragY - sz / 2f - dp(8f)

            ClearStyle.drawTile(
                c, squirclePath(l, t, sz), l, t, sz, sz, false, 0.9f
            )

            ClearStyle.drawGlyph(
                c, app.icon, RectF(l, t, l + sz, t + sz), iconPaint
            )
        } else {
            c.drawBitmap(
                app.icon,
                dragX - iconSize / 2f,
                dragY - iconSize / 2f - dp(8f),
                iconPaint
            )
        }

        iconPaint.alpha = 255
    }

    c.restore()
}

// Eventos táctiles
