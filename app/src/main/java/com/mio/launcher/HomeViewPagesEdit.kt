package com.mio.launcher

import android.animation.ValueAnimator
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import java.util.IdentityHashMap
import kotlin.math.abs

// Estado de la vista "Editar páginas" (se abre con "Edit Pages" del menú de
// edición o manteniendo pulsados los puntos de página) y del gesto sobre la
// pill de puntos
internal class PagesEditState {
    var open = false

    // 0 = cerrada, 1 = abierta del todo
    var t = 0f
    var anim: ValueAnimator? = null

    var scroll = 0f
    var minScroll = 0f

    // Para volver a la misma página al cerrar
    var curCells: Array<String?>? = null
    var curIndex = 1
    var onToday = false
    var onLib = false

    // Gesto sobre la pill de puntos
    var pillGesture = false
    var pillPress = false
    var pillDownX = 0f
    var pillDownY = 0f
    var pillLongPress: Runnable? = null

    // Toques dentro de la vista
    var pressKind = 0 // 1 = Done, 2 = check de una página
    var pressIdx = -1
    var pressCard = -1
    var dragged = false
    var downX = 0f
    var downY = 0f
    var lastY = 0f

    // Reordenar páginas arrastrando una tarjeta
    var dragging = false
    var dragFrom = -1
    var dragTo = -1
    var dragX = 0f
    var dragY = 0f
    var grabDx = 0f
    var grabDy = 0f
    var hold: Runnable? = null

    // Posición animada de cada tarjeta (por página)
    val pos = IdentityHashMap<Array<String?>, FloatArray>()

    val doneRect = RectF()

    // Por posición en la lista completa de páginas
    val checkRects = ArrayList<RectF>()
    val cardRects = ArrayList<RectF>()
}

private val peCardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
}

private val peCardRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    color = Color.WHITE
}

private val peWidgetFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = Color.WHITE
}

private val peShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0x40000000
}

private val peDonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF000000.toInt()
    textAlign = Paint.Align.CENTER
}

private val peTmp = RectF()
private val peClip = Path()

// ── Apertura y cierre ──

internal fun HomeView.openPagesEdit() {
    val pe = pagesEdit

    if (pe.open) return

    if (menu.open) closeAppMenu()

    pageAnimator?.cancel()
    pageOffset = 0f

    pe.open = true
    pe.scroll = 0f
    pe.dragging = false

    // El gesto de la pill de puntos (mantener pulsado) termina aquí: si
    // quedara marcado como activo, se tragaría el siguiente MOVE/UP del
    // inicio y un icono arrastrado se quedaba flotando sin soltarse
    pe.pillGesture = false
    pe.pillPress = false
    pe.pillLongPress?.let { ui.removeCallbacks(it) }
    pe.pos.clear()
    pe.curIndex = currentPage
    pe.curCells = store.pages.getOrNull(currentPage)
    pe.onToday = currentPage == 0
    pe.onLib = currentPage >= store.pages.size

    ui.removeCallbacks(hideDots)

    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

    animatePagesEdit(1f)
}

internal fun HomeView.closePagesEdit() {
    val pe = pagesEdit

    if (!pe.open) return

    pe.open = false
    pe.dragging = false
    pe.pillGesture = false
    pe.pillPress = false

    pe.hold?.let { ui.removeCallbacks(it) }

    // Vuelve a la página en la que estabas (los índices pudieron cambiar
    // al ocultar, mostrar o reordenar páginas)
    currentPage = when {
        pe.onToday -> 0

        pe.onLib -> store.pages.size

        else -> {
            val cur = pe.curCells
            val idx = store.pages.indexOfFirst { it === cur }

            if (idx >= 1) {
                idx
            } else {
                pe.curIndex.coerceIn(1, store.pages.size - 1)
            }
        }
    }

    pageOffset = 0f
    pe.curCells = null

    store.save()

    if (!editMode) scheduleHideDots()

    animatePagesEdit(0f)
}

private fun HomeView.animatePagesEdit(target: Float) {
    val pe = pagesEdit

    pe.anim?.cancel()

    val a = ValueAnimator.ofFloat(pe.t, target)

    // Entrar: 280 ms; salir: 220 ms, con la curva común
    Motion.standard(a, entering = target > 0f)

    a.addUpdateListener {
        pe.t = it.animatedValue as Float
        invalidate()
    }

    pe.anim = a
    a.start()
}

