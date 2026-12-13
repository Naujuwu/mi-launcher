package com.mio.launcher

import android.util.LruCache
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// Definición de una palabra para la búsqueda
internal class SDict(
    val word: String,
    val phonetic: String,
    val pos: String,
    val def: String
)

// Una sola palabra, solo letras ("ephemeral", "casa")
private val DICT_WORD_RE = Regex("^\\p{L}{3,24}$")

internal fun dictWordOf(raw: String): String? {
    val t = raw.trim()

    return if (DICT_WORD_RE.matches(t)) t.lowercase() else null
}

// Idiomas que ofrece dictionaryapi.dev
private val DICT_LANGS = setOf(
    "en", "es", "fr", "de", "it", "ru", "ja", "ko", "tr", "ar", "hi"
)

internal object DictSearch {
    private val cache = LruCache<String, SDict>(30)

    // clave -> hora del último intento (Long.MAX_VALUE = en curso)
    private val tried = ConcurrentHashMap<String, Long>()

    private val pool = Executors.newSingleThreadExecutor()

    private const val RETRY_MS = 60_000L

    fun cached(key: String): SDict? = synchronized(cache) { cache.get(key) }

    // wanted() dice si la palabra sigue siendo la buscada; onDone se llama
    // desde otro hilo cuando hay una definición nueva en la caché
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
                synchronized(cache) { cache.put(key, got) }

                tried.remove(key)
                onDone()
            } else {
                tried[key] = System.currentTimeMillis()
            }
        }
    }

    // Primero el idioma del teléfono y, si no hay entrada, inglés
    private fun load(word: String, wanted: () -> Boolean): SDict? {
        val dev = Locale.getDefault().language

        val langs = listOf(if (dev in DICT_LANGS) dev else "en", "en").distinct()

        for (lang in langs) {
            if (!wanted()) return null

            val body = get(
                "https://api.dictionaryapi.dev/api/v2/entries/" + lang + "/" +
                    URLEncoder.encode(word, "UTF-8").replace("+", "%20")
            ) ?: continue

            val e = JSONArray(body).optJSONObject(0) ?: continue

            val meaning = e.optJSONArray("meanings")?.optJSONObject(0) ?: continue

            val def = meaning.optJSONArray("definitions")
                ?.optJSONObject(0)?.optString("definition").orEmpty().trim()

            if (def.isEmpty()) continue

            var phonetic = e.optString("phonetic").trim()

            if (phonetic.isEmpty()) {
                val ph = e.optJSONArray("phonetics")

                if (ph != null) {
                    for (i in 0 until ph.length()) {
                        val t = ph.optJSONObject(i)?.optString("text").orEmpty().trim()

                        if (t.isNotEmpty()) {
                            phonetic = t
                            break
                        }
                    }
                }
            }

            return SDict(
                word = e.optString("word", word).ifEmpty { word },
                phonetic = phonetic,
                pos = meaning.optString("partOfSpeech").trim(),
                def = def
            )
        }

        return null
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
