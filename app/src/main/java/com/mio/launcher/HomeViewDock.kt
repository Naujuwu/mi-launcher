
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

// Puntos de página de la barra Search: sin sombra oscura para que se vean claros
private val pageDotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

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
    // La página de Widgets (0) no cuenta en los puntos
    val n = store.pages.size - 1
    val label = "Search"

    // Medidas del pill de iOS 27 en unidades de su alto: icono 0,30,
    // hueco 0,18, margen lateral 0,44 y texto 0,41
    searchText.textSize = pillH * 0.41f

    val tw = searchText.measureText(label)
    val iconW = pillH * 0.30f
    val gap = pillH * 0.18f
    val padH = pillH * 0.88f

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

    // Cristal líquido; si no hay, el cristal plano de siempre
    if (!drawGlassSurface(c, pillRect, radius)) {
        glassPaint.style = Paint.Style.FILL
        glassPaint.shader = null
        glassPaint.color = 0x26FFFFFF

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
            0f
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
    }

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
            pillH * 0.46f,
            magPaint.color,
            255,
            0.075f,
            shadowRadius,
            shadowDy,
            shadowColor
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

    if (dotsMix > 0.01f && n >= 1) {
        val x0 = cx - ((n - 1) * dotGap) / 2f

        val active = Math.round(
            currentPage - pageOffset / width
        ) - 1

        for (i in 0 until n) {
            val baseA = if (i == active) 255 else 185

            pageDotPaint.color = Color.argb(
                (baseA * dotsMix).toInt(),
                255, 255, 255
            )

            c.drawCircle(
                x0 + i * dotGap,
                cy,
                dr,
                pageDotPaint
            )
        }
    }
}

// Radio del Dock de iOS 27 (medido sobre su captura: el alto es 325 px y
// la esquina empieza ~120 px antes de que acabe el lado recto)
internal fun HomeView.dockCornerRadius(h: Float = dockRect.height()): Float =
    h * 0.37f

// Borde de cristal del Dock: línea fina que brilla arriba y abajo y casi
// desaparece en los laterales; sin las curvas de brillo antiguas (iOS 27
// quitó los reflejos especulares dinámicos de la pantalla de inicio).
internal fun HomeView.drawDockRim(c: Canvas, rect: RectF, radius: Float) {
    val sw = dp(1.2f)
    val r = RectF(rect)

    r.inset(sw / 2f, sw / 2f)

    glassPaint.style = Paint.Style.STROKE
    glassPaint.strokeWidth = sw
    glassPaint.color = Color.WHITE

    glassPaint.shader = LinearGradient(
        0f, rect.top, 0f, rect.bottom,
        intArrayOf(0xB8FFFFFF.toInt(), 0x38FFFFFF, 0x30FFFFFF, 0x99FFFFFF.toInt()),
        floatArrayOf(0f, 0.25f, 0.75f, 1f),
        Shader.TileMode.CLAMP
    )

    c.drawRoundRect(r, radius - sw / 2f, radius - sw / 2f, glassPaint)

    glassPaint.shader = null
    glassPaint.style = Paint.Style.FILL
}

internal fun HomeView.drawDock(c: Canvas) {
    // Si el overlay está activo, él dibuja el Dock completo.
    if (DockGlassOverlayRegistry.isActive(this)) return

    val rad = dockCornerRadius()

    glassPaint.style = Paint.Style.FILL
    glassPaint.color = Color.WHITE
    glassPaint.shader = dockShader

    c.drawRoundRect(dockRect, rad, rad, glassPaint)

    glassPaint.shader = null

    drawDockRim(c, dockRect, rad)

    drawDockIcons(c)
}

internal fun HomeView.drawDockIcons(c: Canvas) {
    // Clear Dark: también se oscurece el cristal del dock
    if (clearIcons && ClearStyle.dark) {
        val rad = dockCornerRadius()

        ClearStyle.drawVeil(
            c,
            android.graphics.Path().apply {
                addRoundRect(dockRect, rad, rad, android.graphics.Path.Direction.CW)
            }
        )
    }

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
