package com.mio.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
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
internal const val MENU_ADDHOME = 7
internal const val MENU_LOCK = 8
internal const val MENU_PRIORITIZE = 9
internal const val MENU_CANCEL_DL = 10
internal const val MENU_SHARE = 11

// Fila de tamaños del menú (estilo iOS 26): la app y sus widgets
internal const val SZ_APP = 0
internal const val SZ_SMALL = 1
internal const val SZ_MEDIUM = 2
internal const val SZ_LARGE = 3

// Botones del diálogo de Remove App
internal const val ALERT_DELETE = 0
internal const val ALERT_OFFHOME = 1
internal const val ALERT_CANCEL = 2
internal const val ALERT_HIDE = 3
internal const val ALERT_LOCK = 4
internal const val ALERT_LOCK_HIDE = 5
internal const val ALERT_REMOVE_FOLDER = 6

private val lockBluePill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF0A84FF.toInt()
}

internal class AlertBtn(
    val label: String,
    val kind: Int,
    val color: Int,
    val bold: Boolean
) {
    val rect = RectF()
}

internal class MenuItem(
    val label: String,
    val kind: Int,
    val shortcut: ShortcutInfo? = null,
    val icon: Drawable? = null
)

internal class MenuState(density: Float, val ios: IosColors) {
    var open = false

    // El dedo que abrió el menú sigue pulsado
    var gesture = false

    var pkg: String? = null
    var inLibrary = false
    var showLabel = true

    // La app del menú está dentro de una carpeta abierta
    var fromFolder = false

    // Casilla de la app en las páginas de inicio (para convertirla en widget)
    var srcPage = -1
    var srcIndex = -1

    // Fila de tamaños: app + widgets que ofrece la app
    val sizeBtns = ArrayList<RectF>()
    val sizeKinds = ArrayList<Int>()

    // Diálogo de Remove App (estilo iOS)
    var alert = false
    var alertTitle = ""
    var alertTitleLines: List<String> = emptyList()
    var alertLines: List<String> = emptyList()
    val alertBtns = ArrayList<AlertBtn>()
    val alertPanel = RectF()

    // Diálogo ancho de widgets/pilas (Cancel | Remove lado a lado).
    // alertAction se ejecuta al pulsar el botón de confirmar
    var alertAction: (() -> Unit)? = null
    var alertWide = false
    var alertScale = 1f

    val icon = RectF()
    val panel = RectF()
    val rows = ArrayList<RectF>()
    var items: List<MenuItem> = emptyList()

    val dim = Paint().apply {
        color = ios.menuDim
    }

    val panelFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ios.menuFill
    }

    // Cristal del menú (con degradado, se ajusta al abrir)
    val panelGlass = Paint(Paint.ANTI_ALIAS_FLAG)

    val panelBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ios.menuBorder
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }

    val alertTitleText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ios.label
        textSize = 18f * density
        textAlign = Paint.Align.LEFT
        typeface = SfFont.bold()
    }

    val alertBodyText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ios.alertBody
        textSize = 14f * density
        textAlign = Paint.Align.LEFT
        typeface = SfFont.regular()
    }

    val alertBtnText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 16f * density
        textAlign = Paint.Align.CENTER
    }

    // iOS 26: cristal del diálogo, borde de brillo y botones tipo píldora
    val alertDim = Paint().apply {
        color = ios.alertDim
    }

    val alertGlass = Paint(Paint.ANTI_ALIAS_FLAG)

    val alertRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }

    val alertPillFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ios.alertPill
    }

    val alertPillCancel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ios.alertPillCancel
    }

    // Botones del diálogo ancho: gris translúcido, iguales los dos
    val alertPillWide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ios.alertPillWide
    }

    // Botón "−" del modo de edición (cristal gris con borde claro)
    val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x8CA9B1BC.toInt()
    }

    val badgeRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.3f * density
    }

    val badgeMinus = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        strokeCap = Paint.Cap.ROUND
    }

    val alertDivider = Paint().apply {
        color = ios.alertDivider
        strokeWidth = density
    }

    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ios.label
        textSize = 17f * density
        typeface = SfFont.regular()
    }

    val textRed = Paint(text).apply {
        color = ios.red
    }

    val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ios.label
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeCap = Paint.Cap.ROUND
    }

    val glyphRed = Paint(glyph).apply {
        color = ios.red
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

    openAppMenu(pkg, r, false, !pressInDock, withSizes = !pressInDock)

    // Casilla de origen: el widget que se elija ocupará su sitio
    menu.srcPage = if (pressInDock) -1 else currentPage
    menu.srcIndex = if (pressInDock) -1 else pressIndex
}

