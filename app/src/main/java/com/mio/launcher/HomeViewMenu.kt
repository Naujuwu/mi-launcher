package com.mio.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Process
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.min

internal const val MENU_SHORTCUT = 0
internal const val MENU_EDIT = 1
internal const val MENU_REMOVE = 2
internal const val MENU_HIDE = 3
internal const val MENU_UNHIDE = 4
internal const val MENU_RENAME = 5
internal const val MENU_REMOVE_FOLDER = 6

internal class MenuItem(
    val label: String,
    val kind: Int,
    val shortcut: ShortcutInfo? = null,
    val icon: Drawable? = null
)

internal class MenuState(density: Float) {
    var open = false

    // El dedo que abrió el menú sigue pulsado
    var gesture = false

    var pkg: String? = null
    var inLibrary = false
    var showLabel = true

    val icon = RectF()
    val panel = RectF()
    val rows = ArrayList<RectF>()
    var items: List<MenuItem> = emptyList()

    val dim = Paint().apply {
        color = 0x4D000000
    }

    val panelFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEBF3F6FA.toInt()
    }

    val panelBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = density
    }

    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF111111.toInt()
        textSize = 17f * density
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    val textRed = Paint(text).apply {
        color = 0xFFE53935.toInt()
    }

    val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF111111.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeCap = Paint.Cap.ROUND
    }

    val glyphRed = Paint(glyph).apply {
        color = 0xFFE53935.toInt()
    }

    val glyphBold = Paint(glyph).apply {
        strokeWidth = 3.2f * density
    }
}

// ───────────── Abrir / cerrar ─────────────

private fun HomeView.menuShortcuts(pkg: String): List<MenuItem> {
    val la = act.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
        ?: return emptyList()

    return try {
        if (!la.hasShortcutHostPermission()) return emptyList()

        val query = LauncherApps.ShortcutQuery()
            .setPackage(pkg)
            .setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
            )

        val dpi = resources.displayMetrics.densityDpi

        (la.getShortcuts(query, Process.myUserHandle()) ?: emptyList())
            .filter { it.isEnabled && it.shortLabel != null }
            .sortedBy { it.rank }
            .take(4)
            .map {
                MenuItem(
                    it.shortLabel.toString(),
                    MENU_SHORTCUT,
                    it,
                    la.getShortcutIconDrawable(it, dpi)
                )
            }
    } catch (e: Exception) {
        emptyList()
    }
}

// Menú de una app de las páginas de inicio o del dock
internal fun HomeView.openHomeMenu(pkg: String) {
    val r = RectF()

    if (pressInDock) {
        val cx = dockLeft + (pressIndex + 0.5f) * dockPitch
        val top = dockRect.centerY() - dockIcon / 2f

        r.set(cx - dockIcon / 2f, top, cx + dockIcon / 2f, top + dockIcon)
    } else {
        val col = pressIndex % cols
        val row = pressIndex / cols

        val cx = gridLeft + (col + 0.5f) * cellW

        val top = gridTop +
            row * cellH +
            (cellH - iconSize - dp(18f)) / 2f

        r.set(cx - iconSize / 2f, top, cx + iconSize / 2f, top + iconSize)
    }

    openAppMenu(pkg, r, false, !pressInDock)
}

