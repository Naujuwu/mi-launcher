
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
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.widget.Toast
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal const val LIB_APP = 0
internal const val LIB_GROUP = 1
internal const val LIB_BACK = 2
internal const val LIB_ROW = 4
internal const val LIB_SEARCH = 3

internal const val LIB_ALL = "@all"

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
    var open: String? = null

    // Animación de apertura/cierre de una categoría (de tarjeta a pantalla)
    var groupProgress = 1f
    var groupAnim: ValueAnimator? = null
    val groupSrc = RectF()
    var groupClosing = false

    var scroll = 0f
    var savedScroll = 0f
    var maxScroll = 0f
    var lastY = 0f

    var velocity: VelocityTracker? = null
    var fling: ValueAnimator? = null

    val hits = ArrayList<LibHit>()
    val catCache = HashMap<String, String>()
    val tmp = Rect()

    var allSorted: List<String> = emptyList()
    val sections = ArrayList<LibSection>()
    val indexRect = RectF()

    val rowText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 16f * density
        typeface = SfFont.regular()
        setShadowLayer(2f * density, 0f, 0.5f * density, 0x73000000)
    }

    val sectionText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 22f * density
        typeface = SfFont.bold()
        setShadowLayer(2f * density, 0f, 0.5f * density, 0x73000000)
    }

    val indexText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        textSize = 9.5f * density
        textAlign = Paint.Align.CENTER
        typeface = SfFont.bold()
    }

    val hidden = HashSet<String>()
    var hiddenLoaded = false
    var hiddenUnlocked = false

    val offHome = HashSet<String>()
    var offHomeLoaded = false

    val installCache = HashMap<String, Long>()

    val placeholder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x38FFFFFF
    }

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

    // Búsqueda de apps
    var query = ""
    var results: List<String> = emptyList()
    var edit: EditText? = null
    var prevSoft = 0
    var kbShown = false
    val clearRect = RectF()

    val searchRect = RectF()
    val cancelRect = RectF()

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
        typeface = SfFont.regular()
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
        typeface = SfFont.regular()
    }

    val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 34f * density
        typeface = SfFont.bold()
        setShadowLayer(2f * density, 0f, 0.5f * density, 0x73000000)
    }
}

internal fun HomeView.libOnPage(): Boolean =
    currentPage == store.pages.size

internal fun HomeView.libProgress(): Float {
    if (width <= 0) return 0f
    val pos = currentPage - pageOffset / width
    return (pos - (store.pages.size - 1)).coerceIn(0f, 1f)
}

internal fun HomeView.libReset() {
    libStopSearchInput()
    lib.fling?.cancel()
    lib.hiddenUnlocked = false
    lib.groupAnim?.cancel()
    lib.groupProgress = 1f
    lib.groupClosing = false
    lib.open = null
    lib.scroll = 0f
    lib.savedScroll = 0f
}

internal fun HomeView.libOpenGroup(key: String) {
    if (key == LIB_HIDDEN && !lib.hiddenUnlocked) {
        libAuthenticate {
            // solo desbloquear: la tarjeta pasa de placeholders a mostrar sus apps
            lib.hiddenUnlocked = true
            invalidate()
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

    // La tarjeta pulsada crece hasta ocupar la pantalla
    if (key != LIB_ALL && !lib.groupSrc.isEmpty) {
        lib.groupProgress = 0f
        libAnimateGroup(1f, null)
    } else {
        lib.groupAnim?.cancel()
        lib.groupProgress = 1f
        invalidate()
    }

    if (key == LIB_ALL) libStartSearchInput()
}

private fun libLerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun HomeView.libAnimateGroup(to: Float, onEnd: (() -> Unit)?) {
    lib.groupAnim?.cancel()

    val a = ValueAnimator.ofFloat(lib.groupProgress, to)

    Motion.standard(a, entering = to > 0f)

    a.addUpdateListener {
        lib.groupProgress = it.animatedValue as Float
        invalidate()
    }

    if (onEnd != null) {
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: android.animation.Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (!cancelled) onEnd()
            }
        })
    }

    lib.groupAnim = a
    a.start()
}

