package com.mio.launcher

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.SearchManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.math.BigDecimal
import java.math.MathContext
import java.text.DateFormat
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.Normalizer
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * Pantalla "Search" estilo iOS (Spotlight).
 *
 * Se abre al tocar la píldora "Search" del inicio:
 *  - Fondo de pantalla desenfocado y oscurecido (el inicio se desvanece).
 *  - "Siri Suggestions": panel de cristal con 4 apps (8 con "Show More") y,
 *    mientras está recogido, el aviso de personalización.
 *  - Barra de búsqueda abajo, justo encima del teclado, con lupa y micrófono.
 *  - Al escribir, el panel se sustituye por la lista de aplicaciones que
 *    coinciden, más una fila "Search the Web".
 *  - Calculadora: si lo escrito es una operación (5x20, (2+3)*4, 15%...),
 *    el Top Hit es una tarjeta con la operación y el resultado; un toque
 *    copia el resultado.
 *
 * Todo vive en este archivo; HomeView solo lo conecta (estado, dibujo, toque,
 * atrás y la pill).
 */

// Elementos de la lista de resultados (estilo Spotlight de iOS). Cada paso
// nuevo (atajos, contactos, ajustes...) añade su sección en searchBuildItems
internal const val SK_HEADER = 0
internal const val SK_TOP = 1
internal const val SK_APP = 2
internal const val SK_WEB = 3
internal const val SK_TOP_CONTACT = 4
internal const val SK_CONTACT = 5
internal const val SK_EVENT = 6
internal const val SK_CALC = 7
internal const val SK_INAPP = 8
internal const val SK_SETTING = 9
internal const val SK_TOP_EVENT = 10
internal const val SK_TOP_SETTING = 11
internal const val SK_PLAY = 12
internal const val SK_WEATHER = 13
internal const val SK_DICT = 14
internal const val SK_PLACE = 15
internal const val SK_TOP_PLAY = 16
internal const val SK_TOP_ACTION = 17
internal const val SK_KNOW = 18
internal const val SK_TOP_SPORT = 19
internal const val SK_TOP_PLAYER = 25
internal const val SK_IMAGES = 20
internal const val SK_SITE = 21
internal const val SK_SECTION_MORE = 22
internal const val SK_MORE_RESULTS = 23
internal const val SK_RELATED = 24

internal class SItem(
    val kind: Int,
    val pkg: String?,
    val text: String,
    val ref: Any? = null
)

internal class SContact(
    val id: Long,
    val lookup: String,
    val name: String,
    val phone: String?,
    val photo: Bitmap?
)

internal class SEvent(
    val id: Long,
    val title: String,
    val begin: Long,
    val end: Long,
    val allDay: Boolean
)

internal class SCalc(
    val expr: String,
    val result: String,
    val raw: String
)

internal class SSetting(
    val title: String,
    val sym: String,
    val color: Int,
    val keys: String,
    val actions: List<String>
)

internal class SShortcut(
    val info: ShortcutInfo,
    val label: String,
    val icon: Bitmap?
)

// Acción rápida del Top Hit: 0 = temporizador, 1 = evento nuevo
internal class SAction(
    val kind: Int,
    val title: String,
    val sub: String,
    val seconds: Long,
    val evTitle: String,
    val begin: Long
)

internal class SearchState {
    var open = false

    // Gesto de deslizar hacia abajo en el inicio: la búsqueda sigue al dedo
    var pulling = false

    // 0 = cerrada, 1 = abierta del todo
    var t = 0f
    var anim: ValueAnimator? = null

    // "Show More" / "Show Less": 0 = 4 apps, 1 = 8 apps
    var more = 0f
    var moreOn = false
    var moreAnim: ValueAnimator? = null

    // Campo de texto real (teclado del sistema)
    var edit: EditText? = null
    var prevSoft = 0
    var query = ""
    var results: List<String> = emptyList()
    var items: List<SItem> = emptyList()
    var contacts: List<SContact> = emptyList()
    var events: List<SEvent> = emptyList()

    // Para descartar resultados de contactos/calendario de una búsqueda vieja
    @Volatile var asyncGen = 0

    // Permisos de contactos y calendario (se comprueban cada medio segundo)
    var permContacts = false
    var permCalendar = false
    var permStamp = 0L

    // Altura suavizada del teclado
    var imeNow = 0f

    // Vigilante ligero del teclado cuando la pantalla está quieta
    var idle: Runnable? = null

    // Sugerencias
    var suggestPkgs: List<String> = emptyList()

    // Lista de resultados
    var scroll = 0f
    var maxScroll = 0f
    var fling: ValueAnimator? = null
    var vt: VelocityTracker? = null

    // Desenfoque de la ventana
    var blurApplied = -1
    var blurOk = true

    // Fondo desenfocado propio: el wallpaper lo dibuja el inicio y el
    // desenfoque de la ventana no lo alcanza
    var ownBlur = false
    var blurNode: RenderNode? = null
    var blurBmp: Bitmap? = null
    var blurW = 0
    var blurH = 0
    var blurLx = 0
    var blurLy = 0
    var blurScale = 0f
    var blurWx = 0f
    var blurWy = 0f
    var blurDim = 0

    // Lugares (OpenStreetMap) que coinciden con la búsqueda
    var places: List<SPlace> = emptyList()
    var placeKey = ""
    var placeRun: Runnable? = null
    val placeBtns = ArrayList<RectF>()
    val placeBtnCodes = ArrayList<Int>()

    // Definición de la palabra buscada
    var dict: SDict? = null
    var dictKey = ""
    var dictRun: Runnable? = null

    // Websites e Images (DuckDuckGo / Wikipedia / Commons)
    var sites: List<SSite> = emptyList()
    var sitesKey = ""
    var images: List<SImage> = emptyList()
    var imgKey = ""
    var webRun: Runnable? = null
    var webMore = false
    var related: List<String> = emptyList()
    var relatedKey = ""

    // Carrusel de imágenes (se desplaza en horizontal)
    var imgScroll = 0f
    var imgMax = 0f
    var imgH = false
    var lastX = 0f
    val imgRect = RectF()
    var imgFling: ValueAnimator? = null

    // Pantalla de detalle de un partido (segunda fase del Top Hit deportivo)
    var detail: SGame? = null
    var detailData: SGameDetail? = null
    var savedScroll = 0f
    var detailRun: Runnable? = null
    val detailBack = RectF()
    val detailActs = ArrayList<RectF>()

    // Jugador del Top Hit (ESPN)
    var player: SPlayer? = null
    var playerKey = ""
    var playerRun: Runnable? = null

    // Deportes (ESPN)
    var sport: SGame? = null
    var sportKey = ""
    var sportRun: Runnable? = null

    // Siri Knowledge (Gemini)
    var know: SKnow? = null
    var knowKey = ""
    var knowRun: Runnable? = null

    // Tiempo de la ciudad buscada ("weather in Madrid")
    var weather: SWeather? = null
    var weatherKey = ""
    var weatherRun: Runnable? = null

    // Apps de Play Store que coinciden con la búsqueda
    var playQuery = ""
    var playHits: List<PlayHit> = emptyList()
    var playRun: Runnable? = null

    // Navegador predeterminado (se consulta una vez por apertura)
    var browserPkg: String? = null
    var browserLooked = false

    // Atajos (shortcuts) de la app del Top Hit
    var shortcuts: List<SShortcut> = emptyList()
    var shortcutsPkg: String? = null
    val shortRects = ArrayList<RectF>()

    // Gesto sobre la píldora Search del inicio
    var pillOwn = false
    var pillTap = false
    var pillDownX = 0f
    var pillDownY = 0f

    // Toques dentro de la pantalla
    var pressKind = 0 // 1 Show More, 2 borrar, 3 micrófono, 4 sugerencia, 5 fila, 6 barra, 7 mensaje, 8 llamar
    var pressIdx = -1
    var downX = 0f
    var downY = 0f
    var lastY = 0f
    var dragged = false

    // Geometría de la última pasada de dibujo
    val panelRect = RectF()
    val fieldRect = RectF()
    val toggleRect = RectF()
    val clearRect = RectF()
    val micRect = RectF()
    val suggestRects = ArrayList<RectF>()
    val rowRects = ArrayList<RectF>()
    val iconRects = ArrayList<RectF>()
    val btnMsg = RectF()
    val btnCall = RectF()
}

// ── Pinturas ──

private val sTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
}

private val sAction = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textAlign = Paint.Align.RIGHT
}

private val sLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textAlign = Paint.Align.CENTER
}

private val sRowText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textAlign = Paint.Align.LEFT
}

private val sInfo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textAlign = Paint.Align.CENTER
}

private val sPlace = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textAlign = Paint.Align.LEFT
}

private val sFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
}

private val sDivider = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0x24FFFFFF
}

private val sLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0x3CFFFFFF
}

private val sStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    color = Color.WHITE
}

private val sHint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textAlign = Paint.Align.LEFT
}

private val sSub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textAlign = Paint.Align.LEFT
}

private val sTile = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = Paint.Align.CENTER
}

// Máscara para que la lista se difumine al pasar bajo la barra de estado y la barra de búsqueda
private val sMask = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
}

// Botón de borrar del campo (círculo claro con la x oscura, como iOS)
private val sClearX = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    color = 0xFF48484D.toInt()
}

private val sNeedle = Path()

private val sSrc = Rect()
private val sDst = RectF()

private val sWxPaint = Paint(Paint.ANTI_ALIAS_FLAG)

private val sExec = Executors.newSingleThreadExecutor { r ->
    Thread(r, "search-io").apply { isDaemon = true }
}

private val sTmp = RectF()
private val sMatrix = Matrix()
private val sLoc = IntArray(2)
private val sBmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

// Desenfoque (sigma, dp) y saturación del fondo, como el Spotlight de iOS
private const val S_BLUR_DP = 18f
private const val S_SATURATION = 1.35f

// Cuánto baja el contenido de arriba (cabecera y panel), en dp
private const val S_TOP_SHIFT_DP = 16f
private val sClip = Path()

private val sImgSrc = Rect()
private val sImgDst = RectF()

private val sMarks = Regex("\\p{M}+")
private val sWords = Regex("[^\\p{L}\\p{N}]+")

private const val S_INFO_TEXT =
    "Suggestions before and as you type are personalized. " +
        "You can adjust this in settings. Learn More\u2026"

// ── Deslizar hacia abajo en el inicio (como iOS) ──

// Distancia (dp) con la que la búsqueda queda abierta del todo
internal const val S_PULL_FULL_DP = 190f

// Prepara lo mínimo para dibujar la búsqueda mientras el dedo la arrastra
internal fun HomeView.searchPullBegin() {
    val s = search

    if (s.open) return

    if (menu.open) closeAppMenu()

    s.anim?.cancel()
    s.moreAnim?.cancel()
    s.idle?.let { removeCallbacks(it) }

    s.pulling = true
    s.more = 0f
    s.moreOn = false
    s.query = ""
    s.results = emptyList()
    s.scroll = 0f
    s.maxScroll = 0f
    s.imeNow = 0f
    s.pressKind = 0
    s.pressIdx = -1
    s.pillOwn = false
    s.suggestPkgs = searchSuggestions()
    s.blurOk = searchBlurSupported()
    s.ownBlur = searchOwnBlurAvailable()
}

// progress 0..1 (1 = abierta). Sigue al dedo con una curva suave
internal fun HomeView.searchPullMove(progress: Float) {
    val s = search

    if (!s.pulling) return

    val p = progress.coerceIn(0f, 1f)

    // Arranca un poco más lento y se afirma al final, sin saltos
    s.t = p * p * (3f - 2f * p) * 0.35f + p * 0.65f

    applySearchBlur(s.t)
    invalidate()
}

// Al soltar: abre (con la animación continuando desde donde está) o vuelve
internal fun HomeView.searchPullEnd(progress: Float, velocityY: Float) {
    val s = search

    if (!s.pulling) return

    s.pulling = false

    val fast = velocityY > dp(800f)
    val slowBack = velocityY < -dp(300f)

    if (!slowBack && (progress > 0.33f || fast)) {
        openSearch()
    } else {
        searchPullCancel()
    }
}

internal fun HomeView.searchPullCancel() {
    val s = search

    s.pulling = false

    if (s.open) return

    if (s.t <= 0.001f) {
        s.t = 0f
        applySearchBlur(0f)
        invalidate()
        return
    }

    // closeSearch anima de s.t hasta 0
    s.open = true
    closeSearch(true)
}

// ── Apertura y cierre ──

internal fun HomeView.openSearch() {
    val s = search

    if (s.open) return

    if (menu.open) closeAppMenu()

    s.idle?.let { removeCallbacks(it) }
    s.open = true
    s.more = 0f
    s.moreOn = false
    s.moreAnim?.cancel()
    s.query = ""
    s.results = emptyList()
    s.scroll = 0f
    s.maxScroll = 0f
    s.imeNow = 0f
    s.pressKind = 0
    s.pressIdx = -1
    s.pillOwn = false
    s.suggestPkgs = searchSuggestions()

    s.items = emptyList()
    s.contacts = emptyList()
    s.events = emptyList()
    s.shortcuts = emptyList()
    s.shortcutsPkg = null
    s.browserLooked = false
    searchPlayReset()
    s.asyncGen++
    s.permContacts = hasPerm(Manifest.permission.READ_CONTACTS)
    s.permCalendar = hasPerm(Manifest.permission.READ_CALENDAR)
    s.permStamp = SystemClock.uptimeMillis()

    searchAskPerms()

    s.blurOk = searchBlurSupported()
    s.ownBlur = searchOwnBlurAvailable()

    animateSearch(1f)
    searchStartInput()
}

// animated = false cierra al instante (al abrir una app el zoom nace del icono)
internal fun HomeView.closeSearch(animated: Boolean = true) {
    val s = search

    if (!s.open && s.t <= 0.001f) return

    // Atrás desde el detalle de un partido vuelve a los resultados
    if (animated && s.detail != null) {
        searchCloseDetail(true)

        return
    }

    s.open = false
    s.pressKind = 0
    s.pressIdx = -1
    s.fling?.cancel()

    searchStopInput()

    if (!animated || !Motion.enabled()) {
        s.anim?.cancel()
        s.t = 0f
        applySearchBlur(0f)
        invalidate()
        return
    }

    animateSearch(0f)
}

private fun HomeView.animateSearch(target: Float) {
    val s = search

    s.anim?.cancel()

    if (!Motion.enabled()) {
        s.t = target
        applySearchBlur(target)
        invalidate()
        return
    }

    val a = ValueAnimator.ofFloat(s.t, target)

    Motion.standard(a, entering = target > 0f)

    a.addUpdateListener {
        s.t = it.animatedValue as Float
        applySearchBlur(s.t)
        invalidate()
    }

    a.addListener(object : AnimatorListenerAdapter() {
        private var cancelled = false

        override fun onAnimationCancel(animation: Animator) {
            cancelled = true
        }

        override fun onAnimationEnd(animation: Animator) {
            if (cancelled) return

            if (target <= 0f) {
                s.t = 0f
                applySearchBlur(0f)
            }

            invalidate()
        }
    })

    s.anim = a
    a.start()
}

// ── Desenfoque del fondo de pantalla (compositor, Android 12+) ──

private fun HomeView.searchBlurSupported(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false

    return try {
        (act.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
            .isCrossWindowBlurEnabled
    } catch (e: Throwable) {
        false
    }
}

private fun HomeView.applySearchBlur(t: Float) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return

    val s = search

    // Con fondo desenfocado propio no hace falta el de la ventana
    if (s.ownBlur) return

    if (!s.blurOk && t > 0f) return

    val full = min(dp(WALL_BEHIND_DP).toInt(), WALL_BEHIND_MAX_PX)
    val px = (full * t.coerceIn(0f, 1f)).toInt()

    if (px == s.blurApplied) return

    // Cambiar el radio de la ventana cuesta: solo cuando se nota
    if (px != 0 && px != full && abs(px - s.blurApplied) < 4) return

    s.blurApplied = px

    try {
        val w = act.window
        val lp = w.attributes

        if (px > 0) {
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            lp.blurBehindRadius = px
        } else {
            lp.flags = lp.flags and
                WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
            lp.blurBehindRadius = 0
        }

        w.attributes = lp
    } catch (e: Throwable) {
        // Sin desenfoque de ventana: queda el oscurecido
    }
}

private fun searchOwnBlurAvailable(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false

    val bmp = LiquidGlass.wallpaper ?: return false

    return LiquidGlass.ready() && !bmp.isRecycled
}

// Dibuja el wallpaper (misma colocación que WallpaperBackdropView) con un
// desenfoque fuerte y más saturación. false si no se pudo.
private fun HomeView.drawSearchBackdrop(c: Canvas, t: Float): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false

    if (!c.isHardwareAccelerated) return false

    val bmp = LiquidGlass.wallpaper ?: return false

    if (!LiquidGlass.ready() || bmp.isRecycled) return false

    val w = width
    val h = height

    if (w <= 0 || h <= 0) return false

    return try {
        val s = search

        getLocationOnScreen(sLoc)

        val scale = LiquidGlass.bgScale
        val wx = LiquidGlass.wallX
        val wy = LiquidGlass.wallY
        val dim = dimBackground.color

        var node = s.blurNode

        if (node == null) {
            node = RenderNode("searchBackdrop")
            s.blurNode = node
            s.blurBmp = null
        }

        val stale = s.blurBmp !== bmp ||
            s.blurW != w || s.blurH != h ||
            s.blurLx != sLoc[0] || s.blurLy != sLoc[1] ||
            s.blurScale != scale || s.blurWx != wx || s.blurWy != wy ||
            s.blurDim != dim

        if (stale) {
            node.setPosition(0, 0, w, h)

            val rc = node.beginRecording(w, h)

            try {
                sMatrix.reset()
                sMatrix.postScale(scale, scale)
                sMatrix.postTranslate(-wx - sLoc[0], -wy - sLoc[1])

                rc.drawBitmap(bmp, sMatrix, sBmpPaint)

                if ((dim ushr 24) > 0) rc.drawColor(dim)
            } finally {
                node.endRecording()
            }

            val r = dp(S_BLUR_DP)

            val blur = RenderEffect.createBlurEffect(
                r, r, Shader.TileMode.CLAMP
            )

            val sat = ColorMatrix().apply { setSaturation(S_SATURATION) }

            node.setRenderEffect(
                RenderEffect.createColorFilterEffect(
                    ColorMatrixColorFilter(sat),
                    blur
                )
            )

            s.blurBmp = bmp
            s.blurW = w
            s.blurH = h
            s.blurLx = sLoc[0]
            s.blurLy = sLoc[1]
            s.blurScale = scale
            s.blurWx = wx
            s.blurWy = wy
            s.blurDim = dim
        }

        node.setAlpha(t.coerceIn(0f, 1f))
        c.drawRenderNode(node)

        true
    } catch (e: Throwable) {
        false
    }
}

// ── Sugerencias y búsqueda ──

// App instalada y no oculta: las ocultas no salen en ninguna parte del Spotlight
private fun HomeView.searchVisible(pkg: String): Boolean =
    apps.containsKey(pkg) && pkg !in libHidden()

private fun HomeView.searchSuggestions(): List<String> {
    val out = ArrayList<String>()

    // Las últimas apps abiertas (las guarda la App Library)
    val recent = (
        act.getSharedPreferences("library", Context.MODE_PRIVATE)
            .getString("recent", "") ?: ""
        )
        .split(",")
        .filter { it.isNotEmpty() }

    for (pkg in recent) {
        if (searchVisible(pkg) && !out.contains(pkg)) out.add(pkg)
    }

    // Se completa con las apps visibles, en orden alfabético
    val pool = if (lib.allSorted.isNotEmpty()) {
        lib.allSorted
    } else {
        apps.keys.filter { it !in libHidden() }
    }

    for (pkg in pool) {
        if (out.size >= 8) break

        if (searchVisible(pkg) && !out.contains(pkg)) out.add(pkg)
    }

    return out.take(8)
}

