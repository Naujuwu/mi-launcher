package com.mio.launcher

/**
 * Central configuration for the Liquid Glass renderer.
 *
 * Defaults intentionally match the values used by the previous renderer,
 * so introducing this configuration does not redesign the current UI.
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
    val surfaceRefractionMaxDp: Float = 14f
) {
    companion object {
        val DEFAULT = LiquidGlassConfig()
    }
}
