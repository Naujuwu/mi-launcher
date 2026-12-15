package com.mio.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

// Modos de muestreo del cristal.
//  GLASS_FULL: refracta el fondo de pantalla Y el inicio que hay debajo
//    (iconos, widgets, tarjetas de la biblioteca), desenfocado.
//  GLASS_WALLPAPER: solo el fondo de pantalla (superficies que se dibujan
//    dentro de las propias páginas o sobre un inicio ya desenfocado).
// Si se pasa `tint` distinto de 0, lo que hay debajo es ese color.
internal const val GLASS_FULL = 0
internal const val GLASS_WALLPAPER = 1

// Opacidad (0-255) del velo oscuro que va encima del cristal del menú
// contextual y del menú Edit para poder leer el texto. Más bajo = se ve
// más el contenido de debajo; más alto = más oscuro y legible.
internal const val GLASS_VEIL_ALPHA = 120

// true: el cristal muestra y refracta lo que hay debajo (iconos, widgets y
// dock), sin desenfoque extra: solo el pequeño del propio cristal, el mismo
// de las carpetas cerradas. false: solo ve el fondo de pantalla.
internal const val GLASS_SCENE_ENABLED = true

// Panel de la carpeta abierta: false = solo el fondo de pantalla
internal const val GLASS_FOLDER_SCENE_ENABLED = false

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
internal const val GLASS_KEY_CUSTOMIZE = 14
internal const val GLASS_KEY_CUSTOMIZE_CLEAR = 15
internal const val GLASS_KEY_CUSTOMIZE_TINT = 16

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

    // Un nodo por superficie de cristal con escena. Cada nodo guarda lo que
    // hay debajo de su superficie y lleva el shader como RenderEffect.
    private val nodes = HashMap<Long, RenderNode>()

    val clipShape = Path()

    // true: si no hay escena, no se dibuja cristal (quien llama usa otro)
    var sceneOnly = false

    fun node(slot: Long): RenderNode {
        if (nodes.size > 64 && !nodes.containsKey(slot)) nodes.clear()

        return nodes.getOrPut(slot) { RenderNode("glassScene") }
    }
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

    val slot = ((1_000_000L + key) shl 32) or
        ((left.toInt().toLong() and 0xFFFFL) shl 16) or
        (top.toInt().toLong() and 0xFFFFL)

    return paintGlass(
        c, left, top, right, bottom, radius, path, tint, ox, oy, false,
        key, mode, slot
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
        radius, null, 0, dx, 0f, false,
        -1, GLASS_FULL,
        System.identityHashCode(rect).toLong() shl 32
    )
}

/**
 * Cristal para menús que se dibujan en OTRA vista (por ejemplo el menú de un
 * widget, en la capa superior): solo se dibuja si hay escena válida este
 * fotograma. Si devuelve false, quien llama dibuja su panel plano de siempre
 * (así nunca se tapa lo que hay debajo con un cristal sin escena).
 */
