package com.mio.launcher

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF

// Modos de muestreo del cristal (cuando el motor real esté listo).
internal const val GLASS_FULL = 0
internal const val GLASS_WALLPAPER = 1

// Claves estables por tipo de superficie.
internal const val GLASS_KEY_STACK_PLATE = 1
internal const val GLASS_KEY_WIDGET_HANDLE = 2
internal const val GLASS_KEY_WIDGET_MENU = 3
internal const val GLASS_KEY_STACK_DOTS = 4
internal const val GLASS_KEY_WIDGET_BADGE = 5
internal const val GLASS_KEY_EDIT_BADGE = 6
internal const val GLASS_KEY_FOLDER = 7
internal const val GLASS_KEY_FOLDER_PANEL = 8
internal const val GLASS_KEY_LIB_BAR = 9
internal const val GLASS_KEY_LIB_X = 10
internal const val GLASS_KEY_LIB_CARD = 11
internal const val GLASS_KEY_WS_X = 12
internal const val GLASS_KEY_WS_BAR = 13

/**
 * Stubs del cristal líquido.
 * Devuelven false → el código que ya tienes dibuja el vidrio plano de siempre.
 * Cuando el motor AGSL esté cableado a HomeView, estos métodos harán el trabajo real.
 */
internal fun HomeView.glassKey(base: Int): Int = base

internal fun HomeView.drawGlass(
    c: Canvas,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radius: Float,
    key: Int,
    mode: Int = GLASS_FULL,
    tint: Int = 0,
    path: Path? = null,
    clipContent: Boolean = true,
    ox: Float = 0f,
    oy: Float = 0f
): Boolean = false

internal fun HomeView.drawGlassSurface(
    c: Canvas,
    rect: RectF,
    radius: Float
): Boolean = false

// El dock con cristal real todavía no está cableado: false → se dibuja el dock plano.
internal fun HomeView.drawLiquidDock(
    c: Canvas,
    shift: Float
): Boolean = false
