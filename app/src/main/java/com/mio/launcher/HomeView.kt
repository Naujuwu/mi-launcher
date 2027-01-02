
package com.mio.launcher

import android.animation.ValueAnimator
import android.app.Activity
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.os.Build
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import com.mio.launcher.layout.LayoutStore
import com.mio.launcher.models.AppItem
import com.mio.launcher.ui.IconRenderer
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max
import android.widget.EditText
import android.widget.FrameLayout

internal const val MODE_NONE = 0
internal const val MODE_PRESS = 1
internal const val MODE_SWIPE = 2
internal const val MODE_DRAG = 3
internal const val MODE_FOLDER = 4
internal const val MODE_LIBSCROLL = 5
internal const val MODE_TODAYSCROLL = 6
internal const val MODE_PULL = 7

// Tiempo para activar el modo de edición
internal const val EDIT_HOLD_MS = 1600L

// Espacio vacío: entra al modo de edición casi de inmediato, como en iOS
internal const val EDIT_EMPTY_MS = 600L

// En modo de edición, una app solo se arrastra si el dedo estuvo quieto
// este tiempo; un deslizamiento más rápido cambia de página
internal const val EDIT_DRAG_ARM_MS = 180L

// Biblioteca: tiempo (desde que tocas) para empezar a arrastrar una app
internal const val LIB_DRAG_MS = 650L

// Arrastrando: tiempo sobre otra app para crear/unir una carpeta
internal const val FOLDER_DWELL_MS = 250L

// Velo del menú contextual: negro con esta opacidad (0-255). Más bajo = más suave
internal const val MENU_SCRIM_ALPHA = 0x40

// Duración del fundido del velo
internal const val MENU_SCRIM_FADE_MS = 140f

class HomeView(internal val act: Activity) : View(act) {
    internal val cols = 4
    internal val rows = 6
    internal val perPage = cols * rows

    internal val store = LayoutStore(act, cols, rows)
    internal val ui = Handler(Looper.getMainLooper())
    internal val apps = LinkedHashMap<String, AppItem>()

    internal var loaded = false

    internal fun dp(v: Float) = v * resources.displayMetrics.density

    // Tamaño normal de los iconos del inicio
    internal val baseIconSize =
        (resources.displayMetrics.widthPixels * 0.159f).toInt().toFloat()

    // Los iconos se dibujan en el tamaño máximo (iconos grandes) para que no
    // se vean borrosos al crecer
    internal val iconPx = (baseIconSize * LARGE_ICON_SCALE).toInt()

    // Iconos grandes (panel Customize): 0 = tamaño normal, 1 = grandes.
    // Con iconos grandes crecen apps, widgets y dock, y se ocultan las
    // etiquetas
    internal var largeP = if (
        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .getBoolean("largeIcons", false)
    ) 1f else 0f

    internal var largeOn = largeP > 0.5f

    // Movimiento del wallpaper con el giroscopio (interruptor en Customize)
    internal var wallpaperMotion =
        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .getBoolean("wallpaperMotion", true)
        private set

    // MainActivity arranca o detiene el sensor
    internal var onWallpaperMotion: ((Boolean) -> Unit)? = null

    internal fun changeWallpaperMotion(on: Boolean) {
        if (on == wallpaperMotion) return

        wallpaperMotion = on

        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("wallpaperMotion", on)
            .apply()

        onWallpaperMotion?.invoke(on)
        invalidate()
    }
    internal var scaleAnimating = false
    private var largeAnim: ValueAnimator? = null

    internal val iconSize: Float
        get() = baseIconSize * (1f + (LARGE_ICON_SCALE - 1f) * largeP)

    internal val dockIcon: Float
        get() = iconSize

    // Oscurecer el fondo de pantalla (icono del sol del panel Customize)
    internal var dimP = if (
        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .getBoolean("dimWallpaper", false)
    ) 1f else 0f

    internal var dimOn = dimP > 0.5f
    private var dimAnim: ValueAnimator? = null

    // El velo va en el fondo de la VENTANA (MainActivity lo usa como
    // windowBackground), debajo de todas las vistas: oscurece solo el
    // wallpaper. Dibujarlo en onDraw tapaba también los widgets, que viven
    // en una capa detrás de esta vista.
    internal val dimBackground = android.graphics.drawable.ColorDrawable(
        Color.argb((DIM_WALLPAPER_ALPHA * dimP).toInt(), 0, 0, 0)
    )

    private fun applyDimBackground() {
        dimBackground.color = Color.argb(
            (DIM_WALLPAPER_ALPHA * dimP).toInt().coerceIn(0, 255),
            0,
            0,
            0
        )

        LiquidGlass.wallpaperView?.invalidate()
    }

    internal fun setDimWallpaper(on: Boolean) {
        if (on == dimOn) return

        dimOn = on

        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("dimWallpaper", on)
            .apply()

        dimAnim?.cancel()

        val a = ValueAnimator.ofFloat(dimP, if (on) 1f else 0f)

        a.duration = 250L

        a.addUpdateListener {
            dimP = it.animatedValue as Float
            applyDimBackground()
        }

        dimAnim = a
        a.start()
    }

    // Estilo de iconos (Customize): 0 Default, 1 Dark, 2 Clear. Se guarda y
    // los iconos se rehacen en segundo plano
    internal var iconStyle = act
        .getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
        .let { p ->
            when {
                p.getBoolean("tintedIcons", false) -> 3
                p.getBoolean("clearIcons", false) -> 2
                p.getBoolean("darkIcons", false) -> 1
                else -> 0
            }
        }

    internal val darkIcons: Boolean get() = iconStyle == 1
    // Tinted es Clear (mismo cristal y dibujo) con color: comparte todo
    internal val clearIcons: Boolean get() = iconStyle >= 2
    internal val tintedIcons: Boolean get() = iconStyle == 3

    // Color de Tinted: tono (0..1) e intensidad (0..1)
    internal var tintHue =
        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .getFloat("tintHue", 0.6f)
        private set

    internal var tintSat =
        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .getFloat("tintSat", 0.6f)
        private set

    internal fun tintColor(): Int = android.graphics.Color.HSVToColor(
        floatArrayOf(tintHue * 360f, tintSat * 0.92f, 1f)
    )

    // Color de dibujos y textos: en Light va más oscuro para que se lea
    private fun tintInk(): Int =
        if (ClearStyle.dark) {
            tintColor()
        } else {
            android.graphics.Color.HSVToColor(
                floatArrayOf(tintHue * 360f, maxOf(tintSat, 0.45f) * 0.95f, 0.72f)
            )
        }

    // Fondo de iconos y widgets: el mismo tono, muy oscuro (Dark) o muy
    // pálido (Light)
    internal fun tintBackground(): Int = android.graphics.Color.HSVToColor(
        if (ClearStyle.dark) 0xEB else 0xE0,
        floatArrayOf(
            tintHue * 360f,
            if (ClearStyle.dark) tintSat * 0.92f else tintSat * 0.18f,
            if (ClearStyle.dark) 0.24f else 1f
        )
    )

    private fun syncClearStyle() {
        ClearStyle.enabled = iconStyle >= 2
        updateClearTone()
        ClearStyle.tint = if (iconStyle == 3) tintInk() else 0
        ClearStyle.tintBg = if (iconStyle == 3) tintBackground() else 0
    }

    // Mientras se arrastra el deslizador (save = false) cambian el cristal y
    // la muestra; al soltar se vuelven a teñir iconos y widgets
    internal fun changeTint(hue: Float, sat: Float, save: Boolean) {
        tintHue = hue.coerceIn(0f, 1f)
        tintSat = sat.coerceIn(0f, 1f)
        syncClearStyle()

        if (save) {
            act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
                .edit()
                .putFloat("tintHue", tintHue)
                .putFloat("tintSat", tintSat)
                .apply()

            applyIconStyle(3, force = true)
        }

        invalidate()
    }


    // Variante de Clear: 0 Light, 1 Dark, 2 Auto (sigue el tema del sistema)
    internal var clearTone =
        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .getInt("clearTone", 0)
        private set

    // Tinted recuerda su propia variante; como en iOS, empieza en Dark
    private var tintTone =
        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .getInt("tintTone", 1)

    internal val toneNow: Int get() = if (iconStyle == 3) tintTone else clearTone

    internal fun updateClearTone() {
        val night = resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

        ClearStyle.dark = toneNow == 1 || (toneNow == 2 && night)
    }

    internal fun changeClearTone(tone: Int) {
        if (tone == toneNow) return

        if (iconStyle == 3) tintTone = tone else clearTone = tone

        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .edit()
            .putInt(if (iconStyle == 3) "tintTone" else "clearTone", tone)
            .apply()

        syncClearStyle()

        // Los iconos teñidos cambian de color con la variante
        if (iconStyle == 3) applyIconStyle(3, force = true)
        invalidate()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)