private fun searchNorm(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(sMarks, "")
        .lowercase()

// ── Ajustes (atajos a pantallas de Settings) ──

private fun mkSetting(
    title: String,
    sym: String,
    color: Long,
    keys: String,
    vararg actions: String
) = SSetting(title, sym, color.toInt(), keys, actions.toList())

private val S_SETTINGS = listOf(
    mkSetting("Wi-Fi", "wifi", 0xFF0A84FF, "wifi internet red network wireless inalambrico",
        "android.settings.WIFI_SETTINGS"),
    mkSetting("Bluetooth", "dot.radiowaves.left.and.right", 0xFF0A84FF,
        "bluetooth audifonos headphones auriculares",
        "android.settings.BLUETOOTH_SETTINGS"),
    mkSetting("Airplane Mode", "airplane", 0xFFFF9F0A, "avion airplane flight modo vuelo",
        "android.settings.AIRPLANE_MODE_SETTINGS"),
    mkSetting("Cellular", "antenna.radiowaves.left.and.right", 0xFF30D158,
        "mobile data datos moviles celular red sim operador",
        "android.settings.NETWORK_OPERATOR_SETTINGS", "android.settings.WIRELESS_SETTINGS"),
    mkSetting("Personal Hotspot", "personalhotspot", 0xFF30D158,
        "hotspot tethering compartir internet zona wifi anclaje",
        "android.settings.TETHER_SETTINGS", "android.settings.WIRELESS_SETTINGS"),
    mkSetting("Data Usage", "chart.bar.fill", 0xFF30D158, "uso datos data usage consumo",
        "android.settings.DATA_USAGE_SETTINGS", "android.settings.WIRELESS_SETTINGS"),
    mkSetting("Battery", "battery.100", 0xFF30D158,
        "bateria battery saver ahorro energia power carga",
        "android.settings.BATTERY_SAVER_SETTINGS"),
    mkSetting("Do Not Disturb", "moon.fill", 0xFF5E5CE6,
        "dnd no molestar focus concentracion silencio silence",
        "android.settings.ZEN_MODE_SETTINGS", "android.settings.SOUND_SETTINGS"),
    mkSetting("Notifications", "bell.fill", 0xFFFF3B30, "notificaciones notifications avisos alertas",
        "android.settings.ALL_APPS_NOTIFICATION_SETTINGS", "android.settings.APP_NOTIFICATION_SETTINGS"),
    mkSetting("Sound", "speaker.fill", 0xFFFF2D55,
        "sonido sound volumen volume ringtone tono vibracion vibration",
        "android.settings.SOUND_SETTINGS"),
    mkSetting("Display", "sun.max.fill", 0xFF0A84FF,
        "pantalla display brillo brightness dark mode tema oscuro modo oscuro",
        "android.settings.DISPLAY_SETTINGS"),
    mkSetting("Night Light", "moon.stars.fill", 0xFFFF9F0A, "luz nocturna night light night shift",
        "android.settings.NIGHT_DISPLAY_SETTINGS", "android.settings.DISPLAY_SETTINGS"),
    mkSetting("Font Size", "textformat.size", 0xFF0A84FF, "texto letra tamano text size fuente font",
        "android.settings.DISPLAY_SETTINGS"),
    mkSetting("Wallpaper", "photo.fill", 0xFF32ADE6, "fondo pantalla wallpaper",
        "android.intent.action.SET_WALLPAPER"),
    mkSetting("Location", "location.fill", 0xFF0A84FF, "ubicacion location gps localizacion",
        "android.settings.LOCATION_SOURCE_SETTINGS"),
    mkSetting("Privacy", "hand.raised.fill", 0xFF0A84FF, "privacidad privacy permisos permissions",
        "android.settings.PRIVACY_SETTINGS"),
    mkSetting("Security", "lock.shield.fill", 0xFF8E8E93,
        "seguridad security bloqueo lock huella fingerprint pin contrasena password face rostro",
        "android.settings.SECURITY_SETTINGS"),
    mkSetting("VPN", "lock.shield.fill", 0xFF0A84FF, "vpn red privada",
        "android.net.vpn.SETTINGS", "android.settings.WIRELESS_SETTINGS"),
    mkSetting("Accessibility", "eye.fill", 0xFF0A84FF, "accesibilidad accessibility talkback",
        "android.settings.ACCESSIBILITY_SETTINGS"),
    mkSetting("Date & Time", "clock.fill", 0xFF8E8E93, "fecha hora date time zona horaria timezone",
        "android.settings.DATE_SETTINGS"),
    mkSetting("Language", "globe", 0xFF0A84FF, "idioma language region",
        "android.settings.LOCALE_SETTINGS"),
    mkSetting("Keyboard", "keyboard", 0xFF8E8E93, "teclado keyboard",
        "android.settings.INPUT_METHOD_SETTINGS"),
    mkSetting("Storage", "archivebox.fill", 0xFF8E8E93, "almacenamiento storage espacio memoria memory",
        "android.settings.INTERNAL_STORAGE_SETTINGS", "android.settings.MEMORY_CARD_SETTINGS"),
    mkSetting("Apps", "square.grid.2x2.fill", 0xFF0A84FF, "aplicaciones apps applications",
        "android.settings.APPLICATION_SETTINGS"),
    mkSetting("Default Apps", "app.fill", 0xFF8E8E93, "predeterminadas default apps launcher",
        "android.settings.MANAGE_DEFAULT_APPS_SETTINGS"),
    mkSetting("Accounts", "person.crop.circle.fill", 0xFF8E8E93, "cuentas accounts sincronizar sync",
        "android.settings.SYNC_SETTINGS"),
    mkSetting("NFC", "dot.radiowaves.left.and.right", 0xFF8E8E93, "nfc pagos payments",
        "android.settings.NFC_SETTINGS", "android.settings.WIRELESS_SETTINGS"),
    mkSetting("Cast", "rectangle.on.rectangle", 0xFF0A84FF, "cast transmitir screen mirroring duplicar",
        "android.settings.CAST_SETTINGS"),
    mkSetting("Software Update", "arrow.down.circle.fill", 0xFF8E8E93,
        "actualizacion update sistema system software",
        "android.settings.SYSTEM_UPDATE_SETTINGS", "android.settings.DEVICE_INFO_SETTINGS"),
    mkSetting("About Phone", "info.circle.fill", 0xFF8E8E93,
        "acerca telefono about phone dispositivo device informacion imei version android",
        "android.settings.DEVICE_INFO_SETTINGS"),
    mkSetting("Developer Options", "slider.horizontal.3", 0xFF8E8E93,
        "desarrollador developer opciones options usb debugging depuracion",
        "android.settings.APPLICATION_DEVELOPMENT_SETTINGS"),
    mkSetting("Settings", "gear", 0xFF8E8E93, "ajustes settings configuracion",
        "android.settings.SETTINGS")
)

private fun searchSettingsMatches(raw: String): List<SSetting> {
    val q = searchNorm(raw).trim()

    if (q.length < 2) return emptyList()

    val starts = ArrayList<SSetting>()
    val contains = ArrayList<SSetting>()

    for (st in S_SETTINGS) {
        val title = searchNorm(st.title)
        val hay = title + " " + st.keys
        val words = hay.split(sWords)

        val hit = title.startsWith(q) ||
            words.any { it.startsWith(q) } ||
            (q.contains(' ') && hay.contains(q))

        if (hit) {
            starts.add(st)
        } else if (title.contains(q)) {
            contains.add(st)
        }
    }

    return (starts + contains).take(4)
}

// ── Acciones rápidas: temporizador y evento nuevo ──

private val S_TIMER_RE = Regex(
    "^(?:(?:set|start|create|new|crear|poner|pon|iniciar|nuevo)\\s+)?" +
        "(?:(?:a|an|un)\\s+)?(?:timer|temporizador)\\b\\s*(.*)$",
    RegexOption.IGNORE_CASE
)

private val S_TIMER_RE2 = Regex(
    "^(.+?)\\s+(?:timer|temporizador)$",
    RegexOption.IGNORE_CASE
)

private val S_DUR_RE = Regex(
    "(\\d+(?:[.,]\\d+)?)\\s*(hours?|hrs?|h|horas?|minutes?|mins?|min|minutos?|m|" +
        "seconds?|secs?|sec|segundos?|seg|s)?\\b",
    RegexOption.IGNORE_CASE
)

private val S_EVENT_RE = Regex(
    "^(?:(?:new|create|add|set|crear|nuevo|nueva|agregar|a\\u00f1adir|anadir)\\s+)?" +
        "(?:(?:a|an|un|una)\\s+)?(?:event|evento|appointment|cita)\\b\\s*(.*)$",
    RegexOption.IGNORE_CASE
)

private val S_DAY_RE = Regex(
    "(?<!\\w)(today|tomorrow|hoy|ma[n\\u00f1]ana)(?!\\w)",
    RegexOption.IGNORE_CASE
)

private val S_TIME_RES = listOf(
    Regex(
        "(?<!\\w)(?:at|a la|a las|@)\\s*(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?(?!\\w)",
        RegexOption.IGNORE_CASE
    ),
    Regex("(?<!\\w)(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)(?!\\w)", RegexOption.IGNORE_CASE),
    Regex("(?<!\\w)(\\d{1,2}):(\\d{2})\\s*(am|pm)?(?!\\w)", RegexOption.IGNORE_CASE)
)

private fun searchParseDuration(t: String): Long? {
    var total = 0.0
    var any = false

    for (m in S_DUR_RE.findAll(t)) {
        val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
        val u = m.groupValues[2].lowercase()

        val mult = when {
            u.startsWith("h") -> 3600.0
            u.startsWith("s") -> 1.0
            else -> 60.0
        }

        total += v * mult
        any = true
    }

    return if (any && total >= 1.0) total.toLong().coerceAtMost(86400L) else null
}

private fun searchDurText(sec: Long): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val r = sec % 60
    val parts = ArrayList<String>()

    if (h > 0) parts.add("$h hr")
    if (m > 0) parts.add("$m min")
    if (r > 0) parts.add("$r sec")

    return parts.joinToString(" ")
}

// "set timer for 10 minutes", "10 min timer", "new event dinner tomorrow 8pm"...
private fun searchParseAction(q: String): SAction? {
    val t = q.trim()

    if (t.length < 4) return null

    val trest = S_TIMER_RE.find(t)?.groupValues?.get(1)
        ?: S_TIMER_RE2.find(t)?.groupValues?.get(1)

    if (trest != null) {
        val r = trest.replace(
            Regex("^(?:for|de|para|por|of)\\s+", RegexOption.IGNORE_CASE), ""
        )

        val sec = searchParseDuration(r)

        return SAction(
            0, "Set Timer",
            if (sec != null) searchDurText(sec) else "",
            sec ?: 0L, "", 0L
        )
    }

    val em = S_EVENT_RE.find(t) ?: return null

    var rest = em.groupValues[1]
    var dayOffset = -1

    S_DAY_RE.find(rest)?.let {
        val v = it.value.lowercase()

        dayOffset = if (v == "today" || v == "hoy") 0 else 1
        rest = rest.removeRange(it.range)
    }

    var hh = -1
    var mi = 0

    for (re in S_TIME_RES) {
        val tm = re.find(rest) ?: continue

        var h = tm.groupValues[1].toIntOrNull() ?: continue
        val m = tm.groupValues[2].toIntOrNull() ?: 0
        val ap = tm.groupValues[3].lowercase()

        if (ap.startsWith("p") && h < 12) h += 12
        if (ap.startsWith("a") && h == 12) h = 0

        if (h in 0..23 && m in 0..59) {
            hh = h
            mi = m
            rest = rest.removeRange(tm.range)

            break
        }
    }

    var begin = 0L

    if (hh >= 0 || dayOffset >= 0) {
        val cal = Calendar.getInstance()

        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)

        if (dayOffset > 0) cal.add(Calendar.DAY_OF_YEAR, dayOffset)

        if (hh >= 0) {
            cal.set(Calendar.HOUR_OF_DAY, hh)
            cal.set(Calendar.MINUTE, mi)

            if (dayOffset < 0 && cal.timeInMillis < System.currentTimeMillis()) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
        } else {
            cal.set(Calendar.HOUR_OF_DAY, 9)
            cal.set(Calendar.MINUTE, 0)
        }

        begin = cal.timeInMillis
    }

    var title = rest.trim()
        .replace(Regex("^(?:for|de|para|called|llamado|llamada|:|-)+\\s*", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s+(?:on|at|el|a)$", RegexOption.IGNORE_CASE), "")
        .trim()

    if (title.isNotEmpty()) title = title.substring(0, 1).uppercase() + title.substring(1)

    val whenText = if (begin > 0L) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(begin))
    } else {
        ""
    }

    val sub = listOf(title, whenText).filter { it.isNotEmpty() }.joinToString(" \u00B7 ")

    return SAction(1, "New Event", sub, 0L, title, begin)
}

private fun HomeView.searchRunAction(a: SAction) {
    closeSearch(animated = false)

    try {
        if (a.kind == 0) {
            val i = Intent(AlarmClock.ACTION_SET_TIMER)

            if (a.seconds > 0L) {
                i.putExtra(AlarmClock.EXTRA_LENGTH, a.seconds.toInt())
                i.putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            }

            try {
                act.startActivity(i)

                if (a.seconds > 0L) {
                    Toast.makeText(act, "Timer: " + searchDurText(a.seconds), Toast.LENGTH_SHORT)
                        .show()
                }
            } catch (e: Throwable) {
                act.startActivity(Intent(AlarmClock.ACTION_SHOW_TIMERS))
            }
        } else {
            val i = Intent(Intent.ACTION_INSERT)
                .setData(CalendarContract.Events.CONTENT_URI)

            if (a.evTitle.isNotEmpty()) i.putExtra(CalendarContract.Events.TITLE, a.evTitle)

            if (a.begin > 0L) {
                i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, a.begin)
                i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, a.begin + 3600000L)
            }

            act.startActivity(i)
        }
    } catch (e: Throwable) {
        Toast.makeText(act, "No app available", Toast.LENGTH_SHORT).show()
    }
}

private fun HomeView.searchSportsKick(skey: String, delayMs: Long) {
    val s = search

    s.sportRun?.let { removeCallbacks(it) }

    val run = Runnable {
        SportsData.request(
            skey,
            context.cacheDir,
            { s.open && SportsData.keyOf(s.query) == skey }
        ) {
            post {
                if (s.open && SportsData.keyOf(s.query) == skey) {
                    s.sportKey = skey
                    s.sport = SportsData.fresh(skey)?.second
                    s.items = searchBuildItems(s.query, s.results, s.contacts, s.events)

                    invalidate()

                    // En vivo: se actualiza cada 30 s mientras el Spotlight siga abierto
                    if (s.sport?.state == "in") searchSportsKick(skey, 30_000L)
                }
            }
        }
    }

    s.sportRun = run

    postDelayed(run, delayMs)
}

private fun HomeView.searchOpenGame(g: SGame) {
    if (g.link.isEmpty()) return

    closeSearch(animated = false)

    try {
        act.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(g.link))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (e: Throwable) {
    }
}

private fun HomeView.searchOpenPlayer(p: SPlayer) {
    if (p.url.isEmpty()) return

    closeSearch(animated = false)

    try {
        act.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(p.url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (e: Throwable) {
    }
}

private val sLogo = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

private fun HomeView.drawSportLogo(c: Canvas, logos: List<String>, cx: Float, top: Float, size: Float) {
    val bmp = SportsImg.get(logos) { post { invalidate() } }

    if (bmp == null) {
        sFill.color = 0x22FFFFFF

        c.drawCircle(cx, top + size / 2f, size * 0.42f, sFill)

        return
    }

    val sc = size / Math.max(bmp.width, bmp.height).toFloat()
    val dw = bmp.width * sc
    val dh = bmp.height * sc

    sDst.set(cx - dw / 2f, top + (size - dh) / 2f, cx + dw / 2f, top + (size + dh) / 2f)

    c.drawBitmap(bmp, null, sDst, sLogo)
}

private fun HomeView.searchOpenSetting(st: SSetting) {
    closeSearch(animated = false)

    for (a in st.actions + "android.settings.SETTINGS") {
        try {
            act.startActivity(Intent(a))

            return
        } catch (e: Throwable) {
            // Prueba la siguiente pantalla
        }
    }
}

// "Search in App" del encabezado de sección: abre la app de origen
private fun HomeView.searchOpenSource(tag: String) {
    val intent = when (tag) {
        "settings" -> Intent("android.settings.SETTINGS")

        "calendar" -> Intent(
            Intent.ACTION_VIEW,
            Uri.parse("content://com.android.calendar/time/" + System.currentTimeMillis())
        )

        "contacts" -> Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI)

        "maps" -> Intent(
            Intent.ACTION_VIEW,
            Uri.parse("geo:0,0?q=" + Uri.encode(search.query.trim()))
        )

        "playstore" -> Intent(
            Intent.ACTION_VIEW,
            Uri.parse("market://search?c=apps&q=" + Uri.encode(search.query.trim()))
        )

        else -> return
    }

    closeSearch(animated = false)

    try {
        act.startActivity(intent)
    } catch (e: Throwable) {
    }
}

// ── Atajos de las apps (long-press shortcuts) ──

private fun searchBitmapOf(d: Drawable, size: Int): Bitmap {
    val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val cv = Canvas(b)

    d.setBounds(0, 0, size, size)
    d.draw(cv)

    return b
}

private fun HomeView.searchLoadShortcuts(pkg: String?): List<SShortcut> {
    if (pkg == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) {
        return emptyList()
    }

    val la = act.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
        ?: return emptyList()

    if (!la.hasShortcutHostPermission()) return emptyList()

    val q = LauncherApps.ShortcutQuery()
        .setPackage(pkg)
        .setQueryFlags(
            LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
        )

    val list = la.getShortcuts(q, android.os.Process.myUserHandle())
        ?: return emptyList()

    val dpi = act.resources.displayMetrics.densityDpi
    val out = ArrayList<SShortcut>()

    val usable = list
        .filter { it.isEnabled && !it.shortLabel.isNullOrBlank() }
        .sortedWith(compareBy<ShortcutInfo>({ it.isPinned }, { it.rank }))
        .take(3)

    for (si in usable) {
        val icon = try {
            la.getShortcutIconDrawable(si, dpi)?.let { searchBitmapOf(it, 160) }
        } catch (e: Throwable) {
            null
        }

        out.add(SShortcut(si, si.shortLabel.toString().trim(), icon))
    }

    return out
}

private fun HomeView.searchLaunchShortcut(sc: SShortcut) {
    closeSearch(animated = false)

    try {
        (act.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps)
            .startShortcut(sc.info, null, null)
    } catch (e: Throwable) {
    }
}

private fun HomeView.searchShortHit(x: Float, y: Float): Int {
    val rects = search.shortRects

    for (i in rects.indices) {
        if (rects[i].hitExpanded(x, y, 0f)) return i
    }

    return -1
}

// ── Play Store ──

// Nombre que el usuario le dio a la Play Store en el Launcher
private fun HomeView.searchStoreName(): String {
    val pkg = "com.android.vending"

    return if (this.apps.containsKey(pkg)) appName(pkg) else "Play Store"
}

private fun HomeView.searchPlayReset() {
    val s = search

    s.playRun?.let { removeCallbacks(it) }

    s.playRun = null
    s.playQuery = ""
    s.playHits = emptyList()

    s.weatherRun?.let { removeCallbacks(it) }

    s.weatherRun = null
    s.weatherKey = ""
    s.weather = null

    s.dictRun?.let { removeCallbacks(it) }

    s.dictRun = null
    s.dictKey = ""
    s.dict = null

    s.placeRun?.let { removeCallbacks(it) }

    s.placeRun = null
    s.placeKey = ""
    s.places = emptyList()

    s.webRun?.let { removeCallbacks(it) }

    s.webRun = null
    s.sitesKey = ""
    s.sites = emptyList()
    s.imgKey = ""
    s.images = emptyList()
    s.related = emptyList()
    s.relatedKey = ""
    s.webMore = false
    s.imgScroll = 0f
    s.imgFling?.cancel()
}

private fun HomeView.searchOpenPlay(h: PlayHit) {
    closeSearch(animated = false)

    try {
        act.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + h.id))
        )
    } catch (e: Throwable) {
        try {
            act.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=" + h.id)
                )
            )
        } catch (e2: Throwable) {
        }
    }
}

// Icono de app para la búsqueda: sin el contador rojo de avisos
private fun HomeView.drawSlotNoBadge(
    c: Canvas,
    slot: String,
    left: Float,
    top: Float,
    size: Float,
    showLabel: Boolean
) {
    slotNoBadge = true

    try {
        drawSlot(c, slot, left, top, size, showLabel)
    } finally {
        slotNoBadge = false
    }
}

// Cantidad compacta: 50.3M, 1.2B, 12K
private fun searchCompactCount(n: Long): String = when {
    n >= 1_000_000_000L -> String.format(Locale.US, "%.1fB", n / 1e9)
    n >= 1_000_000L -> String.format(Locale.US, "%.1fM", n / 1e6)
    n >= 1_000L -> String.format(Locale.US, "%.0fK", n / 1e3)
    else -> n.toString()
}

// ── Maps ──

private const val MAPS_PKG = "com.google.android.apps.maps"

private fun HomeView.searchMapsName(): String =
    if (searchVisible(MAPS_PKG)) appName(MAPS_PKG) else "Maps"

// Se pide una sola vez, al buscar un lugar por primera vez
private fun HomeView.searchAskLocation() {
    val prefs = act.getSharedPreferences("layout", Context.MODE_PRIVATE)

    if (prefs.getBoolean("askedLocationPerm", false)) return

    if (hasPerm(Manifest.permission.ACCESS_COARSE_LOCATION)) return

    prefs.edit().putBoolean("askedLocationPerm", true).apply()

    try {
        act.requestPermissions(
            arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION),
            4712
        )
    } catch (e: Throwable) {
    }
}

private fun placeDistText(m: Double): String {
    if (m < 0) return ""

    return if (Locale.getDefault().country == "US") {
        val mi = m / 1609.344

        String.format(Locale.getDefault(), "%.1f mi", mi)
    } else if (m < 1000) {
        (Math.round(m / 10.0) * 10).toString() + " m"
    } else {
        String.format(Locale.getDefault(), "%.1f km", m / 1000.0)
    }
}

private fun HomeView.searchPlaceHit(x: Float, y: Float): Int {
    val rects = search.placeBtns

    for (i in rects.indices) {
        if (rects[i].hitExpanded(x, y, 0f)) return search.placeBtnCodes[i]
    }

    return -1
}

private fun HomeView.searchOpenPlace(pl: SPlace) {
    closeSearch(animated = false)

    val geo = "geo:" + pl.lat + "," + pl.lon + "?q=" + pl.lat + "," + pl.lon +
        "(" + Uri.encode(pl.name) + ")"

    try {
        act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(geo)))
    } catch (e: Throwable) {
    }
}

// Botones "Go" (código par) y "Call" (impar) de la fila de un lugar
private fun HomeView.searchPlaceBtn(code: Int) {
    val pl = search.places.getOrNull(code / 2) ?: return

    closeSearch(animated = false)

    if (code % 2 == 0) {
        try {
            act.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("google.navigation:q=" + pl.lat + "," + pl.lon)
                )
            )
        } catch (e: Throwable) {
            try {
                act.startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse(
                            "geo:" + pl.lat + "," + pl.lon + "?q=" + pl.lat + "," +
                                pl.lon + "(" + Uri.encode(pl.name) + ")"
                        )
                    )
                )
            } catch (e2: Throwable) {
            }
        }
    } else if (pl.phone.isNotEmpty()) {
        try {
            act.startActivity(
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(pl.phone)))
            )
        } catch (e: Throwable) {
        }
    }
}

// ── Search in Apps ──

// Apps con búsqueda propia que se pueden abrir ya con el texto escrito
// (el navegador predeterminado se añade aparte)
private val S_INAPP_PKGS = listOf(
    "com.google.android.apps.maps",
    "com.android.vending",
    "com.google.android.youtube",
    "com.google.android.apps.youtube.music",
    "org.wikipedia"
)

private fun HomeView.searchBrowserPkg(): String? {
    val s = search

    if (!s.browserLooked) {
        s.browserLooked = true

        s.browserPkg = try {
            val ri = act.packageManager.resolveActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")),
                PackageManager.MATCH_DEFAULT_ONLY
            )

            val p = ri?.activityInfo?.packageName

            if (p == null || p == "android" || p == act.packageName) {
                if (searchVisible("com.android.chrome")) "com.android.chrome" else null
            } else {
                p
            }
        } catch (e: Throwable) {
            null
        }
    }

    return s.browserPkg
}

// Maps, Play Store y el navegador predeterminado; si falta alguno, otras apps
private fun HomeView.searchInAppList(): List<String> {
    val out = ArrayList<String>()

    for (p in listOf("com.google.android.apps.maps", "com.android.vending")) {
        if (searchVisible(p)) out.add(p)
    }

    searchBrowserPkg()?.let {
        if (searchVisible(it) && !out.contains(it)) out.add(it)
    }

    for (p in S_INAPP_PKGS) {
        if (out.size < 3 && searchVisible(p) && !out.contains(p)) out.add(p)
    }

    return out.take(3)
}

private fun HomeView.searchInApp(pkg: String, q: String) {
    val text = q.trim()

    if (text.isEmpty()) return

    val enc = Uri.encode(text)

    val browser = searchBrowserPkg()

    val intent = if (pkg == browser) {
        Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=" + enc)
        )
    } else when (pkg) {
        "com.google.android.apps.maps" ->
            Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + enc))

        "com.android.vending" ->
            Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=" + enc))

        "com.google.android.youtube" ->
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=" + enc)
            )

        "com.google.android.apps.youtube.music" ->
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://music.youtube.com/search?q=" + enc)
            )

        "org.wikipedia" ->
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://wikipedia.org/w/index.php?search=" + enc)
            )

        else -> Intent(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY, text)
    }

    intent.setPackage(pkg)

    closeSearch(animated = false)

    try {
        act.startActivity(intent)
    } catch (e: Throwable) {
    }
}

// ── Calculadora ──

// Analizador recursivo: + - * / ^ % (postfijo), paréntesis y signo unario.
// ops cuenta los operadores binarios para no mostrar un número suelto
private class SCalcParser(private val s: String) {
    var pos = 0
    var ops = 0

    // Cuenta las constantes (π) usadas
    var consts = 0

    fun parse(): Double {
        val v = expr()

        if (pos != s.length) throw IllegalArgumentException()

        return v
    }

