package com.mio.launcher

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.os.Build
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

// Desenfoque (dp) de lo que refracta el cristal de Stack Edit: el inicio de
// detrás va desenfocado por la ventana, así el cristal no se ve más nítido
internal const val STACK_EDIT_SCENE_BLUR_DP = 24f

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

// La pill de Search: no se refracta a sí misma (ella es parte de la escena)
internal const val GLASS_KEY_PILL = 17

/**
 * Estado y recursos de dibujo del cristal.
 *
 * El cristal se dibuja con un Paint cuyo shader es el RuntimeShader AGSL de
 * LiquidGlass (GLASS_AGSL). Cada llamada ajusta los uniforms y dibuja la
 * forma: HWUI guarda una copia del shader con esos valores en el momento de
 * dibujar, así que se puede reutilizar el mismo shader para todas las
 * superficies del fotograma.
 */
internal object GlassDraw {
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

    // true: se dibuja desde una ventana aparte (Stack Edit) que cubre el
    // inicio. El inicio no se redibuja debajo, así que vale la última escena
    // grabada (apps, widgets y dock tal como están) aunque no sea de este
    // fotograma
    var homeScene = false

    // Desenfoque (dp) de esa escena guardada; 0 = el normal de cada superficie
    var homeSceneBlurDp = 0f

    // Cristal del propio dock, grabado una vez por fotograma: es lo que hay
    // DEBAJO de los cuadros de los iconos del dock (solo mientras se dibujan)
    var dockUnder: RenderNode? = null
    val dockUnderNode = RenderNode("dockUnder")
    var dockShift = 0f

    // Carpeta abierta con un menú encima: fondo + carpeta grabados, que es
    // lo que el menú tiene DEBAJO (solo durante ese fotograma)
    var folderScene: RenderNode? = null

    // Se está dibujando el elemento arrastrado
    var dragging = false
    val folderSceneNode = RenderNode("folderScene")

    fun node(slot: Long): RenderNode {
        if (nodes.size > 64 && !nodes.containsKey(slot)) nodes.clear()

        return nodes.getOrPut(slot) { RenderNode("glassScene") }
    }
}

/**
 * Ejecuta `block` dejando que el cristal refracte la última escena del
 * inicio (apps, widgets y dock). Para superficies de ventanas que se abren
 * ENCIMA del inicio, como Stack Edit.
 */
