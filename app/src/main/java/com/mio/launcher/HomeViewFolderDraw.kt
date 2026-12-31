package com.mio.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import com.mio.launcher.ui.IconRenderer
import kotlin.math.max
import kotlin.math.min

internal fun HomeView.drawFolderIcon(
    c: Canvas,
    slot: String,
    left: Float,
    top: Float,
    size: Float,
    glass: Boolean = true
) {
    val folder = store.getFolderFromSlot(slot) ?: return
    val rect = RectF(left, top, left + size, top + size)

    // Sombra de apoyo (vacía por dentro: no se ve a través del cristal)
    IosDepth.drawIconShadow(c, left, top, size)
    val radius = size * 0.25f

    // Cristal líquido (se dibuja dentro de las páginas: solo ve el fondo).
    // Con el canvas escalado (arrastre) no se usa. Con iconos Dark el cristal
    // lleva un tinte oscuro.
    val glassOk = glass && drawGlass(
        c, left, top, left + size, top + size, size * 0.24f,
        glassKey(GLASS_KEY_FOLDER), GLASS_WALLPAPER,
        if (darkIcons) 0x4A141416 else 0,
        squirclePath(left, top, size)
    )

    // Tinted: la carpeta lleva el mismo fondo teñido que los iconos
    if (ClearStyle.tint != 0) {
        ClearStyle.drawTinted(c, squirclePath(left, top, size), size, size, 0.8f)
    }

    // Clear Dark: velo oscuro sobre el cristal de la carpeta
    if (glassOk && clearIcons && ClearStyle.dark && ClearStyle.tint == 0) {
        ClearStyle.drawVeil(c, squirclePath(left, top, size))
    }

    if (!glassOk) {
        folderIconBgPaint.shader = LinearGradient(
            left,
            top,
            left + size,
            top + size,
            if (darkIcons) {
                intArrayOf(
                    0xF22A2A2E.toInt(),
                    0xF21E1E21.toInt(),
                    0xF2131315.toInt()
                )
            } else {
                intArrayOf(
                    0xDDF4FFFF.toInt(),
                    0xCDE5FFFF.toInt(),
                    0xBBD5F5FF.toInt()
                )
            },
            null,
            Shader.TileMode.CLAMP
        )

        c.drawPath(
            squirclePath(left, top, size),
            folderIconBgPaint
        )

        folderIconBgPaint.shader = null

        // Con iconos Dark no hay borde blanco alrededor de la carpeta
        if (!darkIcons) {
            c.drawPath(
                squirclePath(left, top, size),
                folderIconBorderPaint
            )
        }

        // Misma luz de esquinas que los iconos de las apps
        IconRenderer.cornerLight(
            c,
            squirclePath(left, top, size),
            left,
            top,
            size
        )
    }

    val padding = size * 0.13f
    val gap = size * 0.055f
    val mini = (size - padding * 2f - gap * 2f) / 3f

    for (i in 0 until min(9, folder.apps.size)) {
        val app = apps[folder.apps[i]] ?: continue
        val col = i % 3
        val row = i / 3
        val x = left + padding + col * (mini + gap)
        val y = top + padding + row * (mini + gap)

        // Clear: cada mini lleva su cuadro de cristal con borde, como en iOS
        if (clearIcons) {
            ClearStyle.drawTile(
                c, squirclePath(x, y, mini), x, y, mini, mini, false, 1f
            )
        }

        c.drawBitmap(
            if (clearIcons) ClearStyle.mini(app.icon, mini) else app.icon,
            null,
            RectF(x, y, x + mini, y + mini),
            folderIconPaint
        )

        // Descargando o actualizando: se ve también con la carpeta cerrada
        drawInstallOverlay(c, folder.apps[i], x, y, mini)
    }

    val total = if (NotifService.dnd) 0 else {
        folder.apps.sumOf { pkg ->
            (NotifService.counts[pkg] ?: 0).coerceAtLeast(0)
        }
    }

    if (total > 0) {
        drawBadgeValue(c, total, left, top, size)
    }
}

// Geometría del panel abierto (medidas de la referencia de iOS 27)

