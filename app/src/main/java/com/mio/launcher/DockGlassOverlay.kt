package com.mio.launcher

import android.app.Activity
import android.app.WallpaperManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Toast
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

// Se mantiene por compatibilidad con HomeViewDock.kt (dock antiguo).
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

// Posición horizontal del fondo respecto a la pantalla (0 = izquierda,
// 0.5 = centrado, 1 = derecha). Si el cristal se ve desplazado respecto
// al fondo real, cambia este número.
private const val WALL_X_OFFSET = 0.5f

// Zoom extra del fondo (1 = el fondo cubre justo la pantalla). El fondo ahora
// lo dibuja el propio inicio (HomeViewWallpaper.kt) con esta misma medida, así
// que el cristal y el fondo siempre coinciden; si quieres ver más o menos
// zoom del wallpaper, cambia este número.
private const val WALL_ZOOM = 1.0f

private const val GLASS_AGSL = """
uniform shader content;
uniform shader bg;
uniform float2 size;
uniform float2 inset;
uniform float2 origin;
uniform float2 wall;
uniform float scale;
uniform float radius;
uniform float bevel;
uniform float strength;
uniform float blurR;
uniform float hairW;

float4 sampleScene(float2 p) {
    float4 c = float4(content.eval(p));
    float4 w = float4(bg.eval((p + origin + wall) / scale));
    return c + w * (1.0 - c.a);
}

float4 blurDisc(float2 p) {
    float4 sum = sampleScene(p);
    float total = 1.0;
    for (int i = 0; i < 24; i++) {
        float fi = float(i) + 1.0;
        float rad = sqrt(fi / 25.0) * blurR;
        float ang = fi * 2.39996323;
        sum += sampleScene(p + float2(cos(ang), sin(ang)) * rad);
        total += 1.0;
    }
    return sum / total;
}

half4 main(float2 p) {
    float2 pl = p - inset;
    float2 c = size * 0.5;
    float2 q = abs(pl - c) - (c - float2(radius));
    float2 s = sign(pl - c);
    float outside = length(max(q, float2(0.0)));
    float sd = outside + min(max(q.x, q.y), 0.0) - radius;
    float depth = -sd;

    float2 n;
    if (outside > 0.0) {
        n = s * (max(q, float2(0.0)) / outside);
    } else if (q.x > q.y) {
        n = float2(s.x, 0.0);
    } else {
        n = float2(0.0, s.y);
    }

    // t = 1 en el borde, 0 hacia el interior del cristal.
    float t = clamp(1.0 - depth / bevel, 0.0, 1.0);
    float k = t * t * (3.0 - 2.0 * t);

    // Lente: el borde dobla la imagen hacia fuera.
    float2 shifted = p + n * k * strength;
    float4 col = blurDisc(shifted);

    float lum = dot(col.rgb, float3(0.299, 0.587, 0.114));
    col.rgb = mix(float3(lum), col.rgb, 1.2);
    col.rgb = mix(col.rgb, float3(1.0), 0.07);

    // Con fondos muy claros el cristal se oscurece un poco (como iOS).
    col.rgb *= 1.0 - 0.14 * smoothstep(0.55, 1.0, lum);

    // Luz especular: fuerte arriba-izquierda y abajo-derecha.
    float2 L = normalize(float2(-0.6, -0.8));
    float lit = max(dot(n, L), 0.0) + 0.55 * max(dot(n, -L), 0.0);
    float band = pow(t, 4.0);
    col.rgb += float3(0.30 * band * lit);

    // Línea fina de luz justo en el borde.
    float hair = 1.0 - smoothstep(0.0, hairW, depth);
    col.rgb += float3(hair * (0.08 + 0.45 * lit));

    return half4(half3(clamp(col.rgb, 0.0, 1.0)), 1.0);
}
"""

// Un cristal por superficie (píldoras, panel del menú...): cada una necesita
// su propio nodo y su propio shader, porque un RenderNode dibujado con
// drawRenderNode se resuelve al final del fotograma y, si dos superficies
// compartieran nodo, las dos acabarían con el contenido de la última.
internal class GlassSurface(
    val node: RenderNode,
    val shader: RuntimeShader
)

internal object LiquidGlass {
    var shader: RuntimeShader? = null
    var pagesNode: RenderNode? = null
    var glassNode: RenderNode? = null

