package com.mio.launcher

import android.content.Context
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver

/**
 * Capa superior exclusiva para la app/carpeta que se está arrastrando.
 *
 * La presencia de dragPkg es la señal autoritativa: drawPage() oculta el
 * icono original en cuanto este valor deja de ser null. No se debe exigir
 * además MODE_DRAG, porque un cambio transitorio del modo dejaría el elemento
 * oculto tanto en HomeView como en esta capa.
 *
 * HomeView.invalidate() NO invalida esta vista (es otra View), así que antes
 * de cada fotograma se invalida aquí mismo mientras haya un arrastre. Así el
 * elemento aparece en el mismo fotograma en que se oculta el original, y se
 * mantiene siempre como último hijo (encima de widgets, tiradores y "−").
 */
internal class AppDragOverlayView(
    context: Context,
    private val home: HomeView
) : View(context) {

    private var wasDragging = false

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        val dragging = home.dragPkg != null

        if (dragging || wasDragging) {
            val group = parent as? ViewGroup

            if (group != null && group.indexOfChild(this) != group.childCount - 1) {
                bringToFront()
            }

            invalidate()
        }

        wasDragging = dragging
        true
    }

    init {
        isClickable = false
        isFocusable = false
        setWillNotDraw(false)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(preDraw)
    }

    override fun onDetachedFromWindow() {
        try {
            viewTreeObserver.removeOnPreDrawListener(preDraw)
        } catch (e: Throwable) {
            // La ventana ya no existe
        }

        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (home.dragPkg == null) return

        home.drawDragged(canvas)

        // Mantener una actualización fluida durante el arrastre y el auto-scroll.
        postInvalidateOnAnimation()
    }
}
