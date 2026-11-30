package com.mio.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.graphics.RectF

internal fun HomeView.showDots() {
    ui.removeCallbacks(hideDots)
    animateDots(1f)
}

internal fun HomeView.scheduleHideDots() {
    ui.removeCallbacks(hideDots)
    ui.postDelayed(hideDots, 800)
}

internal fun HomeView.animateDots(target: Float) {
    if (dotsTarget == target) return

    dotsTarget = target
    dotsAnimator?.cancel()

    val a = ValueAnimator.ofFloat(dotsMix, target)
    a.duration = 180

    a.addUpdateListener {
        dotsMix = it.animatedValue as Float
        invalidate()
    }

    dotsAnimator = a
    a.start()
}

// Rectángulo del icono de una casilla del inicio o del dock
internal fun HomeView.homeIconRect(inDock: Boolean, idx: Int): RectF {
    if (inDock) {
        val cx = dockLeft + (idx + 0.5f) * dockPitch
        val top = dockRect.centerY() - dockIcon / 2f

        return RectF(cx - dockIcon / 2f, top, cx + dockIcon / 2f, top + dockIcon)
    }

    val col = idx % cols
    val row = idx / cols

    val cx = gridLeft + (col + 0.5f) * cellW

    val top = gridTop +
        row * cellH +
        (cellH - iconSize - dp(18f)) / 2f

    return RectF(cx - iconSize / 2f, top, cx + iconSize / 2f, top + iconSize)
}

// Abre la app con un zoom que nace en el icono pulsado
internal fun HomeView.launch(pkg: String, src: RectF? = null) {
    act.packageManager
        .getLaunchIntentForPackage(pkg)
        ?.let {
            libPushRecent(pkg)
            libLockHidden()

            val opts = try {
                val r = src ?: RectF(
                    width / 2f - dp(30f),
                    height / 2f - dp(30f),
                    width / 2f + dp(30f),
                    height / 2f + dp(30f)
                )

                ActivityOptions.makeScaleUpAnimation(
                    this,
                    r.left.toInt(),
                    r.top.toInt(),
                    r.width().toInt().coerceAtLeast(1),
                    r.height().toInt().coerceAtLeast(1)
                ).toBundle()
            } catch (e: Exception) {
                null
            }

            act.startActivity(it, opts)
        }
}

internal fun HomeView.animateToPage(target: Int) {
    if (target < 0 || target > store.pages.size) return

    pageAnimator?.cancel()
    showDots()

    val from = pageOffset

    val to = when {
        target > currentPage -> -width.toFloat()
        target < currentPage -> width.toFloat()
        else -> 0f
    }

    val a = ValueAnimator.ofFloat(from, to)
    a.duration = 220

    a.addUpdateListener {
        pageOffset = it.animatedValue as Float
        // Mantiene los AppWidgetHostView sincronizados con el mismo fotograma
        // que HomeView; evita que el shape se deslice con retraso entre páginas.
        HomeWidgetsRegistry.get(this)?.syncAnimationFrame()
        invalidate()
    }

    a.addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            currentPage = target
            pageOffset = 0f
            HomeWidgetsRegistry.get(this@animateToPage)?.syncAnimationFrame()

            if (currentPage != store.pages.size) libReset()
            scheduleHideDots()
            invalidate()
        }
    })

    pageAnimator = a
    a.start()
}
