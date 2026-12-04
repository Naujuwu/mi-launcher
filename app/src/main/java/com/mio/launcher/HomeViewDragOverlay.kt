package com.mio.launcher

import android.content.Context
import android.graphics.Canvas
import android.view.View

/**
 * Capa superior exclusiva para la app/carpeta que se está arrastrando.
 *
 * HomeRoot ya mantiene una capa superior para los widgets. Esta vista se añade
 * después de ella, como último hijo de HomeRoot, para que el elemento arrastrado
 * (incluido su botón "−") quede por encima de widgets, etiquetas y controles.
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

        if (home.mode != MODE_DRAG || home.dragPkg == null) return

        home.drawDragged(canvas)

        // Mantener una actualización fluida incluso durante el auto-scroll
        // y los cambios de página mientras el dedo permanece quieto.
        postInvalidateOnAnimation()
    }
}
