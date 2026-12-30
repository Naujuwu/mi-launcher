package com.mio.launcher

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageInstaller
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.widget.Toast
import com.mio.launcher.models.AppItem
import com.mio.launcher.ui.IconRenderer
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors

// Apps que se están descargando o actualizando: su menú es el de iOS
// (Prioritize Download, Cancel Download, Edit Home Screen, Share App y
// Require Face ID).
//
// Android no tiene "descargas de apps" propias: las hace la tienda y el
// sistema las expone como sesiones del instalador de paquetes. Un launcher
// predeterminado puede verlas; si no lo es, el sistema niega el acceso y la
// app simplemente se trata como una app normal.

// ───────────── Estado de las descargas ─────────────

// Una entrada por app con una sesión activa del instalador (descarga o
// actualización). Se rellena con syncInstalls() y con el callback de
// sesiones, así que dibujar no hace llamadas al sistema.
internal object InstallState {
    class Entry(
        val pkg: String,
        val sessionId: Int,
        var progress: Float,
        val label: String?,
        var icon: Bitmap?,
        // Botón Pausar/Reanudar de la notificación de la tienda
        val toggle: PendingIntent? = null,
        var paused: Boolean = false,
        val open: PendingIntent? = null
    )

    val byPkg = HashMap<String, Entry>()

    // Iconos provisionales (apps aún no instaladas) que están en `apps`
    var placeholders: MutableSet<AppItem> =
        Collections.newSetFromMap(IdentityHashMap())

    // Iconos provisionales creados sin el icono real (se rehacen al llegar)
    var iconless: MutableSet<AppItem> =
        Collections.newSetFromMap(IdentityHashMap())

    var callback: PackageInstaller.SessionCallback? = null
}

// Lee las sesiones activas. Devuelve true si cambió el conjunto de apps.
internal fun HomeView.syncInstalls(): Boolean {
    val before = InstallState.byPkg.keys.toSet()
    val hadIcon = InstallState.byPkg.mapValues { it.value.icon != null }
    val fresh = HashMap<String, InstallState.Entry>()

    try {
        val la = act.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps

        la?.allPackageInstallerSessions?.forEach { s ->
            val pkg = s.appPackageName ?: return@forEach

            if (pkg == act.packageName) return@forEach

            // Las sesiones paradas y sin progreso suelen ser restos
            if (!s.isActive && s.progress <= 0f) return@forEach

            val label = s.appLabel?.toString()

            // La notificación de la tienda aporta el icono (si la sesión no
            // lo trae) y el botón de pausa
            val d = NotifService.downloads.firstOrNull {
                label != null && it.label.equals(label, ignoreCase = true)
            }

            fresh[pkg] = InstallState.Entry(
                pkg,
                s.sessionId,
                s.progress,
                label,
                s.appIcon ?: d?.icon,
                d?.toggle,
                d?.paused ?: false,
                d?.open
            )
        }
    } catch (e: Exception) {
        // Sin permiso (no es el launcher predeterminado): no hay descargas
    }

    // Respaldo: descargas de Play Store leídas de sus notificaciones
    for (d in NotifService.downloads) {
        if (fresh.values.any { it.label.equals(d.label, ignoreCase = true) }) {
            continue
        }

        val installed = apps.values.firstOrNull {
            it !in InstallState.placeholders &&
                !it.pkg.startsWith(FAKE_PKG) &&
                it.label.equals(d.label, ignoreCase = true)
        }

        if (installed != null) {
            // Actualización de una app instalada: solo el velo y el progreso
            fresh[installed.pkg] = InstallState.Entry(
                installed.pkg,
                -1,
                d.progress,
                d.label,
                d.icon,
                d.toggle,
                d.paused,
                d.open
            )
        } else {
            val key = FAKE_PKG + d.label

            fresh[key] = InstallState.Entry(
                key,
                -2,
                d.progress,
                d.label,
                d.icon,
                d.toggle,
                d.paused,
                d.open
            )
        }
    }

    // Sin icono de la tienda ni de la notificación: se busca en Internet
    // (Play Store) y mientras tanto queda el marcador gris
    for (e in fresh.values) {
        if (e.icon != null || e.sessionId == -1) continue

        val inst = apps[e.pkg]

        if (inst != null && inst !in InstallState.placeholders) continue

        val key = WebIcons.key(e.pkg, e.label)
        val hit = WebIcons.cached(key)

        if (hit != null) {
            e.icon = hit
        } else {
            WebIcons.request(act, key, e.pkg, e.label) {
                ui.post { installChanged() }
            }
        }
    }

    InstallState.byPkg.clear()
    InstallState.byPkg.putAll(fresh)

    // También cuenta que llegue el icono real de una app ya en la lista
    val iconArrived = fresh.any { (k, e) ->
        e.icon != null && hadIcon[k] == false
    }

    return before != fresh.keys || iconArrived
}