// ── Dibujo ──

internal fun HomeView.drawPagesEdit(c: Canvas, t: Float) {
    val pe = pagesEdit
    val full = store.fullIconPages()
    val n = full.size

    val w = width.toFloat()

    // Medidas tomadas de la pantalla "Editar páginas" de iOS (1185 px)
    val cardW = w * 0.35f
    val cardH = cardW * 1.72f
    val colGap = w * 0.0895f
    val circleD = w * 0.0886f
    val gapC = w * 0.03f
    val rowGap = w * 0.075f
    val rowH = cardH + gapC + circleD

    val rows = (n + 1) / 2
    val content = rows * rowH + (rows - 1) * rowGap

    val doneH = pillBtnH()
    val topLimit = editPillTop() + doneH + dp(24f)
    val avail = height - topLimit - dp(40f)

    // Con muchas páginas, arrastrar cerca del borde desplaza la vista
    if (pe.dragging && content > avail) {
        val edge = dp(90f)

        if (pe.dragY < topLimit + edge) {
            pe.scroll += dp(8f)
        } else if (pe.dragY > height - edge) {
            pe.scroll -= dp(8f)
        }

        invalidate()
    }

    val y0: Float

    if (content <= avail) {
        pe.minScroll = 0f
        pe.scroll = 0f
        y0 = maxOf(topLimit, (height - content) / 2f)
    } else {
        pe.minScroll = avail - content
        pe.scroll = pe.scroll.coerceIn(pe.minScroll, 0f)
        y0 = topLimit + pe.scroll
    }

    val left0 = (w - (2f * cardW + colGap)) / 2f
    val radius = cardW * 0.17f

    // Esquina de cada hueco de la cuadrícula
    fun slotLeft(k: Int): Float =
        if (n == 1) (w - cardW) / 2f else left0 + (k % 2) * (cardW + colGap)

    fun slotTop(k: Int): Float =
        y0 + (k / 2) * (rowH + rowGap)

    // Orden en pantalla: al arrastrar, la tarjeta cogida ocupa el hueco al
    // que se soltaría y las demás se apartan
    val order = ArrayList<Int>()

    for (i in 0 until n) order.add(i)

    if (pe.dragging && pe.dragFrom in 0 until n) {
        order.remove(pe.dragFrom)
        order.add(pe.dragTo.coerceIn(0, n - 1), pe.dragFrom)
    }

    // Hueco más cercano a la tarjeta que se arrastra
    if (pe.dragging) {
        val cx = pe.dragX - pe.grabDx + cardW / 2f
        val cy = pe.dragY - pe.grabDy + cardH / 2f

        var best = pe.dragTo
        var bestD = Float.MAX_VALUE

        for (k in 0 until n) {
            val dx = slotLeft(k) + cardW / 2f - cx
            val dy = slotTop(k) + cardH / 2f - cy
            val d = dx * dx + dy * dy

            if (d < bestD) {
                bestD = d
                best = k
            }
        }

        pe.dragTo = best
    }

    val layer = c.saveLayerAlpha(
        0f,
        0f,
        w,
        height.toFloat(),
        (255 * t).toInt().coerceIn(0, 255)
    )

    val s = 0.94f + 0.06f * t

    c.save()
    c.scale(s, s, w / 2f, height / 2f)

    pe.checkRects.clear()
    pe.cardRects.clear()

    for (i in 0 until n) {
        pe.checkRects.add(RectF())
        pe.cardRects.add(RectF())
    }

    var moving = false
    var dragCells: Array<String?>? = null
    var dragHidden = false

    for (k in 0 until n) {
        val fullIdx = order[k]
        val cells = full[fullIdx].first
        val hidden = full[fullIdx].second

        val tx = slotLeft(k)
        val ty = slotTop(k)

        // Hit-test por posición final (con la vista quieta, k == fullIdx)
        if (!pe.dragging) {
            pe.cardRects[fullIdx].set(tx, ty, tx + cardW, ty + cardH)

            val ccx = tx + cardW / 2f
            val ccy = ty + cardH + gapC + circleD / 2f

            pe.checkRects[fullIdx].set(
                ccx - circleD / 2f - dp(10f),
                ccy - circleD / 2f - dp(10f),
                ccx + circleD / 2f + dp(10f),
                ccy + circleD / 2f + dp(10f)
            )
        }

        if (pe.dragging && fullIdx == pe.dragFrom) {
            dragCells = cells
            dragHidden = hidden

            continue
        }

        // Las tarjetas se deslizan hasta su hueco
        val p = pe.pos.getOrPut(cells) { floatArrayOf(tx, ty) }

        p[0] += (tx - p[0]) * 0.35f
        p[1] += (ty - p[1]) * 0.35f

        if (abs(tx - p[0]) > 0.5f || abs(ty - p[1]) > 0.5f) {
            moving = true
        } else {
            p[0] = tx
            p[1] = ty
        }

        drawPageCard(c, cells, hidden, p[0], p[1], cardW, cardH, radius, circleD, gapC, !pe.dragging)
    }

    // Tarjeta arrastrada: sigue al dedo, un poco más grande y con sombra
    if (pe.dragging && dragCells != null) {
        val dl = pe.dragX - pe.grabDx
        val dt = pe.dragY - pe.grabDy

        pe.pos[dragCells] = floatArrayOf(dl, dt)

        val grow = 1.05f

        c.save()
        c.scale(grow, grow, dl + cardW / 2f, dt + cardH / 2f)

        peTmp.set(dl, dt + dp(6f), dl + cardW, dt + cardH + dp(6f))
        peShadow.maskFilter = BlurMaskFilter(
            dp(14f),
            BlurMaskFilter.Blur.NORMAL
        )
        c.drawRoundRect(peTmp, radius, radius, peShadow)

        drawPageCard(c, dragCells, dragHidden, dl, dt, cardW, cardH, radius, circleD, gapC, false)

        c.restore()
    }

    if (moving) invalidate()

    c.restore()

    // Botón Done: texto negro, como el resto de menús
    val dw = pillBtnW()
    val right = width - dp(EDIT_PILL_MARGIN_DP)
    val dTop = editPillTop()

    pe.doneRect.set(right - dw, dTop, right, dTop + doneH)

    if (!drawGlassSurface(c, pe.doneRect, doneH / 2f)) {
        c.drawRoundRect(pe.doneRect, doneH / 2f, doneH / 2f, menu.panelFill)
        c.drawRoundRect(pe.doneRect, doneH / 2f, doneH / 2f, menu.panelBorder)
    }

    peDonePaint.typeface = SfFont.bold()
    peDonePaint.textSize = pillBtnText()
    peDonePaint.color = pillGlyph()

    val fm = peDonePaint.fontMetrics

    c.drawText(
        "Done",
        pe.doneRect.centerX(),
        pe.doneRect.centerY() - (fm.ascent + fm.descent) / 2f,
        peDonePaint
    )

    c.restoreToCount(layer)
}