// Alto del panel respecto a su ancho
// Ancho del panel de la carpeta abierta (fracción del ancho de pantalla)
private const val FOLDER_WIDTH = 0.76f
private const val FOLDER_ASPECT = 1.14f

// Tamaño del título (respecto al ancho de pantalla) y margen izquierdo
// del título y de los iconos (respecto al ancho del panel)
internal const val FOLDER_TITLE_SIZE = 0.082f
internal const val FOLDER_INSET = 0.072f

// Línea base del título, centrado y bastante por encima del panel
// (en la referencia hay ~0,31 del ancho del panel entre título y panel)
internal fun HomeView.folderTitleBaseline(): Float =
    max(
        folderPanel.top - folderPanel.width() * 0.107f,
        width * FOLDER_TITLE_SIZE * 1.3f
    )

// Contorno del panel: la misma curva continua de iOS que los widgets. El
// radio coincide con el del cristal; si no, aparecen medialunas en las
// esquinas. Se recalcula solo cuando el panel cambia
private const val FD_CORNER = 0.15f

private val fdOutline = Path()
private val fdOutlineRect = RectF()

private fun HomeView.folderPanelPath(): Path {
    if (fdOutlineRect != folderPanel) {
        fdOutlineRect.set(folderPanel)
        fdOutline.set(
            widgetShape(
                folderPanel.width(),
                folderPanel.height(),
                folderPanel.width() * FD_CORNER
            )
        )
        fdOutline.offset(folderPanel.left, folderPanel.top)
    }

    return fdOutline
}

internal fun HomeView.folderCount(): Int =
    openFolderId?.let { store.folders[it]?.apps?.size } ?: 0

// El panel siempre es de 3x3, como en iOS 26
internal fun HomeView.folderRows(): Int = 3

internal fun HomeView.folderIconSize(): Float = folderPanel.width() * 0.20f

internal fun HomeView.folderCellH(): Float = folderPanel.width() * 0.331f

// Margen superior de la cuadrícula: en la referencia es igual al lateral
// (~0,086 del ancho del panel); debajo queda sitio para etiquetas y puntos
internal fun HomeView.folderGridTop(): Float =
    folderPanel.top + folderPanel.width() * 0.099f

internal fun HomeView.folderGridBottom(): Float =
    folderGridTop() + folderRows() * folderCellH()

internal fun HomeView.folderPanelGeometry() {
    val panelW = min(width * FOLDER_WIDTH, dp(460f))
    val panelH = panelW * FOLDER_ASPECT

    val left = (width - panelW) / 2f
    val top = height * 0.50f - panelH / 2f

    folderPanel.set(
        left,
        top,
        left + panelW,
        top + panelH
    )
}

// Dibujo de carpeta abierta

private fun fLerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

// Objetos reutilizados en cada fotograma (antes se creaban nuevos 60 veces
// por segundo mientras la carpeta se abría o cerraba)
private val fdPath = Path()
private val fdMatrix = Matrix()
private val fdBounds = RectF()
private val fdIconRect = RectF()

// Sombreados del panel: solo se rehacen si el panel cambia de sitio o tamaño
private val fdShaderRect = RectF()
private var fdPanelShader: LinearGradient? = null
private var fdBorderShader: LinearGradient? = null

// Etiquetas ya recortadas con "…" (medir texto en cada fotograma es caro)
private class FdLabel(val text: String, val scale: Float)

private val fdLabelCache = HashMap<String, FdLabel>()
private var fdLabelWidth = -1f

private val FD_PANEL_COLORS = intArrayOf(0x30FFFFFF, 0x1CFFFFFF, 0x24FFFFFF)

// Filo en diagonal: brilla arriba-izquierda y abajo-derecha, casi se
// apaga en los lados (así el panel parece tener espesor)
private val FD_BORDER_COLORS = intArrayOf(
    0x40FFFFFF,
    0x14FFFFFF,
    0x0AFFFFFF,
    0x10FFFFFF,
    0x2AFFFFFF
)

private val FD_BORDER_STOPS = floatArrayOf(0f, 0.22f, 0.5f, 0.78f, 1f)

