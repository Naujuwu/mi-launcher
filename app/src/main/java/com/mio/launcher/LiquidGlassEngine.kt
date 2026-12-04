package com.mio.launcher

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import java.util.WeakHashMap

internal object DockGlassOverlayRegistry {
    private val active = WeakHashMap<HomeView, Boolean>()

    fun setActive(home: HomeView, value: Boolean) {
        if (value) active[home] = true else active.remove(home)
    }

    fun isActive(home: HomeView): Boolean = active[home] == true
}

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

        val runtimeShader = RuntimeShader(GLASS_AGSL)
        val backgroundShader = BitmapShader(
            bmp,
            Shader.TileMode.CLAMP,
            Shader.TileMode.CLAMP
        )

        if (Build.VERSION.SDK_INT >= 34) {
            backgroundShader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        }

        runtimeShader.setInputShader("bg", backgroundShader)
        runtimeShader.setFloatUniform("wall", wallX, wallY)
        runtimeShader.setFloatUniform("scale", scale)
        runtimeShader.setFloatUniform("radius", home.dp(38f))
        runtimeShader.setFloatUniform("bevel", home.dp(26f))
        runtimeShader.setFloatUniform("strength", home.dp(14f))
        runtimeShader.setFloatUniform("blurR", home.dp(4f))
        runtimeShader.setFloatUniform("hairW", home.dp(1.4f))
        runtimeShader.setFloatUniform("size", 1f, 1f)
        runtimeShader.setFloatUniform("inset", 0f, 0f)
        runtimeShader.setFloatUniform("origin", 0f, 0f)

        shader = runtimeShader
        bgShader = backgroundShader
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
