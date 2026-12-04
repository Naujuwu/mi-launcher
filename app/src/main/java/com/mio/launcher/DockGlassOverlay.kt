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

internal fun HomeView.drawGlassSurface(
    c: Canvas,
    rect: RectF,
    radius: Float
): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    if (!c.isHardwareAccelerated || !LiquidGlass.ready()) return false
    val pages = LiquidGlass.pagesNode ?: return false
    val bg = LiquidGlass.bgShader ?: return false
    if (rect.isEmpty || rect.width() < 2f || rect.height() < 2f) return false

    return try {
        val config = LiquidGlass.config
        val cacheLimit = config.maxCachedSurfaces.coerceAtLeast(1)
        if (!LiquidGlass.surfaces.containsKey(rect) &&
            LiquidGlass.surfaces.size >= cacheLimit
        ) {
            LiquidGlass.surfaces.clear()
        }

        val surf = LiquidGlass.surfaces.getOrPut(rect) {
            val rs = RuntimeShader(GLASS_AGSL)
            rs.setInputShader("bg", bg)
            rs.setFloatUniform("wall", LiquidGlass.wallX, LiquidGlass.wallY)
            rs.setFloatUniform("scale", LiquidGlass.bgScale)
            rs.setFloatUniform(
                "blurR",
                dp(config.surfaceBlurRadiusDp * config.blurRadiusScale)
            )
            rs.setFloatUniform("hairW", dp(config.edgeWidthDp))
            LiquidGlass.applyOpticalConfig(rs)
            GlassSurface(RenderNode("glassSurface"), rs)
        }

        val rs = surf.shader
        val node = surf.node
        val r = min(radius, min(rect.width(), rect.height()) / 2f)
            .coerceAtLeast(1f)
        val bevel = (r * config.surfaceBevelScale).coerceIn(
            dp(config.surfaceBevelMinDp), dp(config.surfaceBevelMaxDp)
        )
        val strength = (r * config.surfaceRefractionScale *
            config.refractionScale).coerceIn(
            dp(config.surfaceRefractionMinDp), dp(config.surfaceRefractionMaxDp)
        )

        val m = dp(24f)
        val li = floor(rect.left - m).toInt()
        val ti = floor(rect.top - m).toInt()
        val ri = ceil(rect.right + m).toInt()
        val bi = ceil(rect.bottom + m).toInt()
        node.setPosition(li, ti, ri, bi)
        val rc = node.beginRecording()
        rc.translate(-li.toFloat(), -ti.toFloat())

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

        // La página de aplicaciones no contiene los iconos del Dock:
        // estos se dibujan después del cristal. Para que un panel superpuesto
        // al Dock pueda refractarlos, los añadimos solo a su fuente interna.
        // La traslación compensa el origen local del RenderNode.
        if (!todayDockHidden() && RectF.intersects(rect, dockRect)) {
            // El canvas de grabación ya está trasladado por (-li, -ti).
            // Los iconos usan coordenadas de la HomeView, así que deben
            // conservar esa misma transformación para entrar en el RenderNode.
            drawDockIcons(rc)
        }

        node.endRecording()
        getLocationOnScreen(LiquidGlass.loc)
        rs.setFloatUniform("size", rect.width(), rect.height())
        rs.setFloatUniform("inset", rect.left - li, rect.top - ti)
        rs.setFloatUniform(
            "origin", li + LiquidGlass.loc[0].toFloat(),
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
