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

internal object DockGlassOverlayRegistry {
    private val active = WeakHashMap<HomeView, Boolean>()

    fun setActive(home: HomeView, value: Boolean) {
        if (value) active[home] = true else active.remove(home)
    }

    fun isActive(home: HomeView): Boolean = active[home] == true
}

private const val WALL_X_OFFSET = 0.5f
private const val WALL_ZOOM = 1.0f

internal class GlassSurface(
    val node: RenderNode,
    val shader: RuntimeShader
)

internal object LiquidGlass {
    var shader: RuntimeShader? = null
    var pagesNode: RenderNode? = null
    var glassNode: RenderNode? = null

    var wallpaper: Bitmap? = null
    var wallpaperView: View? = null

    var bgShader: BitmapShader? = null
    var wallX = 0f
    var wallY = 0f
    var bgScale = 1f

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
                    0f, 0f,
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
                    0f, 0f,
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
            if (id != lastWallpaperId && lastWallpaperId != -2) {
                loadWallpaper()
            }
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
                    activity,
                    "Cristal: fondo no disponible",
                    Toast.LENGTH_LONG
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
