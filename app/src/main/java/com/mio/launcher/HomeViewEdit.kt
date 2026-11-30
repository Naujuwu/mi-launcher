
package com.mio.launcher

import android.content.Intent
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.Toast
import kotlin.math.hypot

// Botón "−" de las apps en el modo de edición (Frosted Glass)

private fun badgeRadius(size: Float): Float = size * 0.19f

private fun badgeCx(left: Float, size: Float): Float = left + size * 0.04f

private fun badgeCy(top: Float, size: Float): Float = top + size * 0.04f

private fun HomeView.drawEditBadge(
    c: Canvas,
    left: Float,
    top: Float,
    size: Float
) {
    val r = badgeRadius(size)
    val cx = badgeCx(left, size)
    val cy = badgeCy(top, size)

    // Cristal translúcido con un ligero tono frío
    menu.badgeFill.shader = LinearGradient(
        cx - r,
        cy - r,
        cx + r,
        cy + r,
        intArrayOf(
            0x99DDF5FF.toInt(),
            0x779BBED6.toInt(),
            0x6684A9C8.toInt()
        ),
        null,
        Shader.TileMode.CLAMP
    )

    // Borde luminoso blanco con reflejo azulado
    menu.badgeRim.shader = LinearGradient(
        cx,
        cy - r,
        cx,
        cy + r,
        intArrayOf(
            0xF2FFFFFF.toInt(),
            0xD9E9FFFF.toInt(),
            0xCCFFFFFF.toInt()
        ),
        null,
        Shader.TileMode.CLAMP
    )

    menu.badgeRim.strokeWidth = dp(1.7f)

    c.drawCircle(cx, cy, r, menu.badgeFill)
    c.drawCircle(cx, cy, r, menu.badgeRim)

    // Símbolo de eliminación
    val half = r * 0.46f

    menu.badgeMinus.strokeWidth = dp(2.3f)
    menu.badgeMinus.color = 0xFFFFFFFF.toInt()

    c.drawLine(
        cx - half,
        cy,
        cx + half,
        cy,
        menu.badgeMinus
    )
}

internal fun HomeView.drawEditBadges(c: Canvas) {
    if (libOnPage()) return

    // Páginas visibles
    for (p in (currentPage - 1)..(currentPage + 1)) {
        if (p !in store.pages.indices) continue

        val offX = (p - currentPage) * width + pageOffset

        if (offX <= -width || offX >= width) continue

        val page = store.pages[p]

        for (i in page.indices) {
            val pkg = page[i] ?: continue

            if (store.isFolderSlot(pkg) || pkg == dragPkg) continue

            val left = gridLeft + ((i % cols) + 0.5f) * cellW -
                iconSize / 2f + offX

            val top = gridTop + (i / cols) * cellH +
                (cellH - iconSize - dp(18f)) / 2f

            drawEditBadge(c, left, top, iconSize)
        }
    }

    // Dock
    if (libProgress() > 0.01f) return

    for (i in store.dock.indices) {
        val pkg = store.dock[i] ?: continue

        if (store.isFolderSlot(pkg) || pkg == dragPkg) continue

        val left = dockLeft + (i + 0.5f) * dockPitch - dockIcon / 2f
        val top = dockRect.centerY() - dockIcon / 2f

        drawEditBadge(c, left, top, dockIcon)
    }
}

// Toque sobre un "−": abre el diálogo de Remove App
internal fun HomeView.editBadgeTap(x: Float, y: Float): Boolean {
    if (libOnPage()) return false

    val slack = dp(8f)

    val page = store.pages.getOrNull(currentPage)

    if (page != null) {
        for (i in page.indices) {
            val pkg = page[i] ?: continue

            if (store.isFolderSlot(pkg)) continue

            val left = gridLeft + ((i % cols) + 0.5f) * cellW - iconSize / 2f

            val top = gridTop + (i / cols) * cellH +
                (cellH - iconSize - dp(18f)) / 2f

            val d = hypot(
                x - badgeCx(left, iconSize),
                y - badgeCy(top, iconSize)
            )

            if (d <= badgeRadius(iconSize) + slack) {
                openRemoveAlert(pkg, true)
                return true
            }
        }
    }

    for (i in store.dock.indices) {
        val pkg = store.dock[i] ?: continue

        if (store.isFolderSlot(pkg)) continue

        val left = dockLeft + (i + 0.5f) * dockPitch - dockIcon / 2f
        val top = dockRect.centerY() - dockIcon / 2f

        val d = hypot(
            x - badgeCx(left, dockIcon),
            y - badgeCy(top, dockIcon)
        )

        if (d <= badgeRadius(dockIcon) + slack) {
            openRemoveAlert(pkg, true)
            return true
        }
    }

    return false
}


