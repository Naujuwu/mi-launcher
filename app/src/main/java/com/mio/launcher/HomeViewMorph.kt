package com.mio.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

// ───────────── Morph "gota de cristal" (estilo iOS 26) ─────────────
// El menú nace del icono como una gota que se infla, con el contenido
// borroso, y se asienta en el panel. Al cerrar hace el camino inverso.

// Ajusta aquí la velocidad y la forma
private const val MORPH_OPEN_MS = 340L
private const val MORPH_CLOSE_MS = 260L
private const val MORPH_SWELL = 0.07f      // cuánto se infla a mitad de camino
private const val MORPH_BLUR_DP = 14f      // desenfoque inicial del contenido

private var morphNode: RenderNode? = null

private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

private fun smooth(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun easeOut(x: Float): Float {
    val t = 1f - x.coerceIn(0f, 1f)
    return 1f - t * t * t
}

internal fun HomeView.startMenuMorph(opening: Boolean) {
    // Si se cierra a medio abrir, sigue desde donde estaba
    val from = if (opening) 0f else if (menu.morphAnim?.isRunning == true) menu.morphP else 1f
    val to = if (opening) 1f else 0f

    menu.morphAnim?.cancel()
    menu.closing = false

    if (!Motion.enabled()) {
        menu.morphP = to
        return
    }

    menu.closing = !opening
    menu.morphP = from

    val a = ValueAnimator.ofFloat(from, to)
    a.duration = if (opening) MORPH_OPEN_MS else MORPH_CLOSE_MS
    a.interpolator = LinearInterpolator()

    a.addUpdateListener {
        menu.morphP = it.animatedValue as Float
        invalidate()
        refreshWidgetLabels()
    }

    a.addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            if (menu.morphAnim !== animation) return

            menu.closing = false
            invalidate()
            refreshWidgetLabels()
        }
    })

    menu.morphAnim = a
    a.start()
}

/**
 * Dibuja el panel del menú en el punto [menu.morphP] de la transformación.
 * [surface] pinta el cristal en el rectángulo dado y [content] las filas en
 * sus coordenadas finales.
 */
internal fun HomeView.drawMorphPanel(
    c: Canvas,
    surface: (Canvas, Float) -> Unit,
    content: (Canvas) -> Unit
) {
    val p = menu.morphP.coerceIn(0f, 1f)
    val src = menu.icon
    val dst = menu.panel
    val r = menu.morphRect

    if (p >= 1f) {
        r.set(dst)
        surface(c, dp(28f))
        content(c)
        return
    }

    val swell = 1f + MORPH_SWELL * sin(PI.toFloat() * p)
    val move = easeOut(p)

    val w = mix(src.width(), dst.width(), easeOut(p)) * swell
    val h = mix(src.height(), dst.height(), smooth(p)) * swell
    val cx = mix(src.centerX(), dst.centerX(), move)
    val cy = mix(src.centerY(), dst.centerY(), move)

    r.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)

    // De gota redonda a las esquinas del panel
    val rad = mix(min(w, h) / 2f, dp(28f), smooth(p))

    // La gota aparece enseguida y se funde al volver al icono
    val bodyAlpha = (255 * smooth(p / 0.18f)).toInt()
    val layer = c.saveLayerAlpha(
        0f, 0f, width.toFloat(), height.toFloat(), bodyAlpha
    )

    surface(c, rad)

    menu.morphPath.rewind()
    menu.morphPath.addRoundRect(r, rad, rad, android.graphics.Path.Direction.CW)

    c.save()
    c.clipPath(menu.morphPath)

    val scale = mix(0.65f, 1f, move) * swell
    val alpha = smooth((p - 0.12f) / 0.45f)

    c.translate(cx, cy)
    c.scale(scale, scale)
    c.translate(-dst.centerX(), -dst.centerY())

    val blur = dp(MORPH_BLUR_DP) * (1f - smooth(p / 0.85f))

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && c.isHardwareAccelerated) {
        val node = morphNode ?: RenderNode("menuMorph").also { morphNode = it }

        node.setPosition(0, 0, width, height)
        content(node.beginRecording())
        node.endRecording()

        node.alpha = alpha
        node.setRenderEffect(
            if (blur > 0.5f) {
                RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL)
            } else {
                null
            }
        )

        c.drawRenderNode(node)
    } else {
        val l = c.saveLayerAlpha(
            0f, 0f, width.toFloat(), height.toFloat(), (255 * alpha).toInt()
        )
        content(c)
        c.restoreToCount(l)
    }

    c.restore()
    c.restoreToCount(layer)
}
