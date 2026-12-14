package com.mio.launcher

import android.util.LruCache
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// Definición de una palabra para la búsqueda (como "Dictionary" de iOS)
internal class SDict(
    val word: String,
    val phonetic: String,
    val pos: String,
    val def: String,
    // Hasta 2 definiciones numeradas, como el Top Hit de iOS
    val defs: List<String> = listOf(def),
    val src: String = "Wiktionary"
)

private val DICT_RE = Regex("^\\p{L}[\\p{L}'-]{1,23}$")

// Una sola palabra (solo letras) -> la palabra en minúsculas
internal fun dictWordOf(raw: String): String? {
    val t = raw.trim()

    return if (DICT_RE.matches(t)) t.lowercase() else null
}

internal object DictSearch {
    private val cache = LruCache<String, Pair<Long, SDict>>(40)

    // clave -> hora del último intento (Long.MAX_VALUE = en curso)
    private val tried = ConcurrentHashMap<String, Long>()

    private val pool = Executors.newSingleThreadExecutor()

    private const val RETRY_MS = 30_000L
    private const val FRESH_MS = 24 * 60 * 60_000L

    // Idiomas que ofrece api.dictionaryapi.dev
    private val LANGS = setOf(
        "en", "es", "fr", "de", "it", "ru", "hi", "ar", "ja", "ko", "tr"
    )

    fun cached(key: String): SDict? = synchronized(cache) {
        cache.get(key)
            ?.takeIf { System.currentTimeMillis() - it.first < FRESH_MS }
            ?.second
    }

    // wanted() dice si la palabra sigue siendo la buscada; onDone se llama
    // desde otro hilo cuando hay un dato nuevo en la caché
    fun request(key: String, wanted: () -> Boolean, onDone: () -> Unit) {
        val now = System.currentTimeMillis()
        val last = tried[key]

        if (last != null && (last == Long.MAX_VALUE || now - last < RETRY_MS)) {
            return
        }

        tried[key] = Long.MAX_VALUE

        pool.execute {
            var d: SDict? = null

            try {
                d = load(key, wanted)
            } catch (e: Throwable) {
                // sin red o la palabra no existe
            }

            val got = d

            if (got != null) {
                synchronized(cache) {
                    cache.put(key, Pair(System.currentTimeMillis(), got))
                }

                tried.remove(key)
                onDone()
            } else {
                tried[key] = System.currentTimeMillis()
            }
        }
    }

    // Primero el idioma del teléfono y, si no está, inglés
    private fun load(word: String, wanted: () -> Boolean): SDict? {
        val dev = Locale.getDefault().language

        val first = when {
            dev == "pt" -> "pt-BR"
            dev in LANGS -> dev
            else -> "en"
        }

        val langs = if (first == "en") listOf("en") else listOf(first, "en")

        for (lang in langs) {
            if (!wanted()) return null

            val body = get(
                "https://api.dictionaryapi.dev/api/v2/entries/" + lang + "/" +
                    URLEncoder.encode(word, "UTF-8")
            ) ?: continue

            val d = parse(word, body)

            if (d != null) return d
        }

        return null
    }

    private fun parse(word: String, body: String): SDict? {
        val e = JSONArray(body).optJSONObject(0) ?: return null

        var phonetic = e.optString("phonetic", "")

        if (phonetic.isBlank()) {
            val ps = e.optJSONArray("phonetics")

            if (ps != null) {
                for (i in 0 until ps.length()) {
                    val t = ps.optJSONObject(i)?.optString("text", "") ?: ""

                    if (t.isNotBlank()) {
                        phonetic = t

                        break
                    }
                }
            }
        }

        // Sin las barras / / o [ ] que trae la API
        phonetic = phonetic.trim().trim('/', '[', ']').trim()

        val meanings = e.optJSONArray("meanings") ?: return null

        var pos = ""
        val defs = ArrayList<String>()

        for (i in 0 until meanings.length()) {
            val m = meanings.optJSONObject(i) ?: continue
            val list = m.optJSONArray("definitions") ?: continue

            // Del primer significado se toman hasta 2; si solo tiene una,
            // se completa con la primera de los siguientes
            val max = if (defs.isEmpty()) 2 else 1

            var taken = 0

            for (k in 0 until list.length()) {
                if (taken >= max || defs.size >= 2) break

                val d = list.optJSONObject(k)
                    ?.optString("definition", "")
                    ?.trim() ?: ""

                if (d.isNotEmpty()) {
                    if (defs.isEmpty()) pos = m.optString("partOfSpeech", "").trim()

                    defs.add(if (d.length > 200) d.take(197) + "…" else d)
                    taken++
                }
            }

            if (defs.size >= 2) break
        }

        if (defs.isEmpty()) return null

        return SDict(
            word = e.optString("word", word).ifBlank { word },
            phonetic = phonetic,
            pos = pos,
            def = defs[0],
            defs = defs
        )
    }

    private fun get(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection

        c.connectTimeout = 6000
        c.readTimeout = 8000

        return try {
            if (c.responseCode != 200) {
                null
            } else {
                c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            }
        } finally {
            c.disconnect()
        }
    }
}
