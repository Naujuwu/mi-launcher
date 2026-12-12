package com.mio.launcher

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import kotlin.math.min
import kotlin.math.sqrt

// Modos de muestreo del cristal. Por ahora ambos refractan el fondo de
// pantalla (lo que hay debajo de estas superficies es el wallpaper); si se
// pasa `tint` distinto de 0, lo que hay debajo es ese color (hoja blanca).
internal const val GLASS_FULL = 0
internal const val GLASS_WALLPAPER = 1

// Claves estables por tipo de superficie.
internal const val GLASS_KEY_STACK_PLATE = 1
internal const val GLASS_KEY_WIDGET_HANDLE = 2
internal const val GLASS_KEY_WIDGET_MENU = 3
internal const val GLASS_KEY_STACK_DOTS = 4
internal const val GLASS_KEY_WIDGET_BADGE = 5
internal const val GLASS_KEY_EDIT_BADGE = 6
internal const val GLASS_KEY_FOLDER = 7
internal const val GLASS_KEY_FOLDER_PANEL = 8
internal const val GLASS_KEY_LIB_BAR = 9
internal const val GLASS_KEY_LIB_X = 10
internal const val GLASS_KEY_LIB_CARD = 11
internal const val GLASS_KEY_WS_X = 12
internal const val GLASS_KEY_WS_BAR = 13

/**
 * Estado y recursos de dibujo del cristal.
 *
 * El cristal se dibuja con un Paint cuyo shader es el RuntimeShader AGSL de
 * LiquidGlass (GLASS_AGSL). Cada llamada ajusta los uniforms y dibuja la
 * forma: HWUI guarda una copia del shader con esos valores en el momento de
 * dibujar, así que se puede reutilizar el mismo shader para todas las
 * superficies del fotograma.
 */
private object GlassDraw {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val loc = IntArray(2)

    private val solids = HashMap<Int, Shader>()
    private var bead: RuntimeShader? = null

    // Shader de un solo color (0 = transparente): es lo que hay "debajo" del
    // cristal además del fondo de pantalla
    fun solid(color: Int): Shader =
        solids.getOrPut(color) {
            LinearGradient(
                0f, 0f, 1f, 0f,
                color, color,
                Shader.TileMode.CLAMP
            )
        }

    fun beadShader(): RuntimeShader =
        bead ?: RuntimeShader(GLASS_BEAD_AGSL).also { bead = it }
}

// Claves del cristal: cada llamada usa la suya (no hay caché por clave)
internal fun HomeView.glassKey(base: Int): Int = base

private fun glassUsable(c: Canvas): Boolean =
    LiquidGlass.ready() && c.isHardwareAccelerated

/**
 * Dibuja una superficie de cristal líquido.
 *
 * Devuelve false si no se pudo (Android < 13, sin fondo cargado, canvas por
 * software...). Entonces quien llama dibuja el vidrio plano de siempre.
 *
 * ox / oy: desplazamiento del canvas respecto a la pantalla (páginas,
 * scroll...), para que el cristal refracte el trozo de fondo que de verdad
 * tiene detrás.
 */
internal fun HomeView.drawGlass(
    c: Canvas,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radius: Float,
    key: Int,
    mode: Int = GLASS_FULL,
    tint: Int = 0,
    path: Path? = null,
    clipContent: Boolean = true,
    ox: Float = 0f,
    oy: Float = 0f
): Boolean {
    if (!glassUsable(c)) return false

    if (right - left < 2f || bottom - top < 2f) return false

    // Los botones redondos (el "−") son cuentas de cristal que no leen el fondo
    if (key == GLASS_KEY_EDIT_BADGE || key == GLASS_KEY_WIDGET_BADGE) {
        return drawGlassBead(c, left, top, right, bottom)
    }

    return paintGlass(
        c, left, top, right, bottom, radius, path, tint, ox, oy, false
    )
}

internal fun HomeView.drawGlassSurface(
    c: Canvas,
    rect: RectF,
    radius: Float
): Boolean {
    if (!glassUsable(c)) return false

    // La pill de Search se dibuja con el canvas desplazado igual que el dock
    val dx = if (rect === pillRect) dockShift() else 0f

    return paintGlass(
        c,
        rect.left, rect.top, rect.right, rect.bottom,
        radius, null, 0, dx, 0f, false
    )
}