// Clave de las apps que aún no existen en el sistema (solo tenemos su nombre)
internal const val FAKE_PKG = "play.dl:"

// Añade a `fresh` un icono provisional por cada app que se está
// descargando y todavía no está instalada. Al terminar la instalación la
// app real ocupa la misma casilla (misma clave); si se cancela, desaparece.
internal fun HomeView.addInstallPlaceholders(fresh: MutableMap<String, AppItem>) {
    syncInstalls()

    val keep: MutableSet<AppItem> = Collections.newSetFromMap(IdentityHashMap())
    val keepNoIcon: MutableSet<AppItem> =
        Collections.newSetFromMap(IdentityHashMap())

    for (e in InstallState.byPkg.values) {
        if (fresh.containsKey(e.pkg)) continue

        val prev = apps[e.pkg]

        // App instalada que se está actualizando y que por un momento no sale
        // en la lista: conserva su icono en vez de uno provisional
        if (
            prev != null && prev !in InstallState.placeholders &&
            !isBlankIcon(prev.icon) && isInstalled(e.pkg)
        ) {
            fresh[e.pkg] = prev
            continue
        }

        // Se reutiliza el marcador salvo que ahora ya tengamos el icono real
        val reuse = prev != null &&
            prev in InstallState.placeholders &&
            !(prev in InstallState.iconless && e.icon != null)

        val item = if (reuse) {
            prev!!
        } else {
            AppItem(e.label ?: e.pkg, e.pkg, placeholderIcon(e))
        }

        if (e.icon == null) keepNoIcon.add(item)

        fresh[e.pkg] = item
        keep.add(item)
    }

    InstallState.placeholders = keep
    InstallState.iconless = keepNoIcon
}

private fun HomeView.isInstalled(pkg: String): Boolean = try {
    act.packageManager.getApplicationInfo(pkg, 0).enabled
} catch (e: Throwable) {
    false
}

private fun HomeView.placeholderIcon(e: InstallState.Entry): Bitmap {
    // Un icono transparente de la tienda se trata como si no hubiera
    val real = e.icon?.takeUnless { it.config != Bitmap.Config.HARDWARE && isBlankIcon(it) }

    val d = if (real != null) {
        BitmapDrawable(resources, real)
    } else {
        ColorDrawable(0xFFB9BEC6.toInt())
    }

    return IconRenderer.roundedIcon(d, iconPx, squircle, darkIcons)
}

// Reintenta si el usuario está en medio de un gesto
private fun HomeView.installChanged() {
    if (mode != MODE_NONE || dragPkg != null) {
        ui.postDelayed({ installChanged() }, 1000)
        return
    }

    if (syncInstalls()) {
        reloadApps()

        // Al terminar, la app real tarda un instante en aparecer
        ui.removeCallbacks(lateReload)
        ui.postDelayed(lateReload, 2500)
    }

    invalidate()
}