    private fun peek(): Char = if (pos < s.length) s[pos] else '\u0000'

    private fun expr(): Double {
        var v = term()

        while (true) {
            when (peek()) {
                '+' -> { pos++; ops++; v += term() }
                '-' -> { pos++; ops++; v -= term() }
                else -> return v
            }
        }
    }

    private fun term(): Double {
        var v = unary()

        while (true) {
            val ch = peek()

            when {
                ch == '*' -> { pos++; ops++; v *= unary() }
                ch == '/' -> { pos++; ops++; v /= unary() }

                // Multiplicación implícita: 2π, π2, 2(3), (1+2)(3+4)
                ch == '\u03C0' || ch == '(' || ch.isDigit() || ch == '.' -> {
                    ops++
                    v *= unary()
                }

                else -> return v
            }
        }
    }

    private fun unary(): Double {
        return when (peek()) {
            '-' -> { pos++; -unary() }
            '+' -> { pos++; unary() }
            else -> power()
        }
    }

    private fun power(): Double {
        val base = postfix()

        if (peek() == '^') {
            pos++
            ops++

            return Math.pow(base, unary())
        }

        return base
    }

    private fun postfix(): Double {
        var v = primary()

        while (peek() == '%') {
            pos++
            ops++
            v /= 100.0
        }

        return v
    }

    private fun primary(): Double {
        if (peek() == '(') {
            pos++

            val v = expr()

            if (peek() != ')') throw IllegalArgumentException()

            pos++

            return v
        }

        if (peek() == '\u03C0') {
            pos++
            consts++

            return Math.PI
        }

        val start = pos

        while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++

        if (start == pos) throw IllegalArgumentException()

        return s.substring(start, pos).toDouble()
    }
}

// null si lo escrito no es una operación (nombres de apps, números sueltos...)
private fun searchCalc(raw: String): SCalc? {
    val t = raw.trim()

    // Conversión de moneda ("100 usd to twd"): misma tarjeta que la calculadora
    currencyCard(raw)?.let { return it }

    val hasPi = t.contains('\u03C0') || t.contains("pi", ignoreCase = true)

    if (t.length < (if (t.contains('\u03C0')) 1 else if (hasPi) 2 else 3) || t.length > 80) return null

    var e = t
        .replace(" ", "")
        .replace('\u00D7', '*')
        .replace('x', '*')
        .replace('X', '*')
        .replace('\u00F7', '/')
        .replace('\u2212', '-')

    // Con coma decimal (es, fr...) la coma es el punto; si no, separa miles
    if (e.contains(',')) {
        val decimalComma = DecimalFormatSymbols.getInstance().decimalSeparator == ','

        e = if (decimalComma) e.replace(',', '.') else e.replace(",", "")
    }

    // "pi" se escribe como π
    e = e.replace(Regex("(?i)pi"), "\u03C0")

    if (!e.all { it.isDigit() || it in ".+-*/^()%\u03C0" }) return null

    if (!e.any { it.isDigit() || it == '\u03C0' }) return null

    val v: Double
    val parser = SCalcParser(e)

    try {
        v = parser.parse()
    } catch (ex: Throwable) {
        return null
    }

    // Un número suelto no es una operación; la constante π sí (solo con el símbolo)
    if (parser.ops == 0 && !(parser.consts > 0 && t.contains('\u03C0'))) return null

    if (v.isNaN() || v.isInfinite() || abs(v) >= 1e300) return null

    val bd = BigDecimal(v).round(MathContext(12)).stripTrailingZeros()

    val exprShown = t.replace(Regex("(?i)pi"), "\u03C0")

    if (bd.signum() == 0) return SCalc(exprShown, "0", "0")

    val big = abs(v) >= 1e15 || abs(v) < 1e-9

    val raw2 = if (big) bd.toString() else bd.toPlainString()

    val shown = if (big) {
        raw2
    } else {
        DecimalFormat(
            "#,##0.####################",
            DecimalFormatSymbols.getInstance()
        ).format(bd)
    }

    return SCalc(exprShown, shown, raw2)
}

private fun HomeView.searchCopyCalc(c: SCalc) {
    if (c.raw.isEmpty()) return

    try {
        val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        cm.setPrimaryClip(ClipData.newPlainText("result", c.raw))

        // Android 13+ ya avisa por su cuenta
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(act, "Copied", Toast.LENGTH_SHORT).show()
        }
    } catch (e: Throwable) {
    }
}

// Primero las que empiezan por la búsqueda (en cualquier palabra) y luego
// las que solo la contienen
private fun HomeView.searchCompute(raw: String): List<String> {
    val q = searchNorm(raw).trim()

    if (q.isEmpty()) return emptyList()

    val pool = if (lib.allSorted.isNotEmpty()) {
        lib.allSorted
    } else {
        apps.keys.filter { it !in libHidden() }
    }

    val starts = ArrayList<String>()
    val contains = ArrayList<String>()

    for (pkg in pool) {
        if (!searchVisible(pkg)) continue

        val label = searchNorm(appName(pkg))

        val wordHit = label.startsWith(q) ||
            label.split(sWords).any { it.startsWith(q) }

        if (wordHit) {
            starts.add(pkg)
        } else if (label.contains(q)) {
            contains.add(pkg)
        }
    }

    return starts + contains
}

// Secciones, en el orden de iOS: Top Hit, Suggestions, Contacts, Calendar
// y Applications. El Top Hit es la app si coincide bien con lo escrito; si
// no, el primer contacto
private fun HomeView.searchBuildItems(
    q: String,
    results: List<String>,
    contacts: List<SContact>,
    events: List<SEvent>
): List<SItem> {
    val out = ArrayList<SItem>()
    val qn = searchNorm(q).trim()

    // Una operación es el Top Hit; la app que coincida pasa a Applications
    val calc = searchCalc(q)

    val topApp = if (calc != null) null else results.firstOrNull()

    val strong = topApp != null && searchNorm(appName(topApp)).let { l ->
        l.startsWith(qn) || l.split(sWords).any { it.startsWith(qn) }
    }

    // Si lo escrito coincide bien con una app de la tienda que no tienes
    // instalada, es el Top Hit (como en iOS con las apps sin instalar)
    val playAll = if (calc == null && q.isNotBlank() &&
        search.playQuery == q.trim().lowercase()
    ) {
        search.playHits.filter { !this.apps.containsKey(it.id) }
    } else {
        emptyList()
    }

    val playTop = playAll.firstOrNull()?.takeIf { h ->
        qn.length >= 3 && searchNorm(h.title).let { l ->
            l.startsWith(qn) || l.split(sWords).any { it.startsWith(qn) }
        }
    }

    var apps = results
    var people = contacts
    var evs = events
    var sets = if (calc == null) searchSettingsMatches(q) else emptyList()
    var top: SItem? = null

    // Orden: operación, app que coincide bien, contacto, evento, ajuste
    // y, si no hay nada de eso, la app que coincide a medias
    val action = if (calc == null) searchParseAction(q) else null

    // Definición de una palabra suelta: Top Hit como en iOS
    val dw = dictWordOf(q)

    val dictHit = if (calc == null && dw != null && search.dictKey == dw) {
        search.dict
    } else {
        null
    }

    val game = if (calc == null && action == null &&
        search.sportKey == SportsData.keyOf(q)
    ) search.sport else null

    val playerHit = if (calc == null && action == null && game == null &&
        search.playerKey == PlayerSearch.keyOf(q)
    ) search.player else null

    val wx = weatherCityOf(q)?.let { city ->
        search.weather?.takeIf { search.weatherKey == city.lowercase() }
    }

    if (wx != null) {
        top = SItem(SK_WEATHER, null, wx.place, wx)
    } else if (calc != null) {
        top = SItem(SK_CALC, null, calc.expr, calc)
    } else if (action != null) {
        top = SItem(SK_TOP_ACTION, null, action.title, action)
    } else if (game != null) {
        top = SItem(SK_TOP_SPORT, null, game.left.name + " vs " + game.right.name, game)
    } else if (
        playerHit != null && !strong &&
        contacts.isEmpty() && events.isEmpty() && sets.isEmpty()
    ) {
        top = SItem(SK_TOP_PLAYER, null, playerHit.name, playerHit)
    } else if (
        dictHit != null && !strong &&
        contacts.isEmpty() && events.isEmpty() && sets.isEmpty()
    ) {
        top = SItem(SK_DICT, null, dictHit.word, dictHit)
    } else if (
        topApp != null &&
        (strong || (
            contacts.isEmpty() && events.isEmpty() && sets.isEmpty() &&
                playTop == null
            ))
    ) {
        top = SItem(SK_TOP, topApp, "")
        apps = results.drop(1)
    } else if (contacts.isNotEmpty()) {
        top = SItem(SK_TOP_CONTACT, null, contacts[0].name, contacts[0])
        people = contacts.drop(1)
    } else if (events.isNotEmpty()) {
        top = SItem(SK_TOP_EVENT, null, events[0].title, events[0])
        evs = events.drop(1)
    } else if (sets.isNotEmpty()) {
        top = SItem(SK_TOP_SETTING, null, sets[0].title, sets[0])
        sets = sets.drop(1)
    } else if (playTop != null) {
        top = SItem(SK_TOP_PLAY, null, playTop.title, playTop)
    }

    if (top != null) {
        out.add(SItem(SK_HEADER, null, "Top Hit"))
        out.add(top)
    }

    out.add(SItem(SK_HEADER, null, "Suggestions"))
    out.add(SItem(SK_WEB, null, q.trim()))

    // Siri Knowledge: solo si Gemini reconoció un sujeto para lo escrito
    val kk = KnowSearch.keyOf(q)

    if (calc == null && action == null && wx == null && kk != null &&
        search.knowKey == kk
    ) {
        search.know?.takeIf { it.title.isNotEmpty() }?.let { k ->
            out.add(SItem(SK_HEADER, null, "Siri Knowledge"))
            out.add(SItem(SK_KNOW, null, k.title, k))
        }
    }

    if (people.isNotEmpty()) {
        out.add(SItem(SK_HEADER, "contacts", "Contacts"))

        for (ct in people) out.add(SItem(SK_CONTACT, null, ct.name, ct))
    }

    if (evs.isNotEmpty()) {
        out.add(SItem(SK_HEADER, "calendar", "Calendar"))

        for (ev in evs) out.add(SItem(SK_EVENT, null, ev.title, ev))
    }

    if (sets.isNotEmpty()) {
        out.add(SItem(SK_HEADER, "settings", "Settings"))

        for (st in sets) out.add(SItem(SK_SETTING, null, st.title, st))
    }

    if (apps.isNotEmpty()) {
        out.add(SItem(SK_HEADER, null, "Applications"))

        for (pkg in apps) out.add(SItem(SK_APP, pkg, ""))
    }

    // Images y Websites (como en iOS)
    val wkey = q.trim().lowercase()

    if (calc == null && action == null && wx == null && wkey.length >= 3) {
        if (search.imgKey == wkey && search.images.isNotEmpty()) {
            out.add(SItem(SK_HEADER, null, "Images"))
            out.add(SItem(SK_IMAGES, null, "", search.images))
        }

        if (search.sitesKey == wkey && search.sites.isNotEmpty()) {
            val all = search.sites
            val shown = if (search.webMore) all.take(8) else all.take(3)

            if (all.size > 3) {
                out.add(SItem(SK_SECTION_MORE, null, "Websites", search.webMore))
            } else {
                out.add(SItem(SK_HEADER, null, "Websites"))
            }

            for (st in shown) out.add(SItem(SK_SITE, null, st.title, st))
        }
    }

    // Play Store: apps que aún no están instaladas
    if (calc == null && q.isNotBlank() && search.playQuery == q.trim().lowercase()) {
        val hits = if (top?.kind == SK_TOP_PLAY) playAll.drop(1) else playAll

        if (hits.isNotEmpty()) {
            out.add(SItem(SK_HEADER, "playstore", searchStoreName()))

            for (hit in hits) out.add(SItem(SK_PLAY, null, hit.title, hit))
        }
    }

    // Maps: lugares de OpenStreetMap
    if (calc == null && q.isNotBlank() && top?.kind != SK_TOP_PLAY &&
        search.placeKey == q.trim().lowercase() && search.places.isNotEmpty()
    ) {
        out.add(SItem(SK_HEADER, "maps", searchMapsName()))

        for (pl in search.places) out.add(SItem(SK_PLACE, null, pl.name, pl))
    }

    val webOn = calc == null && action == null && wx == null && wkey.length >= 3

    // Botón "Show More Results": sigue la búsqueda en el navegador
    if (webOn && search.sitesKey == wkey && search.sites.isNotEmpty()) {
        out.add(SItem(SK_MORE_RESULTS, null, q.trim()))
    }

    // Search in Apps: el mismo texto, buscado dentro de otra app
    if (calc == null && q.isNotBlank()) {
        val inApps = searchInAppList()

        if (inApps.isNotEmpty()) {
            out.add(SItem(SK_HEADER, null, "Search in Apps"))

            for (pkg in inApps) out.add(SItem(SK_INAPP, pkg, ""))
        }
    }

    // Related Searches: sugerencias de búsqueda
    if (webOn && search.relatedKey == wkey && search.related.isNotEmpty()) {
        out.add(SItem(SK_HEADER, null, "Related Searches"))

        for (r in search.related) out.add(SItem(SK_RELATED, null, r))
    }

    return out
}

// ── Contactos y calendario (en segundo plano) ──

private fun HomeView.hasPerm(p: String): Boolean =
    act.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

// Se piden una sola vez, al abrir la búsqueda por primera vez
private fun HomeView.searchAskPerms() {
    val prefs = act.getSharedPreferences("layout", Context.MODE_PRIVATE)

    if (prefs.getBoolean("askedSearchPerms", false)) return

    val need = arrayOf(
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.READ_CALENDAR
    ).filter { !hasPerm(it) }

    if (need.isEmpty()) return

    prefs.edit().putBoolean("askedSearchPerms", true).apply()

    try {
        act.requestPermissions(need.toTypedArray(), 4711)
    } catch (e: Throwable) {
    }
}

// Si el permiso se concede con la búsqueda abierta, se repite la consulta
private fun HomeView.searchCheckPerms() {
    val s = search
    val now = SystemClock.uptimeMillis()

    if (now - s.permStamp < 500L) return

    s.permStamp = now

    val pc = hasPerm(Manifest.permission.READ_CONTACTS)
    val pk = hasPerm(Manifest.permission.READ_CALENDAR)

    if (pc != s.permContacts || pk != s.permCalendar) {
        s.permContacts = pc
        s.permCalendar = pk

        if (s.query.isNotBlank()) searchAsync(s.query)
    }
}

private fun HomeView.searchAsync(raw: String) {
    val s = search
    val gen = ++s.asyncGen
    val q = raw.trim().replace("/", " ")

    if (q.isEmpty()) return

    // Atajos de la app que será el Top Hit
    val topPkg = if (searchCalc(raw) != null) null else s.results.firstOrNull()

    // Apps de Play Store aún no instaladas: se busca al dejar de teclear
    val pkey = raw.trim().lowercase()

    s.playRun?.let { removeCallbacks(it) }
    s.playRun = null

    if (pkey.length >= 3 && searchCalc(raw) == null && weatherCityOf(raw) == null) {
        val hit = PlaySearch.cached(pkey)

        if (hit != null) {
            s.playQuery = pkey
            s.playHits = hit
        } else {
            val installed = HashSet<String>(apps.keys)

            val run = Runnable {
                PlaySearch.request(
                    pkey,
                    installed,
                    { s.open && s.query.trim().lowercase() == pkey }
                ) {
                    post {
                        if (s.open && s.query.trim().lowercase() == pkey) {
                            s.playQuery = pkey
                            s.playHits = PlaySearch.cached(pkey) ?: emptyList()
                            s.items = searchBuildItems(
                                s.query, s.results, s.contacts, s.events
                            )

                            invalidate()
                        }
                    }
                }
            }

            s.playRun = run

            postDelayed(run, 600)
        }
    }

    // Definición (diccionario) de una palabra suelta, si no hay una app que
    // coincida bien con lo escrito
    val dword = dictWordOf(raw)

    s.dictRun?.let { removeCallbacks(it) }
    s.dictRun = null

    val appStrong = dword != null && s.results.firstOrNull()?.let { pk ->
        searchNorm(appName(pk)).let { l ->
            l.startsWith(searchNorm(dword)) ||
                l.split(sWords).any { it.startsWith(searchNorm(dword)) }
        }
    } == true

    if (dword != null && !appStrong) {
        val dhit = DictSearch.cached(dword)

        if (dhit != null) {
            s.dictKey = dword
            s.dict = dhit
        } else {
            val run = Runnable {
                DictSearch.request(
                    dword,
                    { s.open && dictWordOf(s.query) == dword }
                ) {
                    post {
                        if (s.open && dictWordOf(s.query) == dword) {
                            s.dictKey = dword
                            s.dict = DictSearch.cached(dword)
                            s.items = searchBuildItems(
                                s.query, s.results, s.contacts, s.events
                            )

                            invalidate()
                        }
                    }
                }
            }

            s.dictRun = run

            postDelayed(run, 600)
        }
    }

    // Conversor de moneda: descarga las tasas (una vez por hora)
    if (currencyQueryOf(raw) != null && !CurrencyRates.fresh()) {
        CurrencyRates.request(
            { s.open && currencyQueryOf(s.query) != null }
        ) {
            post {
                if (s.open && currencyQueryOf(s.query) != null) {
                    s.items = searchBuildItems(
                        s.query, s.results, s.contacts, s.events
                    )

                    invalidate()
                }
            }
        }
    }

    // Tiempo de una ciudad ("weather in Madrid"), tras una pausa al teclear
    val wcity = weatherCityOf(raw)

    s.weatherRun?.let { removeCallbacks(it) }
    s.weatherRun = null

    if (wcity != null) {
        val wkey = wcity.lowercase()
        val whit = WeatherSearch.cached(wkey)

        if (whit != null) {
            s.weatherKey = wkey
            s.weather = whit
        } else {
            val run = Runnable {
                WeatherSearch.request(
                    wkey,
                    wcity,
                    { s.open && weatherCityOf(s.query)?.lowercase() == wkey }
                ) {
                    post {
                        if (s.open && weatherCityOf(s.query)?.lowercase() == wkey) {
                            s.weatherKey = wkey
                            s.weather = WeatherSearch.cached(wkey)
                            s.items = searchBuildItems(
                                s.query, s.results, s.contacts, s.events
                            )

                            invalidate()
                        }
                    }
                }
            }

            s.weatherRun = run

            postDelayed(run, 500)
        }
    }

    // Deportes: solo si lo escrito coincide con un equipo (lista de ESPN)
    val skey = SportsData.keyOf(raw)

    s.sportRun?.let { removeCallbacks(it) }
    s.sportRun = null

    if (skey != null && searchCalc(raw) == null && searchParseAction(raw) == null) {
        val hit = SportsData.fresh(skey)

        if (hit != null) {
            s.sportKey = skey
            s.sport = hit.second

            if (hit.second?.state == "in") searchSportsKick(skey, 30_000L)
        } else {
            searchSportsKick(skey, 600L)
        }
    }

    // Siri Knowledge (Gemini), tras una pausa más larga al teclear
    val kkey = KnowSearch.keyOf(raw)

    s.knowRun?.let { removeCallbacks(it) }
    s.knowRun = null

    if (kkey != null && searchCalc(raw) == null && weatherCityOf(raw) == null &&
        searchParseAction(raw) == null
    ) {
        val khit = KnowSearch.cached(kkey)

        if (khit != null) {
            s.knowKey = kkey
            s.know = khit
        } else {
            val run = Runnable {
                KnowSearch.request(
                    kkey,
                    raw.trim(),
                    { s.open && KnowSearch.keyOf(s.query) == kkey }
                ) {
                    post {
                        if (s.open && KnowSearch.keyOf(s.query) == kkey) {
                            s.knowKey = kkey
                            s.know = KnowSearch.cached(kkey)
                            s.items = searchBuildItems(
                                s.query, s.results, s.contacts, s.events
                            )

                            invalidate()
                        }
                    }
                }
            }

            s.knowRun = run

            postDelayed(run, 500)
        }
    }

    // Lugares (Maps), tras una pausa al teclear; no si lo escrito es una app
    val mq = raw.trim()
    val mqn = searchNorm(raw).trim()

    val strongApp = mqn.isNotEmpty() && s.results.firstOrNull()?.let { pk ->
        searchNorm(appName(pk)).let { l ->
            l.startsWith(mqn) || l.split(sWords).any { it.startsWith(mqn) }
        }
    } == true

    s.placeRun?.let { removeCallbacks(it) }
    s.placeRun = null

    if (mq.length >= 3 && !strongApp && searchCalc(raw) == null &&
        weatherCityOf(raw) == null
    ) {
        val mkey = mq.lowercase()
        val mhit = PlaceSearch.cached(mkey)

        if (mhit != null) {
            s.placeKey = mkey
            s.places = mhit
        } else {
            searchAskLocation()

            val run = Runnable {
                PlaceSearch.request(
                    mkey,
                    mq,
                    lastLatLon(act),
                    { s.open && s.query.trim().lowercase() == mkey }
                ) {
                    post {
                        if (s.open && s.query.trim().lowercase() == mkey) {
                            s.placeKey = mkey
                            s.places = PlaceSearch.cached(mkey) ?: emptyList()
                            s.items = searchBuildItems(
                                s.query, s.results, s.contacts, s.events
                            )

                            invalidate()
                        }
                    }
                }
            }

            s.placeRun = run

            postDelayed(run, 900)
        }
    }

    // Jugador (ESPN): Top Hit con foto, dorsal, posición y equipo
    val plkey = PlayerSearch.keyOf(raw)

    s.playerRun?.let { removeCallbacks(it) }
    s.playerRun = null

    if (plkey != null && !strongApp && searchCalc(raw) == null &&
        searchParseAction(raw) == null && weatherCityOf(raw) == null
    ) {
        val phit = PlayerSearch.cached(plkey)

        if (phit != null) {
            s.playerKey = plkey
            s.player = phit.second
        } else {
            val run = Runnable {
                PlayerSearch.request(
                    plkey,
                    raw.trim(),
                    { s.open && PlayerSearch.keyOf(s.query) == plkey }
                ) {
                    post {
                        if (s.open && PlayerSearch.keyOf(s.query) == plkey) {
                            s.playerKey = plkey
                            s.player = PlayerSearch.cached(plkey)?.second
                            s.items = searchBuildItems(
                                s.query, s.results, s.contacts, s.events
                            )

                            invalidate()
                        }
                    }
                }
            }

            s.playerRun = run

            postDelayed(run, 700)
        }
    }

    // Websites e Images, tras una pausa al teclear; no si lo escrito es una app
    s.webRun?.let { removeCallbacks(it) }
    s.webRun = null

    if (mq.length >= 3 && !strongApp && searchCalc(raw) == null &&
        weatherCityOf(raw) == null && searchParseAction(raw) == null
    ) {
        val wkey = mq.lowercase()
        val sHit = WebData.sites(wkey)
        val iHit = WebData.images(wkey)
        val rHit = WebData.related(wkey)

        if (rHit != null) {
            s.relatedKey = wkey
            s.related = rHit
        }

        if (sHit != null) {
            s.sitesKey = wkey
            s.sites = sHit
        }

        if (iHit != null) {
            s.imgKey = wkey
            s.images = iHit
        }

        if (sHit == null || iHit == null || rHit == null) {
            val wanted = { s.open && s.query.trim().lowercase() == wkey }

            val refresh = {
                post {
                    if (wanted()) {
                        WebData.sites(wkey)?.let {
                            s.sitesKey = wkey
                            s.sites = it
                        }

                        WebData.related(wkey)?.let {
                            s.relatedKey = wkey
                            s.related = it
                        }

                        WebData.images(wkey)?.let {
                            if (s.imgKey != wkey) s.imgScroll = 0f

                            s.imgKey = wkey
                            s.images = it
                        }

                        s.items = searchBuildItems(
                            s.query, s.results, s.contacts, s.events
                        )

                        invalidate()
                    }
                }

                Unit
            }

            val run = Runnable {
                if (sHit == null) WebData.requestSites(wkey, mq, wanted, refresh)
                if (iHit == null) WebData.requestImages(wkey, mq, wanted, refresh)
                if (rHit == null) WebData.requestRelated(wkey, mq, wanted, refresh)
            }

            s.webRun = run

            postDelayed(run, 800)
        }
    }

    sExec.execute {
        if (gen != s.asyncGen) return@execute

        val people = try {
            searchLoadContacts(q)
        } catch (e: Throwable) {
            emptyList()
        }

        if (gen != s.asyncGen) return@execute

        val evs = try {
            searchLoadEvents(q)
        } catch (e: Throwable) {
            emptyList()
        }

        val shorts = try {
            searchLoadShortcuts(topPkg)
        } catch (e: Throwable) {
            emptyList()
        }

        post {
            if (gen != s.asyncGen || !s.open) return@post

            s.contacts = people
            s.events = evs
            s.shortcuts = shorts
            s.shortcutsPkg = topPkg
            s.items = searchBuildItems(s.query, s.results, people, evs)

            invalidate()
        }
    }
}

