
package com.mio.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface

object LauncherIcons {

    private const val FONT_ASSET = "fonts/SFSymbols.ttf"

    private val symbols = mapOf(
        "house" to 0xECB3,
        "magnifyingglass" to 0xE92E,
        "gear" to 0xEC4C,
        "folder" to 0xEC36,
        "bell" to 0xEAEB,
        "wifi" to 0xEF65,
        "chevronleft" to 0xEB5E,
        "chevronright" to 0xEB64,
        "chevrondown" to 0xEB57,
        "chevronup" to 0xEB6A,
        "plus" to 0xEDF1,
        "xmark" to 0xEF81,
        "trash" to 0xEF1C,
        "squareandpencil" to 0xEE96,
        "sliderhorizontal3" to 0xEE6C,
        "ellipsis" to 0xEBE7,
        "lock" to 0xED22,
        "lockfill" to 0xED17,
        "heart" to 0xECA9,
        "heartfill" to 0xECA4,
        "calendar" to 0xEB20,
        "clock" to 0xEB79,
        "personcropcircle" to 0xEDAC,
        "arrowleft" to 0xEA49,
        "arrowright" to 0xEA56,
        "checkmark" to 0xEB4E,
        "listbullet" to 0xED04
    )

    @Volatile
    private var typeface: Typeface? = null

    fun initialize(context: Context): Boolean {
        if (typeface != null) return true

        return try {
            synchronized(this) {
                if (typeface == null) {
                    typeface = Typeface.createFromAsset(
                        context.applicationContext.assets,
                        FONT_ASSET
                    )
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun contains(name: String): Boolean {
        return symbols.containsKey(name)
    }

    fun draw(
        canvas: Canvas,
        name: String,
        centerX: Float,
        centerY: Float,
        sizePx: Float,
        color: Int,
        alpha: Int = 255
    ): Boolean {

        val font = typeface ?: return false
        val codePoint = symbols[name] ?: return false

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = font
            textSize = sizePx
            this.color = color
            this.alpha = alpha.coerceIn(0, 255)
            textAlign = Paint.Align.CENTER
            style = Paint.Style.FILL
        }

        val glyph = String(Character.toChars(codePoint))
        val metrics = paint.fontMetrics
        val baseline = centerY -
            (metrics.ascent + metrics.descent) / 2f

        canvas.drawText(glyph, centerX, baseline, paint)

        return true
    }
}
