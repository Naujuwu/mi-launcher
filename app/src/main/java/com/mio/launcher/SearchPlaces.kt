package com.mio.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.util.LruCache
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// Un lugar encontrado en OpenStreetMap; meters = -1 si no hay ubicación
internal class SPlace(
    val name: String,
    val kind: String,
    val lat: Double,
    val lon: Double,
    val phone: String,
    val meters: Double
)

// Última ubicación conocida (aproximada), o null si no hay permiso
internal fun lastLatLon(ctx: Context): DoubleArray? {
    val ok = ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

    if (!ok) return null

    val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        ?: return null

    var best: Location? = null

    try {
        for (p in lm.getProviders(true)) {
            val l = lm.getLastKnownLocation(p) ?: continue
            val b = best

            if (b == null || l.time > b.time) best = l
        }
    } catch (e: Throwable) {
        return null
    }

    val b = best ?: return null

    return doubleArrayOf(b.latitude, b.longitude)
}

// Búsqueda de lugares con Nominatim (OpenStreetMap): gratis y sin clave.
// Su política pide un máximo de 1 petición por segundo y un User-Agent propio.
internal object PlaceSearch {
    private val cache = LruCache<String, Pair<Long, List<SPlace>>>(12)

    // clave -> hora del último intento (Long.MAX_VALUE = en curso)
    private val tried = ConcurrentHashMap<String, Long>()

    private val pool = Executors.newSingleThreadExecutor()

    private var lastRequest = 0L

    private const val RETRY_MS = 30_000L
    private const val FRESH_MS = 10 * 60_000L

    // Categorías de OSM que son comercios o sitios, no zonas ni calles
    private val POI = setOf(
        "amenity", "shop", "tourism", "leisure", "office", "craft",
        "healthcare", "historic", "natural", "aeroway", "railway", "building"
    )

    fun cached(key: String): List<SPlace>? = synchronized(cache) {
        cache.get(key)
            ?.takeIf { System.currentTimeMillis() - it.first < FRESH_MS }
            ?.second
    }

    // wanted() dice si el texto sigue siendo el buscado; onDone se llama
    // desde otro hilo cuando hay un dato nuevo en la caché
    fun request(
        key: String,
        query: String,
        loc: DoubleArray?,
        wanted: () -> Boolean,
        onDone: () -> Unit
    ) {
        val now = System.currentTimeMillis()
        val last = tried[key]

        if (last != null && (last == Long.MAX_VALUE || now - last < RETRY_MS)) {
            return
        }

        tried[key] = Long.MAX_VALUE

        pool.execute {
            var found: List<SPlace>? = null

            try {
                // Respeta el máximo de 1 petición por segundo
                val wait = 1100L - (System.currentTimeMillis() - lastRequest)

                if (wait > 0) Thread.sleep(wait)

                if (wanted()) {
                    lastRequest = System.currentTimeMillis()

                    found = load(query, loc)
                }
            } catch (e: Throwable) {
                // sin red o servicio no disponible
            }

            val got = found

            if (got != null && got.isNotEmpty()) {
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

    private fun load(query: String, loc: DoubleArray?): List<SPlace>? {
        val lang = Locale.getDefault().language.ifEmpty { "en" }

        var url = "https://nominatim.openstreetmap.org/search?q=" +
            URLEncoder.encode(query, "UTF-8") +
            "&format=jsonv2&limit=6&extratags=1&accept-language=" + lang

        // Con ubicación, prefiere lo que esté cerca (unos 55 km a la redonda)
        if (loc != null) {
            val d = 0.5

            url += "&viewbox=" + (loc[1] - d) + "," + (loc[0] + d) + "," +
                (loc[1] + d) + "," + (loc[0] - d) + "&bounded=0"
        }

        val body = get(url) ?: return null
        val arr = JSONArray(body)

        val all = ArrayList<SPlace>()

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue

            val name = o.optString("name", "").trim()

            if (name.isEmpty()) continue

            val lat = o.optString("lat", "").toDoubleOrNull() ?: continue
            val lon = o.optString("lon", "").toDoubleOrNull() ?: continue

            val cat = o.optString("category", "")
            var type = o.optString("type", "")

            if (type.isEmpty() || type == "yes") type = cat

            val kind = type.replace('_', ' ')
                .replaceFirstChar { it.uppercase() }

            val ex = o.optJSONObject("extratags")

            val phone = (
                ex?.optString("phone", "")?.ifBlank { null }
                    ?: ex?.optString("contact:phone", "")
                    ?: ""
                ).split(";")[0].trim()

            var meters = -1.0

            if (loc != null) {
                val r = FloatArray(1)

                Location.distanceBetween(loc[0], loc[1], lat, lon, r)

                meters = r[0].toDouble()
            }

            all.add(SPlace(name, kind, lat, lon, phone, meters))
        }

        // Primero comercios y sitios; sin repetir nombre
        val pois = ArrayList<SPlace>()
        val rest = ArrayList<SPlace>()

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val n = o.optString("name", "").trim()
            val p = all.firstOrNull { it.name == n } ?: continue

            if (o.optString("category", "") in POI) {
                if (pois.none { it.name == p.name }) pois.add(p)
            } else {
                if (rest.none { it.name == p.name }) rest.add(p)
            }
        }

        return (pois + rest).take(2)
    }

    private fun get(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection

        c.connectTimeout = 6000
        c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "MiLauncher/1.0 (Android launcher search)")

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