// Menú de una app dentro de una carpeta abierta
internal fun HomeView.openFolderAppMenu(pkg: String, index: Int) {
    folderPanelGeometry()

    val i = index - folderPage * 9
    val col = i % 3
    val row = i / 3

    val size = folderIconSize()

    val cx = folderPanel.left +
        folderPanel.width() * 0.20f +
        col * folderPanel.width() * 0.30f

    val top = folderGridTop() + row * folderCellH()

    openAppMenu(
        pkg,
        RectF(cx - size / 2f, top, cx + size / 2f, top + size),
        false,
        false,
        true
    )
}

internal fun HomeView.openAppMenu(
    pkg: String,
    icon: RectF,
    inLibrary: Boolean,
    showLabel: Boolean,
    fromFolder: Boolean = false,
    withSizes: Boolean = false
) {
    val list = ArrayList<MenuItem>()

    if (store.isFolderSlot(pkg)) {
        // Carpeta: Rename, Edit Home Screen y Remove Folder
        list.add(MenuItem("Rename", MENU_RENAME))
        list.add(MenuItem("Edit Home Screen", MENU_EDIT))
        list.add(MenuItem("Remove Folder", MENU_REMOVE_FOLDER))
    } else if (isAppDownloading(pkg)) {
        // App descargándose o actualizándose: menú de iOS para ese caso
        list.add(MenuItem("Prioritize Download", MENU_PRIORITIZE))
        list.add(MenuItem("Cancel Download", MENU_CANCEL_DL))

        if (!inLibrary) {
            list.add(MenuItem("Edit Home Screen", MENU_EDIT))
        }

        list.add(MenuItem("Share App", MENU_SHARE))
        list.add(MenuItem(lockLabel(pkg), MENU_LOCK))
    } else {
        list.addAll(menuShortcuts(pkg))

        if (inLibrary) {
            val hidden = libHidden().contains(pkg)

            // "Add to Home Screen" solo para las apps ocultas; el resto se
            // arrastra al inicio manteniendo pulsado 1.6 s
            if (hidden) {
                list.add(MenuItem("Add to Home Screen", MENU_ADDHOME))
                list.add(MenuItem("Unhide App", MENU_UNHIDE))
            } else {
                list.add(MenuItem(lockLabel(pkg), MENU_LOCK))
            }
        } else {
            list.add(MenuItem("Edit Home Screen", MENU_EDIT))
            list.add(MenuItem(lockLabel(pkg), MENU_LOCK))
        }

        list.add(MenuItem("Remove App", MENU_REMOVE))
    }

    menu.items = list
    menu.pkg = pkg
    menu.inLibrary = inLibrary
    menu.showLabel = showLabel
    menu.fromFolder = fromFolder
    menu.alert = false
    menu.alertWide = false
    menu.alertAction = null
    menu.icon.set(icon)
    menu.srcPage = -1
    menu.srcIndex = -1

    // Fila de tamaños: solo si la app ofrece widgets (la app primero)
    menu.sizeKinds.clear()
    menu.sizeBtns.clear()

    var sizeH = 0f

    val downloading = !store.isFolderSlot(pkg) && list.any {
        it.kind == MENU_PRIORITIZE
    }

    if (
        withSizes &&
        !downloading &&
        !inLibrary &&
        !fromFolder &&
        !store.isFolderSlot(pkg)
    ) {
        val avail = HomeWidgetsRegistry.get(this)?.sizesFor(pkg)

        if (avail != null && avail.any { it }) {
            menu.sizeKinds.add(SZ_APP)

            for (k in 0 until 3) {
                if (avail[k]) menu.sizeKinds.add(k + 1)
            }

            sizeH = dp(62f)
        }
    }

    // Medidas del menú de iOS: filas de 43 dp, ~62 % del ancho
    val rowH = dp(43f)
    val padV = dp(9.5f)
    val panelW = min(width * 0.62f, dp(280f))
    val panelH = rowH * list.size + padV * 2f + sizeH
    val margin = dp(16f)

    // Justo debajo del icono (tapa un poco la etiqueta), o encima si no cabe
    val gap = when {
        fromFolder -> dp(30f)
        showLabel -> dp(14f)
        else -> dp(12f)
    }

    var top = icon.bottom + gap

    if (top + panelH > height - bottomInset - margin) {
        top = icon.top - dp(12f) - panelH
    }

    if (top < topInset + dp(8f)) {
        top = topInset + dp(8f)
    }

    // Alineado al borde izquierdo del icono (o al derecho si no cabe)
    var left = icon.left

    if (left + panelW > width - margin) {
        left = icon.right - panelW
    }

    left = left.coerceIn(margin, width - margin - panelW)

    menu.panel.set(left, top, left + panelW, top + panelH)

    menu.panelGlass.shader = LinearGradient(
        left,
        top,
        left + panelW,
        top + panelH,
        ios.menuGlassA,
        ios.menuGlassB,
        Shader.TileMode.CLAMP
    )

    menu.rows.clear()

    for (i in list.indices) {
        val y = top + padV + i * rowH

        menu.rows.add(RectF(left, y, left + panelW, y + rowH))
    }

    // Botones de la fila de tamaños, debajo de las opciones
    if (menu.sizeKinds.isNotEmpty()) {
        val n = menu.sizeKinds.size
        val each = (panelW - dp(24f)) / n
        val inset = if (n >= 4) dp(4f) else dp(8f)
        val rowsBottom = top + padV + rowH * list.size

        for (i in 0 until n) {
            val l = left + dp(12f) + i * each

            menu.sizeBtns.add(
                RectF(
                    l + inset,
                    rowsBottom + dp(4f),
                    l + each - inset,
                    rowsBottom + sizeH - dp(4f)
                )
            )
        }
    }

    menu.open = true
    menu.gesture = true

    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    invalidate()
    refreshWidgetLabels()
}