// Rectángulo del icono de una app de la biblioteca (para el zoom al abrir)
private fun HomeView.libIconRect(h: LibHit): RectF {
    val r = RectF(h.rect)
    r.offset(0f, -lib.scroll)

    if (h.kind == LIB_ROW) {
        val il = libListIcon()
        val side = libListSide()
        val top = r.top + (r.height() - il) / 2f

        return RectF(side, top, side + il, top + il)
    }

    if (r.width() >= baseIconSize * 1.2f) {
        val off = (r.height() - iconSize - dp(18f)) / 2f

        return RectF(
            r.centerX() - iconSize / 2f,
            r.top + off,
            r.centerX() + iconSize / 2f,
            r.top + off + iconSize
        )
    }

    return r
}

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

internal fun HomeView.libRemoveFromHome(pkg: String) {
    libOffHome().add(pkg)
    libSaveOffHome()
    reloadApps()
}

internal fun HomeView.libAddToHome(pkg: String) {
    // Una app oculta se muestra de nuevo al añadirla al inicio
    if (libHidden().remove(pkg)) libSaveHidden()

    libOffHome().remove(pkg)
    libSaveOffHome()
    reloadApps()
}

// Mantener pulsada una app de la biblioteca: se arrastra hasta el inicio,
// esté o no ya en él (se puede tener varias copias).
internal fun HomeView.libStartDrag(pkg: String) {
    closeAppMenu()
    lib.fling?.cancel()
    resetHover()

    dragPkg = pkg
    dragFromLibrary = true

    srcInDock = false
    srcPage = -1
    srcIndex = -1

    dragX = lastX
    dragY = lastY

    edgeDir = 0
    mode = MODE_DRAG

    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    parent?.requestDisallowInterceptTouchEvent(true)
    invalidate()
}

// Suelta la app arrastrada desde la biblioteca en un espacio libre del inicio
internal fun HomeView.dropFromLibrary(pkg: String) {
    // Sobre la propia biblioteca no hay dónde soltar
    if (libOnPage()) return

    val dIdx = dockCellAt(dragX, dragY)
    val gIdx = if (dIdx >= 0) -1 else gridCellAt(dragX, dragY)
    val idx = if (dIdx >= 0) dIdx else gIdx

    if (idx < 0) return

    val slots: Array<String?> = if (dIdx >= 0) {
        store.dock
    } else {
        appPageOrNull() ?: return
    }

    // Solo se suelta en un espacio libre
    if (slots.getOrNull(idx) != null) return

    // Copia en ese espacio: la app puede estar varias veces en el inicio
    slots[idx] = pkg

    // Si estaba fuera del inicio u oculta, vuelve a mostrarse
    if (pkg in libOffHome() || pkg in libHidden()) {
        libAddToHome(pkg)
    }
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
    val open = lib.open

    // La categoría se encoge de vuelta a su tarjeta
    if (
        open != null &&
        open != LIB_ALL &&
        !lib.groupClosing &&
        !lib.groupSrc.isEmpty
    ) {
        lib.fling?.cancel()
        lib.groupClosing = true

        libAnimateGroup(0f) { libFinishClose() }
        return
    }

    libFinishClose()
}

private fun HomeView.libFinishClose() {
    libStopSearchInput()
    lib.groupAnim?.cancel()
    lib.groupClosing = false
    lib.groupProgress = 1f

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

    val hiddenApps = apps.keys.filter { it in hidden }
    out.add(LibGroup(LIB_HIDDEN, hiddenApps))

    lib.groups = out

    lib.allSorted = visible.sortedWith(
        compareBy<String>(
            { libRank(libLetter(appName(it))) },
            { libNorm(appName(it)).lowercase() }
        )
    )

    if (lib.query.isNotBlank()) lib.results = libComputeResults()

    invalidate()
}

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
    if (lib.kbShown) libHideKeyboard()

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

    // Desplazamiento limpio: sigue la velocidad del dedo y se posa sin rebote
    val a = ValueAnimator.ofFloat(start, target)
    Motion.spring(a, start, target, -vy, Motion.FLING_RESPONSE)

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
    if (lib.groupClosing) return

    if (lib.open == LIB_ALL && lib.cancelRect.contains(x, y)) {
        libCloseGroup()
        return
    }

    // "X" dentro de la barra: borra lo escrito
    if (
        lib.open == LIB_ALL &&
        lib.query.isNotEmpty() &&
        lib.clearRect.contains(x, y)
    ) {
        lib.edit?.setText("")
        return
    }

    if (libHasBar() && lib.searchRect.contains(x, y)) {
        if (lib.open == null) libOpenGroup(LIB_ALL) else libFocusSearch()
        return
    }

    if (lib.open == LIB_ALL && lib.indexRect.contains(x, y)) {
        libJumpToIndex(y)
        return
    }

    val cy = y + lib.scroll
    for (i in lib.hits.indices.reversed()) {
        val h = lib.hits[i]
        if (!h.rect.contains(x, cy)) continue
        when (h.kind) {
            LIB_APP, LIB_ROW -> h.key?.let {
                libHideKeyboard()
                launch(it, libIconRect(h))
            }
            LIB_GROUP -> h.key?.let {
                lib.groupSrc.set(h.rect)
                lib.groupSrc.offset(0f, -lib.scroll)
                libOpenGroup(it)
            }
            LIB_BACK -> libCloseGroup()
        }
        return
    }

    if (lib.open != null && lib.open != LIB_ALL) libCloseGroup()
}