internal fun HomeView.openAppMenu(
    pkg: String,
    icon: RectF,
    inLibrary: Boolean,
    showLabel: Boolean
) {
    val list = ArrayList<MenuItem>()

    if (store.isFolderSlot(pkg)) {
        // Carpeta: Rename, Edit Home Screen y Remove Folder
        list.add(MenuItem("Rename", MENU_RENAME))
        list.add(MenuItem("Edit Home Screen", MENU_EDIT))
        list.add(MenuItem("Remove Folder", MENU_REMOVE_FOLDER))
    } else {
        list.addAll(menuShortcuts(pkg))

        if (inLibrary) {
            if (libHidden().contains(pkg)) {
                list.add(MenuItem("Unhide App", MENU_UNHIDE))
            } else {
                list.add(MenuItem("Hide App", MENU_HIDE))
            }
        } else {
            list.add(MenuItem("Edit Home Screen", MENU_EDIT))
        }

        list.add(MenuItem("Remove App", MENU_REMOVE))
    }

    menu.items = list
    menu.pkg = pkg
    menu.inLibrary = inLibrary
    menu.showLabel = showLabel
    menu.icon.set(icon)

    // Posición del panel: debajo del icono, o encima si no cabe
    val rowH = dp(54f)
    val panelW = min(width * 0.64f, dp(300f))
    val panelH = rowH * list.size + dp(12f)
    val margin = dp(16f)

    val labelGap = if (showLabel) dp(26f) else dp(12f)

    var top = icon.bottom + labelGap

    if (top + panelH > height - bottomInset - margin) {
        top = icon.top - dp(12f) - panelH
    }

    if (top < topInset + dp(8f)) {
        top = topInset + dp(8f)
    }

    val left = (icon.centerX() - panelW / 2f)
        .coerceIn(margin, width - margin - panelW)

    menu.panel.set(left, top, left + panelW, top + panelH)

    menu.rows.clear()

    for (i in list.indices) {
        val y = top + dp(6f) + i * rowH

        menu.rows.add(RectF(left, y, left + panelW, y + rowH))
    }

    menu.open = true
    menu.gesture = true

    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    invalidate()
}

internal fun HomeView.closeAppMenu() {
    menu.open = false
    menu.gesture = false
    menu.pkg = null

    invalidate()
}

// ───────────── Toques ─────────────

internal fun HomeView.handleMenuTouch(e: MotionEvent): Boolean {
    if (menu.gesture) {
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val moved = abs(e.x - downX) > touchSlop ||
                    abs(e.y - downY) > touchSlop

                if (moved) menuHandoff(e)
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                menu.gesture = false
                mode = MODE_NONE
                libReleaseTracker()
            }
        }

        return true
    }

    if (e.actionMasked == MotionEvent.ACTION_UP) {
        menuTap(e.x, e.y)
    }

    return true
}

// El dedo se mueve con el menú abierto: se cierra y empieza el arrastre
private fun HomeView.menuHandoff(e: MotionEvent) {
    val pkg = menu.pkg
    val fromLibrary = menu.inLibrary

    closeAppMenu()

    lastX = e.x
    lastY = e.y

    if (!fromLibrary && pkg != null) {
        startDrag(pkg)
    }
}

private fun HomeView.menuTap(x: Float, y: Float) {
    var picked = -1

    if (menu.panel.contains(x, y)) {
        for (i in menu.rows.indices) {
            if (menu.rows[i].contains(x, y)) picked = i
        }
    }

    val item = menu.items.getOrNull(picked)
    val pkg = menu.pkg

    closeAppMenu()

    if (item == null || pkg == null) return

    when (item.kind) {
        MENU_SHORTCUT -> {
            try {
                val la = act.getSystemService(Context.LAUNCHER_APPS_SERVICE)
                    as LauncherApps

                item.shortcut?.let {
                    la.startShortcut(it, null, null)
                }
            } catch (e: Exception) {
                // sin permiso para lanzar el atajo
            }
        }

        MENU_EDIT -> {
            editMode = true
            invalidate()
        }

        MENU_REMOVE -> {
            try {
                act.startActivity(
                    Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))
                )
            } catch (e: Exception) {
                // no se puede desinstalar
            }
        }

        MENU_RENAME -> {
            store.folderIdFromSlot(pkg)?.let { showRenameFolderDialog(it) }
        }

        MENU_REMOVE_FOLDER -> removeFolder(pkg)

        MENU_HIDE -> libHide(pkg)

        MENU_UNHIDE -> libUnhide(pkg)
    }
}

// ───────────── Dibujo ─────────────

private fun menuFit(text: String, p: Paint, maxW: Float): String {
    if (p.measureText(text) <= maxW) return text

    var s = text

    while (s.isNotEmpty() && p.measureText(s + "…") > maxW) {
        s = s.dropLast(1)
    }

    return s + "…"
}