private fun HomeView.syncFolderShaders() {
    val r = folderPanel

    if (
        fdPanelShader != null &&
        fdShaderRect.left == r.left &&
        fdShaderRect.top == r.top &&
        fdShaderRect.right == r.right &&
        fdShaderRect.bottom == r.bottom
    ) {
        return
    }

    fdShaderRect.set(r)

    fdPanelShader = LinearGradient(
        r.left,
        r.top,
        r.right,
        r.bottom,
        FD_PANEL_COLORS,
        null,
        Shader.TileMode.CLAMP
    )

    fdBorderShader = LinearGradient(
        r.left,
        r.top,
        r.right,
        r.bottom,
        FD_BORDER_COLORS,
        FD_BORDER_STOPS,
        Shader.TileMode.CLAMP
    )
}

internal fun HomeView.drawOpenFolder(c: Canvas) {
    if (openFolderId == null) return

    folderPanelGeometry()

    val p = folderProgress.coerceIn(0f, 1f)

    // Oscurecido de fondo: aparece a la vez que crece el panel
    val oa = folderOverlayPaint.alpha

    folderOverlayPaint.alpha = (oa * p).toInt()

    c.drawRect(
        0f,
        0f,
        width.toFloat(),
        height.toFloat(),
        folderOverlayPaint
    )

    folderOverlayPaint.alpha = oa

    if (p >= 0.999f) {
        drawFolderFrost(c, 1f, null)
        drawOpenFolderBody(c, true)
        return
    }

    // El panel nace en el icono de la carpeta y crece hasta su sitio
    val src = folderSrc

    val sc = fLerp(
        (src.width() / folderPanel.width()).coerceAtLeast(0.05f),
        1f,
        p
    )

    val cx = fLerp(src.centerX(), folderPanel.centerX(), p)
    val cy = fLerp(src.centerY(), folderPanel.centerY(), p)

    val alpha = (255 * kotlin.math.min(1f, p * 2.2f)).toInt()

    // El cristal esmerilado sigue al panel mientras crece
    fdMatrix.reset()
    fdMatrix.setScale(
        sc * morphSwell(p), sc * morphSwell(p),
        folderPanel.centerX(), folderPanel.centerY()
    )
    fdMatrix.postTranslate(
        cx - folderPanel.centerX(),
        cy - folderPanel.centerY()
    )

    drawFolderFrost(c, p, fdMatrix)

    val outer = c.save()

    c.translate(cx, cy)
    // La gota se infla un poco a mitad de camino
    c.scale(sc * morphSwell(p), sc * morphSwell(p))
    c.translate(-folderPanel.centerX(), -folderPanel.centerY())

    // La capa cubre solo el panel, el título de arriba y los puntos de abajo.
    // Antes medía 5 pantallas de ancho y alto: un buffer enorme por fotograma
    val pw = folderPanel.width()

    c.saveLayerAlpha(
        folderPanel.left - pw * 0.15f,
        folderPanel.top - pw * 0.45f,
        folderPanel.right + pw * 0.15f,
        folderPanel.bottom + pw * 0.20f,
        alpha
    )

    // Cristal también mientras crece o se cierra: con el panel plano aquí y
    // el cristal solo al final se veía un parpadeo
    drawOpenFolderBody(c, true)

    c.restoreToCount(outer)
}

// Desenfoque en tiempo real dentro del panel (frostNode, HomeView.kt)
private fun HomeView.drawFolderFrost(c: Canvas, p: Float, m: Matrix?) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    if (!c.isHardwareAccelerated || !frostReady) return

    val node = frostNode ?: return

    val path = fdPath

    path.set(folderPanelPath())

    if (m != null) path.transform(m)

    val alpha = (255 * min(1f, p * 2.2f)).toInt()

    // La capa mide lo que el panel, no toda la pantalla
    path.computeBounds(fdBounds, true)

    val layer = c.saveLayerAlpha(
        fdBounds.left - 2f,
        fdBounds.top - 2f,
        fdBounds.right + 2f,
        fdBounds.bottom + 2f,
        alpha
    )

    c.clipPath(path)
    c.drawRenderNode(node)
    c.restoreToCount(layer)
}

