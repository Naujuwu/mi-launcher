package com.mio.launcher

import android.os.Environment
import android.util.Log
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// "Siri Knowledge" del Spotlight, respondido con la API de Gemini.
//
// La clave NO va en el código (el repositorio puede ser público). Se guarda
// en el teléfono, en un archivo de texto:
//
//     /sdcard/MiLauncher/gemini.txt
//
//   línea 1: tu clave de API
//   línea 2 (opcional): el modelo; si falta se usa gemini-flash-lite-latest
//   cualquier línea: "nosearch" desactiva la verificación con Google Search
//
// Sin ese archivo la sección simplemente no aparece y no se envía nada.
internal class SKnow(
    val title: String,
    val kind: String,
    val desc: String,
    val src: String = "",
    // Miniatura de Wikipedia (vacía = todavía sin buscar o sin imagen)
    val image: String = ""
)

internal object KnowSearch {
    private const val TAG = "KnowSearch"
    private const val DEFAULT_MODEL = "gemini-flash-lite-latest"
    private const val FALLBACK_MODEL = "gemini-flash-latest"

    private val cache = LruCache<String, Pair<Long, SKnow>>(60)

    // clave -> hora del último intento (Long.MAX_VALUE = en curso)
    private val tried = ConcurrentHashMap<String, Long>()

    private val pool = Executors.newSingleThreadExecutor()

    private const val RETRY_MS = 30_000L
    private const val FRESH_MS = 7 * 24 * 60 * 60_000L

    // Se relee el archivo como mucho cada 10 s
    @Volatile private var creds: Pair<String, String>? = null
    @Volatile private var grounded = true
    @Volatile private var lastCredMsg = ""
    @Volatile private var credsStamp = 0L

    private fun dir() = File(Environment.getExternalStorageDirectory(), "MiLauncher")

    // Diagnóstico: /sdcard/MiLauncher/gemini_log.txt dice qué pasó la última vez
    fun log(msg: String) {
        try {
            val d = dir()

            if (!d.isDirectory) return

            // Se van añadiendo líneas (las últimas 40) para que un mensaje
            // posterior no borre el resultado de la petición
            val f = File(d, "gemini_log.txt")
            val old = if (f.isFile) f.readLines().takeLast(39) else emptyList()

            f.writeText(
                (old + (SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "  " + msg))
                    .joinToString("\n") + "\n"
            )
        } catch (e: Throwable) {
        }
    }

    private fun credentials(): Pair<String, String>? {
        val now = System.currentTimeMillis()

        if (now - credsStamp < 10_000L) return creds

        credsStamp = now

        creds = try {
            val d = dir()

            // Acepta gemini.txt, gemini.txt.txt, gemini... (los gestores de
            // archivos suelen esconder la extensión)
            val f = d.listFiles()
                ?.filter {
                    val n = it.name.lowercase()

                    it.isFile && n.startsWith("gemini") && !n.contains("log")
                }
                ?.minByOrNull { it.name }

            if (f == null) {
                log(
                    "No encuentro el archivo de la clave en " + d.absolutePath +
                        " (carpeta existe: " + d.isDirectory + ", archivos: " +
                        (d.list()?.joinToString() ?: "no se puede leer") + ")"
                )

                null
            } else {
                val lines = f.readLines()
                    .map { it.trim().trim('"', '\'', '\uFEFF').trim() }
                    .filter { it.isNotEmpty() }

                val key = lines.getOrNull(0)

                grounded = lines.drop(1).none { it.equals("nosearch", ignoreCase = true) }

                val modelLine = lines.getOrNull(1)
                    ?.takeUnless { it.equals("nosearch", ignoreCase = true) }

                if (key.isNullOrEmpty()) {
                    log("El archivo " + f.name + " está vacío")

                    null
                } else {
                    val msg = "Clave leída de " + f.name + " (modelo " + (modelLine ?: DEFAULT_MODEL) + ", Google Search: " + grounded + ")"

                    if (msg != lastCredMsg) {
                        lastCredMsg = msg

                        log(msg)
                    }

                    Pair(key, modelLine ?: DEFAULT_MODEL)
                }
            }
        } catch (e: Throwable) {
            log("Error leyendo la clave: " + e.message)

            null
        }

        return creds
    }

    // Clave de caché de lo escrito, o null si no procede consultar a Gemini
    fun keyOf(raw: String): String? {
        val t = raw.trim()

        if (t.length < 3 || t.length > 60) return null
        if (t.count { it.isLetter() } < 3) return null
        if (credentials() == null) return null

        return t.lowercase() + "|" + Locale.getDefault().language
    }

    fun cached(key: String): SKnow? = synchronized(cache) {
        cache.get(key)
            ?.takeIf { System.currentTimeMillis() - it.first < FRESH_MS }
            ?.second
    }

