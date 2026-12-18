package com.mio.launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// Top Hit de deportes del Spotlight (béisbol, NBA y fútbol).
// Datos: API pública de ESPN (sin clave, no oficial).
//
// 1) Una vez por semana se descarga la lista de equipos de cada liga
//    (así solo se consulta la red si lo escrito es de verdad un equipo).
// 2) Si lo escrito coincide con un equipo, se pide el marcador de esa liga
//    (de ayer a dentro de 7 días) y se elige el partido en vivo, el más
//    cercano o el último.
internal class SSide(
    val name: String,
    val record: String,
    val score: String,
    val logos: List<String>
)

internal class SGame(
    val league: String,
    val state: String,      // pre / in / post
    val status: String,     // "Bot 1st", "Final", "45'"...
    val whenMs: Long,
    val left: SSide,
    val right: SSide,
    val link: String,
    // Para la pantalla de detalle (summary de ESPN)
    val id: String = "",
    val path: String = "",
    val soccer: Boolean = false,
    // Icono de la liga (esquina inferior derecha de la tarjeta Top Hit)
    val leagueLogos: List<String> = emptyList()
)

private class SBoardEvent(val game: SGame, val homeId: String, val awayId: String)

private class STeam(
    val league: SLeague,
    val id: String,
    val names: List<String>,
    val abbr: String
)

internal class SLeague(val id: String, val path: String, val label: String, val soccer: Boolean)

internal object SportsData {
    private const val TAG = "SportsData"

    private val leagues = listOf(
        SLeague("mlb", "baseball/mlb", "MLB", false),
        SLeague("nba", "basketball/nba", "NBA", false),
        SLeague("mex.1", "soccer/mex.1", "Liga MX", true),
        SLeague("eng.1", "soccer/eng.1", "Premier League", true),
        SLeague("esp.1", "soccer/esp.1", "LaLiga", true),
        SLeague("ita.1", "soccer/ita.1", "Serie A", true),
        SLeague("ger.1", "soccer/ger.1", "Bundesliga", true),
        SLeague("fra.1", "soccer/fra.1", "Ligue 1", true),
        SLeague("usa.1", "soccer/usa.1", "MLS", true),
        SLeague("uefa.champions", "soccer/uefa.champions", "Champions League", true),
        SLeague("conmebol.libertadores", "soccer/conmebol.libertadores", "Libertadores", true),
        SLeague("fifa.world", "soccer/fifa.world", "World Cup", true)
    )

    private const val BASE = "https://site.api.espn.com/apis/site/v2/sports/"
    private const val INDEX_MS = 7 * 24 * 60 * 60_000L

    private val pool = Executors.newSingleThreadExecutor()

    // Diagnóstico: /sdcard/MiLauncher/sports_log.txt (el hilo es único)
    private val dbg = StringBuilder()
    @Volatile private var lastErr = ""

    private fun d(msg: String) {
        dbg.append(msg).append('\n')
    }

    private fun flushLog() {
        try {
            val dir = File(android.os.Environment.getExternalStorageDirectory(), "MiLauncher")

            if (dir.isDirectory) {
                File(dir, "sports_log.txt").writeText(
                    SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "\n" + dbg
                )
            }
        } catch (e: Throwable) {
        }
    }

    @Volatile private var index: List<STeam>? = null
    @Volatile private var indexAt = 0L

    private class Entry(val at: Long, val game: SGame?)

    private val games = LruCache<String, Entry>(30)
    private val tried = ConcurrentHashMap<String, Long>()

    // liga -> (hora, partidos)
    private val boards = HashMap<String, Pair<Long, List<SBoardEvent>>>()

    fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    // Clave de lo escrito, o null si no puede ser un equipo
    fun keyOf(raw: String): String? {
        val k = norm(raw)

        if (k.length < 3 || k.length > 30) return null
        if (k.count { it in 'a'..'z' } < 3) return null

        return k
    }

    // Resultado reciente (null = hay que pedirlo). game puede ser null = sin partido
    fun fresh(key: String): Pair<Boolean, SGame?>? {
        val e = synchronized(games) { games.get(key) } ?: return null

        val ttl = when {
            e.game?.state == "in" -> 25_000L
            e.game == null -> 10 * 60_000L
            else -> 5 * 60_000L
        }

        return if (System.currentTimeMillis() - e.at > ttl) null else Pair(true, e.game)
    }