    // El fondo que dibuja el inicio y el cristal refracta: misma imagen,
    // misma escala y mismo desplazamiento
    var wallpaper: Bitmap? = null
    var wallpaperView: View? = null

    // Datos del fondo para crear los shaders de las demás superficies
    var bgShader: BitmapShader? = null
    var wallX = 0f
    var wallY = 0f
    var bgScale = 1f

    // Se identifica cada superficie por su RectF (son campos fijos del
    // inicio); IdentityHashMap porque RectF compara por valor
    val surfaces = java.util.IdentityHashMap<RectF, GlassSurface>()

    val clip = Path()
    val loc = IntArray(2)

    fun ready(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            shader != null
    }

    fun install(
        home: HomeView,
        bmp: Bitmap,
        scale: Float,
        wallX: Float,
        wallY: Float
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

        val rs = RuntimeShader(GLASS_AGSL)

        val bs = BitmapShader(
            bmp,
            Shader.TileMode.CLAMP,
            Shader.TileMode.CLAMP
        )

        if (Build.VERSION.SDK_INT >= 34) {
            bs.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        }

        rs.setInputShader("bg", bs)
        rs.setFloatUniform("wall", wallX, wallY)
        rs.setFloatUniform("scale", scale)
        rs.setFloatUniform("radius", home.dp(38f))
        rs.setFloatUniform("bevel", home.dp(26f))
        rs.setFloatUniform("strength", home.dp(14f))
        rs.setFloatUniform("blurR", home.dp(4f))
        rs.setFloatUniform("hairW", home.dp(1.4f))

        // Valores iniciales; se actualizan en cada dibujo.
        rs.setFloatUniform("size", 1f, 1f)
        rs.setFloatUniform("inset", 0f, 0f)
        rs.setFloatUniform("origin", 0f, 0f)

        shader = rs

        bgShader = bs
        this.wallX = wallX
        this.wallY = wallY
        bgScale = scale
        wallpaper = bmp

        wallpaperView?.invalidate()

        // Hay fondo nuevo: las superficies se vuelven a crear con él
        surfaces.clear()
    }

    fun clear() {
        shader = null
        pagesNode = null
        glassNode = null
        bgShader = null
        wallpaper = null
        surfaces.clear()

        wallpaperView?.invalidate()
    }
}

// Dibuja el dock como cristal líquido sobre TODO lo que tiene detrás:
// fondo de pantalla + widgets + páginas. Devuelve false si no pudo.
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

        // Capa de widgets (vive detrás del inicio).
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
                    0f,
                    0f,
                    layer.width.toFloat(),
                    layer.height.toFloat(),
                    (layer.alpha * 255f).toInt()
                )
                layer.draw(rc)
                rc.restore()
            } else {
                layer.draw(rc)
            }

            rc.restore()
        }

        // Páginas del inicio (iconos, biblioteca...).
        rc.drawRenderNode(pages)
        node.endRecording()

        getLocationOnScreen(LiquidGlass.loc)

        rs.setFloatUniform("size", rect.width(), rect.height())
        rs.setFloatUniform("inset", rect.left - li, rect.top - ti)
        rs.setFloatUniform(
            "origin",
            li + shift + LiquidGlass.loc[0],
            ti + LiquidGlass.loc[1].toFloat()
        )

        node.setRenderEffect(
            RenderEffect.createRuntimeShaderEffect(rs, "content")
        )

        val rad = dp(38f)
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