// Una tarjeta: cristal, miniatura de la página y check debajo
private fun HomeView.drawPageCard(
    c: Canvas,
    cells: Array<String?>,
    hidden: Boolean,
    left: Float,
    top: Float,
    cardW: Float,
    cardH: Float,
    radius: Float,
    circleD: Float,
    gapC: Float,
    showCheck: Boolean
) {
    peTmp.set(left, top, left + cardW, top + cardH)

    // Cristal líquido (las páginas ocultas siguen apagadas)
    val cardGlass = !hidden && drawGlass(
        c, left, top, left + cardW, top + cardH, radius,
        15, GLASS_WALLPAPER
    )

    if (!cardGlass) {
        peCardFill.color = if (hidden) 0x18FFFFFF else 0x47FFFFFF
        c.drawRoundRect(peTmp, radius, radius, peCardFill)

        peCardRim.strokeWidth = dp(1f)
        peCardRim.color = if (hidden) 0x40FFFFFF else 0x8CFFFFFF.toInt()
        c.drawRoundRect(peTmp, radius, radius, peCardRim)
    }

    drawPageThumbnail(
        c,
        cells,
        left,
        top,
        cardW,
        cardH,
        radius,
        if (hidden) 0.38f else 1f
    )

    if (!showCheck) return

    val ccx = left + cardW / 2f
    val ccy = top + cardH + gapC + circleD / 2f

    peTmp.set(
        ccx - circleD / 2f,
        ccy - circleD / 2f,
        ccx + circleD / 2f,
        ccy + circleD / 2f
    )

    val checkGlass = !hidden && drawGlass(
        c, peTmp.left, peTmp.top, peTmp.right, peTmp.bottom, circleD / 2f,
        16, GLASS_WALLPAPER
    )

    if (!checkGlass) {
        peCardFill.color = if (hidden) 0x1FFFFFFF else 0x66FFFFFF
        c.drawOval(peTmp, peCardFill)

        peCardRim.strokeWidth = dp(1f)
        peCardRim.color = if (hidden) 0x66FFFFFF else 0xB3FFFFFF.toInt()
        c.drawOval(peTmp, peCardRim)
    }

    if (!hidden) {
        SfSymbols.drawFit(
            c,
            "checkmark",
            ccx,
            ccy,
            circleD * 0.5f,
            Color.WHITE,
            255,
            0.09f
        )
    }
}