// Las etiquetas de los widgets se dibujan en otra capa: hay que repintarla
// cuando un menú o un diálogo cambia, o se queda con el fotograma anterior
internal fun HomeView.refreshWidgetLabels() {
    HomeWidgetsRegistry.get(this)?.root?.dragOverlay?.invalidate()
}

internal fun HomeView.closeAppMenu() {
    menu.open = false
    menu.gesture = false
    menu.alert = false
    menu.alertWide = false
    menu.alertAction = null
    menu.fromFolder = false
    menu.pkg = null

    invalidate()
    refreshWidgetLabels()
}

// ───────────── Toques ─────────────

internal fun HomeView.handleMenuTouch(e: MotionEvent): Boolean {
    if (menu.gesture) {
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val x0 = if (menu.fromFolder) folderDownX else downX
                val y0 = if (menu.fromFolder) folderDownY else downY

                val moved = abs(e.x - x0) > touchSlop ||
                    abs(e.y - y0) > touchSlop

                if (moved) menuHandoff(e)
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                ui.removeCallbacks(editHold)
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
    val fromFolder = menu.fromFolder

    ui.removeCallbacks(editHold)
    closeAppMenu()

    if (fromFolder && pkg != null) {
        // Arrastre dentro de la carpeta abierta
        folderDragPkg = pkg
        dragX = e.x
        dragY = e.y
        mode = MODE_FOLDER

        invalidate()

        return
    }

    lastX = e.x
    lastY = e.y

    if (!fromLibrary && pkg != null) {
        startDrag(pkg)
    }
}

private fun HomeView.menuTap(x: Float, y: Float) {
    if (menu.alert) {
        alertTap(x, y)
        return
    }

    var picked = -1

    if (menu.panel.contains(x, y)) {
        // Fila de tamaños: la app se queda como está o se vuelve widget
        for (i in menu.sizeBtns.indices) {
            if (!menu.sizeBtns[i].contains(x, y)) continue

            val kind = menu.sizeKinds[i]
            val p = menu.pkg
            val page = menu.srcPage
            val idx = menu.srcIndex

            closeAppMenu()

            if (kind != SZ_APP && p != null) {
                HomeWidgetsRegistry.get(this)
                    ?.convertAppToWidget(p, page, idx, kind - 1)
            }

            return
        }

        for (i in menu.rows.indices) {
            if (menu.rows[i].contains(x, y)) picked = i
        }
    }

    val item = menu.items.getOrNull(picked)
    val pkg = menu.pkg

    // Remove App abre el diálogo, sin cerrar el menú
    if (item != null && pkg != null && item.kind == MENU_REMOVE) {
        showRemoveAlert(pkg)
        return
    }

    // Remove Folder abre el mismo diálogo que el "−" del modo de edición,
    // sin cerrar el menú
    if (item != null && pkg != null && item.kind == MENU_REMOVE_FOLDER) {
        openFolderRemoveAlert(pkg)
        return
    }

    // Require Face ID abre su diálogo de confirmación, sin cerrar el menú
    if (
        item != null &&
        pkg != null &&
        item.kind == MENU_LOCK &&
        !isAppLocked(pkg)
    ) {
        showLockAlert(pkg)
        return
    }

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

        MENU_RENAME -> {
            store.folderIdFromSlot(pkg)?.let { showRenameFolderDialog(it) }
        }

        MENU_REMOVE_FOLDER -> removeFolder(pkg)

        MENU_HIDE -> {
            if (openFolderId != null) closeFolder()
            libHide(pkg)
        }

        MENU_LOCK -> toggleAppLock(pkg)

        MENU_PRIORITIZE -> prioritizeDownload(pkg)

        MENU_CANCEL_DL -> cancelDownload(pkg)

        MENU_SHARE -> shareApp(pkg)

        MENU_UNHIDE -> libUnhide(pkg)

        MENU_ADDHOME -> libAddToHome(pkg)
    }
}

// ───────────── Diálogo de Remove App (estilo iOS) ─────────────

