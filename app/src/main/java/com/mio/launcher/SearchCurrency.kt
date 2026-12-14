package com.mio.launcher

import android.util.LruCache
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.HttpURLConnection
import java.net.URL
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Currency
import java.util.concurrent.Executors

/*
 * Conversor de moneda para la búsqueda (como en iOS):
 *   "100 usd to twd", "100 USD en MXN", "$50 to eur", "usd to jpy"...
 * Muestra una tarjeta Top Hit con la operación y el resultado.
 * Las tasas se descargan una vez (base USD) y se guardan 1 hora.
 */

internal class CurQuery(
    val amount: Double,
    val from: String,
    val to: String
)

private const val CUR_SYMBOLS = "\\\$€£¥₩₹₽₺฿₫₪₴"

private val CUR_RE = Regex(
    "^(?:([" + CUR_SYMBOLS + "])\\s*)?" +
        "(\\d[\\d.,]*)?\\s*" +
        "([\\p{L}" + CUR_SYMBOLS + "]+)?\\s*" +
        "(?:to|in|into|a|en|=>|->|\u2192|=)\\s*" +
        "([\\p{L}" + CUR_SYMBOLS + "]+)$"
)

private val CUR_SYMBOL_MAP = mapOf(
    "$" to "USD", "€" to "EUR", "£" to "GBP", "¥" to "JPY",
    "₩" to "KRW", "₹" to "INR", "₽" to "RUB", "₺" to "TRY",
    "฿" to "THB", "₫" to "VND", "₪" to "ILS", "₴" to "UAH"
)

private val CUR_NAMES = mapOf(
    "dollar" to "USD", "dollars" to "USD", "dolar" to "USD", "dolares" to "USD",
    "dólar" to "USD", "dólares" to "USD",
    "euro" to "EUR", "euros" to "EUR",
    "pound" to "GBP", "pounds" to "GBP", "sterling" to "GBP",
    "libra" to "GBP", "libras" to "GBP",
    "yen" to "JPY", "yenes" to "JPY",
    "yuan" to "CNY", "yuanes" to "CNY", "rmb" to "CNY", "renminbi" to "CNY",
    "won" to "KRW",
    "rupee" to "INR", "rupees" to "INR", "rupia" to "INR", "rupias" to "INR",
    "franc" to "CHF", "francs" to "CHF", "franco" to "CHF", "francos" to "CHF",
    "ruble" to "RUB", "rubles" to "RUB", "rublo" to "RUB", "rublos" to "RUB",
    "lira" to "TRY", "liras" to "TRY",
    "baht" to "THB",
    "ntd" to "TWD", "nt" to "TWD"
)

private val CUR_CODES: Set<String> by lazy {
    try {
        Currency.getAvailableCurrencies().map { it.currencyCode }.toSet()
    } catch (e: Throwable) {
        emptySet()
    }
}

private fun curCodeOf(token: String?): String? {
    if (token.isNullOrEmpty()) return null

    CUR_SYMBOL_MAP[token]?.let { return it }

    val low = token.lowercase()

    CUR_NAMES[low]?.let { return it }

    val up = token.uppercase()

    return if (up.length == 3 && up in CUR_CODES) up else null
}

// "1,000.50" / "1.000,50" / "12,5" / "1,000"
private fun curAmountOf(s: String): Double? {
    var t = s.trim().trimEnd('.', ',')

    if (t.isEmpty()) return null

    val lastDot = t.lastIndexOf('.')
    val lastComma = t.lastIndexOf(',')

    t = when {
        lastDot >= 0 && lastComma >= 0 ->
            if (lastDot > lastComma) t.replace(",", "") else t.replace(".", "").replace(',', '.')

        lastComma >= 0 ->
            if (Regex("^\\d{1,3}(,\\d{3})+$").matches(t)) t.replace(",", "") else t.replace(',', '.')

        lastDot >= 0 && t.count { it == '.' } > 1 -> t.replace(".", "")

        else -> t
    }

    return t.toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }
}

// null si lo escrito no es una conversión de moneda
internal fun currencyQueryOf(raw: String): CurQuery? {
    val t = raw.trim()

    if (t.length < 5 || t.length > 60) return null

    val m = CUR_RE.matchEntire(t.lowercase()) ?: return null

    val symBefore = m.groupValues[1].ifEmpty { null }
    val amountTxt = m.groupValues[2].ifEmpty { null }
    val fromTxt = m.groupValues[3].ifEmpty { null }
    val toTxt = m.groupValues[4]

    val from = curCodeOf(fromTxt ?: symBefore) ?: return null
    val to = curCodeOf(toTxt) ?: return null

    if (from == to) return null

    val amount = if (amountTxt == null) 1.0 else (curAmountOf(amountTxt) ?: return null)

    return CurQuery(amount, from, to)
}

