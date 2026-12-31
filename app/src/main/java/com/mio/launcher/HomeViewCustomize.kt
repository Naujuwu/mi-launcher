package com.mio.launcher

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import com.mio.launcher.ui.IconRenderer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// Panel inferior "Customize" (se abre desde el menú de la píldora de edición).
// Por ahora solo es la parte visual: el icono de sol, el título, el icono de
// "dos cuadros" y las cuatro opciones Default / Dark / Clear / Tinted.
// Tocar una opción solo cambia la marca de selección; la función de cada
// elemento se añadirá después.

// Factor de tamaño de los iconos grandes (apps, widgets y dock). Subirlo
// hace crecer todo más; 1.0 = sin cambio
internal const val LARGE_ICON_SCALE = 1.10f

// Opacidad del oscurecido del fondo (0-255) con "Dim wallpaper" activado
internal const val DIM_WALLPAPER_ALPHA = 0x66

internal class CustomizeState {
    var open = false

    // 0 = cerrado, 1 = abierto del todo
    var t = 0f
    var anim: ValueAnimator? = null

    // 0 Default, 1 Dark, 2 Clear, 3 Tinted
    var selected = 0

    // Zonas de toque (se actualizan al dibujar)
    val panel = RectF()
    val items = Array(4) { RectF() }

    // Zona del icono de dos cuadros (iconos grandes sí / no)
    val toggle = RectF()
    var pressToggle = false

    // Zona del icono del sol (oscurecer el fondo de pantalla)
    val sun = RectF()
    var pressSun = false

    var pressItem = -1
    var pressOutside = false

    // Deslizador de nivel de cristal (Clear <-> Tinted): zona de toque y
    // recorrido del centro de la bolita
    val slider = RectF()
    var sliderX0 = 0f
    var sliderX1 = 0f
    var dragSlider = false

    // Tinted: deslizadores de tono e intensidad, y cuál se arrastra (-1 = no)
    val tintBars = Array(2) { RectF() }
    var tintX0 = 0f
    var tintX1 = 0f
    var dragTint = -1

    // Fila "Wallpaper Motion"
    val motion = RectF()
    var pressMotion = false

    // Light / Dark / Auto (solo con Clear)
    val tones = Array(3) { RectF() }
    var pressTone = -1

    // Always / Auto (solo con Dark)
    val modes = Array(2) { RectF() }
    var pressMode = -1
}

private val CU_LABELS = arrayOf("Default", "Dark", "Clear", "Tinted")

// Fondo del panel: blanco translúcido (cristal). Estos son los dos únicos
// valores que hay que tocar para hacerlo más o menos blanco.
private const val CU_GLASS_TOP = 0x8CFFFFFF.toInt()
private const val CU_GLASS_BOTTOM = 0x80FFFFFF.toInt()

// Sin desenfoque (Android < 12) hace falta más opacidad para tapar lo de detrás
private const val CU_GLASS_TOP_NOBLUR = 0xB8FFFFFF.toInt()
private const val CU_GLASS_BOTTOM_NOBLUR = 0xB0FFFFFF.toInt()

private const val CU_BLUR_DP = 22f

// Paint del panel: su color queda opaco porque el alpha de la Paint
// multiplica al del shader
private val cuPanel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = Color.BLACK
}

private val cuFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = Color.BLACK
}

private val cuRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    color = 0xB3FFFFFF.toInt()
}

private val cuStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
    color = Color.WHITE
}

private val cuSolid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = Color.WHITE
}

private val cuTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textAlign = Paint.Align.CENTER
}

private val cuLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = Paint.Align.CENTER
}

private val cuPill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0x40FFFFFF
}

private val cuIcon = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

private val cuTrack = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0x59FFFFFF
}

private val cuThumbRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0x22000000
}

private val cuRect = RectF()
private val cuPath = Path()

// Desenfoque del inicio detrás del panel
private var cuNode: RenderNode? = null
private var cuBlurApplied = -1f

// ── Apertura y cierre ──

internal fun HomeView.openCustomize() {
    val cs = customize

    if (cs.open) return

    cs.open = true
    cs.pressItem = -1
    cs.pressOutside = false

    // La marca de selección refleja el modo de iconos guardado
    cs.selected = iconStyle

    // Con Dark "Auto" sigue marcado Dark aunque ahora se vean los claros
    if (darkAuto) cs.selected = 1

    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

    animateCustomize(1f)
}

internal fun HomeView.closeCustomize() {
    val cs = customize

    if (!cs.open) return

    cs.open = false
    cs.pressItem = -1
    cs.pressOutside = false

    animateCustomize(0f)
}

private fun HomeView.animateCustomize(target: Float) {
    val cs = customize

    cs.anim?.cancel()

    val a = ValueAnimator.ofFloat(cs.t, target)

    Motion.standard(a, entering = target > 0f)

    a.addUpdateListener {
        cs.t = it.animatedValue as Float
        invalidate()
    }

    cs.anim = a
    a.start()
}

// ── Geometría ──

