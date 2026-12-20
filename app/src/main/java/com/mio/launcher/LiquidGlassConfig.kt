package com.mio.launcher

internal enum class GlassQualityProfile {
    LOW, BALANCED, HIGH
}

/**
 * Central renderer settings. Profiles reduce shader sampling cost on
 * devices with smaller app heaps while retaining the same surface geometry.
 */
internal data class LiquidGlassConfig(
    val cornerRadiusDp: Float = 38f,
    val bevelDp: Float = 26f,
    val refractionDp: Float = 16f,
    val dockBlurRadiusDp: Float = 3f,
    val surfaceBlurRadiusDp: Float = 2.5f,
    val edgeWidthDp: Float = 1.4f,
    val saturation: Float = 1.25f,
    val whiteTint: Float = 0.03f,
    val brightBackgroundDarkening: Float = 0.10f,
    val specularStrength: Float = 0.17f,
    val edgeBaseHighlight: Float = 0.07f,
    val edgeDirectionalHighlight: Float = 0.34f,
    val surfaceBevelScale: Float = 0.50f,
    val surfaceBevelMinDp: Float = 5f,
    val surfaceBevelMaxDp: Float = 22f,
    val surfaceRefractionScale: Float = 0.30f,
    val surfaceRefractionMinDp: Float = 4f,
    val surfaceRefractionMaxDp: Float = 11f,
    val blurSamples: Float = 8f,
    val blurRadiusScale: Float = 0.90f,
    val refractionScale: Float = 0.90f,
    val maxCachedSurfaces: Int = 96,

    // Stage 5: restrained optical dispersion and directional edge lighting.
    // Dispersion is expressed in shader pixels to avoid density-dependent
    // overstatement on high-density displays.
    val chromaticDispersionPx: Float = 0.30f,
    val fresnelStrength: Float = 0.09f,
    val lightDirectionX: Float = -0.6f,
    val lightDirectionY: Float = -0.8f,
    val lightIntensity: Float = 0.66f,

    // Desenfoque del interior respecto al del borde (0 = nítido)
    val bodyBlur: Float = 0.35f
) {
    /**
     * Nivel de cristal Clear (0) ↔ Tinted (1). En GLASS_LEVEL_DEFAULT se
     * queda exactamente como el perfil; hacia 0 se ve más a través del
     * cristal, hacia 1 gana cuerpo (más desenfoque y velo) y contraste.
     */
    fun withGlassLevel(level: Float): LiquidGlassConfig {
        val l = level.coerceIn(0f, 1f)

        return copy(
            bodyBlur = glassCurve(0f, bodyBlur, 1f, l),
            blurRadiusScale = blurRadiusScale * glassCurve(0.6f, 1f, 1.7f, l),
            blurSamples = blurSamples +
                6f * ((l - GLASS_LEVEL_DEFAULT) / (1f - GLASS_LEVEL_DEFAULT))
                    .coerceAtLeast(0f),
            whiteTint = glassCurve(0f, whiteTint, 0.30f, l),
            brightBackgroundDarkening =
                glassCurve(0.04f, brightBackgroundDarkening, 0.30f, l),
            saturation = glassCurve(1.25f, saturation, 1.1f, l),
            specularStrength = glassCurve(0.19f, specularStrength, 0.12f, l)
        )
    }

    companion object {
        const val GLASS_LEVEL_DEFAULT = 0.25f

        // Tres valores: en 0, en el nivel por defecto y en 1
        private fun glassCurve(a0: Float, a1: Float, a2: Float, l: Float): Float =
            if (l < GLASS_LEVEL_DEFAULT) {
                a0 + (a1 - a0) * (l / GLASS_LEVEL_DEFAULT)
            } else {
                a1 + (a2 - a1) *
                    ((l - GLASS_LEVEL_DEFAULT) / (1f - GLASS_LEVEL_DEFAULT))
            }

        val DEFAULT = LiquidGlassConfig()

        fun forProfile(profile: GlassQualityProfile): LiquidGlassConfig =
            when (profile) {
                GlassQualityProfile.LOW -> DEFAULT.copy(
                    blurSamples = 6f,
                    blurRadiusScale = 0.72f,
                    refractionScale = 0.82f,
                    maxCachedSurfaces = 48,
                    chromaticDispersionPx = 0.15f,
                    fresnelStrength = 0.07f,
                    lightIntensity = 0.58f
                )
                GlassQualityProfile.BALANCED -> DEFAULT.copy(
                    blurSamples = 8f,
                    blurRadiusScale = 0.90f,
                    refractionScale = 0.90f,
                    maxCachedSurfaces = 96
                )
                GlassQualityProfile.HIGH -> DEFAULT.copy(
                    // El desenfoque es de solo 3-4 dp: más muestras no se
                    // ven y cada una cuesta dos lecturas por píxel
                    blurSamples = 10f,
                    blurRadiusScale = 1f,
                    refractionScale = 1f,
                    maxCachedSurfaces = 160,
                    chromaticDispersionPx = 0.38f,
                    fresnelStrength = 0.11f,
                    lightIntensity = 0.70f
                )
            }

        // App heap class is a conservative capability signal, not total RAM.
        fun detectProfile(memoryClassMb: Int): GlassQualityProfile =
            when {
                memoryClassMb < 224 -> GlassQualityProfile.LOW
                memoryClassMb <= 320 -> GlassQualityProfile.BALANCED
                else -> GlassQualityProfile.HIGH
            }
    }
}