private fun HomeView.searchLoadContacts(q: String): List<SContact> {
    if (!hasPerm(Manifest.permission.READ_CONTACTS)) return emptyList()

    val cr = act.contentResolver
    val out = ArrayList<SContact>()

    val uri = Uri.withAppendedPath(
        ContactsContract.Contacts.CONTENT_FILTER_URI,
        Uri.encode(q)
    )

    val proj = arrayOf(
        ContactsContract.Contacts._ID,
        ContactsContract.Contacts.LOOKUP_KEY,
        ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
        ContactsContract.Contacts.PHOTO_THUMBNAIL_URI
    )

    cr.query(uri, proj, null, null, null)?.use { cur ->
        while (cur.moveToNext() && out.size < 6) {
            val id = cur.getLong(0)
            val lookup = cur.getString(1) ?: continue
            val name = cur.getString(2) ?: continue
            val photoUri = cur.getString(3)

            var photo: Bitmap? = null

            if (photoUri != null) {
                photo = try {
                    cr.openInputStream(Uri.parse(photoUri))?.use {
                        BitmapFactory.decodeStream(it)
                    }
                } catch (e: Throwable) {
                    null
                }
            }

            out.add(SContact(id, lookup, name, searchPhone(cr, id), photo))
        }
    }

    return out
}

private fun searchPhone(cr: ContentResolver, id: Long): String? {
    cr.query(
        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
        arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
        ContactsContract.CommonDataKinds.Phone.CONTACT_ID + "=?",
        arrayOf(id.toString()),
        null
    )?.use {
        if (it.moveToFirst()) return it.getString(0)
    }

    return null
}

// Próximos eventos que coinciden (y, si no hay, los pasados más recientes)
private fun HomeView.searchLoadEvents(q: String): List<SEvent> {
    if (!hasPerm(Manifest.permission.READ_CALENDAR)) return emptyList()

    val now = System.currentTimeMillis()
    val day = 24L * 3600L * 1000L

    val b = CalendarContract.Instances.CONTENT_SEARCH_URI.buildUpon()

    ContentUris.appendId(b, now - 90L * day)
    ContentUris.appendId(b, now + 365L * day)
    b.appendPath(q)

    val proj = arrayOf(
        CalendarContract.Instances.EVENT_ID,
        CalendarContract.Instances.TITLE,
        CalendarContract.Instances.BEGIN,
        CalendarContract.Instances.END,
        CalendarContract.Instances.ALL_DAY
    )

    val best = LinkedHashMap<Long, SEvent>()

    act.contentResolver.query(b.build(), proj, null, null, "begin ASC")?.use { cur ->
        while (cur.moveToNext()) {
            val id = cur.getLong(0)
            val title = cur.getString(1)?.trim().orEmpty()

            if (title.isEmpty()) continue

            val ev = SEvent(id, title, cur.getLong(2), cur.getLong(3), cur.getInt(4) == 1)
            val old = best[id]

            // Una serie repetida cuenta una vez: su próxima ocurrencia
            if (old == null || old.begin < now) best[id] = ev
        }
    }

    val upcoming = best.values.filter { it.begin >= now }.sortedBy { it.begin }
    val past = best.values.filter { it.begin < now }.sortedByDescending { it.begin }

    return (upcoming + past).take(5)
}

// Icono de fecha (mes en rojo y día) de un evento, de lado [size]
private fun HomeView.drawEventTile(c: Canvas, left: Float, top: Float, size: Float, ev: SEvent) {
    sTmp.set(left, top, left + size, top + size)
    sFill.color = Color.WHITE

    c.drawRoundRect(sTmp, size * 0.22f, size * 0.22f, sFill)

    val cal = Calendar.getInstance(
        if (ev.allDay) TimeZone.getTimeZone("UTC") else TimeZone.getDefault()
    )

    cal.timeInMillis = ev.begin

    val month = cal.getDisplayName(
        Calendar.MONTH, Calendar.SHORT, Locale.getDefault()
    ) ?: ""

    sTile.typeface = SfFont.bold()
    sTile.textSize = size * 0.23f
    sTile.color = 0xFFFF3B30.toInt()

    sText(c, month, left + size / 2f, top + size * 0.27f, sTile)

    sTile.textSize = size * 0.46f
    sTile.color = 0xFF1C1C1E.toInt()

    sText(
        c,
        cal.get(Calendar.DAY_OF_MONTH).toString(),
        left + size / 2f,
        top + size * 0.68f,
        sTile
    )
}

private fun searchEventWhen(ev: SEvent): String {
    val tz = if (ev.allDay) TimeZone.getTimeZone("UTC") else TimeZone.getDefault()

    val df = DateFormat.getDateInstance(DateFormat.MEDIUM)

    df.timeZone = tz

    val day = df.format(Date(ev.begin))

    if (ev.allDay) return day + " \u00B7 All Day"

    val tf = DateFormat.getTimeInstance(DateFormat.SHORT)

    tf.timeZone = tz

    return day + " \u00B7 " + tf.format(Date(ev.begin))
}

private fun searchInitials(name: String): String {
    val parts = name.trim().split(" ").filter { it.isNotEmpty() }

    if (parts.isEmpty()) return "?"

    val a = parts.first().first().uppercaseChar()

    if (parts.size == 1) return a.toString()

    return "" + a + parts.last().first().uppercaseChar()
}

private fun HomeView.drawAvatar(
    c: Canvas,
    cx: Float,
    cy: Float,
    d: Float,
    ct: SContact
) {
    val r = d / 2f
    val bmp = ct.photo

    if (bmp != null && !bmp.isRecycled) {
        val sq = min(bmp.width, bmp.height)

        sSrc.set(
            (bmp.width - sq) / 2,
            (bmp.height - sq) / 2,
            (bmp.width + sq) / 2,
            (bmp.height + sq) / 2
        )

        sDst.set(cx - r, cy - r, cx + r, cy + r)

        sClip.reset()
        sClip.addCircle(cx, cy, r, Path.Direction.CW)

        val save = c.save()

        c.clipPath(sClip)
        c.drawBitmap(bmp, sSrc, sDst, sBmpPaint)
        c.restoreToCount(save)
    } else {
        sFill.color = 0xFF8E8E93.toInt()

        c.drawCircle(cx, cy, r, sFill)

        sTile.typeface = SfFont.bold()
        sTile.textSize = d * 0.38f
        sTile.color = Color.WHITE

        sText(c, searchInitials(ct.name), cx, cy, sTile)
    }
}

private fun HomeView.searchOpenContact(ct: SContact) {
    closeSearch(animated = false)

    try {
        act.startActivity(
            Intent(
                Intent.ACTION_VIEW,
                ContactsContract.Contacts.getLookupUri(ct.id, ct.lookup)
            )
        )
    } catch (e: Throwable) {
    }
}

private fun HomeView.searchOpenEvent(ev: SEvent) {
    closeSearch(animated = false)

    try {
        act.startActivity(
            Intent(
                Intent.ACTION_VIEW,
                ContentUris.withAppendedId(
                    CalendarContract.Events.CONTENT_URI,
                    ev.id
                )
            )
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, ev.begin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, ev.end)
        )
    } catch (e: Throwable) {
    }
}

private fun HomeView.searchDial(ct: SContact) {
    val ph = ct.phone ?: return

    closeSearch(animated = false)

    try {
        act.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(ph))))
    } catch (e: Throwable) {
    }
}

private fun HomeView.searchSms(ct: SContact) {
    val ph = ct.phone ?: return

    closeSearch(animated = false)

    try {
        act.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(ph))))
    } catch (e: Throwable) {
    }
}

private fun HomeView.searchApplyQuery(q: String) {
    val s = search

    if (s.detail != null) {
        s.detail = null
        s.detailData = null
        s.detailRun?.let { removeCallbacks(it) }
        s.detailRun = null
    }

    s.query = q
    s.results = if (q.isBlank()) emptyList() else searchCompute(q)

    if (q.isBlank()) {
        s.contacts = emptyList()
        s.events = emptyList()
        s.asyncGen++
        s.items = emptyList()
    } else {
        s.items = searchBuildItems(q, s.results, s.contacts, s.events)

        searchAsync(q)
    }

    s.fling?.cancel()
    s.scroll = 0f

    invalidate()
}

private fun HomeView.searchOpenUrl(u: String) {
    if (u.isBlank()) return

    closeSearch(animated = false)

    try {
        act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
    } catch (e: Throwable) {
    }
}

private fun HomeView.searchWeb(q: String) {
    val text = q.trim()

    if (text.isEmpty()) return

    closeSearch(animated = false)

    try {
        act.startActivity(
            Intent(Intent.ACTION_WEB_SEARCH)
                .putExtra(SearchManager.QUERY, text)
        )
    } catch (e: Throwable) {
        try {
            act.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/search?q=" + Uri.encode(text))
                )
            )
        } catch (e2: Throwable) {
            // Sin navegador
        }
    }
}

private fun HomeView.searchVoice() {
    try {
        act.startActivity(Intent(RecognizerIntent.ACTION_WEB_SEARCH))
        closeSearch(animated = false)
    } catch (e: Throwable) {
        // Sin servicio de voz
    }
}

private fun HomeView.searchLaunch(pkg: String, src: RectF) {
    val r = RectF(src)

    closeSearch(animated = false)
    launch(pkg, r)
}

// Tecla "buscar" del teclado: abre el Top Hit (app o contacto)
private fun HomeView.searchSubmit() {
    val s = search

    val calcItem = s.items.firstOrNull { it.kind == SK_CALC }

    if (calcItem != null) {
        (calcItem.ref as? SCalc)?.let { searchCopyCalc(it) }

        return
    }

    val top = s.items.firstOrNull {
        it.kind == SK_TOP || it.kind == SK_TOP_CONTACT ||
            it.kind == SK_TOP_EVENT || it.kind == SK_TOP_SETTING || it.kind == SK_TOP_ACTION || it.kind == SK_TOP_SPORT || it.kind == SK_TOP_PLAYER ||
            it.kind == SK_WEATHER || it.kind == SK_TOP_PLAY || it.kind == SK_DICT
    }

    if (top != null) {
        if (top.kind == SK_TOP) {
            val pkg = top.pkg

            if (pkg != null) {
                val r = RectF(
                    width / 2f - dp(30f),
                    height / 2f - dp(30f),
                    width / 2f + dp(30f),
                    height / 2f + dp(30f)
                )

                searchLaunch(pkg, r)
            }
        } else if (top.kind == SK_TOP_PLAY) {
            (top.ref as? PlayHit)?.let { searchOpenPlay(it) }
        } else if (top.kind == SK_DICT) {
            (top.ref as? SDict)?.let { searchWeb("define " + it.word) }
        } else if (top.kind == SK_WEATHER) {
            searchWeb(s.query)
        } else if (top.kind == SK_TOP_SPORT) {
            (top.ref as? SGame)?.let { searchOpenDetail(it) }
        } else if (top.kind == SK_TOP_PLAYER) {
            (top.ref as? SPlayer)?.let { searchOpenPlayer(it) }
        } else if (top.kind == SK_TOP_ACTION) {
            (top.ref as? SAction)?.let { searchRunAction(it) }
        } else if (top.kind == SK_TOP_SETTING) {
            (top.ref as? SSetting)?.let { searchOpenSetting(it) }
        } else if (top.kind == SK_TOP_EVENT) {
            (top.ref as? SEvent)?.let { searchOpenEvent(it) }
        } else {
            (top.ref as? SContact)?.let { searchOpenContact(it) }
        }
    } else if (s.query.isNotBlank()) {
        searchWeb(s.query)
    }
}

// ── Campo de texto y teclado ──

private fun HomeView.searchImeTarget(): Float {
    if (search.edit == null) return 0f

    val b = ViewCompat.getRootWindowInsets(this)
        ?.getInsets(WindowInsetsCompat.Type.ime())
        ?.bottom ?: 0

    return b.toFloat()
}

private fun HomeView.searchStartInput() {
    val s = search

    if (s.edit != null) return

    val host = parent as? ViewGroup ?: return

    val boxW = (width - dp(60f) - dp(41f) - dp(52f))
        .toInt()
        .coerceAtLeast(dp(80f).toInt())

    val boxH = dp(48f).toInt()

    s.prevSoft = act.window.attributes.softInputMode

    act.window.setSoftInputMode(
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
    )

    val edit = EditText(act).apply {
        background = null
        setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(20f))
        setTextColor(Color.WHITE)
        setHintTextColor(0x80FFFFFF.toInt())
        hint = "Search"
        typeface = SfFont.regular()
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setSingleLine(true)
        includeFontPadding = false
        setPadding(0, 0, 0, 0)
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI
        alpha = 0f

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            textCursorDrawable = GradientDrawable().apply {
                setColor(Color.WHITE)
                setSize(dp(2f).toInt(), 0)
            }
        }

        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}

            override fun afterTextChanged(e: Editable?) {
                searchApplyQuery(e?.toString() ?: "")
            }
        })

        setOnEditorActionListener { _, _, _ ->
            searchSubmit()
            true
        }

        // Con el teclado oculto, un toque en la barra lo vuelve a abrir
        setOnClickListener { searchShowKeyboard() }
    }

    host.addView(
        edit,
        FrameLayout.LayoutParams(boxW, boxH).apply {
            gravity = Gravity.TOP or Gravity.START
        }
    )

    // Edit menu estilo iOS (HomeViewEditMenu.kt)
    attachEditMenu(edit)

    s.edit = edit

    edit.requestFocus()

    edit.post {
        try {
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE)
                as InputMethodManager

            imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        } catch (e: Throwable) {
        }
    }
}

private fun HomeView.searchShowKeyboard() {
    val edit = search.edit ?: return

    edit.requestFocus()

    edit.post {
        try {
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE)
                as InputMethodManager

            imm.showSoftInput(edit, 0)
        } catch (e: Throwable) {
        }
    }
}

private fun HomeView.searchStopInput() {
    val s = search
    val edit = s.edit

    if (edit != null) {
        try {
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE)
                as InputMethodManager

            imm.hideSoftInputFromWindow(edit.windowToken, 0)
        } catch (e: Throwable) {
        }

        s.edit = null

        (edit.parent as? ViewGroup)?.removeView(edit)

        try {
            act.window.setSoftInputMode(s.prevSoft)
        } catch (e: Throwable) {
        }
    }

    s.query = ""
    s.results = emptyList()
    s.items = emptyList()
    s.contacts = emptyList()
    s.events = emptyList()
    s.shortcuts = emptyList()
    s.shortcutsPkg = null
    s.detail = null
    s.detailData = null
    s.detailRun?.let { removeCallbacks(it) }
    s.detailRun = null
    searchPlayReset()
    s.asyncGen++
}

// ── Show More / Show Less ──

private fun HomeView.searchToggleMore() {
    val s = search

    s.moreOn = !s.moreOn
    s.moreAnim?.cancel()

    val a = ValueAnimator.ofFloat(s.more, if (s.moreOn) 1f else 0f)

    Motion.standard(a, entering = s.moreOn)

    a.addUpdateListener {
        s.more = it.animatedValue as Float
        invalidate()
    }

    s.moreAnim = a
    a.start()
}

// ── Dibujo ──

// Cristal esmerilado de iOS: aclara el fondo ya desenfocado (un poco más
// arriba) y lleva un borde fino y suave, sin aro marcado
private fun HomeView.sGlass(c: Canvas, r: RectF, radius: Float, alpha: Int) {
    // Liquid Glass; si el teléfono no puede, el cristal plano de siempre
    if (drawSearchGlass(c, r, radius)) return

    glassPaint.style = Paint.Style.FILL
    glassPaint.color = Color.WHITE

    glassPaint.shader = LinearGradient(
        0f, r.top, 0f, r.bottom,
        Color.argb(min(255, alpha + 14), 255, 255, 255),
        Color.argb(max(0, alpha - 8), 255, 255, 255),
        Shader.TileMode.CLAMP
    )

    c.drawRoundRect(r, radius, radius, glassPaint)

    val sw = dp(1f)

    sTmp.set(r)
    sTmp.inset(sw / 2f, sw / 2f)

    glassPaint.style = Paint.Style.STROKE
    glassPaint.strokeWidth = sw

    glassPaint.shader = LinearGradient(
        0f, r.top, 0f, r.bottom,
        intArrayOf(0x70FFFFFF, 0x1CFFFFFF, 0x16FFFFFF, 0x44FFFFFF),
        floatArrayOf(0f, 0.3f, 0.7f, 1f),
        Shader.TileMode.CLAMP
    )

    c.drawRoundRect(sTmp, radius - sw / 2f, radius - sw / 2f, glassPaint)

    glassPaint.shader = null
    glassPaint.style = Paint.Style.FILL
}

private fun HomeView.sText(
    c: Canvas,
    text: String,
    x: Float,
    cy: Float,
    p: Paint
) {
    p.getTextBounds("H", 0, 1, lib.tmp)

    c.drawText(text, x, cy - (lib.tmp.top + lib.tmp.bottom) / 2f, p)
}

// Líneas (1 o 2) que necesitan las etiquetas del Top Hit de una app y sus
// atajos; todas caben en una columna de la tarjeta
private fun HomeView.searchTopLines(pkg: String?, cardW: Float): Int {
    val lw = (cardW - dp(16f)) / 4f - dp(4f)

    sLabel.typeface = SfFont.regular()
    sLabel.textSize = dp(14.5f)

    var n = min(2, sWrap(appName(pkg ?: ""), sLabel, lw).size)

    if (pkg != null && pkg == search.shortcutsPkg) {
        for (sc in search.shortcuts) {
            n = max(n, min(2, sWrap(sc.label, sLabel, lw).size))
        }
    }

    return n
}

// Etiqueta centrada en cx, de hasta maxLines líneas, sin salirse de maxW
private fun HomeView.drawTopLabel(
    c: Canvas,
    text: String,
    cx: Float,
    y0: Float,
    maxW: Float,
    maxLines: Int
) {
    sLabel.typeface = SfFont.regular()
    sLabel.textSize = dp(14.5f)
    sLabel.alpha = 255

    val lines = sWrap(text, sLabel, maxW)

    for (ln in 0 until min(maxLines, lines.size)) {
        val t = if (ln == maxLines - 1 && lines.size > maxLines) {
            fitSearchText(lines.subList(ln, lines.size).joinToString(" "), sLabel, maxW)
        } else {
            fitSearchText(lines[ln], sLabel, maxW)
        }

        sText(c, t, cx, y0 + ln * dp(17f), sLabel)
    }
}

// Parte el texto en líneas que caben en maxW
private fun sWrap(text: String, p: Paint, maxW: Float): List<String> {
    val lines = ArrayList<String>()
    var cur = StringBuilder()

    for (word in text.split(" ")) {
        val test = if (cur.isEmpty()) word else "$cur $word"

        if (p.measureText(test) <= maxW || cur.isEmpty()) {
            cur = StringBuilder(test)
        } else {
            lines.add(cur.toString())
            cur = StringBuilder(word)
        }
    }

    if (cur.isNotEmpty()) lines.add(cur.toString())

    return lines
}

internal fun HomeView.drawSearch(c: Canvas, t: Float) {
    val s = search

    val w = width.toFloat()
    val h = height.toFloat()

    // Teclado suavizado: la barra sube con él
    val target = searchImeTarget()

    if (abs(target - s.imeNow) > 0.5f) {
        s.imeNow += (target - s.imeNow) * 0.35f
    } else {
        s.imeNow = target
    }

    // Fondo desenfocado propio; si no se puede, el de la ventana
    var own = false

    // Mismo desenfoque que App Library: se aplica a la vista del wallpaper
    val backdrop = LiquidGlass.wallpaperView as? WallpaperBackdropView

    if (s.ownBlur) {
        own = backdrop != null && LiquidGlass.ready()

        if (!own) {
            s.ownBlur = false
            applySearchBlur(t)
        }
    }

    // Velo ligero sobre el fondo desenfocado
    val scrim = when {
        own -> BACKDROP_SCRIM
        s.blurOk && !s.ownBlur -> 0.30f
        else -> 0.62f
    }

    c.drawColor(Color.argb((255 * scrim * t).toInt().coerceIn(0, 255), 0, 0, 0))

    val layer = c.saveLayerAlpha(
        0f, 0f, w, h,
        (255 * t).toInt().coerceIn(0, 255)
    )

    val side = dp(17f)

    // Barra de búsqueda: justo encima del teclado
    // Sin teclado la barra es más pequeña (como en iOS); con él, casi todo el ancho
    val kbFrac = (s.imeNow / dp(120f)).coerceIn(0f, 1f)
    val fieldH = dp(47f) + dp(3f) * kbFrac
    val kb = max(bottomInset, s.imeNow)
    val gap = if (s.imeNow > 1f) dp(6f) else dp(12f)
    val fieldBottom = h - kb - gap

    val fm = dp(8f) + dp(22f) * (1f - kbFrac)

    s.fieldRect.set(fm, fieldBottom - fieldH, w - fm, fieldBottom)

    val blank = s.query.isBlank()

    searchCheckPerms()

    s.btnMsg.setEmpty()
    s.btnCall.setEmpty()

    // Con Liquid Glass el contenido se graba en un nodo y se dibuja desde ahí:
    // la barra de abajo lo refracta al pasar por debajo
    val sceneOn = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        LiquidGlass.ready() && c.isHardwareAccelerated &&
        w >= 1f && h >= 1f

    var cc: Canvas = c
    var contentNode: RenderNode? = null

    if (sceneOn) {
        val n = SearchScene.node
            ?: RenderNode("searchContent").also { SearchScene.node = it }

        n.setPosition(0, 0, w.toInt(), h.toInt())

        cc = n.beginRecording(w.toInt(), h.toInt())
        contentNode = n
    }

    try {
        if (s.detail != null) {
            drawSearchDetail(cc, w, side)
        } else if (blank) {
            drawSearchSuggestions(cc, w, side)
        } else {
            drawSearchResults(cc, w, side)
        }
    } finally {
        contentNode?.endRecording()
    }

    if (contentNode != null) c.drawRenderNode(contentNode)

    SearchScene.ready = contentNode != null

    drawSearchField(c)

    c.restoreToCount(layer)

    // El campo de texto real va encima del dibujo
    s.edit?.let {
        it.translationX = x + s.fieldRect.left + dp(41f)
        it.translationY = y + s.fieldRect.top + (s.fieldRect.height() - dp(48f)) / 2f
        it.alpha = t
        it.visibility = if (s.detail != null) View.INVISIBLE else View.VISIBLE
    }

    // Solo se piden fotogramas seguidos mientras algo se mueve (teclado,
    // animación de apertura, dedo sobre la pantalla). Quieta, un vigilante
    // ligero mira el teclado cada 120 ms y redibuja solo si cambia
    if (s.open) {
        val moving = abs(target - s.imeNow) > 0.5f ||
            s.t < 0.999f ||
            s.pressKind != 0 ||
            s.dragged ||
            s.anim?.isRunning == true

        if (moving) {
            postInvalidateOnAnimation()
        } else {
            searchWatchIdle()
        }
    }
}