// Coloca el panel según el progreso t y devuelve el radio de las esquinas
private fun HomeView.layoutCustomize(t: Float): Float {
    val cs = customize

    val w = width.toFloat()
    val h = height.toFloat()

    val margin = dp(8f)
    val pw = w - margin * 2f
    // El deslizador y Wallpaper Motion solo están en Default
    val ph = pw * when (cs.selected) {
        0 -> 0.71f
        1, 2 -> 0.58f
        else -> 0.77f
    }

    val bottomGap = margin + min(bottomInset, dp(40f)) * 0.4f
    val restTop = h - bottomGap - ph

    // Sube desde abajo
    val top = restTop + (1f - t) * (ph + bottomGap + dp(24f))

    cs.panel.set(margin, top, margin + pw, top + ph)

    return pw * 0.52f * 0.19f
}

// Borde superior del panel con el estilo elegido AHORA. El panel cambia de
// alto al cambiar de estilo y customize.panel puede tener aún el alto
// anterior hasta que se vuelva a dibujar
internal fun HomeView.customizeTop(): Float {
    layoutCustomize(customize.t)

    return customize.panel.top
}

// El inicio no se dibuja bajo el panel (ahí va el cristal con su desenfoque)
internal fun HomeView.clipOutCustomizePanel(c: Canvas) {
    val t = customize.t

    if (t <= 0.001f) return

    val r = layoutCustomize(t)

    cuPath.reset()
    cuPath.addRoundRect(customize.panel, r, r, Path.Direction.CW)

    c.clipOutPath(cuPath)
}

// Un icono real del launcher para previsualizar los estilos
private var cuSamplePkg: String? = null
private var cuSamplePx = -1
private var cuSampleLight: Bitmap? = null
private var cuSampleDark: Bitmap? = null

private fun HomeView.customizeSamplePkg(): String? {
    for (pkg in store.dock) {
        if (pkg != null && apps[pkg] != null) return pkg
    }

    for (page in store.pages) {
        for (slot in page) {
            if (slot != null && apps[slot] != null) return slot
        }
    }

    return null
}

// Las muestras se dibujan siempre desde el icono original (en modo Default
// y en modo Dark), así no dependen de cuál esté activo en el inicio
private fun HomeView.prepareSamples() {
    val pkg = customizeSamplePkg()

    if (pkg == null) {
        cuSamplePkg = null
        cuSampleLight = null
        cuSampleDark = null
        return
    }

    if (pkg == cuSamplePkg && cuSamplePx == iconPx && cuSampleLight != null) return

    cuSamplePkg = pkg
    cuSamplePx = iconPx
    cuSampleLight = null
    cuSampleDark = null

    try {
        val pm = act.packageManager

        fun drawable() = pm.getLaunchIntentForPackage(pkg)
            ?.let { pm.getActivityIcon(it) }
            ?: pm.getApplicationIcon(pkg)

        cuSampleLight = IconRenderer.roundedIcon(drawable(), iconPx, squircle, false)
        cuSampleDark = IconRenderer.roundedIcon(drawable(), iconPx, squircle, true)
    } catch (_: Throwable) {
        // Sin muestra propia: se usa el icono del inicio si está en Default
        cuSampleLight = if (darkIcons) null else apps[pkg]?.icon
        cuSampleDark = null
    }
}

private fun HomeView.customizeSampleIcon(): Bitmap? {
    prepareSamples()

    return cuSampleLight
}

private fun HomeView.customizeSampleDark(): Bitmap? {
    prepareSamples()

    return cuSampleDark
}

// ── Dibujo ──