// Como en iOS: cuanto más largo es el nombre, más se reduce el título para
// que quepa (hasta un 55 %); solo si aun así no cabe se acorta con "…"
internal fun HomeView.folderTitleTextSize(name: String): Float {
    val base = width * FOLDER_TITLE_SIZE
    val maxW = folderPanel.width() * (1f - FOLDER_INSET * 2f)

    folderTitlePaint.textSize = base

    val w = folderTitlePaint.measureText(name)

    if (w <= maxW || w <= 0f) return base

    return max(base * 0.55f, base * maxW / w)
}

// Título a la izquierda; se acorta con "…" si no cabe sobre el panel
private fun HomeView.fitFolderTitle(name: String, maxWidth: Float): String {
    if (folderTitlePaint.measureText(name) <= maxWidth) return name

    var result = name

    while (
        result.isNotEmpty() &&
        folderTitlePaint.measureText(result + "…") > maxWidth
    ) {
        result = result.dropLast(1)
    }

    return result + "…"
}

private fun HomeView.drawOpenFolderBody(c: Canvas, glass: Boolean) {
    val id = openFolderId ?: return
    val folder = store.folders[id] ?: return

    folderPanelGeometry()

    folderTitlePaint.textSize = folderTitleTextSize(folder.name)
    // Mismo tamaño que los nombres de las apps en el inicio
    folderLabelPaint.textSize = labelPaint.textSize

    syncFolderShaders()

    // Cristal líquido sobre el wallpaper YA desenfocado, recortado a la curva
    // del panel; si no hay, el panel translúcido de siempre
    val panelGlass = glass && drawSearchGlass(
        c,
        folderPanel,
        folderPanel.width() * FD_CORNER,
        folderPanelPath()
    )

    if (!panelGlass) {
        folderPanelPaint.shader = fdPanelShader

        c.drawPath(
            folderPanelPath(),
            folderPanelPaint
        )

        folderPanelPaint.shader = null
    }

    folderPanelBorderPaint.shader = fdBorderShader

    c.drawPath(
        folderPanelPath(),
        folderPanelBorderPaint
    )

    folderPanelBorderPaint.shader = null

    val pageCount = max(1, (folder.apps.size + 8) / 9)

    drawFolderMorphContent(c, folderProgress.coerceIn(0f, 1f)) { c ->
        if (renameEdit == null) {
            // Título a la izquierda, justo encima del panel
            folderTitlePaint.textAlign = Paint.Align.LEFT

            c.drawText(
                fitFolderTitle(
                    folder.name,
                    folderPanel.width() * (1f - FOLDER_INSET * 2f)
                ),
                folderPanel.left + folderPanel.width() * FOLDER_INSET,
                folderTitleBaseline(),
                folderTitlePaint
            )
        }

        val gridTop = folderGridTop()

        val cellW = folderPanel.width() * 0.30f
        val cellH = folderCellH()

        val icon = folderIconSize()

        c.save()
        c.clipPath(
            folderPanelPath()
        )

        for (
            page in max(0, folderPage - 1)..
                min(pageCount - 1, folderPage + 1)
        ) {
            val translation =
                (page - folderPage) * folderPanel.width() +
                    folderPageOffset

            c.save()
            c.translate(translation, 0f)

            for (i in 0 until 9) {
                val appIndex = page * 9 + i

                if (appIndex >= folder.apps.size) break

                val pkg = folder.apps[appIndex]
                val app = apps[pkg] ?: continue

                if (pkg == folderDragPkg) continue

                val col = i % 3
                val row = i / 3

                val cx = folderPanel.left +
                    folderPanel.width() * 0.20f +
                    col * cellW

                val left = cx - icon / 2f
                val top = gridTop + row * cellH

                fdIconRect.set(left, top, left + icon, top + icon)

                drawClearIconTile(c, left, top, icon)

                c.drawBitmap(
                    app.icon,
                    null,
                    fdIconRect,
                    iconPaint
                )

                // Progreso de descarga / actualización dentro de la carpeta
                drawInstallOverlay(c, pkg, left, top, icon)

                drawBadge(c, pkg, left, top, icon)

                // Modo edición: "−" en cada app de la carpeta
                if (editMode) drawEditBadge(c, left, top, icon)

                // Nombre completo: si no cabe se reduce un poco la letra antes
                // de recortar con "…"
                // Con iconos grandes las etiquetas se ocultan
                val labelA = labelAlphaInt()

                if (labelA > 0) {
                    val fitted = cachedFolderLabel(appName(pkg), cellW - dp(2f))
                    val labelSize = folderLabelPaint.textSize

                    folderLabelPaint.textSize = labelSize * fitted.scale
                    folderLabelPaint.alpha = labelA

                    c.drawText(
                        fitted.text,
                        cx,
                        top + icon + folderPanel.width() * 0.056f,
                        folderLabelPaint
                    )

                    folderLabelPaint.alpha = 255
                    folderLabelPaint.textSize = labelSize
                }
            }

            c.restore()
        }

        c.restore()

        if (pageCount > 1) {
            val dotGap = folderPanel.width() * 0.058f
            val dotR = folderPanel.width() * 0.014f

            val startX = folderPanel.centerX() -
                (pageCount - 1) * dotGap / 2f

            for (i in 0 until pageCount) {
                folderDotPaint.color =
                    if (i == folderPage) {
                        Color.WHITE
                    } else {
                        0x80FFFFFF.toInt()
                    }

                c.drawCircle(
                    startX + i * dotGap,
                    folderPanel.bottom - folderPanel.width() * 0.056f,
                    dotR,
                    folderDotPaint
                )
            }
        }

        val dragged = folderDragPkg

        if (dragged != null) {
            val app = apps[dragged]

            if (app != null) {
                val size = folderIconSize()

                c.save()
                c.scale(1.15f, 1.15f, dragX, dragY)

                drawClearIconTile(c, dragX - size / 2f, dragY - size / 2f, size)

                c.drawBitmap(
                    app.icon,
                    null,
                    RectF(
                        dragX - size / 2f,
                        dragY - size / 2f,
                        dragX + size / 2f,
                        dragY + size / 2f
                    ),
                    iconPaint
                )

                c.restore()
            }
        }
    }
}