private fun HomeView.libJumpToIndex(y: Float) {
    val r = lib.indexRect
    val step = r.height() / INDEX_LETTERS.length
    val i = ((y - r.top) / step).toInt()
        .coerceIn(0, INDEX_LETTERS.length - 1)

    val sec = lib.sections.firstOrNull { libRank(it.letter) >= i }
        ?: lib.sections.lastOrNull()
        ?: return

    lib.fling?.cancel()
    lib.scroll = (sec.y - (libAreaTop() + libBarH() + dp(8f)))
        .coerceIn(0f, lib.maxScroll)

    invalidate()
}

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

private fun HomeView.libBaseline(p: Paint, centerY: Float): Float {
    p.getTextBounds("B", 0, 1, lib.tmp)
    return centerY + lib.tmp.height() / 2f
}

// Medidas de la barra de búsqueda tomadas de iOS (iPhone de 393 pt de ancho):
// 1 pt = width / 393
internal fun HomeView.libU(): Float = width / 393f

// Alto de la barra: 47 pt
internal fun HomeView.libBarH(): Float = 47f * libU()

// Margen lateral de la barra: 24 pt
internal fun HomeView.libBarSide(): Float = 24f * libU()

// Borde derecho de la barra: cerrada ocupa todo el ancho; abierta deja
// sitio a "Cancel" (esquina derecha de la barra a 300 pt)
internal fun HomeView.libBarRight(expanded: Boolean): Float =
    if (expanded) width - 93f * libU() else width - libBarSide()

// Izquierda del texto cuando la lista está abierta: 46,7 pt desde la barra
internal fun HomeView.libBarTextX(): Float = libBarSide() + 46.7f * libU()

// La barra superior de la biblioteca no se mueve con los iconos grandes
internal fun HomeView.libAreaTop(): Float =
    gridTop + (cellH - baseIconSize - dp(18f)) / 2f

private fun HomeView.libEnsureMasks(areaTop: Float) {
    val bar = libHasBar()
    val holdStart = if (bar) areaTop else topInset * 0.5f
    val holdEnd = if (bar) areaTop + libBarH() else topInset + dp(8f)
    val y2 = holdEnd + dp(24f)

    if (lib.maskY2 == y2 &&
        lib.maskStart == holdStart &&
        lib.maskEnd == holdEnd
    ) return

    val pos = floatArrayOf(0f, holdStart / y2, holdEnd / y2, 1f)

    lib.maskSharp.shader = LinearGradient(
        0f, 0f, 0f, y2,
        intArrayOf(0x00FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0xFFFFFFFF.toInt()),
        pos,
        Shader.TileMode.CLAMP
    )

    lib.maskBlur.shader = LinearGradient(
        0f, 0f, 0f, y2,
        intArrayOf(0x00FFFFFF, 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0x00FFFFFF),
        pos,
        Shader.TileMode.CLAMP
    )

    lib.maskY2 = y2
    lib.maskStart = holdStart
    lib.maskEnd = holdEnd
}

private val libScrimPaint = Paint()

