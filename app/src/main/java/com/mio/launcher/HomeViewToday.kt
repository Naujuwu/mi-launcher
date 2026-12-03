package com.mio.launcher

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface

/**
 * Página de Widgets (la de "Hoy" de iOS), a la izquierda del inicio.
 *
 *  - Es store.pages[0]: usa los mismos widgets, pilas, edición y tamaños
 *    que el resto de páginas.
 *  - No cuenta en los puntos de página (los puntos empiezan en la página 1).
 *  - No admite apps ni carpetas: solo widgets.
 *  - El inicio de verdad es la página 1.
 */
internal const val TODAY_PAGE = 0

private val todayTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = Paint.Align.CENTER
    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    color = 0xE6FFFFFF.toInt()
    setShadowLayer(6f, 0f, 2f, 0x55000000)
}

private val todaySubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = Paint.Align.CENTER
    color = 0xB3FFFFFF.toInt()
    setShadowLayer(6f, 0f, 2f, 0x55000000)
}

// Página de apps de la casilla actual; en la página de Widgets no hay
internal fun HomeView.appPageOrNull(): Array<String?>? =
    if (currentPage == TODAY_PAGE) {
        null
    } else {
        store.pages.getOrNull(currentPage)
    }

// Mensaje cuando la página de Widgets está vacía
internal fun HomeView.drawTodayHint(c: Canvas, offX: Float) {
    val page = store.pages.getOrNull(TODAY_PAGE) ?: return

    if (editMode || page.any { it != null }) return

    todayTitlePaint.textSize = dp(22f)
    todaySubPaint.textSize = dp(14f)

    val cx = offX + width / 2f
    val cy = height * 0.40f

    c.drawText("Widgets", cx, cy, todayTitlePaint)

    c.drawText(
        "Touch and hold to add widgets",
        cx,
        cy + dp(26f),
        todaySubPaint
    )
}
