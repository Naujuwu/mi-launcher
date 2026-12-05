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
     * Como [draw], pero el símbolo se escala para que su lado mayor mida
     * [box] px. Así iconos de distinta forma (un pincel y un check) se ven
     * del mismo tamaño.
     */
    fun drawFit(
        c: Canvas,
        name: String,
        cx: Float,
        cy: Float,
        box: Float,
        color: Int,
        alpha: Int = 255,
        weight: Float = 0f
    ): Boolean {
        val tf = typeface ?: return false
        val code = code(name) ?: return false

        val text = String(Character.toChars(code))

        paint.typeface = tf
        paint.style = Paint.Style.FILL
        paint.clearShadowLayer()
        paint.textSize = 100f
        paint.getTextBounds(text, 0, text.length, bounds)

        val extent = kotlin.math.max(bounds.width(), bounds.height())
            .coerceAtLeast(1)

        return draw(c, name, cx, cy, box / extent * 100f, color, alpha, weight)
    }

    /**
     * Dibuja el símbolo centrado en (cx, cy) usando el contorno real del
     * glifo. [size] es el tamaño de la fuente en px. Devuelve false si el
     * símbolo no existe o la fuente aún no cargó.
     * [weight] engrosa el trazo (por defecto peso normal).
     * [shadowRadius] > 0 añade una sombra suave bajo el símbolo.
     */
    fun draw(
        c: Canvas,
        name: String,
        cx: Float,
        cy: Float,
        size: Float,
        color: Int,
        alpha: Int = 255,
        weight: Float = 0f,
        shadowRadius: Float = 0f,
        shadowDy: Float = 0f,
        shadowColor: Int = 0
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

        // El paint es compartido: la sombra se pone o se quita en cada uso
        if (shadowRadius > 0f) {
            paint.setShadowLayer(shadowRadius, 0f, shadowDy, shadowColor)
        } else {
            paint.clearShadowLayer()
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

/**
 * Fuente SF Pro como texto por defecto del launcher.
 *
 * Usa assets/fonts/SF-Pro.ttf (variable) y assets/fonts/SF-Pro-Text-Semibold.otf.
 * Si algún archivo falta o falla, cae a la fuente del sistema.
 *
 * Uso:  SfFont.init(context)  (una vez, en MainActivity)
 *       paint.typeface = SfFont.regular() / medium() / bold()
 */
internal object SfFont {

    private const val REGULAR_ASSET = "fonts/SF-Pro.ttf"
    private const val SEMIBOLD_ASSET = "fonts/SF-Pro-Text-Semibold.otf"

    @Volatile
    private var regularTf: Typeface? = null

    @Volatile
    private var semiboldTf: Typeface? = null

    @Volatile
    private var mediumTf: Typeface? = null

    private fun variable(assets: android.content.res.AssetManager, weight: Int): Typeface? =
        try {
            Typeface.Builder(assets, REGULAR_ASSET)
                .setFontVariationSettings("'wght' $weight")
                .build()
        } catch (e: Throwable) {
            null
        }

    fun init(context: Context) {
        val assets = context.applicationContext.assets

        if (regularTf == null) {
            regularTf = variable(assets, 400) ?: try {
                Typeface.createFromAsset(assets, REGULAR_ASSET)
            } catch (e: Throwable) {
                null
            }
        }

        if (semiboldTf == null) {
            semiboldTf = try {
                Typeface.createFromAsset(assets, SEMIBOLD_ASSET)
            } catch (e: Throwable) {
                variable(assets, 600)
            }
        }

        if (mediumTf == null) {
            mediumTf = variable(assets, 500) ?: regularTf
        }
    }

    fun regular(): Typeface = regularTf ?: Typeface.DEFAULT

    fun medium(): Typeface = mediumTf ?: regularTf ?: Typeface.DEFAULT

    fun bold(): Typeface = semiboldTf ?: Typeface.DEFAULT_BOLD
}
