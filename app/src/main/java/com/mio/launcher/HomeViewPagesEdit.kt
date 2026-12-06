package com.mio.launcher

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs

// Estado de la vista "Editar páginas" (se abre manteniendo pulsados los
// puntos de página) y del gesto sobre la pill de puntos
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
    var dragged = false
    var downY = 0f
    var lastY = 0f

    val doneRect = RectF()
    val checkRects = ArrayList<RectF>()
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

private val peDonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textAlign = Paint.Align.CENTER
}

private val peTmp = RectF()

// ── Apertura y cierre ──

internal fun HomeView.openPagesEdit() {
    val pe = pagesEdit

    if (pe.open) return

    if (menu.open) closeAppMenu()

    pageAnimator?.cancel()
    pageOffset = 0f

    pe.open = true
    pe.scroll = 0f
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

    // Vuelve a la página en la que estabas (los índices pudieron cambiar
    // al ocultar o mostrar páginas)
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

    a.duration = 300
    a.interpolator = DecelerateInterpolator(1.6f)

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

    val doneH = dp(34f)
    val topLimit = editPillTop() + doneH + dp(24f)
    val avail = height - topLimit - dp(40f)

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

    val left0 = (w - (2f * cardW + colGap)) / 2f
    val radius = cardW * 0.17f

    for (i in 0 until n) {
        val cells = full[i].first
        val hidden = full[i].second

        val col = i % 2
        val row = i / 2

        val left = if (n == 1) {
            (w - cardW) / 2f
        } else {
            left0 + col * (cardW + colGap)
        }

        val top = y0 + row * (rowH + rowGap)

        peTmp.set(left, top, left + cardW, top + cardH)

        // Tarjeta de cristal
        peCardFill.color = if (hidden) 0x18FFFFFF else 0x47FFFFFF
        c.drawRoundRect(peTmp, radius, radius, peCardFill)

        peCardRim.strokeWidth = dp(1f)
        peCardRim.color = if (hidden) 0x40FFFFFF else 0x8CFFFFFF.toInt()
        c.drawRoundRect(peTmp, radius, radius, peCardRim)

        // Contenido de la página, reducido
        drawPageThumbnail(
            c,
            cells,
            left,
            top,
            cardW,
            radius,
            if (hidden) 0.38f else 1f
        )

        // Check bajo la página
        val ccx = left + cardW / 2f
        val ccy = top + cardH + gapC + circleD / 2f

        val hit = RectF(
            ccx - circleD / 2f - dp(10f),
            ccy - circleD / 2f - dp(10f),
            ccx + circleD / 2f + dp(10f),
            ccy + circleD / 2f + dp(10f)
        )

        pe.checkRects.add(hit)

        // Con la escala de la animación el área de toque sigue a la tarjeta
        // (la animación dura 300 ms; el error es de pocos píxeles)
        peTmp.set(
            ccx - circleD / 2f,
            ccy - circleD / 2f,
            ccx + circleD / 2f,
            ccy + circleD / 2f
        )

        peCardFill.color = if (hidden) 0x1FFFFFFF else 0x66FFFFFF
        c.drawOval(peTmp, peCardFill)

        peCardRim.strokeWidth = dp(1f)
        peCardRim.color = if (hidden) 0x66FFFFFF else 0xB3FFFFFF.toInt()
        c.drawOval(peTmp, peCardRim)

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

    c.restore()

    // Botón Done (misma posición que el de edición)
    val dw = dp(76f)
    val right = width - dp(EDIT_PILL_MARGIN_DP)
    val dTop = editPillTop()

    pe.doneRect.set(right - dw, dTop, right, dTop + doneH)

    c.drawRoundRect(pe.doneRect, doneH / 2f, doneH / 2f, menu.panelFill)
    c.drawRoundRect(pe.doneRect, doneH / 2f, doneH / 2f, menu.panelBorder)

    peDonePaint.typeface = SfFont.bold()
    peDonePaint.textSize = dp(15f)

    val fm = peDonePaint.fontMetrics

    c.drawText(
        "Done",
        pe.doneRect.centerX(),
        pe.doneRect.centerY() - (fm.ascent + fm.descent) / 2f,
        peDonePaint
    )

    c.restoreToCount(layer)
}

// Miniatura de una página: sus iconos, carpetas y huecos de widgets
private fun HomeView.drawPageThumbnail(
    c: Canvas,
    cells: Array<String?>,
    cardLeft: Float,
    cardTop: Float,
    cardW: Float,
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
        cardTop + cardW * 1.72f,
        (255 * alpha).toInt().coerceIn(0, 255)
    )

    peTmp.set(cardLeft, cardTop, cardLeft + cardW, cardTop + cardW * 1.72f)

    c.save()

    val clip = android.graphics.Path()
    clip.addRoundRect(peTmp, radius, radius, android.graphics.Path.Direction.CW)
    c.clipPath(clip)

    c.translate(cardLeft + padX, cardTop + padTop - gridTop * k)
    c.scale(k, k)

    val padCx = (cellW - iconSize) / 2f
    val padY = (cellH - iconSize - dp(18f)) / 2f

    // Widgets: un recuadro por cada widget (min/max de sus casillas)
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

    peWidgetFill.alpha = 0xB8

    for (b in boxes.values) {
        peTmp.set(
            gridLeft + b[0] * cellW + padCx,
            gridTop + b[1] * cellH + padY,
            gridLeft + b[2] * cellW + padCx + iconSize,
            gridTop + b[3] * cellH + padY + iconSize
        )

        val r = iconSize * 0.26f

        c.drawRoundRect(peTmp, r, r, peWidgetFill)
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
            pe.downY = e.y
            pe.lastY = e.y
            pe.dragged = false
            pe.pressKind = 0
            pe.pressIdx = -1

            if (!pe.open) return true

            if (pe.doneRect.contains(e.x, e.y)) {
                pe.pressKind = 1
            } else {
                for (i in pe.checkRects.indices) {
                    if (pe.checkRects[i].contains(e.x, e.y)) {
                        pe.pressKind = 2
                        pe.pressIdx = i
                        break
                    }
                }
            }
        }

        MotionEvent.ACTION_MOVE -> {
            if (!pe.dragged && abs(e.y - pe.downY) > touchSlop) {
                pe.dragged = true
                pe.pressKind = 0
            }

            if (pe.dragged) {
                pe.scroll = (pe.scroll + (e.y - pe.lastY))
                    .coerceIn(pe.minScroll, 0f)

                invalidate()
            }

            pe.lastY = e.y
        }

        MotionEvent.ACTION_UP -> {
            if (!pe.dragged && pe.open) {
                when (pe.pressKind) {
                    1 -> closePagesEdit()

                    2 -> togglePageHidden(pe.pressIdx)
                }
            }

            pe.pressKind = 0
        }

        MotionEvent.ACTION_CANCEL -> {
            pe.pressKind = 0
        }
    }

    return true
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
                (abs(e.x - pe.pillDownX) > touchSlop ||
                    abs(e.y - pe.pillDownY) > touchSlop)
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