// Miniatura de una página: sus iconos, carpetas y widgets reales
private fun HomeView.drawPageThumbnail(
    c: Canvas,
    cells: Array<String?>,
    cardLeft: Float,
    cardTop: Float,
    cardW: Float,
    cardH: Float,
    radius: Float,
    alpha: Float
) {
    val padX = cardW * 0.057f
    val padTop = cardW * 0.11f

    // Los iconos de la miniatura miden lo mismo que en iOS (0,31 del ancho)
    val k = (cardW - 2f * padX) / width

    val layer = c.saveLayerAlpha(
        cardLeft,
        cardTop,
        cardLeft + cardW,
        cardTop + cardH,
        (255 * alpha).toInt().coerceIn(0, 255)
    )

    c.save()

    peTmp.set(cardLeft, cardTop, cardLeft + cardW, cardTop + cardH)

    peClip.reset()
    peClip.addRoundRect(peTmp, radius, radius, Path.Direction.CW)
    c.clipPath(peClip)

    c.translate(cardLeft + padX, cardTop + padTop - gridTop * k)
    c.scale(k, k)

    val padY = (cellH - iconSize - dp(18f)) / 2f

    // Widgets: una caja por cada widget (mínimo y máximo de sus casillas)
    val boxes = HashMap<String, IntArray>()

    for (i in cells.indices) {
        val slot = cells[i] ?: continue

        if (!store.isWidgetSlot(slot)) continue

        val col = i % cols
        val row = i / cols

        val b = boxes.getOrPut(slot) { intArrayOf(col, row, col, row) }

        if (col < b[0]) b[0] = col
        if (row < b[1]) b[1] = row
        if (col > b[2]) b[2] = col
        if (row > b[3]) b[3] = row
    }

    val widgets = HomeWidgetsRegistry.get(this)

    // Misma geometría que HomeWidgets.baseRect para páginas normales
    val base = cellH + iconSize
    val gap = base * 0.1235f
    val fullW = 2f * base + gap

    for ((slot, b) in boxes) {
        val id = store.widgetIdFromSlot(slot)
        val item = if (id != null) widgets?.items?.get(id) else null

        val cw = item?.cw ?: (b[2] - b[0] + 1)
        val ch = item?.ch ?: (b[3] - b[1] + 1)

        val wl = (width - fullW) / 2f + b[0] * (base + gap) / 2f
        val wt = gridTop + b[1] * cellH + padY
        val ww = if (cw >= 4) fullW else base
        val wh = (ch - 1) * cellH + iconSize

        if (id != null && widgets != null && item != null) {
            widgets.drawThumb(c, id, wl, wt, ww, wh)
        } else {
            peTmp.set(wl, wt, wl + ww, wt + wh)

            val r = iconSize * 0.5f

            peWidgetFill.alpha = 0xB8
            c.drawRoundRect(peTmp, r, r, peWidgetFill)
        }
    }

    for (i in cells.indices) {
        val slot = cells[i] ?: continue

        if (store.isWidgetSlot(slot)) continue

        val col = i % cols
        val row = i / cols

        val cx = gridLeft + (col + 0.5f) * cellW
        val top = gridTop + row * cellH + padY

        drawSlot(
            c,
            slot,
            cx - iconSize / 2f,
            top,
            iconSize,
            false
        )
    }

    c.restore()
    c.restoreToCount(layer)
}

