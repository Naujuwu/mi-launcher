package com.mio.launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.text.Html
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/*
 * Secciones "Websites" e "Images" del Spotlight (como en iOS).
 *
 * Sin claves de API:
 *   - Websites: DuckDuckGo (html.duckduckgo.com); si falla, Wikipedia.
 *   - Images:   Bing Images, DuckDuckGo Images, Wikimedia Commons y Openverse
 *               (se prueban en ese orden hasta juntar suficientes imágenes).
 * Lo escrito en la barra se envía a esos servicios.
 * Diagnóstico: /sdcard/MiLauncher/web_log.txt (si la carpeta existe).
 */

internal class SSite(
    val title: String,
    val snippet: String,
    val url: String,
    val host: String,
    val path: String
) {
    @Volatile var icon: Bitmap? = null

    // Imagen de la página (og:image), como la miniatura de iOS
    @Volatile var thumb: Bitmap? = null
}

internal class SImage(
    val thumbUrl: String,
    val pageUrl: String
) {
    @Volatile var bmp: Bitmap? = null
}

private const val WEB_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

private fun webGet(url: String, referer: String? = null, maxBytes: Int = 2_500_000): ByteArray? {
    val c = URL(url).openConnection() as HttpURLConnection

    c.connectTimeout = 6000
    c.readTimeout = 8000
    c.instanceFollowRedirects = true
    c.setRequestProperty("User-Agent", WEB_UA)
    c.setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag())

    if (referer != null) c.setRequestProperty("Referer", referer)

    return try {
        if (c.responseCode != 200) {
            null
        } else {
            val bytes = c.inputStream.use { it.readBytes() }

            if (bytes.size > maxBytes) null else bytes
        }
    } finally {
        c.disconnect()
    }
}

private fun webText(url: String, referer: String? = null): String? =
    webGet(url, referer)?.toString(Charsets.UTF_8)

private fun plain(html: String): String =
    Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).toString()
        .replace('\u00A0', ' ')
        .replace(Regex("\\s+"), " ")
        .trim()

private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

private val webLogLock = Any()

private fun wlog(msg: String) {
    try {
        synchronized(webLogLock) {
            val d = File(Environment.getExternalStorageDirectory(), "MiLauncher")

            if (!d.isDirectory) return

            val f = File(d, "web_log.txt")
            val old = if (f.isFile) f.readLines().takeLast(59) else emptyList()

            f.writeText(
                (old + (SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "  " + msg))
                    .joinToString("\n") + "\n"
            )
        }
    } catch (e: Throwable) {
    }
}

private fun siteOf(title: String, snippet: String, url: String): SSite? {
    val u = try {
        Uri.parse(url)
    } catch (e: Throwable) {
        return null
    }

    val host = (u.host ?: return null).removePrefix("www.")

    val segs = (u.pathSegments ?: emptyList()).filter { it.isNotEmpty() }.take(2)

    val path = if (segs.isEmpty()) "" else " \u203A " + segs.joinToString(" \u203A ") {
        Uri.decode(it).take(24)
    }

    if (title.isBlank()) return null

    return SSite(title, snippet, url, host, path)
}

internal object WebData {
    private val siteCache = LruCache<String, Pair<Long, List<SSite>>>(30)
    private val imgCache = LruCache<String, Pair<Long, List<SImage>>>(30)
    private val iconMem = ConcurrentHashMap<String, Bitmap>()
    private val relCache = LruCache<String, Pair<Long, List<String>>>(30)
    private val relTried = ConcurrentHashMap<String, Long>()

    private val siteTried = ConcurrentHashMap<String, Long>()
    private val imgTried = ConcurrentHashMap<String, Long>()

    private val sitePool = Executors.newSingleThreadExecutor()
    private val imgPool = Executors.newFixedThreadPool(2)
    private val thumbPool = Executors.newFixedThreadPool(3)

    private const val RETRY_MS = 30_000L
    private const val FRESH_MS = 60 * 60_000L

    fun sites(key: String): List<SSite>? = synchronized(siteCache) {
        siteCache.get(key)
            ?.takeIf { System.currentTimeMillis() - it.first < FRESH_MS }
            ?.second
    }