// Cristal líquido para una superficie cualquiera (píldora del dock, píldoras
// de edición, panel del menú contextual...), con el mismo shader que el dock
// y sobre lo mismo: fondo de pantalla + widgets + páginas del inicio.
// Devuelve false si no pudo (Android < 13, fondo sin cargar, canvas sin
// aceleración...): quien llama dibuja entonces su versión plana.
internal fun HomeView.drawGlassSurface(
    c: Canvas,
    rect: RectF,
    radius: Float
): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    if (!c.isHardwareAccelerated) return false
    if (!LiquidGlass.ready()) return false

    val pages = LiquidGlass.pagesNode ?: return false
    val bg = LiquidGlass.bgShader ?: return false

    if (rect.isEmpty || rect.width() < 2f || rect.height() < 2f) return false

    return try {
        val surf = LiquidGlass.surfaces.getOrPut(rect) {
            val rs = RuntimeShader(GLASS_AGSL)

            rs.setInputShader("bg", bg)
            rs.setFloatUniform("wall", LiquidGlass.wallX, LiquidGlass.wallY)
            rs.setFloatUniform("scale", LiquidGlass.bgScale)
            rs.setFloatUniform("blurR", dp(3f))
            rs.setFloatUniform("hairW", dp(1.4f))

            GlassSurface(RenderNode("glassSurface"), rs)
        }

        val rs = surf.shader
        val node = surf.node

        // Sin pasarse de la mitad del lado corto; bisel y lente en
        // proporción al radio (igual que en el dock: 26 y 14 con radio 38)
        val r = min(radius, min(rect.width(), rect.height()) / 2f)
            .coerceAtLeast(1f)

        val bevel = (r * 0.68f).coerceIn(dp(5f), dp(26f))
        val strength = (r * 0.37f).coerceIn(dp(3f), dp(14f))

        val m = dp(24f)
        val li = floor(rect.left - m).toInt()
        val ti = floor(rect.top - m).toInt()
        val ri = ceil(rect.right + m).toInt()
        val bi = ceil(rect.bottom + m).toInt()

        node.setPosition(li, ti, ri, bi)

        val rc = node.beginRecording()
        rc.translate(-li.toFloat(), -ti.toFloat())

        // Capa de widgets (vive detrás del inicio).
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
                    0f,
                    0f,
                    layer.width.toFloat(),
                    layer.height.toFloat(),
                    (layer.alpha * 255f).toInt()
                )
                layer.draw(rc)
                rc.restore()
            } else {
                layer.draw(rc)
            }

            rc.restore()
        }

        // Páginas del inicio (iconos, biblioteca...).
        rc.drawRenderNode(pages)
        node.endRecording()

        getLocationOnScreen(LiquidGlass.loc)

        rs.setFloatUniform("size", rect.width(), rect.height())
        rs.setFloatUniform("inset", rect.left - li, rect.top - ti)
        rs.setFloatUniform(
            "origin",
            li + LiquidGlass.loc[0].toFloat(),
            ti + LiquidGlass.loc[1].toFloat()
        )
        rs.setFloatUniform("radius", r)
        rs.setFloatUniform("bevel", bevel)
        rs.setFloatUniform("strength", strength)

        node.setRenderEffect(
            RenderEffect.createRuntimeShaderEffect(rs, "content")
        )

        val clip = LiquidGlass.clip
        clip.reset()
        clip.addRoundRect(rect, r, r, Path.Direction.CW)

        c.save()
        c.clipPath(clip)
        c.drawRenderNode(node)
        c.restore()

        true
    } catch (_: Throwable) {
        false
    }
}

// Carga el fondo de pantalla, fija su posición y lo recarga si cambia.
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

        home.viewTreeObserver.addOnPreDrawListener(
            preDrawListener
        )

        loadWallpaper()
    }

    fun detach() {
        if (!attached) return

        attached = false

        if (home.viewTreeObserver.isAlive) {
            home.viewTreeObserver.removeOnPreDrawListener(
                preDrawListener
            )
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

            if (id != lastWallpaperId && lastWallpaperId != -2) {
                loadWallpaper()
            }
        } catch (_: Throwable) {
        }
    }

    // Necesita el permiso "acceso a todos los archivos".
    private fun loadWallpaper() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

        try {
            val wm = WallpaperManager.getInstance(activity)

            lastWallpaperId = wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM)

            val d = wm.drawable
            if (d == null) {
                Toast.makeText(
                    activity,
                    "Cristal: fondo no disponible",
                    Toast.LENGTH_LONG
                ).show()
                return
            }

            val bmp: Bitmap = if (
                d is BitmapDrawable && d.bitmap != null
            ) {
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
                sw / bmp.width.toFloat(),
                sh / bmp.height.toFloat()
            ) * WALL_ZOOM

            val wallX = (bmp.width * scale - sw) * WALL_X_OFFSET
            val wallY = (bmp.height * scale - sh) * 0.5f

            LiquidGlass.install(home, bmp, scale, wallX, wallY)
            home.invalidate()
        } catch (e: Throwable) {
            if (
                e is SecurityException &&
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