internal fun HomeView.drawSceneGlassSurface(
    c: Canvas,
    rect: RectF,
    radius: Float
): Boolean {
    if (!glassUsable(c)) return false

    if (!GLASS_SCENE_ENABLED) {
        return paintGlass(
            c,
            rect.left, rect.top, rect.right, rect.bottom,
            radius, null, 0, 0f, 0f, false,
            -1, GLASS_FULL,
            System.identityHashCode(rect).toLong() shl 32
        )
    }

    if (!sceneUsable(-1, GLASS_FULL)) return false

    GlassDraw.sceneOnly = true

    try {
        return paintGlass(
            c,
            rect.left, rect.top, rect.right, rect.bottom,
            radius, null, 0, 0f, 0f, false,
            -1, GLASS_FULL,
            System.identityHashCode(rect).toLong() shl 32
        )
    } finally {
        GlassDraw.sceneOnly = false
    }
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
        radius, null, 0, shift, 0f, true,
        -1, GLASS_FULL, 0L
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
    dock: Boolean,
    key: Int,
    mode: Int,
    slot: Long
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
        val baseBevel = (minDim * cfg.surfaceBevelScale).coerceIn(
            dp(cfg.surfaceBevelMinDp),
            dp(cfg.surfaceBevelMaxDp)
        )
        val baseStrength = (minDim * cfg.surfaceRefractionScale).coerceIn(
            dp(cfg.surfaceRefractionMinDp),
            dp(cfg.surfaceRefractionMaxDp)
        ) * cfg.refractionScale

        // Paneles grandes (carpeta abierta, Customize, menús): el borde de
        // lente es más fino y casi no desplaza el fondo, para que no se
        // vea estirado ni doblado en las esquinas
        bevel = baseBevel
        strength = baseStrength

        blur = dp(cfg.surfaceBlurRadiusDp * cfg.blurRadiusScale)
    }

    // Posición de esta vista en pantalla: el fondo se dibuja en coordenadas
    // de pantalla
    getLocationOnScreen(GlassDraw.loc)

    // Panel de la carpeta abierta: lo que hay debajo es el inicio ya
    // desenfocado (con el dock) y oscurecido
    val folderScene = !dock && tint == 0 &&
        key == GLASS_KEY_FOLDER_PANEL && folderSceneUsable()

    // Con escena: el cristal refracta también el inicio que tiene debajo
    if (!dock && tint == 0 && (folderScene || sceneUsable(key, mode))) {
        // Sin desenfoque extra de la escena
        val sceneBlur = 0f

        if (
            paintScene(
                c, left, top, right, bottom, r, path, ox, oy,
                min(bevel, minDim / 2f), strength, blur, sceneBlur, slot,
                folderScene
            )
        ) {
            return true
        }
    }

    // Pedido "solo con escena": sin ella, quien llama dibuja su versión plana
    if (GlassDraw.sceneOnly) return false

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

    // El panel de la carpeta abierta no lleva luz direccional: sin las
    // esquinas claras (el borde fino lo pone el contorno del panel)
    val unlit = key == GLASS_KEY_FOLDER_PANEL

    if (unlit) shader.setFloatUniform("lightIntensity", 0f)

    val paint = GlassDraw.paint

    paint.shader = shader

    if (path != null) {
        c.drawPath(path, paint)
    } else {
        c.drawRoundRect(left, top, right, bottom, r, r, paint)
    }

    paint.shader = null

    if (unlit) shader.setFloatUniform("lightIntensity", cfg.lightIntensity)

    return true
}

// ¿Se puede usar el inicio (las páginas) como lo que hay debajo del cristal?
private fun HomeView.sceneUsable(key: Int, mode: Int): Boolean {
    if (!GLASS_SCENE_ENABLED) return false

    // Las superficies que se dibujan DENTRO de las páginas no pueden leerlas
    if (LiquidGlass.recording) return false

    // Solo vale la escena grabada en este mismo fotograma (en la pantalla
    // Search, por ejemplo, queda una escena vieja)
    if (LiquidGlass.pagesNode == null) return false
    if (LiquidGlass.sceneShader == null) return false
    if (LiquidGlass.sceneStamp != drawingTime) return false

    // Con carpeta abierta o Edit Stack el inicio de detrás va desenfocado
    // aparte: la escena sin desenfocar no coincidiría con lo que se ve
    if (openFolderId != null || StackEditState.blur > 0.01f) return false

    if (mode == GLASS_WALLPAPER) {
        return key == GLASS_KEY_LIB_BAR ||
            key == GLASS_KEY_LIB_X ||
            key == GLASS_KEY_CUSTOMIZE ||
            key == GLASS_KEY_CUSTOMIZE_CLEAR ||
            key == GLASS_KEY_CUSTOMIZE_TINT
    }

    return true
}

// Carpeta abierta: el inicio de detrás ya está grabado y desenfocado en
// bgNode (HomeView.kt); el panel lo usa como escena
private fun HomeView.folderSceneUsable(): Boolean {
    if (!GLASS_SCENE_ENABLED || !GLASS_FOLDER_SCENE_ENABLED) return false
    if (LiquidGlass.recording) return false
    if (openFolderId == null) return false
    if (LiquidGlass.pagesNode == null) return false
    if (LiquidGlass.sceneShader == null) return false
    if (bgNode == null || !frostReady) return false

    return true
}