    fun images(key: String): List<SImage>? = synchronized(imgCache) {
        imgCache.get(key)
            ?.takeIf { System.currentTimeMillis() - it.first < FRESH_MS }
            ?.second
    }

    // wanted() dice si la búsqueda sigue siendo la misma; onDone se llama desde
    // otro hilo cada vez que hay algo nuevo (lista, iconos)
    fun requestSites(key: String, query: String, wanted: () -> Boolean, onDone: () -> Unit) {
        val now = System.currentTimeMillis()
        val last = siteTried[key]

        if (last != null && (last == Long.MAX_VALUE || now - last < RETRY_MS)) return

        siteTried[key] = Long.MAX_VALUE

        sitePool.execute {
            var list: List<SSite>? = null

            try {
                if (wanted()) list = loadSites(query)
            } catch (e: Throwable) {
            }

            val got = list

            if (got != null && got.isNotEmpty()) {
                synchronized(siteCache) {
                    siteCache.put(key, Pair(System.currentTimeMillis(), got))
                }

                siteTried.remove(key)
                onDone()

                // Imagen de cada página (en paralelo)
                for (s in got) {
                    thumbPool.execute {
                        try {
                            if (wanted() && s.thumb == null) {
                                val b = loadThumb(s.url)

                                if (b != null) {
                                    s.thumb = b
                                    onDone()
                                }
                            }
                        } catch (e: Throwable) {
                        }
                    }
                }

                for (s in got) {
                    if (!wanted()) break

                    try {
                        val b = iconMem[s.host] ?: loadIcon(s.host)

                        if (b != null) {
                            iconMem[s.host] = b
                            s.icon = b
                            onDone()
                        }
                    } catch (e: Throwable) {
                    }
                }
            } else {
                siteTried[key] = System.currentTimeMillis()
            }
        }
    }

    fun iconFor(site: SSite): Bitmap? = site.icon ?: iconMem[site.host]

    // ── Related Searches (sugerencias de búsqueda) ──

    fun related(key: String): List<String>? = synchronized(relCache) {
        relCache.get(key)
            ?.takeIf { System.currentTimeMillis() - it.first < FRESH_MS }
            ?.second
    }

    fun requestRelated(key: String, query: String, wanted: () -> Boolean, onDone: () -> Unit) {
        val now = System.currentTimeMillis()
        val last = relTried[key]

        if (last != null && (last == Long.MAX_VALUE || now - last < RETRY_MS)) return

        relTried[key] = Long.MAX_VALUE

        imgPool.execute {
            var list: List<String>? = null

            try {
                if (wanted()) list = loadRelated(query)
            } catch (e: Throwable) {
            }

            val got = list

            if (got != null && got.isNotEmpty()) {
                synchronized(relCache) {
                    relCache.put(key, Pair(System.currentTimeMillis(), got))
                }

                relTried.remove(key)
                onDone()
            } else {
                relTried[key] = System.currentTimeMillis()
            }
        }
    }

    private fun loadRelated(q: String): List<String>? {
        val urls = listOf(
            "https://suggestqueries.google.com/complete/search?client=firefox&q=" + enc(q),
            "https://duckduckgo.com/ac/?type=list&q=" + enc(q)
        )

        for (u in urls) {
            try {
                val body = webText(u) ?: continue
                val arr = JSONArray(body).optJSONArray(1) ?: continue
                val out = ArrayList<String>()

                for (i in 0 until arr.length()) {
                    val t = arr.optString(i).trim()

                    if (t.isNotEmpty() && !t.equals(q, ignoreCase = true) && out.size < 6) {
                        out.add(t)
                    }
                }

                if (out.isNotEmpty()) return out
            } catch (e: Throwable) {
            }
        }

        return null
    }

    // ── Imagen de la página ──

    private val META_TAG = Regex("<meta\\s[^>]*>", RegexOption.IGNORE_CASE)

    private val META_NAME = Regex(
        "(?:property|name)\\s*=\\s*[\"'](og:image|og:image:url|og:image:secure_url|" +
            "twitter:image|twitter:image:src)[\"']",
        RegexOption.IGNORE_CASE
    )

    private val META_CONTENT = Regex(
        "content\\s*=\\s*[\"']([^\"']+)[\"']",
        RegexOption.IGNORE_CASE
    )

