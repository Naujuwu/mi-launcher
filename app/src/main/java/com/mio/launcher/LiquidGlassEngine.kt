package com.mio.launcher

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Path
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View

internal class GlassSurface(
    val node: RenderNode,
    val shader: RuntimeShader
)

internal object LiquidGlass {
    var activeProfile: GlassQualityProfile = GlassQualityProfile.BALANCED
        private set

    // Perfil base (sin el nivel de cristal) y nivel Clear (0) ↔ Tinted (1)
    private var baseConfig: LiquidGlassConfig =
        LiquidGlassConfig.forProfile(activeProfile)

    var glassLevel: Float = LiquidGlassConfig.GLASS_LEVEL_DEFAULT
        private set

    private var levelLoaded = false

    var config: LiquidGlassConfig = baseConfig.withGlassLevel(glassLevel)
        private set

    var shader: RuntimeShader? = null

    // Mismo shader pero SIN "content" fijo: lo recibe como entrada de un
    // RenderEffect (la escena grabada). Se usa en las superficies con escena.
    var sceneShader: RuntimeShader? = null
    var pagesNode: RenderNode? = null
    var glassNode: RenderNode? = null
    var wallpaper: Bitmap? = null
    var wallpaperView: View? = null
    var bgShader: BitmapShader? = null
    var wallX = 0f
    var wallY = 0f
    var bgScale = 1f

    // Parallax del fondo (ParallaxTilt.kt): wallX/wallY = base + desplazamiento.
    // Todo el cristal lee wallX/wallY, así refracta el mismo fondo que se ve.
    private var baseWallX = 0f
    private var baseWallY = 0f
    private var parallaxX = 0f // -1..1
    private var parallaxY = 0f // -1..1

    // Fracción del margen sobrante del fondo que puede usarse al moverse
    private const val PARALLAX_USE = 0.9f

    fun setParallax(nx: Float, ny: Float) {
        parallaxX = nx.coerceIn(-1f, 1f)
        parallaxY = ny.coerceIn(-1f, 1f)
        applyParallax()
    }

    private fun applyParallax() {
        wallX = baseWallX + parallaxX * baseWallX * PARALLAX_USE
        wallY = baseWallY + parallaxY * baseWallY * PARALLAX_USE

        shader?.setFloatUniform("wall", wallX, wallY)
        sceneShader?.setFloatUniform("wall", wallX, wallY)

        wallpaperView?.invalidate()
    }

    // Una superficie de cristal por clave estable (cada sitio de dibujo usa la
    // suya). Orden de acceso: al llenarse se descarta la menos usada.
    val surfaces = LinkedHashMap<Int, GlassSurface>(64, 0.75f, true)

    // Lo que hay debajo de las superficies que se dibujan encima del inicio
    // (widgets + páginas + iconos del dock), grabado una sola vez por
    // fotograma y compartido por todas ellas.
    var sceneNode: RenderNode? = null
    var sceneStamp = -1L
    var sceneW = 0
    var sceneH = 0

    // Mientras se graba la escena no se dibuja cristal (evita bucles: la
    // escena contiene la capa de widgets, que también puede llevar cristal)
    var recording = false

    fun surface(key: Int, create: () -> GlassSurface): GlassSurface {
        surfaces[key]?.let { return it }

        val limit = config.maxCachedSurfaces.coerceAtLeast(8)

        while (surfaces.size >= limit) {
            val eldest = surfaces.keys.iterator().next()
            surfaces.remove(eldest)
        }

        return create().also { surfaces[key] = it }
    }
    val clip = Path()
    val loc = IntArray(2)

    fun ready(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            shader != null

    private fun selectProfile(home: HomeView) {
        val manager = home.context.getSystemService(ActivityManager::class.java)
        val memoryClass = manager?.memoryClass ?: 256
        activeProfile = LiquidGlassConfig.detectProfile(memoryClass)
        baseConfig = LiquidGlassConfig.forProfile(activeProfile)
        loadLevel(home.context)
        config = baseConfig.withGlassLevel(glassLevel)
    }

    private fun loadLevel(context: Context) {
        if (levelLoaded) return

        levelLoaded = true

        glassLevel = context
            .getSharedPreferences("launcher_ui", Context.MODE_PRIVATE)
            .getFloat("glassLevel", LiquidGlassConfig.GLASS_LEVEL_DEFAULT)
            .coerceIn(0f, 1f)
    }

    /**
     * Cambia el nivel de cristal Clear (0) ↔ Tinted (1) al instante. Con
     * save = true se guarda (al soltar el deslizador).
     */
    fun setGlassLevel(context: Context, level: Float, save: Boolean) {
        levelLoaded = true
        glassLevel = level.coerceIn(0f, 1f)
        config = baseConfig.withGlassLevel(glassLevel)

        shader?.let { applyOpticalConfig(it) }
        sceneShader?.let { applyOpticalConfig(it) }

        if (save) {
            context
                .getSharedPreferences("launcher_ui", Context.MODE_PRIVATE)
                .edit()
                .putFloat("glassLevel", glassLevel)
                .apply()
        }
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
        shader.setFloatUniform("bodyBlur", c.bodyBlur)

        // Receta de Mi Messages; el deslizador Clear <-> Tinted la escala
        val extra = glassLevel - LiquidGlassConfig.GLASS_LEVEL_DEFAULT

        shader.setFloatUniform(
            "dens",
            android.content.res.Resources.getSystem().displayMetrics.density
        )
        shader.setFloatUniform("blurK", (1f + extra).coerceAtLeast(0.6f))
        shader.setFloatUniform(
            "veil",
            (75f / 255f + extra * (if (extra < 0f) 0.8f else 0.35f))
                .coerceIn(0.05f, 0.6f)
        )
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

        val sceneRs = RuntimeShader(GLASS_AGSL)

        sceneRs.setInputShader("bg", backgroundShader)
        sceneRs.setFloatUniform("wall", wallX, wallY)
        sceneRs.setFloatUniform("scale", scale)
        sceneRs.setFloatUniform("radius", home.dp(c.cornerRadiusDp))
        sceneRs.setFloatUniform("bevel", home.dp(c.bevelDp))
        sceneRs.setFloatUniform(
            "strength", home.dp(c.refractionDp * c.refractionScale)
        )
        sceneRs.setFloatUniform(
            "blurR", home.dp(c.surfaceBlurRadiusDp * c.blurRadiusScale)
        )
        sceneRs.setFloatUniform("hairW", home.dp(c.edgeWidthDp))
        sceneRs.setFloatUniform("size", 1f, 1f)
        sceneRs.setFloatUniform("inset", 0f, 0f)
        sceneRs.setFloatUniform("origin", 0f, 0f)
        applyOpticalConfig(sceneRs)

        sceneShader = sceneRs
        shader = runtimeShader
        bgShader = backgroundShader
        baseWallX = wallX
        baseWallY = wallY
        this.wallX = wallX
        this.wallY = wallY
        bgScale = scale
        wallpaper = bmp
        applyParallax()

        wallpaperView?.invalidate()
        surfaces.clear()
    }

    fun clear() {
        shader = null
        sceneShader = null
        pagesNode = null
        glassNode = null
        bgShader = null
        wallpaper = null
        surfaces.clear()
        sceneNode = null
        sceneStamp = -1L
        wallpaperView?.invalidate()
    }
}
