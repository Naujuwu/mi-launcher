package com.mio.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max

// Tipos de toque dentro de la biblioteca
internal const val LIB_APP = 0
internal const val LIB_GROUP = 1
internal const val LIB_BACK = 2
internal const val LIB_ROW = 4
internal const val LIB_SEARCH = 3

// Clave especial: lista con todas las apps
internal const val LIB_ALL = "@all"

// Categorías especiales
internal const val LIB_RECENT = "Recientes"
internal const val LIB_NEW = "Recently Added"
internal const val LIB_HIDDEN = "Hidden"

private val LIB_ORDER = listOf(
    "Social",
    "Productividad",
    "Creatividad",
    "Entretenimiento",
    "Juegos",
    "Información y lectura",
    "Viajes",
    "Utilidades",
    "Otros"
)

private val SOCIAL_WORDS = listOf(
    "whatsapp", "telegram", "facebook", "instagram", "tiktok",
    "snapchat", "twitter", "discord", "messenger", "signal",
    "reddit", "linkedin", "pinterest", "threads", "bluesky"
)

private val ENTERTAINMENT_WORDS = listOf(
    "youtube", "spotify", "netflix", "music", "video", "disney",
    "hbo", "twitch", "podcast", "radio", "deezer", "soundcloud"
)

private val CREATIVE_WORDS = listOf(
    "camera", "gallery", "photo", "snapseed", "editor", "canva",
    "picsart", "capcut", "sketch", "draw", "paint"
)

private val PRODUCTIVITY_WORDS = listOf(
    "docs", "drive", "gmail", "mail", "calendar", "office", "word",
    "excel", "powerpoint", "notes", "keep", "onenote", "notion",
    "todo", "outlook", "teams", "zoom", "sheets", "slides", "pdf"
)

private val READING_WORDS = listOf(
    "news", "reader", "books", "kindle", "wikipedia", "weather",
    "pocket", "medium"
)

private val TRAVEL_WORDS = listOf(
    "maps", "uber", "didi", "cabify", "airbnb", "booking",
    "travel", "flight", "waze", "taxi", "transit"
)

private val SYSTEM_PREFIXES = listOf(
    "com.android.", "com.google.android.", "com.samsung.", "com.sec."
)

internal class LibGroup(
    val name: String,
    val pkgs: List<String>
)

internal class LibSection(
    val letter: Char,
    val y: Float
)

internal class LibHit(
    val rect: RectF,
    val kind: Int,
    val key: String?
)

internal class LibraryState(density: Float) {
    var groups: List<LibGroup> = emptyList()

    // null = vista general, LIB_ALL = todas las apps, otro = nombre de grupo
    var open: String? = null

    var scroll = 0f
    var savedScroll = 0f
    var maxScroll = 0f
    var lastY = 0f

    var velocity: VelocityTracker? = null
    var fling: ValueAnimator? = null

    val hits = ArrayList<LibHit>()
    val catCache = HashMap<String, String>()
    val tmp = Rect()

    // Lista alfabética (buscador de la biblioteca)
    var allSorted: List<String> = emptyList()
    val sections = ArrayList<LibSection>()
    val indexRect = RectF()

    val rowText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 17f * density
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        setShadowLayer(2f * density, 0f, 0.5f * density, 0x73000000)
    }

    val sectionText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 22f * density
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setShadowLayer(2f * density, 0f, 0.5f * density, 0x73000000)
    }

    val indexText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        textSize = 10.5f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }

    // Hidden: apps ocultas, se ven solo tras desbloquear con biometría
    val hidden = HashSet<String>()
    var hiddenLoaded = false
    var hiddenUnlocked = false

    // Apps quitadas de las páginas de inicio (siguen en la biblioteca)
    val offHome = HashSet<String>()
    var offHomeLoaded = false

    val installCache = HashMap<String, Long>()

    val placeholder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x38FFFFFF
    }

    // Desvanecido con blur progresivo arriba (estilo iOS)
    var node: RenderNode? = null
    var blurNode: RenderNode? = null

    val maskSharp = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    val maskBlur = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    var maskY2 = -1f
    var maskStart = -1f
    var maskEnd = -1f

    // Barra de búsqueda fija (coordenadas de pantalla, sin scroll)
    val searchRect = RectF()

    // Capa oscura suave bajo el cristal de las tarjetas (da legibilidad)
    val cardTint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x24000000
    }

    val card = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x30FFFFFF
    }

    val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 14.5f * density
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        setShadowLayer(2f * density, 0f, 0.5f * density, 0x73000000)
    }

    val cardBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x40FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = density
    }

    val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeCap = Paint.Cap.ROUND
    }

    val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        textSize = 17f * density
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 34f * density
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setShadowLayer(2f * density, 0f, 0.5f * density, 0x73000000)
    }
}

