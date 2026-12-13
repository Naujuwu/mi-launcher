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
    val refractionDp: Float = 14f,
    val dockBlurRadiusDp: Float = 4f,
    val surfaceBlurRadiusDp: Float = 3f,
    val edgeWidthDp: Float = 1.4f,
    val saturation: Float = 1.2f,
    val whiteTint: Float = 0.07f,
    val brightBackgroundDarkening: Float = 0.14f,
    val specularStrength: Float = 0.30f,
    val edgeBaseHighlight: Float = 0.08f,
    val edgeDirectionalHighlight: Float = 0.45f,
    val surfaceBevelScale: Float = 0.68f,
    val surfaceBevelMinDp: Float = 5f,
    val surfaceBevelMaxDp: Float = 26f,
    val surfaceRefractionScale: Float = 0.37f,
    val surfaceRefractionMinDp: Float = 3f,
    val surfaceRefractionMaxDp: Float = 14f,
    val blurSamples: Float = 8f,
    val blurRadiusScale: Float = 0.90f,
    val refractionScale: Float = 0.90f,
    val maxCachedSurfaces: Int = 96,

    // Stage 5: restrained optical dispersion and directional edge lighting.
    // Dispersion is expressed in shader pixels to avoid density-dependent
    // overstatement on high-density displays.
    val chromaticDispersionPx: Float = 0.55f,
    val fresnelStrength: Float = 0.16f,
    val lightDirectionX: Float = -0.6f,
    val lightDirectionY: Float = -0.8f,
    val lightIntensity: Float = 0.75f
) {
    companion object {
        val DEFAULT = LiquidGlassConfig()

        fun forProfile(profile: GlassQualityProfile): LiquidGlassConfig =
            when (profile) {
                GlassQualityProfile.LOW -> DEFAULT.copy(
                    blurSamples = 6f,
                    blurRadiusScale = 0.72f,
                    refractionScale = 0.82f,
                    maxCachedSurfaces = 48,
                    chromaticDispersionPx = 0.30f,
                    fresnelStrength = 0.11f,
                    lightIntensity = 0.62f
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
                    chromaticDispersionPx = 0.72f,
                    fresnelStrength = 0.19f,
                    lightIntensity = 0.82f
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
