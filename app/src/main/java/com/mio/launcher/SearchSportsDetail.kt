package com.mio.launcher

import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// Segunda fase del Top Hit de deportes: pantalla de detalle del partido
// (marcador, tabla por entradas/cuartos, estadio y estadísticas de jugadores).
// Datos: endpoint "summary" de ESPN (sin clave, no oficial).

internal class SPlayerRow(
    val name: String,
    val photo: String,
    val vals: List<String>
)

internal class SPlayerTable(
    val title: String,
    val head: String,
    val cols: List<String>,
    val rows: List<SPlayerRow>
)

internal class SGameDetail(
    val state: String,
    val status: String,
    val leftScore: String,
    val rightScore: String,
    // Tabla: encabezados (entradas/cuartos + totales) y valores por equipo
    val heads: List<String>,
    val leftVals: List<String>,
    val rightVals: List<String>,
    val boldTail: Int,
    val venue: String,
    val watch: String,
    val tables: List<SPlayerTable>
)

internal object GameDetail {
    private const val BASE = "https://site.api.espn.com/apis/site/v2/sports/"

    private val cache = LruCache<String, Pair<Long, SGameDetail>>(12)
    private val tried = ConcurrentHashMap<String, Long>()
    private val pool = Executors.newSingleThreadExecutor()

    private const val RETRY_MS = 20_000L

    fun cached(id: String): SGameDetail? = synchronized(cache) { cache.get(id)?.second }

    private fun freshEnough(id: String): Boolean = synchronized(cache) {
        val e = cache.get(id) ?: return false
        val ttl = if (e.second.state == "in") 20_000L else 5 * 60_000L

        System.currentTimeMillis() - e.first < ttl
    }

