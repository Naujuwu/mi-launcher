package com.mio.launcher

import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Calendar
import kotlin.math.min

/**
 * Funciones de la pantalla Edit Stack:
 *
 * SMART ROTATE
 *  - Aprende: cada vez que cambias a mano el widget visible de una pila se
 *    apunta cuál era y a qué franja del día (8 franjas de 3 horas).
 *  - Cada minuto, con el inicio a la vista, cada pila con Smart Rotate
 *    activado cambia sola al widget que más has puesto en la franja actual
 *    (si lo has puesto al menos 2 veces). Si aún no hay datos de esa franja,
 *    pasa al siguiente widget cada 30 minutos.
 *  - Tras un cambio manual deja la pila en paz durante 20 minutos.
 *
 * WIDGET SUGGESTIONS
 *  - Ofrece widgets instalados que caben en la pila y que encajan con la
 *    hora del día (mañana, tarde, noche) y con las apps de las que ya tienes
 *    widgets. Se muestran al final de la lista de Edit Stack con un "+"
 *    verde para añadirlos a la pila.
 *
 * Enlaces con HomeViewWidgets.kt:
 *  - start() / stop()          → smartRotateStart() / smartRotateStop()
 *  - runStackAnim(.., manual)  → smartRotateLearn(item) en cambios a mano
 */

internal const val STACK_PREFS = "layout"
internal const val KEY_STACK_ROTATE = "stackSmartRotate"
internal const val KEY_STACK_SUGGEST = "stackWidgetSuggestions"

private const val KEY_STACK_USAGE = "stackUsage"

internal object StackSmart {

    const val SLOTS = 8
    const val TICK_MS = 60_000L
    const val ROTATE_EVERY_MS = 30L * 60_000L
    const val AFTER_MANUAL_MS = 20L * 60_000L

    private val handler = Handler(Looper.getMainLooper())

    private var owner: WeakReference<HomeWidgets>? = null

    private val lastAuto = HashMap<Int, Long>()
    private val lastManual = HashMap<Int, Long>()

    private val tick = object : Runnable {
        override fun run() {
            try {
                owner?.get()?.smartRotateTick()
            } catch (e: Throwable) {
                // Un fallo aquí no debe tirar el inicio
            }

            handler.postDelayed(this, TICK_MS)
        }
    }

    fun start(w: HomeWidgets) {
        owner = WeakReference(w)

        handler.removeCallbacks(tick)
        handler.postDelayed(tick, TICK_MS)
    }

    fun stop() {
        handler.removeCallbacks(tick)
    }

    fun slotOf(ms: Long): Int {
        val c = Calendar.getInstance()

        c.timeInMillis = ms

        return c.get(Calendar.HOUR_OF_DAY) / 3
    }

    fun markManual(leaderId: Int, now: Long) {
        lastManual[leaderId] = now
    }

    fun sinceManual(leaderId: Int, now: Long): Long =
        now - (lastManual[leaderId] ?: 0L)

    // Primera vez que se ve la pila cuenta como "ahora" para no rotarla
    // nada más abrir el inicio
    fun lastAuto(leaderId: Int, now: Long): Long =
        lastAuto.getOrPut(leaderId) { now }

    fun markAuto(leaderId: Int, now: Long) {
        lastAuto[leaderId] = now
    }

    // Veces que se ha puesto este widget en cada franja del día
    fun counts(ctx: Context, id: Int): IntArray {
        val out = IntArray(SLOTS)

        try {
            val prefs = ctx.getSharedPreferences(STACK_PREFS, Context.MODE_PRIVATE)
            val o = JSONObject(prefs.getString(KEY_STACK_USAGE, "{}") ?: "{}")
            val a = o.optJSONArray(id.toString()) ?: return out

            for (i in 0 until min(SLOTS, a.length())) {
                out[i] = a.optInt(i, 0)
            }
        } catch (e: Exception) {
            // Datos ilegibles: se empieza de cero
        }

        return out
    }

