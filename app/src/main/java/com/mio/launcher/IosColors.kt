package com.mio.launcher

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.provider.Settings

// Paleta de colores de iOS con su variante clara y oscura (y de contraste
// aumentado). Los valores de los colores del sistema y de los grises son los
// de la documentación de Apple (Human Interface Guidelines: Color).
//
// Reglas de Dark Mode que sigue el launcher:
//  - Se respeta el modo del sistema; no hay ajuste propio de la app.
//  - Nada de colores fijos en la interfaz: se piden aquí, por su función
//    (label, fondo, separador...), y se adaptan solos al modo.
//  - Fondos: "base" (más oscuro, queda atrás) y "elevated" (más claro, queda
//    delante) para dar profundidad cuando una interfaz está sobre otra.
//
// Como la actividad se recrea al cambiar el modo del sistema, la paleta se
// crea una vez por HomeView y no hace falta escuchar cambios.
internal class IosColors(
    val dark: Boolean,
    val contrast: Boolean = false
) {
    companion object {
        fun isDark(ctx: Context): Boolean =
            (ctx.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        // Ajuste "Texto de alto contraste" de Android: es lo más parecido a
        // Increase Contrast de iOS
        fun increasedContrast(ctx: Context): Boolean = try {
            Settings.Secure.getInt(
                ctx.contentResolver,
                "high_text_contrast_enabled",
                0
            ) == 1
        } catch (_: Exception) {
            false
        }

        fun of(ctx: Context): IosColors =
            IosColors(isDark(ctx), increasedContrast(ctx))
    }

    private fun rgb(r: Int, g: Int, b: Int): Int = Color.rgb(r, g, b)

    // Elige según el modo: claro, oscuro, claro con contraste, oscuro con contraste
    private fun pick(l: Int, d: Int, lc: Int = l, dc: Int = d): Int =
        if (dark) {
            if (contrast) dc else d
        } else {
            if (contrast) lc else l
        }

    // ───────────── Colores del sistema ─────────────

    val red = pick(rgb(255, 56, 60), rgb(255, 66, 69), rgb(233, 21, 45), rgb(255, 97, 101))
    val orange = pick(rgb(255, 141, 40), rgb(255, 146, 48), rgb(197, 83, 0), rgb(255, 160, 86))
    val yellow = pick(rgb(255, 204, 0), rgb(255, 214, 0), rgb(161, 106, 0), rgb(254, 223, 67))
    val green = pick(rgb(52, 199, 89), rgb(48, 209, 88), rgb(0, 137, 50), rgb(74, 217, 104))
    val mint = pick(rgb(0, 200, 179), rgb(0, 218, 195), rgb(0, 133, 117), rgb(84, 223, 203))
    val teal = pick(rgb(0, 195, 208), rgb(0, 210, 224), rgb(0, 129, 152), rgb(59, 221, 236))
    val cyan = pick(rgb(0, 192, 232), rgb(60, 211, 254), rgb(0, 126, 174), rgb(109, 217, 255))
    val blue = pick(rgb(0, 136, 255), rgb(0, 145, 255), rgb(30, 110, 244), rgb(92, 184, 255))
    val indigo = pick(rgb(97, 85, 245), rgb(109, 124, 255), rgb(86, 74, 222), rgb(167, 170, 255))
    val purple = pick(rgb(203, 48, 224), rgb(219, 52, 242), rgb(176, 47, 194), rgb(234, 141, 255))
    val pink = pick(rgb(255, 45, 85), rgb(255, 55, 95), rgb(231, 18, 77), rgb(255, 138, 196))
    val brown = pick(rgb(172, 127, 94), rgb(183, 138, 102), rgb(149, 109, 81), rgb(219, 166, 121))

    // ───────────── Grises del sistema (UIKit) ─────────────

    val gray = pick(rgb(142, 142, 147), rgb(142, 142, 147), rgb(108, 108, 112), rgb(174, 174, 178))
    val gray2 = pick(rgb(174, 174, 178), rgb(99, 99, 102), rgb(142, 142, 147), rgb(124, 124, 128))
    val gray3 = pick(rgb(199, 199, 204), rgb(72, 72, 74), rgb(174, 174, 178), rgb(84, 84, 86))
    val gray4 = pick(rgb(209, 209, 214), rgb(58, 58, 60), rgb(188, 188, 192), rgb(68, 68, 70))
    val gray5 = pick(rgb(229, 229, 234), rgb(44, 44, 46), rgb(216, 216, 220), rgb(54, 54, 56))
    val gray6 = pick(rgb(242, 242, 247), rgb(28, 28, 30), rgb(235, 235, 240), rgb(36, 36, 38))

    // ───────────── Colores para contenido (texto, separadores) ─────────────

    // Texto principal, secundario, terciario y cuaternario
    val label = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()

    val secondaryLabel = pick(0x993C3C43.toInt(), 0x99EBEBF5.toInt(), 0xAD3C3C43.toInt(), 0xADEBEBF5.toInt())
    val tertiaryLabel = pick(0x4D3C3C43, 0x4DEBEBF5, 0x663C3C43, 0x66EBEBF5)
    val quaternaryLabel = pick(0x2E3C3C43, 0x29EBEBF5, 0x473C3C43, 0x42EBEBF5)
    val placeholderText = tertiaryLabel

    // Separador que deja ver lo de detrás y separador opaco
    val separator = pick(0x493C3C43, 0x99545458.toInt(), 0x663C3C43, 0xB3545458.toInt())
    val opaqueSeparator = pick(rgb(198, 198, 200), rgb(56, 56, 58))

    val link = blue

    // Texto sobre un botón con color de fondo (por ejemplo el azul)
    val onTint = 0xFFFFFFFF.toInt()

    // ───────────── Fondos: base y elevated ─────────────

    // Primario: la vista completa. Secundario: agrupa contenido. Terciario:
    // agrupa contenido dentro de lo secundario
    fun systemBackground(elevated: Boolean = false): Int =
        if (!dark) rgb(255, 255, 255)
        else if (elevated) rgb(28, 28, 30)
        else rgb(0, 0, 0)

    fun secondarySystemBackground(elevated: Boolean = false): Int =
        if (!dark) rgb(242, 242, 247)
        else if (elevated) rgb(44, 44, 46)
        else rgb(28, 28, 30)

    fun tertiarySystemBackground(elevated: Boolean = false): Int =
        if (!dark) rgb(255, 255, 255)
        else if (elevated) rgb(58, 58, 60)
        else rgb(44, 44, 46)

    // Para listas agrupadas
    fun systemGroupedBackground(elevated: Boolean = false): Int =
        if (!dark) rgb(242, 242, 247)
        else if (elevated) rgb(28, 28, 30)
        else rgb(0, 0, 0)

    fun secondarySystemGroupedBackground(elevated: Boolean = false): Int =
        if (!dark) rgb(255, 255, 255)
        else if (elevated) rgb(44, 44, 46)
        else rgb(28, 28, 30)

    fun tertiarySystemGroupedBackground(elevated: Boolean = false): Int =
        if (!dark) rgb(242, 242, 247)
        else if (elevated) rgb(58, 58, 60)
        else rgb(44, 44, 46)

    // ───────────── Materiales del launcher (cristal) ─────────────
    // Colores propios del launcher que también tienen versión clara y oscura

    // Texto de cuerpo de los avisos (más suave que el título)
    val alertBody = if (dark) 0xFF9A9AA0.toInt() else 0xFF5F6670.toInt()
    val alertBodyWide = if (dark) 0xFFA29C98.toInt() else 0xFF776C68.toInt()

    // Oscurecido del fondo tras un menú / un aviso
    val menuDim = if (dark) 0x66000000 else 0x4D000000
    val alertDim = if (dark) 0x4D000000 else 0x26000000

    // Menú contextual
    val menuFill = if (dark) 0xEB2C2C2E.toInt() else 0xEBF3F6FA.toInt()
    val menuGlassA = if (dark) 0xF22C2C2E.toInt() else 0xF4EEF3FF.toInt()
    val menuGlassB = if (dark) 0xF2262628.toInt() else 0xF2E3F3F2.toInt()
    val menuBorder = if (dark) 0x40FFFFFF else 0xB3FFFFFF.toInt()

    // Aviso de apps y carpetas
    val alertGlassA = if (dark) 0xE62C2C2E.toInt() else 0xD9E9EDF4.toInt()
    val alertGlassB = if (dark) 0xE6252527.toInt() else 0xD9DFE5EF.toInt()

    // Aviso ancho (widgets, páginas...)
    val alertWideGlassA = if (dark) 0xE62C2A29.toInt() else 0xCCEEE4DE.toInt()
    val alertWideGlassB = if (dark) 0xE6262423.toInt() else 0xCCE4DAD4.toInt()

    // Borde de brillo del aviso (arriba / abajo)
    val rimTop = if (dark) 0x40FFFFFF else 0xF2FFFFFF.toInt()
    val rimBottom = if (dark) 0x14FFFFFF else 0x2EFFFFFF

    // Botones del aviso
    val alertPill = if (dark) 0x2EFFFFFF else 0x8CFFFFFF.toInt()
    val alertPillCancel = if (dark) 0x40FFFFFF else 0xB3FFFFFF.toInt()
    val alertPillWide = if (dark) 0x38FFFFFF else 0x38000000
    val alertDivider = if (dark) 0x33FFFFFF else 0x26000000

    // Resaltado de la opción elegida en la fila de tamaños
    val highlight = if (dark) 0x33FFFFFF else 0x1F000000
}