internal fun HomeView.drawCustomize(c: Canvas, t: Float) {
    if (t <= 0.001f) return

    val cs = customize

    val radius = layoutCustomize(t)

    val left = cs.panel.left
    val top = cs.panel.top
    val pw = cs.panel.width()
    val ph = cs.panel.height()

    // Las posiciones de la cabecera y las opciones son las de siempre
    // (el panel es más alto solo por el deslizador de abajo)
    val base = pw * 0.52f

    // Cristal: inicio desenfocado + tinte blanco + borde fino
    cuPath.reset()
    cuPath.addRoundRect(cs.panel, radius, radius, Path.Direction.CW)

    // Cristal líquido; si no hay, el inicio desenfocado de siempre
    val glassPanel = drawGlass(
        c, left, top, left + pw, top + ph, radius,
        GLASS_KEY_CUSTOMIZE, GLASS_FULL, 0, cuPath
    )

    val blurred = !glassPanel && drawCustomizeBlur(c)

    if (!glassPanel) cuPanel.shader = LinearGradient(
        0f,
        top,
        0f,
        top + ph,
        intArrayOf(
            if (blurred) CU_GLASS_TOP else CU_GLASS_TOP_NOBLUR,
            if (blurred) CU_GLASS_BOTTOM else CU_GLASS_BOTTOM_NOBLUR
        ),
        null,
        Shader.TileMode.CLAMP
    )

    if (!glassPanel) {
        c.drawPath(cuPath, cuPanel)

        cuPanel.shader = null

        cuRim.strokeWidth = dp(1f)
        c.drawRoundRect(cs.panel, radius, radius, cuRim)
    }

    // Cabecera: sol a la izquierda, título al centro, dos cuadros a la derecha
    val headerY = top + base * 0.155f
    val iconS = pw * 0.056f

    val sx = left + pw * 0.09f

    cs.sun.set(sx - iconS * 1.3f, headerY - iconS * 1.3f, sx + iconS * 1.3f, headerY + iconS * 1.3f)

    // Relleno cuando "Dim wallpaper" está activo
    drawSunGlyph(c, sx, headerY, iconS, dimP)

    val gx = left + pw - pw * 0.09f
    val gs = iconS * 1.3f

    cs.toggle.set(gx - gs, headerY - gs, gx + gs, headerY + gs)

    drawSquaresGlyph(c, gx, headerY, gs, largeP)

    cuTitle.typeface = SfFont.bold()
    cuTitle.textSize = pw * 0.043f
    cuTitle.setShadowLayer(dp(3f), 0f, dp(1f), 0x55000000)

    c.drawText(
        "Customize",
        left + pw / 2f,
        headerY - (cuTitle.ascent() + cuTitle.descent()) / 2f,
        cuTitle
    )

    // Opciones (iconos más grandes)
    val sample = customizeSampleIcon()
    val sampleDark = customizeSampleDark()
    // Mismo tamaño que los iconos del inicio
    val iconSz = iconSize
    val iconTop = top + base * 0.30f
    val labelY = top + base * 0.745f

    cuLabel.textSize = pw * 0.036f
    cuLabel.setShadowLayer(dp(3f), 0f, dp(1f), 0x55000000)

    for (i in 0 until 4) {
        val cx = left + pw * (0.16f + i * 0.227f)
        val il = cx - iconSz / 2f

        drawStyleIcon(c, sample, sampleDark, i, il, iconTop, iconSz)

        val selected = i == cs.selected

        cuLabel.typeface = if (selected) SfFont.bold() else SfFont.regular()
        cuLabel.color = if (selected) Color.WHITE else 0xE6FFFFFF.toInt()

        val tw = cuLabel.measureText(CU_LABELS[i])
        val pillH = pw * 0.078f
        val pillW = tw + pw * 0.06f

        if (selected) {
            cuRect.set(
                cx - pillW / 2f,
                labelY - pillH / 2f,
                cx + pillW / 2f,
                labelY + pillH / 2f
            )

            c.drawRoundRect(cuRect, pillH / 2f, pillH / 2f, cuPill)
        }

        c.drawText(
            CU_LABELS[i],
            cx,
            labelY - (cuLabel.ascent() + cuLabel.descent()) / 2f,
            cuLabel
        )

        // Zona de toque: icono + etiqueta
        cs.items[i].set(
            cx - pw * 0.11f,
            iconTop - dp(4f),
            cx + pw * 0.11f,
            labelY + pillH / 2f + dp(4f)
        )
    }

    for (r in cs.tones) r.setEmpty()
    for (r in cs.modes) r.setEmpty()

    if (cs.selected == 1) drawDarkModes(c, left, labelY + pw * 0.11f, pw)

    if (cs.selected >= 2) drawClearTones(c, left, labelY + pw * 0.11f, pw)

    for (r in cs.tintBars) r.setEmpty()

    if (cs.selected == 3) {
        drawTintBar(c, 0, left, labelY + pw * 0.215f, pw)
        drawTintBar(c, 1, left, labelY + pw * 0.310f, pw)
    }

    if (cs.selected == 0) {
        // Nivel de cristal: Clear <-> Tinted
        drawLevelSlider(c, left, labelY + pw * 0.135f, pw)

        // Movimiento del wallpaper: activado / desactivado
        drawMotionRow(c, left, labelY + pw * 0.245f, pw)
    } else {
        // Ocultos: tampoco reciben toques
        cs.slider.setEmpty()
        cs.motion.setEmpty()
    }
}

private fun HomeView.drawDarkModes(
    c: Canvas,
    left: Float,
    cy: Float,
    pw: Float
) {
    val names = arrayOf("Always", "Auto")

    cuLabel.textSize = pw * 0.036f

    for (i in names.indices) {
        val cx = left + pw * (0.33f + i * 0.34f)
        val selected = (i == 1) == darkAuto
        val r = customize.modes[i]

        r.set(cx - pw * 0.165f, cy - pw * 0.05f, cx + pw * 0.165f, cy + pw * 0.05f)

        if (selected) c.drawRoundRect(r, r.height() / 2f, r.height() / 2f, cuPill)

        cuLabel.typeface = if (selected) SfFont.bold() else SfFont.regular()
        cuLabel.color = if (selected) Color.WHITE else 0x99FFFFFF.toInt()

        c.drawText(
            names[i],
            cx,
            cy - (cuLabel.ascent() + cuLabel.descent()) / 2f,
            cuLabel
        )
    }
}