        val wasDark = ClearStyle.dark
        syncClearStyle()

        if (tintedIcons && wasDark != ClearStyle.dark) {
            applyIconStyle(3, force = true)
        }

        if (darkAuto) applyIconStyle(if (systemNight()) 1 else 0)
        invalidate()
    }

    // Icono a color para listas claras (hoja de widgets): el dibujo blanco de
    // Clear no se ve sobre fondo blanco
    internal fun listIcon(pkg: String, current: Bitmap): Bitmap {
        if (!clearIcons) return current

        iconMemory["$pkg@l"]?.let { return it.second }

        val pm = act.packageManager
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(pkg)
        val ri = pm.queryIntentActivities(intent, 0).firstOrNull() ?: return current

        return appIcon(ri, pm, 0)
    }

    // Dark "Auto": iconos Dark con el tema oscuro del sistema y Default con
    // el claro. false = "Always"
    internal var darkAuto =
        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .getBoolean("darkAuto", false)
        private set

    private fun systemNight(): Boolean =
        resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    internal fun changeDarkAuto(auto: Boolean, apply: Boolean = true) {
        darkAuto = auto

        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("darkAuto", auto)
            .apply()

        if (apply) applyIconStyle(if (!auto || systemNight()) 1 else 0)
        invalidate()
    }

    init {
        // El tema pudo cambiar con el launcher cerrado
        if (darkAuto) iconStyle = if (systemNight()) 1 else 0

        updateClearTone()
        syncClearStyle()
        ClearStyle.home = this
    }

    internal fun applyDarkIcons(on: Boolean) = applyIconStyle(if (on) 1 else 0)

    internal fun applyIconStyle(style: Int, force: Boolean = false) {
        if (style == iconStyle && !force) return

        iconStyle = style
        syncClearStyle()

        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("darkIcons", style == 1)
            .putBoolean("clearIcons", style == 2)
            .putBoolean("tintedIcons", style == 3)
            .apply()

        // Los widgets pasan a cristal blanco (o vuelven a como eran)
        HomeWidgetsRegistry.get(this)?.applyClear()

        val pm = act.packageManager
        val mode = style

        // Corta la preparación de fondo para que este cambio vaya primero
        iconGeneration++

        iconWorker.execute {
            val icons = HashMap<String, Bitmap>()

            try {
                val intent = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)

                for (ri in pm.queryIntentActivities(intent, 0)) {
                    val pkg = ri.activityInfo.packageName

                    if (pkg == act.packageName || icons.containsKey(pkg)) continue

                    icons[pkg] = appIcon(ri, pm, mode)
                }
            } catch (e: Throwable) {
                // Se queda lo que se haya podido preparar
            }

            post {
                // Si el modo cambió otra vez mientras tanto, este resultado sobra
                if (iconStyle != mode) return@post

                for ((pkg, bmp) in icons) {
                    val old = apps[pkg] ?: continue

                    val item = AppItem(old.label, pkg, bmp)
                    item.shown = old.shown

                    apps[pkg] = item
                }

                // Solo cambian los dibujos: no hace falta volver a leer
                // todas las apps en el hilo principal
                libBuild()
                computeGeometry()
                warmIconStyles()
            }
        }
    }

    // Iconos ya preparados en memoria, por app y estilo: volver a un estilo
    // es inmediato. La fecha del APK descarta los de versiones anteriores
    private val iconMemory =
        java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Bitmap>>()

    private val iconWorker =
        java.util.concurrent.Executors.newSingleThreadExecutor()

    @Volatile private var iconGeneration = 0

    // En RAM solo quedan los iconos del estilo a la vista; los demás
    // estilos se leen del disco al cambiar
    private fun trimIconMemory() {
        val keep = HashSet<String>()

        when (iconStyle) {
            1 -> keep.add("d")
            2 -> keep.add("c")
            3 -> {
                keep.add("l")
                keep.add("c")
            }
            else -> keep.add("l")
        }

        // Las listas claras usan el icono a color con el estilo Clear
        if (clearIcons) keep.add("l")

        iconMemory.keys.removeAll { it.substringAfterLast('@') !in keep }
    }

    // Deja en disco (no en RAM) los estilos que no están a la vista
    private fun warmIconStyles() {
        trimIconMemory()

        val generation = ++iconGeneration
        val current = iconStyle
        val pm = act.packageManager

        iconWorker.execute {
            android.os.Process.setThreadPriority(
                android.os.Process.THREAD_PRIORITY_BACKGROUND
            )

            try {
                val intent = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)

                val found = pm.queryIntentActivities(intent, 0)
                    .filter { it.activityInfo.packageName != act.packageName }
                    .distinctBy { it.activityInfo.packageName }

                for (style in 0..2) {
                    if (style == current) continue

                    for (ri in found) {
                        if (generation != iconGeneration) return@execute

                        if (!iconFile(ri, style).exists()) {
                            appIcon(ri, pm, style, remember = false)
                        }
                    }
                }
            } catch (e: Throwable) {
                // Lo que falte se prepara al cambiar de estilo
            } finally {
                android.os.Process.setThreadPriority(
                    android.os.Process.THREAD_PRIORITY_DEFAULT
                )
            }
        }
    }

    // Opacidad de las etiquetas (se ocultan con los iconos grandes)
    internal fun labelAlphaInt(): Int =
        (255f * (1f - largeP)).toInt().coerceIn(0, 255)

    internal fun setLargeIcons(on: Boolean) {
        if (on == largeOn) return

        largeOn = on

        act.getSharedPreferences("launcher_ui", android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("largeIcons", on)
            .apply()

        largeAnim?.cancel()

        scaleAnimating = true

        val a = ValueAnimator.ofFloat(largeP, if (on) 1f else 0f)

        Motion.standard(a, entering = true)

        a.addUpdateListener {
            largeP = it.animatedValue as Float
            computeGeometry()
        }

        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (largeAnim === a) {
                    largeAnim = null
                    scaleAnimating = false
                    largeP = if (largeOn) 1f else 0f
                    computeGeometry()
                }
            }
        })

        largeAnim = a
        a.start()
    }

    internal val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    internal val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = baseIconSize * 0.20f
        typeface = SfFont.medium()
        letterSpacing = 0.005f
        setShadowLayer(dp(2f), 0f, dp(0.5f), 0x73000000)
    }

    internal val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    internal val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = 0x55FFFFFF
    }

    internal val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        setShadowLayer(dp(2f), 0f, dp(0.5f), 0x73000000)
    }

    internal val searchText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(12f)
        typeface = SfFont.medium()
        letterSpacing = 0.02f
        setShadowLayer(dp(2f), 0f, dp(0.5f), 0x73000000)
    }

    internal val magPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        strokeCap = Paint.Cap.ROUND
    }

    internal val pillBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.9f)
    }

    internal val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF383C.toInt()
    }

    internal val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = SfFont.bold()
        textSize = baseIconSize * 0.40f * 0.62f
    }

    internal val badgeRect = RectF()

    // Geometría principal

    internal var topInset = dp(32f)
    internal var bottomInset = dp(16f)

    internal var gridTop = 0f
    internal var gridLeft = 0f
    internal var cellW = 0f
    internal var cellH = 0f

    internal var dockLeft = 0f
    internal var dockPitch = 0f

    internal var pillTop = 0f
    internal var pillH = 0f

    internal val dockRect = RectF()
    internal val pillRect = RectF()

    internal var dockShader: Shader? = null

    // Carpetas

    internal var openFolderId: String? = null
    internal var folderPage = 0

    internal val folderPanel = RectF()

    internal val folderTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(30f)
        // Título de carpeta alineado a la izquierda y en negrita (iOS 27)
        textAlign = Paint.Align.LEFT
        typeface = SfFont.bold()
        setShadowLayer(dp(8f), 0f, dp(3f), 0x66000000)
    }

    internal val folderLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(11.5f)
        textAlign = Paint.Align.CENTER
        typeface = SfFont.regular()
        letterSpacing = 0.01f
        setShadowLayer(dp(2f), 0f, dp(0.5f), 0x73000000)
    }

    internal val folderPanelPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    internal val folderPanelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x59FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }

    internal val folderIconBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    internal val folderIconBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }

    internal val folderOverlayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x40000000
    }

    internal val folderDotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    internal val folderIconPaint =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    internal val folderHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x14FFFFFF
    }

    internal var renameBox: FrameLayout? = null
    internal var renameEdit: EditText? = null
    internal var renamingFolderId: String? = null
    internal var folderDragPkg: String? = null

    internal var folderEdgeDir = 0
    internal val folderEdgeRunnable = Runnable { folderEdgeStep() }

    internal var dragFromFolderId: String? = null
    internal var dragFromLibrary = false

    internal val folderLongPress = Runnable {
        val id = openFolderId ?: return@Runnable
        val folder = store.folders[id] ?: return@Runnable

        if (mode != MODE_FOLDER || folderPageOffset != 0f) return@Runnable

        val idx = folderCellAt(folderDownX, folderDownY)
        val pkg = folder.apps.getOrNull(idx) ?: return@Runnable

        openFolderAppMenu(pkg, idx)
    }

    internal var folderDownX = 0f
    internal var folderDownY = 0f
    internal var folderPageOffset = 0f
    internal var folderPageAnimator: ValueAnimator? = null

    // Animación de apertura/cierre de carpetas (de icono a panel)
    internal var folderProgress = 1f
    internal var folderAnim: ValueAnimator? = null
    internal val folderSrc = RectF()
    internal var folderClosing = false

    // Puntos de página

    internal var dotsMix = 0f
    internal var dotsTarget = 0f
    internal var dotsAnimator: ValueAnimator? = null

    internal val hideDots = Runnable {
        // En modo edición los puntos de página se quedan a la vista
        if (editMode) return@Runnable

        animateDots(0f)
    }

    // Estado

    // 0 = página de Widgets; 1 = primera página del inicio
    internal var currentPage = 1
    internal var pageOffset = 0f

    // Desplazamiento vertical de la página de Widgets
    internal val today = TodayState()
    internal var pageAnimator: ValueAnimator? = null

    // Motion Engine: velocidad del dedo entre páginas y frenado al tocar
    private var pageVt: VelocityTracker? = null
    private var swipeBase = 0f
    private var pageMoving = false

    // Aterrizaje del icono al volver de una app (HomeViewAnim.kt)
    internal var landingPkg: String? = null
    internal var landingP = 1f
    internal var landingAnim: ValueAnimator? = null

    internal val touchSlop =
        ViewConfiguration.get(act).scaledTouchSlop.toFloat()

    internal var mode = MODE_NONE

    // Vista "Editar páginas" y gesto de la pill de puntos
    // (HomeViewPagesEdit.kt)
    internal val pagesEdit = PagesEditState()

    // Pantalla Search estilo iOS (HomeViewSearch.kt)
    internal val search = SearchState()

    // Pantalla "Edit Wallpaper" (HomeViewWallpaperEdit.kt)
    internal val wallpaperEdit = WallpaperEditState()

    // Panel inferior "Customize" (HomeViewCustomize.kt)
    internal val customize = CustomizeState()

    // Para mantener los puntos de página visibles mientras se edita
    private var lastEditForDots = false

    internal var downX = 0f
    internal var downY = 0f
    internal var lastX = 0f
    internal var pressTime = 0L
    internal var lastY = 0f

    internal var pressInDock = false
    internal var pressIndex = -1

    internal var dragPkg: String? = null
    internal var dragX = 0f
    internal var dragY = 0f

    internal var srcInDock = false
    internal var srcPage = 0
    internal var srcIndex = -1

    internal var edgeDir = 0

    // Menú y modo de edición

    // Colores de iOS en modo claro u oscuro, según el sistema
    internal val ios = IosColors.of(context)

    internal val menu = MenuState(resources.displayMetrics.density, ios)

    init {
        SfSymbols.init(act.applicationContext) { postInvalidate() }
    }

    internal var editMode = false

    // Evita que al soltar el dedo justo tras entrar a edición se toque un "−"
    internal var editJustEntered = false
    internal val editDoneRect = RectF()
    // Altura congelada durante toda la sesión de edición para que las
    // píldoras Edit/Done no salten si cambia la geometría de la cuadrícula.
    internal var editControlsTop = Float.NaN

    // Píldora "Edit" y su menú contextual
    internal val editPillRect = RectF()

    // Gesto sobre las pills de edición: 0 = ninguno, 1 = pincel, 2 = Done
    internal var editPillTouch = 0
    internal var editPillDownX = 0f
    internal var editPillDownY = 0f
    internal val editMenuRect = RectF()
    internal val editMenuRows = ArrayList<RectF>()
    internal var editMenuOpen = false
    internal var editMenuProgress = 0f

    // Hoja "Search Widgets" que sube desde abajo
    internal var widgetSheetOpen = false

    // Barra de estado oculta mientras se edita el inicio
    internal var statusHidden = false

    // La ventana siempre llega hasta el borde superior (también sobre la
    // cámara), así el oscurecido de la hoja de widgets cubre toda la pantalla
    // y el diseño no se mueve al ocultar la barra de estado
    @Suppress("unused")
    private val cutoutFix: Unit = run {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val lp = act.window.attributes

                lp.layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams
                        .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES

                act.window.attributes = lp
            } catch (e: Exception) {
                // Se deja el modo por defecto
            }
        }
    }
    internal var widgetSheetClosing = false
    internal var widgetSheetY = 1e9f
    internal var widgetSheetAnim: ValueAnimator? = null
    internal var wsDownY = 0f
    internal var wsStartOffset = 0f
    internal var wsDragging = false
    internal var editMenuAnim: ValueAnimator? = null

    // Biblioteca de aplicaciones

    internal val lib = LibraryState(resources.displayMetrics.density)

    // Carpetas y arrastre

    internal var hoverKey = -1
    internal var folderReady = false

    internal val folderDwell = Runnable {
        folderReady = true
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        invalidate()
    }

    internal val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(70, 255, 255, 255)
    }

    internal val targetRect = RectF()

    internal val squircle: Path by lazy {
        IconRenderer.buildSquircle(iconPx.toFloat(), 5.0)
    }

    internal val longPress = Runnable {
        if (mode != MODE_PRESS) return@Runnable

        if (libOnPage()) {
            libLongPress()
            return@Runnable
        }

        val pkg = pkgAt(
            pressInDock,
            pressIndex,
            currentPage
        ) ?: return@Runnable

        // Los widgets los gestiona su propia capa (HomeViewWidgets.kt)
        if (store.isWidgetSlot(pkg)) return@Runnable

        if (editMode) {
            startDrag(pkg)
        } else {
            openHomeMenu(pkg)
        }
    }

    // Activación del modo de edición después de mantener pulsado

    internal val editHold = Runnable {
        if (editMode || openFolderId != null || renameEdit != null) {
            return@Runnable
        }

        // Mantener pulsada una aplicación
        if (menu.open && menu.gesture && !menu.fromFolder) {
            val pkg = menu.pkg ?: return@Runnable

            if (menu.inLibrary) {
                libStartDrag(pkg)
            } else {
                closeAppMenu()
                editMode = true
                editJustEntered = true

                performHapticFeedback(
                    HapticFeedbackConstants.LONG_PRESS
                )

                invalidate()
            }

            return@Runnable
        }

        // Mantener pulsado un espacio vacío del inicio
        if (
            !menu.open &&
            mode == MODE_PRESS &&
            !libOnPage() &&
            pkgAt(pressInDock, pressIndex, currentPage) == null
        ) {
            editMode = true
            editJustEntered = true

            performHapticFeedback(
                HapticFeedbackConstants.LONG_PRESS
            )

            invalidate()
        }
    }

    internal val edgeRunnable = Runnable {
        if (mode != MODE_DRAG) return@Runnable

        if (edgeDir > 0) {
            if (currentPage == store.pages.size - 1) {
                store.pages.add(arrayOfNulls(perPage))
            }

            animateToPage(currentPage + 1)

        } else if (edgeDir < 0 && currentPage > 1) {
            // Arrastrando una app no se entra en la página de Widgets
            animateToPage(currentPage - 1)
        }

        edgeDir = 0
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        NotifService.onChanged = { invalidate() }
        watchWallpaper()
        watchInstalls()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)

        // De vuelta de una app: el icono de origen aterriza
        if (hasWindowFocus) startLanding()
    }

    override fun onDetachedFromWindow() {
        pageVt?.recycle()
        pageVt = null
        NotifService.onChanged = null
        unwatchWallpaper()
        unwatchInstalls()
        super.onDetachedFromWindow()
    }

    // Velo del menú contextual (apps y widgets)

    private val scrimPaint = Paint()
    private val scrimHolePath = Path()
    private val scrimTmpPath = Path()
    private var scrimStart = 0L
    private var scrimHoleOn = false

    // Lo rellena la capa de widgets con la silueta del widget sostenido.
    // Devuelve false si no hay un menú de widget abierto.
    internal var scrimHole: ((Path) -> Boolean)? = null

    internal fun widgetMenuActive(): Boolean {
        scrimTmpPath.reset()
        return scrimHole?.invoke(scrimTmpPath) == true
    }

    // 0 = sin velo, 1 = velo completo (con fundido de entrada)
    internal fun menuScrimFraction(): Float {
        scrimHolePath.reset()
        scrimHoleOn = scrimHole?.invoke(scrimHolePath) == true

        val active = (menu.open && !menu.alert) || scrimHoleOn

        if (!active) {
            scrimStart = 0L
            return 0f
        }

        val now = SystemClock.uptimeMillis()

        if (scrimStart == 0L) scrimStart = now

        return ((now - scrimStart) / MENU_SCRIM_FADE_MS).coerceIn(0f, 1f)
    }

    // Oscurece todo menos el widget sostenido (el icono sostenido se vuelve
    // a dibujar encima, en drawAppMenu)
    internal fun drawMenuScrim(c: Canvas) {
        val f = if (menu.closing && !menu.open) menu.morphP else menuScrimFraction()

        // scrimStart == 0 significa que no hay ningún menú abierto
        if (scrimStart == 0L && !menu.closing) return

        if (f > 0f) {
            scrimPaint.color = (MENU_SCRIM_ALPHA * f).toInt() shl 24

            c.save()

            if (!menu.open && scrimHoleOn) {
                c.clipOutPath(scrimHolePath)
            }

            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
            c.restore()
        }

        // Mantener el fundido en marcha aunque nada más invalide la vista
        // (con el menú de una app no hay otra animación que lo haga)
        if (f < 1f) {
            postInvalidateOnAnimation()

            HomeWidgetsRegistry.get(this)
                ?.root
                ?.dragOverlay
                ?.postInvalidateOnAnimation()
        }
    }

    // Sombra de las etiquetas según lo claro que sea el wallpaper

    internal var lightWallpaper = false
        private set

    // Sombra suave de textos e iconos sobre el wallpaper (se refuerza con
    // wallpaper claro). La usa también el icono de la lupa de "Search"
    internal var shadowRadius = dp(2f)
        private set
    internal var shadowDy = dp(0.5f)
        private set
    internal var shadowColor = 0x73000000
        private set

    private var wallpaperListener: Any? = null

    private fun watchWallpaper() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return

        try {
            val wm = WallpaperManager.getInstance(act)

            applyWallpaperColors(
                wm.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            )

            val listener = WallpaperManager.OnColorsChangedListener { colors, which ->
                if ((which and WallpaperManager.FLAG_SYSTEM) != 0) {
                    applyWallpaperColors(colors)
                }
            }

            wallpaperListener = listener
            wm.addOnColorsChangedListener(listener, ui)
        } catch (_: Exception) {
            // Sin información del wallpaper: se queda la sombra normal
        }
    }

    private fun unwatchWallpaper() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return

        val listener = wallpaperListener as?
            WallpaperManager.OnColorsChangedListener ?: return

        try {
            WallpaperManager.getInstance(act)
                .removeOnColorsChangedListener(listener)
        } catch (_: Exception) {
        }

        wallpaperListener = null
    }

    // Brillo del wallpaper (0 = oscuro, 1 = muy claro) a partir de sus
    // colores dominantes
    private fun wallpaperLuma(colors: WallpaperColors?): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return 0f
        if (colors == null) return 0f

        val primary = ColorUtils.calculateLuminance(
            colors.primaryColor.toArgb()
        )

        val secondary = colors.secondaryColor?.let {
            ColorUtils.calculateLuminance(it.toArgb())
        } ?: primary

        val tertiary = colors.tertiaryColor?.let {
            ColorUtils.calculateLuminance(it.toArgb())
        } ?: secondary

        return (primary * 0.5 + secondary * 0.3 + tertiary * 0.2).toFloat()
    }

    // La sombra de las etiquetas crece de forma continua con el brillo del
    // wallpaper. Antes era un interruptor (solo con wallpaper muy claro) y
    // con fondos medios, azules o con blanco, la etiqueta quedaba sin
    // contraste y "mezclada" con el fondo
    private fun applyWallpaperColors(colors: WallpaperColors?) {
        val luma = wallpaperLuma(colors)

        // 0 hasta luma 0,25 y 1 desde luma 0,70 (con curva suave)
        val x = ((luma - 0.25f) / 0.45f).coerceIn(0f, 1f)
        val t = x * x * (3f - 2f * x)

        setLabelShadow(t)
    }

    private var labelShadowT = -1f

    private fun setLabelShadow(t: Float) {
        if (abs(t - labelShadowT) < 0.02f) return

        labelShadowT = t
        lightWallpaper = t > 0.6f

        val radius = dp(2.2f + 2.0f * t)
        val dy = dp(0.6f + 0.6f * t)
        val alpha = (0x78 + (0xC0 - 0x78) * t).toInt()
        val color = Color.argb(alpha, 0, 0, 0)

        shadowRadius = radius
        shadowDy = dy
        shadowColor = color

        labelPaint.setShadowLayer(radius, 0f, dy, color)
        folderLabelPaint.setShadowLayer(radius, 0f, dy, color)

        searchText.setShadowLayer(radius, 0f, dy, color)
        dotPaint.setShadowLayer(radius, 0f, dy, color)

        lib.rowText.setShadowLayer(radius, 0f, dy, color)
        lib.sectionText.setShadowLayer(radius, 0f, dy, color)
        lib.label.setShadowLayer(radius, 0f, dy, color)
        lib.title.setShadowLayer(radius, 0f, dy, color)

        // Las etiquetas de widgets se dibujan en otra capa: redibujar todo
        invalidateTree(rootView)
    }

    private fun invalidateTree(v: View) {
        v.invalidate()

        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                invalidateTree(v.getChildAt(i))
            }
        }
    }

    // API pública

    fun setInsets(top: Int, bottom: Int) {
        // Con la barra de estado oculta no se toca el diseño: los iconos no se mueven
        if (!statusHidden) topInset = max(top.toFloat(), dp(24f))
        bottomInset = bottom.toFloat()
        computeGeometry()
    }

    // Botón Home

    fun goToFirstPage() {
        if (customize.open) closeCustomize()

        if (wallpaperEdit.open) closeWallpaperEdit()

        if (search.open) closeSearch()

        if (pagesEdit.open) closePagesEdit()

        if (widgetSheetOpen) closeWidgetSheet()

        if (menu.open) closeAppMenu()

        editMode = false

        if (openFolderId != null) closeFolder()

        if (currentPage != 1 && mode == MODE_NONE) {
            animateToPage(1)
        }

        invalidate()
    }

    // Gesto atrás

    fun goBack() {
        when {
            customize.open -> closeCustomize()

            wallpaperEdit.open -> closeWallpaperEdit()

            pagesEdit.open -> closePagesEdit()

            search.open -> closeSearch()

            widgetSheetOpen -> widgetSheetBack()

            menu.open -> closeAppMenu()

            editMenuOpen -> closeEditMenu()

            editMode -> {
                editMode = false
                invalidate()
            }

            openFolderId != null -> closeFolderAnimated()

            libOnPage() && lib.open != null -> libCloseGroup()

            currentPage > 1 && mode == MODE_NONE ->
                animateToPage(currentPage - 1)

            currentPage == 0 && mode == MODE_NONE ->
                animateToPage(1)
        }
    }

    fun reloadApps() {
        applyApps(buildFreshApps(HashMap(apps)))
    }

    private var reloadRunning = false
    private var reloadAgain = false

    // Igual que reloadApps, pero lo costoso (leer apps e iconos) va en otro
    // hilo: al arrancar en frío el inicio aparece enseguida en vez de dejar
    // la pantalla en negro mientras se leen todas las apps
    fun reloadAppsAsync() {
        if (reloadRunning) {
            reloadAgain = true
            return
        }

        reloadRunning = true

        val known = HashMap(apps)

        Thread {
            val fresh = try {
                buildFreshApps(known)
            } catch (e: Throwable) {
                null
            }

            act.runOnUiThread {
                reloadRunning = false

                if (fresh != null) {
                    applyApps(fresh)
                    invalidate()
                    warmIconStyles()
                }

                if (reloadAgain) {
                    reloadAgain = false
                    reloadAppsAsync()
                }
            }
        }.start()
    }

    private fun buildFreshApps(
        known: Map<String, AppItem>
    ): LinkedHashMap<String, AppItem> {
        val pm = act.packageManager

        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)

        // La etiqueta se lee una sola vez por app (antes se leía en cada
        // comparación del orden, cientos de veces en cada vuelta al inicio)
        val found = pm.queryIntentActivities(intent, 0)
            .filter {
                it.activityInfo.packageName != act.packageName
            }
            .map { it to it.loadLabel(pm).toString() }
            .sortedBy { it.second.lowercase() }

        val fresh = LinkedHashMap<String, AppItem>()

        for ((ri, label) in found) {
            val pkg = ri.activityInfo.packageName

            if (fresh.containsKey(pkg)) continue

            // Un icono provisional de descarga o uno vacío no se reutiliza:
            // al terminar de instalar hay que leer el icono real
            val previous = known[pkg]?.takeIf {
                it !in InstallState.placeholders && !isBlankIcon(it.icon)
            }

            fresh[pkg] = previous ?: AppItem(
                label,
                pkg,
                appIcon(ri, pm)
            )
        }

        return fresh
    }

    private fun pkgStillThere(pkg: String): Boolean = try {
        act.packageManager.getApplicationInfo(pkg, 0).enabled
    } catch (e: Throwable) {
        false
    }

    // ¿Puede volver a aparecer una app instalada que ahora no sale en la
    // lista? Si no tiene forma de abrirse, no está actualizándose y no es
    // justo después de un reinicio o actualización, su casilla quedaría como
    // un hueco fantasma
    private fun mayComeBack(pkg: String): Boolean {
        val window = 10 * 60 * 1000L

        if (InstallState.byPkg.containsKey(pkg)) return true
        if (android.os.SystemClock.elapsedRealtime() < window) return true

        return try {
            val pm = act.packageManager

            pm.getLaunchIntentForPackage(pkg) != null ||
                System.currentTimeMillis() -
                pm.getPackageInfo(pkg, 0).lastUpdateTime < window
        } catch (e: Throwable) {
            false
        }
    }

    // true si el dibujo es totalmente transparente (se mira una rejilla)
    internal fun isBlankIcon(b: Bitmap): Boolean {
        for (y in 1..23) {
            for (x in 1..23) {
                if ((b.getPixel(x * b.width / 24, y * b.height / 24) ushr 24) > 16) {
                    return false
                }
            }
        }

        return true
    }

    private fun applyApps(fresh: LinkedHashMap<String, AppItem>) {
        // Apps que la tienda está descargando: icono provisional con progreso
        addInstallPlaceholders(fresh)

        apps.clear()
        apps.putAll(fresh)

        if (!loaded) {
            store.load()
            loaded = true
        }

        store.reconcile(
            apps.filterKeys { it !in libHidden() && it !in libOffHome() }
        ) { pkg ->
            // Tras un reinicio o una actualización la lista del sistema puede
            // venir incompleta: una app que sigue instalada no se quita del
            // inicio ni de su carpeta
            pkg !in libHidden() && pkg !in libOffHome() &&
                pkgStillThere(pkg) && mayComeBack(pkg)
        }

        store.save()

        val wasOnLibrary = currentPage >= store.pages.size

        currentPage = store.trimEmptyPages(currentPage)

        if (wasOnLibrary) currentPage = store.pages.size

        libBuild()

        if (
            openFolderId != null &&
            store.folders[openFolderId] == null
        ) {
            openFolderId = null
        }

        computeGeometry()
    }

    // Sello de esta versión del launcher: cada vez que se instala una versión
    // nueva los iconos guardados se descartan (así los cambios de IconRenderer
    // siempre se ven)
    private val buildStamp: Long by lazy {
        try {
            act.packageManager.getPackageInfo(act.packageName, 0).lastUpdateTime
        } catch (e: Throwable) {
            0L
        }
    }

    private fun apkStamp(ri: ResolveInfo): Long = try {
        File(ri.activityInfo.applicationInfo.sourceDir).lastModified()
    } catch (e: Throwable) {
        0L
    }

    private fun styleTag(style: Int): String = when (style) {
        1 -> "d"
        2 -> "c"
        else -> "l"
    }

    private fun iconFile(ri: ResolveInfo, style: Int): File = File(
        File(act.cacheDir, "icons"),
        "${ri.activityInfo.packageName}@${apkStamp(ri)}@$iconPx@$buildStamp@${styleTag(style)}.png"
    )

    // Icono ya dibujado de una app: se lee de la caché en disco si existe;
    // si no, se dibuja (lo costoso) y se guarda para las próximas veces
    private fun appIcon(
        ri: ResolveInfo,
        pm: PackageManager,
        style: Int = iconStyle,
        remember: Boolean = true
    ): Bitmap {
        // Tinted: el dibujo de Clear (ya en caché) multiplicado por el color
        if (style == 3) {
            return ClearStyle.tintedGlyph(
                appIcon(ri, pm, 0), appIcon(ri, pm, 2), ClearStyle.tint
            )
        }

        val pkg = ri.activityInfo.packageName

        val stamp = apkStamp(ri)

        val dir = File(act.cacheDir, "icons")
        val tag = styleTag(style)
        val file = iconFile(ri, style)

        val key = "$pkg@$tag"

        iconMemory[key]?.let { if (it.first == stamp) return it.second }

        // Un archivo a medias o dañado se descarta y el icono se vuelve a dibujar
        if (stamp != 0L) IconDisk.read(file)?.takeUnless { isBlankIcon(it) }?.let {
            if (remember) iconMemory[key] = stamp to it
            return it
        }

        var bmp = IconRenderer.roundedIcon(
            ri.loadIcon(pm), iconPx, squircle, style == 1
        )

        // A mitad de una actualización el sistema puede dar un icono vacío:
        // se pone el genérico y NO se guarda, para leerlo bien la próxima vez
        if (isBlankIcon(bmp)) {
            return IconRenderer.roundedIcon(
                pm.defaultActivityIcon, iconPx, squircle, style == 1
            )
        }

        // Clear: solo el dibujo, en blanco (el cristal se pone al dibujar).
        // Si no queda nada visible se conserva el icono original
        if (style == 2) {
            bmp = try {
                ClearStyle.glyph(bmp, iconPx).takeUnless { isBlankIcon(it) } ?: bmp
            } catch (e: Throwable) {
                bmp
            }
        }

        if (stamp != 0L) {
            if (remember) iconMemory[key] = stamp to bmp

            try {
                dir.mkdirs()

                // Versiones antiguas del mismo icono (solo del mismo modo: el
                // otro modo conserva su caché al cambiar de Default a Dark)
                dir.listFiles()?.forEach {
                    if (it.name.startsWith("$pkg@") && it.name.endsWith("@$tag.png")) {
                        it.delete()
                    }
                }

                // Escritura atómica: nadie lee un icono a medias
                IconDisk.write(file, bmp)
            } catch (e: Throwable) {
                // Sin espacio o sin permiso: se sigue sin caché
            }
        }

        return bmp
    }

    // Geometría

    override fun onSizeChanged(
        w: Int,
        h: Int,
        oldw: Int,
        oldh: Int
    ) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeGeometry()
    }

    internal fun computeGeometry() {
        val w = width.toFloat()
        val h = height.toFloat()

        if (w == 0f || h == 0f) return

        // Proporciones medidas sobre una captura de iOS (ancho 1170): margen
        // interior de ~0,0415 del ancho (0,26 del icono) en los cuatro lados
        // y los iconos del Dock alineados con las columnas del inicio. El
        // margen no crece con los iconos grandes (solo crece el icono)
        val dockPad = baseIconSize * 0.29f
        val dockH = dockIcon + 2f * dockPad
        // Layout nuevo (captura de iOS 26, ancho 1080): los iconos del Dock
        // tienen su propio paso (0,2204 del ancho, ya no van alineados con las
        // columnas del inicio, que siguen a 0,231) y el Dock queda más
        // estrecho: borde a 0,0417 del ancho con iconos normales. Con iconos
        // grandes el Dock se ajusta a los iconos como antes
        val dockSlot = w * 0.2204f
        val sideFromIcons = (w / 2f - 2f * dockSlot) +
            (dockSlot - dockIcon) / 2f - dockPad
        val dockSide = maxOf(
            w * 0.0417f * (1f - largeP) + sideFromIcons * largeP,
            dp(4f)
        )
        // En iOS el Dock queda a 0,0314 del ancho del borde inferior (sobre
        // el indicador de inicio), no por encima de la zona de gestos
        val dockBottom = h - minOf(bottomInset + dp(4f), w * 0.043f)

        dockRect.set(
            dockSide,
            dockBottom - dockH,
            w - dockSide,
            dockBottom
        )

        dockShader = LinearGradient(
            0f,
            dockRect.top,
            0f,
            dockRect.bottom,
            0x4CFFFFFF,
            0x3CFFFFFF,
            Shader.TileMode.CLAMP
        )

        dockPitch = dockSlot
        dockLeft = w / 2f - 2f * dockPitch

        // Pill de Search: 0,463 del icono de alto, como en iOS 27
        pillH = baseIconSize * 0.461f
        pillTop = dockRect.top - w * 0.051f - pillH

        pillBorder.shader = LinearGradient(
            0f,
            pillTop,
            0f,
            pillTop + pillH,
            intArrayOf(
                0xA6FFFFFF.toInt(),
                0x30FFFFFF,
                0x30FFFFFF,
                0x8CFFFFFF.toInt()
            ),
            floatArrayOf(0f, 0.30f, 0.70f, 1f),
            Shader.TileMode.CLAMP
        )

        cellW = w * 0.231f
        gridLeft = (w - cellW * cols) / 2f

        val availTop = topInset + dp(8f)

        // La cuadrícula no cambia con los iconos grandes: se calcula con el
        // Dock de tamaño normal
        val baseDockH = baseIconSize * (1f + 2f * 0.353f)
        val basePillTop = dockBottom - baseDockH - w * 0.051f - pillH
        val availBottom = basePillTop - dp(12f)
        val avail = availBottom - availTop

        // Con iconos grandes las filas se acercan un poco para que los
        // widgets sigan alineados con los iconos
        val baseCellH = minOf(avail / rows, w * 0.252f)

        cellH = minOf(
            avail / rows,
            w * (0.252f - 0.0075f * largeP)
        )

        // La primera fila no se mueve: las filas se compactan hacia arriba
        gridTop = availTop + (avail - baseCellH * rows) / 2f

        for (a in apps.values) {
            a.shown = null
        }

        invalidate()
    }

    // Nombre que se muestra de una app: el personalizado o el original
    internal fun appName(pkg: String): String =
        store.customNames[pkg] ?: apps[pkg]?.label ?: pkg

    internal fun gridCellAt(x: Float, yScreen: Float): Int {
        if (cellW <= 0f || cellH <= 0f) return -1

        // La página de Widgets es más alta y se desplaza
        val y = yScreen + pageScrollY(currentPage)
        val rowsHere = rowsOf(currentPage)

        if (y < gridTop || y >= gridTop + cellH * rowsHere) {
            return -1
        }

        if (x < gridLeft || x >= gridLeft + cellW * cols) {
            return -1
        }

        val col = ((x - gridLeft) / cellW).toInt()
        val row = ((y - gridTop) / cellH).toInt()

        if (col !in 0 until cols || row !in 0 until rowsHere) {
            return -1
        }

        return row * cols + col
    }

    internal fun dockCellAt(x: Float, y: Float): Int {
        // En la página de Widgets el dock no está
        if (todayDockHidden()) return -1

        if (x < dockRect.left || x > dockRect.right) return -1

        if (
            y < dockRect.top - dp(10f) ||
            y > dockRect.bottom + dp(10f)
        ) return -1

        return ((x - dockLeft) / dockPitch)
            .toInt()
            .coerceIn(0, 3)
    }

    internal fun pkgAt(
        inDock: Boolean,
        idx: Int,
        page: Int
    ): String? {
        if (idx < 0) return null

        return if (inDock) {
            store.dock[idx]
        } else {
            store.pages.getOrNull(page)?.get(idx)
        }
    }

    // Dibujo principal

    internal var bgNode: RenderNode? = null

    // Segundo desenfoque (más fuerte) que se ve solo dentro del panel de la
    // carpeta abierta; se rehace en cada fotograma (HomeViewFolderDraw.kt)
    internal var frostNode: RenderNode? = null
    internal var frostReady = false

    // Durante la animación de la carpeta el inicio no cambia: se graba una
    // sola vez y solo se actualiza el radio del desenfoque en cada fotograma
    private var bgRecValid = false
    private var bgRecW = -1
    private var bgRecH = -1
    private var frostRecW = -1
    private var frostRecH = -1
    private var bgBlurApplied = -1f
    private var frostBlurApplied = -1f

    // Desenfoque de la ventana (compositor): es lo único que puede desenfocar
    // el fondo de pantalla, que no se dibuja desde esta vista
    private var winBlurApplied = -1

    private fun syncWindowBlur(p: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return

        val px = if (openFolderId != null && !LiquidGlass.ready()) {
            (minOf(dp(WALL_BLUR_DP), WALL_BLUR_MAX_PX.toFloat()) * p).toInt()
        } else {
            0
        }

        if (px == winBlurApplied) return

        if (px > 0) {
            val ok = try {
                (act.getSystemService(android.content.Context.WINDOW_SERVICE)
                    as android.view.WindowManager).isCrossWindowBlurEnabled
            } catch (e: Throwable) {
                false
            }

            if (!ok) return
        }

        winBlurApplied = px

        try {
            act.window.setBackgroundBlurRadius(px)
        } catch (e: Throwable) {
            // Sin blur de ventana: queda el desenfoque interno
        }
    }

    override fun onDraw(canvas: Canvas) {
        syncWallpaperBlur()

        // Pantalla Search: sustituye al inicio (con fundido)
        val st = search.t

        if (st > 0.001f) {
            syncStatusBar()

            // Detrás de Search queda el inicio entero, desenfocado
            drawHomeBehindSearch(canvas, st)

            drawSearch(canvas, st)
            return
        }

        searchHomeValid = false

        drawBase(canvas)
    }

    private var searchHomeNode: RenderNode? = null
    private var searchHomeValid = false

    private fun drawHomeBehindSearch(canvas: Canvas, st: Float) {
        if (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            !canvas.isHardwareAccelerated
        ) {
            // Sin desenfoque disponible: el inicio se funde como antes
            if (st < 0.999f) {
                val layer = canvas.saveLayerAlpha(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    (255 * (1f - st)).toInt().coerceIn(0, 255)
                )

                drawBase(canvas)

                canvas.restoreToCount(layer)
            }

            return
        }

        val node = searchHomeNode
            ?: RenderNode("searchHome").also { searchHomeNode = it }

        // Se graba una vez al abrir; luego solo cambia el radio
        if (!searchHomeValid || node.width != width || node.height != height) {
            node.setPosition(0, 0, width, height)

            val rc = node.beginRecording()
            drawHome(rc)
            node.endRecording()

            searchHomeValid = true
        }

        val r = Math.max(0.1f, dp(FOLDER_BLUR_DP) * st.coerceIn(0f, 1f))

        node.setRenderEffect(
            RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
        )

        canvas.drawRenderNode(node)
    }

    private fun drawBase(canvas: Canvas) {
        // Bajo el panel "Customize" el inicio no se dibuja: ahí va el cristal
        val keep = canvas.save()

        clipOutCustomizePanel(canvas)
        drawHomeContent(canvas)

        canvas.restoreToCount(keep)

        // Panel "Customize" por encima de todo
        drawCustomize(canvas, customize.t)
    }

    private fun drawHomeContent(canvas: Canvas) {
        // Edit Wallpaper sustituye al inicio (con fundido)
        val wt = wallpaperEdit.t

        if (wt > 0.001f) {
            syncStatusBar()

            if (wt < 0.999f) {
                val wl = canvas.saveLayerAlpha(
                    0f,
                    0f,
                    width.toFloat(),
                    height.toFloat(),
                    (255 * (1f - wt)).toInt().coerceIn(0, 255)
                )

                drawMain(canvas)

                canvas.restoreToCount(wl)
            }

            drawWallpaperEdit(canvas, wt)
            return
        }

        val pt = pagesEdit.t

        if (pt <= 0.001f) {
            drawMain(canvas)
            return
        }

        syncStatusBar()

        // La vista Editar páginas sustituye al inicio (con fundido)
        if (pt < 0.999f) {
            val layer = canvas.saveLayerAlpha(
                0f,
                0f,
                width.toFloat(),
                height.toFloat(),
                (255 * (1f - pt)).toInt().coerceIn(0, 255)
            )

            drawMain(canvas)

            canvas.restoreToCount(layer)
        }

        drawPagesEdit(canvas, pt)
    }

    private fun drawMain(canvas: Canvas) {
        syncStatusBar()

        // En modo edición la pill muestra los puntos de página (como iOS)
        if (editMode != lastEditForDots) {
            lastEditForDots = editMode

            if (editMode) {
                Motion.editSince = SystemClock.uptimeMillis()
                showDots()
            } else {
                scheduleHideDots()
            }
        }

        // Oscilación de edición: pide el siguiente fotograma solo mientras dure
        if (editMode && Motion.enabled()) postInvalidateOnAnimation()

        val folderOpen = openFolderId != null

        // Edit Stack también desenfoca el inicio (HomeViewStackEdit.kt)
        val stackBlur = StackEditState.blur
        val blurBg = folderOpen || stackBlur > 0.01f

        frostReady = false

        // Fondo de pantalla: blur de la ventana, en tiempo real con la animación
        syncWindowBlur(
            if (folderOpen) folderProgress.coerceIn(0f, 1f) else 0f
        )

        if (
            blurBg &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            canvas.isHardwareAccelerated
        ) {
            val node = bgNode ?: RenderNode("homeBlur").also {
                bgNode = it
            }

            node.setPosition(0, 0, width, height)

            // Con la carpeta abierta el desenfoque crece y baja junto con la
            // animación (folderProgress), en tiempo real
            val folderP = folderProgress.coerceIn(0f, 1f)

            val blurR = if (folderOpen) {
                Math.max(0.1f, dp(FOLDER_BLUR_DP) * folderP)
            } else {
                Math.max(0.1f, dp(26f) * stackBlur)
            }

            // Un RenderEffect nuevo en cada fotograma es caro: solo se rehace
            // si el radio cambió de verdad
            if (abs(blurR - bgBlurApplied) >= 0.35f) {
                bgBlurApplied = blurR

                node.setRenderEffect(
                    RenderEffect.createBlurEffect(
                        blurR,
                        blurR,
                        Shader.TileMode.CLAMP
                    )
                )
            }

            // Mientras la carpeta anima (0 < progreso < 1) se reutiliza la
            // grabación anterior: antes se volvía a dibujar todo el inicio
            // (iconos, etiquetas, dock) en cada fotograma
            val reuse = folderOpen &&
                bgRecValid &&
                folderP < 0.999f &&
                bgRecW == width &&
                bgRecH == height

            if (!reuse) {
                val rc = node.beginRecording()
                drawHome(rc)
                node.endRecording()

                bgRecValid = folderOpen
                bgRecW = width
                bgRecH = height
            }

            canvas.drawRenderNode(node)

            if (folderOpen) {
                // Cristal esmerilado del panel: el fondo ya desenfocado se
                // desenfoca otra vez (sin volver a dibujar el inicio)
                val fnode = frostNode ?: RenderNode("homeFrost").also {
                    frostNode = it
                }

                val frostR = Math.max(0.1f, dp(FOLDER_FROST_DP) * folderP)

                fnode.setPosition(0, 0, width, height)

                if (abs(frostR - frostBlurApplied) >= 0.35f) {
                    frostBlurApplied = frostR

                    fnode.setRenderEffect(
                        RenderEffect.createBlurEffect(
                            frostR,
                            frostR,
                            Shader.TileMode.CLAMP
                        )
                    )
                }

                // Solo contiene "dibujar el nodo del inicio": se graba una vez
                if (frostRecW != width || frostRecH != height) {
                    frostRecW = width
                    frostRecH = height

                    val fc = fnode.beginRecording()
                    fc.drawRenderNode(node)
                    fnode.endRecording()
                }

                frostReady = true
            }
        } else {
            bgRecValid = false
            drawHome(canvas)
        }

        if (!folderOpen) bgRecValid = false

        GlassDraw.folderScene = null

        if (folderOpen) {
            if (
                (menu.open || menu.closing) && LiquidGlass.ready() &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                canvas.isHardwareAccelerated
            ) {
                drawFolderAsScene(canvas)
            } else {
                drawOpenFolder(canvas)
            }
        }

        if (editMode) {
            // Con una carpeta abierta no se dibujan los "−" del inicio
            if (!folderOpen) drawEditBadges(canvas)

            // Las píldoras se desvanecen cuando sube la hoja de widgets
            val sheetShown = widgetSheetOpen ||
                widgetSheetY < widgetSheetH() - 1f

            val barsAlpha = if (sheetShown) {
                (widgetSheetY / widgetSheetH()).coerceIn(0f, 1f)
            } else {
                1f
            }

            if (barsAlpha > 0.02f) {
                val layer = if (barsAlpha < 0.999f) {
                    canvas.saveLayerAlpha(
                        0f,
                        0f,
                        width.toFloat(),
                        height.toFloat(),
                        (255 * barsAlpha).toInt()
                    )
                } else {
                    -1
                }

                drawEditDone(canvas)
                drawEditPill(canvas)
                drawEditMenu(canvas)

                if (layer >= 0) canvas.restoreToCount(layer)
            }
        } else {
            editMenuOpen = false
            editMenuAnim?.cancel()
            editMenuProgress = 0f
            editControlsTop = Float.NaN
        }

        drawMenuScrim(canvas)

        if (menu.open || menu.closing) {
            drawAppMenu(canvas)
        }

        GlassDraw.folderScene = null

        drawWidgetSheet(canvas)
    }

    // Graba fondo desenfocado + carpeta abierta para que el menú que va
    // encima pueda refractarlos
    private fun drawFolderAsScene(canvas: Canvas) {
        val node = GlassDraw.folderSceneNode

        node.setPosition(0, 0, width, height)

        val wasRecording = LiquidGlass.recording

        LiquidGlass.recording = true

        val rc = node.beginRecording()

        try {
            bgNode?.let { rc.drawRenderNode(it) }
            drawOpenFolder(rc)
        } finally {
            node.endRecording()
            LiquidGlass.recording = wasRecording
        }

        // bgNode ya está en el canvas: aquí solo se añade la carpeta encima
        drawOpenFolder(canvas)

        GlassDraw.folderScene = node
    }

    internal val sqTmp = Path()
    internal var sqBase: Path? = null
    internal var sqBaseSize = -1f
    internal var sqBaseN = -1.0
    internal val sqMatrix = android.graphics.Matrix()

    internal fun activateSlot(slot: String) {
        if (store.isFolderSlot(slot)) {
            openFolder(slot)
        } else {
            launch(slot, homeIconRect(pressInDock, pressIndex))
        }
    }

    // Gestos táctiles

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (renameEdit != null) {
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                commitRename()
            }

            return true
        }

        // Deslizar hacia abajo: la búsqueda sigue al dedo
        if (mode == MODE_PULL) {
            return handlePullTouch(e)
        }

        if (search.open || search.t > 0.01f) {
            return handleSearchTouch(e)
        }

        if (customize.open || customize.t > 0.01f) {
            return handleCustomizeTouch(e)
        }

        if (wallpaperEdit.open || wallpaperEdit.t > 0.01f) {
            return handleWallpaperEditTouch(e)
        }

        if (pagesEdit.open || pagesEdit.t > 0.01f) {
            return handlePagesEditTouch(e)
        }

        if (widgetSheetOpen) {
            return handleWidgetSheetTouch(e)
        }

        if (editMenuOpen && editMode) {
            return handleEditMenuTouch(e)
        }

        // Mientras la carpeta se cierra no se atienden toques
        if (folderClosing) return true

        if (menu.open) {
            return handleMenuTouch(e)
        }

        if (openFolderId != null) {
            return handleFolderTouch(e)
        }

        // Tocar un punto de página va a esa página; mantener abre la vista
        // Editar páginas
        // Las pills de edición (pincel y Done) se atienden antes que nada,
        // con cualquier cosa que haya debajo
        if (handleEditPillTouch(e)) return true

        if (handleSearchPillTouch(e)) return true

        if (handlePillTouch(e)) return true

        when (e.actionMasked) {

            MotionEvent.ACTION_DOWN -> {
                // Tocar una página en movimiento la frena donde está; si ya
                // casi llegó, se termina sin que se note
                interruptPage()

                if (abs(pageOffset) < dp(12f)) {
                    pageOffset = 0f
                    HomeWidgetsRegistry.get(this)?.syncAnimationFrame()
                }

                pageMoving = pageOffset != 0f
                swipeBase = pageOffset

                pageVt?.recycle()
                pageVt = VelocityTracker.obtain().also { it.addMovement(e) }

                downX = e.x
                downY = e.y

                lastX = e.x
                lastY = e.y

                mode = MODE_PRESS
                pressTime = e.eventTime

                val onLib = libOnPage()
                val d = if (onLib) -1 else dockCellAt(e.x, e.y)

                if (onLib) libTouchDown(e)

                // Las pills de edición van por encima de todo: si hay un
                // icono, carpeta o widget debajo, el toque es de la pill
                val onPill = editMode && !onLib && (
                    editPillRect.contains(e.x, e.y) ||
                        editDoneRect.contains(e.x, e.y)
                    )

                if (onPill) {
                    pressInDock = false
                    pressIndex = -1
                } else if (d >= 0) {
                    pressInDock = true
                    pressIndex = d
                } else {
                    pressInDock = false
                    pressIndex = if (onLib) -1 else gridCellAt(e.x, e.y)
                }

                // Con la página en movimiento el toque solo la frena:
                // no abre ni levanta lo que pase por debajo
                if (pageMoving && !onPill && !pressInDock) {
                    pressIndex = -1
                }

                editJustEntered = false

                ui.removeCallbacks(longPress)
                ui.removeCallbacks(editHold)

                if (onPill) return true

                ui.postDelayed(
                    longPress,
                    ViewConfiguration.getLongPressTimeout().toLong()
                )

                val emptySpot = !onLib &&
                    pkgAt(pressInDock, pressIndex, currentPage) == null

                ui.postDelayed(
                    editHold,
                    when {
                        onLib -> LIB_DRAG_MS
                        emptySpot -> EDIT_EMPTY_MS
                        else -> EDIT_HOLD_MS
                    }
                )

                return true
            }

            MotionEvent.ACTION_MOVE -> {
                lastX = e.x
                lastY = e.y

                pageVt?.addMovement(e)

                if (libOnPage()) libTrack(e)

                when (mode) {

                    MODE_PRESS -> {
                        val dx = e.x - downX
                        val dy = e.y - downY

                        if (
                            abs(dx) > touchSlop ||
                            abs(dy) > touchSlop
                        ) {
                            ui.removeCallbacks(longPress)
                            ui.removeCallbacks(editHold)

                            // Arrastrar aplicaciones en modo edición
                            if (editMode && !libOnPage()) {
                                val p = pkgAt(
                                    pressInDock,
                                    pressIndex,
                                    currentPage
                                )

                                // Un widget no es una app, y un deslizamiento
                                // rápido sobre una app cambia de página
                                if (
                                    p != null &&
                                    !store.isWidgetSlot(p) &&
                                    e.eventTime - pressTime >= EDIT_DRAG_ARM_MS
                                ) {
                                    startDrag(p)
                                    return true
                                }
                            }

                            mode = if (abs(dx) > abs(dy)) {
                                MODE_SWIPE
                            } else if (canPullSearch(dy)) {
                                MODE_PULL
                            } else if (libOnPage()) {
                                MODE_LIBSCROLL
                            } else if (
                                currentPage == TODAY_PAGE &&
                                pageOffset == 0f
                            ) {
                                MODE_TODAYSCROLL
                            } else {
                                MODE_NONE
                            }

                            if (mode == MODE_TODAYSCROLL) {
                                todayScrollStart(e)
                            }

                            if (mode == MODE_SWIPE) {
                                showDots()
                            }

                            if (mode == MODE_PULL) {
                                pressIndex = -1
                                searchPullBegin()
                                searchPullMove(pullProgress(e))
                            }

                            if (mode == MODE_LIBSCROLL) {
                                lib.lastY = e.y
                            }
                        }
                    }

                    MODE_SWIPE -> {
                        pageOffset = clampOffset(swipeBase + e.x - downX)
                        invalidate()
                    }

                    MODE_LIBSCROLL -> libScrollTo(e.y)

                    MODE_TODAYSCROLL -> todayScrollMove(e)

                    MODE_DRAG -> {
                        dragX = e.x
                        dragY = e.y

                        updateHover()
                        checkEdge()
                        invalidate()
                    }
                }

                return true
            }

            MotionEvent.ACTION_UP -> {
                ui.removeCallbacks(longPress)
                ui.removeCallbacks(editHold)
                ui.removeCallbacks(edgeRunnable)

                when (mode) {

                    MODE_LIBSCROLL -> libEndScroll()

                    MODE_TODAYSCROLL -> todayScrollEnd()

                    MODE_PRESS -> if (libOnPage()) {
                        libTap(e.x, e.y)

                    } else if (
                        editMode &&
                        !editJustEntered &&
                        editPillRect.contains(e.x, e.y)
                    ) {
                        openEditMenu()

                    } else if (
                        editMode &&
                        !editJustEntered &&
                        editDoneRect.contains(e.x, e.y)
                    ) {
                        editMode = false
                        invalidate()

                    } else if (
                        editMode &&
                        !editJustEntered &&
                        editBadgeTap(e.x, e.y)
                    ) {
                        // Se abrió el diálogo Remove App

                    } else if (
                        editMode &&
                        !editJustEntered &&
                        !pressInDock &&
                        editLabelTap(e.x, e.y)
                    ) {
                        // Se abrió el diálogo para renombrar

                    } else {
                        val slot = pkgAt(
                            pressInDock,
                            pressIndex,
                            currentPage
                        )

                        if (
                            slot != null &&
                            !store.isWidgetSlot(slot) &&
                            !editMode
                        ) {
                            activateSlot(slot)
                        } else if (
                            slot != null &&
                            editMode &&
                            !editJustEntered &&
                            store.isFolderSlot(slot)
                        ) {
                            // En edición una carpeta también se abre al tocarla
                            openFolder(slot)
                        } else if (
                            slot == null &&
                            editMode &&
                            !editJustEntered
                        ) {
                            // Toque en un espacio libre: salir de edición
                            editMode = false
                            invalidate()
                        }
                    }

                    MODE_SWIPE -> {
                        val threshold = width / 5f
                        val flick = dp(Motion.FLICK_DP)
                        val vx = pageVelocity(e)
                        var target = currentPage

                        // Cambia de página por distancia o por un
                        // deslizamiento rápido (sin ir contra el dedo)
                        if (
                            (pageOffset < -threshold || vx < -flick) &&
                            vx <= flick &&
                            currentPage < store.pages.size
                        ) {
                            target++
                        } else if (
                            (pageOffset > threshold || vx > flick) &&
                            vx >= -flick &&
                            currentPage > 0
                        ) {
                            target--
                        }

                        animateToPage(target, vx)
                    }

                    MODE_DRAG -> {
                        dropDragged()
                    }
                }

                libReleaseTracker()

                // Una página frenada que no se deslizó vuelve a su sitio
                if (
                    mode != MODE_SWIPE &&
                    pageOffset != 0f &&
                    pageAnimator?.isRunning != true
                ) {
                    animateToPage(currentPage)
                }

                pageVt?.recycle()
                pageVt = null
                pageMoving = false

                mode = MODE_NONE
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                pageVt?.recycle()
                pageVt = null
                pageMoving = false

                ui.removeCallbacks(longPress)
                ui.removeCallbacks(editHold)
                ui.removeCallbacks(edgeRunnable)

                if (mode == MODE_SWIPE) {
                    animateToPage(currentPage)
                }

                if (mode == MODE_TODAYSCROLL) todayScrollEnd()

                dragPkg = null
                dragFromFolderId = null
                dragFromLibrary = false

                mode = MODE_NONE

                invalidate()
                return true
            }
        }

        return true
    }

    // Deslizar hacia abajo en el inicio abre Spotlight (no en edición, en
    // App Library, en Today ni con una página a medio mover)
    private fun canPullSearch(dy: Float): Boolean =
        dy > 0f &&
            !editMode &&
            !libOnPage() &&
            currentPage != TODAY_PAGE &&
            pageOffset == 0f &&
            !pageMoving &&
            !search.open

    private fun pullProgress(e: MotionEvent): Float =
        ((e.y - downY - touchSlop) / dp(S_PULL_FULL_DP)).coerceIn(0f, 1f)

    private fun handlePullTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {

            MotionEvent.ACTION_MOVE -> {
                pageVt?.addMovement(e)
                searchPullMove(pullProgress(e))
            }

            MotionEvent.ACTION_UP -> {
                val vt = pageVt

                vt?.addMovement(e)
                vt?.computeCurrentVelocity(1000)

                val vy = vt?.yVelocity ?: 0f
                val p = pullProgress(e)

                pageVt?.recycle()
                pageVt = null
                pageMoving = false
                mode = MODE_NONE

                searchPullEnd(p, vy)
            }

            MotionEvent.ACTION_CANCEL -> {
                pageVt?.recycle()
                pageVt = null
                pageMoving = false
                mode = MODE_NONE

                searchPullCancel()
            }
        }

        return true
    }

    // Velocidad horizontal del dedo (px/s) al soltar
    private fun pageVelocity(e: MotionEvent): Float {
        val vt = pageVt ?: return 0f

        vt.addMovement(e)
        vt.computeCurrentVelocity(1000)

        val vx = vt.xVelocity

        // En los bordes el arrastre va amortiguado: la velocidad también
        return if (
            (vx > 0 && currentPage == 0) ||
            (vx < 0 && currentPage == store.pages.size)
        ) 0f else vx
    }

    internal fun clampOffset(dx: Float): Float {
        if (dx > 0 && currentPage == 0) {
            return dx * 0.3f
        }

        if (dx < 0 && currentPage == store.pages.size) {
            return 0f
        }

        return dx
    }

    // Arrastrar y soltar
}