// ───────────── Estado y datos ─────────────

internal fun HomeView.libOnPage(): Boolean =
    currentPage == store.pages.size

internal fun HomeView.libProgress(): Float {
    if (width <= 0) return 0f

    val pos = currentPage - pageOffset / width

    return (pos - (store.pages.size - 1)).coerceIn(0f, 1f)
}

internal fun HomeView.libReset() {
    lib.fling?.cancel()
    lib.hiddenUnlocked = false
    lib.open = null
    lib.scroll = 0f
    lib.savedScroll = 0f
}

internal fun HomeView.libOpenGroup(key: String) {
    if (key == LIB_HIDDEN && !lib.hiddenUnlocked) {
        libAuthenticate {
            lib.hiddenUnlocked = true
            libShowGroup(key)
        }

        return
    }

    libShowGroup(key)
}

private fun HomeView.libShowGroup(key: String) {
    lib.fling?.cancel()
    lib.savedScroll = lib.scroll
    lib.open = key
    lib.scroll = 0f
    invalidate()
}

// Vuelve a bloquear Hidden (por ejemplo al abrir una app)
internal fun HomeView.libLockHidden() {
    if (!lib.hiddenUnlocked) return

    lib.hiddenUnlocked = false

    if (lib.open == LIB_HIDDEN) {
        lib.open = null
        lib.scroll = lib.savedScroll
    }

    invalidate()
}

