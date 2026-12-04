package com.mio.launcher

import android.app.ActivityManager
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
    var activeProfile: GlassQualityProfile = GlassQualityProfile.BALANCED
        private set
    var config: LiquidGlassConfig =
        LiquidGlassConfig.forProfile(activeProfile)
        private set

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

    fun ready(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            shader != null

    private fun selectProfile(home: HomeView) {
        val manager = home.context.getSystemService(ActivityManager::class.java)
        val memoryClass = manager?.memoryClass ?: 256
        activeProfile = LiquidGlassConfig.detectProfile(memoryClass)
        config = LiquidGlassConfig.forProfile(activeProfile)
    }

    fun applyOpticalConfig(shader: RuntimeShader) {
        val c = config
        val lightLength = kotlin.math.sqrt(
            c.lightDirectionX * c.lightDirectionX +
                c.lightDirectionY * c.lightDirectionY
        ).coerceAtLeast(0.001f)

        shader.setFloatUniform("saturation", c.saturation)
        shader.setFloatUniform("whiteTint", c.whiteTint)
        shader.setFloatUniform("brightDarkening", c.brightBackgroundDarkening)
        shader.setFloatUniform("specularStrength", c.specularStrength)
        shader.setFloatUniform("edgeBase", c.edgeBaseHighlight)
        shader.setFloatUniform("edgeDirectional", c.edgeDirectionalHighlight)
        shader.setFloatUniform("blurSamples", c.blurSamples)
        shader.setFloatUniform(
            "lightDir",
            c.lightDirectionX / lightLength,
            c.lightDirectionY / lightLength
        )
        shader.setFloatUniform("lightIntensity", c.lightIntensity)
        shader.setFloatUniform("dispersion", c.chromaticDispersionPx)
        shader.setFloatUniform("fresnelStrength", c.fresnelStrength)
    }

    fun install(
        home: HomeView,
        bmp: Bitmap,
        scale: Float,
        wallX: Float,
        wallY: Float
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

        selectProfile(home)
        val c = config
        val runtimeShader = RuntimeShader(GLASS_AGSL)
        val backgroundShader = BitmapShader(
            bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP
        )

        if (Build.VERSION.SDK_INT >= 34) {
            backgroundShader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        }

        runtimeShader.setInputShader("bg", backgroundShader)
        runtimeShader.setFloatUniform("wall", wallX, wallY)
        runtimeShader.setFloatUniform("scale", scale)
        runtimeShader.setFloatUniform("radius", home.dp(c.cornerRadiusDp))
        runtimeShader.setFloatUniform("bevel", home.dp(c.bevelDp))
        runtimeShader.setFloatUniform(
            "strength", home.dp(c.refractionDp * c.refractionScale)
        )
        runtimeShader.setFloatUniform(
            "blurR", home.dp(c.dockBlurRadiusDp * c.blurRadiusScale)
        )
        runtimeShader.setFloatUniform("hairW", home.dp(c.edgeWidthDp))
        runtimeShader.setFloatUniform("size", 1f, 1f)
        runtimeShader.setFloatUniform("inset", 0f, 0f)
        runtimeShader.setFloatUniform("origin", 0f, 0f)
        applyOpticalConfig(runtimeShader)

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