internal fun HomeView.drawLibrary(c: Canvas, offX: Float) {
    val w = width.toFloat()
    val h = height.toFloat()

    lib.hits.clear()

    // Lista alfabética: mismo velo oscuro que Spotlight sobre el fondo
    // desenfocado
    if (libListBlurT > 0.01f) {
        libScrimPaint.color = Color.argb(
            (255 * BACKDROP_SCRIM * libListBlurT).toInt().coerceIn(0, 255),
            0, 0, 0
        )

        c.drawRect(offX, 0f, offX + w, h, libScrimPaint)
    }

    // Cuánto de la biblioteca está a la vista mientras entra (0 → 1)
    libEnter = if (Motion.enabled()) {
        (1f - abs(offX) / w).coerceIn(0f, 1f)
    } else {
        1f
    }

    val areaTop = libAreaTop()
    var bottom = areaTop

    val drawContent: (Canvas) -> Unit = { cv ->
        val gp = lib.groupProgress
        val growing = gp < 0.999f &&
            lib.open != null &&
            lib.open != LIB_ALL

        val outer = if (growing) {
            val n = cv.save()
            val src = lib.groupSrc

            val sc = libLerp(
                (src.width() / w).coerceAtLeast(0.12f),
                1f,
                gp
            )

            cv.translate(
                libLerp(src.centerX(), w / 2f, gp),
                libLerp(src.centerY(), h / 2f, gp)
            )
            cv.scale(sc, sc)
            cv.translate(-w / 2f, -h / 2f)

            cv.saveLayerAlpha(
                -w,
                -h,
                w * 2f,
                h * 2f,
                (255 * kotlin.math.min(1f, gp * 2.2f)).toInt()
            )

            n
        } else {
            -1
        }

        cv.save()
        cv.clipRect(offX, 0f, offX + w, h)
        cv.translate(offX, -lib.scroll)

        bottom = if (lib.open == null) {
            drawLibraryOverview(cv, areaTop)
        } else {
            drawLibraryGroup(cv, areaTop)
        }

        cv.restore()

        if (outer >= 0) cv.restoreToCount(outer)
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        c.isHardwareAccelerated
    ) {
        libEnsureMasks(areaTop)
        val y2 = lib.maskY2

        val node = lib.node ?: RenderNode("libContent").also { lib.node = it }
        node.setPosition(0, 0, width, height)

        val rc = node.beginRecording()
        drawContent(rc)
        node.endRecording()

        val bnode = lib.blurNode
            ?: RenderNode("libBlur").also { lib.blurNode = it }

        bnode.setPosition(0, 0, width, height)
        bnode.setRenderEffect(
            RenderEffect.createBlurEffect(
                dp(12f), dp(12f), Shader.TileMode.CLAMP
            )
        )

        val bc = bnode.beginRecording()
        bc.drawRenderNode(node)
        bnode.endRecording()

        val sc = c.saveLayer(offX, 0f, offX + w, h, null)
        c.drawRenderNode(node)
        c.drawRect(offX, 0f, offX + w, y2, lib.maskSharp)
        c.restoreToCount(sc)

        val sc2 = c.saveLayer(offX, 0f, offX + w, y2, null)
        c.drawRenderNode(bnode)
        c.drawRect(offX, 0f, offX + w, y2, lib.maskBlur)
        c.restoreToCount(sc2)
    } else {
        drawContent(c)
    }

    lib.maxScroll = max(
        0f,
        bottom - h + bottomInset + dp(24f) +
            max(0f, libImeBottom() - bottomInset)
    )

    if (lib.scroll > lib.maxScroll) {
        lib.scroll = lib.maxScroll
    }
}

