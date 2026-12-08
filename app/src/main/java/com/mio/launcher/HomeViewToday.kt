package com.mio.launcher

import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.VelocityTracker
import kotlin.math.max

/**
 * Página de Widgets (la de "Hoy" de iOS), a la izquierda del inicio.
 *
 *  - Es store.pages[0]: usa los mismos widgets, pilas, edición y tamaños
 *    que el resto de páginas.
 *  - No cuenta en los puntos de página (los puntos empiezan en la página 1).
 *  - No admite apps ni carpetas: solo widgets.
 *  - Es más alta que la pantalla: se desliza hacia abajo a medida que se
 *    añaden widgets (TODAY_ROWS filas).
 *  - No muestra la barra Search ni el dock: salen de la pantalla con ella.
 *  - El inicio de verdad es la página 1.
 */
internal const val TODAY_PAGE = 0

// Filas de la página de Widgets (las demás páginas tienen 6)
internal const val TODAY_ROWS = 24

internal class TodayState {
    // Cuánto se ha desplazado la página hacia abajo (px)
    var scrollY = 0f

    var lastY = 0f
    var tracker: VelocityTracker? = null
    var fling: ValueAnimator? = null
}

// Filas de una página
internal fun HomeView.rowsOf(page: Int): Int =
    if (page == TODAY_PAGE) TODAY_ROWS else rows

// Desplazamiento vertical de una página (solo la de Widgets se desplaza)
internal fun HomeView.pageScrollY(page: Int): Float =
    if (page == TODAY_PAGE) today.scrollY else 0f

// Página de apps de la casilla actual; en la página de Widgets no hay
internal fun HomeView.appPageOrNull(): Array<String?>? =
    if (currentPage == TODAY_PAGE) {
        null
    } else {
        store.pages.getOrNull(currentPage)
    }

// El dock y la barra Search se ocultan al llegar a la página de Widgets
internal fun HomeView.todayDockHidden(): Boolean =
    width > 0 && (currentPage - pageOffset / width) < 0.5f

// Cuánto se desplaza el dock hacia la derecha (0 = en su sitio)
internal fun HomeView.todayDockShift(): Float {
    if (width <= 0) return 0f

    val pos = (currentPage - pageOffset / width).coerceAtLeast(0f)

    return if (pos < 1f) (1f - pos) * width else 0f
}

// Hasta dónde se puede bajar: la fila más baja ocupada por un widget
internal fun HomeView.todayMaxScroll(): Float {
    val cells = store.pages.getOrNull(TODAY_PAGE) ?: return 0f

    var last = -1

    for (i in cells.indices) {
        if (cells[i] != null) last = i / cols
    }

    if (last < 0) return 0f

    // En edición hay una fila más para poder soltar un widget más abajo
    val extra = if (editMode) cellH else 0f

    val bottom = gridTop + (last + 1) * cellH + extra + dp(24f)

    return max(0f, bottom - (height - bottomInset))
}

// Desplaza la página; devuelve lo que realmente se movió
internal fun HomeView.todayScrollBy(d: Float): Float {
    val old = today.scrollY

    today.scrollY = (old + d).coerceIn(0f, todayMaxScroll())

    val applied = today.scrollY - old

    if (applied != 0f) {
        HomeWidgetsRegistry.get(this)?.syncAnimationFrame()
        invalidate()
    }

    return applied
}

// Baja la página lo justo para ver un widget recién colocado
internal fun HomeView.todayReveal(row: Int, rowSpan: Int) {
    val top = gridTop + row * cellH
    val bottom = gridTop + (row + rowSpan) * cellH + dp(24f)

    val viewBottom = height - bottomInset

    when {
        bottom - today.scrollY > viewBottom ->
            todayScrollBy(bottom - today.scrollY - viewBottom)

        top - today.scrollY < topInset ->
            todayScrollBy(top - today.scrollY - topInset)
    }
}

// Si cambió el contenido, el desplazamiento no puede pasarse del final
internal fun HomeView.todayClamp() {
    val max = todayMaxScroll()

    if (today.scrollY > max) todayScrollBy(max - today.scrollY)
}

internal fun HomeView.todayScrollStart(e: MotionEvent) {
    today.fling?.cancel()
    today.fling = null

    today.tracker?.recycle()
    today.tracker = VelocityTracker.obtain()
    today.tracker?.addMovement(e)

    today.lastY = e.y
}

internal fun HomeView.todayScrollMove(e: MotionEvent) {
    today.tracker?.addMovement(e)

    val dy = e.y - today.lastY
    today.lastY = e.y

    todayScrollBy(-dy)
}

internal fun HomeView.todayScrollEnd() {
    val t = today.tracker ?: return

    t.computeCurrentVelocity(1000)

    val vy = t.yVelocity

    t.recycle()
    today.tracker = null

    val target = (today.scrollY - vy * 0.22f).coerceIn(0f, todayMaxScroll())

    if (kotlin.math.abs(target - today.scrollY) < dp(2f)) return

    val a = ValueAnimator.ofFloat(today.scrollY, target)

    // Sigue la velocidad del dedo y se posa sin rebote
    Motion.spring(a, today.scrollY, target, -vy, Motion.FLING_RESPONSE)

    a.addUpdateListener {
        val v = it.animatedValue as Float

        todayScrollBy(v - today.scrollY)
    }

    today.fling = a
    a.start()
}