private val lateReloadHolder = arrayOfNulls<Runnable>(1)

private val HomeView.lateReload: Runnable
    get() {
        lateReloadHolder[0]?.let { return it }

        val r = Runnable {
            syncInstalls()
            reloadApps()
            invalidate()
        }

        lateReloadHolder[0] = r

        return r
    }

internal fun HomeView.watchInstalls() {
    // Descargas de Play Store (por sus notificaciones)
    NotifService.onDownloadsChanged = { installChanged() }

    if (NotifService.downloads.isNotEmpty()) installChanged()

    if (InstallState.callback != null) return

    val la = act.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
        ?: return

    val cb = object : PackageInstaller.SessionCallback() {
        override fun onCreated(sessionId: Int) = installChanged()

        override fun onBadgingChanged(sessionId: Int) = installChanged()

        override fun onActiveChanged(sessionId: Int, active: Boolean) =
            installChanged()

        override fun onProgressChanged(sessionId: Int, progress: Float) {
            val e = InstallState.byPkg.values.firstOrNull {
                it.sessionId == sessionId
            }

            if (e == null) {
                installChanged()
            } else {
                e.progress = progress
                invalidate()
            }
        }

        override fun onFinished(sessionId: Int, success: Boolean) {
            installChanged()

            // El paquete tarda un instante en aparecer como instalado
            if (success) {
                ui.postDelayed({
                    reloadApps()
                    invalidate()
                }, 800)
            }
        }
    }

    try {
        la.registerPackageInstallerSessionCallback(
            Executor { ui.post(it) },
            cb
        )

        InstallState.callback = cb
    } catch (e: Exception) {
        // Sin permiso para ver las sesiones
    }
}

internal fun HomeView.unwatchInstalls() {
    NotifService.onDownloadsChanged = null

    val cb = InstallState.callback ?: return

    try {
        val la = act.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps

        la?.unregisterPackageInstallerSessionCallback(cb)
    } catch (e: Exception) {
        // ya estaba desregistrado
    }

    InstallState.callback = null
}

// ───────────── Icono desde Play Store (apps aún no instaladas) ─────────────

// Cuando ni el instalador ni la notificación traen el icono, se busca en la
// página de la app en Play Store (por paquete, o por nombre si solo se
// conoce el nombre) y se guarda en caché. Si algo falla, queda el gris.
internal object WebIcons {
    private val mem = ConcurrentHashMap<String, Bitmap>()

    // clave -> hora del último intento (Long.MAX_VALUE = en curso)
    private val tried = ConcurrentHashMap<String, Long>()

    private val pool = Executors.newSingleThreadExecutor()

    private const val RETRY_MS = 120_000L

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    fun key(pkg: String, label: String?): String =
        if (pkg.startsWith(FAKE_PKG)) {
            "n:" + (label ?: pkg.removePrefix(FAKE_PKG)).lowercase()
        } else {
            "p:$pkg"
        }

    fun cached(key: String): Bitmap? = mem[key]

    fun request(
        ctx: Context,
        key: String,
        pkg: String,
        label: String?,
        onDone: () -> Unit
    ) {
        val now = System.currentTimeMillis()
        val last = tried[key]

        if (last != null && (last == Long.MAX_VALUE || now - last < RETRY_MS)) {
            return
        }

        tried[key] = Long.MAX_VALUE

        val app = ctx.applicationContext

        pool.execute {
            var bmp: Bitmap? = null

            try {
                bmp = load(app, key, pkg, label)
            } catch (e: Throwable) {
                // sin red o la tienda cambió su página
            }

            if (bmp != null) {
                mem[key] = bmp
                tried.remove(key)
                onDone()
            } else {
                tried[key] = System.currentTimeMillis()
            }
        }
    }