internal fun HomeView.drawLibraryBar(c: Canvas) {
    if (!libHasBar()) return

    val offX = (store.pages.size - currentPage) * width + pageOffset
    if (offX <= -width || offX >= width) return

    val w = width.toFloat()
    val u = libU()
    val side = libBarSide()
    val areaTop = libAreaTop()
    val expanded = lib.open == LIB_ALL
    val field = lib.searchRect
    val cancel = lib.cancelRect
    val barH = libBarH()

    val fieldRight = libBarRight(expanded)

    field.set(side, areaTop, fieldRight, areaTop + barH)

    if (expanded) {
        // "Cancel": 16 pt a la derecha de la barra, 17 pt de texto
        cancel.set(
            fieldRight + 6f * u,
            areaTop,
            w - 15f * u,
            areaTop + barH
        )
    } else {
        cancel.setEmpty()
    }

    lib.hint.textSize = 17f * u

    c.save()
    c.translate(offX, 0f)

    val rad = barH / 2f

    // Cristal líquido (dentro de las páginas: solo refracta el fondo)
    // Con las categorías a la vista, el mismo cristal que sus tarjetas; con
    // la lista abierta, el esmerilado
    val barGlass = drawGlass(
        c, field.left, field.top, field.right, field.bottom, rad,
        if (expanded) GLASS_KEY_LIB_BAR else GLASS_KEY_LIB_CARD,
        GLASS_WALLPAPER, ox = offX
    )

    if (!barGlass) {
        c.drawRoundRect(field, rad, rad, lib.cardTint)
        c.drawRoundRect(field, rad, rad, lib.card)
        c.drawRoundRect(field, rad, rad, lib.cardBorder)
    }

    val rowY = field.centerY()
    val iconSize = 18f * u
    val gap = 12f * u

    val iconX: Float
    val textX: Float

    if (expanded) {
        // Lista abierta: lupa a 17 pt del borde y texto a 46,7 pt
        iconX = field.left + 17f * u + iconSize / 2f
        textX = libBarTextX()
    } else {
        // Vista principal: lupa y texto centrados como conjunto.
        val textWidth = lib.hint.measureText("App Library")
        val groupWidth = iconSize + gap + textWidth
        val groupLeft = field.centerX() - groupWidth / 2f

        iconX = groupLeft + iconSize / 2f
        textX = groupLeft + iconSize + gap
    }

    SfSymbols.draw(
        c,
        "magnifyingglass",
        iconX,
        rowY,
        iconSize,
        0xFFFFFFFF.toInt(),
        255,
        0.075f
    )

    val typed = lib.query.isNotEmpty()

    if (!typed) {
        c.drawText(
            "App Library",
            textX,
            libBaseline(lib.hint, rowY),
            lib.hint
        )
    }

    // Botón "X" blanco dentro de la barra cuando hay texto
    if (expanded && typed) {
        val r = 9f * u
        val cx = field.right - 24f * u

        lib.clearRect.set(cx - 16f * u, field.top, cx + 16f * u, field.bottom)

        val xGlass = drawGlass(
            c, cx - r, rowY - r, cx + r, rowY + r, r,
            GLASS_KEY_LIB_X, GLASS_WALLPAPER, ox = offX
        )

        if (!xGlass) {
            libClearFill.color = Color.WHITE
            c.drawCircle(cx, rowY, r, libClearFill)
        }

        libClearStroke.strokeWidth = dp(2f)
        val d = r * 0.36f

        c.drawLine(cx - d, rowY - d, cx + d, rowY + d, libClearStroke)
        c.drawLine(cx - d, rowY + d, cx + d, rowY - d, libClearStroke)
    } else {
        lib.clearRect.setEmpty()
    }

    // El campo de texto real sigue a la barra si la página se desplaza
    lib.edit?.translationX = offX

    if (expanded) {
        val cancelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 17f * u
            textAlign = Paint.Align.CENTER
            typeface = SfFont.regular()
            setShadowLayer(dp(2f), 0f, dp(0.5f), 0x73000000)
        }

        c.drawText(
            "Cancel",
            cancel.centerX(),
            libBaseline(cancelPaint, rowY),
            cancelPaint
        )

        if (!typed) {
            drawLibraryIndex(c, w)
        } else {
            lib.indexRect.setEmpty()
        }
    }

    c.restore()
}

