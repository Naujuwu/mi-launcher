package com.mio.launcher

import android.graphics.Canvas
import kotlin.math.max
import kotlin.math.min

// La burbuja nunca baja de este tamaño relativo al normal al ajustarse
private const val BADGE_MIN_SCALE = 0.70f

internal fun HomeView.drawBadge(
    c: Canvas,
    pkg: String,
    iconLeft: Float,
    iconTop: Float,
    size: Float = iconSize,
    limited: Boolean = false
) {
    if (NotifService.dnd) return

    val count = NotifService.counts[pkg] ?: return
    if (count <= 0) return

    if (!limited) {
        drawBadgeValue(c, count, iconLeft, iconTop, size)
        return
    }

    // Inicio y dock: la burbuja se encoge lo justo para no salirse del dock
    // por arriba ni chocar con el icono vecino (con iconos grandes y cifras
    // largas); mantiene un margen fijo con esos límites
    val margin = dp(3f)

    val inDock = iconTop >= dockRect.top - 1f &&
        iconTop + size <= dockRect.bottom + 1f

    if (inDock) {
        drawBadgeValue(
            c, count, iconLeft, iconTop, size,
            maxRight = min(
                iconLeft + dockPitch - margin,
                dockRect.right - margin
            ),
            minTop = dockRect.top + margin
        )
    } else {
        drawBadgeValue(
            c, count, iconLeft, iconTop, size,
            maxRight = iconLeft + cellW - margin
        )
    }
}

internal fun HomeView.drawBadgeValue(
    c: Canvas,
    count: Int,
    iconLeft: Float,
    iconTop: Float,
    size: Float,
    maxRight: Float = Float.MAX_VALUE,
    minTop: Float = -Float.MAX_VALUE
) {
    val label = if (count > 999) "999+" else count.toString()
    val h0 = size * 0.40f

    // El borde derecho queda fijo: al crecer, la burbuja se extiende a la izquierda
    val anchorRight = iconLeft + size - size * 0.02f
    var cy = iconTop + size * 0.06f

    // Escala k (<= 1) para respetar los límites a la derecha y arriba
    var k = 1f

    if (maxRight != Float.MAX_VALUE) {
        k = min(k, 2f * (maxRight - anchorRight) / h0)
    }

    if (minTop != -Float.MAX_VALUE) {
        k = min(k, 2f * (cy - minTop) / h0)
    }

    k = max(k, BADGE_MIN_SCALE)

    val h = h0 * k

    // Con la escala mínima aún puede pasarse: se desplaza para entrar
    if (minTop != -Float.MAX_VALUE && cy - h / 2f < minTop) {
        cy = minTop + h / 2f
    }

    val oldTextSize = badgeText.textSize
    badgeText.textSize = size * 0.248f * k

    val tw = badgeText.measureText(label)
    val w = max(h, tw + h * 0.62f)

    var right = anchorRight + h / 2f

    if (maxRight != Float.MAX_VALUE) right = min(right, maxRight)

    badgeRect.set(
        right - w,
        cy - h / 2f,
        right,
        cy + h / 2f
    )

    // Clear: la burbuja deja de ser roja; como en iOS es blanca con el
    // número en gris
    val oldBg = badgePaint.color
    val oldFg = badgeText.color

    if (clearIcons) {
        badgePaint.color = 0xF5FFFFFF.toInt()
        badgeText.color = 0xFF5B5B60.toInt()
    }

    c.drawRoundRect(
        badgeRect,
        h / 2f,
        h / 2f,
        badgePaint
    )

    val fm = badgeText.fontMetrics
    val baseline = badgeRect.centerY() -
        (fm.ascent + fm.descent) / 2f

    c.drawText(
        label,
        badgeRect.centerX(),
        baseline,
        badgeText
    )

    badgeText.textSize = oldTextSize
    badgePaint.color = oldBg
    badgeText.color = oldFg
}

// Insignia con la suma de varias apps (grupos o carpetas pequeñas)
internal fun HomeView.drawBadgeSum(
    c: Canvas,
    pkgs: List<String>,
    iconLeft: Float,
    iconTop: Float,
    size: Float
) {
    if (NotifService.dnd) return

    val total = pkgs.sumOf { pkg ->
        (NotifService.counts[pkg] ?: 0).coerceAtLeast(0)
    }

    if (total > 0) {
        drawBadgeValue(c, total, iconLeft, iconTop, size)
    }
}