// ── Toques dentro de la vista ──

internal fun HomeView.handlePagesEditTouch(e: MotionEvent): Boolean {
    val pe = pagesEdit

    when (e.actionMasked) {

        MotionEvent.ACTION_DOWN -> {
            pe.downX = e.x
            pe.downY = e.y
            pe.lastY = e.y
            pe.dragged = false
            pe.pressKind = 0
            pe.pressIdx = -1
            pe.pressCard = -1

            if (!pe.open) return true

            if (pe.doneRect.contains(e.x, e.y)) {
                pe.pressKind = 1
                return true
            }

            for (i in pe.checkRects.indices) {
                if (pe.checkRects[i].contains(e.x, e.y)) {
                    pe.pressKind = 2
                    pe.pressIdx = i
                    return true
                }
            }

            for (i in pe.cardRects.indices) {
                if (pe.cardRects[i].contains(e.x, e.y)) {
                    pe.pressCard = i
                    break
                }
            }

            // Mantener pulsada una tarjeta: se coge para reordenarla
            if (pe.pressCard >= 0) {
                val r = Runnable {
                    val idx = pe.pressCard

                    if (
                        pe.open &&
                        !pe.dragged &&
                        idx >= 0 &&
                        idx < pe.cardRects.size
                    ) {
                        val rect = pe.cardRects[idx]

                        pe.dragging = true
                        pe.dragFrom = idx
                        pe.dragTo = idx
                        pe.dragX = pe.downX
                        pe.dragY = pe.downY
                        pe.grabDx = pe.downX - rect.left
                        pe.grabDy = pe.downY - rect.top

                        performHapticFeedback(
                            HapticFeedbackConstants.LONG_PRESS
                        )

                        invalidate()
                    }
                }

                pe.hold = r

                ui.postDelayed(r, 280L)
            }
        }

        MotionEvent.ACTION_MOVE -> {
            if (pe.dragging) {
                pe.dragX = e.x
                pe.dragY = e.y

                invalidate()

                return true
            }

            // Tolerancia mayor que el slop normal: con un dedo ancho un toque
            // casi nunca es perfectamente quieto y se perdía el clic
            val tapSlop = touchSlop * 2f

            if (
                !pe.dragged &&
                (abs(e.y - pe.downY) > tapSlop ||
                    abs(e.x - pe.downX) > tapSlop)
            ) {
                pe.dragged = true
                pe.pressKind = 0
                pe.hold?.let { ui.removeCallbacks(it) }
            }

            if (pe.dragged && abs(e.y - pe.downY) > touchSlop) {
                pe.scroll = (pe.scroll + (e.y - pe.lastY))
                    .coerceIn(pe.minScroll, 0f)

                invalidate()
            }

            pe.lastY = e.y
        }

        MotionEvent.ACTION_UP -> {
            pe.hold?.let { ui.removeCallbacks(it) }

            if (pe.dragging) {
                val from = pe.dragFrom
                val to = pe.dragTo

                pe.dragging = false

                if (from >= 0 && to >= 0 && from != to) {
                    store.movePage(from, to)
                    store.save()

                    currentPage = currentPage.coerceIn(0, store.pages.size)
                }

                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

                invalidate()
            } else if (!pe.dragged && pe.open) {
                when {
                    pe.pressKind == 1 -> closePagesEdit()

                    pe.pressKind == 2 -> togglePageHidden(pe.pressIdx)

                    // Tocar una página: se abre al instante y te lleva a ella
                    pe.pressCard >= 0 -> openPageFromEdit(pe.pressCard)

                    // Tocar un espacio vacío: vuelve a donde estabas
                    else -> closePagesEdit()
                }
            }

            pe.pressKind = 0
            pe.pressCard = -1
        }

        MotionEvent.ACTION_CANCEL -> {
            pe.hold?.let { ui.removeCallbacks(it) }

            pe.dragging = false
            pe.pressKind = 0
            pe.pressCard = -1

            invalidate()
        }
    }

    return true
}

