package com.mio.launcher

import android.content.Context
import android.graphics.Typeface

/**
 * Fuente del sistema de iOS (SF Pro) para todos los textos del launcher.
 *
 * Busca los archivos en assets/fonts/ por nombre (no importa el nombre exacto,
 * solo que contenga "SF" y el peso: Regular, Medium, Semibold, Bold) y prefiere
 * la variante "Text". Si hay una sola fuente variable (SF-Pro.ttf) la usa con
 * el eje de peso. Si no encuentra nada, usa la fuente normal de Android, así
 * que el proyecto compila y funciona igual sin los archivos.
 */
object SfFont {
    private var ready = false

    private var reg: Typeface? = null
    private var med: Typeface? = null
    private var semi: Typeface? = null
    private var bld: Typeface? = null

    fun init(context: Context) {
        if (ready) return
        ready = true

        val am = context.applicationContext.assets

        val files = try {
            am.list("fonts")?.toList() ?: emptyList()
        } catch (e: Throwable) {
            emptyList()
        }

        val sf = files.filter { f ->
            val n = f.lowercase()

            (n.endsWith(".otf") || n.endsWith(".ttf")) &&
                n.contains("sf") &&
                listOf(
                    "symbol", "italic", "mono", "rounded", "compact",
                    "condensed", "expanded", "serif"
                ).none { n.contains(it) }
        }

        // Text primero (iOS lo usa por debajo de 20 pt), luego el resto
        fun rank(f: String): Int {
            val n = f.lowercase()

            return when {
                n.contains("text") -> 0
                n.contains("display") -> 2
                else -> 1
            }
        }

        fun load(path: String): Typeface? = try {
            Typeface.createFromAsset(am, "fonts/$path")
        } catch (e: Throwable) {
            null
        }

        fun pick(match: (String) -> Boolean): Typeface? {
            for (f in sf.filter { match(it.lowercase()) }.sortedBy { rank(it) }) {
                load(f)?.let { return it }
            }

            return null
        }

        val weights = listOf("regular", "medium", "semibold", "bold")

        reg = pick { it.contains("regular") }

        med = pick { it.contains("medium") }

        semi = pick { it.contains("semibold") }

        bld = pick {
            it.contains("bold") &&
                !it.contains("semibold") &&
                !it.contains("extrabold")
        }

        // Fuente variable única (sin peso en el nombre): se usa el eje "wght"
        if (reg == null && med == null && semi == null && bld == null) {
            val variable = sf
                .filter { f -> weights.none { f.lowercase().contains(it) } }
                .sortedBy { rank(it) }
                .firstOrNull()

            if (variable != null) {
                fun variant(w: Int): Typeface? = try {
                    Typeface.Builder(am, "fonts/$variable")
                        .setFontVariationSettings("'wght' $w")
                        .build()
                } catch (e: Throwable) {
                    null
                }

                reg = variant(400)
                med = variant(500)
                semi = variant(600)
                bld = variant(700)
            }
        }
    }

    fun regular(): Typeface =
        reg ?: Typeface.create("sans-serif", Typeface.NORMAL)

    fun medium(): Typeface =
        med ?: reg ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)

    // Donde Android usaba negrita, iOS suele usar Semibold
    fun bold(): Typeface =
        semi ?: bld ?: Typeface.create("sans-serif", Typeface.BOLD)
}