private fun HomeView.drawClearTones(
    c: Canvas,
    left: Float,
    cy: Float,
    pw: Float
) {
    val names = arrayOf("Light", "Dark", "Auto")

    cuLabel.textSize = pw * 0.036f

    for (i in names.indices) {
        val cx = left + pw * (0.29f + i * 0.21f)
        val selected = i == toneNow
        val r = customize.tones[i]

        r.set(cx - pw * 0.095f, cy - pw * 0.048f, cx + pw * 0.095f, cy + pw * 0.048f)

        if (selected) c.drawRoundRect(r, r.height() / 2f, r.height() / 2f, cuPill)

        cuLabel.typeface = if (selected) SfFont.bold() else SfFont.regular()
        cuLabel.color = if (selected) Color.WHITE else 0x99FFFFFF.toInt()

        c.drawText(
            names[i],
            cx,
            cy - (cuLabel.ascent() + cuLabel.descent()) / 2f,
            cuLabel
        )
    }
}

private fun HomeView.drawMotionRow(
    c: Canvas,
    left: Float,
    cy: Float,
    pw: Float
) {
    val cs = customize

    cs.motion.set(left + pw * 0.05f, cy - pw * 0.05f, left + pw * 0.95f, cy + pw * 0.055f)

    cuLabel.typeface = SfFont.regular()
    cuLabel.color = Color.WHITE
    cuLabel.textAlign = Paint.Align.LEFT

    c.drawText(
        "Wallpaper Motion",
        left + pw * 0.08f,
        cy - (cuLabel.ascent() + cuLabel.descent()) / 2f,
        cuLabel
    )

    cuLabel.textAlign = Paint.Align.CENTER

    // Interruptor estilo iOS
    val sw = pw * 0.14f
    val sh = pw * 0.066f
    val x1 = left + pw * 0.92f
    val x0 = x1 - sw

    cuRect.set(x0, cy - sh / 2f, x1, cy + sh / 2f)

    cuFill.color = if (wallpaperMotion) 0xFF34C759.toInt() else 0x59FFFFFF
    c.drawRoundRect(cuRect, sh / 2f, sh / 2f, cuFill)
    cuFill.color = Color.BLACK

    val pad = sh * 0.08f
    val tw = sw * 0.60f
    val tl = if (wallpaperMotion) x1 - pad - tw else x0 + pad

    cuRect.set(tl, cy - sh / 2f + pad, tl + tw, cy + sh / 2f - pad)
    c.drawRoundRect(cuRect, sh / 2f, sh / 2f, cuSolid)
}

// ── Deslizadores de color (Tinted) ──

private fun HomeView.drawTintBar(
    c: Canvas,
    index: Int,
    left: Float,
    cy: Float,
    pw: Float
) {
    val cs = customize
    val x0 = left + pw * 0.10f
    val x1 = left + pw * 0.90f
    val h = pw * 0.055f
    val r = h / 2f

    cs.tintX0 = x0 + r
    cs.tintX1 = x1 - r
    cs.tintBars[index].set(x0, cy - pw * 0.045f, x1, cy + pw * 0.045f)

    val colors = if (index == 0) {
        IntArray(7) {
            Color.HSVToColor(floatArrayOf(it * 60f, tintSat * 0.85f, 1f))
        }
    } else {
        intArrayOf(
            Color.WHITE,
            Color.HSVToColor(floatArrayOf(tintHue * 360f, 0.85f, 1f))
        )
    }

    cuFill.shader = LinearGradient(
        cs.tintX0, 0f, cs.tintX1, 0f, colors, null, Shader.TileMode.CLAMP
    )

    cuRect.set(x0, cy - r, x1, cy + r)
    c.drawRoundRect(cuRect, r, r, cuFill)
    cuFill.shader = null

    val v = if (index == 0) tintHue else tintSat
    val tx = cs.tintX0 + v * (cs.tintX1 - cs.tintX0)

    c.drawCircle(tx, cy, r + dp(2f), cuSolid)

    cuFill.color = tintColor()
    c.drawCircle(tx, cy, r - dp(2f), cuFill)
    cuFill.color = Color.BLACK
}

private fun HomeView.setTintFromX(x: Float, save: Boolean) {
    val cs = customize
    val span = cs.tintX1 - cs.tintX0

    if (span <= 1f || cs.dragTint < 0) return

    val v = ((x - cs.tintX0) / span).coerceIn(0f, 1f)

    changeTint(
        if (cs.dragTint == 0) v else tintHue,
        if (cs.dragTint == 1) v else tintSat,
        save
    )
}

// ── Deslizador de nivel de cristal (Clear <-> Tinted) ──

