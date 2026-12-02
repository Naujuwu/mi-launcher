package com.mio.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.util.JsonReader
import java.io.InputStreamReader

/**
 * SF Symbols como iconos del sistema.
 *
 * Usa assets/fonts/SFSymbols.ttf (la fuente) y assets/SFSymbols.json
 * (el índice IcoMoon: nombre del símbolo -> código Unicode).
 *
 * Uso:  SfSymbols.draw(canvas, "magnifyingglass", cx, cy, tamaño, color)
 */
internal object SfSymbols {

    private const val FONT_ASSET = "fonts/SFSymbols.ttf"
    private const val INDEX_ASSET = "SFSymbols.json"

    // Códigos de los símbolos más usados: se pueden dibujar al instante,
    // antes de que termine de leerse el .json
    private val builtin = mapOf(
        "magnifyingglass" to 60714,
        "chevron.left" to 60254,
        "chevron.right" to 60260,
        "pencil" to 60815,
        "eye" to 60428,
        "eye.slash" to 60427,
        "minus.circle" to 60745,
        "minus.circle.fill" to 60744,
        "square.grid.2x2" to 61085,
        "square.grid.2x2.fill" to 61084,
        "eye.fill" to 60425,
        "eye.slash.fill" to 60426,
        "trash" to 61212,
        "xmark" to 61313,
        "checkmark" to 60238,
        "plus" to 60913,
        "minus" to 60752,
        "lock" to 60706,
        "lock.fill" to 60695,
        "faceid" to 60440,
        "paintbrush.fill" to 60794
    )

    // En el .json hay dos símbolos con la etiqueta "magnifyingglass":
    // el primero lleva un "1" dentro; este es el normal
    private val overrides = mapOf(
        "magnifyingglass" to 60714
    )

    @Volatile
    private var table: Map<String, Int> = builtin

    @Volatile
    private var typeface: Typeface? = null

    @Volatile
    private var started = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = Rect()

    /** Carga la fuente y lee el índice en segundo plano. */
    fun init(context: Context, onLoaded: () -> Unit) {
        if (started) return

        started = true

        try {
            typeface = Typeface.createFromAsset(context.assets, FONT_ASSET)
        } catch (e: Exception) {
            return
        }

        Thread {
            val loaded = HashMap<String, Int>()

            try {
                readIndex(context, loaded)
            } catch (e: Exception) {
                // si falla, quedan los símbolos básicos
            }

            loaded.putAll(builtin)
            loaded.putAll(overrides)

            table = loaded

            onLoaded()
        }.start()
    }

    private fun readIndex(context: Context, out: HashMap<String, Int>) {
        val order = HashMap<String, Int>()

        JsonReader(
            InputStreamReader(context.assets.open(INDEX_ASSET), "UTF-8")
        ).use { r ->
            r.beginObject()

            while (r.hasNext()) {
                if (r.nextName() == "icons") {
                    r.beginArray()

                    while (r.hasNext()) {
                        readIcon(r, out, order)
                    }

                    r.endArray()
                } else {
                    r.skipValue()
                }
            }

            r.endObject()
        }
    }

    private fun readIcon(
        r: JsonReader,
        out: HashMap<String, Int>,
        order: HashMap<String, Int>
    ) {
        var tag: String? = null
        var code = -1
        var ord = Int.MAX_VALUE

        r.beginObject()

        while (r.hasNext()) {
            when (r.nextName()) {
                "icon" -> {
                    r.beginObject()

                    while (r.hasNext()) {
                        if (r.nextName() == "tags") {
                            r.beginArray()

                            while (r.hasNext()) {
                                val t = r.nextString()

                                if (tag == null) tag = t
                            }

                            r.endArray()
                        } else {
                            r.skipValue()
                        }
                    }

                    r.endObject()
                }

                "properties" -> {
                    r.beginObject()

                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "code" -> code = r.nextInt()
                            "order" -> ord = r.nextInt()
                            else -> r.skipValue()
                        }
                    }

                    r.endObject()
                }

                else -> r.skipValue()
            }
        }

        r.endObject()

        val name = tag ?: return

        if (code < 0) return

        // Si una etiqueta se repite, se queda con el de menor "order"
        val prev = order[name]

        if (prev == null || ord < prev) {
            out[name] = code
            order[name] = ord
        }
    }

    /** Código Unicode de un símbolo por su nombre de SF Symbols. */
    fun code(name: String): Int? =
        overrides[name] ?: table[name]

    /**
     * Dibuja el símbolo centrado en (cx, cy) usando el contorno real del
     * glifo. [size] es el tamaño de la fuente en px. Devuelve false si el
     * símbolo no existe o la fuente aún no cargó.
     * [weight] engrosa el trazo (por defecto peso normal).
     */
    fun draw(
        c: Canvas,
        name: String,
        cx: Float,
        cy: Float,
        size: Float,
        color: Int,
        alpha: Int = 255,
        weight: Float = 0f
    ): Boolean {
        val tf = typeface ?: return false
        val code = code(name) ?: return false

        val text = String(Character.toChars(code))

        paint.typeface = tf
        paint.textSize = size
        paint.color = color
        paint.alpha = alpha * Color.alpha(color) / 255

        // weight: grosor extra del trazo, como fracción del tamaño
        // (0 = peso normal; ~0.07 = semibold; ~0.11 = bold)
        if (weight > 0f) {
            paint.style = Paint.Style.FILL_AND_STROKE
            paint.strokeWidth = size * weight
            paint.strokeJoin = Paint.Join.ROUND
        } else {
            paint.style = Paint.Style.FILL
        }

        paint.getTextBounds(text, 0, text.length, bounds)

        c.drawText(
            text,
            cx - (bounds.left + bounds.right) / 2f,
            cy - (bounds.top + bounds.bottom) / 2f,
            paint
        )

        return true
    }
}