    fun request(key: String, dir: File?, wanted: () -> Boolean, onDone: () -> Unit) {
        val now = System.currentTimeMillis()
        val last = tried[key]

        if (last != null && (last == Long.MAX_VALUE || now - last < 15_000L)) return

        tried[key] = Long.MAX_VALUE

        pool.execute {
            var ok = false

            dbg.setLength(0)
            d("Consulta: \"" + key + "\"")

            try {
                if (!wanted()) d("Cancelada: ya no es lo que está escrito")

                if (wanted()) {
                    val all = loadIndex(dir)
                    val teams = all.filter { matches(it, key) }.take(6)

                    d("Equipos en el índice: " + all.size)
                    d("Coincidencias: " + (if (teams.isEmpty()) "ninguna" else teams.joinToString { it.league.id + "/" + it.id + " " + it.names.firstOrNull() }))

                    var best: SGame? = null
                    var bestScore = Long.MAX_VALUE

                    for (lg in teams.map { it.league }.distinct()) {
                        val ids = teams.filter { it.league === lg }.map { it.id }.toSet()

                        val evs = board(lg)

                        d("Marcador " + lg.id + ": " + evs.size + " partidos; equipos buscados: " + ids.joinToString())

                        for (ev in evs) {
                            if (ev.homeId !in ids && ev.awayId !in ids) continue

                            val sc = rank(ev.game)

                            if (sc < bestScore) {
                                bestScore = sc
                                best = ev.game
                            }
                        }
                    }

                    d(
                        "Elegido: " + (if (best == null) "ningún partido en la ventana" else
                            best.left.name + " " + best.left.score + " - " + best.right.score + " " +
                                best.right.name + " [" + best.state + "] " + best.status)
                    )

                    synchronized(games) { games.put(key, Entry(System.currentTimeMillis(), best)) }

                    ok = true
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Deportes: " + e.message)
                d("ERROR: " + e)
            }

            flushLog()

            if (ok) {
                tried.remove(key)
                onDone()
            } else {
                tried[key] = System.currentTimeMillis()
            }
        }
    }

    // En vivo primero; después el más cercano en el tiempo (a igualdad, el próximo)
    private fun rank(g: SGame): Long {
        if (g.state == "in") return 0L

        val d = Math.abs(g.whenMs - System.currentTimeMillis()) / 60_000L

        return 1L + d + (if (g.state == "post") 500L else 0L)
    }

    private fun matches(t: STeam, q: String): Boolean {
        if (t.abbr.length >= 3 && t.abbr == q) return true

        for (n in t.names) {
            if (n == q) return true
            if (q.length >= 5 && n.startsWith(q)) return true
        }

        return false
    }

    // ── Índice de equipos ──

    private fun loadIndex(dir: File?): List<STeam> {
        val now = System.currentTimeMillis()

        index?.let { if (now - indexAt < INDEX_MS) return it }

        val f = if (dir != null) File(dir, "sports_index.json") else null

        if (f != null && f.isFile && now - f.lastModified() < INDEX_MS) {
            try {
                val list = readIndex(f.readText())

                if (list.isNotEmpty()) {
                    index = list
                    indexAt = f.lastModified()

                    return list
                }
            } catch (e: Throwable) {
            }
        }

        val arr = JSONArray()
        val out = ArrayList<STeam>()

        for (lg in leagues) {
            try {
                val body = get(BASE + lg.path + "/teams?limit=500")

                if (body == null) {
                    d("Equipos " + lg.id + ": falló (" + lastErr + ")")

                    continue
                }
                val teams = JSONObject(body)
                    .getJSONArray("sports").getJSONObject(0)
                    .getJSONArray("leagues").getJSONObject(0)
                    .getJSONArray("teams")

                for (i in 0 until teams.length()) {
                    val t = teams.getJSONObject(i).optJSONObject("team") ?: continue
                    val names = listOf("displayName", "shortDisplayName", "nickname", "location")
                        .map { norm(t.optString(it, "")) }
                        .filter { it.isNotEmpty() }
                        .distinct()

                    val abbr = norm(t.optString("abbreviation", ""))

                    arr.put(
                        JSONObject()
                            .put("l", lg.id)
                            .put("i", t.optString("id", ""))
                            .put("n", JSONArray(names))
                            .put("a", abbr)
                    )

                    out.add(STeam(lg, t.optString("id", ""), names, abbr))
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Equipos " + lg.id + ": " + e.message)
                d("Equipos " + lg.id + ": error " + e)
            }
        }

        if (out.isEmpty()) throw IllegalStateException("sin lista de equipos")

        try {
            f?.writeText(arr.toString())
        } catch (e: Throwable) {
        }

        index = out
        indexAt = now

        return out
    }

    private fun readIndex(txt: String): List<STeam> {
        val arr = JSONArray(txt)
        val out = ArrayList<STeam>()

        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val lg = leagues.firstOrNull { it.id == o.getString("l") } ?: continue
            val na = o.getJSONArray("n")

            out.add(
                STeam(
                    lg,
                    o.getString("i"),
                    (0 until na.length()).map { na.getString(it) },
                    o.optString("a", "")
                )
            )
        }

        return out
    }

    // ── Marcadores ──

    private fun board(lg: SLeague): List<SBoardEvent> {
        val now = System.currentTimeMillis()

        synchronized(boards) {
            boards[lg.id]?.let { (at, list) ->
                val live = list.any { it.game.state == "in" }

                if (now - at < (if (live) 20_000L else 4 * 60_000L)) return list
            }
        }

        val fmt = SimpleDateFormat("yyyyMMdd", Locale.US)

        fmt.timeZone = TimeZone.getTimeZone("UTC")

        val from = fmt.format(Date(now - 24 * 3600_000L))
        val to = fmt.format(Date(now + 7 * 24 * 3600_000L))

        // Varias formas de pedirlo, de la más completa a la más simple
        val base = BASE + lg.path + "/scoreboard"

        val urls = listOf(
            base + "?dates=" + from + "-" + to,
            base + "?dates=" + from + "-" + to + "&limit=300",
            base
        )

        var body: String? = null

        for (u in urls) {
            body = try {
                get(u)
            } catch (e: Throwable) {
                lastErr = e.toString()

                null
            }

            if (body != null) {
                d("Marcador " + lg.id + ": OK con " + u.removePrefix(BASE))

                break
            }

            d("Marcador " + lg.id + ": falló " + u.removePrefix(BASE) + " -> " + lastErr)
        }

        if (body == null) throw IllegalStateException("sin marcador " + lg.id + " (" + lastErr + ")")

        val list = parseBoard(lg, body)

        synchronized(boards) { boards[lg.id] = Pair(now, list) }

        return list
    }

    private fun parseBoard(lg: SLeague, body: String): List<SBoardEvent> {
        val root = JSONObject(body)
        val evs = root.optJSONArray("events") ?: return emptyList()
        val out = ArrayList<SBoardEvent>()
        val leagueLogos = leagueLogos(lg, root)

        for (i in 0 until evs.length()) {
            try {
                val e = evs.getJSONObject(i)
                val comp = e.getJSONArray("competitions").getJSONObject(0)
                val cs = comp.getJSONArray("competitors")

                var home: JSONObject? = null
                var away: JSONObject? = null

                for (j in 0 until cs.length()) {
                    val c = cs.getJSONObject(j)

                    if (c.optString("homeAway") == "home") home = c else away = c
                }

                if (home == null || away == null) continue

                val st = e.optJSONObject("status")?.optJSONObject("type")
                val state = st?.optString("state", "pre") ?: "pre"
                val status = st?.optString("shortDetail", "") ?: ""

                val hs = side(home)
                val aws = side(away)

                // Béisbol y NBA: visitante a la izquierda; fútbol: local
                val left = if (lg.soccer) hs else aws
                val right = if (lg.soccer) aws else hs

                var link = ""
                val links = e.optJSONArray("links")

                if (links != null && links.length() > 0) {
                    link = links.getJSONObject(0).optString("href", "")
                }

                out.add(
                    SBoardEvent(
                        SGame(
                            lg.label, state, status, parseDate(e.optString("date", "")),
                            left, right, link,
                            e.optString("id", ""), lg.path, lg.soccer, leagueLogos
                        ),
                        home.optJSONObject("team")?.optString("id", "") ?: "",
                        away.optJSONObject("team")?.optString("id", "") ?: ""
                    )
                )
            } catch (ex: Throwable) {
            }
        }

        return out
    }

    // Icono de la liga: variante oscura primero (la tarjeta es oscura), luego la normal
    private fun leagueLogos(lg: SLeague, root: JSONObject): List<String> {
        val dark = ArrayList<String>()
        val normal = ArrayList<String>()

        try {
            val logos = root.optJSONArray("leagues")?.optJSONObject(0)?.optJSONArray("logos")

            if (logos != null) {
                for (i in 0 until logos.length()) {
                    val o = logos.getJSONObject(i)
                    val href = o.optString("href", "")

                    if (href.isEmpty()) continue

                    val rel = o.optJSONArray("rel")
                    var isDark = false

                    if (rel != null) {
                        for (k in 0 until rel.length()) {
                            if (rel.optString(k) == "dark") isDark = true
                        }
                    }

                    if (isDark) dark.add(href) else normal.add(href)
                }
            }
        } catch (e: Throwable) {
        }

        val out = ArrayList<String>()

        out.addAll(dark)
        out.addAll(normal)

        // Respaldo para ligas que no traen logo en el marcador
        if (out.isEmpty() && (lg.id == "mlb" || lg.id == "nba")) {
            out.add("https://a.espncdn.com/i/teamlogos/leagues/500-dark/" + lg.id + ".png")
            out.add("https://a.espncdn.com/i/teamlogos/leagues/500/" + lg.id + ".png")
        }

        return out
    }

    private fun side(c: JSONObject): SSide {
        val t = c.optJSONObject("team")
        val name = t?.let { o ->
            o.optString("shortDisplayName", "").ifEmpty { o.optString("displayName", "") }
        } ?: ""

        var score = ""
        val raw = c.opt("score")

        score = when (raw) {
            is JSONObject -> raw.optString("displayValue", "")
            null -> ""
            else -> raw.toString()
        }

        val rec = c.optJSONArray("records")?.optJSONObject(0)?.optString("summary", "") ?: ""
        val logo = t?.optString("logo", "") ?: ""
        val logos = ArrayList<String>()

        // Variante para fondo oscuro; si no existe se usa la normal
        if (logo.contains("/teamlogos/") && logo.contains("/500/")) {
            logos.add(logo.replace("/500/", "/500-dark/"))
        }

        if (logo.isNotEmpty()) logos.add(logo)

        return SSide(name, rec, score, logos)
    }

    private fun parseDate(s: String): Long {
        for (p in listOf("yyyy-MM-dd'T'HH:mm'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")) {
            try {
                val f = SimpleDateFormat(p, Locale.US)

                f.timeZone = TimeZone.getTimeZone("UTC")

                return f.parse(s)?.time ?: continue
            } catch (e: Throwable) {
            }
        }

        return 0L
    }

    private fun get(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection

        c.connectTimeout = 6000
        c.readTimeout = 10000
        c.setRequestProperty("User-Agent", "Mozilla/5.0")

        return try {
            if (c.responseCode == 200) {
                c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            } else {
                val snip = try {
                    c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) }?.take(200) ?: ""
                } catch (e: Throwable) {
                    ""
                }

                lastErr = "HTTP " + c.responseCode + " " + snip

                null
            }
        } finally {
            c.disconnect()
        }
    }
}