// ───────────── Píldora "Edit" y su menú contextual ─────────────

private const val EM_ADD_WIDGET = 0
private const val EM_CUSTOMIZE = 1
private const val EM_WALLPAPER = 2
private const val EM_PAGES = 3

private val emLabels = arrayOf(
    "Add Widget",
    "Customize",
    "Edit Wallpaper",
    "Edit Pages"
)

private val emGlass = Paint(Paint.ANTI_ALIAS_FLAG)

private val emStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
    color = 0xFF111111.toInt()
}

private val emFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0xFF111111.toInt()
}

private val emWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    color = 0xFFFFFFFF.toInt()
}

private val emRect = RectF()
private val emPath = Path()

// Píldora "Edit": misma medida y altura que "Done", en la esquina izquierda
internal fun HomeView.drawEditPill(c: Canvas) {
    val w = dp(72f)
    val h = dp(32f)

    val left = dp(20f)
    val top = topInset + dp(8f)

    editPillRect.set(left, top, left + w, top + h)

    c.drawRoundRect(editPillRect, h / 2f, h / 2f, menu.panelFill)
    c.drawRoundRect(editPillRect, h / 2f, h / 2f, menu.panelBorder)

    val label = "Edit"
    val fm = menu.text.fontMetrics

    c.drawText(
        label,
        editPillRect.centerX() - menu.text.measureText(label) / 2f,
        editPillRect.centerY() - (fm.ascent + fm.descent) / 2f,
        menu.text
    )
}

internal fun HomeView.openEditMenu() {
    val rowH = dp(43f)
    val padV = dp(9.5f)
    val panelW = kotlin.math.min(width * 0.62f, dp(280f))
    val panelH = rowH * emLabels.size + padV * 2f

    val left = editPillRect.left
    val top = editPillRect.bottom + dp(10f)

    editMenuRect.set(left, top, left + panelW, top + panelH)

    editMenuRows.clear()

    for (i in emLabels.indices) {
        val y = top + padV + i * rowH

        editMenuRows.add(RectF(left, y, left + panelW, y + rowH))
    }

    emGlass.shader = LinearGradient(
        left,
        top,
        left + panelW,
        top + panelH,
        0xF2DDF8E4.toInt(),
        0xF2D4EDFF.toInt(),
        Shader.TileMode.CLAMP
    )

    editMenuOpen = true

    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    invalidate()
}

internal fun HomeView.drawEditMenu(c: Canvas) {
    if (!editMenuOpen) return

    val rad = dp(28f)

    c.drawRoundRect(editMenuRect, rad, rad, emGlass)
    c.drawRoundRect(editMenuRect, rad, rad, menu.panelBorder)

    val fm = menu.text.fontMetrics

    for (i in emLabels.indices) {
        val row = editMenuRows[i]
        val cy = row.centerY()
        val ix = row.left + dp(36f)

        when (i) {
            EM_ADD_WIDGET -> drawIconAddWidget(c, ix, cy, dp(26f))
            EM_CUSTOMIZE -> drawIconCustomize(c, ix, cy, dp(26f))
            EM_WALLPAPER -> drawIconWallpaper(c, ix, cy, dp(26f))
            EM_PAGES -> drawIconPages(c, ix, cy, dp(26f))
        }

        c.drawText(
            emLabels[i],
            row.left + dp(62f),
            cy - (fm.ascent + fm.descent) / 2f,
            menu.text
        )
    }
}