private fun HomeView.drawLevelSlider(
    c: Canvas,
    left: Float,
    cy: Float,
    pw: Float
) {
    val cs = customize

    val x0 = left + pw * 0.20f
    val x1 = left + pw * 0.80f
    val thumbW = pw * 0.085f
    val thumbH = pw * 0.05f

    // La bolita recorre de borde a borde de la pista sin salirse
    val tx0 = x0 + thumbW / 2f
    val tx1 = x1 - thumbW / 2f

    cs.sliderX0 = tx0
    cs.sliderX1 = tx1

    cs.slider.set(
        x0 - pw * 0.05f,
        cy - pw * 0.065f,
        x1 + pw * 0.05f,
        cy + pw * 0.065f
    )

    drawLevelGlyph(c, left + pw * 0.105f, cy, pw * 0.05f, false)
    drawLevelGlyph(c, left + pw * 0.895f, cy, pw * 0.05f, true)

    val trackH = dp(4f)

    cuRect.set(x0, cy - trackH / 2f, x1, cy + trackH / 2f)
    c.drawRoundRect(cuRect, trackH / 2f, trackH / 2f, cuTrack)

    val tx = tx0 + LiquidGlass.glassLevel * (tx1 - tx0)
    val ring = dp(1f)

    cuRect.set(
        tx - thumbW / 2f - ring,
        cy - thumbH / 2f - ring,
        tx + thumbW / 2f + ring,
        cy + thumbH / 2f + ring
    )

    c.drawRoundRect(cuRect, thumbH / 2f + ring, thumbH / 2f + ring, cuThumbRing)

    cuRect.set(
        tx - thumbW / 2f,
        cy - thumbH / 2f,
        tx + thumbW / 2f,
        cy + thumbH / 2f
    )

    c.drawRoundRect(cuRect, thumbH / 2f, thumbH / 2f, cuSolid)
}

// Dos cuadros superpuestos: de contorno (Clear) o rellenos (Tinted)
private fun HomeView.drawLevelGlyph(
    c: Canvas,
    cx: Float,
    cy: Float,
    s: Float,
    filled: Boolean
) {
    val w = s * 1.05f
    val h = s * 0.8f
    val rr = s * 0.2f
    val d = s * 0.3f

    cuStroke.strokeWidth = max(dp(1.5f), s * 0.07f)

    for (k in 0..1) {
        val o = if (k == 0) -d / 2f else d / 2f

        cuRect.set(
            cx - w / 2f + o,
            cy - h / 2f + o,
            cx + w / 2f + o,
            cy + h / 2f + o
        )

        if (filled) {
            cuSolid.alpha = if (k == 0) 140 else 235
            c.drawRoundRect(cuRect, rr, rr, cuSolid)
            cuSolid.alpha = 255
        } else {
            c.drawRoundRect(cuRect, rr, rr, cuStroke)
        }
    }
}

// Mueve el nivel según la posición del dedo (save = true al soltar)
private fun HomeView.setLevelFromX(x: Float, save: Boolean) {
    val cs = customize
    val span = cs.sliderX1 - cs.sliderX0

    if (span <= 1f) return

    val lv = ((x - cs.sliderX0) / span).coerceIn(0f, 1f)

    LiquidGlass.setGlassLevel(context, lv, save)
    invalidate()
}

// Dibuja el inicio desenfocado dentro del panel (cuPath). Devuelve false si
// no se pudo (Android < 12 o sin aceleración por hardware)
private fun HomeView.drawCustomizeBlur(c: Canvas): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
    if (!c.isHardwareAccelerated) return false

    val node = cuNode ?: RenderNode("customizeBlur").also { cuNode = it }

    node.setPosition(0, 0, width, height)

    val r = dp(CU_BLUR_DP)

    if (abs(r - cuBlurApplied) >= 0.35f) {
        cuBlurApplied = r

        node.setRenderEffect(
            RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
        )
    }

    val rc = node.beginRecording()
    drawHome(rc)
    node.endRecording()

    val save = c.save()
    c.clipPath(cuPath)
    c.drawRenderNode(node)
    c.restoreToCount(save)

    return true
}

// ── Iconos de muestra ──

// Versiones procesadas del icono de muestra (se recalculan solo si cambia)
private var cuCacheSrc: Bitmap? = null
private val cuCache = arrayOfNulls<Bitmap>(4)

private fun cuStyled(src: Bitmap, style: Int): Bitmap? {
    if (cuCacheSrc !== src) {
        cuCacheSrc = src

        for (i in cuCache.indices) cuCache[i] = null
    }

    cuCache[style]?.let { return it }

    val out = try {
        if (style == 2) ClearStyle.glyph(src, 192) else cuProcess(src, style)
    } catch (_: Throwable) {
        null
    }

    cuCache[style] = out

    return out
}

private fun cuSmooth(x: Float): Float {
    val v = x.coerceIn(0f, 1f)

    return v * v * (3f - 2f * v)
}

private fun cuMix(a: Float, b: Float, t: Float): Float = a + (b - a) * t