private fun HomeView.drawLibraryIndex(c: Canvas, w: Float) {
    val areaTop = libAreaTop() + libBarH() + dp(26f)
    val areaBottom = height - max(bottomInset, libImeBottom()) - dp(26f)
    val area = areaBottom - areaTop

    // Columna compacta, centrada en el lado derecho (como en iOS)
    val step = min(dp(13.5f), area / INDEX_LETTERS.length)
    val total = step * INDEX_LETTERS.length
    val top = areaTop + (area - total) / 2f
    val bottom = top + total
    val cx = w - dp(13f)

    lib.indexRect.set(w - dp(34f), top, w, bottom)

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

// Motion Engine: aparición progresiva de la App Library. Va ligada al
// deslizamiento (no a un reloj): las filas se posan una tras otra mientras
// la página entra, y si el dedo se detiene, ellas también.
private var libEnter = 1f

private const val LIB_ROW_DELAY = 0.07f
private const val LIB_MAX_DELAY = 0.35f

private fun HomeView.drawLibraryOverview(
    c: Canvas,
    areaTop: Float
): Float {
    val w = width.toFloat()
    val side = dp(32f)
    val gap = dp(16f)
    val cardW = (w - side * 2f - gap) / 2f
    val rowH = cardW + dp(48f)
    val y = areaTop + libBarH() + dp(30f)

    val groups = lib.groups
    // Con iconos grandes los iconos de cada tarjeta crecen un poco
    val pad = cardW * (0.09f - 0.013f * largeP)
    val inner = cardW * (0.065f - 0.0095f * largeP)
    val icon = (cardW - pad * 2f - inner) / 2f

    for (i in groups.indices) {
        val g = groups[i]
        val left = side + (i % 2) * (cardW + gap)
        val top = y + (i / 2) * rowH
        val card = RectF(left, top, left + cardW, top + cardW)

        // Fila según su posición en pantalla: la de arriba llega primero
        val row = ((top - lib.scroll - areaTop) / rowH).coerceAtLeast(0f)
        val delay = (row * LIB_ROW_DELAY).coerceAtMost(LIB_MAX_DELAY)
        val p = ((libEnter - delay) / (1f - delay)).coerceIn(0f, 1f)
        val e = Motion.curve.getInterpolation(p)

        // Escala discreta 0.94 → 1 y un leve ascenso; sin capas ni fundidos
        val moving = e < 0.999f

        if (moving) {
            val sc = Motion.landingScale(e)
            c.save()
            c.translate(0f, dp(12f) * (1f - e))
            c.scale(sc, sc, card.centerX(), card.centerY())
        }

        // El canvas viene trasladado por la página, el scroll de la lista y,
        // mientras la tarjeta se posa, el leve ascenso (la escala 0,94 → 1
        // apenas se nota en el cristal, así que no se compensa)
        val cardGlass = drawGlass(
            c, card.left, card.top, card.right, card.bottom, dp(24f),
            glassKey(GLASS_KEY_LIB_CARD), GLASS_WALLPAPER,
            ox = (store.pages.size - currentPage) * width + pageOffset,
            oy = -lib.scroll + if (moving) dp(12f) * (1f - e) else 0f
        )

        if (!cardGlass) {
            c.drawRoundRect(card, dp(24f), dp(24f), lib.cardTint)
            c.drawRoundRect(card, dp(24f), dp(24f), lib.card)
            c.drawRoundRect(card, dp(24f), dp(24f), lib.cardBorder)
        }

        lib.hits.add(LibHit(RectF(card), LIB_GROUP, g.name))

        val locked = g.name == LIB_HIDDEN && !lib.hiddenUnlocked

        if (locked) {
            drawLibraryPlaceholders(c, card, pad, inner, icon)
            c.drawText(
                libFit(g.name, cardW),
                card.centerX(),
                card.bottom + dp(22f),
                lib.label
            )
            if (moving) c.restore()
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

            drawClearIconTile(c, r.left, r.top, icon)
            c.drawBitmap(app.icon, null, r, iconPaint)
            drawInstallOverlay(c, pkg, r.left, r.top, r.width())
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

        if (moving) c.restore()
    }

    val rows = (groups.size + 1) / 2
    return y + rows * rowH
}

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

        drawClearIconTile(c, ml, mt, mini)

        c.drawBitmap(
            app.icon,
            null,
            RectF(ml, mt, ml + mini, mt + mini),
            iconPaint
        )

        // Descargando o actualizando: se ve también dentro del grupo de 4
        drawInstallOverlay(c, pkg, ml, mt, mini)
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

    val g = lib.groups.firstOrNull { it.name == key }

    if (g == null) {
        libReset()
        return areaTop
    }

    val pkgs = g.pkgs
    val title = g.name
    val off = (cellH - iconSize - dp(18f)) / 2f
    val rows = max(1, (pkgs.size + cols - 1) / cols)

    val baselineOff = dp(34f)
    val gapToIcons = dp(48f)
    val blockH = baselineOff + gapToIcons - off + rows * cellH
    val y0 = max(areaTop, height * 0.52f - blockH / 2f)
    val iconLeft0 = gridLeft + (cellW - iconSize) / 2f

    c.drawText(title, iconLeft0, y0 + baselineOff, lib.title)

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

        if (h.kind == LIB_ROW) {
            val il = libListIcon()
            val side = libListSide()
            val top = r.top + (r.height() - il) / 2f
            openAppMenu(pkg, RectF(side, top, side + il, top + il), true, false)
            return
        }

        val isCell = r.width() >= baseIconSize * 1.2f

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

private fun HomeView.libListIcon(): Float = dp(46f)
private fun HomeView.libListSide(): Float = dp(20f)

private fun HomeView.drawLibraryList(c: Canvas, areaTop: Float): Float {
    val w = width.toFloat()
    val side = libListSide()
    val il = libListIcon()
    val rowH = dp(70f)
    val textX = side + il + dp(16f)
    val maxText = w - textX - dp(48f)
    val lineEnd = w - dp(44f)
    var y = areaTop + libBarH() + dp(20f)
    var last = ' '

    lib.sections.clear()

    val searching = lib.query.isNotBlank()
    val list = if (searching) lib.results else lib.allSorted

    if (searching && list.isEmpty()) {
        return drawLibraryNoResults(c, areaTop)
    }

    for (pkg in list) {
        val app = apps[pkg] ?: continue
        // El nombre que el usuario le haya puesto, igual que en el inicio
        val name = appName(pkg)
        val letter = libLetter(name)

        if (letter != last) {
            last = letter
            lib.sections.add(LibSection(letter, y))
        }

        val top = y + (rowH - il) / 2f

        drawClearIconTile(c, side, top, il)

        c.drawBitmap(
            app.icon,
            null,
            RectF(side, top, side + il, top + il),
            iconPaint
        )

        // Descargando o actualizando: también en la lista A-Z
        drawInstallOverlay(c, pkg, side, top, il)

        c.drawText(
            libFit(name, maxText, lib.rowText),
            textX,
            libBaseline(lib.rowText, y + rowH / 2f),
            lib.rowText
        )

        c.drawLine(
            textX,
            y + rowH,
            lineEnd,
            y + rowH,
            lib.cardBorder
        )

        lib.hits.add(
            LibHit(
                RectF(0f, y, w, y + rowH),
                LIB_ROW,
                pkg
            )
        )

        y += rowH
    }

    return y
}


// ───────────── Búsqueda de apps ─────────────

private val libClearFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
}

private val libClearStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    color = 0xFF2C4C94.toInt()
}