internal object CurrencyRates {
    private val cache = LruCache<String, Pair<Long, Map<String, Double>>>(2)

    private const val KEY = "USD"
    private const val FRESH_MS = 60 * 60_000L
    private const val RETRY_MS = 30_000L

    @Volatile private var lastTry = 0L
    @Volatile private var running = false

    private val pool = Executors.newSingleThreadExecutor()

    // Tasas (aunque ya sean viejas: mejor eso que nada)
    fun any(): Map<String, Double>? = synchronized(cache) { cache.get(KEY)?.second }

    fun fresh(): Boolean = synchronized(cache) {
        cache.get(KEY)?.let { System.currentTimeMillis() - it.first < FRESH_MS } == true
    }

    // true = se está descargando o falló hace poco y no hay tasas
    fun loading(): Boolean = running

    fun failedRecently(): Boolean =
        !running && any() == null &&
            System.currentTimeMillis() - lastTry < RETRY_MS

    // wanted() dice si la búsqueda sigue siendo la misma; onDone se llama
    // desde otro hilo cuando hay tasas nuevas
    fun request(wanted: () -> Boolean, onDone: () -> Unit) {
        if (fresh() || running) return

        val now = System.currentTimeMillis()

        if (now - lastTry < RETRY_MS) return

        running = true
        lastTry = now

        pool.execute {
            var rates: Map<String, Double>? = null

            try {
                if (wanted()) rates = load()
            } catch (e: Throwable) {
            }

            val got = rates

            if (got != null && got.isNotEmpty()) {
                synchronized(cache) {
                    cache.put(KEY, Pair(System.currentTimeMillis(), got))
                }
            }

            lastTry = System.currentTimeMillis()
            running = false

            if (got != null) onDone()
        }
    }

    private fun load(): Map<String, Double>? {
        // 1) ExchangeRate-API (versión abierta, sin clave)
        try {
            val body = get("https://open.er-api.com/v6/latest/USD")

            if (body != null) {
                val o = JSONObject(body)

                if (o.optString("result") == "success") {
                    val r = o.optJSONObject("rates")

                    if (r != null) {
                        val out = HashMap<String, Double>()
                        val it = r.keys()

                        while (it.hasNext()) {
                            val k = it.next()
                            val v = r.optDouble(k, Double.NaN)

                            if (!v.isNaN() && v > 0.0) out[k.uppercase()] = v
                        }

                        if (out.isNotEmpty()) return out
                    }
                }
            }
        } catch (e: Throwable) {
        }

        // 2) currency-api (CDN), por si la primera falla
        val urls = listOf(
            "https://cdn.jsdelivr.net/npm/@fawazahmed0/currency-api@latest/v1/currencies/usd.json",
            "https://latest.currency-api.pages.dev/v1/currencies/usd.json"
        )

        for (u in urls) {
            try {
                val body = get(u) ?: continue
                val r = JSONObject(body).optJSONObject("usd") ?: continue
                val out = HashMap<String, Double>()
                val it = r.keys()

                while (it.hasNext()) {
                    val k = it.next()
                    val v = r.optDouble(k, Double.NaN)

                    if (!v.isNaN() && v > 0.0) out[k.uppercase()] = v
                }

                if (out.isNotEmpty()) return out
            } catch (e: Throwable) {
            }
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

private fun curDigits(code: String, v: Double): Int {
    val base = try {
        Currency.getInstance(code).defaultFractionDigits
    } catch (e: Throwable) {
        2
    }.let { if (it < 0) 2 else it }

    return if (v != 0.0 && Math.abs(v) < 1.0) Math.max(base, 4) else base
}

private fun curFormat(v: Double, digits: Int): String {
    val pattern = if (digits > 0) "#,##0." + "0".repeat(digits) else "#,##0"

    return DecimalFormat(pattern, DecimalFormatSymbols.getInstance()).format(v)
}

// Tarjeta del Top Hit: "100 USD =" y "3,157.50 TWD".
// null = no es una conversión (o no hay tasas y la red falló)
internal fun currencyCard(raw: String): SCalc? {
    val q = currencyQueryOf(raw) ?: return null

    val amountShown = DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance())
        .format(q.amount)

    val expr = amountShown + " " + q.from
    val rates = CurrencyRates.any()

    if (rates == null) {
        // Descargando: la tarjeta sale con "…" hasta que lleguen las tasas
        return if (CurrencyRates.failedRecently()) null else SCalc(expr, "\u2026", "")
    }

    val rf = rates[q.from] ?: return null
    val rt = rates[q.to] ?: return null

    val v = q.amount / rf * rt

    if (v.isNaN() || v.isInfinite()) return null

    val digits = curDigits(q.to, v)
    val rawNum = BigDecimal(v).setScale(digits, RoundingMode.HALF_UP).toPlainString()

    return SCalc(expr, curFormat(v, digits) + " " + q.to, rawNum)
}
