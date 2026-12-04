package com.mio.launcher

import android.app.Activity
import android.app.WallpaperManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Toast
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

private const val WALL_X_OFFSET = 0.5f
private const val WALL_ZOOM = 1.0f

internal fun HomeView.drawLiquidDock(c: Canvas, shift: Float): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    if (!c.isHardwareAccelerated) return false
    val rs = LiquidGlass.shader ?: return false
    val pages = LiquidGlass.pagesNode ?: return false
    val rect = dockRect
    if (rect.isEmpty) return false

    return try {
        val m = dp(28f)
        val li = floor(rect.left - m).toInt()
        val ti = floor(rect.top - m).toInt()
        val ri = ceil(rect.right + m).toInt()
        val bi = ceil(rect.bottom + m).toInt()
        val node = LiquidGlass.glassNode
            ?: RenderNode("glassDock").also { LiquidGlass.glassNode = it }

        node.setPosition(li, ti, ri, bi)
        val rc = node.beginRecording()
        rc.translate(-(li + shift), -ti.toFloat())

        val layer = HomeWidgetsRegistry.get(this)?.layer
        if (layer != null && layer.visibility == View.VISIBLE &&
            layer.width > 0 && layer.alpha > 0.01f
        ) {
            rc.save()
            rc.translate(
                (layer.left - left).toFloat(),
                (layer.top - top).toFloat()
            )
            if (layer.alpha < 0.999f) {
                rc.saveLayerAlpha(
                    0f, 0f, layer.width.toFloat(), layer.height.toFloat(),
                    (layer.alpha * 255f).toInt()
                )
                layer.draw(rc)
                rc.restore()
            } else {
                layer.draw(rc)
            }
            rc.restore()
        }

        rc.drawRenderNode(pages)
        node.endRecording()
        getLocationOnScreen(LiquidGlass.loc)
        rs.setFloatUniform("size", rect.width(), rect.height())
        rs.setFloatUniform("inset", rect.left - li, rect.top - ti)
        rs.setFloatUniform(
            "origin", li + shift + LiquidGlass.loc[0],
            ti + LiquidGlass.loc[1].toFloat()
        )
        node.setRenderEffect(
            RenderEffect.createRuntimeShaderEffect(rs, "content")
        )

        val rad = dp(LiquidGlass.config.cornerRadiusDp)
        val clip = LiquidGlass.clip
        clip.reset()
        clip.addRoundRect(rect, rad, rad, Path.Direction.CW)
        c.save()
        c.clipPath(clip)
        c.drawRenderNode(node)
        c.restore()

        drawDockIcons(c)
        true
    } catch (_: Throwable) {
        false
    }
}

// Qué ve el cristal por debajo:
//  GLASS_FULL      widgets + páginas + iconos del dock (para lo que se dibuja
//                  después de las páginas: menús, avisos, píldoras...)
//  GLASS_WALLPAPER solo el fondo de pantalla (para lo que se dibuja DENTRO de
//                  las páginas o de la capa de widgets, donde la escena aún
//                  no está lista)
// Claves de cristal por sitio de dibujo. Los que dibujan varias superficies
// seguidas (badges, tarjetas...) suman un contador a su base.
internal const val GLASS_KEY_EDIT_BADGE = 0x1000
internal const val GLASS_KEY_FOLDER = 0x2000
internal const val GLASS_KEY_LIB_CARD = 0x2100
internal const val GLASS_KEY_LIB_BAR = 0x2200
internal const val GLASS_KEY_LIB_X = 0x2201
internal const val GLASS_KEY_FOLDER_PANEL = 0x2300
internal const val GLASS_KEY_WS_BAR = 0x2400
internal const val GLASS_KEY_WS_X = 0x2401
internal const val GLASS_KEY_ALERT = 0x2500
internal const val GLASS_KEY_WIDGET_MENU = 0x2600
internal const val GLASS_KEY_STACK_PLATE = 0x3000
internal const val GLASS_KEY_STACK_DOTS = 0x3100
internal const val GLASS_KEY_WIDGET_BADGE = 0x3200
internal const val GLASS_KEY_WIDGET_HANDLE = 0x3300

internal const val GLASS_FULL = 0
internal const val GLASS_WALLPAPER = 1

internal fun HomeView.drawGlassSurface(
    c: Canvas,
    rect: RectF,
    radius: Float
): Boolean = drawGlass(
    c, rect.left, rect.top, rect.right, rect.bottom, radius,
    System.identityHashCode(rect)
)

// Clave de cristal para sitios que dibujan varias superficies por fotograma
// (carpetas, tarjetas, placas...): base + contador, que se reinicia en cada
// fotograma. Así cada superficie visible tiene su propio nodo y el conjunto de
// claves no crece.
private var glassKeyStamp = -1L
private val glassKeyCounts = HashMap<Int, Int>()

internal fun HomeView.glassKey(base: Int): Int {
    val stamp = drawingTime

    if (stamp != glassKeyStamp) {
        glassKeyStamp = stamp
        glassKeyCounts.clear()
    }

    val n = glassKeyCounts[base] ?: 0

    glassKeyCounts[base] = n + 1

    return base + n
}

