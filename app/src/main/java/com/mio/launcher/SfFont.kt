package com.mio.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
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

    // Grosor automático para los símbolos de contorno (sin ".fill"): la
    // fuente trae el peso más fino, y iOS 26 usa ~semibold. Si se quiere
    // más o menos grosor, se cambia solo este número (0 = como antes).
    private const val AUTO_WEIGHT = 0.045f

    // Símbolos dibujados como vector (la fuente los trae demasiado finos:
    // las manecillas, la flecha y los radios son líneas casi invisibles).
    private val custom = setOf("gear", "clock.fill", "arrow.down.circle.fill")

    private val pathA = Path()
    private val pathB = Path()
    private val pathC = Path()
    private val tmpMatrix = Matrix()
    private val tmpRect = RectF()
    private val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Convierte un trazo (línea con grosor) en un relleno, para poder recortarlo. */
    private fun strokeToFill(src: Path, width: Float, out: Path) {
        cutPaint.style = Paint.Style.STROKE
        cutPaint.strokeWidth = width
        cutPaint.strokeCap = Paint.Cap.ROUND
        cutPaint.strokeJoin = Paint.Join.ROUND
        out.reset()
        cutPaint.getFillPath(src, out)
    }

    /**
     * Dibuja un símbolo vectorial dentro de un cuadrado de lado [d]
     * centrado en (cx, cy). Devuelve false si el nombre no es vectorial.
     */
    private fun drawCustom(
        c: Canvas, name: String, cx: Float, cy: Float, d: Float,
        color: Int, alpha: Int
    ): Boolean {
        if (name !in custom) return false

        val r = d / 2f

        paint.typeface = null
        paint.style = Paint.Style.FILL
        paint.clearShadowLayer()
        paint.color = color
        paint.alpha = alpha * Color.alpha(color) / 255

        when (name) {
            "clock.fill" -> {
                pathA.reset()
                pathA.addCircle(cx, cy, r, Path.Direction.CW)

                // manecillas: minutero hacia arriba, horario hacia la izquierda
                pathB.reset()
                pathB.moveTo(cx + r * 0.04f, cy - r * 0.58f)
                pathB.lineTo(cx + r * 0.04f, cy + r * 0.04f)
                pathB.lineTo(cx - r * 0.46f, cy + r * 0.04f)
                strokeToFill(pathB, d * 0.105f, pathC)

                pathA.op(pathC, Path.Op.DIFFERENCE)
                c.drawPath(pathA, paint)
            }

            "arrow.down.circle.fill" -> {
                pathA.reset()
                pathA.addCircle(cx, cy, r, Path.Direction.CW)

                pathB.reset()
                pathB.moveTo(cx, cy - r * 0.46f)
                pathB.lineTo(cx, cy + r * 0.44f)
                pathB.moveTo(cx - r * 0.40f, cy + r * 0.04f)
                pathB.lineTo(cx, cy + r * 0.44f)
                pathB.lineTo(cx + r * 0.40f, cy + r * 0.04f)
                strokeToFill(pathB, d * 0.105f, pathC)

                pathA.op(pathC, Path.Op.DIFFERENCE)
                c.drawPath(pathA, paint)
            }

            "gear" -> {
                // engranaje relleno con 8 dientes redondeados y agujero
                pathA.reset()
                pathA.addCircle(cx, cy, r * 0.76f, Path.Direction.CW)

                for (i in 0 until 8) {
                    pathB.reset()
                    tmpRect.set(cx - r * 0.19f, cy - r, cx + r * 0.19f, cy - r * 0.55f)
                    pathB.addRoundRect(tmpRect, r * 0.09f, r * 0.09f, Path.Direction.CW)
                    tmpMatrix.setRotate(i * 45f, cx, cy)
                    pathB.transform(tmpMatrix)
                    pathA.op(pathB, Path.Op.UNION)
                }

                pathB.reset()
                pathB.addCircle(cx, cy, r * 0.32f, Path.Direction.CW)
                pathA.op(pathB, Path.Op.DIFFERENCE)

                c.drawPath(pathA, paint)
            }
        }

        return true
    }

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

    /** Lado mayor (px) que tendría el glifo de la fuente con tamaño [size]. */
    private fun glyphExtent(name: String, size: Float): Float {
        val tf = typeface ?: return size
        val code = code(name) ?: return size
        val text = String(Character.toChars(code))

        paint.typeface = tf
        paint.textSize = size
        paint.getTextBounds(text, 0, text.length, bounds)

        val extent = kotlin.math.max(bounds.width(), bounds.height())

        return if (extent > 0) extent.toFloat() else size
    }

    // Corrección óptica: a igual caja, un cuadrado lleno se ve más grande
    // que un círculo, y un "+" o una X más pesados
    private val optical = mapOf(
        "square.grid.2x2.fill" to 0.86f,
        "pencil" to 0.92f,
        "faceid" to 0.95f,
        "xmark" to 0.80f,
        "eye.fill" to 1.10f,
        "eye.slash.fill" to 1.10f
    )

    /**
     * Icono de una fila de menú: todos comparten la misma caja [box], sin
     * grosor añadido, para que se vean del mismo tamaño.
     */
    fun drawMenu(
        c: Canvas, name: String, cx: Float, cy: Float, box: Float, color: Int
    ): Boolean =
        drawFit(c, name, cx, cy, box * (optical[name] ?: 1f), color)

    /**
     * Iconos de tamaño de widget: los tres usan la MISMA escala (así el
     * mediano sale más ancho y el grande más alto) y se apoyan en [base].
     * [unit] es el ancho en px del pequeño.
     */
    fun drawWidgetSize(
        c: Canvas, index: Int, cx: Float, base: Float, unit: Float, color: Int
    ) {
        val small = SfVectors.get("widget.small") ?: return
        val name = when (index) {
            0 -> "widget.small"
            1 -> "widget.medium"
            else -> "widget.large"
        }
        val icon = SfVectors.get(name) ?: return
        val scale = unit / small.width
        val box = kotlin.math.max(icon.width, icon.height) * scale

        drawVector(
            c, icon, cx, base - icon.height * scale / 2f, box,
            color, 255, 0f, 0f, 0f, 0
        )
    }

    private val vectorPath = Path()

    /** Dibuja un icono vectorial con su lado mayor igual a [box] px. */
    private fun drawVector(
        c: Canvas, v: SfVectors.Icon, cx: Float, cy: Float, box: Float,
        color: Int, alpha: Int, stroke: Float,
        shadowRadius: Float, shadowDy: Float, shadowColor: Int
    ): Boolean {
        val scale = box / kotlin.math.max(v.width, v.height)

        tmpMatrix.setScale(scale, scale)
        tmpMatrix.postTranslate(cx - v.width * scale / 2f, cy - v.height * scale / 2f)

        paint.typeface = null
        paint.color = color
        paint.alpha = alpha * Color.alpha(color) / 255

        if (stroke > 0f) {
            paint.style = Paint.Style.FILL_AND_STROKE
            paint.strokeWidth = stroke
            paint.strokeJoin = Paint.Join.ROUND
        } else {
            paint.style = Paint.Style.FILL
        }

        if (shadowRadius > 0f) {
            paint.setShadowLayer(shadowRadius, 0f, shadowDy, shadowColor)
        } else {
            paint.clearShadowLayer()
        }

        for (path in v.paths) {
            path.transform(tmpMatrix, vectorPath)
            c.drawPath(vectorPath, paint)
        }

        return true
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
        if (name in custom) {
            return drawCustom(c, name, cx, cy, box, color, alpha)
        }

        SfVectors.get(name)?.let {
            return drawVector(c, it, cx, cy, box, color, alpha, weight * box, 0f, 0f, 0)
        }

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
        if (name in custom) {
            return drawCustom(c, name, cx, cy, size * 0.95f, color, alpha)
        }

        // Iconos propios (XML): ocupan lo mismo que ocupaba el glifo de la
        // fuente, así no cambia el tamaño en ningún sitio del launcher
        SfVectors.get(name)?.let {
            return drawVector(
                c, it, cx, cy, glyphExtent(name, size), color, alpha,
                weight * size, shadowRadius, shadowDy, shadowColor
            )
        }

        val tf = typeface ?: return false
        val code = code(name) ?: return false

        val text = String(Character.toChars(code))

        paint.typeface = tf
        paint.textSize = size
        paint.color = color
        paint.alpha = alpha * Color.alpha(color) / 255

        // Los símbolos de contorno se engrosan solos; los ".fill" no, porque
        // el trazo extra tapa los detalles recortados (el "−" de minus.circle.fill)
        val w = if (weight > 0f || name.endsWith(".fill")) weight else AUTO_WEIGHT

        // weight: grosor extra del trazo, como fracción del tamaño
        // (0 = peso normal; ~0.07 = semibold; ~0.11 = bold)
        if (w > 0f) {
            paint.style = Paint.Style.FILL_AND_STROKE
            paint.strokeWidth = size * w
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

/**
 * Iconos vectoriales propios (convertidos de Launcher-Icons-XML).
 * Si un nombre está aquí, se usa en lugar del glifo de la fuente.
 * Solo admiten los comandos M, L, C y Z en mayúscula.
 */
internal object SfVectors {

    class Icon(val width: Float, val height: Float, vararg data: String) {
        val paths: List<Path> by lazy { data.map { parse(it) } }
    }

    // Nombres que el código usa y que son el mismo dibujo que otro
    private val aliases = mapOf(
        "mic.fill" to "microphone.fill",
        "arrow.up.right" to "arrow.up.forward",
        "arrow.up.right.square.fill" to "arrow.up.forward.app.fill"
    )

    fun get(name: String): Icon? = icons[aliases[name] ?: name]

    private val token = Regex("[MLCZ]|-?[0-9]*\\.?[0-9]+")

    private fun parse(data: String): Path {
        val t = token.findAll(data).map { it.value }.toList()
        val p = Path()
        var i = 0
        var cmd = "M"

        fun next(): Float = t[i++].toFloat()

        while (i < t.size) {
            if (t[i][0].isLetter()) cmd = t[i++]

            when (cmd) {
                "M" -> {
                    p.moveTo(next(), next())
                    cmd = "L"
                }
                "L" -> p.lineTo(next(), next())
                "C" -> p.cubicTo(next(), next(), next(), next(), next(), next())
                "Z" -> p.close()
            }
        }

        return p
    }

    private val icons: Map<String, Icon> = mapOf(
        "accessibility.fill" to Icon(
            25.8008f, 25.459f,
            "M25.4395 12.7246C25.4395 19.7266 19.7266 25.4395 12.7148 25.4395C5.71289 25.4395 0 19.7266 0 12.7246C0 5.71289 5.71289 0 12.7148 0C19.7266 0 25.4395 5.71289 25.4395 12.7246ZM18.4375 7.82227C17.1777 8.01758 14.5605 8.33008 12.7148 8.33008C10.8789 8.33008 8.24219 8.01758 6.98242 7.82227C6.875 7.80273 6.75781 7.77344 6.63086 7.77344C6.30859 7.77344 5.9668 8.04688 5.9668 8.51562C5.9668 8.86719 6.18164 9.16992 6.51367 9.24805C6.93359 9.36523 9.89258 9.7168 10.2637 9.78516C10.6348 9.85352 10.8594 10.166 10.8789 10.6152C10.8789 11.2891 10.8789 13.4473 10.7031 14.4336C10.5469 15.4102 9.41406 20.1074 9.36523 20.3027C9.22852 20.8008 9.52148 21.2695 10.0391 21.2695C10.3906 21.2695 10.6543 21.0547 10.7812 20.5762C11.0156 19.6289 11.8262 16.377 12.0996 15.5859C12.2559 15.0293 12.3926 14.8145 12.7148 14.8145C13.0273 14.8145 13.1641 15.0293 13.3496 15.5859C13.5742 16.3672 14.4141 19.6289 14.6387 20.5762C14.7656 21.0547 15.0293 21.2695 15.3809 21.2695C15.8984 21.2695 16.1816 20.8008 16.0547 20.3027C16.0156 20.1074 14.8633 15.4102 14.7168 14.4336C14.5605 13.4473 14.5605 11.2891 14.5605 10.6152C14.5605 10.166 14.7852 9.86328 15.1562 9.78516C15.5273 9.70703 18.4863 9.375 18.9062 9.24805C19.2383 9.16016 19.4531 8.86719 19.4531 8.51562C19.4531 8.04688 19.0918 7.77344 18.7891 7.77344C18.6621 7.77344 18.5449 7.80273 18.4375 7.82227ZM11.0254 5.79102C11.0254 6.70898 11.7773 7.4707 12.7148 7.4707C13.6426 7.4707 14.3945 6.70898 14.3945 5.79102C14.3945 4.84375 13.6426 4.0918 12.7148 4.0918C11.7773 4.0918 11.0254 4.84375 11.0254 5.79102Z"
        ),
        "airplane" to Icon(
            24.1541f, 20.0613f,
            "M24.1541 10.0258C24.1461 8.87441 22.581 7.97051 20.6561 7.97051L16.6484 7.97051C16.0998 7.97051 15.8982 7.87559 15.5707 7.50801L8.94668 0.351562C8.73633 0.117188 8.48242 0 8.18946 0L6.94591 0C6.69024 0 6.542 0.226367 6.67071 0.499805L10.09 7.96348L5.08516 8.52813L3.30001 5.32988C3.16954 5.08398 2.95118 4.97656 2.63419 4.97656L2.19845 4.97656C1.93575 4.97656 1.75919 5.15137 1.75919 5.41406L1.75919 14.6375C1.75919 14.8984 1.93575 15.067 2.19845 15.067L2.63419 15.067C2.95118 15.067 3.16954 14.9578 3.30001 14.7217L5.08516 11.5234L10.09 12.0863L6.67071 19.55C6.542 19.8154 6.69024 20.0516 6.94591 20.0516L8.18946 20.0516C8.48242 20.0516 8.73633 19.9264 8.94668 19.7L15.5707 12.5338C15.8982 12.1742 16.0998 12.081 16.6484 12.081L20.6561 12.081C22.581 12.081 24.1461 11.1691 24.1541 10.0258Z"
        ),
        "apps.iphone" to Icon(
            16.0254f, 26.2402f,
            "M0 22.998C0 24.9707 1.28906 26.2207 3.33008 26.2207L12.3242 26.2207C14.3652 26.2207 15.6641 24.9707 15.6641 22.998L15.6641 3.22266C15.6641 1.25 14.3652 0 12.3242 0L3.33008 0C1.28906 0 0 1.25 0 3.22266ZM1.72852 22.7441L1.72852 3.47656C1.72852 2.33398 2.35352 1.72852 3.54492 1.72852L12.1191 1.72852C13.3008 1.72852 13.9258 2.33398 13.9258 3.47656L13.9258 22.7441C13.9258 23.8867 13.3008 24.4922 12.1191 24.4922L3.54492 24.4922C2.35352 24.4922 1.72852 23.8867 1.72852 22.7441Z",
            "M4.04297 22.6953L5.20508 22.6953C5.48828 22.6953 5.69336 22.5098 5.69336 22.2363L5.69336 21.0352C5.69336 20.7715 5.48828 20.5859 5.20508 20.5859L4.04297 20.5859C3.76953 20.5859 3.58398 20.7715 3.58398 21.0352L3.58398 22.2363C3.58398 22.5098 3.76953 22.6953 4.04297 22.6953ZM7.22656 22.6953L8.39844 22.6953C8.68164 22.6953 8.87695 22.5098 8.87695 22.2363L8.87695 21.0352C8.87695 20.7715 8.68164 20.5859 8.39844 20.5859L7.22656 20.5859C6.95312 20.5859 6.76758 20.7715 6.76758 21.0352L6.76758 22.2363C6.76758 22.5098 6.95312 22.6953 7.22656 22.6953ZM10.4102 22.6953L11.582 22.6953C11.8652 22.6953 12.0703 22.5098 12.0703 22.2363L12.0703 21.0352C12.0703 20.7715 11.8652 20.5859 11.582 20.5859L10.4102 20.5859C10.1465 20.5859 9.96094 20.7715 9.96094 21.0352L9.96094 22.2363C9.96094 22.5098 10.1465 22.6953 10.4102 22.6953ZM4.04297 12.5488L5.20508 12.5488C5.48828 12.5488 5.69336 12.3633 5.69336 12.0801L5.69336 10.8887C5.69336 10.6152 5.48828 10.4297 5.20508 10.4297L4.04297 10.4297C3.76953 10.4297 3.58398 10.6152 3.58398 10.8887L3.58398 12.0801C3.58398 12.3633 3.76953 12.5488 4.04297 12.5488ZM7.22656 12.5488L8.39844 12.5488C8.68164 12.5488 8.87695 12.3633 8.87695 12.0801L8.87695 10.8887C8.87695 10.6152 8.68164 10.4297 8.39844 10.4297L7.22656 10.4297C6.95312 10.4297 6.76758 10.6152 6.76758 10.8887L6.76758 12.0801C6.76758 12.3633 6.95312 12.5488 7.22656 12.5488ZM4.04297 9.16016L5.20508 9.16016C5.48828 9.16016 5.69336 8.97461 5.69336 8.71094L5.69336 7.50977C5.69336 7.23633 5.48828 7.05078 5.20508 7.05078L4.04297 7.05078C3.76953 7.05078 3.58398 7.23633 3.58398 7.50977L3.58398 8.71094C3.58398 8.97461 3.76953 9.16016 4.04297 9.16016ZM7.22656 9.16016L8.39844 9.16016C8.68164 9.16016 8.87695 8.97461 8.87695 8.71094L8.87695 7.50977C8.87695 7.23633 8.68164 7.05078 8.39844 7.05078L7.22656 7.05078C6.95312 7.05078 6.76758 7.23633 6.76758 7.50977L6.76758 8.71094C6.76758 8.97461 6.95312 9.16016 7.22656 9.16016ZM10.4102 9.16016L11.582 9.16016C11.8652 9.16016 12.0703 8.97461 12.0703 8.71094L12.0703 7.50977C12.0703 7.23633 11.8652 7.05078 11.582 7.05078L10.4102 7.05078C10.1465 7.05078 9.96094 7.23633 9.96094 7.50977L9.96094 8.71094C9.96094 8.97461 10.1465 9.16016 10.4102 9.16016ZM4.04297 5.78125L5.20508 5.78125C5.48828 5.78125 5.69336 5.5957 5.69336 5.33203L5.69336 4.13086C5.69336 3.86719 5.48828 3.67188 5.20508 3.67188L4.04297 3.67188C3.76953 3.67188 3.58398 3.86719 3.58398 4.13086L3.58398 5.33203C3.58398 5.5957 3.76953 5.78125 4.04297 5.78125ZM7.22656 5.78125L8.39844 5.78125C8.68164 5.78125 8.87695 5.5957 8.87695 5.33203L8.87695 4.13086C8.87695 3.86719 8.68164 3.67188 8.39844 3.67188L7.22656 3.67188C6.95312 3.67188 6.76758 3.86719 6.76758 4.13086L6.76758 5.33203C6.76758 5.5957 6.95312 5.78125 7.22656 5.78125ZM10.4102 5.78125L11.582 5.78125C11.8652 5.78125 12.0703 5.5957 12.0703 5.33203L12.0703 4.13086C12.0703 3.86719 11.8652 3.67188 11.582 3.67188L10.4102 3.67188C10.1465 3.67188 9.96094 3.86719 9.96094 4.13086L9.96094 5.33203C9.96094 5.5957 10.1465 5.78125 10.4102 5.78125Z"
        ),
        "arrow.up.forward" to Icon(
            15.0935f, 14.716f,
            "M0.339226 14.3914C0.772622 14.815 1.37789 14.8398 1.85093 14.3721L11.3482 4.88455L13.3316 2.73963C13.7533 2.30037 13.7287 1.75194 13.3554 1.38319C12.9804 1.00116 12.417 0.959757 11.9805 1.38846L9.83377 3.37011L0.346257 12.8691C-0.13909 13.358-0.0888959 13.9686 0.339226 14.3914ZM12.606 7.33652L12.606 10.9805C12.606 11.5705 13.0812 12.0695 13.6599 12.0695C14.2341 12.0695 14.7296 11.5892 14.7296 10.9502L14.7234 1.15332C14.7234 0.472656 14.2732 0.0144564 13.5828 0.0144564L3.77614 0.0144564C3.12556 0.0144564 2.66482 0.501953 2.66482 1.07441C2.66482 1.64511 3.1656 2.11405 3.74586 2.11405L7.2234 2.11405L12.8404 1.91171Z"
        ),
        "arrow.up.forward.app.fill" to Icon(
            18.573f, 18.2195f,
            "M16.8109 1.39277C17.7262 2.29824 18.2117 3.64141 18.2117 5.35039L18.2117 12.8621C18.2117 14.5693 17.7262 15.9143 16.8109 16.818C15.9232 17.7092 14.5801 18.2107 12.8631 18.2107L5.34238 18.2107C3.6334 18.2107 2.28848 17.7172 1.39277 16.818C0.477539 15.9143 0 14.5693 0 12.8621L0 5.35039C0 3.64141 0.485547 2.29824 1.39277 1.39277C2.28047 0.50332 3.6334 0 5.34238 0L12.8631 0C14.5801 0 15.9152 0.495312 16.8109 1.39277ZM7.33164 5.09688C6.78379 5.09688 6.42032 5.425 6.42032 5.92949C6.42032 6.44023 6.78828 6.76835 7.34238 6.76835L9.0375 6.76835L10.474 6.57806L8.93047 7.98906L5.38398 11.5258C5.20762 11.7021 5.0959 11.9477 5.0959 12.1834C5.0959 12.725 5.46621 13.0777 5.98749 13.0777C6.26503 13.0777 6.48925 12.9793 6.67792 12.7924L10.2076 9.26444L11.5966 7.73496L11.4256 9.23827L11.4256 10.8437C11.4256 11.3978 11.76 11.7578 12.2725 11.7578C12.7752 11.7578 13.1016 11.3756 13.1016 10.8312L13.1016 6.11152C13.1016 5.41211 12.7125 5.09688 12.0754 5.09688Z"
        ),
        "baseball.fill" to Icon(
            20.5381f, 20.1848f,
            "M0 10.0893C0 14.7355 3.14258 18.6992 7.54687 19.8414C7.86191 19.0088 8.06601 18.1113 8.13164 17.2121L7.78125 17.1961C7.50273 17.1881 7.26426 16.9619 7.26426 16.6676C7.27226 16.382 7.50371 16.1471 7.79726 16.1551L8.14941 16.1711C8.13789 15.6894 8.08457 15.2158 7.99394 14.7342L7.64003 14.8258C7.35976 14.8861 7.08047 14.7299 7.00156 14.4453C6.93242 14.1713 7.1 13.8857 7.37402 13.8148L7.72793 13.7215C7.58398 13.2559 7.40449 12.792 7.17168 12.3441L6.90039 12.4918C6.63437 12.6248 6.35234 12.5256 6.21308 12.2851C6.04902 12.0457 6.12715 11.7088 6.37988 11.5695L6.64492 11.4299C6.35527 10.9883 6.03183 10.5777 5.67461 10.2072L5.48339 10.4144C5.2705 10.6176 4.96992 10.6025 4.75527 10.3959C4.5584 10.2105 4.52207 9.88242 4.73496 9.67753L4.92617 9.47831C4.58847 9.17968 4.225 8.92909 3.84726 8.68827L3.65878 9.05195C3.50449 9.31972 3.21543 9.38984 2.96445 9.25058C2.70371 9.11933 2.6168 8.80273 2.75957 8.53496L2.94453 8.17929C2.13945 7.78515 1.25801 7.51171 0.382813 7.37402C0.129688 8.24062 0 9.14628 0 10.0893ZM10.0875 20.175C14.2836 20.175 17.94 17.5775 19.433 13.8775C18.4629 13.7035 17.5203 13.3928 16.6398 12.9721L16.4363 13.3453C16.2935 13.5998 15.9682 13.685 15.7269 13.5502C15.484 13.4074 15.3855 13.0873 15.5398 12.8346L15.7336 12.4826C15.2281 12.1762 14.7484 11.8404 14.2963 11.4531L14.0172 11.7322C13.8115 11.9459 13.4914 11.9273 13.298 11.7322C13.0764 11.5266 13.0834 11.2082 13.2803 11.0131L13.5576 10.7277C13.1445 10.2996 12.775 9.81816 12.433 9.29316L12.0225 9.52597C11.7715 9.67851 11.4531 9.57382 11.3344 9.34062C11.1934 9.08437 11.2723 8.78554 11.5135 8.63476L11.9143 8.40195C11.6211 7.83261 11.3893 7.24902 11.217 6.6539L10.7256 6.77206C10.433 6.85273 10.1625 6.68613 10.1164 6.41113C10.0277 6.13711 10.1643 5.84804 10.4596 5.7709L10.974 5.64121C10.8656 5.10195 10.8105 4.54316 10.799 3.99238L10.4035 3.97636C10.1012 3.97636 9.88476 3.74765 9.90254 3.46914C9.90254 3.17031 10.126 2.9291 10.4213 2.9291L10.8168 2.94511C10.9064 1.96875 11.0945 1.00039 11.4434 0.092383C10.9914 0.035547 10.5412 0 10.0875 0C4.98319 0 1.76347 3.6213 0.747265 6.28418C1.70762 6.4582 2.63691 6.73515 3.50761 7.17187L3.69961 6.82793C3.83711 6.57871 4.15273 6.49629 4.4205 6.6541C4.67148 6.77734 4.75038 7.08417 4.60585 7.34042L4.42187 7.67285C4.88652 7.958 5.33515 8.27246 5.75625 8.63672L6.1205 8.26621C6.32187 8.06308 6.64374 8.07558 6.85742 8.2955C7.04452 8.49062 7.08261 8.78945 6.85742 9.01464L6.5082 9.36386C6.94257 9.81953 7.33788 10.3027 7.68164 10.8393L8.09394 10.618C8.34316 10.4805 8.65351 10.5613 8.7998 10.8131C8.94081 11.0508 8.8787 11.3646 8.60468 11.5189L8.20214 11.7437C8.48554 12.2883 8.70761 12.8506 8.88613 13.4164L9.25859 13.3195C9.54335 13.2424 9.8164 13.3994 9.89882 13.6937C9.97421 13.9713 9.80663 14.2516 9.53261 14.3305L9.14062 14.4371C9.25077 15.0172 9.30761 15.599 9.32089 16.1791L9.74218 16.1951C10.0277 16.2031 10.2627 16.4381 10.2547 16.7156C10.2547 17.0012 10.0197 17.2441 9.72617 17.2361L9.28984 17.2201C9.21796 18.1982 9.0121 19.1551 8.66953 20.0728C9.12499 20.1412 9.60624 20.175 10.0875 20.175ZM20.1767 10.0893C20.1767 5.40839 16.9488 1.39492 12.558 0.307811C12.2492 1.1582 12.0389 2.06191 11.975 2.96289L12.3644 2.9789C12.6535 2.98691 12.885 3.23515 12.8734 3.51718C12.8734 3.81425 12.65 4.02441 12.3582 4.0164L11.967 4.00038C11.9803 4.44296 12.0238 4.89531 12.1127 5.33613L12.3785 5.27656C12.6588 5.20996 12.9027 5.38457 12.9728 5.65605C13.0402 5.91953 12.9178 6.19355 12.6357 6.27949L12.3654 6.34081C12.5209 6.83574 12.7101 7.3209 12.9527 7.7998L13.2293 7.64863C13.4785 7.50488 13.7853 7.60957 13.9166 7.85254C14.0576 8.13007 13.9805 8.4121 13.74 8.5496L13.4617 8.70253C13.7478 9.1291 14.0535 9.52539 14.3832 9.88613L14.6535 9.61582C14.8707 9.39062 15.1971 9.4207 15.3904 9.60781C15.5918 9.79765 15.6271 10.1391 15.4019 10.3643L15.1396 10.6266C15.5066 10.9465 15.8914 11.2309 16.3082 11.477L16.4852 11.1311C16.6164 10.8846 16.9285 10.7914 17.1812 10.9279C17.4357 11.0805 17.5422 11.3891 17.3879 11.6498L17.2109 11.9859C18.0258 12.3766 18.9027 12.6402 19.8037 12.7734C20.0453 11.9148 20.1767 11.0189 20.1767 10.0893Z"
        ),
        "basketball.fill" to Icon(
            20.5381f, 20.1687f,
            "M0.0150388 10.1205C0.891991 8.8914 1.99355 7.76249 3.20683 6.83241C3.19883 6.78105 3.19883 6.71992 3.19082 6.66054C3.15879 5.96523 2.73144 4.61894 1.7625 4.42968C0.703321 5.97421 0.0578129 7.81972 0 9.80195C0 9.91523 0.00175774 10.0187 0.0150388 10.1205ZM4.34999 6.0289C4.63613 5.8414 4.93378 5.66542 5.22968 5.50195C5.02636 3.75722 5.07812 2.29355 5.4582 1.13848C4.33203 1.72969 3.33632 2.51875 2.49765 3.46309C3.53925 3.71621 4.13359 4.99433 4.34999 6.0289ZM6.37558 4.92988C6.82421 4.72285 7.28886 4.5416 7.76152 4.38613C7.74023 4.18281 7.72246 3.98749 7.72246 3.78066C7.72246 2.18476 8.58515 0.817382 10.0115 0.00527322C9.9203 0.00351548 9.84335 0.00175774 9.75214 0.00175774C8.71464 0.0337893 7.70292 0.23379 6.7703 0.577737C6.40116 1.5998 6.19355 2.98125 6.37558 4.92988ZM8.98456 4.02421C10.1824 3.72226 11.4389 3.56328 12.7406 3.56328C14.7758 3.56328 16.8047 3.97675 18.5951 4.72753C17.1967 2.51992 14.9709 0.879683 12.3635 0.267576C10.1957 0.861521 8.90038 2.13202 8.96679 3.78066C8.96854 3.87031 8.97655 3.95214 8.98456 4.02421ZM3.15566 8.49139C2.03965 9.50858 1.01758 10.7105 0.215817 12.0463C0.647651 14.2324 1.81757 16.1869 3.45019 17.6344C2.20527 14.889 2.9793 11.4584 3.15566 8.49139ZM4.45214 7.44433C4.44277 11.8791 2.49081 16.6729 6.74746 19.5506C7.78261 19.9467 8.91464 20.1687 10.0875 20.1687C10.6519 20.1687 11.2049 20.1262 11.74 20.0348C8.01132 15.5051 6.11699 10.615 5.42831 6.80839C5.09433 7.00468 4.77011 7.21073 4.45214 7.44433ZM8.11171 5.56483C7.57616 5.7496 7.04765 5.96366 6.5414 6.21152C7.15643 9.90194 9.05077 14.9898 13.0873 19.6996C15.1635 19.0508 16.9652 17.7295 18.2287 15.9881C17.9768 11.0586 9.93651 9.64413 8.11171 5.56483ZM19.1832 14.4047C19.8189 13.0846 20.1767 11.626 20.1767 10.0812C20.1767 8.83222 19.9394 7.62675 19.4941 6.53592C17.3648 5.38163 15.1672 4.81112 12.7406 4.81112C11.5674 4.81112 10.4314 4.94706 9.34882 5.20917C10.9859 8.33417 17.7449 9.79355 19.1832 14.4047Z"
        ),
        "chart.bar.fill" to Icon(
            25.6494f, 18.4891f,
            "M20.2683 18.383L23.0484 18.383C24.5051 18.383 25.2881 17.6312 25.2881 16.2447L25.2881 2.14628C25.2881 0.759761 24.5051 0 23.0484 0L20.2683 0C18.8277 0 18.0447 0.759761 18.0447 2.14804L18.0447 16.2447C18.0447 17.6312 18.8277 18.383 20.2683 18.383Z",
            "M11.25 18.383L14.0301 18.383C15.4885 18.383 16.2635 17.6312 16.2635 16.2447L16.2635 4.99433C16.2635 3.60781 15.4885 2.84805 14.0301 2.84805L11.25 2.84805C9.80135 2.84805 9.01835 3.60781 9.01835 4.99784L9.01835 16.2447C9.01835 17.6312 9.80135 18.383 11.25 18.383Z",
            "M2.23163 18.383L5.00371 18.383C6.4621 18.383 7.24511 17.6312 7.24511 16.2447L7.24511 7.84667C7.24511 6.46015 6.4621 5.70039 5.00371 5.70039L2.23163 5.70039C0.783004 5.70039 0 6.46015 0 7.85019L0 16.2447C0 17.6312 0.783004 18.383 2.23163 18.383Z"
        ),
        "checkmark" to Icon(
            17.6199f, 17.4086f,
            "M6.60448 17.4086C7.11229 17.4086 7.51287 17.1967 7.79119 16.7721L16.9705 2.46229C17.1762 2.14042 17.2586 1.87109 17.2586 1.60605C17.2586 0.933592 16.7857 0.469534 16.1062 0.469534C15.6242 0.469534 15.3443 0.631642 15.052 1.09062L6.56542 14.5731L2.19217 8.95C1.9076 8.57305 1.60897 8.41524 1.1871 8.41524C0.489839 8.41524 0 8.90332 0 9.57754C0 9.86718 0.108203 10.1598 0.351755 10.4557L5.41133 16.7859C5.74824 17.2072 6.11249 17.4086 6.60448 17.4086Z"
        ),
        "checkmark.rectangle.stack.fill" to Icon(
            24.1775f, 25.2707f,
            "M18.0952 2.88261L5.72099 2.88261C5.75663 2.04585 6.28265 1.56055 7.15234 1.56055L16.6639 1.56055C17.5336 1.56055 18.0596 2.04585 18.0952 2.88261Z",
            "M20.07 5.78717C19.7399 5.73352 19.3903 5.70644 19.0228 5.70644L4.79335 5.70644C4.42595 5.70644 4.07642 5.73351 3.74638 5.78715C3.85387 4.80443 4.52056 4.24765 5.59745 4.24765L18.2268 4.24765C19.3037 4.24765 19.9637 4.80444 20.07 5.78717Z",
            "M22.2264 10.4678L22.2264 20.5111C22.2264 22.5949 21.1307 23.6826 19.0228 23.6826L4.79335 23.6826C2.68379 23.6826 1.58984 22.5949 1.58984 20.5111L1.58984 10.4678C1.58984 8.38221 2.68379 7.29628 4.79335 7.29628L19.0228 7.29628C21.1307 7.29628 22.2264 8.38221 22.2264 10.4678ZM14.8279 11.6455L10.7916 18.1109L8.90937 15.7193C8.65644 15.3988 8.41601 15.2853 8.11445 15.2853C7.61875 15.2853 7.22422 15.6889 7.22422 16.1961C7.22422 16.4355 7.31386 16.6689 7.48672 16.8924L9.87363 19.8017C10.1531 20.1558 10.4467 20.3074 10.8236 20.3074C11.1891 20.3074 11.5057 20.1301 11.7203 19.7965L16.2988 12.6691C16.4336 12.4545 16.5535 12.214 16.5535 11.9806C16.5535 11.4769 16.1039 11.1348 15.6162 11.1348C15.3104 11.1348 15.0336 11.3041 14.8279 11.6455Z"
        ),
        "chevron.left" to Icon(
            12.8601f, 17.2969f,
            "M0 8.64355C0 8.97382 0.117772 9.2537 0.382417 9.51483L7.99649 16.9601C8.20996 17.1816 8.47578 17.2889 8.79121 17.2889C9.42909 17.2889 9.93397 16.7937 9.93397 16.1611C9.93397 15.8422 9.79842 15.5623 9.58241 15.3418L2.7156 8.64179L9.58241 1.9453C9.80018 1.72303 9.93397 1.4369 9.93397 1.12772C9.93397 0.493355 9.42909 0 8.79121 0C8.47402 0 8.20996 0.107226 7.99649 0.3207L0.382417 7.77227C0.11953 8.02539 0.00175774 8.31152 0 8.64355Z"
        ),
        "faceid" to Icon(
            24.6777f, 24.3457f,
            "M0.869141 7.85156C1.42578 7.85156 1.72852 7.5293 1.72852 6.97266L1.72852 3.88672C1.72852 2.48047 2.4707 1.75781 3.83789 1.75781L6.98242 1.75781C7.53906 1.75781 7.86133 1.44531 7.86133 0.898438C7.86133 0.341797 7.53906 0.0292969 6.98242 0.0292969L3.79883 0.0292969C1.2793 0.0292969 0 1.28906 0 3.78906L0 6.97266C0 7.5293 0.3125 7.85156 0.869141 7.85156ZM23.4473 7.85156C24.0137 7.85156 24.3164 7.5293 24.3164 6.97266L24.3164 3.78906C24.3164 1.30859 23.0469 0.0292969 20.5176 0.0292969L17.334 0.0292969C16.7773 0.0292969 16.4551 0.341797 16.4551 0.898438C16.4551 1.44531 16.7773 1.75781 17.334 1.75781L20.4785 1.75781C21.8164 1.75781 22.5879 2.48047 22.5879 3.88672L22.5879 6.97266C22.5879 7.5293 22.9004 7.85156 23.4473 7.85156ZM3.79883 24.3457L6.98242 24.3457C7.53906 24.3457 7.86133 24.0332 7.86133 23.4766C7.86133 22.9297 7.53906 22.6172 6.98242 22.6172L3.83789 22.6172C2.4707 22.6172 1.72852 21.8945 1.72852 20.4883L1.72852 17.4023C1.72852 16.8457 1.41602 16.5234 0.869141 16.5234C0.302734 16.5234 0 16.8457 0 17.4023L0 20.5859C0 23.0859 1.2793 24.3457 3.79883 24.3457ZM17.334 24.3457L20.5176 24.3457C23.0469 24.3457 24.3164 23.0664 24.3164 20.5859L24.3164 17.4023C24.3164 16.8457 24.0039 16.5234 23.4473 16.5234C22.8906 16.5234 22.5879 16.8457 22.5879 17.4023L22.5879 20.4883C22.5879 21.8945 21.8164 22.6172 20.4785 22.6172L17.334 22.6172C16.7773 22.6172 16.4551 22.9297 16.4551 23.4766C16.4551 24.0332 16.7773 24.3457 17.334 24.3457Z",
            "M7.43164 11.25C7.91016 11.25 8.26172 10.8984 8.26172 10.4102L8.26172 8.54492C8.26172 8.06641 7.91016 7.71484 7.43164 7.71484C6.95312 7.71484 6.60156 8.06641 6.60156 8.54492L6.60156 10.4102C6.60156 10.8984 6.95312 11.25 7.43164 11.25ZM11.1328 14.1992C11.1621 14.1992 11.2012 14.1992 11.25 14.1992C12.4512 14.1992 13.0957 13.5547 13.0957 12.3438L13.0957 8.4082C13.0957 7.98828 12.8027 7.69531 12.3828 7.69531C11.9629 7.69531 11.6699 7.98828 11.6699 8.4082L11.6699 12.4609C11.6699 12.6465 11.543 12.7539 11.377 12.7539L10.9473 12.7539C10.5469 12.7539 10.2441 13.0469 10.2441 13.4473C10.2441 13.9258 10.5664 14.1992 11.1328 14.1992ZM16.8164 11.25C17.2852 11.25 17.6367 10.8984 17.6367 10.4102L17.6367 8.54492C17.6367 8.06641 17.2852 7.71484 16.8164 7.71484C16.3281 7.71484 15.9766 8.06641 15.9766 8.54492L15.9766 10.4102C15.9766 10.8984 16.3281 11.25 16.8164 11.25ZM12.0703 18.3301C13.5449 18.3301 15.0488 17.6953 16.123 16.6211C16.25 16.4941 16.3281 16.3086 16.3281 16.0742C16.3281 15.6641 16.0156 15.3809 15.625 15.3809C15.4102 15.3809 15.2539 15.4492 15.0293 15.6836C14.3262 16.4062 13.2031 16.9141 12.0703 16.9141C10.9766 16.9141 9.85352 16.4258 9.11133 15.6836C8.92578 15.498 8.76953 15.3809 8.50586 15.3809C8.10547 15.3809 7.79297 15.6641 7.79297 16.0742C7.79297 16.2793 7.88086 16.4551 8.01758 16.6113C9.0332 17.7344 10.5762 18.3301 12.0703 18.3301Z"
        ),
        "info.circle" to Icon(
            20.5381f, 20.1848f,
            "M10.0875 20.175C15.6576 20.175 20.1767 15.6559 20.1767 10.0875C20.1767 4.51914 15.6576 0 10.0875 0C4.51914 0 0 4.51914 0 10.0875C0 15.6559 4.51914 20.175 10.0875 20.175ZM10.0875 18.1879C5.60839 18.1879 1.9871 14.5666 1.9871 10.0875C1.9871 5.60839 5.60839 1.9871 10.0875 1.9871C14.5666 1.9871 18.1897 5.60839 18.1897 10.0875C18.1897 14.5666 14.5666 18.1879 10.0875 18.1879Z",
            "M8.38027 15.4613L12.3109 15.4613C12.743 15.4613 13.0818 15.1473 13.0818 14.71C13.0818 14.2975 12.743 13.9701 12.3109 13.9701L11.223 13.9701L11.223 9.35624C11.223 8.77968 10.9348 8.39823 10.391 8.39823L8.55156 8.39823C8.11777 8.39823 7.78066 8.72733 7.78066 9.13983C7.78066 9.57714 8.11777 9.8912 8.55156 9.8912L9.53847 9.8912L9.53847 13.9701L8.38027 13.9701C7.94824 13.9701 7.60937 14.2975 7.60937 14.71C7.60937 15.1473 7.94824 15.4613 8.38027 15.4613ZM10.026 6.88788C10.7635 6.88788 11.3447 6.29686 11.3447 5.56464C11.3447 4.82362 10.7635 4.23612 10.026 4.23612C9.30175 4.23612 8.70898 4.82362 8.70898 5.56464C8.70898 6.29686 9.30175 6.88788 10.026 6.88788Z"
        ),
        "magnifyingglass" to Icon(
            19.642f, 19.4609f,
            "M0 7.94765C0 12.3342 3.56465 15.8971 7.94941 15.8971C9.58007 15.8971 11.0766 15.3959 12.3242 14.55L16.8108 19.0445C17.0916 19.3254 17.4637 19.4592 17.8553 19.4592C18.6863 19.4592 19.2807 18.8311 19.2807 18.0098C19.2807 17.6234 19.1389 17.2629 18.8705 16.9945L14.4185 12.5168C15.3506 11.2346 15.8988 9.6582 15.8988 7.94765C15.8988 3.56289 12.3342 0 7.94941 0C3.56465 0 0 3.56289 0 7.94765ZM2.03026 7.94765C2.03026 4.68475 4.683 2.03026 7.94765 2.03026C11.2158 2.03026 13.8668 4.68475 13.8668 7.94765C13.8668 11.2123 11.2158 13.8668 7.94765 13.8668C4.683 13.8668 2.03026 11.2123 2.03026 7.94765Z"
        ),
        "microphone.fill" to Icon(
            15.1955f, 22.6094f,
            "M7.42108 13.8637C9.39608 13.8637 10.84 12.3787 10.84 10.2195L10.84 3.64589C10.84 1.48047 9.39608 0 7.42108 0C5.43631 0 3.9871 1.47871 3.9871 3.64414L3.9871 10.2195C3.9871 12.3787 5.43631 13.8637 7.42108 13.8637ZM7.42108 17.6117C11.7595 17.6117 14.8341 14.7476 14.8341 10.4373L14.8341 8.50233C14.8341 7.99726 14.4275 7.60468 13.9189 7.60468C13.4121 7.60468 12.9939 7.99726 12.9939 8.50233L12.9939 10.3717C12.9939 13.7 10.7486 15.8877 7.42108 15.8877C4.08553 15.8877 1.84022 13.7 1.84022 10.3717L1.84022 8.50233C1.84022 7.99726 1.43007 7.60468 0.913469 7.60468C0.404879 7.60468 0 7.99726 0 8.50233L0 10.4373C0 14.7476 3.07284 17.6117 7.42108 17.6117ZM2.93807 21.4054L11.8943 21.4054C12.4011 21.4054 12.8228 21.0006 12.8228 20.499C12.8228 19.9922 12.4011 19.5828 11.8943 19.5828L2.93807 19.5828C2.433 19.5828 2.01132 19.9922 2.01132 20.499C2.01132 21.0006 2.433 21.4054 2.93807 21.4054ZM7.42283 20.99C7.91736 20.99 8.30994 20.5789 8.30994 20.0826L8.30994 17.132C8.30994 16.6357 7.91736 16.2246 7.42283 16.2246C6.92831 16.2246 6.52421 16.6357 6.52421 17.132L6.52421 20.0826C6.52421 20.5789 6.92831 20.99 7.42283 20.99Z"
        ),
        "minus.circle" to Icon(
            20.5381f, 20.1848f,
            "M10.0875 20.175C15.6576 20.175 20.1767 15.6559 20.1767 10.0875C20.1767 4.51914 15.6576 0 10.0875 0C4.51914 0 0 4.51914 0 10.0875C0 15.6559 4.51914 20.175 10.0875 20.175ZM10.0875 18.1879C5.60839 18.1879 1.9871 14.5666 1.9871 10.0875C1.9871 5.60839 5.60839 1.9871 10.0875 1.9871C14.5666 1.9871 18.1897 5.60839 18.1897 10.0875C18.1897 14.5666 14.5666 18.1879 10.0875 18.1879Z",
            "M6.3744 11.0142L13.7943 11.0142C14.3781 11.0142 14.7826 10.6703 14.7826 10.107C14.7826 9.53574 14.3941 9.18379 13.7943 9.18379L6.3744 9.18379C5.7746 9.18379 5.37636 9.53574 5.37636 10.107C5.37636 10.6703 5.79062 11.0142 6.3744 11.0142Z"
        ),
        "music.microphone" to Icon(
            20.0915f, 20.8258f,
            "M10.1128 20.1187C10.6619 20.1187 11.0947 19.6877 11.0964 19.1449L11.1087 11.9973L13.9917 9.32831C15.1261 9.4537 16.305 8.98241 17.3128 7.96581L11.7589 2.40566C10.7361 3.41347 10.2888 4.57812 10.4222 5.7205L1.35425 15.466C0.962067 15.8875 0.921051 16.4424 1.3941 16.9559L0.103669 18.6041C-0.0451579 18.799-0.0408616 19.0746 0.163044 19.2803L0.448004 19.5715C0.645659 19.7709 0.923001 19.7894 1.13745 19.6193L2.77866 18.3226C3.27788 18.7974 3.83725 18.7529 4.25073 18.3625L9.1275 13.8455L9.1275 19.1449C9.1275 19.6877 9.56206 20.1187 10.1128 20.1187ZM2.54643 16.3055L11.0314 7.35468C11.1904 7.6203 11.3787 7.86815 11.6087 8.11425C11.8326 8.34608 12.0902 8.55839 12.33 8.71288L3.43081 17.1881ZM12.8093 1.34902L18.3695 6.91093C20.1058 5.20468 20.2111 2.93203 18.4956 1.22285C16.7865-0.468553 14.5316-0.385547 12.8093 1.34902Z"
        ),
        "paintbrush.fill" to Icon(
            21.2159f, 23.5236f,
            "M1.19339 22.229C2.75726 23.8061 4.79495 23.8239 6.34104 22.2778C7.49827 21.1206 8.62171 18.5569 9.48753 17.1889L11.7612 19.4723C12.5313 20.2505 13.4717 20.254 14.201 19.5034L15.0303 18.6741C15.7889 17.904 15.7756 17.0204 14.9992 16.244L7.1846 8.42313C6.39847 7.64852 5.50512 7.63172 4.74477 8.39207L3.91898 9.21786C3.1684 9.96844 3.17016 10.8848 3.94652 11.6595L6.22192 13.9331C4.86547 14.7989 2.30804 15.9223 1.14457 17.0778C-0.395276 18.6257-0.383752 20.6714 1.19339 22.229ZM3.85882 20.8505C3.20609 20.8505 2.67952 20.3177 2.67952 19.6712C2.67952 19.0264 3.20609 18.5016 3.85882 18.5016C4.50531 18.5016 5.02835 19.0264 5.02835 19.6712C5.02835 20.3177 4.50531 20.8505 3.85882 20.8505ZM16.2457 15.8229L20.026 12.0444C21.1522 10.92 21.1211 9.57118 19.9754 8.40243L19.4264 7.84188C18.4125 9.14618 15.5227 10.6979 14.9731 10.1483C14.8852 10.0604 14.8719 9.88641 14.9989 9.75145C16.17 8.58387 16.9608 7.41747 17.1383 5.56356L12.1205 0.539538C11.1225-0.460264 9.44086-0.0749157 8.96976 1.73211C8.32816 4.23036 7.77679 5.70477 7.24867 6.83387Z"
        ),
        "pencil" to Icon(
            16.6027f, 16.207f,
            "M2.8576 15.2794L13.8301 4.31149L11.9558 2.42927L0.975382 13.3972L0.0247971 15.691C-0.0904366 15.9834 0.21796 16.2955 0.496278 16.1837ZM14.765 3.39255L15.8216 2.35369C16.3461 1.82927 16.3754 1.24822 15.8945 0.765604L15.5132 0.382598C15.0404-0.0920096 14.4558-0.0494316 13.9297 0.465216L12.8748 1.51033Z"
        ),
        "person.crop.circle.fill" to Icon(
            20.5381f, 20.1848f,
            "M20.1767 10.0875C20.1767 15.6478 15.6576 20.175 10.0875 20.175C4.52715 20.175 0 15.6478 0 10.0875C0 4.51914 4.52715 0 10.0875 0C15.6576 0 20.1767 4.51914 20.1767 10.0875ZM4.10273 16.0297C5.57402 17.618 7.89765 18.5184 10.0795 18.5184C12.2693 18.5184 14.585 17.618 16.066 16.0297C14.9418 14.3271 12.6924 13.3789 10.0795 13.3789C7.44706 13.3789 5.21542 14.3467 4.10273 16.0297ZM6.68418 7.96855C6.68418 10.0787 8.17285 11.6764 10.0795 11.6924C11.9959 11.7084 13.4766 10.0787 13.4766 7.96855C13.4766 5.98008 11.9809 4.31133 10.0795 4.31133C8.18789 4.31133 6.67441 5.98008 6.68418 7.96855Z"
        ),
        "person.crop.square" to Icon(
            18.5894f, 18.2316f,
            "M3.20351 18.2281L15.0246 18.2281C17.1404 18.2281 18.2281 17.1502 18.2281 15.0646L18.2281 3.17148C18.2281 1.08769 17.1404 0 15.0246 0L3.20351 0C1.0957 0 0 1.08769 0 3.17148L0 15.0646C0 17.1502 1.0957 18.2281 3.20351 18.2281ZM3.31444 16.3148C2.40643 16.3148 1.91327 15.8465 1.91327 14.8977L1.91327 3.34023C1.91327 2.39139 2.40643 1.91503 3.31444 1.91503L14.9137 1.91503C15.8137 1.91503 16.3148 2.39139 16.3148 3.34023L16.3148 14.8977C16.3148 15.8465 15.8137 16.3148 14.9137 16.3148ZM2.57596 16.9395L15.6717 16.9395C15.0586 14.3131 12.3891 12.4299 9.12695 12.4299C5.85858 12.4299 3.18729 14.3131 2.57596 16.9395ZM9.11894 10.8553C10.9877 10.873 12.45 9.27948 12.45 7.20897C12.45 5.2619 10.9807 3.63554 9.11894 3.63554C7.25722 3.63554 5.78164 5.2619 5.78964 7.20897C5.79765 9.27948 7.25019 10.8392 9.11894 10.8553Z"
        ),
        "plus.circle.fill" to Icon(
            20.5381f, 20.1848f,
            "M20.1767 10.0875C20.1767 15.6478 15.6576 20.175 10.0875 20.175C4.52715 20.175 0 15.6478 0 10.0875C0 4.51914 4.52715 0 10.0875 0C15.6576 0 20.1767 4.51914 20.1767 10.0875ZM9.12891 6.34648L9.12891 9.1209L6.35624 9.1209C5.79394 9.1209 5.39668 9.52168 5.39668 10.0875C5.39668 10.6453 5.79394 11.0301 6.35624 11.0301L9.12891 11.0301L9.12891 13.8125C9.12891 14.365 9.52343 14.7703 10.0795 14.7703C10.6453 14.7703 11.0461 14.373 11.0461 13.8125L11.0461 11.0301L13.8285 11.0301C14.3828 11.0301 14.7881 10.6453 14.7881 10.0875C14.7881 9.52168 14.3828 9.1209 13.8285 9.1209L11.0461 9.1209L11.0461 6.34648C11.0461 5.78593 10.6453 5.3789 10.0795 5.3789C9.52343 5.3789 9.12891 5.78593 9.12891 6.34648Z"
        ),
        "rectangle.portrait" to Icon(
            17.107f, 21.1441f,
            "M0 17.9406C0 20.0502 1.07968 21.1379 3.17148 21.1379L13.5742 21.1379C15.6678 21.1379 16.7457 20.0502 16.7457 17.9406L16.7457 3.20527C16.7457 1.10371 15.6678 0 13.5742 0L3.17148 0C1.07968 0 0 1.10371 0 3.20527ZM1.91327 17.8217L1.91327 3.32421C1.91327 2.41444 2.38163 1.91327 3.33222 1.91327L13.4152 1.91327C14.3641 1.91327 14.8324 2.41444 14.8324 3.32421L14.8324 17.8217C14.8324 18.7314 14.3641 19.2246 13.4152 19.2246L3.33222 19.2246C2.38163 19.2246 1.91327 18.7314 1.91327 17.8217Z"
        ),
        "rectangle.stack" to Icon(
            24.1775f, 25.2707f,
            "M18.0952 2.88261L5.72099 2.88261C5.75663 2.04585 6.28265 1.56055 7.15234 1.56055L16.6639 1.56055C17.5336 1.56055 18.0596 2.04585 18.0952 2.88261Z",
            "M20.07 5.78717C19.7399 5.73352 19.3903 5.70644 19.0228 5.70644L4.79335 5.70644C4.42595 5.70644 4.07642 5.73351 3.74638 5.78715C3.85387 4.80443 4.52056 4.24765 5.59745 4.24765L18.2268 4.24765C19.3037 4.24765 19.9637 4.80444 20.07 5.78717Z",
            "M4.79335 23.6826L19.0228 23.6826C21.1307 23.6826 22.2264 22.5949 22.2264 20.5111L22.2264 10.4678C22.2264 8.38221 21.1307 7.29628 19.0228 7.29628L4.79335 7.29628C2.68379 7.29628 1.58984 8.38221 1.58984 10.4678L1.58984 20.5111C1.58984 22.5949 2.68379 23.6826 4.79335 23.6826ZM4.91229 21.7693C4.00428 21.7693 3.50311 21.293 3.50311 20.3424L3.50311 10.6347C3.50311 9.68592 4.00428 9.20955 4.91229 9.20955L18.9119 9.20955C19.8039 9.20955 20.3131 9.68592 20.3131 10.6347L20.3131 20.3424C20.3131 21.293 19.8039 21.7693 18.9119 21.7693Z"
        ),
        "rectangle.stack.badge.minus" to Icon(
            31.9062f, 27.4773f,
            "M21.9604 3.98594L9.58623 3.98594C9.62187 3.14917 10.1479 2.66387 11.0176 2.66387L20.5291 2.66387C21.3988 2.66387 21.9248 3.14917 21.9604 3.98594Z",
            "M23.9353 6.89049C23.6052 6.83684 23.2556 6.80976 22.8881 6.80976L8.65859 6.80976C8.29119 6.80976 7.94166 6.83683 7.61162 6.89047C7.71911 5.90775 8.3858 5.35097 9.46269 5.35097L22.092 5.35097C23.1689 5.35097 23.8289 5.90776 23.9353 6.89049Z",
            "M26.0916 11.5711L26.0916 21.6144C26.0916 23.6982 24.9959 24.7859 22.8881 24.7859L11.5979 24.7859C12.0199 24.2132 12.3444 23.5668 12.5491 22.8727L22.7772 22.8727C23.6691 22.8727 24.1783 22.3963 24.1783 21.4457L24.1783 11.7381C24.1783 10.7892 23.6691 10.3129 22.7772 10.3129L8.77753 10.3129C7.86952 10.3129 7.36835 10.7892 7.36835 11.7381L7.36835 14.7411C7.05816 14.6856 6.73832 14.6609 6.41308 14.6609C6.08697 14.6609 5.76622 14.6858 5.45508 14.7415L5.45508 11.5711C5.45508 9.48554 6.54902 8.3996 8.65859 8.3996L22.8881 8.3996C24.9959 8.3996 26.0916 9.48554 26.0916 11.5711Z",
            "M11.4391 21.0705C11.4391 23.8125 9.13906 26.1 6.41308 26.1C3.65332 26.1 1.38711 23.8285 1.38711 21.0705C1.38711 18.3142 3.65332 16.048 6.41308 16.048C9.17285 16.048 11.4391 18.3142 11.4391 21.0705ZM3.89453 20.4017C3.53086 20.4017 3.22226 20.7148 3.22402 21.074C3.22578 21.4234 3.53086 21.7365 3.89453 21.7365L8.93339 21.7365C9.29257 21.7365 9.59413 21.4234 9.59413 21.074C9.59413 20.7131 9.29257 20.4017 8.93339 20.4017Z"
        ),
        "safari.fill" to Icon(
            25.8008f, 25.459f,
            "M25.4395 12.7246C25.4395 19.7266 19.7266 25.4395 12.7148 25.4395C5.71289 25.4395 0 19.7266 0 12.7246C0 5.71289 5.71289 0 12.7148 0C19.7266 0 25.4395 5.71289 25.4395 12.7246ZM18.2422 6.18164L10.752 9.90234C10.3809 10.0684 10.1172 10.332 9.90234 10.752L6.17188 18.2617C5.79102 19.0527 6.38672 19.668 7.1875 19.2773L14.6973 15.5469C15.0879 15.3613 15.3613 15.0781 15.5566 14.6973L19.2676 7.19727C19.6582 6.38672 19.0918 5.77148 18.2422 6.18164ZM14.3164 12.7344C14.3164 13.6133 13.6035 14.3164 12.7246 14.3164C11.8555 14.3164 11.1426 13.6133 11.1426 12.7344C11.1426 11.8652 11.8555 11.1523 12.7246 11.1523C13.6035 11.1523 14.3164 11.8652 14.3164 12.7344Z"
        ),
        "sportscourt.fill" to Icon(
            26.7533f, 18.2316f,
            "M0 12.4555L2.44902 12.4555C3.12188 12.4555 3.48985 12.0875 3.48985 11.4164L3.48985 6.825C3.48985 6.1539 3.12188 5.78593 2.44902 5.78593L0 5.78593ZM3.84101 18.2281L12.4119 18.2281L12.4119 13.8074C10.1424 13.4393 8.42598 11.4807 8.42598 9.11093C8.42598 6.73945 10.1424 4.7746 12.4119 4.41269L12.4119 0L3.84101 0C1.37558 0 0 1.36328 0 3.82519L0 4.28418L2.44805 4.28418C4.09316 4.28418 4.98808 5.1791 4.98808 6.81797L4.98808 11.4217C4.98808 13.0605 4.09316 13.9555 2.44805 13.9555L0 13.9555L0 14.4064C0 16.8666 1.37734 18.2281 3.84101 18.2281ZM12.4119 12.2883L12.4119 10.5537C11.8977 10.2777 11.5459 9.73164 11.5459 9.11093C11.5459 8.48222 11.8977 7.94413 12.4119 7.66816L12.4119 5.93358C10.9672 6.2619 9.89999 7.558 9.89999 9.11093C9.89999 10.6639 10.9672 11.9502 12.4119 12.2883ZM13.9881 12.2865C15.423 11.9467 16.4965 10.6621 16.4965 9.11093C16.4965 7.55976 15.423 6.26717 13.9881 5.93534L13.9881 7.67167C14.5006 7.94589 14.8426 8.48398 14.8426 9.11093C14.8426 9.72988 14.5006 10.2742 13.9881 10.5484ZM13.9881 18.2281L22.551 18.2281C25.0182 18.2281 26.392 16.8666 26.392 14.4064L26.392 13.9555L23.9457 13.9555C22.2988 13.9555 21.4119 13.0605 21.4119 11.4217L21.4119 6.81797C21.4119 5.1791 22.2988 4.28418 23.9457 4.28418L26.392 4.28418L26.392 3.82519C26.392 1.36328 25.0182 0 22.551 0L13.9881 0L13.9881 4.41269C16.2479 4.77636 17.9705 6.74296 17.9705 9.11093C17.9705 11.4789 16.2479 13.4375 13.9881 13.8074ZM26.392 12.4555L26.392 5.78593L23.943 5.78593C23.2719 5.78593 22.9119 6.1539 22.9119 6.825L22.9119 11.4164C22.9119 12.0875 23.2719 12.4555 23.943 12.4555Z"
        ),
        "square.badge.plus" to Icon(
            29.5059f, 24.5902f,
            "M23.6814 6.35078L23.6814 18.2439C23.6814 20.3295 22.5937 21.4074 20.4779 21.4074L11.9185 21.4074C12.2731 20.8238 12.5312 20.1782 12.6764 19.4941L20.367 19.4941C21.267 19.4941 21.7682 19.0258 21.7682 18.077L21.7682 6.51952C21.7682 5.57069 21.267 5.09432 20.367 5.09432L8.76777 5.09432C7.85976 5.09432 7.36659 5.57069 7.36659 6.51952L7.36659 11.8518C7.05696 11.7966 6.73771 11.7721 6.41308 11.7721C6.08636 11.7721 5.76502 11.797 5.45332 11.853L5.45332 6.35078C5.45332 4.26699 6.54902 3.1793 8.65683 3.1793L20.4779 3.1793C22.5937 3.1793 23.6814 4.26699 23.6814 6.35078Z",
            "M11.4391 18.1754C11.4391 20.9236 9.13906 23.2031 6.41308 23.2031C3.65332 23.2031 1.38711 20.9414 1.38711 18.1754C1.38711 15.4271 3.65332 13.1512 6.41308 13.1512C9.17285 13.1512 11.4391 15.4271 11.4391 18.1754ZM5.75058 15.6684L5.75058 17.5146L3.89453 17.5146C3.49902 17.5146 3.23203 17.7771 3.23203 18.1771C3.23203 18.5789 3.50429 18.8414 3.89453 18.8414L5.75058 18.8414L5.75058 20.701C5.75058 21.0992 6.01133 21.3617 6.41308 21.3617C6.81484 21.3617 7.07558 21.0992 7.07558 20.701L7.07558 18.8414L8.92539 18.8414C9.32538 18.8414 9.59413 18.5789 9.59413 18.1771C9.59413 17.7771 9.32538 17.5146 8.92539 17.5146L7.07558 17.5146L7.07558 15.6684C7.07558 15.2666 6.81484 14.9979 6.41308 14.9979C6.01133 14.9979 5.75058 15.2701 5.75058 15.6684Z"
        ),
        "square.grid.2x2.fill" to Icon(
            18.5894f, 18.2476f,
            "M11.981 18.2476L16.1291 18.2476C17.5363 18.2476 18.2281 17.5639 18.2281 16.1148L18.2281 12.0246C18.2281 10.5853 17.5363 9.89355 16.1291 9.89355L11.981 9.89355C10.5658 9.89355 9.87578 10.5853 9.87578 12.0246L9.87578 16.1148C9.87578 17.5639 10.5658 18.2476 11.981 18.2476Z",
            "M2.09901 18.2476L6.25508 18.2476C7.6623 18.2476 8.35234 17.5639 8.35234 16.1148L8.35234 12.0246C8.35234 10.5853 7.6623 9.89355 6.25508 9.89355L2.09901 9.89355C0.691794 9.89355 0 10.5853 0 12.0246L0 16.1148C0 17.5639 0.691794 18.2476 2.09901 18.2476Z",
            "M11.981 8.37187L16.1291 8.37187C17.5363 8.37187 18.2281 7.68007 18.2281 6.23281L18.2281 2.15058C18.2281 0.70156 17.5363 0.0195312 16.1291 0.0195312L11.981 0.0195312C10.5658 0.0195312 9.87578 0.70156 9.87578 2.15058L9.87578 6.23281C9.87578 7.68007 10.5658 8.37187 11.981 8.37187Z",
            "M2.09901 8.37187L6.25508 8.37187C7.6623 8.37187 8.35234 7.68007 8.35234 6.23281L8.35234 2.15058C8.35234 0.70156 7.6623 0.0195312 6.25508 0.0195312L2.09901 0.0195312C0.691794 0.0195312 0 0.70156 0 2.15058L0 6.23281C0 7.68007 0.691794 8.37187 2.09901 8.37187Z"
        ),
        "widget.large" to Icon(
            25.5144f, 24.0351f,
            "M5.35624 24.0254L19.7969 24.0254C21.566 24.0254 22.9617 23.8304 23.9648 22.8193C24.9697 21.8162 25.1531 20.4418 25.1531 18.6611L25.1531 5.35624C25.1531 3.58359 24.9697 2.19941 23.9648 1.19805C22.9599 0.193163 21.566 0 19.7969 0L5.34023 0C3.58711 0 2.1914 0.193163 1.18652 1.20605C0.183397 2.20918 0 3.58359 0 5.34023L0 18.6611C0 20.4418 0.183397 21.826 1.18652 22.8193C2.19316 23.8304 3.58711 24.0254 5.35624 24.0254ZM5.09081 22.1103C4.07792 22.1103 3.13046 21.9701 2.58221 21.4236C2.04374 20.8754 1.91327 19.9492 1.91327 18.9346L1.91327 5.11484C1.91327 4.07617 2.04374 3.14198 2.58221 2.59198C3.13046 2.0535 4.08593 1.91327 5.11484 1.91327L20.0623 1.91327C21.0752 1.91327 22.0209 2.0535 22.5709 2.59999C23.1094 3.14198 23.2398 4.07617 23.2398 5.09081L23.2398 18.9346C23.2398 19.9492 23.1094 20.8754 22.5709 21.4236C22.0209 21.9701 21.0752 22.1103 20.0623 22.1103Z",
            "M4.57811 15.0113L20.5732 15.0113C20.9309 15.0113 21.2148 14.7336 21.2148 14.3795C21.2148 14.0316 20.9309 13.7494 20.5732 13.7494L4.57811 13.7494C4.23026 13.7494 3.93827 14.0316 3.93827 14.3795C3.93827 14.7336 4.23026 15.0113 4.57811 15.0113ZM4.57811 17.6414L20.5732 17.6414C20.9309 17.6414 21.2148 17.3539 21.2148 16.9998C21.2148 16.6519 20.9309 16.3777 20.5732 16.3777L4.57811 16.3777C4.23026 16.3777 3.93827 16.6519 3.93827 16.9998C3.93827 17.3539 4.23026 17.6414 4.57811 17.6414ZM4.57811 20.2617L14.3121 20.2617C14.668 20.2617 14.9519 19.9822 14.9519 19.6281C14.9519 19.2803 14.668 18.998 14.3121 18.998L4.57811 18.998C4.23026 18.998 3.93827 19.2803 3.93827 19.6281C3.93827 19.9822 4.23026 20.2617 4.57811 20.2617ZM5.06268 7.8578L7.22225 7.8578C8.05155 7.8578 8.6287 7.27889 8.6287 6.44159L8.6287 4.90702C8.6287 4.06971 8.05155 3.49256 7.22225 3.49256L5.06268 3.49256C4.22538 3.49256 3.64823 4.06971 3.64823 4.90702L3.64823 6.44159C3.64823 7.27889 4.22538 7.8578 5.06268 7.8578Z"
        ),
        "widget.medium" to Icon(
            30.4273f, 18.6844f,
            "M5.35624 18.6844L24.7018 18.6844C26.4789 18.6844 27.8746 18.4912 28.8795 17.4863C29.8826 16.4832 30.066 15.1105 30.066 13.3281L30.066 5.36249C30.066 3.58008 29.8826 2.20566 28.8795 1.2043C27.8728 0.199413 26.4789 0.00625014 24.7018 0.00625014L5.35624 0.00625014C3.58711 0.00625014 2.1914 0.199413 1.18652 1.2043C0.183397 2.19941 0 3.58008 0 5.36249L0 13.3281C0 15.1105 0.183397 16.485 1.18652 17.4863C2.19316 18.4912 3.58711 18.6844 5.35624 18.6844ZM5.09081 16.7711C4.07792 16.7711 3.13046 16.6309 2.58221 16.0924C2.04374 15.5424 1.91327 14.6082 1.91327 13.5936L1.91327 5.08906C1.91327 4.07441 2.04374 3.14647 2.58221 2.59823C3.13046 2.05975 4.07792 1.91952 5.09081 1.91952L24.9752 1.91952C25.9881 1.91952 26.9355 2.05174 27.4758 2.59823C28.0223 3.14647 28.1527 4.07441 28.1527 5.08906L28.1527 13.5936C28.1527 14.6082 28.0223 15.5424 27.4758 16.0924C26.9355 16.6309 25.9881 16.7711 24.9752 16.7711Z",
            "M5.06268 7.85428L7.22225 7.85428C8.05155 7.85428 8.6287 7.28514 8.6287 6.44784L8.6287 4.91327C8.6287 4.07596 8.05155 3.49881 7.22225 3.49881L5.06268 3.49881C4.22538 3.49881 3.64823 4.07596 3.64823 4.91327L3.64823 6.44784C3.64823 7.28514 4.22538 7.85428 5.06268 7.85428ZM4.466 15.0139L25.6 15.0139C25.9559 15.0139 26.2318 14.7344 26.2318 14.3803C26.2318 14.0324 25.9559 13.7502 25.6 13.7502L4.466 13.7502C4.11815 13.7502 3.82616 14.0324 3.82616 14.3803C3.82616 14.7344 4.11815 15.0139 4.466 15.0139Z"
        ),
        "widget.small" to Icon(
            19.1133f, 18.7555f,
            "M17.5654 1.19805C16.5588 0.19492 15.1648 0 13.3877 0L5.34023 0C3.58711 0 2.1914 0.19492 1.18652 1.19805C0.183397 2.20117 0 3.57558 0 5.33222L0 13.3877C0 15.1701 0.183397 16.5463 1.18652 17.5476C2.19316 18.5508 3.58711 18.7439 5.35624 18.7439L13.3877 18.7439C15.1648 18.7439 16.5605 18.5508 17.5654 17.5476C18.5685 16.5428 18.7519 15.1701 18.7519 13.3877L18.7519 5.35624C18.7519 3.57558 18.5685 2.1914 17.5654 1.19805ZM16.8387 5.08281L16.8387 13.6531C16.8387 14.6695 16.7082 15.6037 16.1617 16.152C15.6215 16.6904 14.674 16.8307 13.6611 16.8307L5.09081 16.8307C4.07792 16.8307 3.13046 16.6904 2.58221 16.152C2.04374 15.6037 1.91327 14.6695 1.91327 13.6531L1.91327 5.10683C1.91327 4.07617 2.04374 3.13397 2.58221 2.59374C3.13046 2.04725 4.08593 1.91503 5.11484 1.91503L13.6611 1.91503C14.674 1.91503 15.6215 2.05526 16.1617 2.59374C16.7082 3.14198 16.8387 4.06816 16.8387 5.08281Z",
            "M4.28807 14.8857L14.4559 14.8857C14.8117 14.8857 15.0957 14.6063 15.0957 14.2522C15.0957 13.9043 14.8117 13.6221 14.4559 13.6221L4.28807 13.6221C3.94022 13.6221 3.65624 13.9043 3.65624 14.2522C3.65624 14.6063 3.94022 14.8857 4.28807 14.8857ZM5.06268 7.88983L7.22225 7.88983C8.05155 7.88983 8.6287 7.32069 8.6287 6.48338L8.6287 4.94882C8.6287 4.11151 8.05155 3.53436 7.22225 3.53436L5.06268 3.53436C4.22538 3.53436 3.64823 4.11151 3.64823 4.94882L3.64823 6.48338C3.64823 7.32069 4.22538 7.88983 5.06268 7.88983Z"
        ),
        "widget.small.badge.plus" to Icon(
            29.2973f, 25.1176f,
            "M16.6177 5.09608L10.2068 5.09608C9.17793 5.09608 8.22245 5.22831 7.67421 5.77479C7.13573 6.31503 7.00526 7.25722 7.00526 8.28789L7.00526 16.8342C7.00526 17.8506 7.13573 18.7848 7.67421 19.333C8.22245 19.8715 9.16992 20.0117 10.1828 20.0117L18.7531 20.0117C19.766 20.0117 20.7135 19.8715 21.2537 19.333C21.8002 18.7848 21.9307 17.8506 21.9307 16.8342L21.9307 12.7359C22.2428 12.7916 22.5647 12.8164 22.8922 12.8164C23.2158 12.8164 23.5345 12.7915 23.8439 12.7356L23.8439 16.5687C23.8439 18.3512 23.6605 19.7238 22.6574 20.7287C21.6525 21.7318 20.2568 21.925 18.4797 21.925L10.4482 21.925C8.6791 21.925 7.28516 21.7318 6.27852 20.7287C5.27539 19.7273 5.09199 18.3512 5.09199 16.5687L5.09199 8.51328C5.09199 6.75664 5.27539 5.38222 6.27852 4.3791C7.2834 3.37598 8.6791 3.18106 10.4322 3.18106L17.3699 3.18106C17.0174 3.76456 16.7615 4.41062 16.6177 5.09608Z",
            "M20.1877 17.4332C20.1877 17.7873 19.9037 18.0668 19.5479 18.0668L9.38007 18.0668C9.03222 18.0668 8.74823 17.7873 8.74823 17.4332C8.74823 17.0854 9.03222 16.8031 9.38007 16.8031L19.5479 16.8031C19.9037 16.8031 20.1877 17.0854 20.1877 17.4332ZM13.7207 8.12987L13.7207 9.66444C13.7207 10.5017 13.1435 11.0709 12.3142 11.0709L10.1547 11.0709C9.31737 11.0709 8.74022 10.5017 8.74022 9.66444L8.74022 8.12987C8.74022 7.29257 9.31737 6.71542 10.1547 6.71542L12.3142 6.71542C13.1435 6.71542 13.7207 7.29257 13.7207 8.12987Z",
            "M27.9182 6.40957C27.9182 9.15156 25.6182 11.4391 22.8922 11.4391C20.1324 11.4391 17.8662 9.16757 17.8662 6.40957C17.8662 3.65332 20.1324 1.38711 22.8922 1.38711C25.6439 1.38711 27.9182 3.65332 27.9182 6.40957ZM22.2297 3.89628L22.2297 5.74883L20.3736 5.74883C19.9781 5.74883 19.7111 6.01133 19.7111 6.41308C19.7111 6.81308 19.9834 7.07558 20.3736 7.07558L22.2297 7.07558L22.2297 8.93515C22.2297 9.32538 22.4904 9.59589 22.8922 9.59589C23.2939 9.59589 23.5547 9.32538 23.5547 8.93515L23.5547 7.07558L25.4045 7.07558C25.8045 7.07558 26.0732 6.81308 26.0732 6.41308C26.0732 6.01133 25.8045 5.74883 25.4045 5.74883L23.5547 5.74883L23.5547 3.89628C23.5547 3.50078 23.2939 3.23203 22.8922 3.23203C22.4904 3.23203 22.2297 3.50429 22.2297 3.89628Z"
        ),
        "xmark" to Icon(
            16.0884f, 15.7404f,
            "M13.8683 0.329563L0.307398 13.8923C-0.0984588 14.2964-0.108224 15.0122 0.312671 15.4268C0.735324 15.8397 1.45465 15.8344 1.85699 15.4321L15.4179 1.87115C15.8291 1.46002 15.8353 0.752997 15.4109 0.336594C14.9865-0.0878165 14.2892-0.0975822 13.8683 0.329563ZM15.4179 13.8888L1.85699 0.327805C1.4529-0.0825433 0.729074-0.0975822 0.312671 0.334836C-0.101974 0.759247-0.0967011 1.4653 0.307398 1.86939L13.8683 15.4303C14.2795 15.8415 14.9945 15.8477 15.4109 15.4251C15.8273 15.0007 15.8291 14.3016 15.4179 13.8888Z"
        )
    )
}