// Fondo de pantalla dentro de la escena: así se desenfoca junto con los
// iconos y el dock (el shader solo lo desenfoca un poco). Se dibuja en
// coordenadas del inicio: pantalla = inicio + posición de la vista.
private val sceneWallPaint = Paint(Paint.FILTER_BITMAP_FLAG)

private fun HomeView.drawSceneWallpaper(rc: Canvas) {
    val bmp = LiquidGlass.wallpaper ?: return

    if (bmp.isRecycled) return

    rc.save()
    rc.translate(
        -LiquidGlass.wallX - GlassDraw.loc[0],
        -LiquidGlass.wallY - GlassDraw.loc[1]
    )
    rc.scale(LiquidGlass.bgScale, LiquidGlass.bgScale)
    rc.drawBitmap(bmp, 0f, 0f, sceneWallPaint)
    rc.restore()
}

/**
 * Cristal con escena: se graba en un nodo pequeño lo que hay detrás de la
 * superficie (velo de "Dim wallpaper" + las páginas), se desenfoca y el
 * shader de cristal lo lee como `content`. El nodo se recorta a la forma
 * de la superficie.
 */
private fun HomeView.paintScene(
    c: Canvas,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    r: Float,
    path: Path?,
    ox: Float,
    oy: Float,
    bevel: Float,
    strength: Float,
    blur: Float,
    sceneBlur: Float,
    slot: Long,
    folder: Boolean = false
): Boolean {
    val scene = LiquidGlass.pagesNode ?: return false
    val shader = LiquidGlass.sceneShader ?: return false

    val m = ceil(sceneBlur * 2f + strength + dp(6f)).toInt()

    val nl = floor(left).toInt() - m
    val nt = floor(top).toInt() - m
    val nr = ceil(right).toInt() + m
    val nb = ceil(bottom).toInt() + m

    val node = GlassDraw.node(slot)

    node.setPosition(nl, nt, nr, nb)

    val rc = node.beginRecording(nr - nl, nb - nt)

    // Las páginas, desplazadas para que caigan donde de verdad están
    rc.translate(-(nl + ox), -(nt + oy))

    // Debajo de todo: el fondo de pantalla y su velo ("Dim wallpaper")
    drawSceneWallpaper(rc)

    val under = dimBackground.color

    if (Color.alpha(under) != 0) rc.drawColor(under)

    // Los widgets viven en una capa DETRÁS del inicio: van primero
    val widgetsOk = HomeWidgetsRegistry.get(this)?.captureScene(rc) ?: true

    if (folder) {
        // Inicio ya desenfocado (con el dock) y el oscurecido de la carpeta
        bgNode?.let { rc.drawRenderNode(it) }

        rc.drawRect(0f, 0f, width.toFloat(), height.toFloat(), folderOverlayPaint)
    } else {
        rc.drawRenderNode(scene)

        // El dock y la pill no están en las páginas: se añaden
        drawDockPillScene(rc, nl + ox, nt + oy, nr + ox, nb + oy)
    }

    node.endRecording()

    if (!widgetsOk) return false

    shader.setFloatUniform("inset", left - nl, top - nt)
    shader.setFloatUniform("size", right - left, bottom - top)
    shader.setFloatUniform(
        "origin",
        ox + GlassDraw.loc[0] + nl,
        oy + GlassDraw.loc[1] + nt
    )
    shader.setFloatUniform("radius", r)
    shader.setFloatUniform("bevel", bevel)
    shader.setFloatUniform("strength", strength)
    shader.setFloatUniform("blurR", blur)

    val glassFx = RenderEffect.createRuntimeShaderEffect(shader, "content")

    node.setRenderEffect(
        if (sceneBlur > 0.5f) {
            RenderEffect.createChainEffect(
                glassFx,
                RenderEffect.createBlurEffect(
                    sceneBlur, sceneBlur, Shader.TileMode.CLAMP
                )
            )
        } else {
            glassFx
        }
    )

    val clip = GlassDraw.clipShape

    if (path != null) {
        clip.set(path)
    } else {
        clip.reset()
        clip.addRoundRect(left, top, right, bottom, r, r, Path.Direction.CW)
    }

    c.save()
    c.clipPath(clip)
    c.drawRenderNode(node)
    c.restore()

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