private fun menuWrap(text: String, p: Paint, maxW: Float): List<String> {
    val out = ArrayList<String>()
    var line = ""

    for (word in text.split(" ")) {
        val test = if (line.isEmpty()) word else "$line $word"

        if (line.isNotEmpty() && p.measureText(test) > maxW) {
            out.add(line)
            line = word
        } else {
            line = test
        }
    }

    if (line.isNotEmpty()) out.add(line)

    return out
}

// Diálogo de Remove App abierto desde el "−" del modo de edición
internal fun HomeView.openRemoveAlert(pkg: String, withHide: Boolean) {
    menu.items = emptyList()
    menu.rows.clear()
    menu.pkg = pkg
    menu.inLibrary = false
    menu.fromFolder = false
    menu.gesture = false
    menu.open = true

    showRemoveAlert(pkg, withHide)
}

private fun HomeView.showRemoveAlert(pkg: String, withHide: Boolean = false) {
    val label = apps[pkg]?.label ?: pkg
    val blue = ios.blue
    val red = ios.red

    menu.alertBtns.clear()

    // Medidas del diálogo de apps (el de widgets las cambia)
    menu.alertWide = false
    menu.alertAction = null
    menu.alertTitleText.textSize = 18f * dp(1f)
    menu.alertBodyText.textSize = 14f * dp(1f)
    menu.alertBodyText.color = ios.alertBody
    menu.alertBtnText.textSize = 16f * dp(1f)

    val message: String

    if (menu.inLibrary) {
        menu.alertTitle = "Delete \u201c$label\u201d?"
        message = "This will delete the app and its data."

        menu.alertBtns.add(AlertBtn("Delete App", ALERT_DELETE, red, false))
        menu.alertBtns.add(AlertBtn("Cancel", ALERT_CANCEL, blue, true))
    } else {
        menu.alertTitle = "Remove \u201c$label\u201d?"
        message = "Removing from Home Screen will keep the app in your App Library."

        menu.alertBtns.add(AlertBtn("Delete App", ALERT_DELETE, red, false))
        menu.alertBtns.add(
            AlertBtn("Remove from Home Screen", ALERT_OFFHOME, blue, false)
        )

        if (withHide) {
            menu.alertBtns.add(AlertBtn("Hide App", ALERT_HIDE, blue, false))
        }

        menu.alertBtns.add(AlertBtn("Cancel", ALERT_CANCEL, blue, true))
    }

    layoutAlert(message)
}

private fun HomeView.layoutAlert(message: String) {
    val panelW = min(width * 0.72f, dp(290f))
    val pad = dp(20f)

    menu.alertLines = menuWrap(message, menu.alertBodyText, panelW - pad * 2f)

    // El título baja a otra línea si no cabe, así el nombre sale completo
    menu.alertTitleLines = menuWrap(
        menu.alertTitle,
        menu.alertTitleText,
        panelW - pad * 2f
    ).map { menuFit(it, menu.alertTitleText, panelW - pad * 2f) }

    val titleH = menu.alertTitleLines.size * dp(22f)
    val lineH = dp(18f)
    val btnH = dp(44f)
    val gap = dp(8f)
    val n = menu.alertBtns.size

    val textH = pad + titleH + dp(6f) + menu.alertLines.size * lineH + dp(16f)
    val panelH = textH + n * btnH + (n - 1) * gap + pad

    val left = (width - panelW) / 2f
    val top = height * 0.45f - panelH / 2f

    menu.alertPanel.set(left, top, left + panelW, top + panelH)

    menu.alertGlass.shader = LinearGradient(
        left,
        top,
        left + panelW,
        top + panelH,
        ios.alertGlassA,
        ios.alertGlassB,
        Shader.TileMode.CLAMP
    )

    menu.alertRim.shader = LinearGradient(
        left,
        top,
        left,
        top + panelH,
        ios.rimTop,
        ios.rimBottom,
        Shader.TileMode.CLAMP
    )

    var y = top + textH

    for (b in menu.alertBtns) {
        b.rect.set(left + pad, y, left + panelW - pad, y + btnH)
        y += btnH + gap
    }

    menu.alert = true
    invalidate()
    refreshWidgetLabels()
}

// Diálogo al pulsar el "−" de una carpeta en el modo de edición
internal fun HomeView.openFolderRemoveAlert(slot: String) {
    val name = store.getFolderFromSlot(slot)?.name ?: "Folder"
    val blue = ios.blue

    menu.items = emptyList()
    menu.rows.clear()
    menu.pkg = slot
    menu.inLibrary = false
    menu.fromFolder = false
    menu.gesture = false
    menu.open = true

    menu.alertBtns.clear()

    menu.alertWide = false
    menu.alertAction = null
    menu.alertTitleText.textSize = 18f * dp(1f)
    menu.alertBodyText.textSize = 14f * dp(1f)
    menu.alertBodyText.color = ios.alertBody
    menu.alertBtnText.textSize = 16f * dp(1f)

    menu.alertTitle = "Remove \u201c$name\u201d?"

    menu.alertBtns.add(
        AlertBtn("Remove from Home Screen", ALERT_REMOVE_FOLDER, blue, true)
    )
    menu.alertBtns.add(AlertBtn("Cancel", ALERT_CANCEL, blue, true))

    layoutAlert(
        "Removing from Home Screen will keep all apps from the folder in your App Library."
    )
}