    private fun load(
        ctx: Context,
        key: String,
        pkg: String,
        label: String?
    ): Bitmap? {
        val dir = File(ctx.cacheDir, "dl_icons")
        dir.mkdirs()

        val file = File(dir, key.hashCode().toUInt().toString(16) + ".png")

        IconDisk.read(file)?.let { return it }

        val lang = Locale.getDefault().language.ifEmpty { "en" }

        val found: String? = if (pkg.startsWith(FAKE_PKG)) {
            findByName(label ?: return null, lang)
        } else {
            get(detailsUrl(pkg, lang))
        }

        val page = found ?: return null

        val bmp = iconFrom(page) ?: return null

        try {
            IconDisk.write(file, bmp)
        } catch (e: Exception) {
            // sin caché en disco: sigue valiendo en memoria
        }

        return bmp
    }

    internal fun detailsUrl(id: String, lang: String) =
        "https://play.google.com/store/apps/details?id=$id&hl=$lang"

    // Busca por nombre y solo acepta una página cuyo título coincida
    private fun findByName(label: String, lang: String): String? {
        val search = get(
            "https://play.google.com/store/search?q=" +
                Uri.encode(label) + "&c=apps&hl=$lang"
        ) ?: return null

        val ids = Regex("/store/apps/details\\?id=([A-Za-z0-9_.]+)")
            .findAll(search)
            .map { it.groupValues[1] }
            .distinct()
            .take(4)
            .toList()

        for (id in ids) {
            val page = get(detailsUrl(id, lang)) ?: continue
            val title = titleOf(page) ?: continue

            if (sameName(title, label)) return page
        }

        return null
    }

    private fun norm(s: String) =
        s.lowercase().filter { it.isLetterOrDigit() }

    private fun sameName(title: String, label: String): Boolean {
        val a = norm(title)
        val b = norm(label)

        if (a.length < 3 || b.length < 3) return a == b

        return a.startsWith(b) || b.startsWith(a)
    }

    private fun meta(html: String, prop: String): String? {
        val p = Regex(
            "<meta[^>]+property=\"$prop\"[^>]+content=\"([^\"]*)\"",
            RegexOption.IGNORE_CASE
        )
        val q = Regex(
            "<meta[^>]+content=\"([^\"]*)\"[^>]+property=\"$prop\"",
            RegexOption.IGNORE_CASE
        )

        return (
            p.find(html)?.groupValues?.get(1)
                ?: q.find(html)?.groupValues?.get(1)
            )?.replace("&amp;", "&")
    }

    internal fun titleOf(html: String): String? =
        meta(html, "og:title")
            ?.replace("&amp;", "&")
            ?.replace("&#39;", "'")
            ?.substringBeforeLast(" - ")
            ?.trim()

    // Prueba las imágenes candidatas y se queda con la primera cuadrada
    // (el icono); las capturas de pantalla y banners se descartan
    internal fun iconFrom(html: String): Bitmap? {
        val found = LinkedHashSet<String>()

        Regex("<img[^>]+>", RegexOption.IGNORE_CASE).findAll(html).forEach {
            val tag = it.value

            if (
                tag.contains("play-lh.googleusercontent.com") &&
                (tag.contains("itemprop=\"image\"") ||
                    tag.contains("Icon", ignoreCase = true))
            ) {
                Regex("src=\"([^\"]+)\"").find(tag)
                    ?.groupValues?.get(1)
                    ?.let { u -> found.add(u) }
            }
        }

        meta(html, "og:image")?.let { found.add(it) }

        Regex("https://play-lh\\.googleusercontent\\.com/[A-Za-z0-9_\\-]+")
            .findAll(html)
            .map { it.value }
            .distinct()
            .take(3)
            .forEach { found.add(it) }

        for (u in found) {
            val base = u.replace("&amp;", "&")
                .replace(Regex("=[a-z]\\d+.*$"), "")

            val bytes = getBytes("$base=s256") ?: continue
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: continue

            val ratio = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)

            if (bmp.width >= 48 && ratio in 0.9f..1.1f) return bmp
        }

        return null
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection

