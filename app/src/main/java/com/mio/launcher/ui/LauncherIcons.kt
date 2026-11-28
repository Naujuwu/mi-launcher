
package com.mio.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import org.json.JSONObject

object LauncherIcons {

    private const val FONT_ASSET = "fonts/SFSymbols.ttf"
    private const val JSON_ASSET = "SFSymbols.json"

    @Volatile
    private var typeface: Typeface? = null

    @Volatile
    private var loaded = false

    private val symbols = LinkedHashMap<String, Int>()

    private val lock = Any()

    /**
     * Carga la fuente y el catálogo completo de iconos.
     */
    fun initialize(context: Context): Boolean {
        if (loaded) return true

        synchronized(lock) {
            if (loaded) return true

            return try {
                val appContext = context.applicationContext

                val font = Typeface.createFromAsset(
                    appContext.assets,
                    FONT_ASSET
                )

                val jsonText = appContext.assets
                    .open(JSON_ASSET)
                    .bufferedReader()
                    .use { it.readText() }

                val root = JSONObject(jsonText)
                val icons = root.getJSONArray("icons")

                val newSymbols = LinkedHashMap<String, Int>()

                for (i in 0 until icons.length()) {
                    val item = icons.getJSONObject(i)
                    val properties = item.getJSONObject("properties")

                    val name = properties.getString("name")
                    val code = properties.getInt("code")

                    newSymbols[name] = code
                }

                symbols.clear()
                symbols.putAll(newSymbols)

                typeface = font
                loaded = true

                true
            } catch (e: Exception) {
                symbols.clear()
                typeface = null
                loaded = false
                false
            }
        }
    }

    /**
     * Comprueba si existe un símbolo.
     */
    fun contains(name: String): Boolean {
        return synchronized(lock) {
            symbols.containsKey(name)
        }
    }

    /**
     * Devuelve el código Unicode de un símbolo.
     */
    fun codePoint(name: String): Int? {
        return synchronized(lock) {
            symbols[name]
        }
    }

    /**
     * Devuelve el carácter correspondiente al símbolo.
     */
    fun glyph(name: String): String? {
        val code = codePoint(name) ?: return null
        return String(Character.toChars(code))
    }

    /**
     * Devuelve todos los nombres disponibles.
     */
    fun names(): List<String> {
        return synchronized(lock) {
            symbols.keys.toList()
        }
    }

    /**
     * Cantidad de símbolos cargados.
     */
    fun count(): Int {
        return synchronized(lock) {
            symbols.size
        }
    }

    /**
     * Permite utilizar la fuente en otros componentes.
     */
    fun getTypeface(): Typeface? {
        return typeface
    }

    /**
     * Dibuja un símbolo centrado en el Canvas.
     */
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
        val code = codePoint(name) ?: return false

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = font
            textSize = sizePx
            this.color = color
            this.alpha = alpha.coerceIn(0, 255)
            textAlign = Paint.Align.CENTER
            style = Paint.Style.FILL
        }

        val character = String(Character.toChars(code))
        val metrics = paint.fontMetrics

        val baseline = centerY -
            (metrics.ascent + metrics.descent) / 2f

        canvas.drawText(
            character,
            centerX,
            baseline,
            paint
        )

        return true
    }
}
