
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

    if (dotsMix > 0.01f && n > 1) {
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

// Radio del Dock cuando se dibuja con una ventana de blur (la máscara del
// blur solo admite esquinas circulares)
internal fun HomeView.dockCornerRadius(h: Float = dockRect.height()): Float =
    h * 0.40f

// Forma del Dock de iOS: extremos casi completos pero alargados (el alto
// entero es curva y en horizontal la curva se extiende ~1,75 veces más),
// como en la captura de iOS real
internal fun dockShapePath(rect: RectF): Path {
    val b = rect.height() / 2f
    val a = minOf(b * 1.75f, rect.width() / 2f)
    val e = 0.92

    val cx = floatArrayOf(rect.right - a, rect.right - a, rect.left + a, rect.left + a)
    val cy = floatArrayOf(rect.top + b, rect.bottom - b, rect.bottom - b, rect.top + b)
    val a0 = doubleArrayOf(-Math.PI / 2, 0.0, Math.PI / 2, Math.PI)

    val path = Path()
    var first = true

    for (k in 0 until 4) {
        for (i in 0..24) {
            val t = a0[k] + (Math.PI / 2) * i / 24
            val co = Math.cos(t)
            val si = Math.sin(t)

            val px = (cx[k] + Math.signum(co) * Math.pow(Math.abs(co), e) * a).toFloat()
            val py = (cy[k] + Math.signum(si) * Math.pow(Math.abs(si), e) * b).toFloat()

            if (first) {
                path.moveTo(px, py)
                first = false
            } else {
                path.lineTo(px, py)
            }
        }
    }

    path.close()

    return path
}

// Borde de cristal del Dock: línea fina que brilla arriba y abajo y casi
// desaparece en los laterales; sin las curvas de brillo antiguas (iOS 27
// quitó los reflejos especulares dinámicos de la pantalla de inicio).
// elliptical = true usa la forma alargada de iOS; false, esquinas circulares
// (las del blur de ventana)
internal fun HomeView.drawDockRim(
    c: Canvas,
    rect: RectF,
    radius: Float,
    elliptical: Boolean = false
) {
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

    if (elliptical) {
        c.drawPath(dockShapePath(r), glassPaint)
    } else {
        c.drawRoundRect(r, radius - sw / 2f, radius - sw / 2f, glassPaint)
    }

    glassPaint.shader = null
    glassPaint.style = Paint.Style.FILL
}

internal fun HomeView.drawDock(c: Canvas) {
    // Si el overlay está activo, él dibuja el Dock completo.
    if (DockGlassOverlayRegistry.isActive(this)) return

    glassPaint.style = Paint.Style.FILL
    glassPaint.color = Color.WHITE
    glassPaint.shader = dockShader

    c.drawPath(dockShapePath(dockRect), glassPaint)

    glassPaint.shader = null

    drawDockRim(c, dockRect, 0f, true)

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
