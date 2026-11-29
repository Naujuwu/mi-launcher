
package com.mio.launcher

import android.app.Activity
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager

internal class DockGlassOverlay(
    private val activity: Activity,
    private val home: HomeView
) {
    private val dialog = Dialog(
        activity,
        R.style.Theme_Launcher_GlassOverlay
    )

    private val content = object : View(activity) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)

            canvas.save()
            canvas.translate(
                -home.dockRect.left,
                -home.dockRect.top
            )

            home.drawDockIcons(canvas)

            canvas.restore()
        }
    }

    fun showOrUpdate() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return

        if (!activity.windowManager.isCrossWindowBlurEnabled) {
            dismiss()
            return
        }

        if (!dialog.isShowing) {
            dialog.setContentView(content)
            dialog.setCancelable(false)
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

        window.decorView.setPadding(0, 0, 0, 0)

        val params = window.attributes

        params.gravity = Gravity.TOP or Gravity.LEFT
        params.x = home.dockRect.left.toInt()
        params.y = home.dockRect.top.toInt()
        params.width = home.dockRect.width().toInt()
        params.height = home.dockRect.height().toInt()

        window.attributes = params

        home.dockGlassOverlayActive = true
        content.invalidate()
        home.invalidate()
    }

    fun invalidateContent() {
        content.invalidate()
    }

    fun dismiss() {
        if (dialog.isShowing) {
            dialog.dismiss()
        }

        home.dockGlassOverlayActive = false
        home.invalidate()
    }
}
