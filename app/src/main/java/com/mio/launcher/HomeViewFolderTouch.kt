package com.mio.launcher

import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max

internal fun HomeView.handleFolderTouch(e: MotionEvent): Boolean {
    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            folderPageAnimator?.cancel()
            folderDownX = e.x
            folderDownY = e.y
            folderPageOffset = 0f
            folderDragPkg = null
            mode = MODE_FOLDER

            ui.removeCallbacks(folderLongPress)
            ui.postDelayed(
                folderLongPress,
                ViewConfiguration.getLongPressTimeout().toLong()
            )

            return true
        }

        MotionEvent.ACTION_MOVE -> {
            val dx = e.x - folderDownX
            val dy = e.y - folderDownY

            if (folderDragPkg != null) {
                dragX = e.x
                dragY = e.y

                if (!folderPanel.contains(e.x, e.y)) {
                    folderEdgeStop()
                    leaveFolderWithDrag()
                } else {
                    folderEdgeUpdate(e.x)
                    invalidate()
                }

                return true
            }

            if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                ui.removeCallbacks(folderLongPress)
            }

            if (abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                val folder = openFolderId?.let { store.folders[it] }

                if (folder != null) {
                    val pages = (folder.apps.size + 8) / 9

                    folderPageOffset = when {
                        dx < 0 && folderPage >= pages - 1 -> dx * 0.25f
                        dx > 0 && folderPage <= 0 -> dx * 0.25f
                        else -> dx
                    }

                    invalidate()
                }
            }

            return true
        }

        MotionEvent.ACTION_UP -> {
            ui.removeCallbacks(folderLongPress)
            folderEdgeStop()

            val dx = e.x - folderDownX
            val dy = e.y - folderDownY

            val id = openFolderId
            val folder = id?.let { store.folders[it] }

            val draggedPkg = folderDragPkg

            if (draggedPkg != null) {
                folderDragPkg = null

                // Si aún está pasando de página, termina el cambio antes de soltar
                if (folderPageAnimator?.isRunning == true) {
                    folderPageAnimator?.end()
                }

                if (folder != null) {
                    // También se puede soltar en un hueco vacío (pasa al final)
                    val raw = folderCellAt(e.x, e.y, true)
                    val to = if (raw >= 0) {
                        minOf(raw, folder.apps.size - 1)
                    } else {
                        -1
                    }

                    val from = folder.apps.indexOf(draggedPkg)

                    if (to >= 0 && from >= 0 && to != from) {
                        folder.apps.removeAt(from)
                        folder.apps.add(to, draggedPkg)
                        store.save()
                    }
                }

                mode = MODE_NONE
                invalidate()
                return true
            }

            if (folder == null) {
                closeFolder()
                return true
            }

            folderPanelGeometry()

            if (abs(dx) > touchSlop * 2f && abs(dx) > abs(dy)) {
                val pages = (folder.apps.size + 8) / 9

                val target = when {
                    dx < -width / 5f && folderPage < pages - 1 ->
                        folderPage + 1

                    dx > width / 5f && folderPage > 0 ->
                        folderPage - 1

                    else -> folderPage
                }

                animateFolderToPage(target)
                return true
            }

            if (folderTitleArea().contains(e.x, e.y)) {
                startRename(id)
                return true
            }

            if (!folderPanel.contains(e.x, e.y)) {
                closeFolderAnimated()
                return true
            }

            // En edición solo funciona el "−": tocar una app no la abre
            if (editMode) {
                folderBadgeTap(e.x, e.y, folder)

                return true
            }

            val index = folderCellAt(e.x, e.y)

            if (index >= 0) {
                val pkg = folder.apps.getOrNull(index)

                if (pkg != null) {
                    launch(pkg, folderAppRect(index))
                    closeFolder()
                }
            }

            return true
        }

        MotionEvent.ACTION_CANCEL -> {
            ui.removeCallbacks(folderLongPress)
            folderEdgeStop()
            folderDragPkg = null
            animateFolderToPage(folderPage)
            mode = MODE_NONE
            return true
        }
    }

    return true
}

// ───────────── Cambio de página arrastrando una app ─────────────

internal fun HomeView.folderEdgeUpdate(x: Float) {
    val zone = dp(40f)

    val dir = when {
        x < folderPanel.left + zone -> -1
        x > folderPanel.right - zone -> 1
        else -> 0
    }

    if (dir == folderEdgeDir) return

    folderEdgeDir = dir

    ui.removeCallbacks(folderEdgeRunnable)

    if (dir != 0) {
        ui.postDelayed(folderEdgeRunnable, 500L)
    }
}

internal fun HomeView.folderEdgeStop() {
    ui.removeCallbacks(folderEdgeRunnable)
    folderEdgeDir = 0
}

internal fun HomeView.folderEdgeStep() {
    if (folderDragPkg == null || folderEdgeDir == 0) return

    val id = openFolderId ?: return
    val folder = store.folders[id] ?: return

    val pages = max(1, (folder.apps.size + 8) / 9)
    val target = folderPage + folderEdgeDir

    if (target !in 0 until pages) return

    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    animateFolderToPage(target)

    // Si mantiene el dedo en el borde, sigue pasando de página
    ui.postDelayed(folderEdgeRunnable, 900L)
}