    fun add(ctx: Context, id: Int, slot: Int) {
        try {
            val prefs = ctx.getSharedPreferences(STACK_PREFS, Context.MODE_PRIVATE)
            val o = JSONObject(prefs.getString(KEY_STACK_USAGE, "{}") ?: "{}")
            val cur = counts(ctx, id)

            cur[slot] = min(99, cur[slot] + 1)

            val arr = JSONArray()

            for (v in cur) arr.put(v)

            o.put(id.toString(), arr)

            prefs.edit().putString(KEY_STACK_USAGE, o.toString()).apply()
        } catch (e: Exception) {
            // No se pudo guardar: se pierde solo este aprendizaje
        }
    }
}

// ───────────── Smart Rotate ─────────────

internal fun HomeWidgets.smartRotateStart() {
    StackSmart.start(this)
}

internal fun HomeWidgets.smartRotateStop() {
    StackSmart.stop()
}

// Lo llama runStackAnim cuando el usuario cambia a mano el widget visible
internal fun HomeWidgets.smartRotateLearn(leader: WidgetItem) {
    val id = leader.stack.getOrNull(leader.active) ?: return
    val now = System.currentTimeMillis()

    StackSmart.add(home.act, id, StackSmart.slotOf(now))
    StackSmart.markManual(leader.id, now)
}

internal fun HomeWidgets.smartRotateTick() {
    val ctx = home.act

    val prefs = ctx.getSharedPreferences(STACK_PREFS, Context.MODE_PRIVATE)

    if (!prefs.getBoolean(KEY_STACK_ROTATE, true)) return

    // No se toca nada mientras se edita, hay una carpeta abierta o la
    // pantalla Edit Stack está abierta
    if (home.editMode || StackEditState.open || home.openFolderId != null) return

    val now = System.currentTimeMillis()
    val slot = StackSmart.slotOf(now)

    for (leader in items.values.toList()) {
        if (leader.stackLeader >= 0 || leader.stack.size < 2) continue
        if (leader.touching || leader.anim != null) continue

        if (StackSmart.sinceManual(leader.id, now) < StackSmart.AFTER_MANUAL_MS) {
            continue
        }

        val lastAuto = StackSmart.lastAuto(leader.id, now)

        // Widget que más se ha puesto en esta franja
        var best = -1
        var bestScore = 0

        for (i in leader.stack.indices) {
            val sc = StackSmart.counts(ctx, leader.stack[i])[slot]

            if (sc > bestScore) {
                best = i
                bestScore = sc
            }
        }

        var target = -1

        if (best >= 0 && bestScore >= 2) {
            val activeScore = leader.stack
                .getOrNull(leader.active)
                ?.let { StackSmart.counts(ctx, it)[slot] }
                ?: 0

            if (best != leader.active && bestScore > activeScore) target = best
        } else if (now - lastAuto >= StackSmart.ROTATE_EVERY_MS) {
            target = (leader.active + 1) % leader.stack.size
        }

        if (target >= 0) {
            StackSmart.markAuto(leader.id, now)

            smartSwitch(leader, target)
        }
    }
}

private fun HomeWidgets.smartSwitch(leader: WidgetItem, target: Int) {
    val t = target.coerceIn(0, leader.stack.size - 1)

    if (t == leader.active) return

    val visible = leader.page == home.currentPage

    // Si se ve y es el vecino, con la misma animación que al deslizar
    if (visible && t == leader.active + 1) {
        runStackAnim(leader, 1, false)
        return
    }

    if (visible && t == leader.active - 1) {
        runStackAnim(leader, -1, false)
        return
    }

    leader.active = t
    leader.scroll = 0f

    saveMeta()

    syncAnimationFrame()

    layer.invalidate()
    home.invalidate()
}

// ───────────── Widget Suggestions ─────────────

internal class StackSuggestion(
    val info: AppWidgetProviderInfo,
    val label: String,
    val preview: Drawable?
)

private val WORDS_MORNING = listOf(
    "weather", "clima", "calendar", "calendario", "news", "noticias",
    "clock", "reloj", "alarm", "remind", "todo", "task", "tarea"
)