private fun HomeView.searchWatchIdle() {
    val s = search

    s.idle?.let { removeCallbacks(it) }

    val run = Runnable {
        if (!s.open) return@Runnable

        if (abs(searchImeTarget() - s.imeNow) > 0.5f) {
            invalidate()
        } else {
            searchWatchIdle()
        }
    }

    s.idle = run

    postDelayed(run, 120)
}

private fun HomeView.drawSearchSuggestions(c: Canvas, w: Float, side: Float) {
    val s = search

    val more = s.more

    // Cabecera
    sTitle.typeface = SfFont.bold()
    sTitle.textSize = dp(17f)
    sTitle.alpha = 175

    val headerCy = topInset + dp(21f + S_TOP_SHIFT_DP)

    sText(c, "Siri Suggestions", side, headerCy, sTitle.also { it.textAlign = Paint.Align.LEFT })

    sAction.typeface = SfFont.bold()
    sAction.textSize = dp(17f)
    sAction.alpha = 230

    val toggle = if (s.moreOn) "Show Less" else "Show More"

    sText(c, toggle, w - side, headerCy, sAction)

    val tw = sAction.measureText(toggle)

    s.toggleRect.set(
        w - side - tw - dp(14f),
        headerCy - dp(20f),
        w - side + dp(14f),
        headerCy + dp(20f)
    )

    // Panel de cristal
    val panelTop = topInset + dp(36f + S_TOP_SHIFT_DP)
    val rowPitch = dp(94f)
    val panelH = dp(114.7f) + rowPitch * more

    s.panelRect.set(side, panelTop, w - side, panelTop + panelH)

    val radius = min(dp(33f), s.panelRect.height() / 2f)

    sGlass(c, s.panelRect, radius, 0x34)

    // Iconos: 4 columnas; la segunda fila aparece con "Show More"
    val panelW = s.panelRect.width()
    val pitch = panelW * 0.2455f
    val firstX = s.panelRect.left + panelW * 0.1316f
    val icon = pitch * 0.725f

    s.suggestRects.clear()

    val total = min(s.suggestPkgs.size, 8)

    for (i in 0 until total) {
        val row = i / 4
        val col = i % 4

        val cx = firstX + col * pitch
        val iconTop = s.panelRect.top + dp(16f) + row * rowPitch

        val rowAlpha = if (row == 0) 1f else more

        val rect = RectF(cx - icon / 2f, iconTop, cx + icon / 2f, iconTop + icon)

        // Solo las visibles reciben toques
        s.suggestRects.add(if (rowAlpha > 0.5f) rect else RectF())

        if (rowAlpha <= 0.01f) continue

        val pkg = s.suggestPkgs[i]

        val save = if (rowAlpha < 0.999f) {
            c.saveLayerAlpha(
                s.panelRect.left, s.panelRect.top,
                s.panelRect.right, s.panelRect.bottom,
                (255 * rowAlpha).toInt()
            )
        } else {
            -1
        }

        drawSlotNoBadge(c, pkg, rect.left, rect.top, icon, false)

        sLabel.typeface = SfFont.regular()
        sLabel.textSize = dp(14.5f)
        sLabel.alpha = 255

        val name = appName(pkg)
        val maxW = pitch - dp(6f)

        val shown = fitSearchText(name, sLabel, maxW)

        sText(c, shown, cx, rect.bottom + dp(12.7f), sLabel)

        if (save >= 0) c.restoreToCount(save)
    }

    // Aviso de personalización: solo con el panel recogido
    val infoA = 1f - more

    if (infoA > 0.01f) {
        sInfo.typeface = SfFont.regular()
        sInfo.textSize = dp(16f)
        sInfo.alpha = (235 * infoA).toInt()

        val lines = sWrap(S_INFO_TEXT, sInfo, w - dp(90f))
        val lineH = dp(20.5f)

        var cy = s.panelRect.bottom + dp(32f)

        for (line in lines) {
            sText(c, line, w / 2f, cy, sInfo)
            cy += lineH
        }
    }

    s.rowRects.clear()
    s.shortRects.clear()
    s.placeBtns.clear()
    s.placeBtnCodes.clear()
}

// Líneas de las definiciones del Top Hit del diccionario (máximo 6)
private fun HomeView.searchDictLines(d: SDict, maxW: Float): List<String> {
    sSub.typeface = SfFont.regular()
    sSub.textSize = dp(17f)

    val all = ArrayList<String>()

    for (i in d.defs.indices) {
        all.addAll(sWrap((i + 1).toString() + ". " + d.defs[i], sSub, maxW))
    }

    if (all.size <= 6) return all

    val cut = ArrayList(all.subList(0, 6))

    cut[5] = fitSearchText(cut[5] + " \u2026", sSub, maxW)

    return cut
}

private fun HomeView.searchDictHeight(d: SDict?, rowW: Float): Float {
    if (d == null) return dp(104f)

    val maxW = rowW - dp(6f) - dp(36f)
    val n = max(1, searchDictLines(d, maxW).size)

    return dp(68f) + (n - 1) * dp(22f) + dp(32f) + dp(24f)
}

private fun fitSearchText(text: String, p: Paint, maxW: Float): String {
    if (p.measureText(text) <= maxW) return text

    var end = text.length

    while (end > 1 && p.measureText(text, 0, end) + p.measureText("\u2026") > maxW) {
        end--
    }

    return text.substring(0, end).trimEnd() + "\u2026"
}