internal fun HomeView.drawAppMenu(c: Canvas) {
    val pkg = menu.pkg ?: return

    c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), menu.dim)

    // Icono levantado, nítido sobre el fondo desenfocado
    val r = menu.icon
    val app = apps[pkg]

    if (store.isFolderSlot(pkg)) {
        drawSlot(c, pkg, r.left, r.top, r.width(), menu.showLabel)
    } else if (app != null) {
        if (r.width() >= iconSize * 0.8f) {
            drawSlot(c, pkg, r.left, r.top, r.width(), menu.showLabel)
        } else {
            c.drawBitmap(app.icon, null, r, iconPaint)
        }
    }

    // Panel
    val rad = dp(26f)

    c.drawRoundRect(menu.panel, rad, rad, menu.panelFill)
    c.drawRoundRect(menu.panel, rad, rad, menu.panelBorder)

    for (i in menu.items.indices) {
        val item = menu.items[i]
        val row = menu.rows[i]

        val red = item.kind == MENU_REMOVE ||
            item.kind == MENU_REMOVE_FOLDER
        val tp = if (red) menu.textRed else menu.text
        val gp = if (red) menu.glyphRed else menu.glyph

        val cy = row.centerY()
        val ix = row.left + dp(33f)

        when (item.kind) {
            MENU_SHORTCUT -> {
                item.icon?.let { d ->
                    val half = dp(13f).toInt()

                    d.setBounds(
                        ix.toInt() - half,
                        cy.toInt() - half,
                        ix.toInt() + half,
                        cy.toInt() + half
                    )

                    d.draw(c)
                }
            }

            MENU_EDIT -> {
                val phone = RectF(
                    ix - dp(8f),
                    cy - dp(12f),
                    ix + dp(8f),
                    cy + dp(12f)
                )

                c.drawRoundRect(phone, dp(3f), dp(3f), gp)

                c.drawLine(
                    ix - dp(3f),
                    cy + dp(8f),
                    ix + dp(3f),
                    cy + dp(8f),
                    gp
                )
            }

            MENU_RENAME -> {
                // Lápiz
                c.drawLine(
                    ix - dp(8f),
                    cy + dp(8f),
                    ix + dp(7f),
                    cy - dp(7f),
                    menu.glyphBold
                )
            }

            MENU_REMOVE,
            MENU_REMOVE_FOLDER -> {
                c.drawCircle(ix, cy, dp(11f), gp)

                c.drawLine(
                    ix - dp(5.5f),
                    cy,
                    ix + dp(5.5f),
                    cy,
                    gp
                )
            }

            MENU_HIDE,
            MENU_UNHIDE -> {
                val eye = RectF(
                    ix - dp(12f),
                    cy - dp(7f),
                    ix + dp(12f),
                    cy + dp(7f)
                )

                c.drawOval(eye, gp)
                c.drawCircle(ix, cy, dp(3f), gp)

                if (item.kind == MENU_HIDE) {
                    c.drawLine(
                        ix - dp(10f),
                        cy + dp(10f),
                        ix + dp(10f),
                        cy - dp(10f),
                        gp
                    )
                }
            }
        }

        val fm = tp.fontMetrics

        c.drawText(
            menuFit(item.label, tp, row.right - row.left - dp(80f)),
            row.left + dp(66f),
            cy - (fm.ascent + fm.descent) / 2f,
            tp
        )
    }
}

// Botón "Done" para salir del modo de edición
internal fun HomeView.drawEditDone(c: Canvas) {
    val w = dp(72f)
    val h = dp(32f)

    val right = width - dp(20f)
    val top = topInset + dp(8f)

    editDoneRect.set(right - w, top, right, top + h)

    c.drawRoundRect(editDoneRect, h / 2f, h / 2f, menu.panelFill)
    c.drawRoundRect(editDoneRect, h / 2f, h / 2f, menu.panelBorder)

    val label = "Done"
    val fm = menu.text.fontMetrics

    c.drawText(
        label,
        editDoneRect.centerX() - menu.text.measureText(label) / 2f,
        editDoneRect.centerY() - (fm.ascent + fm.descent) / 2f,
        menu.text
    )
}

// Quita la carpeta: sus apps vuelven a las páginas de inicio
internal fun HomeView.removeFolder(slot: String) {
    val id = store.folderIdFromSlot(slot) ?: return

    for (page in store.pages) {
        for (i in page.indices) {
            if (page[i] == slot) page[i] = null
        }
    }

    for (i in store.dock.indices) {
        if (store.dock[i] == slot) store.dock[i] = null
    }

    store.folders.remove(id)
    store.save()

    reloadApps()
}
