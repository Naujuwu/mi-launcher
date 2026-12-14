package com.mio.launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.text.Html
import android.util.LruCache
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/*
 * Secciones "Websites" e "Images" del Spotlight (como en iOS).
 *
 * Sin claves de API:
 *   - Websites: DuckDuckGo (html.duckduckgo.com); si falla, Wikipedia.
 *   - Images:   DuckDuckGo Images; si falla, Wikimedia Commons.
 * Lo escrito en la barra se envía a esos servicios.
 */

internal class SSite(
    val title: String,
    val snippet: String,
    val url: String,
    val host: String,
    val path: String
) {
    @Volatile var icon: Bitmap? = null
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

    private fun loadImages(q: String): List<SImage>? {
        try {
            val r = loadDdgImages(q)

            if (r.isNotEmpty()) return r
        } catch (e: Throwable) {
        }

        return loadCommons(q)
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

    private fun loadCommons(q: String): List<SImage>? {
        try {
            val body = webText(
                "https://commons.wikimedia.org/w/api.php?action=query&generator=search" +
                    "&gsrsearch=" + enc(q) + "&gsrnamespace=6&gsrlimit=20" +
                    "&prop=imageinfo&iiprop=url&iiurlwidth=360&format=json"
            ) ?: return null

            val pages = JSONObject(body).optJSONObject("query")?.optJSONObject("pages")
                ?: return null

            val out = ArrayList<SImage>()
            val it = pages.keys()

            while (it.hasNext() && out.size < 14) {
                val p = pages.optJSONObject(it.next()) ?: continue
                val title = p.optString("title").lowercase()

                if (!(title.endsWith(".jpg") || title.endsWith(".jpeg") ||
                        title.endsWith(".png") || title.endsWith(".webp"))
                ) continue

                val ii = p.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
                val th = ii.optString("thumburl")

                if (th.startsWith("http")) {
                    out.add(SImage(th, ii.optString("descriptionurl")))
                }
            }

            return out.ifEmpty { null }
        } catch (e: Throwable) {
            return null
        }
    }
}