// Escudos: se descargan una vez y se guardan en memoria
internal object SportsImg {
    private val cache = LruCache<String, Bitmap>(80)
    private val loading = ConcurrentHashMap.newKeySet<String>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val pool = Executors.newFixedThreadPool(2)

    fun get(urls: List<String>, onLoaded: () -> Unit): Bitmap? {
        if (urls.isEmpty()) return null

        val key = urls[0]

        synchronized(cache) { cache.get(key) }?.let { return it }

        val f = failedAt[key]

        if (f != null && System.currentTimeMillis() - f < 60_000L) return null

        if (loading.add(key)) {
            pool.execute {
                var bmp: Bitmap? = null

                for (u in urls) {
                    bmp = fetch(u)

                    if (bmp != null) break
                }

                if (bmp != null) {
                    synchronized(cache) { cache.put(key, bmp) }
                    failedAt.remove(key)
                } else {
                    failedAt[key] = System.currentTimeMillis()
                }

                loading.remove(key)

                if (bmp != null) onLoaded()
            }
        }

        return null
    }

    // Android bloquea http:// sin cifrar y ESPN a veces lo entrega así (o con "//")
    private fun fixUrl(u: String): String = when {
        u.startsWith("//") -> "https:$u"
        u.startsWith("http://") -> "https://" + u.removePrefix("http://")
        else -> u
    }

    private fun fetch(url0: String): Bitmap? {
        val url = fixUrl(url0.trim())

        return try {
            val c = URL(url).openConnection() as HttpURLConnection

            c.connectTimeout = 6000
            c.readTimeout = 10000
            c.instanceFollowRedirects = true
            // Navegador completo: Wikipedia/Wikimedia (foto de respaldo) y
            // algunos CDN rechazan un "Mozilla/5.0" a secas
            c.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
            )
            c.setRequestProperty("Accept", "image/*")

            try {
                if (c.responseCode != 200) return null

                val bytes = c.inputStream.use { it.readBytes() }
                val o = BitmapFactory.Options()

                o.inJustDecodeBounds = true
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)

                var sample = 1

                while (o.outWidth / (sample * 2) >= 200) sample *= 2

                val o2 = BitmapFactory.Options()

                o2.inSampleSize = sample

                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o2)
            } finally {
                c.disconnect()
            }
        } catch (e: Throwable) {
            null
        }
    }
}