internal fun HomeView.drawOverHomeScene(
    blurDp: Float = 0f,
    block: () -> Unit
) {
    val prev = GlassDraw.homeScene
    val prevBlur = GlassDraw.homeSceneBlurDp

    GlassDraw.homeScene = true
    GlassDraw.homeSceneBlurDp = blurDp

    try {
        block()
    } finally {
        GlassDraw.homeScene = prev
        GlassDraw.homeSceneBlurDp = prevBlur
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
        if (rect === pillRect) GLASS_KEY_PILL else -1, GLASS_FULL,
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

    // Los cuadros de cristal de los iconos refractan el cristal del dock
    // (no el fondo de pantalla sin más). Dentro de una escena grabada no:
    // ahí los iconos van planos para evitar bucles.
    if (LiquidGlass.recording) {
        drawDockIcons(c)
        return true
    }

    GlassDraw.dockUnder = recordDockUnder(shift, radius)
    GlassDraw.dockShift = shift

    try {
        drawDockIcons(c)
    } finally {
        GlassDraw.dockUnder = null
        GlassDraw.dockShift = 0f
    }

    return true
}

// Graba el cristal del dock (sin iconos) en un nodo, en las mismas
// coordenadas del canvas del dock
private fun HomeView.recordDockUnder(shift: Float, radius: Float): RenderNode? {
    val m = ceil(dp(60f)).toInt()

    val l = floor(dockRect.left).toInt() - m
    val t = floor(dockRect.top).toInt() - m
    val r = ceil(dockRect.right).toInt() + m
    val b = ceil(dockRect.bottom).toInt() + m

    val node = GlassDraw.dockUnderNode

    node.setPosition(l, t, r, b)

    val rc = node.beginRecording(r - l, b - t)

    val ok = try {
        rc.translate(-l.toFloat(), -t.toFloat())

        paintGlass(
            rc,
            dockRect.left, dockRect.top, dockRect.right, dockRect.bottom,
            radius, null, 0, shift, 0f, true,
            -1, GLASS_FULL, 0L
        )
    } finally {
        node.endRecording()
    }

    return if (ok) node else null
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
    // El dock usa el mismo cristal que carpetas y píldoras: nunca esmerilado
    val shader = (if (!dock && isFrosted(key, bottom - top)) frostShader() else null)
        ?: LiquidGlass.shader
        ?: return false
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

    // Cuadros Clear (iconos y widgets): el filo lo dibuja solo ClearStyle,
    // siguiendo la forma exacta. El del shader es un rectángulo redondeado y
    // no coincidía (se veía un doble borde)
    val ownRim = key == GLASS_KEY_CUSTOMIZE_CLEAR && !dock

    for (s in listOfNotNull(shader, LiquidGlass.sceneShader)) {
        s.setFloatUniform("hairW", if (ownRim) 0.001f else dp(cfg.edgeWidthDp))
        s.setFloatUniform(
            "specularStrength",
            if (ownRim) 0f else cfg.specularStrength
        )
    }

    // Posición de esta vista en pantalla: el fondo se dibuja en coordenadas
    // de pantalla
    getLocationOnScreen(GlassDraw.loc)

    // Cuadro de un icono del dock: refracta el cristal del dock que tiene debajo
    if (
        !dock &&
        ((key == GLASS_KEY_CUSTOMIZE_CLEAR && tint == 0) ||
            key == GLASS_KEY_FOLDER) &&
        GlassDraw.dockUnder != null &&
        !LiquidGlass.recording
    ) {
        if (
            paintDockTile(
                c, left, top, right, bottom, r, path,
                min(bevel, minDim / 2f), strength, blur, slot
            )
        ) {
            // Carpeta con iconos Dark: su tinte va encima del cristal
            if (tint != 0) {
                val paint = GlassDraw.paint

                paint.shader = null
                paint.color = tint

                if (path != null) {
                    c.drawPath(path, paint)
                } else {
                    c.drawRoundRect(left, top, right, bottom, r, r, paint)
                }

                paint.color = Color.BLACK
            }

            return true
        }
    }

    // Con escena: el cristal refracta también el inicio que tiene debajo
    if (!dock && (tint == 0 || GlassDraw.dragging) && sceneUsable(key, mode)) {
        val sceneBlur = if (
            GlassDraw.homeScene && GlassDraw.homeSceneBlurDp > 0f
        ) {
            dp(GlassDraw.homeSceneBlurDp) * cfg.blurRadiusScale
        } else {
            // Mismos niveles que Mi Messages: 3.5 dp, paneles 9 dp
            // Lo de debajo (apps, widgets) se esmerila en paneles y menús
            dp(if (isFrosted(key, bottom - top)) 12f else 3.5f)
        }

        if (
            paintScene(
                c, left, top, right, bottom, r, path, ox, oy,
                min(bevel, minDim / 2f), strength, blur, sceneBlur, slot, key
            )
        ) {
            // Carpeta Dark arrastrada: su tinte va encima
            if (tint != 0) {
                val paint = GlassDraw.paint

                paint.shader = null
                paint.color = tint

                if (path != null) {
                    c.drawPath(path, paint)
                } else {
                    c.drawRoundRect(left, top, right, bottom, r, r, paint)
                }

                paint.color = Color.BLACK
            }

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

// ¿Se puede usar el inicio (las páginas) como lo que hay debajo del cristal?
private fun HomeView.sceneUsable(key: Int, mode: Int): Boolean {
    // Las superficies que se dibujan DENTRO de las páginas no pueden leerlas
    if (LiquidGlass.recording) return false

    // Menú sobre una carpeta abierta: refracta la carpeta
    if (GlassDraw.folderScene != null && mode == GLASS_FULL) {
        return LiquidGlass.sceneShader != null
    }

    // Solo vale la escena grabada en este mismo fotograma (en la pantalla
    // Search, por ejemplo, queda una escena vieja)
    if (LiquidGlass.pagesNode == null) return false
    if (LiquidGlass.sceneShader == null) return false

    // Ventana que cubre el inicio: la escena guardada es justo lo de debajo
    if (GlassDraw.homeScene) return mode == GLASS_FULL

    if (LiquidGlass.sceneStamp != drawingTime) return false

    // Con carpeta abierta o Edit Stack el inicio de detrás va desenfocado
    // aparte: la escena sin desenfocar no coincidiría con lo que se ve
    if (openFolderId != null || StackEditState.blur > 0.01f) return false

    if (mode == GLASS_WALLPAPER && !GlassDraw.dragging) {
        return key == GLASS_KEY_LIB_BAR || key == GLASS_KEY_LIB_X
    }

    return true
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
    key: Int
): Boolean {
    val folder = GlassDraw.folderScene
    val scene = folder ?: LiquidGlass.pagesNode ?: return false
    val shader = (if (isFrosted(key, bottom - top)) frostShader() else null)
        ?: LiquidGlass.sceneShader
        ?: return false

    val m = ceil(sceneBlur * 2f + strength + dp(6f)).toInt()

    val nl = floor(left).toInt() - m
    val nt = floor(top).toInt() - m
    val nr = ceil(right).toInt() + m
    val nb = ceil(bottom).toInt() + m

    val node = GlassDraw.node(slot)

    node.setPosition(nl, nt, nr, nb)

    val rc = node.beginRecording(nr - nl, nb - nt)

    // Debajo del inicio: el velo del fondo ("Dim wallpaper")
    val under = dimBackground.color

    if (Color.alpha(under) != 0) rc.drawColor(under)

    // Las páginas, desplazadas para que caigan donde de verdad están
    rc.translate(-(nl + ox), -(nt + oy))

    // Los widgets viven en una capa DETRÁS del inicio: van primero
    // (con carpeta abierta quedan tapados por el desenfoque: no se graban)
    val widgetsOk = folder != null ||
        (HomeWidgetsRegistry.get(this)?.captureScene(rc) ?: true)

    rc.drawRenderNode(scene)

    // Menús, Customize, etc. se dibujan encima del dock y la barra Search:
    // también se refractan (la pill es la única que no se ve a sí misma)
    if (folder != null) {
        // El velo del menú también queda debajo del panel
        drawMenuScrim(rc)
    } else if (key != GLASS_KEY_PILL) {
        drawDockPillScene(
            rc,
            nl + ox, nt + oy,
            nr + ox, nb + oy
        )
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

    // El shader ya refracta hacia DENTRO de la forma (nunca de fuera), así no
    // se cuelan copias de los iconos de alrededor
    shader.setFloatUniform("strength", strength)
    shader.setFloatUniform("blurR", blur)

    val glassFx = RenderEffect.createRuntimeShaderEffect(shader, "content")

    node.setRenderEffect(
        RenderEffect.createChainEffect(
            glassFx,
            RenderEffect.createBlurEffect(
                sceneBlur, sceneBlur, Shader.TileMode.CLAMP
            )
        )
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

// Cuadro de cristal de un icono del dock: se graba el cristal del dock (sin
// iconos), se desenfoca un poco y la lente lo refracta. Como el resto de
// superficies con escena, pero con lo único que hay debajo del icono.
private fun HomeView.paintDockTile(
    c: Canvas,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    r: Float,
    path: Path?,
    bevel: Float,
    strength: Float,
    blur: Float,
    slot: Long
): Boolean {
    val under = GlassDraw.dockUnder ?: return false
    val shader = LiquidGlass.sceneShader ?: return false

    val minDim = min(right - left, bottom - top)

    // El cristal del dock ya viene desenfocado: aquí solo un velo ligero
    val sceneBlur = (minDim * 0.08f).coerceIn(dp(2f), dp(5f))
    val m = ceil(sceneBlur * 2f + strength + dp(6f)).toInt()

    val nl = floor(left).toInt() - m
    val nt = floor(top).toInt() - m
    val nr = ceil(right).toInt() + m
    val nb = ceil(bottom).toInt() + m

    val node = GlassDraw.node(slot)

    node.setPosition(nl, nt, nr, nb)

    val rc = node.beginRecording(nr - nl, nb - nt)

    rc.translate(-nl.toFloat(), -nt.toFloat())
    rc.drawRenderNode(under)

    node.endRecording()

    shader.setFloatUniform("inset", left - nl, top - nt)
    shader.setFloatUniform("size", right - left, bottom - top)
    shader.setFloatUniform(
        "origin",
        GlassDraw.dockShift + GlassDraw.loc[0] + nl,
        (GlassDraw.loc[1] + nt).toFloat()
    )
    shader.setFloatUniform("radius", r)
    shader.setFloatUniform("bevel", bevel)
    shader.setFloatUniform("strength", strength)
    shader.setFloatUniform("blurR", blur)

    val glassFx = RenderEffect.createRuntimeShaderEffect(shader, "content")

    node.setRenderEffect(
        RenderEffect.createChainEffect(
            glassFx,
            RenderEffect.createBlurEffect(
                sceneBlur, sceneBlur, Shader.TileMode.CLAMP
            )
        )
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

// Superficies grandes que deben esmerilar también el fondo de pantalla: la
// barra de App Library, "Customize", los menús y los diálogos
private fun HomeView.isFrosted(key: Int, height: Float): Boolean =
    key == GLASS_KEY_LIB_BAR ||
        key == GLASS_KEY_CUSTOMIZE ||
        (key == -1 && height > dp(80f))

// Shader esmerilado: el fondo ya va desenfocado y el borde lo refracta.
// null → shader normal
private fun HomeView.frostShader(): RuntimeShader? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null

    val bmp = LiquidGlass.wallpaper ?: return null
    val scale = LiquidGlass.bgScale

    if (bmp.isRecycled || scale <= 0f) return null

    return try {
        val shader = FrostGlass.shaderFor(bmp, dp(22f) / scale)

        LiquidGlass.applyOpticalConfig(shader)

        shader.setFloatUniform("wall", LiquidGlass.wallX, LiquidGlass.wallY)
        shader.setFloatUniform("scale", scale)
        shader.setFloatUniform("hairW", dp(LiquidGlass.config.edgeWidthDp))

        shader
    } catch (e: Throwable) {
        null
    }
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

// ── Liquid Glass de la pantalla Search ──
//
// El fondo de Search va desenfocado, así que este cristal refracta una copia
// del wallpaper YA desenfocada (pequeña y calculada una sola vez). Con la
// imagen nítida las tarjetas se verían más definidas que lo que las rodea.
private val SearchGlass = BlurredGlass()

// Paneles y menús del inicio: su propia copia desenfocada del fondo
private val FrostGlass = BlurredGlass()

private class BlurredGlass {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val loc = IntArray(2)

    private var source: Bitmap? = null
    private var blurred: BitmapShader? = null
    private var shader: RuntimeShader? = null

    fun shaderFor(bmp: Bitmap, radiusPx: Float): RuntimeShader {
        val ready = shader

        if (ready != null && source === bmp && blurred != null) return ready

        // Reducir a la mitad varias veces y suavizar: desenfoque barato
        val factor = (radiusPx / 3f).coerceIn(2f, 24f)
        val tw = (bmp.width / factor).toInt().coerceAtLeast(8)
        val th = (bmp.height / factor).toInt().coerceAtLeast(8)

        var small = if (bmp.config == Bitmap.Config.HARDWARE) {
            bmp.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            bmp
        }

        while (small.width / 2 >= tw && small.height / 2 >= th) {
            small = Bitmap.createScaledBitmap(
                small, small.width / 2, small.height / 2, true
            )
        }

        small = Bitmap.createScaledBitmap(small, tw, th, true)

        val w = small.width
        val h = small.height
        val a = IntArray(w * h)
        val b = IntArray(w * h)

        small.getPixels(a, 0, w, 0, 0, w, h)

        repeat(3) {
            boxBlur(a, b, h, w, w, 1)
            boxBlur(b, a, w, h, 1, w)
        }

        val out = Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888)
        val bs = BitmapShader(out, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)

        bs.setLocalMatrix(
            Matrix().apply {
                setScale(bmp.width / w.toFloat(), bmp.height / h.toFloat())
            }
        )

        if (Build.VERSION.SDK_INT >= 33) {
            bs.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        }

        val rs = RuntimeShader(GLASS_AGSL)

        rs.setInputShader("bg", bs)

        source = bmp
        blurred = bs
        shader = rs

        return rs
    }

    // Promedio de 5 píxeles a lo largo de líneas de longitud `len`
    private fun boxBlur(
        src: IntArray,
        dst: IntArray,
        lines: Int,
        len: Int,
        lineStep: Int,
        step: Int
    ) {
        for (line in 0 until lines) {
            val start = line * lineStep

            for (i in 0 until len) {
                var r = 0
                var g = 0
                var bl = 0

                for (k in -2..2) {
                    val p = src[start + (i + k).coerceIn(0, len - 1) * step]

                    r += (p shr 16) and 0xFF
                    g += (p shr 8) and 0xFF
                    bl += p and 0xFF
                }

                dst[start + i * step] = (0xFF shl 24) or
                    ((r / 5) shl 16) or ((g / 5) shl 8) or (bl / 5)
            }
        }
    }
}

// Lo que hay en la pantalla Search (sugerencias, resultados, fotos) grabado
// en un nodo cada fotograma, para que la barra de abajo refracte el
// contenido que pasa por debajo
internal object SearchScene {
    var node: RenderNode? = null
    var ready = false
}

/**
 * Barra de Search en Liquid Glass sobre el CONTENIDO que hay detrás (filas,
 * tarjetas, fotos), además del wallpaper desenfocado. false → cristal sin
 * contenido (drawSearchGlass) o plano.
 */
internal fun HomeView.drawSearchSceneGlass(
    c: Canvas,
    r: RectF,
    radius: Float
): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    if (!glassUsable(c) || !SearchScene.ready) return false
    if (r.width() < 2f || r.height() < 2f) return false

    val content = SearchScene.node ?: return false
    val bmp = LiquidGlass.wallpaper ?: return false
    val scale = LiquidGlass.bgScale

    if (bmp.isRecycled || scale <= 0f) return false

    return try {
        val shader = SearchGlass.shaderFor(bmp, dp(24f) / scale)
        val minDim = min(r.width(), r.height())
        val strength = dp(14f)
        val sceneBlur = dp(3.5f)
        val m = ceil(sceneBlur * 2f + strength + dp(6f)).toInt()

        val nl = floor(r.left).toInt() - m
        val nt = floor(r.top).toInt() - m
        val nr = ceil(r.right).toInt() + m
        val nb = ceil(r.bottom).toInt() + m

        val node = GlassDraw.node(0x5EA2C4L)

        node.setPosition(nl, nt, nr, nb)

        val rc = node.beginRecording(nr - nl, nb - nt)

        rc.translate(-nl.toFloat(), -nt.toFloat())
        rc.drawRenderNode(content)

        node.endRecording()

        LiquidGlass.applyOpticalConfig(shader)
        getLocationOnScreen(SearchGlass.loc)

        shader.setFloatUniform("inset", r.left - nl, r.top - nt)
        shader.setFloatUniform("size", r.width(), r.height())
        shader.setFloatUniform(
            "origin",
            SearchGlass.loc[0].toFloat() + nl,
            SearchGlass.loc[1].toFloat() + nt
        )
        shader.setFloatUniform("wall", LiquidGlass.wallX, LiquidGlass.wallY)
        shader.setFloatUniform("scale", scale)
        shader.setFloatUniform("radius", radius.coerceIn(0f, minDim / 2f))
        shader.setFloatUniform("bevel", min(dp(20f), minDim / 2f))
        shader.setFloatUniform("strength", strength)
        shader.setFloatUniform("blurR", dp(3f))
        shader.setFloatUniform("hairW", dp(1.2f))
        shader.setFloatUniform("whiteTint", 0.12f)

        val fx = RenderEffect.createRuntimeShaderEffect(shader, "content")

        node.setRenderEffect(
            RenderEffect.createChainEffect(
                fx,
                RenderEffect.createBlurEffect(
                    sceneBlur, sceneBlur, Shader.TileMode.CLAMP
                )
            )
        )

        val clip = GlassDraw.clipShape

        clip.reset()
        clip.addRoundRect(
            r.left, r.top, r.right, r.bottom,
            radius.coerceIn(0f, minDim / 2f),
            radius.coerceIn(0f, minDim / 2f),
            Path.Direction.CW
        )

        c.save()
        c.clipPath(clip)
        c.drawRenderNode(node)
        c.restore()

        true
    } catch (e: Throwable) {
        false
    }
}

/** Tarjeta o barra de Search en Liquid Glass. false → dibujar la plana. */
internal fun HomeView.drawSearchGlass(
    c: Canvas,
    r: RectF,
    radius: Float,
    outline: Path? = null
): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    if (!glassUsable(c)) return false
    if (r.width() < 2f || r.height() < 2f) return false

    val bmp = LiquidGlass.wallpaper ?: return false
    val scale = LiquidGlass.bgScale

    if (bmp.isRecycled || scale <= 0f) return false

    return try {
        val shader = SearchGlass.shaderFor(bmp, dp(24f) / scale)
        val minDim = min(r.width(), r.height())

        LiquidGlass.applyOpticalConfig(shader)
        getLocationOnScreen(SearchGlass.loc)

        shader.setInputShader("content", GlassDraw.solid(dimBackground.color))
        shader.setFloatUniform("inset", r.left, r.top)
        shader.setFloatUniform("size", r.width(), r.height())
        shader.setFloatUniform(
            "origin",
            SearchGlass.loc[0].toFloat(),
            SearchGlass.loc[1].toFloat()
        )
        shader.setFloatUniform("wall", LiquidGlass.wallX, LiquidGlass.wallY)
        shader.setFloatUniform("scale", scale)
        shader.setFloatUniform("radius", radius.coerceIn(0f, minDim / 2f))
        shader.setFloatUniform("bevel", min(dp(20f), minDim / 2f))
        shader.setFloatUniform("strength", dp(14f))
        shader.setFloatUniform("blurR", dp(3f))
        shader.setFloatUniform("hairW", dp(1.2f))
        shader.setFloatUniform("whiteTint", 0.12f)

        SearchGlass.paint.shader = shader
        // Con contorno propio se rellena el Path (borde suavizado)
        if (outline != null) {
            c.drawPath(outline, SearchGlass.paint)
        } else {
            c.drawRoundRect(r, radius, radius, SearchGlass.paint)
        }
        SearchGlass.paint.shader = null

        true
    } catch (e: Throwable) {
        false
    }
}