    // wanted() dice si lo escrito sigue siendo lo buscado; onDone se llama
    // desde otro hilo cuando hay un dato nuevo en la caché
    fun request(key: String, query: String, wanted: () -> Boolean, onDone: () -> Unit) {
        val now = System.currentTimeMillis()
        val last = tried[key]

        if (last != null && (last == Long.MAX_VALUE || now - last < RETRY_MS)) return

        tried[key] = Long.MAX_VALUE

        pool.execute {
            log("Consultando: \"" + query + "\"")

            var any = false

            // 1) Respuesta rápida, sin Google Search
            val fast = try {
                if (wanted()) load(query, false) else null
            } catch (e: Throwable) {
                log("Error de red o de lectura: " + e.message)

                null
            }

            var shown: SKnow? = null

            if (fast != null) {
                synchronized(cache) { cache.put(key, Pair(System.currentTimeMillis(), fast)) }

                any = true
                shown = fast

                onDone()

                // Imagen de Wikipedia: la tarjeta ya se ve; la foto llega después
                if (fast.title.isNotEmpty() && wanted()) {
                    val img = imageFor(fast.title, fast.kind)

                    if (img.isNotEmpty()) {
                        val withImg = SKnow(fast.title, fast.kind, fast.desc, fast.src, img)

                        synchronized(cache) { cache.put(key, Pair(System.currentTimeMillis(), withImg)) }

                        shown = withImg

                        onDone()
                    }
                }
            }

            // 2) Verificada con Google Search: confirma, corrige o quita la tarjeta
            if (grounded && wanted()) {
                val ver = try {
                    load(query, true)
                } catch (e: Throwable) {
                    log("Error de red o de lectura (verificación): " + e.message)

                    null
                }

                if (ver != null) {
                    // Si el sujeto es el mismo, se conserva la imagen ya encontrada
                    var img = if (shown != null && shown.title.equals(ver.title, ignoreCase = true)) shown.image else ""

                    if (img.isEmpty() && ver.title.isNotEmpty()) img = imageFor(ver.title, ver.kind)

                    val fin = if (img.isEmpty()) ver else SKnow(ver.title, ver.kind, ver.desc, ver.src, img)

                    synchronized(cache) { cache.put(key, Pair(System.currentTimeMillis(), fin)) }

                    any = true

                    onDone()
                }
            }

            if (any) tried.remove(key) else tried[key] = System.currentTimeMillis()
        }
    }

    // ── Imagen (miniatura de Wikipedia) ──

    private val imgCache = ConcurrentHashMap<String, String>()