// Cierra la vista Editar páginas y va directamente a la página tocada
// (idx = posición en la lista completa). Una página oculta no se puede abrir
private fun HomeView.openPageFromEdit(idx: Int) {
    val pe = pagesEdit
    val item = store.fullIconPages().getOrNull(idx) ?: return

    if (item.second) {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        return
    }

    val target = store.pages.indexOfFirst { it === item.first }

    if (target < 1) return

    // closePagesEdit() aterriza en la página que haya en curCells
    pe.onToday = false
    pe.onLib = false
    pe.curCells = item.first
    pe.curIndex = target

    closePagesEdit()
}

private fun HomeView.togglePageHidden(idx: Int) {
    val full = store.fullIconPages()

    if (idx < 0 || idx >= full.size) return

    val hide = !full[idx].second

    // Siempre tiene que quedar al menos una página visible
    if (!store.setPageHidden(idx, hide)) {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        return
    }

    store.save()

    currentPage = currentPage.coerceIn(0, store.pages.size)

    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

    invalidate()
}

// ── Pill de puntos: tocar un punto va a esa página; mantener abre la vista ──

private fun HomeView.pillShiftNow(): Float {
    val libIndex = store.pages.size

    return minOf(
        0f,
        ((libIndex - 1) - currentPage) * width + pageOffset
    ) + todayDockShift()
}

internal fun HomeView.handlePillTouch(e: MotionEvent): Boolean {
    val pe = pagesEdit

    when (e.actionMasked) {

        MotionEvent.ACTION_DOWN -> {
            // Cada gesto empieza limpio: un estado viejo no puede tragarse
            // los eventos de un gesto que no es de la pill
            pe.pillGesture = false
            pe.pillPress = false

            if (
                pe.open ||
                dotsMix < 0.5f ||
                openFolderId != null ||
                menu.open ||
                abs(pillShiftNow()) > 1f
            ) {
                return false
            }

            val hit = RectF(pillRect)
            hit.inset(-dp(8f), -dp(8f))

            if (!hit.contains(e.x, e.y)) return false

            pageAnimator?.cancel()

            pe.pillGesture = true
            pe.pillPress = true
            pe.pillDownX = e.x
            pe.pillDownY = e.y

            ui.removeCallbacks(hideDots)

            val r = Runnable {
                if (pe.pillGesture && pe.pillPress) {
                    pe.pillPress = false
                    openPagesEdit()
                }
            }

            pe.pillLongPress = r

            ui.postDelayed(
                r,
                ViewConfiguration.getLongPressTimeout().toLong()
            )

            return true
        }

        MotionEvent.ACTION_MOVE -> {
            if (!pe.pillGesture) return false

            if (
                pe.pillPress &&
                (abs(e.x - pe.pillDownX) > touchSlop * 2f ||
                    abs(e.y - pe.pillDownY) > touchSlop * 2f)
            ) {
                pe.pillPress = false
                pe.pillLongPress?.let { ui.removeCallbacks(it) }

                if (!editMode) scheduleHideDots()
            }

            return true
        }

        MotionEvent.ACTION_UP -> {
            if (!pe.pillGesture) return false

            pe.pillLongPress?.let { ui.removeCallbacks(it) }

            val wasTap = pe.pillPress

            pe.pillGesture = false
            pe.pillPress = false

            if (wasTap) {
                val n = store.pages.size - 1
                val dotGap = dp(10f)

                if (n >= 1) {
                    val cx = width / 2f
                    val x0 = cx - ((n - 1) * dotGap) / 2f

                    val idx = Math.round((e.x - x0) / dotGap)
                        .coerceIn(0, n - 1)

                    val target = idx + 1

                    if (target != currentPage) {
                        animateToPage(target)
                    }
                }

                if (!editMode) scheduleHideDots()
            }

            return true
        }

        MotionEvent.ACTION_CANCEL -> {
            if (!pe.pillGesture) return false

            pe.pillLongPress?.let { ui.removeCallbacks(it) }

            pe.pillGesture = false
            pe.pillPress = false

            if (!editMode) scheduleHideDots()

            return true
        }
    }

    return false
}