private fun HomeView.drawSearchResults(c: Canvas, w: Float, side: Float) {
    val s = search

    s.suggestRects.clear()
    s.toggleRect.setEmpty()
    s.rowRects.clear()
    s.iconRects.clear()
    s.shortRects.clear()
    s.placeBtns.clear()
    s.placeBtnCodes.clear()
    s.imgRect.setEmpty()

    val items = s.items
    val n = items.size

    val originY = topInset + dp(3f + S_TOP_SHIFT_DP)
    val viewTop = topInset + 0f
    val viewBottom = s.fieldRect.top - dp(10f)

    // El contenido se dibuja también bajo la barra de estado y bajo el campo
    // (con fundido), como en iOS; el desplazamiento sigue usando viewTop/viewBottom
    val drawBottom = s.fieldRect.bottom

    // Alturas y posiciones (relativas al inicio del contenido)
    val tops = FloatArray(n)
    val hs = FloatArray(n)

    var acc = 0f

    for (i in 0 until n) {
        val h = when (items[i].kind) {
            SK_HEADER -> (if (i == 0) 0f else dp(16f)) + dp(36f)
            SK_TOP -> if (searchTopLines(items[i].pkg, w - side * 2f) >= 2) {
                dp(136f)
            } else {
                dp(114f)
            }

            SK_TOP_CONTACT, SK_CALC, SK_TOP_EVENT, SK_TOP_SETTING, SK_TOP_ACTION -> dp(106f)
            SK_TOP_SPORT -> dp(172f)
            SK_TOP_PLAYER -> dp(112f)
            SK_WEB -> dp(54f)
            SK_INAPP -> dp(54f)
            SK_WEATHER -> dp(112f)
            SK_DICT -> searchDictHeight(items[i].ref as? SDict, w - side * 2f)
            SK_SECTION_MORE -> (if (i == 0) 0f else dp(16f)) + dp(36f)
            SK_IMAGES -> w * 0.187f * 2f + w * 0.02f + dp(20f)
            SK_SITE -> dp(104f)
            SK_MORE_RESULTS -> dp(86f)
            SK_RELATED -> dp(54f)
            SK_KNOW -> dp(100f)
            SK_PLACE -> dp(112f)
            SK_TOP_PLAY -> dp(118f)
            SK_EVENT -> dp(68f)
            else -> dp(64f)
        }

        tops[i] = acc
        hs[i] = h
        acc += h
    }

    s.panelRect.set(0f, viewTop, w, viewBottom)

    s.maxScroll = max(0f, originY + acc + dp(24f) - viewBottom)
    s.scroll = s.scroll.coerceIn(0f, s.maxScroll)

    val save = c.saveLayer(0f, 0f, w, drawBottom, null)

    for (i in 0 until n) {
        val item = items[i]
        val top = originY + tops[i] - s.scroll
        val h = hs[i]

        val row = RectF(0f, top, w, top + h)
        val iconRect = RectF()

        val visible = row.bottom >= 0f && row.top <= drawBottom

        when (item.kind) {
            SK_HEADER -> {
                val hgap = if (i == 0) 0f else dp(16f)

                s.rowRects.add(
                    if (item.pkg != null) {
                        RectF(w - side - dp(150f), top + hgap, w, top + hgap + dp(36f))
                    } else {
                        RectF()
                    }
                )

                if (visible) {
                    val gap = if (i == 0) 0f else dp(16f)

                    sTitle.typeface = SfFont.bold()
                    sTitle.textSize = dp(16f)
                    sTitle.alpha = 175
                    sTitle.textAlign = Paint.Align.LEFT

                    sText(c, item.text, side, top + gap + dp(18f), sTitle)

                    // "Search in App" a la derecha, como en iOS
                    if (item.pkg != null) {
                        val ty = top + gap + dp(18f)

                        SfSymbols.drawFit(
                            c,
                            "arrow.up.right.square.fill",
                            w - side - dp(7f),
                            ty,
                            dp(14f),
                            Color.WHITE,
                            215
                        )

                        sAction.typeface = SfFont.bold()
                        sAction.textSize = dp(15f)
                        sAction.alpha = 215

                        sText(c, "Search in App", w - side - dp(20f), ty, sAction)
                    }

                    if (item.text != "Top Hit") {
                        val ly = top + gap + dp(36f) - dp(1f)

                        c.drawRect(side, ly, w - side, ly + dp(1f), sLine)
                    }
                }
            }

            SK_TOP -> {
                val card = RectF(side + dp(3f), top, w - side - dp(3f), top + h)

                s.rowRects.add(card)

                val pkg = item.pkg ?: ""
                val icon = dp(60f)
                val ring = dp(3f)
                val hasShort = pkg == s.shortcutsPkg && s.shortcuts.isNotEmpty()
                val lineCount = searchTopLines(pkg, card.width())

                // Contenido centrado en vertical dentro de la tarjeta
                val contentH = icon + ring * 2f + dp(20f) + (lineCount - 1) * dp(17f)
                val itp = card.top + (h - contentH) / 2f + ring

                // 4 columnas iguales a lo ancho; el icono ocupa la primera
                val cw = (card.width() - dp(16f)) / 4f
                val c0 = card.left + dp(8f) + cw / 2f
                val il = c0 - icon / 2f

                iconRect.set(il, itp, il + icon, itp + icon)

                if (visible) {
                    sGlass(c, card, dp(28f), 0x34)

                    // Placa translúcida que rodea todo el icono
                    sTmp.set(
                        il - ring, itp - ring,
                        il + icon + ring, itp + icon + ring
                    )

                    sFill.color = 0x40FFFFFF

                    c.drawRoundRect(
                        sTmp,
                        icon * 0.225f + ring,
                        icon * 0.225f + ring,
                        sFill
                    )

                    sStroke.strokeWidth = dp(1.5f)
                    sStroke.alpha = 110

                    c.drawRoundRect(
                        sTmp,
                        icon * 0.225f + ring,
                        icon * 0.225f + ring,
                        sStroke
                    )

                    drawSlotNoBadge(c, pkg, il, itp, icon, false)

                    val labelY = itp + icon + ring + dp(13f)

                    drawTopLabel(c, appName(pkg), c0, labelY, cw - dp(4f), 2)

                    // Atajos de la app, como "Open Current / Play Current" de iOS
                    if (hasShort) {
                        val d = dp(54f)
                        val ctop = itp + (icon - d) / 2f

                        for (k in s.shortcuts.indices) {
                            val sc = s.shortcuts[k]
                            val cx = c0 + (k + 1) * cw
                            val cy = ctop + d / 2f

                            sFill.color = 0x38FFFFFF

                            c.drawCircle(cx, cy, d / 2f, sFill)

                            val bmp = sc.icon

                            if (bmp != null && !bmp.isRecycled) {
                                sDst.set(cx - d / 2f, ctop, cx + d / 2f, ctop + d)

                                sClip.reset()
                                sClip.addCircle(cx, cy, d / 2f, Path.Direction.CW)

                                val sv = c.save()

                                c.clipPath(sClip)
                                c.drawBitmap(bmp, null, sDst, sBmpPaint)
                                c.restoreToCount(sv)
                            }

                            drawTopLabel(c, sc.label, cx, labelY, cw - dp(4f), 2)

                            s.shortRects.add(
                                RectF(cx - cw / 2f, itp - ring, cx + cw / 2f, itp + icon + dp(38f))
                            )
                        }
                    }
                }
            }

            SK_CALC -> {
                val card = RectF(side + dp(3f), top, w - side - dp(3f), top + h)

                s.rowRects.add(card)

                val calc = item.ref as? SCalc

                if (visible && calc != null) {
                    sGlass(c, card, dp(28f), 0x34)

                    val maxW = card.width() - dp(32f)

                    // Operación
                    sTile.typeface = SfFont.regular()
                    sTile.textSize = dp(19f)
                    sTile.color = Color.WHITE
                    sTile.alpha = 205

                    sText(
                        c,
                        fitSearchText(calc.expr + " =", sTile, maxW),
                        card.centerX(),
                        card.top + dp(35f),
                        sTile
                    )

                    // Resultado: se reduce si no cabe
                    sTile.typeface = SfFont.bold()

                    var size = dp(40f)

                    sTile.textSize = size

                    while (sTile.measureText(calc.result) > maxW && size > dp(16f)) {
                        size -= dp(1f)
                        sTile.textSize = size
                    }

                    sTile.color = Color.WHITE

                    sText(c, calc.result, card.centerX(), card.top + dp(74f), sTile)
                }
            }

            SK_WEB -> {
                s.rowRects.add(row)

                val cy = top + h / 2f
                val textX = dp(58f)

                iconRect.set(side, cy - dp(14f), side + dp(27f), cy + dp(14f))

                if (visible) {
                    drawSafariIcon(c, side, cy, dp(27f))

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(18f)
                    sRowText.alpha = 255

                    sText(
                        c,
                        fitSearchText(item.text, sRowText, w - textX - dp(52f)),
                        textX,
                        cy,
                        sRowText
                    )

                    SfSymbols.drawFit(
                        c,
                        "arrow.up.right",
                        w - side - dp(10f),
                        cy,
                        dp(17f),
                        Color.WHITE,
                        210
                    )

                    if (i + 1 < n && items[i + 1].kind != SK_HEADER) {
                        c.drawRect(
                            textX, top + h - dp(1f),
                            w - side, top + h, sLine
                        )
                    }
                }
            }

            SK_TOP_SETTING -> {
                val st = item.ref as? SSetting
                val card = RectF(side + dp(3f), top, w - side - dp(3f), top + h)

                s.rowRects.add(card)

                if (visible && st != null) {
                    sGlass(c, card, dp(28f), 0x34)

                    val tile = dp(64f)
                    val tl = card.left + dp(16f)
                    val tt = card.centerY() - tile / 2f
                    val cy = card.centerY()
                    val textX = tl + tile + dp(14f)
                    val maxW = card.right - dp(16f) - textX

                    sTmp.set(tl, tt, tl + tile, tt + tile)
                    sFill.color = st.color

                    c.drawRoundRect(sTmp, tile * 0.225f, tile * 0.225f, sFill)

                    SfSymbols.drawFit(
                        c,
                        st.sym,
                        tl + tile / 2f,
                        cy,
                        tile * 0.52f,
                        Color.WHITE,
                        255
                    )

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(19f)
                    sRowText.alpha = 255

                    sText(c, fitSearchText(st.title, sRowText, maxW), textX, cy - dp(12f), sRowText)

                    sSub.typeface = SfFont.regular()
                    sSub.textSize = dp(15f)
                    sSub.alpha = 175

                    sText(c, "Settings", textX, cy + dp(13f), sSub)
                }
            }

            SK_TOP_SPORT -> {
                val g = item.ref as? SGame
                val card = RectF(side + dp(3f), top, w - side - dp(3f), top + h)

                s.rowRects.add(card)

                if (visible && g != null) {
                    sGlass(c, card, dp(28f), 0x34)

                    sTmp.set(card)
                    sFill.color = 0x78000000

                    c.drawRoundRect(sTmp, dp(28f), dp(28f), sFill)

                    val lx = card.left + card.width() * 0.19f
                    val rx = card.right - card.width() * 0.19f
                    val mx = card.centerX()
                    val colW = card.width() * 0.34f
                    val logo = dp(60f)

                    drawSportLogo(c, g.left.logos, lx, top + dp(14f), logo)
                    drawSportLogo(c, g.right.logos, rx, top + dp(14f), logo)

                    for (k in 0..1) {
                        val sd = if (k == 0) g.left else g.right
                        val x = if (k == 0) lx else rx

                        sTile.typeface = SfFont.bold()
                        sTile.textSize = dp(18f)
                        sTile.color = Color.WHITE
                        sTile.alpha = 255

                        sText(c, fitSearchText(sd.name, sTile, colW), x, top + dp(92f), sTile)

                        if (sd.record.isNotEmpty()) {
                            sTile.typeface = SfFont.regular()
                            sTile.textSize = dp(15f)
                            sTile.alpha = 150

                            sText(c, fitSearchText(sd.record, sTile, colW), x, top + dp(114f), sTile)
                        }
                    }

                    if (g.state == "pre") {
                        val fmtDay = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
                        val dayNow = fmtDay.format(java.util.Date())
                        val dayGame = fmtDay.format(java.util.Date(g.whenMs))

                        val tomorrow = fmtDay.format(java.util.Date(System.currentTimeMillis() + 86400000L))

                        val whenDay = when (dayGame) {
                            dayNow -> "Today"
                            tomorrow -> "Tomorrow"
                            else -> java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault())
                                .format(java.util.Date(g.whenMs))
                        }

                        sTile.typeface = SfFont.bold()
                        sTile.textSize = dp(26f)
                        sTile.color = Color.WHITE
                        sTile.alpha = 255

                        sText(
                            c,
                            java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                                .format(java.util.Date(g.whenMs)),
                            mx, top + dp(46f), sTile
                        )

                        sTile.typeface = SfFont.regular()
                        sTile.textSize = dp(15f)
                        sTile.alpha = 150

                        sText(c, whenDay, mx, top + dp(92f), sTile)
                    } else {
                        sTile.typeface = SfFont.bold()
                        sTile.textSize = dp(36f)
                        sTile.color = Color.WHITE
                        sTile.alpha = 255

                        sText(c, g.left.score + " \u2013 " + g.right.score, mx, top + dp(46f), sTile)

                        sTile.typeface = SfFont.regular()
                        sTile.textSize = dp(15f)
                        sTile.alpha = 150

                        sText(c, fitSearchText(g.status, sTile, card.width() * 0.34f), mx, top + dp(92f), sTile)

                        if (g.state == "in") {
                            val pw = dp(52f)
                            val ph = dp(22f)

                            sTmp.set(mx - pw / 2f, top + dp(114f) - ph / 2f, mx + pw / 2f, top + dp(114f) + ph / 2f)
                            sFill.color = 0x40FFFFFF

                            c.drawRoundRect(sTmp, ph / 2f, ph / 2f, sFill)

                            sTile.typeface = SfFont.bold()
                            sTile.textSize = dp(12f)
                            sTile.color = Color.WHITE
                            sTile.alpha = 235

                            sText(c, "LIVE", mx, top + dp(114f), sTile)
                        }
                    }

                    sSub.typeface = SfFont.regular()
                    sSub.textSize = dp(13f)
                    sSub.alpha = 95

                    sText(c, g.league, card.left + dp(18f), top + h - dp(20f), sSub)

                    // Icono de la liga, abajo a la derecha (como en iOS)
                    if (g.leagueLogos.isNotEmpty()) {
                        val ls = dp(26f)

                        drawSportLogo(
                            c, g.leagueLogos,
                            card.right - dp(18f) - ls / 2f,
                            top + h - dp(20f) - ls / 2f,
                            ls
                        )
                    }
                }
            }

            SK_TOP_ACTION -> {
                val ac = item.ref as? SAction
                val card = RectF(side + dp(3f), top, w - side - dp(3f), top + h)

                s.rowRects.add(card)

                if (visible && ac != null) {
                    sGlass(c, card, dp(28f), 0x34)

                    val tile = dp(64f)
                    val tl = card.left + dp(16f)
                    val tt = card.centerY() - tile / 2f
                    val cy = card.centerY()
                    val textX = tl + tile + dp(14f)
                    val sym = if (ac.kind == 0) "timer" else "calendar.badge.plus"

                    sTmp.set(tl, tt, tl + tile, tt + tile)
                    sFill.color = if (ac.kind == 0) 0xFFFF9F0A.toInt() else 0xFFFF3B30.toInt()

                    c.drawRoundRect(sTmp, tile * 0.225f, tile * 0.225f, sFill)

                    SfSymbols.drawFit(c, sym, tl + tile / 2f, cy, tile * 0.52f, Color.WHITE, 255)

                    // Símbolo a la derecha, como el de "Set Timer" en iOS
                    val gx = card.right - dp(40f)

                    SfSymbols.drawFit(c, sym, gx, cy, dp(30f), Color.WHITE, 215)

                    val maxW = gx - dp(26f) - textX

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(19f)
                    sRowText.alpha = 255

                    val hasSub = ac.sub.isNotEmpty()

                    sText(
                        c,
                        fitSearchText(ac.title, sRowText, maxW),
                        textX,
                        if (hasSub) cy - dp(12f) else cy,
                        sRowText
                    )

                    if (hasSub) {
                        sSub.typeface = SfFont.regular()
                        sSub.textSize = dp(15f)
                        sSub.alpha = 175

                        sText(c, fitSearchText(ac.sub, sSub, maxW), textX, cy + dp(13f), sSub)
                    }
                }
            }

            SK_TOP_EVENT -> {
                val ev = item.ref as? SEvent
                val card = RectF(side + dp(3f), top, w - side - dp(3f), top + h)

                s.rowRects.add(card)

                if (visible && ev != null) {
                    sGlass(c, card, dp(28f), 0x34)

                    val tile = dp(64f)
                    val tl = card.left + dp(16f)
                    val tt = card.centerY() - tile / 2f
                    val cy = card.centerY()
                    val textX = tl + tile + dp(14f)
                    val maxW = card.right - dp(16f) - textX

                    drawEventTile(c, tl, tt, tile, ev)

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(19f)
                    sRowText.alpha = 255

                    sText(c, fitSearchText(ev.title, sRowText, maxW), textX, cy - dp(12f), sRowText)

                    sSub.typeface = SfFont.regular()
                    sSub.textSize = dp(15f)
                    sSub.alpha = 175

                    sText(c, fitSearchText(searchEventWhen(ev), sSub, maxW), textX, cy + dp(13f), sSub)
                }
            }

            SK_TOP_PLAYER -> {
                val pl = item.ref as? SPlayer
                val card = RectF(side + dp(3f), top, w - side - dp(3f), top + h)

                s.rowRects.add(card)

                if (visible && pl != null) {
                    val rad = dp(34f)

                    // Liquid Glass como el resto de tarjetas (antes: fondo sólido)
                    sGlass(c, card, rad, 0x34)

                    val d = dp(70f)
                    val acx = card.left + dp(20f) + d / 2f
                    val cy = card.centerY()

                    // Foto redonda (fondo gris mientras carga)
                    sFill.color = 0xFF4A4A4C.toInt()

                    c.drawCircle(acx, cy, d / 2f, sFill)

                    val hb = SportsImg.get(pl.images) { post { invalidate() } }

                    if (hb != null && !hb.isRecycled) {
                        val sd0 = min(hb.width, hb.height)
                        val sx = (hb.width - sd0) / 2
                        val sy = ((hb.height - sd0) * 0.1f).toInt()

                        sImgSrc.set(sx, sy, sx + sd0, sy + sd0)
                        sImgDst.set(acx - d / 2f, cy - d / 2f, acx + d / 2f, cy + d / 2f)

                        sClip.reset()
                        sClip.addCircle(acx, cy, d / 2f, Path.Direction.CW)

                        val svP = c.save()

                        c.clipPath(sClip)
                        c.drawBitmap(hb, sImgSrc, sImgDst, sBmpPaint)
                        c.restoreToCount(svP)
                    }

                    val textX = acx + d / 2f + dp(16f)
                    val maxW = card.right - dp(20f) - textX

                    val parts = ArrayList<String>()

                    if (pl.jersey.isNotEmpty()) parts.add("#" + pl.jersey)
                    if (pl.position.isNotEmpty()) parts.add(pl.position)
                    if (pl.team.isNotEmpty()) parts.add(pl.team)

                    val sub = parts.joinToString(" \u00B7 ")

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(20f)
                    sRowText.alpha = 255

                    sSub.typeface = SfFont.regular()
                    sSub.textSize = dp(17f)
                    sSub.alpha = 160

                    // Subtítulo en hasta 2 líneas
                    val lines = ArrayList<String>()
                    var cur = ""

                    for (wd in sub.split(" ")) {
                        val t = if (cur.isEmpty()) wd else cur + " " + wd

                        if (sSub.measureText(t) <= maxW || cur.isEmpty()) {
                            cur = t
                        } else {
                            lines.add(cur)
                            cur = wd
                        }
                    }

                    if (cur.isNotEmpty()) lines.add(cur)

                    val shown = ArrayList<String>()

                    for (i in 0 until min(2, lines.size)) {
                        shown.add(
                            if (i == 1 && lines.size > 2) {
                                fitSearchText(lines[1] + " \u2026", sSub, maxW)
                            } else {
                                fitSearchText(lines[i], sSub, maxW)
                            }
                        )
                    }

                    val lh = dp(22f)
                    val blockH = dp(27f) + shown.size * lh
                    val y0 = cy - blockH / 2f

                    sText(c, fitSearchText(pl.name, sRowText, maxW), textX, y0 + dp(13f), sRowText)

                    for (i in shown.indices) {
                        sText(c, shown[i], textX, y0 + dp(27f) + lh * i + lh / 2f, sSub)
                    }
                }
            }

            SK_TOP_CONTACT -> {
                val ct = item.ref as? SContact
                val card = RectF(side + dp(3f), top, w - side - dp(3f), top + h)

                s.rowRects.add(card)

                if (visible && ct != null) {
                    sGlass(c, card, dp(28f), 0x34)

                    val d = dp(64f)
                    val acx = card.left + dp(16f) + d / 2f
                    val cy = card.centerY()
                    val ph = ct.phone

                    drawAvatar(c, acx, cy, d, ct)

                    val textX = acx + d / 2f + dp(14f)
                    val btn = dp(44f)
                    val gap = dp(10f)
                    val right = card.right - dp(14f)
                    val textMax =
                        (if (ph != null) right - btn * 2f - gap * 2f else right) - textX

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(19f)
                    sRowText.alpha = 255

                    sText(
                        c,
                        fitSearchText(ct.name, sRowText, textMax),
                        textX,
                        if (ph != null) cy - dp(12f) else cy,
                        sRowText
                    )

                    if (ph != null) {
                        sSub.typeface = SfFont.regular()
                        sSub.textSize = dp(15f)
                        sSub.alpha = 175

                        sText(c, fitSearchText(ph, sSub, textMax), textX, cy + dp(13f), sSub)

                        val callL = right - btn
                        val msgL = callL - gap - btn

                        s.btnMsg.set(msgL, cy - btn / 2f, msgL + btn, cy + btn / 2f)
                        s.btnCall.set(callL, cy - btn / 2f, callL + btn, cy + btn / 2f)

                        sFill.color = 0x40FFFFFF

                        c.drawCircle(s.btnMsg.centerX(), cy, btn / 2f, sFill)
                        c.drawCircle(s.btnCall.centerX(), cy, btn / 2f, sFill)

                        SfSymbols.drawFit(
                            c, "message.fill",
                            s.btnMsg.centerX(), cy, dp(20f), Color.WHITE, 235
                        )

                        SfSymbols.drawFit(
                            c, "phone.fill",
                            s.btnCall.centerX(), cy, dp(20f), Color.WHITE, 235
                        )
                    }
                }
            }

            SK_CONTACT -> {
                s.rowRects.add(row)

                val ct = item.ref as? SContact

                if (visible && ct != null) {
                    val d = dp(46f)
                    val cy = top + h / 2f
                    val ph = ct.phone
                    val textX = side + d + dp(14f)
                    val maxW = w - textX - side

                    drawAvatar(c, side + d / 2f, cy, d, ct)

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(17f)
                    sRowText.alpha = 255

                    sText(
                        c,
                        fitSearchText(ct.name, sRowText, maxW),
                        textX,
                        if (ph != null) cy - dp(9f) else cy,
                        sRowText
                    )

                    if (ph != null) {
                        sSub.typeface = SfFont.regular()
                        sSub.textSize = dp(14f)
                        sSub.alpha = 165

                        sText(c, fitSearchText(ph, sSub, maxW), textX, cy + dp(12f), sSub)
                    }

                    if (i + 1 < n && items[i + 1].kind != SK_HEADER) {
                        c.drawRect(textX, top + h - dp(1f), w - side, top + h, sLine)
                    }
                }
            }

            SK_EVENT -> {
                s.rowRects.add(row)

                val ev = item.ref as? SEvent

                if (visible && ev != null) {
                    val tile = dp(46f)
                    val tt = top + (h - tile) / 2f
                    val cy = top + h / 2f
                    val textX = side + tile + dp(14f)
                    val maxW = w - textX - side

                    sTmp.set(side, tt, side + tile, tt + tile)
                    sFill.color = Color.WHITE

                    c.drawRoundRect(sTmp, dp(10f), dp(10f), sFill)

                    val cal = Calendar.getInstance(
                        if (ev.allDay) TimeZone.getTimeZone("UTC") else TimeZone.getDefault()
                    )

                    cal.timeInMillis = ev.begin

                    val month = cal.getDisplayName(
                        Calendar.MONTH, Calendar.SHORT, Locale.getDefault()
                    ) ?: ""

                    sTile.typeface = SfFont.bold()
                    sTile.textSize = dp(10.5f)
                    sTile.color = 0xFFFF3B30.toInt()

                    sText(c, month, side + tile / 2f, tt + dp(12f), sTile)

                    sTile.textSize = dp(19f)
                    sTile.color = 0xFF1C1C1E.toInt()

                    sText(
                        c,
                        cal.get(Calendar.DAY_OF_MONTH).toString(),
                        side + tile / 2f,
                        tt + dp(31f),
                        sTile
                    )

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(17f)
                    sRowText.alpha = 255

                    sText(c, fitSearchText(ev.title, sRowText, maxW), textX, cy - dp(10f), sRowText)

                    sSub.typeface = SfFont.regular()
                    sSub.textSize = dp(14f)
                    sSub.alpha = 165

                    sText(c, fitSearchText(searchEventWhen(ev), sSub, maxW), textX, cy + dp(12f), sSub)

                    if (i + 1 < n && items[i + 1].kind != SK_HEADER) {
                        c.drawRect(textX, top + h - dp(1f), w - side, top + h, sLine)
                    }
                }
            }

            SK_SETTING -> {
                s.rowRects.add(row)

                val st = item.ref as? SSetting
                val icon = dp(46f)
                val iconTop = top + (h - icon) / 2f
                val textX = side + icon + dp(14f)

                iconRect.set(side, iconTop, side + icon, iconTop + icon)

                if (visible && st != null) {
                    sTmp.set(side, iconTop, side + icon, iconTop + icon)
                    sFill.color = st.color

                    c.drawRoundRect(sTmp, icon * 0.225f, icon * 0.225f, sFill)

                    SfSymbols.drawFit(
                        c,
                        st.sym,
                        side + icon / 2f,
                        iconTop + icon / 2f,
                        icon * 0.52f,
                        Color.WHITE,
                        255
                    )

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(17f)
                    sRowText.alpha = 255

                    sText(
                        c,
                        fitSearchText(st.title, sRowText, w - textX - side),
                        textX,
                        top + h / 2f,
                        sRowText
                    )

                    if (i + 1 < n && items[i + 1].kind != SK_HEADER) {
                        c.drawRect(
                            textX, top + h - dp(1f),
                            w - side, top + h, sLine
                        )
                    }
                }
            }

            SK_KNOW -> {
                s.rowRects.add(row)

                val k = item.ref as? SKnow
                val tile = dp(64f)
                val tileTop = top + (h - tile) / 2f
                val textX = side + tile + dp(14f)
                val maxW = w - textX - side

                iconRect.set(side, tileTop, side + tile, tileTop + tile)

                if (visible && k != null) {
                    // Sin imagen: placa gris con la inicial
                    sTmp.set(side, tileTop, side + tile, tileTop + tile)
                    sFill.color = 0x55FFFFFF

                    c.drawRoundRect(sTmp, tile * 0.225f, tile * 0.225f, sFill)

                    val kimg = if (k.image.isEmpty()) null
                        else SportsImg.get(listOf(k.image)) { post { invalidate() } }

                    if (kimg != null && !kimg.isRecycled) {
                        // Foto de Wikipedia, recortada al cuadrado (más del lado de arriba: rostros)
                        val sd0 = min(kimg.width, kimg.height)
                        val sx = (kimg.width - sd0) / 2
                        val sy = ((kimg.height - sd0) * 0.2f).toInt()

                        sImgSrc.set(sx, sy, sx + sd0, sy + sd0)
                        sImgDst.set(side, tileTop, side + tile, tileTop + tile)

                        sClip.reset()
                        sClip.addRoundRect(sImgDst, tile * 0.225f, tile * 0.225f, Path.Direction.CW)

                        // Fondo claro por si la imagen tiene transparencia (logos)
                        sFill.color = 0xFFF2F2F7.toInt()

                        c.drawRoundRect(sImgDst, tile * 0.225f, tile * 0.225f, sFill)

                        val svK = c.save()

                        c.clipPath(sClip)
                        c.drawBitmap(kimg, sImgSrc, sImgDst, sBmpPaint)
                        c.restoreToCount(svK)
                    } else {
                        sTile.typeface = SfFont.bold()
                        sTile.textSize = tile * 0.46f
                        sTile.color = Color.WHITE
                        sTile.alpha = 235

                        sText(
                            c,
                            k.title.take(1).uppercase(),
                            side + tile / 2f,
                            tileTop + tile / 2f,
                            sTile
                        )
                    }

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(17f)
                    sRowText.alpha = 255

                    sText(c, fitSearchText(k.title, sRowText, maxW), textX, top + dp(22f), sRowText)

                    sSub.typeface = SfFont.regular()
                    sSub.textSize = dp(15f)
                    sSub.alpha = 220

                    val lines = sWrap(k.desc, sSub, maxW)

                    for (ln in 0 until min(2, lines.size)) {
                        val txt = if (ln == 1 && lines.size > 2) {
                            fitSearchText(lines.subList(1, lines.size).joinToString(" "), sSub, maxW)
                        } else {
                            fitSearchText(lines[ln], sSub, maxW)
                        }

                        sText(c, txt, textX, top + dp(44f) + ln * dp(19f), sSub)
                    }

                    sSub.textSize = dp(13f)
                    sSub.alpha = 140

                    val srcName = k.src.ifEmpty { "Gemini" }
                    val src = if (k.kind.isNotEmpty()) k.kind + " \u00B7 " + srcName else srcName

                    sText(c, fitSearchText(src, sSub, maxW), textX, top + dp(84f), sSub)

                    if (i + 1 < n && items[i + 1].kind != SK_HEADER) {
                        c.drawRect(
                            textX, top + h - dp(1f),
                            w - side, top + h, sLine
                        )
                    }
                }
            }

            SK_DICT -> {
                val card = RectF(side + dp(3f), top, w - side - dp(3f), top + h)

                s.rowRects.add(card)

                val d = item.ref as? SDict

                if (visible && d != null) {
                    sGlass(c, card, dp(28f), 0x34)

                    val padX = card.left + dp(18f)
                    val maxW = card.width() - dp(36f)

                    // Palabra | pronunciación | categoría
                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(19f)
                    sRowText.alpha = 255

                    val wordTxt = fitSearchText(d.word, sRowText, maxW)

                    sText(c, wordTxt, padX, card.top + dp(38f), sRowText)

                    val meta = listOf(d.phonetic, d.pos)
                        .filter { it.isNotEmpty() }
                        .joinToString("  |  ")

                    if (meta.isNotEmpty()) {
                        val x0 = padX + sRowText.measureText(wordTxt) + dp(8f)

                        sSub.typeface = android.graphics.Typeface.DEFAULT
                        sSub.textSize = dp(18f)
                        sSub.alpha = 215

                        sText(
                            c,
                            fitSearchText("|  " + meta, sSub, card.right - dp(18f) - x0),
                            x0,
                            card.top + dp(38f),
                            sSub
                        )
                    }

                    // Definiciones numeradas
                    val lines = searchDictLines(d, maxW)

                    sSub.typeface = SfFont.regular()
                    sSub.textSize = dp(17f)
                    sSub.alpha = 235

                    for (ln in lines.indices) {
                        sText(c, lines[ln], padX, card.top + dp(68f) + ln * dp(22f), sSub)
                    }

                    // Fuente
                    sSub.textSize = dp(15f)
                    sSub.alpha = 130

                    sText(
                        c,
                        d.src,
                        padX,
                        card.top + dp(68f) + (lines.size - 1) * dp(22f) + dp(32f),
                        sSub
                    )
                }
            }

            SK_MORE_RESULTS -> {
                val pill = RectF(side, top + dp(16f), w - side, top + dp(16f) + dp(56f))

                s.rowRects.add(pill)

                if (visible) {
                    sFill.shader = null
                    sFill.color = 0x38FFFFFF

                    c.drawRoundRect(pill, pill.height() / 2f, pill.height() / 2f, sFill)

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(19f)
                    sRowText.alpha = 255

                    val label = "Show More Results"

                    sText(
                        c, label,
                        pill.centerX() - sRowText.measureText(label) / 2f,
                        pill.centerY(),
                        sRowText
                    )
                }
            }

            SK_RELATED -> {
                s.rowRects.add(row)

                val cy = top + h / 2f
                val textX = dp(58f)

                if (visible) {
                    SfSymbols.drawFit(
                        c, "magnifyingglass", side + dp(13f), cy, dp(24f), Color.WHITE, 205
                    )

                    sRowText.typeface = SfFont.regular()
                    sRowText.textSize = dp(18f)
                    sRowText.alpha = 255

                    sText(
                        c,
                        fitSearchText(item.text, sRowText, w - textX - dp(52f)),
                        textX,
                        cy,
                        sRowText
                    )

                    SfSymbols.drawFit(
                        c, "arrow.up.right", w - side - dp(10f), cy, dp(17f), Color.WHITE, 210
                    )

                    if (i + 1 < n && items[i + 1].kind != SK_HEADER) {
                        c.drawRect(textX, top + h - dp(1f), w - side, top + h, sLine)
                    }
                }
            }

            SK_SECTION_MORE -> {
                val hgap = if (i == 0) 0f else dp(16f)

                s.rowRects.add(
                    RectF(w - side - dp(130f), top + hgap, w, top + hgap + dp(36f))
                )

                if (visible) {
                    sTitle.typeface = SfFont.bold()
                    sTitle.textSize = dp(17f)
                    sTitle.alpha = 175
                    sTitle.textAlign = Paint.Align.LEFT

                    sText(c, item.text, side, top + hgap + dp(18f), sTitle)

                    val ty = top + hgap + dp(18f)

                    sAction.typeface = SfFont.bold()
                    sAction.textSize = dp(17f)
                    sAction.alpha = 235

                    sText(
                        c,
                        if (item.ref == true) "Show Less" else "Show More",
                        w - side,
                        ty,
                        sAction
                    )

                    val ly = top + hgap + dp(36f) - dp(1f)

                    c.drawRect(side, ly, w - side, ly + dp(1f), sLine)
                }
            }

            SK_IMAGES -> {
                s.rowRects.add(RectF())

                @Suppress("UNCHECKED_CAST")
                val imgs = item.ref as? List<SImage> ?: emptyList()

                val tile = w * 0.187f
                val gapI = w * 0.02f
                val cols = (imgs.size + 1) / 2
                val contentW = cols * (tile + gapI) - gapI + side * 2f

                s.imgMax = max(0f, contentW - w)
                s.imgScroll = s.imgScroll.coerceIn(0f, s.imgMax)

                s.imgRect.set(0f, top, w, top + h - dp(20f))

                if (visible) {
                    val rad = tile * 0.16f

                    for (idx in imgs.indices) {
                        val row2 = idx / cols
                        val col = idx % cols

                        val x0 = side + col * (tile + gapI) - s.imgScroll
                        val y0 = top + dp(4f) + row2 * (tile + gapI)

                        if (x0 + tile < 0f || x0 > w) continue

                        sImgDst.set(x0, y0, x0 + tile, y0 + tile)

                        sClip.reset()
                        sClip.addRoundRect(sImgDst, rad, rad, Path.Direction.CW)

                        val sv = c.save()

                        c.clipPath(sClip)

                        val bmp = imgs[idx].bmp

                        if (bmp != null && !bmp.isRecycled) {
                            // Recorte centrado y cuadrado
                            val side0 = min(bmp.width, bmp.height)
                            val sx = (bmp.width - side0) / 2
                            val sy = (bmp.height - side0) / 2

                            sImgSrc.set(sx, sy, sx + side0, sy + side0)

                            c.drawBitmap(bmp, sImgSrc, sImgDst, sBmpPaint)
                        } else {
                            sFill.color = 0x26FFFFFF

                            c.drawRect(sImgDst, sFill)
                        }

                        c.restoreToCount(sv)
                    }
                }
            }

            SK_SITE -> {
                s.rowRects.add(row)

                val st = item.ref as? SSite
                val tile = dp(64f)
                val tileTop = top + dp(18f)
                val textX = side + tile + dp(16f)
                val maxW = w - textX - side

                iconRect.set(side, tileTop, side + tile, tileTop + tile)

                if (visible && st != null) {
                    // Placa clara con el icono del sitio
                    sTmp.set(side, tileTop, side + tile, tileTop + tile)
                    sFill.color = 0xFFF2F2F7.toInt()

                    c.drawRoundRect(sTmp, dp(14f), dp(14f), sFill)

                    val ic = WebData.iconFor(st)
                    val th = st.thumb

                    if (th != null && !th.isRecycled) {
                        // Imagen de la página, recortada al cuadrado
                        val sd0 = min(th.width, th.height)
                        val sx = (th.width - sd0) / 2
                        val sy = (th.height - sd0) / 2

                        sImgSrc.set(sx, sy, sx + sd0, sy + sd0)
                        sImgDst.set(side, tileTop, side + tile, tileTop + tile)

                        sClip.reset()
                        sClip.addRoundRect(sImgDst, dp(14f), dp(14f), Path.Direction.CW)

                        val svT = c.save()

                        c.clipPath(sClip)
                        c.drawBitmap(th, sImgSrc, sImgDst, sBmpPaint)
                        c.restoreToCount(svT)
                    } else if (ic != null && !ic.isRecycled) {
                        val isz = dp(36f)
                        val cx = side + tile / 2f
                        val cy = tileTop + tile / 2f

                        sDst.set(cx - isz / 2f, cy - isz / 2f, cx + isz / 2f, cy + isz / 2f)

                        c.drawBitmap(ic, null, sDst, sBmpPaint)
                    } else {
                        SfSymbols.drawFit(
                            c, "globe", side + tile / 2f, tileTop + tile / 2f,
                            dp(30f), 0xFF8E8E93.toInt(), 255
                        )
                    }

                    // Insignia de Safari en la esquina
                    drawSafariIcon(c, side + tile - dp(18f), tileTop + tile - dp(6f), dp(24f))

                    // Título (hasta 2 líneas)
                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(17f)
                    sRowText.alpha = 255

                    val tl = sWrap(st.title, sRowText, maxW)
                    val titleLines = min(2, tl.size)

                    for (ln in 0 until titleLines) {
                        val txt = if (ln == 1 && tl.size > 2) {
                            fitSearchText(tl.subList(1, tl.size).joinToString(" "), sRowText, maxW)
                        } else {
                            fitSearchText(tl[ln], sRowText, maxW)
                        }

                        sText(c, txt, textX, top + dp(26f) + ln * dp(23f), sRowText)
                    }

                    sSub.typeface = SfFont.regular()
                    sSub.textSize = dp(16f)

                    var y = top + dp(26f) + titleLines * dp(23f) + dp(2f)

                    if (titleLines == 1 && st.snippet.isNotEmpty()) {
                        sSub.alpha = 215

                        sText(c, fitSearchText(st.snippet, sSub, maxW), textX, y, sSub)

                        y += dp(23f)
                    }

                    sSub.alpha = 150

                    sText(c, fitSearchText(st.host + st.path, sSub, maxW), textX, y, sSub)

                    if (i + 1 < n && items[i + 1].kind != SK_HEADER &&
                        items[i + 1].kind != SK_SECTION_MORE
                    ) {
                        c.drawRect(textX, top + h - dp(1f), w - side, top + h, sLine)
                    }
                }
            }

            SK_WEATHER -> {
                val wx = item.ref as? SWeather
                val card = RectF(side + dp(3f), top, w - side - dp(3f), top + h)

                s.rowRects.add(card)

                if (visible && wx != null) {
                    // Fondo azul de día, azul noche de noche
                    val c1 = if (wx.night) 0xFF0D1B3A.toInt() else 0xFF1259A8.toInt()
                    val c2 = if (wx.night) 0xFF2B4373.toInt() else 0xFF5B9BD9.toInt()

                    sWxPaint.shader = LinearGradient(
                        0f, card.top, 0f, card.bottom, c1, c2, Shader.TileMode.CLAMP
                    )

                    c.drawRoundRect(card, dp(28f), dp(28f), sWxPaint)

                    val cy = card.top + dp(46f)
                    val symCol = when {
                        wx.sym.startsWith("sun") -> 0xFFFFD60A.toInt()
                        wx.sym.startsWith("moon") -> 0xFFFFE9A8.toInt()
                        else -> Color.WHITE
                    }

                    SfSymbols.drawFit(
                        c, wx.sym, card.left + dp(52f), cy, dp(46f), symCol, 255
                    )

                    val textX = card.left + dp(104f)
                    val maxW = card.right - dp(108f) - textX

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(17f)
                    sRowText.alpha = 255

                    sText(c, fitSearchText(wx.place, sRowText, maxW), textX, cy - dp(11f), sRowText)

                    sSub.typeface = SfFont.regular()
                    sSub.textSize = dp(15f)
                    sSub.alpha = 215

                    sText(c, wx.text, textX, cy + dp(11f), sSub)

                    // Temperatura a la derecha
                    sAction.typeface = SfFont.regular()
                    sAction.textSize = dp(28f)
                    sAction.alpha = 255

                    sText(c, wx.temp.toString() + "°", card.right - dp(18f), cy - dp(10f), sAction)

                    sAction.textSize = dp(13.5f)
                    sAction.alpha = 235

                    sText(
                        c,
                        "H:" + wx.high + "° L:" + wx.low + "°",
                        card.right - dp(18f),
                        cy + dp(14f),
                        sAction
                    )

                    // Atribución de Open-Meteo
                    sSub.textSize = dp(12f)
                    sSub.alpha = 150

                    sText(
                        c,
                        "Weather data by Open-Meteo.com",
                        card.left + dp(20f),
                        card.bottom - dp(15f),
                        sSub
                    )
                }
            }

            SK_TOP_PLAY -> {
                val hit = item.ref as? PlayHit
                val card = RectF(side + dp(3f), top, w - side - dp(3f), top + h)

                s.rowRects.add(card)

                if (visible && hit != null) {
                    sGlass(c, card, dp(28f), 0x34)

                    val icon = dp(64f)
                    val il = card.left + dp(16f)
                    val itop = card.centerY() - icon / 2f

                    sTmp.set(il, itop, il + icon, itop + icon)

                    val bmp = hit.icon

                    if (bmp != null && !bmp.isRecycled) {
                        sClip.reset()
                        sClip.addRoundRect(
                            sTmp, icon * 0.225f, icon * 0.225f, Path.Direction.CW
                        )

                        val sv = c.save()

                        c.clipPath(sClip)
                        c.drawBitmap(bmp, null, sTmp, sBmpPaint)
                        c.restoreToCount(sv)
                    } else {
                        sFill.color = 0x40FFFFFF

                        c.drawRoundRect(sTmp, icon * 0.225f, icon * 0.225f, sFill)
                    }

                    // Botón "View"
                    val pw = dp(76f)
                    val ph = dp(32f)

                    sDst.set(
                        card.right - dp(16f) - pw, card.centerY() - ph / 2f,
                        card.right - dp(16f), card.centerY() + ph / 2f
                    )
                    sFill.color = 0x48FFFFFF

                    c.drawRoundRect(sDst, ph / 2f, ph / 2f, sFill)

                    sLabel.typeface = SfFont.bold()
                    sLabel.textSize = dp(17f)
                    sLabel.alpha = 255

                    sText(c, "View", sDst.centerX(), sDst.centerY(), sLabel)

                    val textX = il + icon + dp(16f)
                    val maxW = sDst.left - dp(12f) - textX

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(18f)
                    sRowText.alpha = 255

                    sText(
                        c,
                        fitSearchText(hit.title, sRowText, maxW),
                        textX,
                        card.centerY() - dp(22f),
                        sRowText
                    )

                    sSub.typeface = SfFont.regular()
                    sSub.textSize = dp(17f)
                    sSub.alpha = 190

                    sText(
                        c,
                        fitSearchText(hit.category.ifEmpty { searchStoreName() }, sSub, maxW),
                        textX,
                        card.centerY(),
                        sSub
                    )

                    // Estrellas y número de valoraciones
                    if (hit.rating > 0.0) {
                        val n5 = Math.round(hit.rating).toInt().coerceIn(0, 5)
                        val stars = "\u2605".repeat(n5) + "\u2606".repeat(5 - n5)
                        val cnt = if (hit.ratingCount > 0) {
                            " " + searchCompactCount(hit.ratingCount)
                        } else {
                            ""
                        }

                        sSub.typeface = android.graphics.Typeface.DEFAULT
                        sSub.textSize = dp(16f)
                        sSub.alpha = 225

                        sText(
                            c,
                            fitSearchText(stars + cnt, sSub, maxW),
                            textX,
                            card.centerY() + dp(22f),
                            sSub
                        )
                    }
                }
            }

            SK_PLACE -> {
                s.rowRects.add(row)

                val pl = item.ref as? SPlace
                val icon = dp(46f)
                val iconTop = top + dp(10f)
                val textX = side + icon + dp(14f)

                iconRect.set(side, iconTop, side + icon, iconTop + icon)

                if (visible && pl != null) {
                    if (searchVisible(MAPS_PKG)) {
                        drawSlotNoBadge(c, MAPS_PKG, side, iconTop, icon, false)
                    } else {
                        sTmp.set(side, iconTop, side + icon, iconTop + icon)
                        sFill.color = 0xFF30D158.toInt()

                        c.drawRoundRect(sTmp, icon * 0.225f, icon * 0.225f, sFill)

                        SfSymbols.drawFit(
                            c,
                            "mappin.circle.fill",
                            side + icon / 2f,
                            iconTop + icon / 2f,
                            icon * 0.55f,
                            Color.WHITE,
                            255
                        )
                    }

                    val maxW = w - textX - side

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(17f)
                    sRowText.alpha = 255

                    sText(c, fitSearchText(pl.name, sRowText, maxW), textX, top + dp(24f), sRowText)

                    val meta = listOf(pl.kind, placeDistText(pl.meters))
                        .filter { it.isNotEmpty() }
                        .joinToString(" \u00B7 ")

                    sSub.typeface = SfFont.regular()
                    sSub.textSize = dp(15f)
                    sSub.alpha = 175

                    sText(c, fitSearchText(meta, sSub, maxW), textX, top + dp(47f), sSub)

                    // Botones Go y Call
                    val by = top + dp(62f)
                    val bh = dp(34f)
                    val idx = s.places.indexOf(pl)
                    var bx = textX

                    for (btn in 0..1) {
                        if (btn == 1 && pl.phone.isEmpty()) break

                        val label = if (btn == 0) "Go" else "Call"
                        val sym = if (btn == 0) "car.fill" else "phone.fill"

                        sRowText.typeface = SfFont.bold()
                        sRowText.textSize = dp(16f)

                        val tw = sRowText.measureText(label)
                        val pw = dp(14f) + dp(20f) + dp(8f) + tw + dp(16f)

                        sDst.set(bx, by, bx + pw, by + bh)
                        sFill.color = 0x38FFFFFF

                        c.drawRoundRect(sDst, bh / 2f, bh / 2f, sFill)

                        SfSymbols.drawFit(
                            c, sym, bx + dp(24f), by + bh / 2f, dp(18f), Color.WHITE, 255
                        )

                        sRowText.alpha = 255

                        sText(c, label, bx + dp(42f), by + bh / 2f, sRowText)

                        s.placeBtns.add(RectF(sDst))
                        s.placeBtnCodes.add(idx * 2 + btn)

                        bx += pw + dp(10f)
                    }

                    if (i + 1 < n && items[i + 1].kind != SK_HEADER) {
                        c.drawRect(
                            textX, top + h - dp(1f),
                            w - side, top + h, sLine
                        )
                    }
                }
            }

            SK_PLAY -> {
                s.rowRects.add(row)

                val hit = item.ref as? PlayHit
                val icon = dp(46f)
                val iconTop = top + (h - icon) / 2f
                val textX = side + icon + dp(14f)
                val pw = dp(62f)
                val ph = dp(30f)

                iconRect.set(side, iconTop, side + icon, iconTop + icon)

                if (visible && hit != null) {
                    sTmp.set(side, iconTop, side + icon, iconTop + icon)

                    val bmp = hit.icon

                    if (bmp != null && !bmp.isRecycled) {
                        sClip.reset()
                        sClip.addRoundRect(
                            sTmp, icon * 0.225f, icon * 0.225f, Path.Direction.CW
                        )

                        val sv = c.save()

                        c.clipPath(sClip)
                        c.drawBitmap(bmp, null, sTmp, sBmpPaint)
                        c.restoreToCount(sv)
                    } else {
                        sFill.color = 0x40FFFFFF

                        c.drawRoundRect(sTmp, icon * 0.225f, icon * 0.225f, sFill)
                    }

                    // Botón "Get"
                    sDst.set(
                        w - side - pw, top + h / 2f - ph / 2f,
                        w - side, top + h / 2f + ph / 2f
                    )
                    sFill.color = 0x38FFFFFF

                    c.drawRoundRect(sDst, ph / 2f, ph / 2f, sFill)

                    sLabel.typeface = SfFont.bold()
                    sLabel.textSize = dp(16f)
                    sLabel.alpha = 255

                    sText(c, "Get", sDst.centerX(), sDst.centerY(), sLabel)

                    val maxW = w - textX - side - pw - dp(12f)

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(17f)
                    sRowText.alpha = 255

                    sText(
                        c,
                        fitSearchText(hit.title, sRowText, maxW),
                        textX,
                        top + h / 2f - dp(9f),
                        sRowText
                    )

                    sSub.typeface = SfFont.regular()
                    sSub.textSize = dp(14f)
                    sSub.alpha = 160

                    sText(c, searchStoreName(), textX, top + h / 2f + dp(13f), sSub)

                    if (i + 1 < n && items[i + 1].kind != SK_HEADER) {
                        c.drawRect(
                            textX, top + h - dp(1f),
                            w - side, top + h, sLine
                        )
                    }
                }
            }

            SK_INAPP -> {
                s.rowRects.add(row)

                val icon = dp(28f)
                val iconTop = top + (h - icon) / 2f
                val textX = side + icon + dp(15f)

                iconRect.set(side, iconTop, side + icon, iconTop + icon)

                if (visible) {
                    val pkg = item.pkg ?: ""

                    drawSlotNoBadge(c, pkg, side, iconTop, icon, false)

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(17f)
                    sRowText.alpha = 255

                    sText(
                        c,
                        fitSearchText(
                            "Search " + appName(pkg),
                            sRowText,
                            w - textX - side
                        ),
                        textX,
                        top + h / 2f,
                        sRowText
                    )

                    if (i + 1 < n && items[i + 1].kind != SK_HEADER) {
                        c.drawRect(
                            textX, top + h - dp(1f),
                            w - side, top + h, sLine
                        )
                    }
                }
            }

            SK_APP -> {
                s.rowRects.add(row)

                val icon = dp(46f)
                val iconTop = top + (h - icon) / 2f
                val textX = side + icon + dp(14f)

                iconRect.set(side, iconTop, side + icon, iconTop + icon)

                if (visible) {
                    val pkg = item.pkg ?: ""

                    drawSlotNoBadge(c, pkg, side, iconTop, icon, false)

                    sRowText.typeface = SfFont.bold()
                    sRowText.textSize = dp(17f)
                    sRowText.alpha = 255

                    sText(
                        c,
                        fitSearchText(
                            appName(pkg),
                            sRowText,
                            w - textX - side
                        ),
                        textX,
                        top + h / 2f,
                        sRowText
                    )

                    if (i + 1 < n && items[i + 1].kind != SK_HEADER) {
                        c.drawRect(
                            textX, top + h - dp(1f),
                            w - side, top + h, sLine
                        )
                    }
                }
            }

            else -> s.rowRects.add(RectF())
        }

        s.iconRects.add(iconRect)
    }

    // Fundido arriba (bajo la barra de estado) y abajo (hacia el campo)
    val topEnd = topInset + dp(12f)

    if (topEnd > 1f) {
        sMask.shader = LinearGradient(
            0f, 0f, 0f, topEnd,
            intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt(), 0x00000000),
            floatArrayOf(0f, (topInset * 0.55f / topEnd).coerceIn(0f, 0.9f), 1f),
            Shader.TileMode.CLAMP
        )

        c.drawRect(0f, 0f, w, topEnd, sMask)
    }

    val botStart = s.fieldRect.top - dp(16f)

    sMask.shader = LinearGradient(
        0f, botStart, 0f, s.fieldRect.top + dp(10f),
        0x00000000, 0xFF000000.toInt(),
        Shader.TileMode.CLAMP
    )

    c.drawRect(0f, botStart, w, drawBottom, sMask)

    sMask.shader = null

    c.restoreToCount(save)
}

