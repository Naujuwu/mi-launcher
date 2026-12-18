package com.mio.launcher

import android.util.LruCache
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/*
 * Top Hit de un jugador ("heung" -> Heung-Min Son), como en iOS.
 *
 * Sin claves de API (ESPN):
 *   1. Buscador de ESPN -> jugador que coincide con lo escrito.
 *   2. Ficha del jugador -> dorsal, posición y equipo (si falla, se muestra lo que haya).
 * Diagnóstico: /sdcard/MiLauncher/players_log.txt (si la carpeta existe).
 */

internal class SPlayer(
    val id: String,
    val name: String,
    val jersey: String,
    val position: String,
    val team: String,
    val images: List<String>,
    val url: String
)

internal object PlayerSearch {
    private val cache = LruCache<String, Pair<Long, SPlayer?>>(40)
    private val tried = HashSet<String>()
    private val pool = Executors.newSingleThreadExecutor()
    private val logLock = Any()

    private const val FRESH_MS = 60 * 60_000L
    private const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    private fun log(msg: String) {
        try {
            synchronized(logLock) {
                val d = File(android.os.Environment.getExternalStorageDirectory(), "MiLauncher")

                if (!d.isDirectory) return

                val f = File(d, "players_log.txt")
                val old = if (f.isFile) f.readLines().takeLast(59) else emptyList()

                f.writeText(
                    (old + (SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "  " + msg))
                        .joinToString("\n") + "\n"
                )
            }
        } catch (e: Throwable) {
        }
    }

    private fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    // Clave de lo escrito, o null si no puede ser el nombre de un jugador
    fun keyOf(raw: String): String? {
        val k = norm(raw)

        if (k.length < 4 || k.length > 30) return null
        if (k.count { it in 'a'..'z' } < 4) return null

        return k
    }

    // null = sin consultar; second null = consultado y no hay jugador
    fun cached(key: String): Pair<Boolean, SPlayer?>? = synchronized(cache) {
        cache.get(key)
            ?.takeIf { System.currentTimeMillis() - it.first < FRESH_MS }
            ?.let { Pair(true, it.second) }
    }

    fun request(key: String, query: String, wanted: () -> Boolean, onDone: () -> Unit) {
        synchronized(tried) { if (!tried.add(key)) return }

        pool.execute {
            var player: SPlayer? = null
            var ok = false

            try {
                if (wanted()) {
                    player = find(key, query)
                    ok = true
                }
            } catch (e: Throwable) {
                log("Error buscando \"" + query + "\": " + e)
            }

            synchronized(tried) { tried.remove(key) }

            if (ok) {
                synchronized(cache) { cache.put(key, Pair(System.currentTimeMillis(), player)) }

                onDone()
            }
        }
    }

    // ── Búsqueda ──

    private class Cand(
        val id: String,
        val name: String,
        val sport: String,
        val league: String,
        val team: String,
        val image: String,
        val link: String
    )