private val WORDS_MIDDAY = listOf(
    "calendar", "calendario", "note", "nota", "task", "tarea", "map",
    "mail", "correo", "remind", "news", "noticias"
)

private val WORDS_EVENING = listOf(
    "music", "musica", "player", "podcast", "health", "salud", "fitness",
    "sleep", "photo", "foto", "battery", "bater", "weather", "clima", "tv"
)

private val WORDS_NIGHT = listOf(
    "sleep", "alarm", "clock", "reloj", "music", "musica", "battery",
    "bater", "weather", "clima"
)

private val WORDS_ALWAYS = listOf(
    "weather", "clock", "calendar", "music", "note", "photo", "battery",
    "remind", "health"
)

// Widgets instalados que caben en la pila, ordenados por lo bien que
// encajan ahora mismo
internal fun HomeWidgets.stackSuggestions(
    leader: WidgetItem,
    limit: Int = 2
): List<StackSuggestion> {
    val ctx = home.act
    val pm = ctx.packageManager
    val density = ctx.resources.displayMetrics.density

    val providers = try {
        mgr.installedProviders
    } catch (e: Throwable) {
        return emptyList()
    }

    // Lo que ya está en la pila no se sugiere
    val inStack = HashSet<String>()

    val members = if (leader.stack.isEmpty()) {
        listOf(leader.id)
    } else {
        leader.stack
    }

    for (id in members) {
        mgr.getAppWidgetInfo(id)?.provider?.flattenToString()?.let {
            inStack.add(it)
        }
    }

    // Apps de las que ya hay widgets en el inicio
    val onHome = HashSet<String>()

    for (o in items.values) {
        mgr.getAppWidgetInfo(o.id)?.provider?.packageName?.let {
            onHome.add(it)
        }
    }

    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

    val words = when {
        hour in 5..10 -> WORDS_MORNING
        hour in 11..16 -> WORDS_MIDDAY
        hour in 17..22 -> WORDS_EVENING
        else -> WORDS_NIGHT
    }

    class Cand(val info: AppWidgetProviderInfo, val label: String, val score: Int)

    val found = ArrayList<Cand>()

    for (info in providers) {
        if (info.provider.flattenToString() in inStack) continue
        if (info.provider.packageName == ctx.packageName) continue

        val home0 = AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN

        if ((info.widgetCategory and home0) == 0) continue

        // Tiene que caber en el tamaño de la pila
        val minW = if (info.minResizeWidth > 0) info.minResizeWidth else info.minWidth
        val minH = if (info.minResizeHeight > 0) info.minResizeHeight else info.minHeight

        val cw = ((minW / density + 30f) / 70f).toInt().coerceAtLeast(1)
        val ch = ((minH / density + 30f) / 70f).toInt().coerceAtLeast(1)

        if (cw > leader.cw || ch > leader.ch) continue

        val label = try {
            info.loadLabel(pm)?.toString().orEmpty()
        } catch (e: Throwable) {
            ""
        }.ifEmpty { info.provider.packageName }

        val text = (label + " " + info.provider.packageName).lowercase()

        var score = 0

        for (wd in words) if (text.contains(wd)) score += 10
        for (wd in WORDS_ALWAYS) if (text.contains(wd)) score += 1

        if (info.provider.packageName in onHome) score += 3

        if (score > 0) found.add(Cand(info, label, score))
    }

    found.sortWith(
        compareByDescending<Cand> { it.score }.thenBy { it.label.lowercase() }
    )

    val out = ArrayList<StackSuggestion>()
    val seenPkg = HashSet<String>()

    for (c in found) {
        if (out.size >= limit) break

        // Un solo widget por app
        if (!seenPkg.add(c.info.provider.packageName)) continue

        val preview = try {
            c.info.loadPreviewImage(ctx, 0)
        } catch (e: Throwable) {
            null
        }

        out.add(StackSuggestion(c.info, c.label, preview))
    }

    return out
}
