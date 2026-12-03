
package com.mio.launcher

import android.app.Activity
import android.app.Dialog
import android.app.WallpaperManager
import android.content.Intent
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.Toast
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

        private val glassRect = RectF()
        private val glassPath = Path()

        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        override fun onSizeChanged(
            w: Int,
            h: Int,
            oldw: Int,
            oldh: Int
        ) {
            super.onSizeChanged(w, h, oldw, oldh)

            val wf = w.toFloat()
            val hf = h.toFloat()
            val radius = home.dp(38f)
            val rimW = home.dp(1.8f)
            val glowW = home.dp(7f)

            glassPath.reset()
            glassPath.addRoundRect(
                0f, 0f, wf, hf, radius, radius, Path.Direction.CW
            )

            // Brillo suave en la parte de arriba del cristal.
            sheenPaint.shader = LinearGradient(
                0f, 0f, 0f, hf * 0.55f,
                0x78FFFFFF, 0x00FFFFFF,
                Shader.TileMode.CLAMP
            )

            // Borde de luz: fuerte arriba-izquierda y abajo-derecha.
            rimPaint.strokeWidth = rimW
            rimPaint.shader = LinearGradient(
                0f, 0f, wf, hf,
                intArrayOf(0xFFFFFFFF.toInt(), 0x33FFFFFF, 0xCCFFFFFF.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )

            // Resplandor interior, más ancho y muy tenue.
            glowPaint.strokeWidth = glowW
            glowPaint.shader = LinearGradient(
                0f, 0f, wf, hf,
                intArrayOf(0x70FFFFFF, 0x00FFFFFF, 0x45FFFFFF),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )

            glassRect.set(
                rimW / 2f,
                rimW / 2f,
                wf - rimW / 2f,
                hf - rimW / 2f
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)

            drawLiquidGlass(canvas)

            canvas.save()
            canvas.translate(
                -home.dockRect.left,
                -home.dockRect.top
            )

            home.drawDockIcons(canvas)

            canvas.restore()
        }

        private fun drawLiquidGlass(canvas: Canvas) {
            if (glassRect.isEmpty) return

            val radius = home.dp(38f)

            canvas.save()
            canvas.clipPath(glassPath)
            canvas.drawPath(glassPath, sheenPaint)

            val inset = home.dp(2f)
            canvas.drawRoundRect(
                glassRect.left + inset,
                glassRect.top + inset,
                glassRect.right - inset,
                glassRect.bottom - inset,
                radius - inset,
                radius - inset,
                glowPaint
            )
            canvas.restore()

            canvas.drawRoundRect(glassRect, radius, radius, rimPaint)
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

        probeWallpaper()
    }

    // PRUEBA: ¿puede el launcher leer la imagen del fondo de pantalla?
    // Muestra un aviso con el resultado. Se quita después de la prueba.
    private fun probeWallpaper() {
        val msg = try {
            val d = WallpaperManager.getInstance(activity).drawable
            if (d == null) {
                "Fondo: NO legible (null)"
            } else {
                "Fondo: SI legible " +
                    d.intrinsicWidth + "x" + d.intrinsicHeight
            }
        } catch (e: Throwable) {
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                !Environment.isExternalStorageManager()
            ) {
                try {
                    activity.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + activity.packageName)
                        )
                    )
                } catch (_: Throwable) {
                }
                "Activa 'Permitir acceso a todos los archivos' y vuelve"
            } else {
                "Fondo: NO legible (" + e.javaClass.simpleName + ")"
            }
        }

        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
    }

    private fun update() {
        if (!attached || activity.isFinishing) {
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
            home.editMode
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

    private fun showOrUpdate(shift: Float) {
        if (!dialog.isShowing) {
            dialog.setContentView(content)
            dialog.setCancelable(false)
            dialog.setCanceledOnTouchOutside(false)
            dialog.show()
        }

        val window = dialog.window ?: return

        window.setBackgroundDrawable(
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(0x38FFFFFF)
                cornerRadius = home.dp(38f)
            }
        )

        window.setBackgroundBlurRadius(
            home.dp(28f).toInt()
        )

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

        home.getLocationOnScreen(screenLocation)

        val params = window.attributes

        params.gravity = Gravity.TOP or Gravity.LEFT

        params.x = (
            screenLocation[0] +
                home.dockRect.left +
                shift
            ).toInt()

        params.y = (
            screenLocation[1] +
                home.dockRect.top
            ).toInt()

        params.width = home.dockRect.width().toInt()
        params.height = home.dockRect.height().toInt()

        window.attributes = params

        window.setLayout(
            params.width,
            params.height
        )

        if (!active) {
            active = true
            DockGlassOverlayRegistry.setActive(home, true)
            home.invalidate()
        }

        content.invalidate()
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
