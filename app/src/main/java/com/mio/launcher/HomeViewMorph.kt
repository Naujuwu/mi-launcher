package com.mio.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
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
internal const val MORPH_OPEN_MS = 340L
internal const val MORPH_CLOSE_MS = 260L
private const val MORPH_SWELL = 0.07f      // cuánto se infla a mitad de camino
private const val MORPH_BLUR_DP = 14f      // desenfoque inicial del contenido

private var morphNode: RenderNode? = null
private var folderNode: RenderNode? = null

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

// Inflado a mitad de camino (1 al empezar y al terminar)
internal fun morphSwell(p: Float): Float =
    1f + MORPH_SWELL * sin(PI.toFloat() * p.coerceIn(0f, 1f))

internal fun HomeView.drawMorphPanel(
    c: Canvas,
    surface: (Canvas, Float) -> Unit,
    content: (Canvas) -> Unit
) = drawMorph(
    c, menu.morphP, menu.icon, menu.panel,
    menu.morphRect, menu.morphPath, surface, content
)

/**
 * Transforma la gota [src] en el panel [dst] según [progress] (0 → 1).
 * [surface] pinta el cristal en [r] y [content] dibuja el contenido en
 * las coordenadas finales del panel.
 */
internal fun HomeView.drawMorph(
    c: Canvas,
    progress: Float,
    src: RectF,
    dst: RectF,
    r: RectF,
    path: Path,
    surface: (Canvas, Float) -> Unit,
    content: (Canvas) -> Unit
) {
    val p = progress.coerceIn(0f, 1f)

    if (p >= 1f) {
        r.set(dst)
        surface(c, dp(28f))
        content(c)
        return
    }

    val swell = morphSwell(p)
    val move = easeOut(p)

    val w = mix(src.width(), dst.width(), move) * swell
    val h = mix(src.height(), dst.height(), smooth(p)) * swell
    val cx = mix(src.centerX(), dst.centerX(), move)
    val cy = mix(src.centerY(), dst.centerY(), move)

    r.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)

    // De gota redonda a las esquinas del panel
    val rad = mix(min(w, h) / 2f, dp(28f), smooth(p))

    // La gota aparece enseguida y se funde al volver a su origen
    val layer = c.saveLayerAlpha(
        0f, 0f, width.toFloat(), height.toFloat(),
        (255 * smooth(p / 0.18f)).toInt()
    )

    surface(c, rad)

    path.rewind()
    path.addRoundRect(r, rad, rad, Path.Direction.CW)

    c.save()
    c.clipPath(path)

    val scale = mix(0.65f, 1f, move) * swell

    c.translate(cx, cy)
    c.scale(scale, scale)
    c.translate(-dst.centerX(), -dst.centerY())

    drawBlurred(
        c, "menu",
        dp(MORPH_BLUR_DP) * (1f - smooth(p / 0.85f)),
        smooth((p - 0.12f) / 0.45f),
        content
    )

    c.restore()
    c.restoreToCount(layer)
}

// Contenido de la carpeta: borroso mientras el panel crece o se encoge
internal fun HomeView.drawFolderMorphContent(
    c: Canvas,
    p: Float,
    content: (Canvas) -> Unit
) {
    if (p >= 0.999f) {
        content(c)
        return
    }

    drawBlurred(
        c, "folder",
        dp(MORPH_BLUR_DP) * (1f - smooth(p / 0.9f)),
        smooth((p - 0.1f) / 0.5f),
        content
    )
}

private fun HomeView.drawBlurred(
    c: Canvas,
    key: String,
    blur: Float,
    alpha: Float,
    content: (Canvas) -> Unit
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && c.isHardwareAccelerated) {
        val node = if (key == "menu") {
            morphNode ?: RenderNode("menuMorph").also { morphNode = it }
        } else {
            folderNode ?: RenderNode("folderMorph").also { folderNode = it }
        }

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
}
