package com.mio.launcher

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// Panel inferior "Customize" (se abre desde el menú de la píldora de edición).
// Por ahora solo es la parte visual: el icono de sol, el título, el icono de
// "dos cuadros" y las cuatro opciones Default / Dark / Clear / Tinted.
// Tocar una opción solo cambia la marca de selección; la función de cada
// elemento se añadirá después.

internal class CustomizeState {
    var open = false

    // 0 = cerrado, 1 = abierto del todo
    var t = 0f
    var anim: ValueAnimator? = null

    // 0 Default, 1 Dark, 2 Clear, 3 Tinted
    var selected = 0

    // Zonas de toque (se actualizan al dibujar)
    val panel = RectF()
    val items = Array(4) { RectF() }

    var pressItem = -1
    var pressOutside = false
}

private val CU_LABELS = arrayOf("Default", "Dark", "Clear", "Tinted")

// Panel (con shader): su color/alpha de Paint debe quedarse opaco, porque
// el alpha de la Paint multiplica al del shader
private val cuPanel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = Color.BLACK
}

// Iconos de muestra (relleno plano o con su propio shader)
private val cuFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = Color.BLACK
}

private val cuRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    color = 0x66FFFFFF
}

private val cuStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
    color = Color.WHITE
}

private val cuSolid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = Color.WHITE
}

private val cuTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textAlign = Paint.Align.CENTER
}

private val cuLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = Paint.Align.CENTER
}

private val cuPill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0x30FFFFFF
}

private val cuIcon = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

private val cuRect = RectF()