// Dock con cristal real. false → se dibuja el dock plano.
internal fun HomeView.drawLiquidDock(
    c: Canvas,
    shift: Float
): Boolean {
    if (!glassUsable(c)) return false

    val radius = dockCornerRadius()

    val ok = paintGlass(
        c,
        dockRect.left, dockRect.top, dockRect.right, dockRect.bottom,
        radius, null, 0, shift, 0f, true
    )

    if (!ok) return false

    drawDockIcons(c)

    return true
}

private fun HomeView.paintGlass(
    c: Canvas,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radius: Float,
    path: Path?,
    tint: Int,
    ox: Float,
    oy: Float,
    dock: Boolean
): Boolean {
    val shader = LiquidGlass.shader ?: return false
    val cfg = LiquidGlass.config

    val w = right - left
    val h = bottom - top
    val minDim = min(w, h)

    if (minDim < 2f) return false

    val r = radius.coerceIn(0f, minDim / 2f)

    val bevel: Float
    val strength: Float
    val blur: Float

    if (dock) {
        bevel = dp(cfg.bevelDp)
        strength = dp(cfg.refractionDp * cfg.refractionScale)
        blur = dp(cfg.dockBlurRadiusDp * cfg.blurRadiusScale)
    } else {
        bevel = (minDim * cfg.surfaceBevelScale).coerceIn(
            dp(cfg.surfaceBevelMinDp),
            dp(cfg.surfaceBevelMaxDp)
        )
        strength = (minDim * cfg.surfaceRefractionScale).coerceIn(
            dp(cfg.surfaceRefractionMinDp),
            dp(cfg.surfaceRefractionMaxDp)
        ) * cfg.refractionScale
        blur = dp(cfg.surfaceBlurRadiusDp * cfg.blurRadiusScale)
    }

    // Posición de esta vista en pantalla: el fondo se dibuja en coordenadas
    // de pantalla
    getLocationOnScreen(GlassDraw.loc)

    // Sin tinte propio, lo que hay debajo del cristal es el fondo con el velo
    // de "Dim wallpaper" (que se dibuja en la vista del fondo)
    val under = if (tint != 0) tint else dimBackground.color

    shader.setInputShader("content", GlassDraw.solid(under))
    shader.setFloatUniform("inset", left, top)
    shader.setFloatUniform("size", w, h)
    shader.setFloatUniform(
        "origin",
        ox + GlassDraw.loc[0],
        oy + GlassDraw.loc[1]
    )
    shader.setFloatUniform("radius", r)
    shader.setFloatUniform("bevel", min(bevel, minDim / 2f))
    shader.setFloatUniform("strength", strength)
    shader.setFloatUniform("blurR", blur)

    val paint = GlassDraw.paint

    paint.shader = shader

    if (path != null) {
        c.drawPath(path, paint)
    } else {
        c.drawRoundRect(left, top, right, bottom, r, r, paint)
    }

    paint.shader = null

    return true
}

// Cuenta de cristal redonda (el "−" del modo edición)
private fun HomeView.drawGlassBead(
    c: Canvas,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float
): Boolean {
    val d = min(right - left, bottom - top)
    val r = d / 2f
    val cx = (left + right) / 2f
    val cy = (top + bottom) / 2f

    val cfg = LiquidGlass.config
    val len = sqrt(
        cfg.lightDirectionX * cfg.lightDirectionX +
            cfg.lightDirectionY * cfg.lightDirectionY
    ).coerceAtLeast(0.001f)

    val shader = GlassDraw.beadShader()

    shader.setFloatUniform("size", d, d)
    shader.setFloatUniform("radius", r)
    shader.setFloatUniform("hair", dp(1f))
    shader.setFloatUniform(
        "lightDir",
        cfg.lightDirectionX / len,
        cfg.lightDirectionY / len
    )

    val paint = GlassDraw.paint

    c.save()
    c.translate(cx - r, cy - r)

    paint.shader = shader
    c.drawCircle(r, r, r, paint)
    paint.shader = null

    c.restore()

    return true
}