        c.connectTimeout = 6000
        c.readTimeout = 8000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty(
            "Accept-Language",
            Locale.getDefault().toLanguageTag()
        )

        return c
    }

    private fun getBytes(url: String, max: Int = 1_500_000): ByteArray? {
        val c = open(url)

        return try {
            if (c.responseCode != 200) {
                null
            } else {
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)

                c.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buf)

                        if (n < 0) break

                        out.write(buf, 0, n)

                        if (out.size() > max) break
                    }
                }

                out.toByteArray()
            }
        } finally {
            c.disconnect()
        }
    }

    internal fun get(url: String): String? =
        getBytes(url, 2_500_000)?.toString(Charsets.UTF_8)
}

// ───────────── Búsqueda de apps en Play Store (aún no instaladas) ─────────────

internal class PlayHit(
    val id: String,
    val title: String,
    val icon: Bitmap?,
    val category: String = "",
    val rating: Double = 0.0,
    val ratingCount: Long = 0L
)

// Reutiliza la lectura de páginas de WebIcons: busca el texto en Play Store,
// abre las primeras fichas y de cada una toma el nombre y el icono.
internal object PlaySearch {
    private val cache = android.util.LruCache<String, List<PlayHit>>(12)

    // clave -> hora del último intento (Long.MAX_VALUE = en curso)
    private val tried = ConcurrentHashMap<String, Long>()

    private val pool = Executors.newSingleThreadExecutor()

    private const val RETRY_MS = 60_000L

    fun cached(key: String): List<PlayHit>? =
        synchronized(cache) { cache.get(key) }

    // wanted() dice si el texto sigue siendo el que se busca; onDone se llama
    // desde otro hilo cuando hay resultados nuevos en la caché
    fun request(
        key: String,
        installed: Set<String>,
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
            var hits: List<PlayHit>? = null

            try {
                hits = load(key, installed, wanted)
            } catch (e: Throwable) {
                // sin red o la tienda cambió su página
            }

            if (hits != null && hits.isNotEmpty()) {
                synchronized(cache) { cache.put(key, hits) }
                tried.remove(key)
                onDone()
            } else {
                tried[key] = System.currentTimeMillis()
            }
        }
    }

    private fun load(
        key: String,
        installed: Set<String>,
        wanted: () -> Boolean
    ): List<PlayHit>? {
        if (!wanted()) return null

        val lang = Locale.getDefault().language.ifEmpty { "en" }

        val page = WebIcons.get(
            "https://play.google.com/store/search?q=" +
                Uri.encode(key) + "&c=apps&hl=$lang"
        ) ?: return null

        val ids = Regex("/store/apps/details\\?id=([A-Za-z0-9_.]+)")
            .findAll(page)
            .map { it.groupValues[1] }
            .distinct()
            .filter { it !in installed }
            .take(5)
            .toList()

        val out = ArrayList<PlayHit>()

        for (id in ids) {
            if (out.size >= 3) break

            if (!wanted()) return null

            val details = WebIcons.get(WebIcons.detailsUrl(id, lang)) ?: continue
            val title = WebIcons.titleOf(details) ?: continue

            // Valoración y categoría, si la ficha las incluye (datos estructurados)
            val rating = Regex("\"ratingValue\"\\s*:\\s*\"?([0-9.]+)")
                .find(details)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0

            val count = Regex("\"ratingCount\"\\s*:\\s*\"?([0-9]+)")
                .find(details)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

            val rawCat = Regex("\"applicationCategory\"\\s*:\\s*\"([A-Z_]+)\"")
                .find(details)?.groupValues?.get(1) ?: ""

            val category = if (rawCat.startsWith("GAME")) {
                "Games"
            } else {
                rawCat.lowercase().split("_")
                    .filter { it.isNotEmpty() }
                    .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            }

            out.add(
                PlayHit(
                    id, title, WebIcons.iconFrom(details),
                    category, rating, count
                )
            )
        }

        return out
    }
}