// Diálogo de Require Face ID (estilo iOS): Require / Hide and Require / Cancel
private fun HomeView.showLockAlert(pkg: String) {
    val label = apps[pkg]?.label ?: pkg
    val blue = ios.blue

    menu.alertBtns.clear()

    menu.alertWide = false
    menu.alertAction = null
    menu.alertTitleText.textSize = 18f * dp(1f)
    menu.alertBodyText.textSize = 14f * dp(1f)
    menu.alertBodyText.color = ios.alertBody
    menu.alertBtnText.textSize = 16f * dp(1f)

    menu.alertTitle = "Require Face ID for \u201c$label\u201d?"

    menu.alertBtns.add(AlertBtn("Require Face ID", ALERT_LOCK, blue, true))
    menu.alertBtns.add(
        AlertBtn("Hide and Require Face ID", ALERT_LOCK_HIDE, blue, false)
    )
    menu.alertBtns.add(AlertBtn("Cancel", ALERT_CANCEL, blue, true))

    layoutAlert("This app will require Face ID or your passcode to open.")
}

// Diálogo de confirmación ancho (iOS 26): título, texto y dos píldoras
// Cancel | Remove. Se usa al quitar un widget o una pila de widgets
internal fun HomeView.openConfirmAlert(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit
) {
    menu.items = emptyList()
    menu.rows.clear()
    menu.pkg = null
    menu.inLibrary = false
    menu.fromFolder = false
    menu.gesture = false
    menu.open = true

    // Todas las medidas salen de la captura de referencia (1179 px de ancho)
    val s = width / 1179f

    menu.alertWide = true
    menu.alertScale = s
    menu.alertAction = onConfirm
    menu.alertTitle = title

    menu.alertTitleText.textSize = 50f * s
    menu.alertBodyText.textSize = 42f * s
    menu.alertBodyText.color = ios.alertBodyWide
    menu.alertBtnText.textSize = 48f * s

    val panelW = 960f * s
    val textPad = 92f * s
    val btnPad = 48f * s
    val btnGap = 24f * s
    val btnW = (panelW - btnPad * 2f - btnGap) / 2f
    val btnH = 142f * s

    menu.alertLines = menuWrap(message, menu.alertBodyText, panelW - textPad * 2f)

    // Un título largo (nombre de widget) pasa a varias líneas en vez de
    // salirse del panel; el texto de abajo baja lo mismo
    menu.alertTitleLines = menuWrap(title, menu.alertTitleText, panelW - textPad * 2f)

    val titleExtra = (menu.alertTitleLines.size - 1).coerceAtLeast(0) * 60f * s

    val lastBase = 194f * s + titleExtra + (menu.alertLines.size - 1) * 60f * s
    val btnTop = lastBase + 132f * s
    val panelH = btnTop + btnH + 48f * s

    val left = (width - panelW) / 2f
    val top = height * 0.514f - panelH / 2f

    menu.alertPanel.set(left, top, left + panelW, top + panelH)

    menu.alertGlass.shader = LinearGradient(
        left,
        top,
        left + panelW,
        top + panelH,
        ios.alertWideGlassA,
        ios.alertWideGlassB,
        Shader.TileMode.CLAMP
    )

    menu.alertRim.shader = LinearGradient(
        left,
        top,
        left,
        top + panelH,
        ios.rimTop,
        ios.rimBottom,
        Shader.TileMode.CLAMP
    )

    val blue = ios.blue
    val red = ios.red

    menu.alertBtns.clear()

    val cancel = AlertBtn("Cancel", ALERT_CANCEL, blue, false)
    val confirm = AlertBtn(confirmLabel, ALERT_DELETE, red, false)

    cancel.rect.set(left + btnPad, top + btnTop, left + btnPad + btnW, top + btnTop + btnH)

    confirm.rect.set(
        left + panelW - btnPad - btnW,
        top + btnTop,
        left + panelW - btnPad,
        top + btnTop + btnH
    )

    menu.alertBtns.add(cancel)
    menu.alertBtns.add(confirm)

    menu.alert = true
    invalidate()
    refreshWidgetLabels()
}