// Separa "fondo" y "dibujo" del icono (por distancia al color del borde) y
// los recolorea según el estilo, como hace iOS:
//  1 Dark: fondo oscuro y el dibujo en el color del icono
//  2 Clear: solo el dibujo, en blanco (el cristal lo pone el cuadro)
//  3 Tinted: fondo azul y dibujo azul claro
internal fun cuProcess(src: Bitmap, style: Int, n: Int = 192): Bitmap {

    val bmp = Bitmap.createScaledBitmap(src, n, n, true)
    val px = IntArray(n * n)

    bmp.getPixels(px, 0, n, 0, 0, n, n)

    // Color de fondo: mediana de varios puntos cerca del borde
    val fx = floatArrayOf(0.10f, 0.5f, 0.90f, 0.08f, 0.92f, 0.10f, 0.5f, 0.90f)
    val fy = floatArrayOf(0.10f, 0.08f, 0.10f, 0.5f, 0.5f, 0.90f, 0.92f, 0.90f)

    val rs = ArrayList<Int>()
    val gs = ArrayList<Int>()
    val bs = ArrayList<Int>()

    for (k in fx.indices) {
        val p = px[(fy[k] * (n - 1)).toInt() * n + (fx[k] * (n - 1)).toInt()]

        if ((p ushr 24) > 200) {
            rs.add(Color.red(p))
            gs.add(Color.green(p))
            bs.add(Color.blue(p))
        }
    }

    fun med(l: ArrayList<Int>): Float {
        if (l.isEmpty()) return 0.5f

        l.sort()

        return l[l.size / 2] / 255f
    }

    val br = med(rs)
    val bg = med(gs)
    val bb = med(bs)

    val bgL = 0.299f * br + 0.587f * bg + 0.114f * bb

    // Color de acento (fondo del icono aclarado un poco)
    val ar: Float
    val ag: Float
    val ab: Float

    if (bgL > 0.85f) {
        ar = 0.92f
        ag = 0.92f
        ab = 0.94f
    } else {
        ar = cuMix(br, 1f, 0.30f)
        ag = cuMix(bg, 1f, 0.30f)
        ab = cuMix(bb, 1f, 0.30f)
    }

    for (i in px.indices) {
        val p = px[i]
        val a = (p ushr 24) / 255f

        if (a <= 0f) continue

        val r = Color.red(p) / 255f
        val g = Color.green(p) / 255f
        val b = Color.blue(p) / 255f

        val dr = r - br
        val dg = g - bg
        val db = b - bb

        val dist = sqrt(dr * dr + dg * dg + db * db)
        var w = cuSmooth((dist - 0.16f) / 0.34f)

        // Clear y Tinted: el aro claro del borde del icono original no es
        // "dibujo", se descarta (si no, queda un contorno blanco)
        if (style == 2 || style == 3) {
            val u = ((i % n) + 0.5f) / n * 2f - 1f
            val v = ((i / n) + 0.5f) / n * 2f - 1f

            val d = Math.pow(
                Math.pow(abs(u).toDouble(), 5.0) +
                    Math.pow(abs(v).toDouble(), 5.0),
                0.2
            ).toFloat()

            w *= 1f - cuSmooth((d - 0.86f) / 0.09f)
        }

        val l = 0.299f * r + 0.587f * g + 0.114f * b

        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val sat = if (mx > 0.001f) (mx - mn) / mx else 0f

        var or: Float
        var og: Float
        var ob: Float
        var oa = a

        when (style) {
            1 -> {
                // Dark
                // Fondo totalmente oscuro y neutro (como iOS)
                val dbr = 0.06f
                val dbg = 0.06f
                val dbb = 0.07f

                // Dibujo blanco/gris → color de acento; colorido → se queda
                val rec = 1f - cuSmooth((sat - 0.22f) / 0.4f)
                val k = 0.55f + 0.45f * l

                val gr = cuMix(r * 0.9f, ar * k, rec)
                val gg = cuMix(g * 0.9f, ag * k, rec)
                val gb = cuMix(b * 0.9f, ab * k, rec)

                or = cuMix(dbr, gr, w)
                og = cuMix(dbg, gg, w)
                ob = cuMix(dbb, gb, w)
            }

            2 -> {
                // Clear: dibujo blanco, el fondo desaparece
                val k = 0.82f + 0.18f * l

                or = cuMix(k, br, 0.10f)
                og = cuMix(k, bg, 0.10f)
                ob = cuMix(k, bb, 0.10f)

                oa = a * w * (0.6f + 0.4f * l)
            }

            else -> {
                // Tinted
                val tbr = 0.30f
                val tbg = 0.46f
                val tbb = 0.88f

                val k = 0.72f + 0.28f * l

                or = cuMix(tbr, 0.68f * k, w)
                og = cuMix(tbg, 0.82f * k, w)
                ob = cuMix(tbb, 1.0f * k, w)
            }
        }

        or = or.coerceIn(0f, 1f)
        og = og.coerceIn(0f, 1f)
        ob = ob.coerceIn(0f, 1f)

        // Tinted: el fondo azul deja ver el cristal de debajo; el dibujo no
        if (style == 3) oa = a * (0.74f + 0.26f * w)

        px[i] = Color.argb(
            (oa.coerceIn(0f, 1f) * 255f).toInt(),
            (or * 255f).toInt(),
            (og * 255f).toInt(),
            (ob * 255f).toInt()
        )
    }

    val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)

    out.setPixels(px, 0, n, 0, 0, n, n)

    return out
}