internal fun HomeView.libAuthenticate(onSuccess: () -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        Toast.makeText(
            act,
            "Hidden requiere Android 9 o superior",
            Toast.LENGTH_SHORT
        ).show()

        return
    }

    val executor = act.mainExecutor

    val builder = BiometricPrompt.Builder(act)
        .setTitle("Hidden")
        .setSubtitle("Desbloquea para ver las apps ocultas")

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        builder.setAllowedAuthenticators(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )
    } else {
        builder.setNegativeButton("Cancelar", executor) { _, _ -> }
    }

    val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(
            result: BiometricPrompt.AuthenticationResult?
        ) {
            onSuccess()
        }

        override fun onAuthenticationError(
            errorCode: Int,
            errString: CharSequence?
        ) {
            // 5 = cancelado, 10 = cancelado por el usuario, 13 = botón negativo
            if (errorCode != 5 && errorCode != 10 && errorCode != 13) {
                Toast.makeText(
                    act,
                    errString ?: "No se pudo desbloquear",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    try {
        builder.build().authenticate(
            CancellationSignal(),
            executor,
            callback
        )
    } catch (e: Exception) {
        Toast.makeText(
            act,
            "Configura un bloqueo de pantalla para usar Hidden",
            Toast.LENGTH_LONG
        ).show()
    }
}

// ───────────── Apps ocultas ─────────────

internal fun HomeView.libHidden(): MutableSet<String> {
    if (!lib.hiddenLoaded) {
        lib.hidden.addAll(
            libPrefs().getStringSet("hidden", emptySet()) ?: emptySet()
        )

        lib.hiddenLoaded = true
    }

    return lib.hidden
}

private fun HomeView.libSaveHidden() {
    libPrefs()
        .edit()
        .putStringSet("hidden", HashSet(lib.hidden))
        .apply()
}

internal fun HomeView.libOffHome(): MutableSet<String> {
    if (!lib.offHomeLoaded) {
        lib.offHome.addAll(
            libPrefs().getStringSet("offhome", emptySet()) ?: emptySet()
        )

        lib.offHomeLoaded = true
    }

    return lib.offHome
}

private fun HomeView.libSaveOffHome() {
    libPrefs()
        .edit()
        .putStringSet("offhome", HashSet(lib.offHome))
        .apply()
}

// Remove from Home Screen: la app queda solo en la biblioteca
internal fun HomeView.libRemoveFromHome(pkg: String) {
    libOffHome().add(pkg)
    libSaveOffHome()
    reloadApps()
}

// Add to Home Screen: vuelve a colocarse en las páginas de inicio
internal fun HomeView.libAddToHome(pkg: String) {
    libOffHome().remove(pkg)
    libSaveOffHome()
    reloadApps()
}

internal fun HomeView.libHide(pkg: String) {
    libHidden().add(pkg)
    libSaveHidden()
    reloadApps()
}

internal fun HomeView.libUnhide(pkg: String) {
    libHidden().remove(pkg)
    libSaveHidden()
    reloadApps()
}

internal fun HomeView.libCloseGroup() {
    lib.fling?.cancel()
    lib.open = null
    lib.scroll = lib.savedScroll
    invalidate()
}

private fun HomeView.libPrefs() =
    act.getSharedPreferences("library", Context.MODE_PRIVATE)

private fun HomeView.libRecents(): List<String> =
    (libPrefs().getString("recent", "") ?: "")
        .split(",")
        .filter { it.isNotEmpty() }

internal fun HomeView.libPushRecent(pkg: String) {
    val list = libRecents().toMutableList()

    list.remove(pkg)
    list.add(0, pkg)

    libPrefs()
        .edit()
        .putString("recent", list.take(8).joinToString(","))
        .apply()

    libBuild()
}

private fun libHas(p: String, words: List<String>): Boolean =
    words.any { p.contains(it) }

@Suppress("DEPRECATION")
private fun HomeView.libCategoryOf(pkg: String): String {
    lib.catCache[pkg]?.let { return it }

    val info = try {
        act.packageManager.getApplicationInfo(pkg, 0)
    } catch (e: Exception) {
        null
    }

    val cat = info?.category ?: ApplicationInfo.CATEGORY_UNDEFINED

    val isGame = info != null &&
        (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0

    val p = pkg.lowercase()

    val result = when {
        isGame || cat == ApplicationInfo.CATEGORY_GAME -> "Juegos"
        cat == ApplicationInfo.CATEGORY_SOCIAL -> "Social"
        cat == ApplicationInfo.CATEGORY_AUDIO ||
            cat == ApplicationInfo.CATEGORY_VIDEO -> "Entretenimiento"
        cat == ApplicationInfo.CATEGORY_IMAGE -> "Creatividad"
        cat == ApplicationInfo.CATEGORY_NEWS -> "Información y lectura"
        cat == ApplicationInfo.CATEGORY_MAPS -> "Viajes"
        cat == ApplicationInfo.CATEGORY_PRODUCTIVITY -> "Productividad"
        libHas(p, SOCIAL_WORDS) -> "Social"
        libHas(p, ENTERTAINMENT_WORDS) -> "Entretenimiento"
        libHas(p, CREATIVE_WORDS) -> "Creatividad"
        libHas(p, PRODUCTIVITY_WORDS) -> "Productividad"
        libHas(p, READING_WORDS) -> "Información y lectura"
        libHas(p, TRAVEL_WORDS) -> "Viajes"
        SYSTEM_PREFIXES.any { p.startsWith(it) } -> "Utilidades"
        else -> "Otros"
    }

    lib.catCache[pkg] = result

    return result
}

private fun HomeView.libInstallTime(pkg: String): Long =
    lib.installCache.getOrPut(pkg) {
        try {
            act.packageManager.getPackageInfo(pkg, 0).firstInstallTime
        } catch (e: Exception) {
            0L
        }
    }

private const val INDEX_LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ#"

private fun libNorm(label: String): String =
    Normalizer.normalize(label, Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")

private fun libLetter(label: String): Char {
    val c = libNorm(label).trim().firstOrNull()?.uppercaseChar() ?: return '#'

    return if (c in 'A'..'Z') c else '#'
}

private fun libRank(letter: Char): Int =
    if (letter == '#') 26 else letter - 'A'

// Barra de búsqueda fija: vista general y lista alfabética
internal fun HomeView.libHasBar(): Boolean =
    lib.open == null || lib.open == LIB_ALL

internal fun HomeView.libBuild() {
    val hidden = libHidden()

    val buckets = LinkedHashMap<String, MutableList<String>>()

    for (name in LIB_ORDER) {
        buckets[name] = mutableListOf()
    }

    val visible = apps.keys.filter { it !in hidden }

    for (pkg in visible) {
        buckets.getValue(libCategoryOf(pkg)).add(pkg)
    }

    val out = ArrayList<LibGroup>()

    // Primera fila: Recientes y Recently Added
    val recents = libRecents()
        .filter { apps.containsKey(it) && it !in hidden }
        .take(4)

    out.add(LibGroup(LIB_RECENT, recents))

    val added = visible
        .sortedByDescending { libInstallTime(it) }
        .take(4)

    out.add(LibGroup(LIB_NEW, added))

    for ((name, list) in buckets) {
        if (list.isNotEmpty()) {
            out.add(LibGroup(name, list))
        }
    }

    // Hidden siempre es la última categoría
    val hiddenApps = apps.keys.filter { it in hidden }

    out.add(LibGroup(LIB_HIDDEN, hiddenApps))

    lib.groups = out

    // Lista vertical alfabética (A-Z y al final #)
    lib.allSorted = visible.sortedWith(
        compareBy<String>(
            { libRank(libLetter(apps[it]?.label ?: it)) },
            { libNorm(apps[it]?.label ?: it).lowercase() }
        )
    )

    invalidate()
}

// ───────────── Toques ─────────────

internal fun HomeView.libTouchDown(e: MotionEvent) {
    lib.fling?.cancel()
    lib.velocity?.recycle()

    lib.velocity = VelocityTracker.obtain().also {
        it.addMovement(e)
    }
}

internal fun HomeView.libTrack(e: MotionEvent) {
    lib.velocity?.addMovement(e)
}

internal fun HomeView.libScrollTo(y: Float) {
    val dy = y - lib.lastY
    lib.lastY = y

    lib.scroll = (lib.scroll - dy).coerceIn(0f, lib.maxScroll)

    invalidate()
}

internal fun HomeView.libEndScroll() {
    val vt = lib.velocity ?: return

    vt.computeCurrentVelocity(1000)
    val vy = vt.yVelocity

    vt.recycle()
    lib.velocity = null

    if (abs(vy) < dp(200f)) return

    val start = lib.scroll
    val target = (start - vy * 0.35f).coerceIn(0f, lib.maxScroll)

    if (target == start) return

    val a = ValueAnimator.ofFloat(start, target)
    a.duration = 450
    a.interpolator = DecelerateInterpolator()

    a.addUpdateListener {
        lib.scroll = it.animatedValue as Float
        invalidate()
    }

    lib.fling = a
    a.start()
}

internal fun HomeView.libReleaseTracker() {
    lib.velocity?.recycle()
    lib.velocity = null
}

internal fun HomeView.libTap(x: Float, y: Float) {
    // La barra de búsqueda está fija encima del contenido
    if (libHasBar() && lib.searchRect.contains(x, y)) {
        if (lib.open == null) libOpenGroup(LIB_ALL) else libCloseGroup()
        return
    }

    // Índice alfabético de la derecha
    if (lib.open == LIB_ALL && lib.indexRect.contains(x, y)) {
        libJumpToIndex(y)
        return
    }

    val cy = y + lib.scroll

    for (i in lib.hits.indices.reversed()) {
        val h = lib.hits[i]

        if (!h.rect.contains(x, cy)) continue

        when (h.kind) {
            LIB_APP, LIB_ROW -> h.key?.let { launch(it) }
            LIB_GROUP -> h.key?.let { libOpenGroup(it) }
            LIB_BACK -> libCloseGroup()
        }

        return
    }

    // Tocar fuera de las apps cierra la categoría abierta
    if (lib.open != null && lib.open != LIB_ALL) {
        libCloseGroup()
    }
}

// Salta a la letra tocada en el índice
private fun HomeView.libJumpToIndex(y: Float) {
    val r = lib.indexRect
    val step = r.height() / INDEX_LETTERS.length

    val i = ((y - r.top) / step).toInt()
        .coerceIn(0, INDEX_LETTERS.length - 1)

    val sec = lib.sections.firstOrNull { libRank(it.letter) >= i }
        ?: lib.sections.lastOrNull()
        ?: return

    lib.fling?.cancel()

    lib.scroll = (sec.y - (libAreaTop() + dp(54f) + dp(8f)))
        .coerceIn(0f, lib.maxScroll)

    invalidate()
}

// ───────────── Dibujo ─────────────

private fun HomeView.libFit(
    text: String,
    maxW: Float,
    p: Paint = lib.label
): String {
    if (p.measureText(text) <= maxW) return text

    var s = text

    while (s.isNotEmpty() && p.measureText(s + "…") > maxW) {
        s = s.dropLast(1)
    }

    return s + "…"
}

// Línea base para que el texto quede centrado en vertical sobre centerY
private fun HomeView.libBaseline(p: Paint, centerY: Float): Float {
    p.getTextBounds("B", 0, 1, lib.tmp)

    return centerY + lib.tmp.height() / 2f
}

// Misma altura que la primera fila de iconos de las páginas
internal fun HomeView.libAreaTop(): Float =
    gridTop + (cellH - iconSize - dp(18f)) / 2f

// Máscaras del desvanecido superior. Devuelve el alto de la franja.
private fun HomeView.libEnsureMasks(areaTop: Float) {
    val bar = libHasBar()

    val holdStart = if (bar) areaTop else topInset * 0.5f
    val holdEnd = if (bar) areaTop + dp(54f) else topInset + dp(8f)
    val y2 = holdEnd + dp(24f)

    if (lib.maskY2 == y2 &&
        lib.maskStart == holdStart &&
        lib.maskEnd == holdEnd
    ) {
        return
    }

    val pos = floatArrayOf(0f, holdStart / y2, holdEnd / y2, 1f)

    // Contenido nítido: invisible arriba, aparece al bajar de la barra
    lib.maskSharp.shader = LinearGradient(
        0f,
        0f,
        0f,
        y2,
        intArrayOf(0x00FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0xFFFFFFFF.toInt()),
        pos,
        Shader.TileMode.CLAMP
    )

    // Contenido desenfocado: se desvanece hacia el borde de arriba
    // y también al alejarse de la barra hacia abajo
    lib.maskBlur.shader = LinearGradient(
        0f,
        0f,
        0f,
        y2,
        intArrayOf(0x00FFFFFF, 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0x00FFFFFF),
        pos,
        Shader.TileMode.CLAMP
    )

    lib.maskY2 = y2
    lib.maskStart = holdStart
    lib.maskEnd = holdEnd
}

internal fun HomeView.drawLibrary(c: Canvas, offX: Float) {
    val w = width.toFloat()
    val h = height.toFloat()

    lib.hits.clear()

    val areaTop = libAreaTop()
    var bottom = areaTop

    // El contenido sube por detrás de la barra de estado
    val drawContent: (Canvas) -> Unit = { cv ->
        cv.save()
        cv.clipRect(offX, 0f, offX + w, h)
        cv.translate(offX, -lib.scroll)

        bottom = if (lib.open == null) {
            drawLibraryOverview(cv, areaTop)
        } else {
            drawLibraryGroup(cv, areaTop)
        }

        cv.restore()
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        c.isHardwareAccelerated
    ) {
        libEnsureMasks(areaTop)

        val y2 = lib.maskY2

        // Contenido normal, grabado una sola vez
        val node = lib.node ?: RenderNode("libContent").also { lib.node = it }
        node.setPosition(0, 0, width, height)

        val rc = node.beginRecording()
        drawContent(rc)
        node.endRecording()

        // Copia desenfocada
        val bnode = lib.blurNode
            ?: RenderNode("libBlur").also { lib.blurNode = it }

        bnode.setPosition(0, 0, width, height)
        bnode.setRenderEffect(
            RenderEffect.createBlurEffect(
                dp(12f),
                dp(12f),
                Shader.TileMode.CLAMP
            )
        )

        val bc = bnode.beginRecording()
        bc.drawRenderNode(node)
        bnode.endRecording()

        // Nítido: se desvanece al subir hacia la barra
        val sc = c.saveLayer(offX, 0f, offX + w, h, null)
        c.drawRenderNode(node)
        c.drawRect(offX, 0f, offX + w, y2, lib.maskSharp)
        c.restoreToCount(sc)

        // Desenfocado: toma el relevo arriba y se desvanece hacia el borde
        val sc2 = c.saveLayer(offX, 0f, offX + w, y2, null)
        c.drawRenderNode(bnode)
        c.drawRect(offX, 0f, offX + w, y2, lib.maskBlur)
        c.restoreToCount(sc2)
    } else {
        drawContent(c)
    }

    lib.maxScroll = max(
        0f,
        bottom - h + bottomInset + dp(24f)
    )

    if (lib.scroll > lib.maxScroll) {
        lib.scroll = lib.maxScroll
    }
}

// Barra de búsqueda fija: se queda en su lugar mientras las categorías suben
internal fun HomeView.drawLibraryBar(c: Canvas) {
    if (!libHasBar()) return

    val offX = (store.pages.size - currentPage) * width + pageOffset

    if (offX <= -width || offX >= width) return

    val w = width.toFloat()
    val side = dp(32f)
    val areaTop = libAreaTop()

    val field = lib.searchRect
    field.set(side, areaTop, w - side, areaTop + dp(54f))

    c.save()
    c.translate(offX, 0f)

    c.drawRoundRect(field, dp(27f), dp(27f), lib.cardTint)
    c.drawRoundRect(field, dp(27f), dp(27f), lib.card)
    c.drawRoundRect(field, dp(27f), dp(27f), lib.cardBorder)

    val rowY = field.centerY()
    // Lupa de SF Symbols y texto, centrados como grupo
    val label = "App Library"
    val iconW = dp(18f)
    val gapIT = dp(9f)
    val textW = lib.hint.measureText(label)

    val startX = field.centerX() - (iconW + gapIT + textW) / 2f

    SfSymbols.draw(
        c,
        "magnifyingglass",
        startX + iconW / 2f,
        rowY,
        dp(19f),
        0xFFFFFFFF.toInt(),
        255,
        0.075f
    )

    c.drawText(
        label,
        startX + iconW + gapIT,
        libBaseline(lib.hint, rowY),
        lib.hint
    )

    if (lib.open == LIB_ALL) {
        drawLibraryIndex(c, w)
    }

    c.restore()
}

// Índice A-Z a la derecha de la lista (fijo, no se desplaza)
private fun HomeView.drawLibraryIndex(c: Canvas, w: Float) {
    val top = libAreaTop() + dp(54f) + dp(26f)
    val bottom = height - bottomInset - dp(26f)
    val step = (bottom - top) / INDEX_LETTERS.length
    val cx = w - dp(15f)

    lib.indexRect.set(w - dp(38f), top, w, bottom)

    val fm = lib.indexText.fontMetrics

    for (i in INDEX_LETTERS.indices) {
        val cy = top + (i + 0.5f) * step

        c.drawText(
            INDEX_LETTERS[i].toString(),
            cx,
            cy - (fm.ascent + fm.descent) / 2f,
            lib.indexText
        )
    }
}

private fun HomeView.drawLibraryOverview(
    c: Canvas,
    areaTop: Float
): Float {
    val w = width.toFloat()
    val side = dp(32f)
    val gap = dp(16f)
    val cardW = (w - side * 2f - gap) / 2f
    val rowH = cardW + dp(48f)

    // (la barra de búsqueda se dibuja aparte, fija arriba)
    val y = areaTop + dp(54f) + dp(30f)

    // Tarjetas de categorías
    val groups = lib.groups

    val pad = cardW * 0.09f
    val inner = cardW * 0.065f
    val icon = (cardW - pad * 2f - inner) / 2f

    for (i in groups.indices) {
        val g = groups[i]

        val left = side + (i % 2) * (cardW + gap)
        val top = y + (i / 2) * rowH

        val card = RectF(left, top, left + cardW, top + cardW)

        c.drawRoundRect(card, dp(24f), dp(24f), lib.cardTint)
        c.drawRoundRect(card, dp(24f), dp(24f), lib.card)
        c.drawRoundRect(card, dp(24f), dp(24f), lib.cardBorder)

        lib.hits.add(LibHit(RectF(card), LIB_GROUP, g.name))

        // Hidden bloqueado: solo se ven huecos grises, sin iconos reales
        val locked = g.name == LIB_HIDDEN && !lib.hiddenUnlocked

        if (locked) {
            drawLibraryPlaceholders(c, card, pad, inner, icon)

            c.drawText(
                libFit(g.name, cardW),
                card.centerX(),
                card.bottom + dp(22f),
                lib.label
            )

            continue
        }

        for (slot in 0 until 4) {
            val l = card.left + pad + (slot % 2) * (icon + inner)
            val t = card.top + pad + (slot / 2) * (icon + inner)

            if (slot == 3 && g.pkgs.size > 4) {
                drawLibraryCluster(c, g, l, t, icon)
                continue
            }

            val pkg = g.pkgs.getOrNull(slot) ?: continue
            val app = apps[pkg] ?: continue

            val r = RectF(l, t, l + icon, t + icon)

            c.drawBitmap(app.icon, null, r, iconPaint)

            lib.hits.add(LibHit(r, LIB_APP, pkg))
        }

        for (slot in 0 until 4) {
            val l = card.left + pad + (slot % 2) * (icon + inner)
            val t = card.top + pad + (slot / 2) * (icon + inner)

            if (slot == 3 && g.pkgs.size > 4) {
                drawLibraryClusterBadges(c, g, l, t, icon)
            } else {
                val pkg = g.pkgs.getOrNull(slot)

                if (pkg != null) drawBadge(c, pkg, l, t, icon)
            }
        }

        c.drawText(
            libFit(g.name, cardW),
            card.centerX(),
            card.bottom + dp(22f),
            lib.label
        )
    }

    val rows = (groups.size + 1) / 2

    return y + rows * rowH
}

// Huecos grises de la categoría Hidden mientras está bloqueada
private fun HomeView.drawLibraryPlaceholders(
    c: Canvas,
    card: RectF,
    pad: Float,
    inner: Float,
    icon: Float
) {
    val r = RectF()
    val rad = icon * 0.24f

    for (slot in 0 until 3) {
        val l = card.left + pad + (slot % 2) * (icon + inner)
        val t = card.top + pad + (slot / 2) * (icon + inner)

        r.set(l, t, l + icon, t + icon)
        c.drawRoundRect(r, rad, rad, lib.placeholder)
    }

    val mini = icon * 0.46f
    val mg = icon * 0.08f

    val l0 = card.left + pad + (icon + inner)
    val t0 = card.top + pad + (icon + inner)

    for (k in 0 until 4) {
        val ml = l0 + (k % 2) * (mini + mg)
        val mt = t0 + (k / 2) * (mini + mg)

        r.set(ml, mt, ml + mini, mt + mini)
        c.drawRoundRect(r, mini * 0.24f, mini * 0.24f, lib.placeholder)
    }
}

// Cada app del mini grupo lleva su propia burbuja
private fun HomeView.drawLibraryClusterBadges(
    c: Canvas,
    g: LibGroup,
    left: Float,
    top: Float,
    icon: Float
) {
    val mini = icon * 0.46f
    val mg = icon * 0.08f

    for (k in 0 until 4) {
        val pkg = g.pkgs.getOrNull(3 + k) ?: break

        val ml = left + (k % 2) * (mini + mg)
        val mt = top + (k / 2) * (mini + mg)

        drawBadge(c, pkg, ml, mt, mini)
    }
}

private fun HomeView.drawLibraryCluster(
    c: Canvas,
    g: LibGroup,
    left: Float,
    top: Float,
    icon: Float
) {
    val mini = icon * 0.46f
    val mg = icon * 0.08f

    for (k in 0 until 4) {
        val pkg = g.pkgs.getOrNull(3 + k) ?: break
        val app = apps[pkg] ?: continue

        val ml = left + (k % 2) * (mini + mg)
        val mt = top + (k / 2) * (mini + mg)

        c.drawBitmap(
            app.icon,
            null,
            RectF(ml, mt, ml + mini, mt + mini),
            iconPaint
        )
    }

    lib.hits.add(
        LibHit(
            RectF(left, top, left + icon, top + icon),
            LIB_GROUP,
            g.name
        )
    )
}

private fun HomeView.drawLibraryGroup(
    c: Canvas,
    areaTop: Float
): Float {
    val key = lib.open ?: return areaTop

    if (key == LIB_ALL) return drawLibraryList(c, areaTop)

    val pkgs: List<String>
    val title: String

    if (key == LIB_ALL) {
        pkgs = apps.keys.filter { it !in libHidden() }
        title = "Todas las apps"
    } else {
        val g = lib.groups.firstOrNull { it.name == key }

        if (g == null) {
            libReset()
            return areaTop
        }

        pkgs = g.pkgs
        title = g.name
    }

    val off = (cellH - iconSize - dp(18f)) / 2f
    val rows = max(1, (pkgs.size + cols - 1) / cols)

    // Bloque (título + cuadrícula) centrado; si es largo, empieza arriba y hace scroll
    val baselineOff = dp(34f)
    val gapToIcons = dp(48f)

    val blockH = baselineOff + gapToIcons - off + rows * cellH
    val y0 = max(areaTop, height * 0.52f - blockH / 2f)

    // Título grande, en negrita, alineado a la izquierda con los iconos
    val iconLeft0 = gridLeft + (cellW - iconSize) / 2f

    c.drawText(title, iconLeft0, y0 + baselineOff, lib.title)

    // Cuadrícula de apps en cuatro columnas
    val iconTop0 = y0 + baselineOff + gapToIcons

    for (i in pkgs.indices) {
        val col = i % cols
        val row = i / cols

        val cellLeft = gridLeft + col * cellW
        val iconTop = iconTop0 + row * cellH
        val cellTop = iconTop - off

        drawSlot(
            c,
            pkgs[i],
            cellLeft + (cellW - iconSize) / 2f,
            iconTop,
            iconSize,
            true
        )

        lib.hits.add(
            LibHit(
                RectF(cellLeft, cellTop, cellLeft + cellW, cellTop + cellH),
                LIB_APP,
                pkgs[i]
            )
        )
    }

    return y0 + blockH
}

// Mantener pulsada una app de la biblioteca abre su menú
internal fun HomeView.libLongPress() {
    val cy = downY + lib.scroll

    for (i in lib.hits.indices.reversed()) {
        val h = lib.hits[i]

        if (
            (h.kind != LIB_APP && h.kind != LIB_ROW) ||
            !h.rect.contains(downX, cy)
        ) continue

        val pkg = h.key ?: return

        val r = RectF(h.rect)
        r.offset(0f, -lib.scroll)

        // Fila de la lista alfabética: el icono queda a la izquierda
        if (h.kind == LIB_ROW) {
            val il = libListIcon()
            val side = libListSide()
            val top = r.top + (r.height() - il) / 2f

            openAppMenu(pkg, RectF(side, top, side + il, top + il), true, false)

            return
        }

        // Celda grande (categoría abierta) o icono pequeño (tarjeta)
        val isCell = r.width() >= iconSize * 1.2f

        val icon = if (isCell) {
            val off = (r.height() - iconSize - dp(18f)) / 2f

            RectF(
                r.centerX() - iconSize / 2f,
                r.top + off,
                r.centerX() + iconSize / 2f,
                r.top + off + iconSize
            )
        } else {
            r
        }

        openAppMenu(pkg, icon, true, isCell)

        return
    }
}

private fun HomeView.libListIcon(): Float = dp(52f)

private fun HomeView.libListSide(): Float = dp(20f)

// Todas las apps: lista vertical y alfabética, con letras de sección
private fun HomeView.drawLibraryList(c: Canvas, areaTop: Float): Float {
    val w = width.toFloat()
    val side = libListSide()
    val il = libListIcon()
    val rowH = dp(72f)
    val hdrH = dp(44f)
    val textX = side + il + dp(16f)
    val maxText = w - textX - dp(44f)

    var y = areaTop + dp(54f) + dp(20f)
    var last = ' '

    lib.sections.clear()

    for (pkg in lib.allSorted) {
        val app = apps[pkg] ?: continue
        val letter = libLetter(app.label)

        if (letter != last) {
            last = letter

            lib.sections.add(LibSection(letter, y))

            c.drawText(
                letter.toString(),
                side,
                y + dp(32f),
                lib.sectionText
            )

            y += hdrH
        }

        val top = y + (rowH - il) / 2f
        val r = RectF(side, top, side + il, top + il)

        c.drawBitmap(app.icon, null, r, iconPaint)

        drawBadge(c, pkg, side, top, il)

        c.drawText(
            libFit(app.label, maxText, lib.rowText),
            textX,
            libBaseline(lib.rowText, y + rowH / 2f),
            lib.rowText
        )

        lib.hits.add(LibHit(RectF(0f, y, w, y + rowH), LIB_ROW, pkg))

        y += rowH
    }

    return y
}