private fun HomeView.alertTap(x: Float, y: Float) {
    // Diálogo de widgets: solo el botón de confirmar ejecuta la acción
    val action = menu.alertAction

    if (action != null) {
        var confirmed = false

        for (b in menu.alertBtns) {
            if (b.kind == ALERT_DELETE && b.rect.contains(x, y)) confirmed = true
        }

        closeAppMenu()

        if (confirmed) action()

        return
    }

    val pkg = menu.pkg
    val fromLibrary = menu.inLibrary

    var kind = ALERT_CANCEL

    for (b in menu.alertBtns) {
        if (b.rect.contains(x, y)) kind = b.kind
    }

    closeAppMenu()

    if (pkg == null) return

    when (kind) {
        ALERT_DELETE -> {
            try {
                act.startActivity(
                    Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))
                )
            } catch (e: Exception) {
                // no se puede desinstalar
            }
        }

        ALERT_OFFHOME -> {
            if (openFolderId != null) closeFolder()
            libRemoveFromHome(pkg)
        }

        ALERT_HIDE -> {
            if (openFolderId != null) closeFolder()
            libHide(pkg)
        }

        ALERT_REMOVE_FOLDER -> removeFolder(pkg)

        ALERT_LOCK -> setAppLocked(pkg, true)

        ALERT_LOCK_HIDE -> {
            setAppLocked(pkg, true)
            if (openFolderId != null) closeFolder()
            libHide(pkg)
        }
    }
}

// Panel de los diálogos de confirmación en Liquid Glass: refracta el inicio
// (apps, widgets, dock) que queda detrás. El oscurecido del diálogo también
// cubre el cristal para que case con el resto de la pantalla. Sin cristal,
// el panel plano de siempre.
private fun HomeView.drawAlertPanel(c: Canvas, p: RectF, rad: Float) {
    if (drawGlassSurface(c, p, rad)) {
        c.drawRoundRect(p, rad, rad, menu.alertDim)

        val oldAlpha = menu.alertGlass.alpha

        menu.alertGlass.alpha = GLASS_VEIL_ALPHA
        c.drawRoundRect(p, rad, rad, menu.alertGlass)
        menu.alertGlass.alpha = oldAlpha
    } else {
        c.drawRoundRect(p, rad, rad, menu.alertGlass)
        c.drawRoundRect(p, rad, rad, menu.alertRim)
    }
}

private fun HomeView.drawWideAlert(c: Canvas) {
    val s = menu.alertScale
    val p = menu.alertPanel
    val rad = 110f * s

    drawAlertPanel(c, p, rad)

    for (i in menu.alertTitleLines.indices) {
        c.drawText(
            menu.alertTitleLines[i],
            p.left + 92f * s,
            p.top + 115f * s + i * 60f * s,
            menu.alertTitleText
        )
    }

    val titleExtra = (menu.alertTitleLines.size - 1).coerceAtLeast(0) * 60f * s

    for (i in menu.alertLines.indices) {
        c.drawText(
            menu.alertLines[i],
            p.left + 92f * s,
            p.top + 194f * s + titleExtra + i * 60f * s,
            menu.alertBodyText
        )
    }

    val tp = menu.alertBtnText

    tp.typeface = SfFont.medium()

    val fm = tp.fontMetrics

    for (b in menu.alertBtns) {
        val h = b.rect.height() / 2f

        c.drawRoundRect(b.rect, h, h, menu.alertPillWide)

        tp.color = if (b.kind == ALERT_DELETE) ios.red else ios.label

        c.drawText(
            b.label,
            b.rect.centerX(),
            b.rect.centerY() - (fm.ascent + fm.descent) / 2f,
            tp
        )
    }
}