    // Solo se lee el principio de la página (la cabecera)
    private fun pageHead(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection

        c.connectTimeout = 5000
        c.readTimeout = 6000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", WEB_UA)

        return try {
            if (c.responseCode != 200) {
                null
            } else {
                val buf = ByteArrayOutputStream()
                val tmp = ByteArray(8192)

                c.inputStream.use {
                    var total = 0

                    while (total < 200_000) {
                        val r = it.read(tmp)

                        if (r < 0) break

                        buf.write(tmp, 0, r)
                        total += r

                        if (String(tmp, 0, r, Charsets.ISO_8859_1).contains("</head>")) break
                    }
                }

                buf.toByteArray().toString(Charsets.UTF_8)
            }
        } finally {
            c.disconnect()
        }
    }

    private fun loadThumb(pageUrl: String): Bitmap? {
        val html = pageHead(pageUrl) ?: return null

        var og: String? = null
        var tw: String? = null

        for (m in META_TAG.findAll(html)) {
            val tag = m.value
            val name = META_NAME.find(tag)?.groupValues?.get(1)?.lowercase() ?: continue
            val content = META_CONTENT.find(tag)?.groupValues?.get(1)
                ?.replace("&amp;", "&") ?: continue

            if (name.startsWith("og:")) {
                if (og == null) og = content
            } else if (tw == null) {
                tw = content
            }
        }

        val ref = og ?: tw ?: return null

        val abs = try {
            URL(URL(pageUrl), ref).toString()
        } catch (e: Throwable) {
            return null
        }

        if (!abs.startsWith("http")) return null

        val bytes = webGet(abs, null, 3_000_000) ?: return null

        val o = BitmapFactory.Options()

        o.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)

        if (o.outWidth <= 0) return null

        var sample = 1

        while (o.outWidth / (sample * 2) >= 300 && o.outHeight / (sample * 2) >= 300) sample *= 2

        val o2 = BitmapFactory.Options()