private fun HomeView.drawStyleIcon(
    c: Canvas,
    sample: Bitmap?,
    sampleDark: Bitmap?,
    style: Int,
    left: Float,
    top: Float,
    size: Float
) {
    // Clear y Tinted: cristal que desenfoca y refracta lo que hay debajo
    if (style >= 2) {
        val iconGlass = drawGlass(
            c, left, top, left + size, top + size, size * 0.24f,
            GLASS_KEY_CUSTOMIZE_CLEAR, GLASS_WALLPAPER, 0,
            squirclePath(left, top, size)
        )

        cuFill.shader = LinearGradient(
            0f,
            top,
            0f,
            top + size,
            if (iconGlass) {
                intArrayOf(0x26FFFFFF, 0x14FFFFFF)
            } else {
                intArrayOf(0x59FFFFFF, 0x33FFFFFF)
            },
            null,
            Shader.TileMode.CLAMP
        )

        c.drawPath(squirclePath(left, top, size), cuFill)

        cuFill.shader = null

        if (style == 2 && ClearStyle.dark) {
            ClearStyle.drawVeil(c, squirclePath(left, top, size))
        }

        // Tinted: velo del color elegido
        if (style == 3) {
            cuFill.color = tintBackground()
            c.drawPath(squirclePath(left, top, size), cuFill)
            cuFill.color = Color.BLACK
        }

        cuStroke.strokeWidth = dp(1f)
        cuStroke.color = if (iconGlass) 0x59FFFFFF else 0x8CFFFFFF.toInt()
        c.drawPath(squirclePath(left, top, size), cuStroke)
        cuStroke.color = Color.WHITE
    }

    val bmp = if (sample == null) {
        null
    } else if (style == 0) {
        sample
    } else if (style == 1 && sampleDark != null) {
        // Dark: exactamente el icono que se verá en el inicio
        sampleDark
    } else {
        // Tinted usa el dibujo de Clear teñido
        cuStyled(sample, 2) ?: sample
    }

    if (bmp != null) {
        cuRect.set(left, top, left + size, top + size)

        if (style == 3) {
            cuIcon.colorFilter =
                android.graphics.LightingColorFilter(
                    if (ClearStyle.tint != 0) ClearStyle.tint else tintColor(), 0
                )
        }

        c.drawBitmap(bmp, null, cuRect, cuIcon)
        cuIcon.colorFilter = null
        return
    }

    // Sin icono de ejemplo: un cuadro con degradado
    val colors = when (style) {
        1 -> intArrayOf(0xFF161618.toInt(), 0xFF0A0A0B.toInt())
        2 -> intArrayOf(0x00FFFFFF, 0x00FFFFFF)
        3 -> intArrayOf(0xFF5B7FD6.toInt(), 0xFF2E4A9E.toInt())
        else -> intArrayOf(0xFF3FA2F6.toInt(), 0xFF1769D6.toInt())
    }

    cuFill.shader = LinearGradient(
        left,
        top,
        left,
        top + size,
        colors,
        null,
        Shader.TileMode.CLAMP
    )

    c.drawPath(squirclePath(left, top, size), cuFill)

    cuFill.shader = null
}

// Sol (apariencia)
private fun HomeView.drawSunGlyph(
    c: Canvas,
    cx: Float,
    cy: Float,
    s: Float,
    fill: Float
) {
    cuStroke.strokeWidth = max(dp(1.6f), s * 0.07f)

    // Centro relleno con el modo activo
    cuSolid.alpha = (fill * 255f).toInt().coerceIn(0, 255)
    c.drawCircle(cx, cy, s * 0.2f, cuSolid)
    cuSolid.alpha = 255

    c.drawCircle(cx, cy, s * 0.2f, cuStroke)

    for (i in 0 until 8) {
        val a = i * Math.PI / 4.0
        val ca = cos(a).toFloat()
        val sa = sin(a).toFloat()

        c.drawLine(
            cx + ca * s * 0.36f,
            cy + sa * s * 0.36f,
            cx + ca * s * 0.52f,
            cy + sa * s * 0.52f,
            cuStroke
        )
    }
}