// Escena compartida: se graba una vez por fotograma y todas las superficies
// la reutilizan (antes cada una volvía a grabar los widgets y las páginas).
private fun HomeView.glassScene(): RenderNode? {
    val pages = LiquidGlass.pagesNode ?: return null

    val node = LiquidGlass.sceneNode
        ?: RenderNode("glassScene").also { LiquidGlass.sceneNode = it }

    val stamp = drawingTime

    if (
        LiquidGlass.sceneStamp == stamp &&
        LiquidGlass.sceneW == width &&
        LiquidGlass.sceneH == height
    ) return node

    node.setPosition(0, 0, width, height)

    val rc = node.beginRecording()

    LiquidGlass.recording = true

    try {
        val layer = HomeWidgetsRegistry.get(this)?.layer

        if (
            layer != null &&
            layer.visibility == View.VISIBLE &&
            layer.width > 0 &&
            layer.alpha > 0.01f
        ) {
            rc.save()
            rc.translate(
                (layer.left - left).toFloat(),
                (layer.top - top).toFloat()
            )

            if (layer.alpha < 0.999f) {
                rc.saveLayerAlpha(
                    0f, 0f, layer.width.toFloat(), layer.height.toFloat(),
                    (layer.alpha * 255f).toInt()
                )
                layer.draw(rc)
                rc.restore()
            } else {
                layer.draw(rc)
            }

            rc.restore()
        }

        rc.drawRenderNode(pages)

        // Los iconos del dock se dibujan después del cristal del dock y no
        // están en las páginas: se añaden para que un panel superpuesto al
        // dock pueda refractarlos.
        if (!todayDockHidden()) drawDockIcons(rc)
    } finally {
        LiquidGlass.recording = false
        node.endRecording()
    }

    LiquidGlass.sceneStamp = stamp
    LiquidGlass.sceneW = width
    LiquidGlass.sceneH = height

    return node
}

// Cristal líquido para cualquier superficie. Devuelve false si no se pudo
// (Android < 13, fondo sin cargar, canvas sin aceleración...): quien llama
// dibuja entonces su versión plana de siempre.
//
//  l,t,r,b  zona de la superficie en coordenadas de la HomeView
//  radius   radio de las esquinas
//  key      clave ESTABLE de este sitio de dibujo (cada superficie visible
//           necesita la suya; no usar coordenadas, que cambian al moverse)
//  mode     qué ve por debajo (GLASS_FULL / GLASS_WALLPAPER)
//  solidColor distinto de 0: por debajo hay ese color liso (una hoja blanca)
//  shape    contorno si no es un rectángulo redondeado (squircle, cápsula...)
//  edge     false: casi sin bisel ni lente; solo desenfoque y tinte, para
//           formas cuyo borde ya dibuja quien llama
//  ox, oy   traslación con la que viene el canvas (página, lista...); l,t,r,b
//           van en coordenadas del canvas y el cristal se coloca bien igual
internal fun HomeView.drawGlass(
    c: Canvas,
    l: Float,
    t: Float,
    r: Float,
    b: Float,
    radius: Float,
    key: Int,
    mode: Int = GLASS_FULL,
    solidColor: Int = 0,
    shape: Path? = null,
    edge: Boolean = true,
    ox: Float = 0f,
    oy: Float = 0f
): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    if (!c.isHardwareAccelerated || !LiquidGlass.ready()) return false
    if (LiquidGlass.recording) return false

    val bg = LiquidGlass.bgShader ?: return false

    val w = r - l
    val h = b - t

    // Zona en coordenadas de la HomeView (el canvas puede venir trasladado
    // por ox, oy: desplazamiento de página o de lista)
    val gl = l + ox
    val gt = t + oy
    val gr = r + ox
    val gb = b + oy

    if (w < 2f || h < 2f) return false

    return try {
        val config = LiquidGlass.config

        val surf = LiquidGlass.surface(key) {
            val rs = RuntimeShader(GLASS_AGSL)

            rs.setInputShader("bg", bg)
            rs.setFloatUniform("wall", LiquidGlass.wallX, LiquidGlass.wallY)
            rs.setFloatUniform("scale", LiquidGlass.bgScale)
            rs.setFloatUniform("hairW", dp(config.edgeWidthDp))

            LiquidGlass.applyOpticalConfig(rs)

            GlassSurface(RenderNode("glassSurface"), rs)
        }

        val rs = surf.shader
        val node = surf.node

        val rad = min(radius, min(w, h) / 2f).coerceAtLeast(1f)

        var bevel = (rad * config.surfaceBevelScale).coerceIn(
            dp(config.surfaceBevelMinDp), dp(config.surfaceBevelMaxDp)
        )

        var strength = (rad * config.surfaceRefractionScale *
            config.refractionScale).coerceIn(
            dp(config.surfaceRefractionMinDp),
            dp(config.surfaceRefractionMaxDp)
        )

        if (!edge) {
            bevel = dp(3f)
            strength = dp(1.5f)
        }

        val blurR = dp(config.surfaceBlurRadiusDp * config.blurRadiusScale)

        // Las superficies pequeñas (botones) usan menos muestras de desenfoque
        val samples = if (min(w, h) < dp(48f)) {
            min(config.blurSamples, 8f)
        } else {
            config.blurSamples
        }

        // Margen para que la lente y el desenfoque lean fuera de la superficie
        val m = strength + blurR + dp(4f)

        val li = floor(gl - m).toInt()
        val ti = floor(gt - m).toInt()
        val ri = ceil(gr + m).toInt()
        val bi = ceil(gb + m).toInt()

        node.setPosition(li, ti, ri, bi)

        val rc = node.beginRecording()
        rc.translate(-li.toFloat(), -ti.toFloat())

        if (solidColor != 0) {
            rc.drawColor(solidColor)
        } else if (mode == GLASS_FULL) {
            glassScene()?.let { rc.drawRenderNode(it) }
        }

        node.endRecording()

        getLocationOnScreen(LiquidGlass.loc)

        rs.setFloatUniform("size", w, h)
        rs.setFloatUniform("inset", gl - li, gt - ti)
        rs.setFloatUniform(
            "origin",
            li + LiquidGlass.loc[0].toFloat(),
            ti + LiquidGlass.loc[1].toFloat()
        )
        rs.setFloatUniform("radius", rad)
        rs.setFloatUniform("bevel", bevel)
        rs.setFloatUniform("strength", strength)
        rs.setFloatUniform("blurR", blurR)
        rs.setFloatUniform("blurSamples", samples)

        node.setRenderEffect(
            RenderEffect.createRuntimeShaderEffect(rs, "content")
        )

        c.save()

        // El nodo y el recorte van en coordenadas de la HomeView: se deshace
        // la traslación del canvas
        if (ox != 0f || oy != 0f) c.translate(-ox, -oy)

        if (shape != null) {
            c.clipPath(shape)
        } else {
            val clip = LiquidGlass.clip

            clip.reset()
            clip.addRoundRect(gl, gt, gr, gb, rad, rad, Path.Direction.CW)
            c.clipPath(clip)
        }

        c.drawRenderNode(node)
        c.restore()

        true
    } catch (_: Throwable) {
        false
    }
}