private val libNoTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xD0E3E6F2.toInt()
    textAlign = Paint.Align.CENTER
    typeface = SfFont.bold()
}

private val libNoSub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xA0E3E6F2.toInt()
    textAlign = Paint.Align.CENTER
    typeface = SfFont.regular()
}

private val libWordSplit = Regex("[^\\p{L}\\p{N}]+")

// Altura del teclado mientras se busca
internal fun HomeView.libImeBottom(): Float {
    if (lib.edit == null) return 0f

    val b = ViewCompat.getRootWindowInsets(this)
        ?.getInsets(WindowInsetsCompat.Type.ime())
        ?.bottom ?: 0

    return b.toFloat()
}

// Coincidencias: primero las que empiezan por la búsqueda (en cualquier
// palabra del nombre) y luego las que solo la contienen
private fun HomeView.libComputeResults(): List<String> {
    val q = libNorm(lib.query).trim().lowercase()

    if (q.isEmpty()) return lib.allSorted

    val starts = ArrayList<String>()
    val contains = ArrayList<String>()

    for (pkg in lib.allSorted) {
        // Se busca por el nombre puesto por el usuario y por el original
        val original = apps[pkg]?.label ?: continue
        val names = listOf(appName(pkg), original)
            .map { libNorm(it).lowercase() }

        val wordHit = names.any { label ->
            label.startsWith(q) ||
                label.split(libWordSplit).any { it.startsWith(q) }
        }

        if (wordHit) {
            starts.add(pkg)
        } else if (names.any { it.contains(q) }) {
            contains.add(pkg)
        }
    }

    return starts + contains
}