// Filtros de color para previsualizar cada estilo sobre un icono real
private val cuFilters: Array<ColorMatrixColorFilter?> by lazy {
    // Dark: más oscuro y algo menos saturado
    val dark = ColorMatrix().apply {
        setSaturation(0.75f)
        postConcat(
            ColorMatrix(
                floatArrayOf(
                    0.42f, 0f, 0f, 0f, 0f,
                    0f, 0.42f, 0f, 0f, 0f,
                    0f, 0f, 0.42f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    // Clear: casi sin color, claro y translúcido
    val clear = ColorMatrix().apply {
        setSaturation(0.15f)
        postConcat(
            ColorMatrix(
                floatArrayOf(
                    0.8f, 0f, 0f, 0f, 55f,
                    0f, 0.8f, 0f, 0f, 55f,
                    0f, 0f, 0.8f, 0f, 55f,
                    0f, 0f, 0f, 0.62f, 0f
                )
            )
        )
    }

    // Tinted: en grises y teñido de azul
    val tinted = ColorMatrix().apply {
        setSaturation(0f)
        postConcat(
            ColorMatrix(
                floatArrayOf(
                    0.55f, 0f, 0f, 0f, 20f,
                    0f, 0.68f, 0f, 0f, 38f,
                    0f, 0f, 1.0f, 0f, 70f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    arrayOf(
        null,
        ColorMatrixColorFilter(dark),
        ColorMatrixColorFilter(clear),
        ColorMatrixColorFilter(tinted)
    )
}

// ── Apertura y cierre ──

internal fun HomeView.openCustomize() {
    val cs = customize

    if (cs.open) return

    cs.open = true
    cs.pressItem = -1
    cs.pressOutside = false

    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

    animateCustomize(1f)
}

internal fun HomeView.closeCustomize() {
    val cs = customize

    if (!cs.open) return

    cs.open = false
    cs.pressItem = -1
    cs.pressOutside = false

    animateCustomize(0f)
}

private fun HomeView.animateCustomize(target: Float) {
    val cs = customize

    cs.anim?.cancel()

    val a = ValueAnimator.ofFloat(cs.t, target)

    Motion.standard(a, entering = target > 0f)

    a.addUpdateListener {
        cs.t = it.animatedValue as Float
        invalidate()
    }

    cs.anim = a
    a.start()
}

// Un icono real del launcher para previsualizar los estilos
private fun HomeView.customizeSampleIcon(): Bitmap? {
    for (pkg in store.dock) {
        val b = pkg?.let { apps[it]?.icon }

        if (b != null) return b
    }

    for (page in store.pages) {
        for (slot in page) {
            val b = slot?.let { apps[it]?.icon }

            if (b != null) return b
        }
    }

    return null
}

// ── Dibujo ──

internal fun HomeView.drawCustomize(c: Canvas, t: Float) {
    if (t <= 0.001f) return

    val cs = customize

    val w = width.toFloat()
    val h = height.toFloat()

    val margin = dp(8f)
    val pw = w - margin * 2f
    val ph = pw * 0.52f

    val bottomGap = margin + min(bottomInset, dp(40f)) * 0.4f
    val restTop = h - bottomGap - ph

    // Sube desde abajo
    val top = restTop + (1f - t) * (ph + bottomGap + dp(24f))
    val left = margin

    cs.panel.set(left, top, left + pw, top + ph)

    val radius = ph * 0.2f

    // Cristal: relleno azulado translúcido con un leve degradado y borde fino
    // Casi opaco, para que no se vean el dock ni los puntos de página detrás
    cuPanel.shader = LinearGradient(
        0f,
        top,
        0f,
        top + ph,
        intArrayOf(0xE6578DB1.toInt(), 0xE64B7399.toInt()),
        null,
        Shader.TileMode.CLAMP
    )

    c.drawRoundRect(cs.panel, radius, radius, cuPanel)

    cuPanel.shader = null

    cuRim.strokeWidth = dp(1f)
    c.drawRoundRect(cs.panel, radius, radius, cuRim)

    // Cabecera: sol a la izquierda, título al centro, dos cuadros a la derecha
    val headerY = top + ph * 0.16f
    val iconS = pw * 0.052f

    drawSunGlyph(c, left + pw * 0.09f, headerY, iconS)
    drawSquaresGlyph(c, left + pw - pw * 0.09f, headerY, iconS)

    cuTitle.typeface = SfFont.bold()
    cuTitle.textSize = pw * 0.04f

    c.drawText(
        "Customize",
        left + pw / 2f,
        headerY - (cuTitle.ascent() + cuTitle.descent()) / 2f,
        cuTitle
    )

    // Opciones
    val sample = customizeSampleIcon()
    val iconSize = pw * 0.15f
    val iconTop = top + ph * 0.33f
    val labelY = top + ph * 0.74f

    cuLabel.textSize = pw * 0.033f

    for (i in 0 until 4) {
        val cx = left + pw * (0.178f + i * 0.215f)
        val il = cx - iconSize / 2f

        drawStyleIcon(c, sample, i, il, iconTop, iconSize)

        val selected = i == cs.selected

        cuLabel.typeface = if (selected) SfFont.bold() else SfFont.regular()
        cuLabel.color = if (selected) Color.WHITE else 0xFFD6E6F5.toInt()

        val tw = cuLabel.measureText(CU_LABELS[i])
        val pillH = pw * 0.07f
        val pillW = tw + pw * 0.06f
        val pillCy = labelY - pillH * 0.05f

        if (selected) {
            cuRect.set(
                cx - pillW / 2f,
                pillCy - pillH / 2f,
                cx + pillW / 2f,
                pillCy + pillH / 2f
            )

            c.drawRoundRect(cuRect, pillH / 2f, pillH / 2f, cuPill)
        }

        c.drawText(
            CU_LABELS[i],
            cx,
            pillCy - (cuLabel.ascent() + cuLabel.descent()) / 2f,
            cuLabel
        )

        // Zona de toque: icono + etiqueta
        cs.items[i].set(
            cx - pw * 0.105f,
            iconTop - dp(4f),
            cx + pw * 0.105f,
            pillCy + pillH / 2f + dp(4f)
        )
    }
}

private fun HomeView.drawStyleIcon(
    c: Canvas,
    sample: Bitmap?,
    style: Int,
    left: Float,
    top: Float,
    size: Float
) {
    // Base translúcida para Clear
    if (style == 2) {
        cuFill.color = 0x38FFFFFF
        c.drawPath(squirclePath(left, top, size), cuFill)
        cuFill.color = Color.BLACK
    }

    if (sample != null) {
        cuIcon.colorFilter = cuFilters[style]

        cuRect.set(left, top, left + size, top + size)
        c.drawBitmap(sample, null, cuRect, cuIcon)

        cuIcon.colorFilter = null
    } else {
        // Sin icono de ejemplo: un cuadro con degradado
        val colors = when (style) {
            1 -> intArrayOf(0xFF3A3A3C.toInt(), 0xFF111113.toInt())
            2 -> intArrayOf(0x66FFFFFF, 0x33FFFFFF)
            3 -> intArrayOf(0xFF5B7FD6.toInt(), 0xFF2E4A9E.toInt())
            else -> intArrayOf(0xFF3FA2F6.toInt(), 0xFF1769D6.toInt())
        }

        cuFill.shader = LinearGradient(
            left,
            top,
            left,
            top + size,
            colors,
            null,
            Shader.TileMode.CLAMP
        )

        c.drawPath(squirclePath(left, top, size), cuFill)

        cuFill.shader = null
    }

    // Borde fino para que el estilo Clear se distinga del panel
    if (style == 2) {
        cuStroke.strokeWidth = dp(1f)
        cuStroke.color = 0x66FFFFFF
        c.drawPath(squirclePath(left, top, size), cuStroke)
        cuStroke.color = Color.WHITE
    }
}

// Sol (apariencia)
private fun HomeView.drawSunGlyph(c: Canvas, cx: Float, cy: Float, s: Float) {
    cuStroke.strokeWidth = max(dp(1.6f), s * 0.07f)

    c.drawCircle(cx, cy, s * 0.2f, cuStroke)

    for (i in 0 until 8) {
        val a = i * Math.PI / 4.0
        val ca = cos(a).toFloat()
        val sa = sin(a).toFloat()

        c.drawLine(
            cx + ca * s * 0.36f,
            cy + sa * s * 0.36f,
            cx + ca * s * 0.52f,
            cy + sa * s * 0.52f,
            cuStroke
        )
    }
}

// Dos cuadros (como en iOS): uno pequeño relleno a la izquierda y uno grande
// con contorno a la derecha, separados y alineados por abajo
private fun HomeView.drawSquaresGlyph(
    c: Canvas,
    cx: Float,
    cy: Float,
    s: Float
) {
    val big = s * 0.62f
    val small = big * 0.5f
    val gap = big * 0.22f

    val total = small + gap + big

    val l = cx - total / 2f
    val bottom = cy + big / 2f

    cuStroke.strokeWidth = max(dp(1.6f), s * 0.07f)

    cuRect.set(l, bottom - small, l + small, bottom)
    c.drawRoundRect(cuRect, small * 0.3f, small * 0.3f, cuSolid)

    val bl = l + small + gap

    cuRect.set(bl, bottom - big, bl + big, bottom)
    c.drawRoundRect(cuRect, big * 0.3f, big * 0.3f, cuStroke)
}

// ── Toques ──

private fun HomeView.customizeItemAt(x: Float, y: Float): Int {
    val cs = customize

    for (i in cs.items.indices) {
        if (cs.items[i].contains(x, y)) return i
    }

    return -1
}

internal fun HomeView.handleCustomizeTouch(e: MotionEvent): Boolean {
    val cs = customize

    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            cs.pressItem = if (cs.open) customizeItemAt(e.x, e.y) else -1
            cs.pressOutside = cs.open && !cs.panel.contains(e.x, e.y)
        }

        MotionEvent.ACTION_UP -> {
            if (cs.open) {
                val hit = customizeItemAt(e.x, e.y)

                if (cs.pressItem >= 0 && hit == cs.pressItem) {
                    if (cs.selected != hit) {
                        cs.selected = hit
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        invalidate()
                    }
                } else if (cs.pressOutside && !cs.panel.contains(e.x, e.y)) {
                    // Tocar fuera cierra el panel
                    closeCustomize()
                }
            }

            cs.pressItem = -1
            cs.pressOutside = false
        }

        MotionEvent.ACTION_CANCEL -> {
            cs.pressItem = -1
            cs.pressOutside = false
        }
    }

    return true
}
