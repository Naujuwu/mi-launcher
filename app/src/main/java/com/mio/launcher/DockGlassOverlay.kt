
package com.mio.launcher

import android.app.Activity
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import java.util.WeakHashMap

internal object DockGlassOverlayRegistry {
    private val active = WeakHashMap<HomeView, Boolean>()

    fun setActive(home: HomeView, value: Boolean) {
        if (value) {
            active[home] = true
        } else {
            active.remove(home)
        }
    }

    fun isActive(home: HomeView): Boolean {
        return active[home] == true
    }
}

internal class DockGlassOverlay(
    private val activity: Activity,
    private val home: HomeView
) {
    private val dialog = Dialog(
        activity,
        R.style.Theme_Launcher_GlassOverlay
    )

    private val screenLocation = IntArray(2)

    private var attached = false
    private var active = false

    private val content = object : View(activity) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)

            // Borde de cristal (el fondo y el blur los pone la ventana)
            home.drawDockRim(
                canvas,
                android.graphics.RectF(
                    0f,
                    0f,
                    home.dockRect.width(),
                    home.dockRect.height()
                ),
                home.dockCornerRadius()
            )

            canvas.save()
            canvas.translate(
                -home.dockRect.left,
                -home.dockRect.top
            )

            home.drawDockIcons(canvas)

            canvas.restore()
        }
    }

    private val preDrawListener =
        ViewTreeObserver.OnPreDrawListener {
            update()
            true
        }

    fun attach() {
        if (attached) return

        attached = true

        home.viewTreeObserver.addOnPreDrawListener(
            preDrawListener
        )
    }

    private fun update() {
        if (!attached || activity.isFinishing) {
            hide()
            return
        }

        // Con cristal líquido el dock se dibuja en HomeView
        if (LiquidGlass.ready()) {
            hide()
            return
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            hide()
            return
        }

        if (!activity.windowManager.isCrossWindowBlurEnabled) {
            hide()
            return
        }

        if (
            home.width <= 0 ||
            home.height <= 0 ||
            home.dockRect.isEmpty
        ) {
            hide()
            return
        }

        // No mostrar el overlay sobre carpetas o menús.
        if (
            home.openFolderId != null ||
            home.menu.open ||
            home.widgetMenuActive() ||
            home.editMode ||
            home.pagesEdit.open ||
            home.pagesEdit.t > 0.001f ||
            home.wallpaperEdit.open ||
            home.wallpaperEdit.t > 0.001f ||
            home.search.open ||
            home.search.t > 0.001f
        ) {
            hide()
            return
        }

        // Mantener el movimiento del Dock durante el cambio de página.
        val libraryIndex = home.store.pages.size

        val shift = minOf(
            0f,
            ((libraryIndex - 1) - home.currentPage) *
                home.width + home.pageOffset
        ) + home.todayDockShift()

        if (shift <= -home.width || shift >= home.width) {
            hide()
            return
        }

        showOrUpdate(shift)
    }

    // Valores ya aplicados a la ventana: solo se toca la ventana (y se avisa
    // al sistema) cuando algo cambia de verdad, no en cada fotograma
    private var flagsApplied = false
    private var lastCorner = -1f
    private var lastBlur = -1
    private var lastX = Int.MIN_VALUE
    private var lastY = Int.MIN_VALUE
    private var lastW = -1
    private var lastH = -1

    private var lastContentDraw = 0L
    private var drawnW = -1
    private var drawnH = -1
    private var drawnCorner = -1f

    private fun resetApplied() {
        flagsApplied = false
        lastCorner = -1f
        lastBlur = -1
        lastX = Int.MIN_VALUE
        lastY = Int.MIN_VALUE
        lastW = -1
        lastH = -1
        lastContentDraw = 0L
        drawnW = -1
    }

    private fun showOrUpdate(shift: Float) {
        if (!dialog.isShowing) {
            dialog.setContentView(content)
            dialog.setCancelable(false)
            dialog.setCanceledOnTouchOutside(false)
            dialog.show()
            resetApplied()
        }

        val window = dialog.window ?: return

        if (!flagsApplied) {
            flagsApplied = true

            window.clearFlags(
                WindowManager.LayoutParams.FLAG_DIM_BEHIND
            )

            window.addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            )

            window.setDimAmount(0f)
        }

        val corner = home.dockCornerRadius()

        if (corner != lastCorner) {
            lastCorner = corner

            window.setBackgroundDrawable(
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(0x38FFFFFF)
                    cornerRadius = corner
                }
            )
        }

        val blur = home.dp(24f).toInt()

        if (blur != lastBlur) {
            lastBlur = blur
            window.setBackgroundBlurRadius(blur)
        }

        home.getLocationOnScreen(screenLocation)

        val x = (
            screenLocation[0] +
                home.dockRect.left +
                shift
            ).toInt()

        val y = (
            screenLocation[1] +
                home.dockRect.top
            ).toInt()

        val w = home.dockRect.width().toInt()
        val h = home.dockRect.height().toInt()

        if (x != lastX || y != lastY || w != lastW || h != lastH) {
            lastX = x
            lastY = y
            lastW = w
            lastH = h

            val params = window.attributes

            params.gravity = Gravity.TOP or Gravity.LEFT
            params.x = x
            params.y = y
            params.width = w
            params.height = h

            window.attributes = params
        }

        if (!active) {
            active = true
            DockGlassOverlayRegistry.setActive(home, true)
            home.invalidate()
        }

        // El contenido del dock (iconos y borde) no cambia cuando solo se
        // mueve la ventana, p. ej. al cambiar de página: se redibuja como
        // mucho ~30 veces por segundo, o al momento si cambió su tamaño
        val now = android.os.SystemClock.uptimeMillis()
        val resized = w != drawnW || h != drawnH || corner != drawnCorner

        if (resized || now - lastContentDraw >= 33L) {
            lastContentDraw = now
            drawnW = w
            drawnH = h
            drawnCorner = corner

            content.invalidate()
        }
    }

    private fun hide() {
        if (dialog.isShowing) {
            dialog.dismiss()
        }

        if (active) {
            active = false
            DockGlassOverlayRegistry.setActive(home, false)
            home.invalidate()
        }
    }

    fun detach() {
        if (!attached) return

        attached = false

        if (home.viewTreeObserver.isAlive) {
            home.viewTreeObserver.removeOnPreDrawListener(
                preDrawListener
            )
        }

        hide()
    }
}