// Igual que fitFolderLabel pero recuerda el resultado mientras el ancho y el
// tamaño del texto no cambien
private fun HomeView.cachedFolderLabel(label: String, maxWidth: Float): FdLabel {
    val key = maxWidth + folderLabelPaint.textSize * 1000f

    if (key != fdLabelWidth) {
        fdLabelCache.clear()
        fdLabelWidth = key
    }

    return fdLabelCache.getOrPut(label) {
        val tw = folderLabelPaint.measureText(label)

        // Mismo tamaño de letra para todos los nombres: si no caben se
        // recortan con "…" en vez de encogerse
        if (tw <= maxWidth) {
            FdLabel(label, 1f)
        } else {
            FdLabel(fitFolderLabel(label, maxWidth), 1f)
        }
    }
}

internal fun HomeView.fitFolderLabel(
    label: String,
    maxWidth: Float
): String {
    if (folderLabelPaint.measureText(label) <= maxWidth) {
        return label
    }

    var result = label

    while (
        result.isNotEmpty() &&
        folderLabelPaint.measureText(result + "…") > maxWidth
    ) {
        result = result.dropLast(1)
    }

    return result + "…"
}

internal fun HomeView.folderCellAt(
    x: Float,
    y: Float,
    allowEmpty: Boolean = false
): Int {
    val id = openFolderId ?: return -1
    val folder = store.folders[id] ?: return -1

    folderPanelGeometry()

    if (!folderPanel.contains(x, y)) return -1

    val gridTop = folderGridTop()
    val gridBottom = folderGridBottom()

    if (y < gridTop || y >= gridBottom) return -1

    val pitch = folderPanel.width() * 0.30f

    val col = Math.floor(
        ((x - folderPanel.left -
            folderPanel.width() * 0.20f + pitch / 2f) / pitch).toDouble()
    ).toInt()

    val row = ((y - gridTop) /
        folderCellH()).toInt()

    if (col !in 0..2 || row !in 0 until folderRows()) return -1

    val index = folderPage * 9 + row * 3 + col

    return if (allowEmpty || index in folder.apps.indices) index else -1
}

internal fun HomeView.folderTitleArea(): RectF {
    val base = folderTitleBaseline()
    val textPx = width * FOLDER_TITLE_SIZE

    return RectF(
        folderPanel.left,
        base - textPx * 1.2f,
        folderPanel.right,
        base + textPx * 0.5f
    )
}