private fun HomeView.libApplyQuery(q: String) {
    lib.query = q
    lib.results = if (q.isBlank()) emptyList() else libComputeResults()

    lib.fling?.cancel()
    lib.scroll = 0f

    invalidate()
}

internal fun HomeView.libHideKeyboard() {
    lib.kbShown = false

    try {
        val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE)
            as InputMethodManager

        imm.hideSoftInputFromWindow(lib.edit?.windowToken ?: windowToken, 0)
    } catch (e: Throwable) {
    }
}

private fun HomeView.libFocusSearch() {
    val edit = lib.edit ?: return

    edit.requestFocus()
    lib.kbShown = true

    edit.post {
        try {
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE)
                as InputMethodManager

            imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        } catch (e: Throwable) {
        }
    }
}

// Al abrir la lista alfabética: campo de texto real sobre la barra + teclado
internal fun HomeView.libStartSearchInput() {
    if (lib.edit != null) return

    val host = parent as? ViewGroup ?: return

    val u = libU()
    val fieldRight = libBarRight(true)
    val textX = libBarTextX()

    // Hueco a la derecha para el botón "X" de borrar
    val boxW = (fieldRight - 40f * u - textX)
        .toInt()
        .coerceAtLeast(dp(40f).toInt())

    val boxH = libBarH().toInt()
    val boxTop = libAreaTop()

    lib.prevSoft = act.window.attributes.softInputMode
    act.window.setSoftInputMode(
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
    )

    val edit = EditText(act).apply {
        background = null
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 17f * u)
        setTextColor(Color.WHITE)
        typeface = SfFont.regular()
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setSingleLine(true)
        includeFontPadding = false
        setPadding(0, 0, 0, 0)
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            textCursorDrawable = GradientDrawable().apply {
                setColor(Color.WHITE)
                setSize(dp(2f).toInt(), 0)
            }
        }

        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}

            override fun afterTextChanged(s: Editable?) {
                libApplyQuery(s?.toString() ?: "")
            }
        })

        setOnEditorActionListener { _, _, _ ->
            libHideKeyboard()
            true
        }
    }

    host.addView(
        edit,
        FrameLayout.LayoutParams(boxW, boxH).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = (x + textX).toInt()
            topMargin = (y + boxTop).toInt()
        }
    )

    // Edit menu estilo iOS (HomeViewEditMenu.kt)
    attachEditMenu(edit)

    lib.edit = edit
    lib.query = ""
    lib.results = emptyList()

    libFocusSearch()
}

// Cierra el teclado, quita el campo y borra la búsqueda
internal fun HomeView.libStopSearchInput() {
    val edit = lib.edit

    if (edit != null) {
        libHideKeyboard()

        lib.edit = null

        (edit.parent as? ViewGroup)?.removeView(edit)

        try {
            act.window.setSoftInputMode(lib.prevSoft)
        } catch (e: Throwable) {
        }
    }

    lib.kbShown = false
    lib.query = ""
    lib.results = emptyList()
}

// Pantalla "No Results for ..."
private fun HomeView.drawLibraryNoResults(c: Canvas, areaTop: Float): Float {
    val w = width.toFloat()

    val topArea = areaTop + libBarH()
    val bottomArea = height - max(bottomInset, libImeBottom())
    val cy = (topArea + bottomArea) / 2f - dp(10f)

    val iconCy = cy - dp(30f)

    SfSymbols.draw(
        c,
        "magnifyingglass",
        w / 2f,
        iconCy,
        dp(46f),
        0xFFD6D9EA.toInt(),
        175,
        0.1f
    )

    libNoTitle.textSize = dp(20f)
    libNoSub.textSize = dp(15f)

    val title = libFit(
        "No Results for \u201C${lib.query.trim()}\u201D",
        w - dp(48f),
        libNoTitle
    )

    val titleCy = iconCy + dp(56f)

    c.drawText(title, w / 2f, libBaseline(libNoTitle, titleCy), libNoTitle)

    c.drawText(
        "Check the spelling or try a new search.",
        w / 2f,
        libBaseline(libNoSub, titleCy + dp(27f)),
        libNoSub
    )

    return areaTop + libBarH()
}