// Toques con el menú de "Edit" abierto: tocar una fila la ejecuta,
// tocar fuera lo cierra
internal fun HomeView.handleEditMenuTouch(e: MotionEvent): Boolean {
    if (e.actionMasked == MotionEvent.ACTION_UP) {
        var picked = -1

        if (editMenuRect.contains(e.x, e.y)) {
            for (i in editMenuRows.indices) {
                if (editMenuRows[i].contains(e.x, e.y)) picked = i
            }
        }

        editMenuOpen = false
        invalidate()

        when (picked) {
            EM_WALLPAPER -> {
                try {
                    act.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SET_WALLPAPER),
                            "Edit Wallpaper"
                        )
                    )
                } catch (ex: Exception) {
                    Toast.makeText(
                        act,
                        "No se pudo abrir el fondo de pantalla",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            EM_ADD_WIDGET,
            EM_CUSTOMIZE,
            EM_PAGES -> {
                Toast.makeText(
                    act,
                    emLabels[picked] + ": próximamente",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    } else if (e.actionMasked == MotionEvent.ACTION_CANCEL) {
        editMenuOpen = false
        invalidate()
    }

    return true
}

// ───────────── Iconos del menú (trazos vectoriales) ─────────────

private fun HomeView.iconStroke(s: Float): Paint {
    emStroke.strokeWidth = s * 0.075f

    return emStroke
}

// Widget con un "+" en la esquina
private fun HomeView.drawIconAddWidget(
    c: Canvas,
    cx: Float,
    cy: Float,
    s: Float
) {
    val p = iconStroke(s)

    val l = cx - s * 0.46f
    val t = cy - s * 0.18f
    val bx = cx + s * 0.30f
    val by = cy - s * 0.30f
    val br = s * 0.22f

    // El cuerpo se recorta alrededor de la insignia
    c.save()

    emPath.reset()
    emPath.addCircle(bx, by, br + s * 0.09f, Path.Direction.CW)
    c.clipOutPath(emPath)

    emRect.set(l, t, l + s * 0.80f, t + s * 0.62f)
    c.drawRoundRect(emRect, s * 0.15f, s * 0.15f, p)

    c.restore()

    // Cuadrito interior
    emRect.set(l + s * 0.13f, t + s * 0.13f, l + s * 0.29f, t + s * 0.29f)
    c.drawRoundRect(emRect, s * 0.04f, s * 0.04f, emFill)

    // Insignia
    c.drawCircle(bx, by, br, emFill)

    emWhite.strokeWidth = s * 0.07f

    val h = br * 0.5f

    c.drawLine(bx - h, by, bx + h, by, emWhite)
    c.drawLine(bx, by - h, bx, by + h, emWhite)
}

// Pantalla de apps con una brocha
private fun HomeView.drawIconCustomize(
    c: Canvas,
    cx: Float,
    cy: Float,
    s: Float
) {
    val p = iconStroke(s)

    val l = cx - s * 0.20f
    val t = cy - s * 0.46f

    emRect.set(l, t, l + s * 0.56f, t + s * 0.92f)
    c.drawRoundRect(emRect, s * 0.10f, s * 0.10f, p)

    // Cuadrícula de puntos
    val d = s * 0.035f

    for (r in 0..2) {
        for (k in 0..2) {
            c.drawCircle(
                l + s * 0.16f + k * s * 0.12f,
                t + s * 0.17f + r * s * 0.12f,
                d,
                emFill
            )
        }
    }

    // Brocha
    emStroke.strokeWidth = s * 0.15f
    c.drawLine(
        cx - s * 0.05f,
        cy + s * 0.10f,
        cx - s * 0.20f,
        cy + s * 0.27f,
        emStroke
    )

    c.drawCircle(cx - s * 0.30f, cy + s * 0.37f, s * 0.10f, emFill)
}

// Flor de ocho pétalos
private fun HomeView.drawIconWallpaper(
    c: Canvas,
    cx: Float,
    cy: Float,
    s: Float
) {
    val p = iconStroke(s)

    for (i in 0 until 8) {
        c.save()
        c.rotate(i * 45f, cx, cy)

        emRect.set(
            cx - s * 0.10f,
            cy - s * 0.46f,
            cx + s * 0.10f,
            cy - s * 0.04f
        )

        c.drawOval(emRect, p)
        c.restore()
    }

    c.drawCircle(cx, cy, s * 0.06f, emFill)
}

// Dos pantallas superpuestas
private fun HomeView.drawIconPages(
    c: Canvas,
    cx: Float,
    cy: Float,
    s: Float
) {
    val p = iconStroke(s)

    val w = s * 0.50f
    val h = s * 0.80f

    val fl = cx - s * 0.36f
    val ft = cy - s * 0.46f

    // Pantalla de atrás, recortada por la de delante
    c.save()

    emRect.set(
        fl - s * 0.05f,
        ft - s * 0.05f,
        fl + w + s * 0.05f,
        ft + h + s * 0.05f
    )

    emPath.reset()
    emPath.addRoundRect(emRect, s * 0.12f, s * 0.12f, Path.Direction.CW)
    c.clipOutPath(emPath)

    emRect.set(fl + s * 0.20f, ft + s * 0.14f, fl + s * 0.20f + w, ft + s * 0.14f + h)
    c.drawRoundRect(emRect, s * 0.10f, s * 0.10f, p)

    c.restore()

    // Pantalla de delante con puntos
    emRect.set(fl, ft, fl + w, ft + h)
    c.drawRoundRect(emRect, s * 0.10f, s * 0.10f, p)

    val d = s * 0.032f

    for (r in 0..2) {
        for (k in 0..2) {
            c.drawCircle(
                fl + s * 0.13f + k * s * 0.12f,
                ft + s * 0.15f + r * s * 0.12f,
                d,
                emFill
            )
        }
    }
}
