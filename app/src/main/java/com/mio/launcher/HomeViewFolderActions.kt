package com.mio.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.Build
import android.view.WindowManager
import android.graphics.RectF
import android.view.animation.DecelerateInterpolator
import kotlin.math.max

internal fun HomeView.openFolder(slot: String) {
    val id = store.folderIdFromSlot(slot) ?: return

    if (store.folders[id] == null) return

    folderPageAnimator?.cancel()
    folderAnim?.cancel()

    folderPanelGeometry()
    folderSrc.set(folderSourceRect(id))

    openFolderId = id
    folderPage = 0
    folderPageOffset = 0f
    folderClosing = false
    mode = MODE_NONE

    setWindowBlur(true)

    // El icono de la carpeta crece hasta ser el panel
    folderProgress = 0f
    animateFolder(1f, null)
}

internal fun HomeView.closeFolder() {
    if (renameEdit != null) commitRename()

    folderPageAnimator?.cancel()
    folderAnim?.cancel()

    openFolderId = null
    folderPage = 0
    folderPageOffset = 0f
    folderProgress = 1f
    folderClosing = false
    mode = MODE_NONE

    setWindowBlur(false)
    invalidate()
}

// Radio del desenfoque del contenido del inicio con una carpeta abierta
// (iconos, dock, widgets y etiquetas). Como en iOS 26 quedan manchas de
// color reconocibles; con más radio los iconos casi desaparecen
internal const val FOLDER_BLUR_DP = 40f

// Cristal del panel: el fondo ya desenfocado se desenfoca otra vez
internal const val FOLDER_FROST_DP = 44f

// Desenfoque del wallpaper (lo hace el compositor del sistema). Con radios
// muy grandes algunos sistemas (One UI) dejan de aplicarlo y el wallpaper se
// ve nítido, así que se limita en píxeles a valores que sí funcionan
internal const val WALL_BLUR_DP = 56f
internal const val WALL_BLUR_MAX_PX = 150
internal const val WALL_BEHIND_DP = 60f
internal const val WALL_BEHIND_MAX_PX = 160

// Desenfoca el fondo de pantalla detrás de la ventana (Android 12+)
internal fun HomeView.setWindowBlur(on: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return

    try {
        val w = act.window
        val lp = w.attributes

        if (on) {
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            lp.blurBehindRadius = minOf(dp(WALL_BEHIND_DP).toInt(), WALL_BEHIND_MAX_PX)
        } else {
            lp.flags = lp.flags and
                WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
            lp.blurBehindRadius = 0
        }

        w.attributes = lp
    } catch (_: Throwable) {
    }
}

internal fun HomeView.animateFolderToPage(target: Int) {
    val id = openFolderId ?: return
    val folder = store.folders[id] ?: return

    val pages = max(1, (folder.apps.size + 8) / 9)

    if (target !in 0 until pages) {
        folderPageOffset = 0f
        invalidate()
        return
    }

    folderPageAnimator?.cancel()
    folderPanelGeometry()

    val from = folderPageOffset

    val to = when {
        target > folderPage -> -folderPanel.width()
        target < folderPage -> folderPanel.width()
        else -> 0f
    }

    val animator = ValueAnimator.ofFloat(from, to).apply {
        duration = 260L
        interpolator = DecelerateInterpolator(1.5f)

        addUpdateListener {
            folderPageOffset = it.animatedValue as Float
            invalidate()
        }

        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (openFolderId != id) return

                folderPage = target
                folderPageOffset = 0f
                invalidate()
            }
        })
    }

    folderPageAnimator = animator
    animator.start()
}

// Cierre animado: el panel se encoge de vuelta al icono de la carpeta
internal fun HomeView.closeFolderAnimated() {
    val id = openFolderId ?: return

    if (folderClosing) return

    if (renameEdit != null) commitRename()

    folderPageAnimator?.cancel()

    folderPanelGeometry()
    folderSrc.set(folderSourceRect(id))

    folderClosing = true

    animateFolder(0f) { closeFolder() }
}

private fun HomeView.animateFolder(to: Float, onEnd: (() -> Unit)?) {
    folderAnim?.cancel()

    val a = ValueAnimator.ofFloat(folderProgress, to)

    a.duration = if (to > 0f) 320L else 250L
    a.interpolator = DecelerateInterpolator(1.7f)

    a.addUpdateListener {
        folderProgress = it.animatedValue as Float
        invalidate()
    }

    if (onEnd != null) {
        a.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (!cancelled) onEnd()
            }
        })
    }

    folderAnim = a
    a.start()
}

// Dónde está el icono de una carpeta en el inicio o el dock
internal fun HomeView.folderSourceRect(id: String): RectF {
    val page = store.pages.getOrNull(currentPage)

    if (page != null) {
        for (i in page.indices) {
            val slot = page[i] ?: continue

            if (store.isFolderSlot(slot) &&
                store.folderIdFromSlot(slot) == id
            ) {
                return homeIconRect(false, i)
            }
        }
    }

    for (i in store.dock.indices) {
        val slot = store.dock[i] ?: continue

        if (store.isFolderSlot(slot) &&
            store.folderIdFromSlot(slot) == id
        ) {
            return homeIconRect(true, i)
        }
    }

    val sz = dp(60f)

    return RectF(
        folderPanel.centerX() - sz / 2f,
        folderPanel.centerY() - sz / 2f,
        folderPanel.centerX() + sz / 2f,
        folderPanel.centerY() + sz / 2f
    )
}

// Rectángulo del icono de una app dentro de la carpeta abierta
internal fun HomeView.folderAppRect(index: Int): RectF {
    folderPanelGeometry()

    val i = index - folderPage * 9
    val col = i % 3
    val row = i / 3

    val size = folderIconSize()

    val cx = folderPanel.left +
        folderPanel.width() * 0.20f +
        col * folderPanel.width() * 0.30f

    val top = folderGridTop() + row * folderCellH()

    return RectF(cx - size / 2f, top, cx + size / 2f, top + size)
}