// Icono de Safari (brújula) para las sugerencias de la web, como en iOS
private fun HomeView.drawSafariIcon(c: Canvas, left: Float, cy: Float, size: Float) {
    val cx = left + size / 2f
    val r = size * 0.225f

    sTmp.set(left, cy - size / 2f, left + size, cy + size / 2f)

    sFill.shader = null
    sFill.color = 0xFFF4F4F8.toInt()

    c.drawRoundRect(sTmp, r, r, sFill)

    val rad = size * 0.405f

    sFill.shader = LinearGradient(
        0f, cy - rad, 0f, cy + rad,
        0xFF2EC0FF.toInt(), 0xFF0A62F2.toInt(),
        Shader.TileMode.CLAMP
    )

    c.drawCircle(cx, cy, rad, sFill)

    sFill.shader = null

    // Aguja a 45°: mitad roja hacia arriba a la derecha, mitad blanca opuesta
    val sv = c.save()

    c.rotate(45f, cx, cy)

    val half = rad * 0.8f
    val wd = rad * 0.2f

    sNeedle.reset()
    sNeedle.moveTo(cx, cy - half)
    sNeedle.lineTo(cx + wd, cy)
    sNeedle.lineTo(cx - wd, cy)
    sNeedle.close()

    sFill.color = 0xFFFF3B30.toInt()

    c.drawPath(sNeedle, sFill)

    sNeedle.reset()
    sNeedle.moveTo(cx, cy + half)
    sNeedle.lineTo(cx + wd, cy)
    sNeedle.lineTo(cx - wd, cy)
    sNeedle.close()

    sFill.color = 0xFFF2F2F7.toInt()

    c.drawPath(sNeedle, sFill)

    c.restoreToCount(sv)

    sFill.color = 0xFF0A62F2.toInt()

    c.drawCircle(cx, cy, size * 0.035f, sFill)
}

private fun HomeView.drawSearchField(c: Canvas) {
    val s = search
    val r = s.fieldRect

    if (!drawSearchSceneGlass(c, r, r.height() / 2f)) {
        sGlass(c, r, r.height() / 2f, 0x3C)
    }

    val det = s.detail

    s.detailBack.setEmpty()

    if (det != null) {
        // Atrás, icono y título del partido
        s.detailBack.set(r.left, r.top, r.left + dp(56f), r.bottom)

        SfSymbols.drawFit(
            c, "chevron.left", r.left + dp(26f), r.centerY(), dp(20f), Color.WHITE, 230
        )

        sRowText.typeface = SfFont.regular()
        sRowText.textSize = dp(21f)
        sRowText.alpha = 255

        val title = det.left.name + " vs " + det.right.name
        val maxT = r.width() - dp(56f) - dp(56f) - dp(30f)
        val shown = fitSearchText(title, sRowText, maxT)
        val tw = sRowText.measureText(shown)
        val tx = r.centerX() - tw / 2f + dp(14f)

        SfSymbols.drawFit(
            c, "sportscourt.fill", tx - dp(16f), r.centerY(), dp(20f), Color.WHITE, 235
        )

        sText(c, shown, tx, r.centerY(), sRowText)
    } else {
        // Lupa
        SfSymbols.draw(
            c,
            "magnifyingglass",
            r.left + dp(22f),
            r.centerY(),
            dp(20f),
            Color.WHITE,
            205,
            0.05f
        )
    }

    // Autocompletado "— Open" tras el texto cuando hay una app coincidente
    val edit = s.edit

    if (
        edit != null &&
        det == null &&
        s.query.isNotBlank() &&
        s.items.any {
            it.kind == SK_TOP || it.kind == SK_TOP_CONTACT ||
                it.kind == SK_TOP_EVENT || it.kind == SK_TOP_SETTING || it.kind == SK_TOP_ACTION || it.kind == SK_TOP_SPORT || it.kind == SK_TOP_PLAYER ||
                it.kind == SK_WEATHER || it.kind == SK_TOP_PLAY
        }
    ) {
        val typed = edit.text?.toString() ?: s.query

        sHint.typeface = SfFont.regular()
        sHint.textSize = dp(20f)
        sHint.alpha = 105

        val topKind = s.items.firstOrNull {
            it.kind == SK_TOP || it.kind == SK_TOP_CONTACT ||
                it.kind == SK_TOP_EVENT || it.kind == SK_TOP_SETTING || it.kind == SK_TOP_ACTION || it.kind == SK_TOP_SPORT || it.kind == SK_TOP_PLAYER ||
                it.kind == SK_WEATHER || it.kind == SK_TOP_PLAY
        }?.kind

        val hint = if (topKind == SK_TOP_CONTACT) {
            "\u2014 Show More"
        } else {
            "\u2014 Open"
        }
        val hx = r.left + dp(41f) + edit.paint.measureText(typed) + dp(8f)

        if (hx + sHint.measureText(hint) < r.right - dp(52f)) {
            sText(c, hint, hx, r.centerY(), sHint)
        }
    }

    // Micrófono o, con texto, el botón de borrar
    val cx = r.right - dp(27f)

    s.micRect.setEmpty()
    s.clearRect.setEmpty()

    if (s.query.isEmpty()) {
        s.micRect.set(cx - dp(22f), r.top, cx + dp(22f), r.bottom)

        SfSymbols.drawFit(
            c,
            "mic.fill",
            cx,
            r.centerY(),
            dp(20f),
            Color.WHITE,
            190
        )
    } else {
        s.clearRect.set(cx - dp(22f), r.top, cx + dp(22f), r.bottom)

        // Círculo claro con la x oscura, como el botón de borrar de iOS
        val cy = r.centerY()
        val rad = dp(8.6f)

        sFill.shader = null
        sFill.color = Color.argb(232, 255, 255, 255)

        c.drawCircle(cx, cy, rad, sFill)

        sClearX.strokeWidth = dp(1.9f)

        val d = dp(3.1f)

        c.drawLine(cx - d, cy - d, cx + d, cy + d, sClearX)
        c.drawLine(cx - d, cy + d, cx + d, cy - d, sClearX)
    }
}

// ── Toque ──

// La pill "Search" del inicio: un toque abre la pantalla
private fun HomeView.searchPillAvailable(): Boolean =
    !editMode &&
        openFolderId == null &&
        !menu.open &&
        !widgetSheetOpen &&
        !editMenuOpen &&
        renameEdit == null &&
        mode == MODE_NONE &&
        !libOnPage() &&
        dotsMix < 0.5f &&
        abs(dockShift()) < 1f &&
        search.t <= 0.001f

internal fun HomeView.handleSearchPillTouch(e: MotionEvent): Boolean {
    val s = search

    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            s.pillOwn = false
            s.pillTap = false

            if (!searchPillAvailable()) return false

            val hit = RectF(pillRect)

            hit.inset(-dp(8f), -dp(8f))

            if (!hit.contains(e.x, e.y)) return false

            s.pillOwn = true
            s.pillTap = true
            s.pillDownX = e.x
            s.pillDownY = e.y

            return true
        }

        MotionEvent.ACTION_MOVE -> {
            if (!s.pillOwn) return false

            if (
                abs(e.x - s.pillDownX) > touchSlop * 2f ||
                abs(e.y - s.pillDownY) > touchSlop * 2f
            ) {
                s.pillTap = false
            }

            return true
        }

        MotionEvent.ACTION_UP -> {
            if (!s.pillOwn) return false

            val tap = s.pillTap

            s.pillOwn = false
            s.pillTap = false

            if (tap) openSearch()

            return true
        }

        MotionEvent.ACTION_CANCEL -> {
            if (!s.pillOwn) return false

            s.pillOwn = false
            s.pillTap = false

            return true
        }
    }

    return false
}

private fun RectF.hitExpanded(x: Float, y: Float, m: Float): Boolean =
    !isEmpty && x >= left - m && x <= right + m && y >= top - m && y <= bottom + m

