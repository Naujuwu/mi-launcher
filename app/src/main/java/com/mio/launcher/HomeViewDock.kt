
package com.mio.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.max

internal fun HomeView.drawPill(c: Canvas) {
    val n = store.pages.size
    val label = "Search"

    val tw = searchText.measureText(label)

    val iconW = dp(11f)
    val gap = dp(5f)
    val padH = dp(24f)

    val searchW = iconW + gap + tw + padH

    val dotGap = dp(10f)
    val dr = dp(3f)

    val dotsW = max(
        searchW,
        (n - 1) * dotGap + 2f * dr + padH
    )

    val pw = searchW + (dotsW - searchW) * dotsMix

    val cx = width / 2f
    val cy = pillTop + pillH / 2f

    pillRect.set(
        cx - pw / 2f,
        pillTop,
        cx + pw / 2f,
        pillTop + pillH
    )

    val radius = pillH / 2f

    // Liquid Glass: superficie translúcida
    glassPaint.style = Paint.Style.FILL
    glassPaint.shader = null
    glassPaint.color = 0x38FFFFFF

    glassPaint.setShadowLayer(
        dp(9f),
        0f,
        dp(2f),
        0x44000000
    )

    c.drawRoundRect(
        pillRect,
        radius,
        radius,
        glassPaint
    )

    glassPaint.clearShadowLayer()

    // Reflejo superficial
    glassPaint.color = 0x12FFFFFF

    c.drawRoundRect(
        pillRect,
        radius,
        radius,
        glassPaint
    )

    // Borde exterior
    val half = pillBorder.strokeWidth / 2f
    pillRect.inset(half, half)

    c.drawRoundRect(
        pillRect,
        radius,
        radius,
        pillBorder
    )

    // Reflejo interior
    val highlightRect = RectF(pillRect)
    highlightRect.inset(dp(1.2f), dp(1.2f))

    glassPaint.style = Paint.Style.STROKE
    glassPaint.strokeWidth = dp(0.65f)
    glassPaint.color = 0x30FFFFFF

    c.drawRoundRect(
        highlightRect,
        radius,
        radius,
        glassPaint
    )

    glassPaint.style = Paint.Style.FILL

    val sa = ((1f - dotsMix) * 255f).toInt()

    if (sa > 0) {
        searchText.alpha = sa
        magPaint.alpha = sa

        val startX = cx - (iconW + gap + tw) / 2f

        SfSymbols.draw(
            c,
            "magnifyingglass",
            startX + iconW / 2f,
            cy,
            dp(12f),
            magPaint.color,
            255,
            0.075f
        )

        searchText.getTextBounds("S", 0, 1, lib.tmp)

        c.drawText(
            label,
            startX + iconW + gap,
            cy + lib.tmp.height() / 2f,
            searchText
        )
    }

    if (dotsMix > 0.01f && n > 1) {
        val x0 = cx - ((n - 1) * dotGap) / 2f

        val active = Math.round(
            currentPage - pageOffset / width
        )

        for (i in 0 until n) {
            val baseA = if (i == active) 255 else 110

            dotPaint.color = Color.argb(
                (baseA * dotsMix).toInt(),
                255,
                255,
                255
            )

            c.drawCircle(
                x0 + i * dotGap,
                cy,
                dr,
                dotPaint
            )
        }
    }
}

internal fun HomeView.drawDock(c: Canvas) {
    val rad = dp(38f)

    // Superficie principal de cristal
    glassPaint.style = Paint.Style.FILL
    glassPaint.color = Color.WHITE
    glassPaint.shader = dockShader

    glassPaint.setShadowLayer(
        dp(13f),
        0f,
        dp(4f),
        0x55000000
    )

    c.drawRoundRect(
        dockRect,
        rad,
        rad,
        glassPaint
    )

    glassPaint.clearShadowLayer()
    glassPaint.shader = null

    // Reflejo de luz sobre el cristal
    glassPaint.color = 0x12FFFFFF

    c.drawRoundRect(
        dockRect,
        rad,
        rad,
        glassPaint
    )

    // Contorno exterior
    c.drawRoundRect(
        dockRect,
        rad,
        rad,
        borderPaint
    )

    // Borde luminoso interior
    val innerRect = RectF(dockRect)
    innerRect.inset(dp(1.5f), dp(1.5f))

    glassPaint.style = Paint.Style.STROKE
    glassPaint.strokeWidth = dp(0.7f)
    glassPaint.color = 0x32FFFFFF

    c.drawRoundRect(
        innerRect,
        rad - dp(1.5f),
        rad - dp(1.5f),
        glassPaint
    )

    glassPaint.style = Paint.Style.FILL

    // Iconos originales del Dock
    for (i in 0 until 4) {
        val slot = store.dock[i] ?: continue

        if (
            dragPkg != null &&
            srcInDock &&
            srcIndex == i
        ) continue

        val cx = dockLeft + (i + 0.5f) * dockPitch

        drawSlot(
            c,
            slot,
            cx - dockIcon / 2f,
            dockRect.centerY() - dockIcon / 2f,
            dockIcon,
            false
        )
    }
}

// Notificaciones