    // wanted() dice si el detalle sigue abierto; onDone se llama desde otro hilo
    fun request(g: SGame, wanted: () -> Boolean, onDone: () -> Unit) {
        if (g.id.isEmpty() || freshEnough(g.id)) return

        val now = System.currentTimeMillis()
        val last = tried[g.id]

        if (last != null && (last == Long.MAX_VALUE || now - last < RETRY_MS)) return

        tried[g.id] = Long.MAX_VALUE

        pool.execute {
            var d: SGameDetail? = null

            try {
                if (wanted()) d = load(g)
            } catch (e: Throwable) {
            }

            val got = d

            if (got != null) {
                synchronized(cache) { cache.put(g.id, Pair(System.currentTimeMillis(), got)) }

                tried.remove(g.id)
                onDone()
            } else {
                tried[g.id] = System.currentTimeMillis()
            }
        }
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
                null
            }
        } finally {
            c.disconnect()
        }
    }

    private fun competitor(arr: JSONArray?, homeAway: String): JSONObject? {
        if (arr == null) return null

        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue

            if (c.optString("homeAway") == homeAway) return c
        }

        return null
    }

    private fun scoreOf(c: JSONObject?): String {
        val raw = c?.opt("score") ?: return ""

        return if (raw is JSONObject) raw.optString("displayValue", "") else raw.toString()
    }

    private fun lines(c: JSONObject?): List<String> {
        val ls = c?.optJSONArray("linescores") ?: return emptyList()
        val out = ArrayList<String>()

        for (i in 0 until ls.length()) {
            val o = ls.optJSONObject(i)

            out.add(o?.optString("displayValue", "") ?: "")
        }

        return out
    }

    // Estadística de un equipo en el boxscore (hits, errores...)
    private fun teamStat(root: JSONObject, homeAway: String, c: JSONObject?, names: Set<String>): String {
        c?.let {
            for (n in names) {
                if (it.has(n)) return it.opt(n).toString()
            }
        }

        val teams = root.optJSONObject("boxscore")?.optJSONArray("teams") ?: return ""

        for (i in 0 until teams.length()) {
            val t = teams.optJSONObject(i) ?: continue

            if (t.optString("homeAway") != homeAway) continue

            val st = t.optJSONArray("statistics") ?: continue

            for (k in 0 until st.length()) {
                val o = st.optJSONObject(k) ?: continue

                if (o.optString("name").lowercase() in names ||
                    o.optString("abbreviation").lowercase() in names
                ) {
                    return o.optString("displayValue", "")
                }
            }
        }

        return ""
    }

    private fun load(g: SGame): SGameDetail? {
        val body = get(BASE + g.path + "/summary?event=" + g.id) ?: return null
        val root = JSONObject(body)

        val comp = root.optJSONObject("header")
            ?.optJSONArray("competitions")?.optJSONObject(0)

        val tp = comp?.optJSONObject("status")?.optJSONObject("type")
        val state = tp?.optString("state", g.state) ?: g.state
        val status = tp?.optString("shortDetail", g.status) ?: g.status

        val comps = comp?.optJSONArray("competitors")
        val home = competitor(comps, "home")
        val away = competitor(comps, "away")

        val leftHa = if (g.soccer) "home" else "away"
        val rightHa = if (g.soccer) "away" else "home"

        val lc = if (g.soccer) home else away
        val rc = if (g.soccer) away else home

        val baseball = g.path.startsWith("baseball")
        val basketball = g.path.startsWith("basketball")

        val heads = ArrayList<String>()
        val lv = ArrayList<String>()
        val rv = ArrayList<String>()
        var tail = 0

        if (baseball || basketball) {
            val l1 = lines(lc)
            val l2 = lines(rc)
            val n = maxOf(l1.size, l2.size, if (baseball) 9 else 4)

            for (i in 0 until n) {
                heads.add((i + 1).toString())
                lv.add(l1.getOrElse(i) { "" })
                rv.add(l2.getOrElse(i) { "" })
            }

            if (baseball) {
                heads.addAll(listOf("R", "H", "E"))

                lv.add(scoreOf(lc))
                lv.add(teamStat(root, leftHa, lc, setOf("hits", "h")))
                lv.add(teamStat(root, leftHa, lc, setOf("errors", "e")))

                rv.add(scoreOf(rc))
                rv.add(teamStat(root, rightHa, rc, setOf("hits", "h")))
                rv.add(teamStat(root, rightHa, rc, setOf("errors", "e")))

                tail = 3
            } else {
                heads.add("T")
                lv.add(scoreOf(lc))
                rv.add(scoreOf(rc))

                tail = 1
            }
        }

        // Estadio
        val venueObj = root.optJSONObject("gameInfo")?.optJSONObject("venue")
        val vName = venueObj?.optString("fullName", "") ?: ""
        val vCity = venueObj?.optJSONObject("address")?.optString("city", "") ?: ""

        val venue = listOf(vName, vCity).filter { it.isNotEmpty() }.joinToString(" - ")

        // Dónde verlo
        var watch = ""

        for (arr in listOf(comp?.optJSONArray("broadcasts"), root.optJSONArray("broadcasts"))) {
            val b = arr?.optJSONObject(0) ?: continue

            watch = b.optJSONObject("media")?.optString("shortName", "")?.ifEmpty { null }
                ?: b.optString("shortName", "")

            if (watch.isNotEmpty()) break
        }

        // Jugadores
        val tables = ArrayList<SPlayerTable>()

        if (baseball || basketball) {
            val want = if (baseball) listOf("AB", "R", "H", "RBI") else listOf("MIN", "PTS", "REB", "AST")
            val head = if (baseball) "BATTERS" else "PLAYERS"
            val maxRows = if (baseball) 9 else 8

            val players = root.optJSONObject("boxscore")?.optJSONArray("players")

            val leftId = lc?.optJSONObject("team")?.optString("id", "") ?: ""
            val rightId = rc?.optJSONObject("team")?.optString("id", "") ?: ""

            for (id in listOf(leftId, rightId)) {
                if (players == null || id.isEmpty()) continue

                for (i in 0 until players.length()) {
                    val p = players.optJSONObject(i) ?: continue
                    val team = p.optJSONObject("team")

                    if (team?.optString("id") != id) continue

                    val st = p.optJSONArray("statistics")?.optJSONObject(0) ?: continue
                    val labels = st.optJSONArray("labels") ?: continue
                    val idx = ArrayList<Int>()
                    val cols = ArrayList<String>()

                    for (w in want) {
                        for (k in 0 until labels.length()) {
                            if (labels.optString(k) == w) {
                                idx.add(k)
                                cols.add(w)

                                break
                            }
                        }
                    }

                    if (cols.isEmpty()) continue

                    val ath = st.optJSONArray("athletes") ?: continue
                    val rows = ArrayList<SPlayerRow>()

                    for (k in 0 until ath.length()) {
                        if (rows.size >= maxRows) break

                        val a = ath.optJSONObject(k) ?: continue
                        val stats = a.optJSONArray("stats") ?: continue

                        if (stats.length() == 0) continue

                        val info = a.optJSONObject("athlete")
                        val name = info?.optString("shortName", "")?.ifEmpty { null }
                            ?: info?.optString("displayName", "") ?: ""

                        if (name.isEmpty()) continue

                        rows.add(
                            SPlayerRow(
                                name,
                                info?.optJSONObject("headshot")?.optString("href", "") ?: "",
                                idx.map { stats.optString(it, "-") }
                            )
                        )
                    }

                    if (rows.isNotEmpty()) {
                        tables.add(
                            SPlayerTable(
                                "Player Stats - " + (team?.optString("displayName", "") ?: ""),
                                head, cols, rows
                            )
                        )
                    }

                    break
                }
            }
        }

        return SGameDetail(
            state, status, scoreOf(lc), scoreOf(rc),
            heads, lv, rv, tail, venue, watch, tables
        )
    }
}