internal class DockGlassOverlay(
    private val activity: Activity,
    private val home: HomeView
) {
    private var attached = false
    private var offsetsSet = false
    private var lastCheck = 0L
    private var lastWallpaperId = -2

    private val preDrawListener =
        ViewTreeObserver.OnPreDrawListener {
            syncWallpaper()
            true
        }

    fun attach() {
        if (attached) return
        attached = true
        home.viewTreeObserver.addOnPreDrawListener(preDrawListener)
        loadWallpaper()
    }

    fun detach() {
        if (!attached) return
        attached = false
        if (home.viewTreeObserver.isAlive) {
            home.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
        }
        LiquidGlass.clear()
    }

    private fun syncWallpaper() {
        if (!attached || activity.isFinishing) return
        if (!offsetsSet) {
            val token = home.windowToken
            if (token != null) {
                try {
                    WallpaperManager.getInstance(activity)
                        .setWallpaperOffsets(token, WALL_X_OFFSET, 0.5f)
                    offsetsSet = true
                } catch (_: Throwable) {
                }
            }
        }

        val now = System.currentTimeMillis()
        if (now - lastCheck < 2000L) return
        lastCheck = now
        try {
            val id = WallpaperManager.getInstance(activity)
                .getWallpaperId(WallpaperManager.FLAG_SYSTEM)
            if (id != lastWallpaperId && lastWallpaperId != -2) loadWallpaper()
        } catch (_: Throwable) {
        }
    }

    private fun loadWallpaper() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        try {
            val wm = WallpaperManager.getInstance(activity)
            lastWallpaperId = wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
            val d = wm.drawable
            if (d == null) {
                Toast.makeText(
                    activity, "Cristal: fondo no disponible", Toast.LENGTH_LONG
                ).show()
                return
            }

            val bmp: Bitmap = if (d is BitmapDrawable && d.bitmap != null) {
                d.bitmap
            } else {
                val w = d.intrinsicWidth.coerceAtLeast(1)
                val h = d.intrinsicHeight.coerceAtLeast(1)
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                    val cv = Canvas(it)
                    d.setBounds(0, 0, w, h)
                    d.draw(cv)
                }
            }

            val screen = activity.windowManager.maximumWindowMetrics.bounds
            val sw = screen.width().toFloat()
            val sh = screen.height().toFloat()
            val scale = maxOf(
                sw / bmp.width.toFloat(), sh / bmp.height.toFloat()
            ) * WALL_ZOOM
            val wallX = (bmp.width * scale - sw) * WALL_X_OFFSET
            val wallY = (bmp.height * scale - sh) * 0.5f

            LiquidGlass.install(home, bmp, scale, wallX, wallY)
            home.invalidate()
        } catch (e: Throwable) {
            if (e is SecurityException &&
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
            } else {
                Toast.makeText(
                    activity,
                    "Cristal error: " + e.javaClass.simpleName +
                        " " + (e.message ?: "").take(160),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