    private fun find(key: String, query: String): SPlayer? {
        val cands = search(query)

        log("\"" + query + "\": " + cands.size + " jugadores")

        val qt = key.split(" ").filter { it.isNotEmpty() }

        // El nombre debe empezar por cada palabra escrita ("heung" -> Son Heung-min)
        val c = cands.firstOrNull { cd ->
            val nt = norm(cd.name).split(" ")

            qt.all { q -> nt.any { it.startsWith(q) } }
        } ?: return null

        log("Elegido: " + c.name + " (" + c.sport + "/" + c.league + ", id " + c.id + ")")

        var jersey = ""
        var position = ""
        var team = c.team
        var head = ""
        var name = c.name

        try {
            val a = athlete(c)

            if (a != null) {
                jersey = a.optString("jersey", "").trim().removePrefix("#")
                position = a.optJSONObject("position")?.optString("displayName", "") ?: ""
                a.optJSONObject("team")?.optString("displayName", "")
                    ?.takeIf { it.isNotBlank() }?.let { team = it }
                head = a.optJSONObject("headshot")?.optString("href", "") ?: ""

                a.optString("displayName", "").takeIf { it.isNotBlank() }?.let { name = it }
            }
        } catch (e: Throwable) {
            log("Ficha: " + e)
        }

        val images = ArrayList<String>()

        if (head.startsWith("http")) images.add(head)
        if (c.image.startsWith("http")) images.add(c.image)

        val hs = if (c.sport == "soccer") "soccer" else c.league

        if (c.id.isNotEmpty() && hs.isNotEmpty()) {
            images.add("https://a.espncdn.com/i/headshots/" + hs + "/players/full/" + c.id + ".png")
        }

        // Solo se queda con una foto que de verdad responde; si ninguna, usa Wikipedia
        val cleaned = images.map { fixUrl(it) }.distinct()
        val good = cleaned.firstOrNull { reachable(it) }

        images.clear()

        if (good != null) {
            // La buena primero; las demás quedan de respaldo por si al
            // descargarla falla la decodificación
            images.add(good)
            images.addAll(cleaned.filter { it != good })
        } else {
            val wiki = try { wikiThumb(name, c.sport) } catch (e: Throwable) { null }

            if (wiki != null) {
                log("Foto de respaldo (Wikipedia): " + wiki)
                images.add(wiki)
            } else {
                images.addAll(cleaned)
            }
        }

        val url = if (c.link.startsWith("http")) {
            c.link
        } else {
            "https://www.espn.com/search/_/q/" + URLEncoder.encode(name, "UTF-8")
        }

        log("Tarjeta: " + name + " #" + jersey + " · " + position + " · " + team)

        return SPlayer(c.id, name, jersey, position, team, images, url)
    }

    private fun fixUrl(u: String): String = when {
        u.startsWith("//") -> "https:$u"
        u.startsWith("http://") -> "https://" + u.removePrefix("http://")
        else -> u
    }

