
package com.mio.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.max

private fun drawLiquidRefraction(
    c: Canvas,
    rect: RectF,
    radius: Float,
    strength: Float
) {
    c.save()

    c.clipPath(Path().apply {
        addRoundRect(
            rect,
            radius,
            radius,
            Path.Direction.CW
        )
    })

    val p = Paint(Paint.ANTI_ALIAS_FLAG)

    p.shader = LinearGradient(
        rect.left,
        rect.top,
        rect.right,
        rect.bottom,
        intArrayOf(
            0x24FFFFFF,
            0x04FFFFFF,
            0x00FFFFFF,
            0x18FFFFFF
        ),
        floatArrayOf(0f, 0.30f, 0.72f, 1f),
        Shader.TileMode.CLAMP
    )

    c.drawRect(rect, p)
    p.shader = null

    p.shader = RadialGradient(
        rect.left + rect.width() * 0.22f,
        rect.top + rect.height() * 0.08f,
        rect.width() * 0.65f,
        intArrayOf(
            0x30FFFFFF,
            0x12FFFFFF,
            0x00FFFFFF
        ),
        floatArrayOf(0f, 0.42f, 1f),
        Shader.TileMode.CLAMP
    )

    c.drawRect(rect, p)
    p.shader = null

    p.shader = RadialGradient(
        rect.right - rect.width() * 0.15f,
        rect.bottom,
        rect.width() * 0.55f,
        intArrayOf(
            0x1AFFFFFF,
            0x08FFFFFF,
            0x00FFFFFF
        ),
        null,
        Shader.TileMode.CLAMP
    )

    c.drawRect(rect, p)
    p.shader = null

    p.style = Paint.Style.STROKE
    p.strokeCap = Paint.Cap.ROUND
    p.strokeWidth = 1f

    p.color = Color.argb(
        (42 * strength).toInt(),
        255, 255, 255
    )

    val curve = Path().apply {
        moveTo(
            rect.left - rect.width() * 0.1f,
            rect.top + rect.height() * 0.32f
        )
        quadTo(
            rect.centerX(),
            rect.top - rect.height() * 0.08f,
            rect.right + rect.width() * 0.1f,
            rect.top + rect.height() * 0.28f
        )
    }

    c.drawPath(curve, p)

    p.strokeWidth = 0.7f

    p.color = Color.argb(
        (23 * strength).toInt(),
        255, 255, 255
    )

    val lowerCurve = Path().apply {
        moveTo(
            rect.left,
            rect.bottom - rect.height() * 0.18f
        )
        quadTo(
            rect.centerX(),
            rect.bottom + rect.height() * 0.08f,
            rect.right,
            rect.bottom - rect.height() * 0.22f
        )
    }

    c.drawPath(lowerCurve, p)

    c.restore()
}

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

    // Con wallpaper muy claro la píldora lleva un velo oscuro suave y el
    // contenido (lupa, texto y puntos) pasa de blanco a gris oscuro
    val light = lightWallpaper
    val glyph = if (light) 0xFF222226.toInt() else Color.WHITE

    glassPaint.style = Paint.Style.FILL
    glassPaint.shader = null
    glassPaint.color = if (light) 0x1A000000 else 0x20FFFFFF

    c.drawRoundRect(
        pillRect,
        radius,
        radius,
        glassPaint
    )

    drawLiquidRefraction(
        c,
        pillRect,
        radius,
        0.85f
    )

    val outline = RectF(pillRect)
    val half = pillBorder.strokeWidth / 2f

    outline.inset(half, half)

    c.drawRoundRect(
        outline,
        radius,
        radius,
        pillBorder
    )

    val sa = ((1f - dotsMix) * 255f).toInt()

    if (sa > 0) {
        // El color se fija antes que el alfa (asignar color reinicia el alfa)
        searchText.color = glyph
        magPaint.color = glyph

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

        searchText.getTextBounds(
            "S",
            0,
            1,
            lib.tmp
        )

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
                Color.red(glyph),
                Color.green(glyph),
                Color.blue(glyph)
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
    // Si el overlay está activo, él dibuja el Dock completo.
    if (DockGlassOverlayRegistry.isActive(this)) return

    val rad = dp(38f)

    glassPaint.style = Paint.Style.FILL
    glassPaint.color = Color.WHITE
    glassPaint.shader = dockShader

    c.drawRoundRect(
        dockRect,
        rad,
        rad,
        glassPaint
    )

    glassPaint.shader = null

    drawLiquidRefraction(
        c,
        dockRect,
        rad,
        1f
    )

    c.drawRoundRect(
        dockRect,
        rad,
        rad,
        borderPaint
    )

    drawDockIcons(c)
}

internal fun HomeView.drawDockIcons(c: Canvas) {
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