        o2.inSampleSize = sample

        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o2)
    }

    fun requestImages(key: String, query: String, wanted: () -> Boolean, onDone: () -> Unit) {
        val now = System.currentTimeMillis()
        val last = imgTried[key]

        if (last != null && (last == Long.MAX_VALUE || now - last < RETRY_MS)) return

        imgTried[key] = Long.MAX_VALUE

        imgPool.execute {
            var list: List<SImage>? = null

            try {
                if (wanted()) list = loadImages(query)
            } catch (e: Throwable) {
                wlog("Imágenes: error general " + e)
            }

            val got = list

            if (got != null && got.isNotEmpty()) {
                synchronized(imgCache) {
                    imgCache.put(key, Pair(System.currentTimeMillis(), got))
                }

                imgTried.remove(key)
                onDone()

                for (im in got) {
                    thumbPool.execute {
                        try {
                            if (wanted() && im.bmp == null) {
                                val bytes = webGet(im.thumbUrl, null, 1_500_000)

                                if (bytes != null) {
                                    val o = BitmapFactory.Options()

                                    o.inJustDecodeBounds = true
                                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)

                                    var sample = 1

                                    while (o.outWidth / (sample * 2) >= 360) sample *= 2

                                    val o2 = BitmapFactory.Options()

                                    o2.inSampleSize = sample

                                    im.bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o2)

                                    if (im.bmp != null) onDone()
                                }
                            }
                        } catch (e: Throwable) {
                        }
                    }
                }
            } else {
                imgTried[key] = System.currentTimeMillis()
            }
        }
    }

    // ── Websites ──

    private fun loadSites(q: String): List<SSite>? {
        try {
            val html = webText("https://html.duckduckgo.com/html/?q=" + enc(q))

            if (html != null) {
                val r = parseDdg(html)

                if (r.isNotEmpty()) return r
            }
        } catch (e: Throwable) {
        }

        return loadWikipedia(q)
    }

    private val DDG_LINK = Regex(
        "<a[^>]*class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>",
        RegexOption.DOT_MATCHES_ALL
    )

    private val DDG_SNIP = Regex(
        "class=\"result__snippet\"[^>]*>(.*?)</a>",
        RegexOption.DOT_MATCHES_ALL
    )

    private fun parseDdg(html: String): List<SSite> {
        val out = ArrayList<SSite>()
        val blocks = html.split("class=\"result__a\"")

        // El primer trozo es la cabecera; cada trozo siguiente empieza en un resultado
        for (i in 1 until blocks.size) {
            if (out.size >= 8) break

            val chunk = "<a class=\"result__a\"" + blocks[i]
            val m = DDG_LINK.find(chunk) ?: continue

            var href = m.groupValues[1].replace("&amp;", "&")

            if (href.startsWith("//")) href = "https:$href"

            val real = try {
                Uri.parse(href).getQueryParameter("uddg") ?: href
            } catch (e: Throwable) {
                href
            }

            // Anuncios y enlaces internos
            if (!real.startsWith("http") || real.contains("duckduckgo.com/y.js")) continue

            val snip = DDG_SNIP.find(chunk)?.groupValues?.get(1)?.let { plain(it) } ?: ""

            siteOf(plain(m.groupValues[2]), snip, real)?.let { out.add(it) }
        }

        return out
    }

    private fun loadWikipedia(q: String): List<SSite>? {
        val lang = Locale.getDefault().language.ifEmpty { "en" }

        for (l in listOf(lang, "en").distinct()) {
            try {
                val body = webText(
                    "https://$l.wikipedia.org/w/api.php?action=query&list=search" +
                        "&srsearch=" + enc(q) + "&srlimit=6&utf8=1&format=json"
                ) ?: continue

                val arr = JSONObject(body).optJSONObject("query")?.optJSONArray("search") ?: continue
                val out = ArrayList<SSite>()

                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = o.optString("title")

                    siteOf(
                        title,
                        plain(o.optString("snippet")),
                        "https://$l.wikipedia.org/wiki/" + enc(title.replace(' ', '_'))
                    )?.let { out.add(it) }
                }

                if (out.isNotEmpty()) return out
            } catch (e: Throwable) {
            }
        }

        return null
    }

    private fun loadIcon(host: String): Bitmap? {
        val urls = listOf(
            "https://icons.duckduckgo.com/ip3/$host.ico",
            "https://www.google.com/s2/favicons?domain=$host&sz=128"
        )

        for (u in urls) {
            try {
                val bytes = webGet(u, null, 400_000) ?: continue
                val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

                if (b != null && b.width >= 16) return b
            } catch (e: Throwable) {
            }
        }

        return null
    }

    // ── Images ──

    // Se prueban varias fuentes en orden hasta juntar al menos 8 imágenes
    private fun loadImages(q: String): List<SImage>? {
        val out = ArrayList<SImage>()
        val seen = HashSet<String>()

        val sources = listOf<Pair<String, () -> List<SImage>>>(
            "Bing" to { loadBingImages(q) },
            "DuckDuckGo" to { loadDdgImages(q) },
            "Commons" to { loadCommonsSmart(q) },
            "Openverse" to { loadOpenverse(q) }
        )

        for ((name, fn) in sources) {
            if (out.size >= 8) break

            try {
                val r = fn()

                wlog("Imágenes \"" + q + "\" · " + name + ": " + r.size)

                for (im in r) {
                    if (out.size >= 14) break

                    if (seen.add(im.thumbUrl)) out.add(im)
                }
            } catch (e: Throwable) {
                wlog("Imágenes \"" + q + "\" · " + name + ": error " + e)
            }
        }

        return out.ifEmpty { null }
    }

    private fun htmlAttr(s: String): String =
        s.replace("&quot;", "\"").replace("&amp;", "&").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">")

    // Bing Images (fragmento HTML; cada imagen trae un JSON en el atributo m="...")
    private fun loadBingImages(q: String): List<SImage> {
        val html = webText(
            "https://www.bing.com/images/async?q=" + enc(q) +
                "&first=0&count=35&mmasync=1&adlt=moderate",
            "https://www.bing.com/"
        ) ?: run {
            wlog("Bing: sin respuesta (HTTP distinto de 200)")

            return emptyList()
        }

        val out = ArrayList<SImage>()

        for (m in Regex("\\sm=\"(\\{.*?\\})\"").findAll(html)) {
            if (out.size >= 14) break

            try {
                val o = JSONObject(htmlAttr(m.groupValues[1]))
                val t = o.optString("turl")

                if (t.startsWith("http")) {
                    out.add(SImage(t, o.optString("purl").ifEmpty { o.optString("murl") }))
                }
            } catch (e: Throwable) {
            }
        }

        return out
    }

    private fun loadDdgImages(q: String): List<SImage> {
        val page = webText("https://duckduckgo.com/?q=" + enc(q) + "&iax=images&ia=images")
            ?: return emptyList()

        val vqd = Regex("vqd=[\"']?([\\d-]+)").find(page)?.groupValues?.get(1)
            ?: return emptyList()

        val body = webText(
            "https://duckduckgo.com/i.js?l=us-en&o=json&q=" + enc(q) +
                "&vqd=" + vqd + "&f=,,,,,&p=1",
            "https://duckduckgo.com/"
        ) ?: return emptyList()

        val arr = JSONObject(body).optJSONArray("results") ?: return emptyList()
        val out = ArrayList<SImage>()

        for (i in 0 until arr.length()) {
            if (out.size >= 14) break

            val o = arr.optJSONObject(i) ?: continue
            val th = o.optString("thumbnail")

            if (th.startsWith("http")) {
                out.add(SImage(th, o.optString("url").ifEmpty { o.optString("image") }))
            }
        }

        return out
    }

    // Wikipedia resuelve lo escrito a un título ("heung min" -> "Son Heung-min")
    // y con ese título se buscan fotos en Commons
    private fun resolveTitle(q: String): String? {
        val lang = Locale.getDefault().language.ifBlank { "en" }

        for (lg in (if (lang == "en") listOf("en") else listOf(lang, "en"))) {
            try {
                val body = webText(
                    "https://" + lg + ".wikipedia.org/w/api.php?action=query&list=search" +
                        "&srsearch=" + enc(q) + "&srlimit=1&format=json"
                ) ?: continue

                val t = JSONObject(body).optJSONObject("query")
                    ?.optJSONArray("search")?.optJSONObject(0)?.optString("title")

                if (!t.isNullOrBlank()) return t
            } catch (e: Throwable) {
            }
        }

        return null
    }

    private fun loadCommonsSmart(q: String): List<SImage> {
        val title = resolveTitle(q)

        if (title != null) {
            val r = commonsSearch(title)

            if (r.isNotEmpty()) return r
        }

        return commonsSearch(q)
    }

    private fun commonsSearch(term: String): List<SImage> {
        val body = webText(
            "https://commons.wikimedia.org/w/api.php?action=query&generator=search" +
                "&gsrsearch=" + enc("filetype:bitmap " + term) +
                "&gsrnamespace=6&gsrlimit=30" +
                "&prop=imageinfo&iiprop=url|mime&iiurlwidth=360&format=json"
        ) ?: return emptyList()

        val pages = JSONObject(body).optJSONObject("query")?.optJSONObject("pages")
            ?: return emptyList()

        val list = ArrayList<JSONObject>()
        val keys = pages.keys()

        while (keys.hasNext()) {
            pages.optJSONObject(keys.next())?.let { list.add(it) }
        }

        list.sortBy { it.optInt("index", 99) }

        val out = ArrayList<SImage>()

        for (p in list) {
            if (out.size >= 14) break

            val ii = p.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
            val mime = ii.optString("mime")

            if (mime != "image/jpeg" && mime != "image/png" && mime != "image/webp") continue

            val th = ii.optString("thumburl")

            if (th.startsWith("http")) {
                out.add(SImage(th, ii.optString("descriptionurl")))
            }
        }

        return out
    }

    // Openverse: imágenes con licencia abierta, sin clave
    private fun loadOpenverse(q: String): List<SImage> {
        val body = webText(
            "https://api.openverse.org/v1/images/?q=" + enc(q) + "&page_size=20&mature=false"
        ) ?: return emptyList()

        val arr = JSONObject(body).optJSONArray("results") ?: return emptyList()
        val out = ArrayList<SImage>()

        for (i in 0 until arr.length()) {
            if (out.size >= 14) break

            val o = arr.optJSONObject(i) ?: continue
            val th = o.optString("thumbnail")

            if (th.startsWith("http")) {
                out.add(SImage(th, o.optString("foreign_landing_url").ifEmpty { o.optString("url") }))
            }
        }

        return out
    }
}