    // ¿La foto responde 200 y es una imagen?
    private fun reachable(u: String): Boolean {
        return try {
            val c = URL(u).openConnection() as HttpURLConnection

            c.connectTimeout = 5000
            c.readTimeout = 6000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "image/*")

            try {
                val ok = c.responseCode == 200 && (c.contentType ?: "").startsWith("image")

                if (!ok) log("Foto no disponible (" + c.responseCode + "): " + u)

                ok
            } finally {
                c.disconnect()
            }
        } catch (e: Throwable) {
            log("Foto con error: " + u + " " + e)

            false
        }
    }

    // Respaldo: miniatura de Wikipedia del jugador
    private fun wikiThumb(name: String, sport: String): String? {
        val q = URLEncoder.encode(
            name + if (sport == "soccer") " footballer" else " athlete",
            "UTF-8"
        )

        val body = get(
            "https://en.wikipedia.org/w/api.php?action=query&format=json&redirects=1" +
                "&generator=search&gsrsearch=" + q + "&gsrlimit=3" +
                "&prop=pageimages&piprop=thumbnail&pithumbsize=400"
        ) ?: return null

        val pages = JSONObject(body).optJSONObject("query")?.optJSONObject("pages") ?: return null
        val tokens = norm(name).split(" ").filter { it.isNotEmpty() }

        var best: Pair<Int, String>? = null

        for (k in pages.keys()) {
            val pg = pages.optJSONObject(k) ?: continue
            val title = norm(pg.optString("title", ""))
            val src = pg.optJSONObject("thumbnail")?.optString("source", "") ?: ""

            if (!src.startsWith("http")) continue
            if (!tokens.all { title.contains(it) }) continue

            val idx = pg.optInt("index", 99)

            if (best == null || idx < best.first) best = Pair(idx, src)
        }

        return best?.second
    }

    // Buscador de ESPN (dos formatos de respuesta posibles)
    private fun search(q: String): List<Cand> {
        val enc = URLEncoder.encode(q, "UTF-8")

        val urls = listOf(
            "https://site.web.api.espn.com/apis/common/v3/search?query=" + enc +
                "&limit=8&type=player&lang=en&region=us",
            "https://site.web.api.espn.com/apis/search/v2?region=us&lang=en&query=" + enc +
                "&limit=8&page=1&mode=prefix&type=player"
        )

        for (u in urls) {
            try {
                val body = get(u)

                if (body == null) {
                    log("Búsqueda sin respuesta: " + u.substringBefore("?"))

                    continue
                }

                val out = parseSearch(JSONObject(body))

                if (out.isNotEmpty()) return out
            } catch (e: Throwable) {
                log("Búsqueda: " + e)
            }
        }

        return emptyList()
    }

    private fun parseSearch(root: JSONObject): List<Cand> {
        val out = ArrayList<Cand>()
        val items = ArrayList<JSONObject>()

        root.optJSONArray("items")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { items.add(it) }
        }

        root.optJSONArray("results")?.let { groups ->
            for (g in 0 until groups.length()) {
                val grp = groups.optJSONObject(g) ?: continue

                if (grp.optString("type") != "player") continue

                val arr = grp.optJSONArray("contents") ?: continue

                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { items.add(it) }
            }
        }

        for (o in items) {
            val type = o.optString("type", "player")

            if (type != "player") continue

            val name = o.optString("displayName", "").ifEmpty { o.optString("name", "") }

            if (name.isBlank()) continue

            // uid: "s:600~l:2.2~a:12345"
            val uid = o.optString("uid", "")
            val id = Regex("a:(\\d+)").find(uid)?.groupValues?.get(1) ?: o.optString("id", "")

            val sport = o.optString("sport", "").ifEmpty { sportFromUid(uid) }
            val league = o.optString("defaultLeagueSlug", "")
                .ifEmpty { o.optString("league", "") }

            val team = o.optString("description", "").ifEmpty { o.optString("subtitle", "") }

            val img = o.opt("image")
            val image = when (img) {
                is String -> img
                is JSONObject -> img.optString("default", "").ifEmpty { img.optString("href", "") }
                else -> ""
            }.ifEmpty { o.optJSONObject("headshot")?.optString("href", "") ?: "" }

            val lk = o.opt("link")
            val link = when (lk) {
                is String -> lk
                is JSONObject -> lk.optString("web", "").ifEmpty { lk.optString("href", "") }
                else -> ""
            }

            out.add(Cand(id, name, sport, league, team, image, link))
        }

        return out
    }

    // "s:600~..." -> soccer; 40 = basketball, 70 = baseball (para el respaldo)
    private fun sportFromUid(uid: String): String {
        return when (Regex("s:(\\d+)").find(uid)?.groupValues?.get(1)) {
            "600" -> "soccer"
            "40" -> "basketball"
            "20" -> "football"
            "70" -> "baseball"
            else -> ""
        }
    }

    private fun athlete(c: Cand): JSONObject? {
        if (c.id.isEmpty() || c.sport.isEmpty() || c.league.isEmpty()) return null

        val urls = listOf(
            "https://site.web.api.espn.com/apis/common/v3/sports/" + c.sport + "/" +
                c.league + "/athletes/" + c.id,
            "https://sports.core.api.espn.com/v2/sports/" + c.sport + "/leagues/" +
                c.league + "/athletes/" + c.id
        )

        for (u in urls) {
            try {
                val body = get(u) ?: continue
                val r = JSONObject(body)

                // common/v3 lo envuelve en "athlete"; core lo da directo
                val a = r.optJSONObject("athlete") ?: r

                if (a.has("displayName") || a.has("jersey")) return a
            } catch (e: Throwable) {
            }
        }

        return null
    }

    private fun get(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection

        c.connectTimeout = 6000
        c.readTimeout = 10000
        c.setRequestProperty("User-Agent", UA)

        return try {
            if (c.responseCode == 200) {
                c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            } else {
                null
            }
        } finally {
            c.disconnect()
        }
    }
}