private fun HomeView.drawRemoveAlert(c: Canvas) {
    c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), menu.alertDim)

    if (menu.alertWide) {
        drawWideAlert(c)
        return
    }

    val rad = dp(32f)
    val p = menu.alertPanel
    val pad = dp(20f)

    drawAlertPanel(c, p, rad)

    for (i in menu.alertTitleLines.indices) {
        c.drawText(
            menu.alertTitleLines[i],
            p.left + pad,
            p.top + pad + dp(17f) + i * dp(22f),
            menu.alertTitleText
        )
    }

    val titleH = menu.alertTitleLines.size * dp(22f)

    for (i in menu.alertLines.indices) {
        c.drawText(
            menu.alertLines[i],
            p.left + pad,
            p.top + pad + titleH + dp(6f) + dp(13f) + i * dp(18f),
            menu.alertBodyText
        )
    }

    for (b in menu.alertBtns) {
        val h = b.rect.height() / 2f
        val fill = when (b.kind) {
            ALERT_LOCK, ALERT_REMOVE_FOLDER -> lockBluePill.also { it.color = ios.blue }
            ALERT_CANCEL -> menu.alertPillCancel
            else -> menu.alertPillFill
        }

        c.drawRoundRect(b.rect, h, h, fill)

        val tp = menu.alertBtnText

        // Texto negro; rojo en la acción destructiva; blanco sobre el botón azul
        tp.color = when (b.kind) {
            ALERT_DELETE -> ios.red
            ALERT_LOCK, ALERT_REMOVE_FOLDER -> ios.onTint
            else -> ios.label
        }
        tp.typeface = SfFont.medium()

        val fm = tp.fontMetrics

        c.drawText(
            b.label,
            b.rect.centerX(),
            b.rect.centerY() - (fm.ascent + fm.descent) / 2f,
            tp
        )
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
    // Diálogo de Remove (app, widget o pila): solo se ve el diálogo
    if (menu.alert) {
        drawRemoveAlert(c)
        return
    }

    val pkg = menu.pkg ?: return

    // Sin desenfoque ni oscurecido: el icono pulsado crece un poco
    val r = menu.icon
    val app = apps[pkg]

    c.save()
    c.scale(1.08f, 1.08f, r.centerX(), r.centerY())

    if (store.isFolderSlot(pkg)) {
        drawSlot(c, pkg, r.left, r.top, r.width(), false)
    } else if (app != null) {
        if (r.width() >= iconSize * 0.8f) {
            drawSlot(c, pkg, r.left, r.top, r.width(), false)
        } else {
            c.drawBitmap(app.icon, null, r, iconPaint)
        }
    }

    c.restore()

    // Panel de cristal
    val rad = dp(28f)

    val glassOk = drawGlassSurface(c, menu.panel, rad)

    if (glassOk) {
        // Velo encima del cristal para leer el texto
        val oldAlpha = menu.panelGlass.alpha
        menu.panelGlass.alpha = GLASS_VEIL_ALPHA
        c.drawRoundRect(menu.panel, rad, rad, menu.panelGlass)
        menu.panelGlass.alpha = oldAlpha
    } else {
        c.drawRoundRect(menu.panel, rad, rad, menu.panelGlass)
        c.drawRoundRect(menu.panel, rad, rad, menu.panelBorder)
    }

    for (i in menu.items.indices) {
        val item = menu.items[i]
        val row = menu.rows[i]

        val red = item.kind == MENU_REMOVE ||
            item.kind == MENU_REMOVE_FOLDER
        val tp = if (red) menu.textRed else menu.text
        val glyphColor = if (red) ios.red else ios.label

        val cy = row.centerY()
        val ix = row.left + dp(36f)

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
                SfSymbols.draw(c, "square.grid.2x2.fill", ix, cy, dp(20f), glyphColor)
            }

            MENU_RENAME -> {
                SfSymbols.draw(c, "pencil", ix, cy, dp(20f), glyphColor, 255, 0.11f)
            }

            MENU_REMOVE,
            MENU_REMOVE_FOLDER -> {
                SfSymbols.draw(c, "minus.circle.fill", ix, cy, dp(23f), glyphColor)
            }

            MENU_ADDHOME -> {
                SfSymbols.draw(c, "plus", ix, cy, dp(18f), glyphColor, 255, 0.09f)
            }

            MENU_HIDE -> {
                SfSymbols.draw(c, "eye.slash.fill", ix, cy, dp(16f), glyphColor)
            }

            MENU_UNHIDE -> {
                SfSymbols.draw(c, "eye.fill", ix, cy, dp(15f), glyphColor)
            }

            MENU_LOCK -> {
                SfSymbols.draw(c, "faceid", ix, cy, dp(21f), glyphColor)
            }

            MENU_PRIORITIZE -> {
                drawPrioritizeGlyph(c, ix, cy, glyphColor)
            }

            MENU_CANCEL_DL -> {
                SfSymbols.draw(c, "xmark", ix, cy, dp(17f), glyphColor)
            }

            MENU_SHARE -> {
                SfSymbols.draw(c, "square.and.arrow.up", ix, cy, dp(20f), glyphColor)
            }
        }

        val fm = tp.fontMetrics

        c.drawText(
            menuFit(item.label, tp, row.right - row.left - dp(78f)),
            row.left + dp(62f),
            cy - (fm.ascent + fm.descent) / 2f,
            tp
        )
    }

    // Fila de tamaños: la app aparece seleccionada
    if (menu.sizeKinds.isNotEmpty()) {
        drawSizeRow(c, menu.sizeBtns, menu.sizeKinds, SZ_APP)
    }
}

// ───────────── Fila de tamaños (la comparten el menú de apps y el de widgets) ─────────────

private val szStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF111111.toInt()
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
}

private val szFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF111111.toInt()
    style = Paint.Style.FILL
}

private val szHighlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0x1F000000
}

private val szRect = RectF()

// Fila de tamaños: todo se escala con el ancho de la pantalla (1080 = 1) y NO
// depende de cuántos botones haya en la fila, así el menú de apps y el de
// widgets quedan idénticos
private const val SZ_REF_W = 1080f

// Recuadro de selección: mismo tamaño para todos los botones
private const val SZ_HL_W = 131f
private const val SZ_HL_H = 140f
private const val SZ_HL_R = 36f