    private fun plain(t: String): String =
        Normalizer.normalize(t, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    // URL de la miniatura del artículo que mejor corresponde, o "" si no hay
    private fun imageFor(title: String, kind: String): String {
        val lang = Locale.getDefault().language.ifBlank { "en" }
        val ck = lang + "|" + title.lowercase() + "|" + kind.lowercase()

        imgCache[ck]?.let { return it }

        var out = ""

        try {
            val langs = if (lang == "en") listOf("en") else listOf(lang, "en")

            for (lg in langs) {
                out = wikiThumb(lg, title, kind)

                if (out.isNotEmpty()) break
            }

            log("Imagen para \"" + title + "\": " + (out.ifEmpty { "ninguna" }))
        } catch (e: Throwable) {
            log("Error buscando imagen: " + e.message)

            // No se guarda: se podrá reintentar
            return ""
        }

        imgCache[ck] = out

        return out
    }

    private fun wikiThumb(lang: String, title: String, kind: String): String {
        val q = URLEncoder.encode((title + " " + kind).trim(), "UTF-8")

        val url = "https://" + lang + ".wikipedia.org/w/api.php?action=query&format=json" +
            "&generator=search&gsrsearch=" + q + "&gsrlimit=3&gsrnamespace=0" +
            "&prop=pageimages&piprop=thumbnail&pithumbsize=300&pilicense=any"

        val c = URL(url).openConnection() as HttpURLConnection

        c.connectTimeout = 6000
        c.readTimeout = 10000
        c.setRequestProperty("User-Agent", "MiLauncher/1.0 (Android launcher; Spotlight)")

        try {
            if (c.responseCode != 200) return ""

            val pages = JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
                .optJSONObject("query")?.optJSONObject("pages") ?: return ""

            val list = ArrayList<JSONObject>()
            val keys = pages.keys()

            while (keys.hasNext()) {
                pages.optJSONObject(keys.next())?.let { list.add(it) }
            }

            list.sortBy { it.optInt("index", 99) }

            val t = plain(title)

            // Solo entre los 2 primeros resultados y que el título de la página
            // se parezca al sujeto (evita fotos de otra cosa)
            for (pg in list.take(2)) {
                val pt = plain(pg.optString("title", ""))
                val src = pg.optJSONObject("thumbnail")?.optString("source", "") ?: ""

                if (src.isNotEmpty() && t.isNotEmpty() && (pt.contains(t) || t.contains(pt))) return src
            }
        } finally {
            c.disconnect()
        }

        return ""
    }

    private fun load(query: String, search: Boolean): SKnow? {
        val (apiKey, model) = credentials() ?: return null

        val first = load(query, apiKey, model, search)

        if (first != null || model == FALLBACK_MODEL) return first

        // Modelo que no existe o no admite la petición: se prueba uno seguro
        return if (lastCode == 400 || lastCode == 404) {
            load(query, apiKey, FALLBACK_MODEL, search)
        } else {
            null
        }
    }

    @Volatile private var lastCode = 0

    private fun load(query: String, apiKey: String, model: String, search: Boolean): SKnow? {
        lastCode = 0

        val t0 = System.currentTimeMillis()

        val lang = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH)
            .ifBlank { "English" }

        val prompt = "You power the \"Siri Knowledge\" card of a phone search bar. " +
            "The user types a search query. If it names or describes a subject " +
            "that has an encyclopedia entry (person, place, company, brand, product, " +
            "film, series, song, book, game, animal, plant, food, object, science, " +
            "concept, event, sport, technology, app...), reply with JSON " +
            "{\"title\": the commonly used proper name, \"kind\": a 1-3 word category, " +
            "\"desc\": one factual sentence of at most 110 characters}. " +
            "If the word has several meanings, pick the most common one. " +
            "Accept lowercase, typos, partial names and single common words. " +
            "Reply {\"none\": true} only if the query is a full sentence or question, " +
            "a command, a private or personal string, or gibberish. " +
            "Never invent facts" + (if (search) ": verify the subject and the description with Google Search before answering. " else ". ") +
            "Reply with the JSON object only, no other text. " +
            "Write kind and desc in " + lang + "."

        val body = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts", JSONArray().put(JSONObject().put("text", prompt))
                )
            )
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", query)))
                )
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.2)
                    .put("maxOutputTokens", if (search) 2048 else 512)
                    .also {
                        // Con Google Search no se puede forzar el modo JSON
                        if (!search) it.put("responseMimeType", "application/json")
                    }
            )
            .also {
                if (search) {
                    it.put(
                        "tools",
                        JSONArray().put(JSONObject().put("google_search", JSONObject()))
                    )
                }
            }

        val c = URL(
            "https://generativelanguage.googleapis.com/v1beta/models/" +
                model + ":generateContent"
        ).openConnection() as HttpURLConnection

        c.connectTimeout = 6000
        c.readTimeout = 15000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("x-goog-api-key", apiKey)

        return try {
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            lastCode = c.responseCode

            if (c.responseCode != 200) {
                val err = try {
                    c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                } catch (e: Throwable) {
                    ""
                }

                Log.w(TAG, "HTTP " + c.responseCode + " " + err.take(300))
                log("Gemini respondió HTTP " + c.responseCode + " (modelo " + model + ", " + (System.currentTimeMillis() - t0) + " ms): " + err.take(400))

                null
            } else {
                val r = parse(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })

                log(
                    "Gemini OK (" + (if (search) "con Google Search" else "rápida") + ", modelo " + model + ", " +
                        (System.currentTimeMillis() - t0) + " ms) para \"" + query + "\": " +
                        (if (r == null) "respuesta vacía o ilegible" else if (r.title.isEmpty()) "sin sujeto conocido" else r.title)
                )

                r
            }
        } finally {
            c.disconnect()
        }
    }

    private fun parse(resp: String): SKnow? {
        val cand = JSONObject(resp)
            .optJSONArray("candidates")
            ?.optJSONObject(0) ?: return null

        val parts = cand.optJSONObject("content")?.optJSONArray("parts") ?: return null

        // Primera fuente web que usó Google Search (el título es el dominio)
        var src = ""

        val chunks = cand.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")

        if (chunks != null) {
            for (i in 0 until chunks.length()) {
                val t = chunks.optJSONObject(i)?.optJSONObject("web")?.optString("title", "")

                if (!t.isNullOrBlank()) {
                    src = t.trim().removePrefix("www.").take(30)

                    break
                }
            }
        }

        val sb = StringBuilder()

        for (i in 0 until parts.length()) {
            val p = parts.optJSONObject(i) ?: continue

            if (p.optBoolean("thought", false)) continue

            sb.append(p.optString("text", ""))
        }

        val txt = sb.toString()
            .replace("```json", "")
            .replace("```", "")
            .trim()

        val i0 = txt.indexOf('{')
        val i1 = txt.lastIndexOf('}')

        if (i0 < 0 || i1 <= i0) return null

        val j = JSONObject(txt.substring(i0, i1 + 1))

        // Sin sujeto conocido: se guarda vacío para no volver a preguntar
        if (j.optBoolean("none", false)) return SKnow("", "", "")

        val title = j.optString("title", "").trim()
        val desc = j.optString("desc", "").trim()

        if (title.isEmpty() || desc.isEmpty()) return SKnow("", "", "")

        return SKnow(
            title = title.take(60),
            kind = j.optString("kind", "").trim().take(30),
            desc = if (desc.length > 160) desc.take(157) + "…" else desc,
            src = src
        )
    }
}