// Dos cuadros (como en iOS): uno pequeño a la izquierda y uno grande a la
// derecha, alineados por abajo. El relleno marca el modo activo: el pequeño
// relleno = iconos pequeños, el grande relleno = iconos grandes
private fun HomeView.drawSquaresGlyph(
    c: Canvas,
    cx: Float,
    cy: Float,
    s: Float,
    large: Float
) {
    val big = s * 0.62f
    val small = big * 0.5f
    val gap = big * 0.22f

    val total = small + gap + big

    val l = cx - total / 2f
    val bottom = cy + big / 2f

    cuStroke.strokeWidth = max(dp(1.6f), s * 0.07f)

    // Cuadro pequeño
    cuRect.set(l, bottom - small, l + small, bottom)

    cuSolid.alpha = ((1f - large) * 255f).toInt().coerceIn(0, 255)
    c.drawRoundRect(cuRect, small * 0.3f, small * 0.3f, cuSolid)
    cuSolid.alpha = 255

    c.drawRoundRect(cuRect, small * 0.3f, small * 0.3f, cuStroke)

    // Cuadro grande
    val bl = l + small + gap

    cuRect.set(bl, bottom - big, bl + big, bottom)

    cuSolid.alpha = (large * 255f).toInt().coerceIn(0, 255)
    c.drawRoundRect(cuRect, big * 0.3f, big * 0.3f, cuSolid)
    cuSolid.alpha = 255

    c.drawRoundRect(cuRect, big * 0.3f, big * 0.3f, cuStroke)
}

// ── Toques ──

private fun HomeView.customizeItemAt(x: Float, y: Float): Int {
    val cs = customize

    for (i in cs.items.indices) {
        if (cs.items[i].contains(x, y)) return i
    }

    return -1
}

internal fun HomeView.handleCustomizeTouch(e: MotionEvent): Boolean {
    val cs = customize

    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            cs.pressToggle = cs.open && cs.toggle.contains(e.x, e.y)
            cs.pressSun = cs.open && cs.sun.contains(e.x, e.y)
            cs.pressTone =
                if (cs.open) cs.tones.indexOfFirst { it.contains(e.x, e.y) } else -1
            cs.pressMode =
                if (cs.open) cs.modes.indexOfFirst { it.contains(e.x, e.y) } else -1
            cs.pressMotion = cs.open && cs.motion.contains(e.x, e.y)
            cs.pressItem = if (cs.open) customizeItemAt(e.x, e.y) else -1
            cs.pressOutside = cs.open && !cs.panel.contains(e.x, e.y)

            cs.dragSlider = cs.open && cs.slider.contains(e.x, e.y)

            if (cs.dragSlider) {
                cs.pressOutside = false
                setLevelFromX(e.x, false)
            }

            cs.dragTint =
                if (cs.open) cs.tintBars.indexOfFirst { it.contains(e.x, e.y) }
                else -1

            if (cs.dragTint >= 0) {
                cs.pressOutside = false
                setTintFromX(e.x, false)
            }
        }

        MotionEvent.ACTION_MOVE -> {
            if (cs.dragSlider) setLevelFromX(e.x, false)
            if (cs.dragTint >= 0) setTintFromX(e.x, false)
        }

        MotionEvent.ACTION_UP -> {
            if (cs.open) {
                val hit = customizeItemAt(e.x, e.y)

                if (cs.dragTint >= 0) {
                    setTintFromX(e.x, true)
                } else if (cs.dragSlider) {
                    setLevelFromX(e.x, true)
                } else if (cs.pressToggle && cs.toggle.contains(e.x, e.y)) {
                    // Iconos grandes: alterna tamaño y etiquetas
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    setLargeIcons(!largeOn)
                } else if (cs.pressSun && cs.sun.contains(e.x, e.y)) {
                    // Dim wallpaper: oscurece el fondo de pantalla
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    setDimWallpaper(!dimOn)
                } else if (
                    cs.pressMode >= 0 && cs.modes[cs.pressMode].contains(e.x, e.y)
                ) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    changeDarkAuto(cs.pressMode == 1)
                } else if (
                    cs.pressTone >= 0 && cs.tones[cs.pressTone].contains(e.x, e.y)
                ) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    changeClearTone(cs.pressTone)
                } else if (cs.pressMotion && cs.motion.contains(e.x, e.y)) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    changeWallpaperMotion(!wallpaperMotion)
                } else if (cs.pressItem >= 0 && hit == cs.pressItem) {
                    if (cs.selected != hit) {
                        cs.selected = hit
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

                        // Dark: fondo oscuro con el dibujo en sus colores.
                        // Clear: cristal con el dibujo en blanco
                        // Elegir un estilo empieza siempre sin "Auto"
                        if (darkAuto) changeDarkAuto(false, apply = false)

                        applyIconStyle(hit)

                        invalidate()
                    }
                } else if (cs.pressOutside && !cs.panel.contains(e.x, e.y)) {
                    // Tocar fuera cierra el panel
                    closeCustomize()
                }
            }

            cs.pressItem = -1
            cs.pressToggle = false
            cs.pressSun = false
            cs.pressOutside = false
            cs.dragSlider = false
            cs.dragTint = -1
        }

        MotionEvent.ACTION_CANCEL -> {
            if (cs.dragTint >= 0) changeTint(tintHue, tintSat, true)

            cs.dragTint = -1

            if (cs.dragSlider) {
                LiquidGlass.setGlassLevel(context, LiquidGlass.glassLevel, true)
            }

            cs.dragSlider = false
            cs.pressToggle = false
            cs.pressSun = false
            cs.pressItem = -1
            cs.pressOutside = false
        }
    }

    return true
}