// Iconos más pequeños que los de iOS y TODOS apoyados en la misma línea de
// base: app, pequeño y mediano comparten alto; el grande solo crece hacia
// arriba. Tamaños exteriores, trazo incluido
private const val SZ_UNIT = 50f
private const val SZ_MED_W = 80f
private const val SZ_LARGE_W = 54f
private const val SZ_LARGE_H = 64f
private const val SZ_STROKE = 4f

// Dibuja los botones; `selected` es el SZ_* que lleva el fondo gris
internal fun HomeView.drawSizeRow(
    c: Canvas,
    btns: List<RectF>,
    kinds: List<Int>,
    selected: Int
) {
    val u = width / SZ_REF_W

    // Colores según el modo claro / oscuro
    szStroke.color = ios.label
    szFill.color = ios.label
    szHighlight.color = ios.highlight

    for (i in btns.indices) {
        val b = btns[i]
        val kind = kinds.getOrNull(i) ?: continue

        if (kind == selected) {
            // Fijo y centrado en el botón; nunca más grande que su hueco
            val hw = minOf(SZ_HL_W * u, b.width())
            val hh = minOf(SZ_HL_H * u, b.height())
            val r = SZ_HL_R * u

            szRect.set(
                b.centerX() - hw / 2f,
                b.centerY() - hh / 2f,
                b.centerX() + hw / 2f,
                b.centerY() + hh / 2f
            )

            c.drawRoundRect(szRect, r, r, szHighlight)
        }

        // Línea de base común para los cuatro iconos
        val base = b.centerY() + SZ_UNIT * u / 2f

        if (kind == SZ_APP) {
            drawAppGlyph(c, b.centerX(), base, u)
        } else {
            drawSizeGlyph(c, b.centerX(), base, kind - 1, u)
        }
    }
}

// Icono de la app: cuadrícula 2x2 con el primer cuadro relleno
private fun drawAppGlyph(c: Canvas, cx: Float, base: Float, u: Float) {
    val total = SZ_UNIT * u
    val gap = 8f * u
    val cell = (total - gap) / 2f
    val rad = 8f * u
    val top = base - total

    szStroke.strokeWidth = SZ_STROKE * u

    val half = szStroke.strokeWidth / 2f

    for (r in 0 until 2) {
        for (col in 0 until 2) {
            val l = cx - total / 2f + col * (cell + gap)
            val t = top + r * (cell + gap)

            if (r == 0 && col == 0) {
                szRect.set(l, t, l + cell, t + cell)
                c.drawRoundRect(szRect, rad, rad, szFill)
            } else {
                szRect.set(l + half, t + half, l + cell - half, t + cell - half)
                c.drawRoundRect(szRect, rad - half, rad - half, szStroke)
            }
        }
    }
}

// Icono de tamaño: 0 pequeño, 1 mediano, 2 grande
private fun drawSizeGlyph(c: Canvas, cx: Float, base: Float, i: Int, u: Float) {
    val ow = (if (i == 0) SZ_UNIT else if (i == 1) SZ_MED_W else SZ_LARGE_W) * u
    val oh = (if (i == 2) SZ_LARGE_H else SZ_UNIT) * u

    val sw = SZ_STROKE * u
    val half = sw / 2f

    // El tamaño exterior incluye el trazo
    szRect.set(
        cx - ow / 2f + half,
        base - oh + half,
        cx + ow / 2f - half,
        base - half
    )

    szStroke.strokeWidth = sw

    c.drawRoundRect(szRect, 11f * u, 11f * u, szStroke)

    c.drawCircle(
        szRect.left + 12f * u,
        szRect.top + 12f * u,
        4.3f * u,
        szFill
    )

    val lines = if (i == 2) 3 else 1

    szStroke.strokeWidth = 3.2f * u

    for (k in 0 until lines) {
        val y = szRect.bottom - 10f * u - k * 8f * u

        c.drawLine(
            szRect.left + 10f * u,
            y,
            szRect.right - 10f * u,
            y,
            szStroke
        )
    }
}

// Botón "Done" para salir del modo de edición
internal fun HomeView.drawEditDone(c: Canvas) {
    val w = pillBtnW()
    val h = pillBtnH()

    val right = width - dp(EDIT_PILL_MARGIN_DP)
    val top = editPillTop()

    editDoneRect.set(right - w, top, right, top + h)

    if (!drawGlassSurface(c, editDoneRect, h / 2f)) {
        c.drawRoundRect(editDoneRect, h / 2f, h / 2f, menu.panelFill)
        c.drawRoundRect(editDoneRect, h / 2f, h / 2f, menu.panelBorder)
    }

    SfSymbols.drawFit(
        c,
        "checkmark",
        editDoneRect.centerX(),
        editDoneRect.centerY(),
        dp(EDIT_PILL_CHECK_BOX),
        pillGlyph(),
        255,
        0.09f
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