internal fun HomeView.handleSearchTouch(e: MotionEvent): Boolean {
    val s = search

    // Mientras se cierra, los toques se tragan
    if (!s.open) return true

    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            s.downX = e.x
            s.downY = e.y
            s.lastY = e.y
            s.dragged = false
            s.pressKind = 0
            s.pressIdx = -1
            s.lastX = e.x
            s.imgH = false

            s.fling?.cancel()
            s.imgFling?.cancel()

            s.vt?.recycle()
            s.vt = VelocityTracker.obtain().also { it.addMovement(e) }

            val m = dp(6f)

            when {
                s.detail != null && s.clearRect.hitExpanded(e.x, e.y, 0f) -> s.pressKind = 2

                s.detail != null && s.detailBack.hitExpanded(e.x, e.y, 0f) -> s.pressKind = 12

                s.detail != null && searchDetailActAt(e.x, e.y) >= 0 -> {
                    s.pressKind = 13
                    s.pressIdx = searchDetailActAt(e.x, e.y)
                }

                s.detail != null -> {
                }

                s.clearRect.hitExpanded(e.x, e.y, 0f) -> s.pressKind = 2

                s.micRect.hitExpanded(e.x, e.y, 0f) -> s.pressKind = 3

                s.btnMsg.hitExpanded(e.x, e.y, 0f) -> s.pressKind = 7

                s.btnCall.hitExpanded(e.x, e.y, 0f) -> s.pressKind = 8

                s.fieldRect.hitExpanded(e.x, e.y, 0f) -> s.pressKind = 6

                s.query.isNotBlank() && searchShortHit(e.x, e.y) >= 0 -> {
                    s.pressKind = 9
                    s.pressIdx = searchShortHit(e.x, e.y)
                }

                s.query.isNotBlank() && s.imgRect.contains(e.x, e.y) ->
                    s.pressKind = 11

                s.query.isNotBlank() && searchPlaceHit(e.x, e.y) >= 0 -> {
                    s.pressKind = 10
                    s.pressIdx = searchPlaceHit(e.x, e.y)
                }

                s.query.isBlank() && s.toggleRect.hitExpanded(e.x, e.y, 0f) ->
                    s.pressKind = 1

                s.query.isBlank() -> {
                    for (i in s.suggestRects.indices) {
                        if (s.suggestRects[i].hitExpanded(e.x, e.y, m)) {
                            s.pressKind = 4
                            s.pressIdx = i
                            break
                        }
                    }
                }

                s.panelRect.contains(e.x, e.y) -> {
                    for (i in s.rowRects.indices) {
                        if (s.rowRects[i].contains(e.x, e.y)) {
                            s.pressKind = 5
                            s.pressIdx = i
                            break
                        }
                    }
                }
            }

            return true
        }

        MotionEvent.ACTION_MOVE -> {
            s.vt?.addMovement(e)

            if (
                !s.dragged &&
                (abs(e.y - s.downY) > touchSlop || abs(e.x - s.downX) > touchSlop)
            ) {
                s.dragged = true

                // Sobre el carrusel de imágenes decide el eje del gesto
                if (s.pressKind == 11) {
                    s.imgH = abs(e.x - s.downX) > abs(e.y - s.downY)
                }
            }

            if (s.dragged && s.query.isNotBlank()) {
                if (s.pressKind == 11 && s.imgH) {
                    val dx = e.x - s.lastX

                    s.imgScroll = (s.imgScroll - dx).coerceIn(0f, s.imgMax)

                    invalidate()
                } else {
                    val dy = e.y - s.lastY

                    s.scroll = (s.scroll - dy).coerceIn(0f, s.maxScroll)

                    invalidate()
                }
            }

            s.lastY = e.y
            s.lastX = e.x

            return true
        }

        MotionEvent.ACTION_UP -> {
            s.vt?.addMovement(e)

            val dragged = s.dragged

            if (!dragged) {
                searchTap(e)
            } else if (s.query.isNotBlank() && s.pressKind == 11 && s.imgH) {
                searchImgFling()
            } else if (s.query.isNotBlank()) {
                searchFling()
            } else if (e.y - s.downY > dp(70f)) {
                // Deslizar hacia abajo sobre las sugerencias cierra la pantalla
                closeSearch()
            }

            s.vt?.recycle()
            s.vt = null

            s.pressKind = 0
            s.pressIdx = -1

            return true
        }

        MotionEvent.ACTION_CANCEL -> {
            s.vt?.recycle()
            s.vt = null

            s.pressKind = 0
            s.pressIdx = -1

            return true
        }
    }

    return true
}

private fun HomeView.searchTap(e: MotionEvent) {
    val s = search

    when (s.pressKind) {
        1 -> searchToggleMore()

        2 -> {
            if (s.detail != null) searchCloseDetail(false)

            s.edit?.setText("")
        }

        12 -> searchCloseDetail(true)

        13 -> searchDetailAction(s.pressIdx)

        3 -> searchVoice()

        6 -> searchShowKeyboard()

        7 -> (s.items.firstOrNull { it.kind == SK_TOP_CONTACT }?.ref as? SContact)
            ?.let { searchSms(it) }

        8 -> (s.items.firstOrNull { it.kind == SK_TOP_CONTACT }?.ref as? SContact)
            ?.let { searchDial(it) }

        9 -> s.shortcuts.getOrNull(s.pressIdx)?.let { searchLaunchShortcut(it) }

        10 -> searchPlaceBtn(s.pressIdx)

        11 -> searchImageTap(e)

        4 -> {
            val i = s.pressIdx

            if (i in s.suggestRects.indices && i < s.suggestPkgs.size) {
                searchLaunch(s.suggestPkgs[i], s.suggestRects[i])
            }
        }

        5 -> {
            val i = s.pressIdx
            val item = s.items.getOrNull(i)

            if (item != null && i in s.iconRects.indices) {
                when (item.kind) {
                    SK_TOP, SK_APP -> {
                        val pkg = item.pkg

                        if (pkg != null) searchLaunch(pkg, s.iconRects[i])
                    }

                    SK_TOP_EVENT -> (item.ref as? SEvent)?.let { searchOpenEvent(it) }

                    SK_TOP_SETTING -> (item.ref as? SSetting)?.let { searchOpenSetting(it) }

                    SK_TOP_ACTION -> (item.ref as? SAction)?.let { searchRunAction(it) }

                    SK_TOP_SPORT -> (item.ref as? SGame)?.let { searchOpenDetail(it) }

                    SK_TOP_PLAYER -> (item.ref as? SPlayer)?.let { searchOpenPlayer(it) }

                    SK_TOP_CONTACT, SK_CONTACT ->
                        (item.ref as? SContact)?.let { searchOpenContact(it) }

                    SK_EVENT -> (item.ref as? SEvent)?.let { searchOpenEvent(it) }

                    SK_CALC -> (item.ref as? SCalc)?.let { searchCopyCalc(it) }

                    SK_INAPP -> item.pkg?.let { searchInApp(it, s.query) }

                    SK_SETTING -> (item.ref as? SSetting)?.let { searchOpenSetting(it) }

                    SK_PLAY -> (item.ref as? PlayHit)?.let { searchOpenPlay(it) }

                    SK_WEATHER -> searchWeb(s.query)

                    SK_DICT -> (item.ref as? SDict)?.let { searchWeb("define " + it.word) }

                    SK_PLACE -> (item.ref as? SPlace)?.let { searchOpenPlace(it) }

                    SK_TOP_PLAY -> (item.ref as? PlayHit)?.let { searchOpenPlay(it) }

                    SK_HEADER -> item.pkg?.let { searchOpenSource(it) }

                    SK_KNOW -> (item.ref as? SKnow)?.let { searchWeb(it.title) }

                    SK_WEB -> searchWeb(s.query)

                    SK_SITE -> (item.ref as? SSite)?.let { searchOpenUrl(it.url) }

                    SK_MORE_RESULTS -> searchWeb(s.query)

                    SK_RELATED -> searchWeb(item.text)

                    SK_SECTION_MORE -> {
                        s.webMore = !s.webMore

                        s.items = searchBuildItems(
                            s.query, s.results, s.contacts, s.events
                        )

                        invalidate()
                    }
                }
            }
        }

        else -> {
            // Un toque fuera del panel y de la barra vuelve al inicio
            if (
                !s.panelRect.contains(e.x, e.y) &&
                !s.fieldRect.contains(e.x, e.y)
            ) {
                closeSearch()
            }
        }
    }
}

// Imagen tocada del carrusel (misma geometría que el dibujo)
private fun HomeView.searchImageTap(e: MotionEvent) {
    val s = search
    val item = s.items.firstOrNull { it.kind == SK_IMAGES } ?: return

    @Suppress("UNCHECKED_CAST")
    val imgs = item.ref as? List<SImage> ?: return

    val side = dp(17f)
    val tile = width * 0.187f
    val gapI = width * 0.02f
    val cols = (imgs.size + 1) / 2

    for (idx in imgs.indices) {
        val x0 = side + (idx % cols) * (tile + gapI) - s.imgScroll
        val y0 = s.imgRect.top + dp(4f) + (idx / cols) * (tile + gapI)

        if (e.x >= x0 && e.x <= x0 + tile && e.y >= y0 && e.y <= y0 + tile) {
            val u = imgs[idx].pageUrl

            if (u.isNotBlank()) searchOpenUrl(u)

            return
        }
    }
}

private fun HomeView.searchImgFling() {
    val s = search
    val vt = s.vt ?: return

    vt.computeCurrentVelocity(1000)

    val vx = -vt.xVelocity

    if (abs(vx) < dp(300f) || s.imgMax <= 0f) return

    val a = ValueAnimator.ofFloat(
        s.imgScroll,
        (s.imgScroll + vx * 0.28f).coerceIn(0f, s.imgMax)
    )

    a.duration = 420
    a.interpolator = android.view.animation.DecelerateInterpolator(2f)

    a.addUpdateListener {
        s.imgScroll = it.animatedValue as Float
        invalidate()
    }

    s.imgFling = a
    a.start()
}

// ── Detalle de un partido (segunda fase) ──

private fun HomeView.searchOpenDetail(g: SGame) {
    if (g.id.isEmpty()) {
        searchOpenGame(g)

        return
    }

    val s = search

    s.savedScroll = s.scroll
    s.scroll = 0f
    s.fling?.cancel()
    s.detail = g
    s.detailData = GameDetail.cached(g.id)

    // Sin teclado, como en iOS
    s.edit?.let {
        try {
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

            imm.hideSoftInputFromWindow(it.windowToken, 0)
        } catch (e: Throwable) {
        }
    }

    searchDetailLoad(g)

    // Mientras el partido está en vivo se actualiza cada 25 s
    s.detailRun?.let { removeCallbacks(it) }

    val run = object : Runnable {
        override fun run() {
            if (!s.open || s.detail !== g) return

            if ((s.detailData?.state ?: g.state) == "in") searchDetailLoad(g)

            postDelayed(this, 25_000L)
        }
    }

    s.detailRun = run

    postDelayed(run, 25_000L)

    invalidate()
}

private fun HomeView.searchDetailLoad(g: SGame) {
    val s = search

    GameDetail.request(g, { s.open && s.detail === g }) {
        post {
            if (s.open && s.detail === g) {
                s.detailData = GameDetail.cached(g.id)

                invalidate()
            }
        }
    }
}

private fun HomeView.searchCloseDetail(showKeyboard: Boolean) {
    val s = search

    s.detail = null
    s.detailData = null
    s.detailRun?.let { removeCallbacks(it) }
    s.detailRun = null
    s.scroll = s.savedScroll

    if (showKeyboard) searchShowKeyboard()

    invalidate()
}

private fun HomeView.searchDetailActAt(x: Float, y: Float): Int {
    val s = search

    for (i in s.detailActs.indices) {
        if (s.detailActs[i].contains(x, y)) return i
    }

    return -1
}

private fun HomeView.searchFollowed(g: SGame): Boolean =
    act.getSharedPreferences("layout", Context.MODE_PRIVATE)
        .getStringSet("followedGames", emptySet())?.contains(g.id) == true

private fun HomeView.searchDetailAction(i: Int) {
    val g = search.detail ?: return

    when (i) {
        // Dónde verlo y jugada por jugada: la página del partido en ESPN
        0, 1 -> searchOpenGame(g)

        2 -> {
            val prefs = act.getSharedPreferences("layout", Context.MODE_PRIVATE)
            val set = HashSet(prefs.getStringSet("followedGames", emptySet()) ?: emptySet())

            if (!set.add(g.id)) set.remove(g.id)

            prefs.edit().putStringSet("followedGames", set).apply()

            invalidate()
        }
    }
}

private fun HomeView.drawCircleBitmap(c: Canvas, url: String, cx: Float, cy: Float, d: Float) {
    val r = d / 2f

    sClip.reset()
    sClip.addCircle(cx, cy, r, Path.Direction.CW)

    val sv = c.save()

    c.clipPath(sClip)

    val bmp = if (url.isEmpty()) null else SportsImg.get(listOf(url)) { post { invalidate() } }

    sImgDst.set(cx - r, cy - r, cx + r, cy + r)

    if (bmp != null && !bmp.isRecycled) {
        val sd = min(bmp.width, bmp.height)
        val sx = (bmp.width - sd) / 2
        val sy = (bmp.height - sd) / 2

        sImgSrc.set(sx, sy, sx + sd, sy + sd)

        sFill.color = 0x33FFFFFF

        c.drawCircle(cx, cy, r, sFill)
        c.drawBitmap(bmp, sImgSrc, sImgDst, sBmpPaint)
    } else {
        sFill.color = 0x33FFFFFF

        c.drawCircle(cx, cy, r, sFill)
    }

    c.restoreToCount(sv)
}

private fun HomeView.drawSearchDetail(c: Canvas, w: Float, side: Float) {
    val s = search
    val g = s.detail ?: return
    val d = s.detailData

    s.detailActs.clear()
    s.rowRects.clear()
    s.iconRects.clear()
    s.shortRects.clear()
    s.placeBtns.clear()
    s.placeBtnCodes.clear()
    s.imgRect.setEmpty()

    val originY = topInset + dp(10f)
    val viewBottom = s.fieldRect.top - dp(10f)
    val drawBottom = s.fieldRect.bottom

    val m = dp(8f)
    val padX = m + dp(16f)
    val right = w - m - dp(16f)

    // Altura total del contenido
    val hasTable = d != null && d.heads.isNotEmpty()
    val hHeader = dp(176f)
    val hTable = if (hasTable) dp(40f) + dp(46f) * 2f + dp(2f) else 0f
    val hVenue = if (d != null && d.venue.isNotEmpty()) dp(52f) else 0f
    val hActs = dp(76f) * 3f

    var hTables = 0f

    d?.tables?.forEach { t -> hTables += dp(64f) + dp(46f) + dp(52f) * t.rows.size }

    val total = hHeader + hTable + hVenue + hActs + hTables + dp(14f)

    s.panelRect.set(0f, topInset + 0f, w, viewBottom)
    s.maxScroll = max(0f, originY + total + dp(24f) - viewBottom)
    s.scroll = s.scroll.coerceIn(0f, s.maxScroll)

    val sv = c.save()

    c.clipRect(0f, 0f, w, drawBottom)

    val top0 = originY - s.scroll

    // Hoja oscura de cristal
    val sheet = RectF(m, top0, w - m, top0 + total)

    sGlass(c, sheet, dp(30f), 0x34)

    sFill.color = 0x8C000000.toInt()

    c.drawRoundRect(sheet, dp(30f), dp(30f), sFill)

    var y = top0

    // ── Marcador ──
    val lx = w * 0.2f
    val rx = w * 0.8f
    val mx = w / 2f

    drawSportLogo(c, g.left.logos, lx, y + dp(18f), dp(66f))
    drawSportLogo(c, g.right.logos, rx, y + dp(18f), dp(66f))

    for (k in 0..1) {
        val sd = if (k == 0) g.left else g.right
        val x = if (k == 0) lx else rx

        sTile.typeface = SfFont.bold()
        sTile.textSize = dp(18f)
        sTile.color = Color.WHITE
        sTile.alpha = 255

        sText(c, fitSearchText(sd.name, sTile, w * 0.3f), x, y + dp(112f), sTile)

        if (sd.record.isNotEmpty()) {
            sTile.typeface = SfFont.regular()
            sTile.textSize = dp(16f)
            sTile.alpha = 150

            sText(c, fitSearchText(sd.record, sTile, w * 0.3f), x, y + dp(138f), sTile)
        }
    }

    val state = d?.state ?: g.state
    val status = d?.status ?: g.status

    if (state == "pre") {
        val day = java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault())
            .format(java.util.Date(g.whenMs))

        sTile.typeface = SfFont.bold()
        sTile.textSize = dp(30f)
        sTile.color = Color.WHITE
        sTile.alpha = 255

        sText(
            c,
            java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                .format(java.util.Date(g.whenMs)),
            mx, y + dp(58f), sTile
        )

        sTile.typeface = SfFont.regular()
        sTile.textSize = dp(16f)
        sTile.alpha = 150

        sText(c, day, mx, y + dp(104f), sTile)
    } else {
        val ls = d?.leftScore?.ifEmpty { null } ?: g.left.score
        val rs = d?.rightScore?.ifEmpty { null } ?: g.right.score

        sTile.typeface = SfFont.bold()
        sTile.textSize = dp(40f)
        sTile.color = Color.WHITE
        sTile.alpha = 255

        sText(c, "$ls \u2013 $rs", mx, y + dp(58f), sTile)

        sTile.typeface = SfFont.regular()
        sTile.textSize = dp(16f)
        sTile.alpha = 150

        sText(c, fitSearchText(status, sTile, w * 0.36f), mx, y + dp(104f), sTile)

        if (state == "in") {
            val pw = dp(56f)
            val ph = dp(24f)

            sTmp.set(mx - pw / 2f, y + dp(132f) - ph / 2f, mx + pw / 2f, y + dp(132f) + ph / 2f)
            sFill.color = 0x40FFFFFF

            c.drawRoundRect(sTmp, ph / 2f, ph / 2f, sFill)

            sTile.typeface = SfFont.bold()
            sTile.textSize = dp(13f)
            sTile.color = Color.WHITE
            sTile.alpha = 235

            sText(c, "LIVE", mx, y + dp(132f), sTile)
        }
    }

    y += hHeader

    c.drawRect(m, y, w - m, y + dp(1f), sLine)

    // ── Tabla por entradas / cuartos ──
    if (hasTable && d != null) {
        val n = d.heads.size
        val x0 = padX + dp(84f)
        val cw = (right - x0) / n

        for (j in 0 until n) {
            val tailCol = j >= n - d.boldTail
            val cx = x0 + cw * j + cw / 2f

            sTile.typeface = if (tailCol) SfFont.bold() else SfFont.regular()
            sTile.textSize = dp(if (n > 10) 15f else 17f)
            sTile.color = Color.WHITE
            sTile.alpha = if (tailCol) 255 else 150

            sText(c, d.heads[j], cx, y + dp(22f), sTile)
        }

        for (k in 0..1) {
            val sd = if (k == 0) g.left else g.right
            val vals = if (k == 0) d.leftVals else d.rightVals
            val cy = y + dp(40f) + dp(46f) * k + dp(23f)

            sRowText.typeface = SfFont.bold()
            sRowText.textSize = dp(17f)
            sRowText.alpha = 255

            sText(c, fitSearchText(sd.name, sRowText, dp(80f)), padX, cy, sRowText)

            for (j in 0 until n) {
                val tailCol = j >= n - d.boldTail
                val cx = x0 + cw * j + cw / 2f

                sTile.typeface = if (tailCol) SfFont.bold() else SfFont.regular()
                sTile.textSize = dp(if (n > 10) 17f else 19f)
                sTile.color = Color.WHITE
                sTile.alpha = 255

                sText(c, vals.getOrElse(j) { "" }, cx, cy, sTile)
            }

            c.drawRect(m, cy + dp(23f), w - m, cy + dp(23f) + dp(1f), sLine)
        }

        y += hTable
    }

    // ── Estadio ──
    if (d != null && d.venue.isNotEmpty()) {
        sSub.typeface = SfFont.regular()
        sSub.textSize = dp(18f)
        sSub.alpha = 150

        sText(c, fitSearchText(d.venue, sSub, right - padX), padX, y + dp(26f), sSub)

        c.drawRect(m, y + hVenue - dp(1f), w - m, y + hVenue, sLine)

        y += hVenue
    }

    // ── Acciones ──
    val followed = searchFollowed(g)

    for (k in 0..2) {
        val rowTop = y + dp(76f) * k
        val cy = rowTop + dp(38f)

        val title = when (k) {
            0 -> "Watch game"
            1 -> "Open play-by-play"
            else -> if (followed) "Following" else "Follow"
        }

        val sub = when (k) {
            0 -> d?.watch?.ifEmpty { null } ?: "ESPN"
            1 -> "ESPN"
            else -> if (followed) "You follow this game" else "Get live updates for this game"
        }

        val sym = when (k) {
            0 -> "tv.fill"
            1 -> "play.rectangle.fill"
            else -> if (followed) "checkmark.circle.fill" else "bell.fill"
        }

        val tile = dp(46f)

        sTmp.set(padX, cy - tile / 2f, padX + tile, cy + tile / 2f)
        sFill.color = 0x2EFFFFFF

        c.drawRoundRect(sTmp, dp(11f), dp(11f), sFill)

        SfSymbols.drawFit(c, sym, padX + tile / 2f, cy, dp(24f), Color.WHITE, 255)

        sRowText.typeface = SfFont.bold()
        sRowText.textSize = dp(19f)
        sRowText.alpha = 255

        sText(c, title, padX + tile + dp(14f), cy - dp(12f), sRowText)

        sSub.typeface = SfFont.regular()
        sSub.textSize = dp(17f)
        sSub.alpha = 165

        sText(
            c,
            fitSearchText(sub, sSub, right - padX - tile - dp(14f)),
            padX + tile + dp(14f),
            cy + dp(14f),
            sSub
        )

        s.detailActs.add(RectF(m, rowTop, w - m, rowTop + dp(76f)))

        if (k < 2) {
            c.drawRect(padX + tile + dp(14f), rowTop + dp(76f) - dp(1f), w - m, rowTop + dp(76f), sLine)
        }
    }

    y += hActs

    // ── Estadísticas de jugadores ──
    d?.tables?.forEach { t ->
        c.drawRect(m, y, w - m, y + dp(1f), sLine)

        sSub.typeface = SfFont.regular()
        sSub.textSize = dp(18f)
        sSub.alpha = 150

        sText(c, fitSearchText(t.title, sSub, right - padX), padX, y + dp(36f), sSub)

        y += dp(64f)

        c.drawRect(m, y, w - m, y + dp(1f), sLine)

        val nameX = padX + dp(52f)
        val x0 = w * 0.56f
        val cw = (right - x0) / t.cols.size

        sSub.textSize = dp(17f)
        sSub.alpha = 150

        sText(c, t.head, nameX, y + dp(23f), sSub)

        for (j in t.cols.indices) {
            sTile.typeface = SfFont.regular()
            sTile.textSize = dp(17f)
            sTile.color = Color.WHITE
            sTile.alpha = 150

            sText(c, t.cols[j], x0 + cw * j + cw / 2f, y + dp(23f), sTile)
        }

        y += dp(46f)

        for (row in t.rows) {
            c.drawRect(m, y, w - m, y + dp(1f), sLine)

            val cy = y + dp(26f)

            drawCircleBitmap(c, row.photo, padX + dp(18f), cy, dp(34f))

            sRowText.typeface = SfFont.regular()
            sRowText.textSize = dp(17f)
            sRowText.alpha = 255

            sText(c, fitSearchText(row.name, sRowText, x0 - nameX - dp(6f)), nameX, cy, sRowText)

            for (j in row.vals.indices) {
                sTile.typeface = SfFont.regular()
                sTile.textSize = dp(17f)
                sTile.color = Color.WHITE
                sTile.alpha = 255

                sText(c, row.vals[j], x0 + cw * j + cw / 2f, cy, sTile)
            }

            y += dp(52f)
        }
    }

    c.restoreToCount(sv)
}

private fun HomeView.searchFling() {
    val s = search
    val vt = s.vt ?: return

    vt.computeCurrentVelocity(1000)

    val vy = -vt.yVelocity

    if (abs(vy) < dp(300f) || s.maxScroll <= 0f) return

    val dist = vy * 0.28f

    val a = ValueAnimator.ofFloat(
        s.scroll,
        (s.scroll + dist).coerceIn(0f, s.maxScroll)
    )

    a.duration = 420
    a.interpolator = android.view.animation.DecelerateInterpolator(2f)

    a.addUpdateListener {
        s.scroll = it.animatedValue as Float
        invalidate()
    }

    s.fling = a
    a.start()
}