// ───────────── Velo y progreso sobre el icono ─────────────

private val instScrim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0x73000000
}

private val instRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    color = Color.WHITE
}

private val instPie = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = Color.WHITE
}

private val instOval = RectF()

// Icono atenuado con un círculo de progreso en el centro, como en iOS
internal fun HomeView.drawInstallOverlay(
    c: Canvas,
    pkg: String,
    left: Float,
    top: Float,
    size: Float
) {
    val e = InstallState.byPkg[pkg] ?: return
    val p = e.progress.coerceIn(0f, 1f)

    c.drawPath(squirclePath(left, top, size), instScrim)

    val cx = left + size / 2f
    val cy = top + size / 2f
    val r = size * 0.21f

    instRing.strokeWidth = size * 0.035f
    c.drawCircle(cx, cy, r, instRing)

    val rr = r - size * 0.065f

    instOval.set(cx - rr, cy - rr, cx + rr, cy + rr)

    if (e.paused) {
        // En pausa: triángulo de "reanudar" dentro del anillo
        val t = rr * 0.9f

        instPlay.reset()
        instPlay.moveTo(cx - t * 0.38f, cy - t * 0.62f)
        instPlay.lineTo(cx + t * 0.68f, cy)
        instPlay.lineTo(cx - t * 0.38f, cy + t * 0.62f)
        instPlay.close()

        c.drawPath(instPlay, instPie)
        return
    }

    // Con progreso 0 queda solo el anillo (en espera)
    if (p > 0.005f) {
        c.drawArc(instOval, -90f, 360f * p, true, instPie)
    }
}

private val instPlay = Path()

// Toque sobre una app que se está descargando: pausa o reanuda, como en iOS.
// Android no deja a un launcher pausar la sesión del instalador, así que se
// pulsa el botón Pausar/Reanudar de la notificación de Play Store.
// Devuelve true si el toque se ha consumido.
internal fun HomeView.toggleDownload(pkg: String): Boolean {
    if (store.isFolderSlot(pkg)) return false

    val e = InstallState.byPkg[pkg] ?: return false
    val item = apps[pkg] ?: return false

    // Una actualización de app ya instalada sigue abriéndose con el toque
    if (item !in InstallState.placeholders) return false

    val t = e.toggle

    if (t == null) {
        Toast.makeText(
            act,
            "Pausa o reanuda la descarga desde Play Store",
            Toast.LENGTH_SHORT
        ).show()

        try {
            e.open?.send() ?: openPlayStore()
        } catch (ex: Exception) {
            openPlayStore()
        }

        return true
    }

    try {
        t.send()

        // Respuesta inmediata; la notificación confirmará el estado real
        e.paused = !e.paused
        invalidate()
    } catch (ex: PendingIntent.CanceledException) {
        openPlayStore()
    } catch (ex: Exception) {
        // la tienda ya no tiene esa acción
    }

    return true
}

// Sesión de instalación activa de la app, o null si no hay ninguna
internal fun HomeView.installSession(pkg: String): PackageInstaller.SessionInfo? {
    return try {
        val la = act.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            ?: return null

        la.allPackageInstallerSessions.firstOrNull {
            it.appPackageName == pkg
        }
    } catch (e: Exception) {
        // SecurityException si no somos el launcher predeterminado
        null
    }
}

internal fun HomeView.isAppDownloading(pkg: String): Boolean =
    !store.isFolderSlot(pkg) && (
        InstallState.byPkg.containsKey(pkg) || installSession(pkg) != null
        )

