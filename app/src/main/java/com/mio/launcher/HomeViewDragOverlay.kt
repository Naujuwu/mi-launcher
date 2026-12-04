package com.mio.launcher

import android.content.Context
import android.graphics.Canvas
import android.view.View

/**
 * Capa superior exclusiva para la app/carpeta que se está arrastrando.
 *
 * La presencia de dragPkg es la señal autoritativa: drawPage() oculta el
 * icono original en cuanto este valor deja de ser null. No se debe exigir
 * además MODE_DRAG, porque un cambio transitorio del modo dejaría el elemento
 * oculto tanto en HomeView como en esta capa.
 */
internal class AppDragOverlayView(
    context: Context,
    private val home: HomeView
) : View(context) {

    init {
        isClickable = false
        isFocusable = false
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (home.dragPkg == null) return

        home.drawDragged(canvas)

        // Mantener una actualización fluida durante el arrastre y el auto-scroll.
        postInvalidateOnAnimation()
    }
}
