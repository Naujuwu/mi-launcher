package com.mio.launcher

import android.util.LruCache
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// Tiempo actual de una ciudad para el Top Hit de la búsqueda
internal class SWeather(
    val place: String,
    val temp: Int,
    val high: Int,
    val low: Int,
    val text: String,
    val sym: String,
    val night: Boolean
)

private val WEATHER_RE = Regex(
    "^(?:the\\s+|el\\s+)?(?:weather|forecast|clima|tiempo)\\s+" +
        "(?:(?:in|for|at|en|de|para)\\s+)?(.{2,})$",
    RegexOption.IGNORE_CASE
)

private val WEATHER_POST_RE = Regex(
    "^(.{2,}?)\\s+(?:weather|forecast|clima|tiempo)$",
    RegexOption.IGNORE_CASE
)

// "weather in Formentera", "clima en Madrid", "Paris weather" -> la ciudad
internal fun weatherCityOf(raw: String): String? {
    val t = raw.trim()

    if (t.length < 5 || t.length > 60) return null

    val m = WEATHER_RE.find(t) ?: WEATHER_POST_RE.find(t) ?: return null

    val city = m.groupValues[1].trim()

    return if (city.length >= 2 && city.any { it.isLetter() }) city else null
}

internal object WeatherSearch {
    private val cache = LruCache<String, Pair<Long, SWeather>>(8)

    // clave -> hora del último intento (Long.MAX_VALUE = en curso)
    private val tried = ConcurrentHashMap<String, Long>()

    private val pool = Executors.newSingleThreadExecutor()

    private const val RETRY_MS = 30_000L
    private const val FRESH_MS = 10 * 60_000L

    fun cached(key: String): SWeather? = synchronized(cache) {
        cache.get(key)
            ?.takeIf { System.currentTimeMillis() - it.first < FRESH_MS }
            ?.second
    }

    // wanted() dice si la ciudad sigue siendo la buscada; onDone se llama
    // desde otro hilo cuando hay un dato nuevo en la caché
    fun request(
        key: String,
        city: String,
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
            var w: SWeather? = null

            try {
                w = load(city, wanted)
            } catch (e: Throwable) {
                // sin red o la ciudad no existe
            }

            val got = w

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

    // Datos de Open-Meteo (open-meteo.com): sin clave de API
    private fun load(city: String, wanted: () -> Boolean): SWeather? {
        if (!wanted()) return null

        val lang = Locale.getDefault().language.ifEmpty { "en" }

        val geo = JSONObject(
            get(
                "https://geocoding-api.open-meteo.com/v1/search?name=" +
                    URLEncoder.encode(city, "UTF-8") +
                    "&count=1&language=$lang&format=json"
            ) ?: return null
        )

        val r = geo.optJSONArray("results")?.optJSONObject(0) ?: return null

        if (!wanted()) return null

        val lat = r.optDouble("latitude", Double.NaN)
        val lon = r.optDouble("longitude", Double.NaN)

        if (lat.isNaN() || lon.isNaN()) return null

        val name = r.optString("name")
        val cc = r.optString("country_code")
        val place = if (cc.isNotEmpty()) "$name, $cc" else name

        val fahrenheit = Locale.getDefault().country == "US"

        val w = JSONObject(
            get(
                "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                    "&current=temperature_2m,weather_code,is_day" +
                    "&daily=temperature_2m_max,temperature_2m_min" +
                    "&timezone=auto&forecast_days=1" +
                    (if (fahrenheit) "&temperature_unit=fahrenheit" else "")
            ) ?: return null
        )

        val cur = w.optJSONObject("current") ?: return null

        val temp = Math.round(cur.optDouble("temperature_2m", Double.NaN))

        if (cur.isNull("temperature_2m")) return null

        val night = cur.optInt("is_day", 1) == 0
        val daily = w.optJSONObject("daily")

        val hi = daily?.optJSONArray("temperature_2m_max")
            ?.optDouble(0, Double.NaN) ?: Double.NaN
        val lo = daily?.optJSONArray("temperature_2m_min")
            ?.optDouble(0, Double.NaN) ?: Double.NaN

        val look = look(cur.optInt("weather_code", 3), night)

        return SWeather(
            place = place,
            temp = temp.toInt(),
            high = if (hi.isNaN()) temp.toInt() else Math.round(hi).toInt(),
            low = if (lo.isNaN()) temp.toInt() else Math.round(lo).toInt(),
            text = look.first,
            sym = look.second,
            night = night
        )
    }

    // Código WMO -> texto y símbolo
    private fun look(code: Int, night: Boolean): Pair<String, String> {
        val partly = if (night) "cloud.moon.fill" else "cloud.sun.fill"

        return when (code) {
            0 -> Pair("Clear", if (night) "moon.stars.fill" else "sun.max.fill")
            1 -> Pair("Mostly Clear", partly)
            2 -> Pair("Partly Cloudy", partly)
            3 -> Pair("Cloudy", "cloud.fill")
            45, 48 -> Pair("Fog", "cloud.fog.fill")
            51, 53, 55, 56, 57 -> Pair("Drizzle", "cloud.drizzle.fill")
            61, 63 -> Pair("Rain", "cloud.rain.fill")
            65, 66, 67 -> Pair("Heavy Rain", "cloud.heavyrain.fill")
            71, 73, 75, 77, 85, 86 -> Pair("Snow", "cloud.snow.fill")
            80, 81 -> Pair(
                "Showers",
                if (night) "cloud.rain.fill" else "cloud.sun.rain.fill"
            )
            82 -> Pair("Heavy Showers", "cloud.heavyrain.fill")
            95 -> Pair("Thunderstorms", "cloud.bolt.rain.fill")
            96, 99 -> Pair("Hail Storms", "cloud.hail.fill")
            else -> Pair("Cloudy", "cloud.fill")
        }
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