private fun storePage(pkg: String): Intent =
    Intent(
        Intent.ACTION_VIEW,
        Uri.parse("market://details?id=$pkg")
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

private fun HomeView.openStorePage(pkg: String) {
    try {
        act.startActivity(storePage(pkg))
    } catch (e: ActivityNotFoundException) {
        try {
            act.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$pkg")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e2: Exception) {
            // sin navegador ni tienda
        }
    }
}

// Android no permite a un launcher cambiar el orden de la cola de la
// tienda: lo más cercano es abrir la página de la app, donde se puede
// reanudar o acelerar la descarga
// Abre la propia Play Store (para apps de las que solo conocemos el nombre)
private fun HomeView.openPlayStore() {
    try {
        act.packageManager
            .getLaunchIntentForPackage(NotifService.PLAY_STORE)
            ?.let { act.startActivity(it) }
    } catch (e: Exception) {
        // sin Play Store
    }
}

internal fun HomeView.prioritizeDownload(pkg: String) {
    if (pkg.startsWith(FAKE_PKG)) {
        Toast.makeText(
            act,
            "Abre Play Store para priorizar esta descarga",
            Toast.LENGTH_SHORT
        ).show()

        openPlayStore()
        return
    }

    Toast.makeText(
        act,
        "Abre la tienda para priorizar esta descarga",
        Toast.LENGTH_SHORT
    ).show()

    openStorePage(pkg)
}

// Solo el dueño de la sesión puede abandonarla (normalmente la tienda); si
// el sistema lo niega, se abre la página de la app para cancelarla allí
internal fun HomeView.cancelDownload(pkg: String) {
    if (pkg.startsWith(FAKE_PKG)) {
        Toast.makeText(
            act,
            "Cancélala desde Play Store",
            Toast.LENGTH_SHORT
        ).show()

        openPlayStore()
        return
    }

    val session = installSession(pkg)

    if (session == null) {
        invalidate()
        return
    }

    try {
        act.packageManager.packageInstaller.abandonSession(session.sessionId)

        Toast.makeText(act, "Descarga cancelada", Toast.LENGTH_SHORT).show()
    } catch (e: Exception) {
        Toast.makeText(
            act,
            "Cancélala desde la tienda",
            Toast.LENGTH_SHORT
        ).show()

        openStorePage(pkg)
    }

    invalidate()
}

internal fun HomeView.shareApp(pkg: String) {
    val label = apps[pkg]?.label ?: pkg

    // Sin paquete real solo se puede enlazar la búsqueda por nombre
    val link = if (pkg.startsWith(FAKE_PKG)) {
        "https://play.google.com/store/search?c=apps&q=" + Uri.encode(label)
    } else {
        "https://play.google.com/store/apps/details?id=$pkg"
    }

    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, label)
        putExtra(Intent.EXTRA_TEXT, link)
    }

    try {
        act.startActivity(Intent.createChooser(send, null))
    } catch (e: Exception) {
        // sin app para compartir
    }
}

// Icono de "Prioritize Download": triángulo + línea arriba y dos líneas
// debajo (text.line.first.and.arrowtriangle.forward no está en la fuente)
private val prioStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
}

private val prioFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
}

private val prioPath = Path()

internal fun HomeView.drawPrioritizeGlyph(
    c: Canvas,
    cx: Float,
    cy: Float,
    color: Int
) {
    val half = dp(10f)
    val gap = dp(6.5f)

    prioStroke.color = color
    prioStroke.strokeWidth = dp(1.9f)
    prioFill.color = color

    val left = cx - half
    val right = cx + half

    // Fila superior: triángulo hacia la derecha y línea corta
    val y0 = cy - gap

    prioPath.reset()
    prioPath.moveTo(left, y0 - dp(3.6f))
    prioPath.lineTo(left + dp(5.2f), y0)
    prioPath.lineTo(left, y0 + dp(3.6f))
    prioPath.close()

    c.drawPath(prioPath, prioFill)
    c.drawLine(left + dp(8.5f), y0, right, y0, prioStroke)

    // Filas de abajo: líneas completas
    c.drawLine(left, cy, right, cy, prioStroke)
    c.drawLine(left, cy + gap, right, cy + gap, prioStroke)
}
