package com.mio.launcher

import android.app.Notification
import android.app.PendingIntent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class NotifService : NotificationListenerService() {

    companion object {
        @Volatile var counts: Map<String, Int> = emptyMap()
        @Volatile var dnd: Boolean = false
        @Volatile var connected: Boolean = false
        var onChanged: (() -> Unit)? = null

        // Descargas de Play Store en curso (leídas de sus notificaciones de
        // progreso): sirven de respaldo cuando el sistema no deja ver las
        // sesiones del instalador de paquetes
        class Download(
            val label: String,
            val progress: Float,
            val icon: Bitmap?,
            // Botón Pausar/Reanudar de la notificación (si la tienda lo trae)
            val toggle: PendingIntent? = null,
            // true si el botón disponible es "Reanudar": la descarga está parada
            val paused: Boolean = false,
            // Abre la tienda (respaldo cuando no hay botón de pausa)
            val open: PendingIntent? = null
        )

        @Volatile var downloads: List<Download> = emptyList()
        var onDownloadsChanged: (() -> Unit)? = null

        const val PLAY_STORE = "com.android.vending"

        // Se compilan una sola vez (antes, en cada notificación)
        private val RESUME_RE = Regex(
            "reanud|resume|continu|reintent|retry|resum|reprend|fortsetz",
            RegexOption.IGNORE_CASE
        )

        private val PAUSE_RE = Regex(
            "paus|detener|stop|anhalt|suspend",
            RegexOption.IGNORE_CASE
        )

        private val PAUSED_TEXT_RE = Regex(
            "en pausa|paused|pausad",
            RegexOption.IGNORE_CASE
        )

        // Una descarga de la tienda o un juego publican su notificación
        // varias veces por segundo: se agrupan en una sola lectura
        private const val REFRESH_DELAY_MS = 300L
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private val refreshRun = Runnable { refresh() }

    private fun scheduleRefresh() {
        handler.removeCallbacks(refreshRun)
        handler.postDelayed(refreshRun, REFRESH_DELAY_MS)
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshRun)
        super.onDestroy()
    }

    override fun onListenerConnected() {
        connected = true
        refresh()
    }

    override fun onListenerDisconnected() {
        connected = false
        counts = emptyMap()

        val had = downloads.isNotEmpty()
        downloads = emptyList()

        onChanged?.invoke()

        if (had) onDownloadsChanged?.invoke()
    }

    // Las notificaciones en curso (música, cronómetros, llamadas...) se
    // actualizan sin parar y no cuentan en los globos: leerlas todas de nuevo
    // cada vez despertaba al launcher en segundo plano. Solo las de Play Store
    // importan (descargas con progreso)
    private fun irrelevant(sbn: StatusBarNotification?): Boolean {
        if (sbn == null) return false
        if (sbn.packageName == PLAY_STORE) return false

        return (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (irrelevant(sbn)) return

        scheduleRefresh()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (irrelevant(sbn)) return

        scheduleRefresh()
    }

    override fun onInterruptionFilterChanged(interruptionFilter: Int) {
        scheduleRefresh()
    }

    private fun refresh() {
        val map = HashMap<String, Int>()
        val dl = ArrayList<Download>()
        try {
            val list = activeNotifications ?: emptyArray()
            for (sbn in list) {
                val flags = sbn.notification.flags

                // Descarga o instalación de Play Store con barra de progreso
                if (
                    sbn.packageName == PLAY_STORE &&
                    (flags and Notification.FLAG_GROUP_SUMMARY) == 0
                ) {
                    readDownload(sbn)?.let { dl.add(it) }
                }

                if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
                if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) continue
                if (!sbn.isClearable) continue
                map[sbn.packageName] = (map[sbn.packageName] ?: 0) + 1
            }
        } catch (e: Exception) {
            // el sistema aún no nos conectó
        }
        val countsChanged = counts != map

        counts = map

        val hadDownloads = downloads.isNotEmpty()
        downloads = dl

        val f = currentInterruptionFilter
        val newDnd = f == INTERRUPTION_FILTER_PRIORITY ||
            f == INTERRUPTION_FILTER_NONE ||
            f == INTERRUPTION_FILTER_ALARMS

        val dndChanged = newDnd != dnd

        dnd = newDnd

        // Solo se redibuja el inicio si los globos realmente cambiaron
        if (countsChanged || dndChanged) onChanged?.invoke()

        if (dl.isNotEmpty() || hadDownloads) onDownloadsChanged?.invoke()
    }

    private fun readDownload(sbn: StatusBarNotification): Download? {
        return try {
            val n = sbn.notification
            val ex = n.extras ?: return null

            val title = ex.getCharSequence(Notification.EXTRA_TITLE)
                ?.toString()
                ?.trim()
                .orEmpty()

            if (title.isEmpty()) return null

            val max = ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
            val cur = ex.getInt(Notification.EXTRA_PROGRESS, 0)
            val indeterminate =
                ex.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)

            // Sin barra de progreso no es una descarga
            if (max <= 0 && !indeterminate) return null

            val progress = if (max > 0 && !indeterminate) {
                (cur.toFloat() / max).coerceIn(0f, 1f)
            } else {
                0f
            }

            var icon: Bitmap? = null

            try {
                val d = n.getLargeIcon()?.loadDrawable(this)

                if (d != null) {
                    val w = d.intrinsicWidth.coerceAtLeast(1)
                    val h = d.intrinsicHeight.coerceAtLeast(1)

                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

                    d.setBounds(0, 0, w, h)
                    d.draw(Canvas(bmp))

                    icon = bmp
                }
            } catch (e: Exception) {
                // sin icono grande
            }

            if (icon == null) {
                icon = ex.get(Notification.EXTRA_LARGE_ICON) as? Bitmap
            }

            // Botones de la notificación: Pausar / Reanudar / Cancelar
            var toggle: PendingIntent? = null
            var paused = false

            try {
                n.actions?.forEach { a ->
                    val t = a.title?.toString().orEmpty()

                    if (toggle == null && RESUME_RE.containsMatchIn(t)) {
                        toggle = a.actionIntent
                        paused = true
                    }
                }

                if (toggle == null) {
                    n.actions?.forEach { a ->
                        val t = a.title?.toString().orEmpty()

                        if (toggle == null && PAUSE_RE.containsMatchIn(t)) {
                            toggle = a.actionIntent
                        }
                    }
                }

                // Texto "En pausa" / "Paused" sin botón reconocible
                if (!paused) {
                    val txt = (
                        ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                            .orEmpty() + " " +
                            ex.getCharSequence(Notification.EXTRA_SUB_TEXT)
                                ?.toString().orEmpty()
                        )

                    if (PAUSED_TEXT_RE.containsMatchIn(txt)) {
                        paused = true
                    }
                }
            } catch (e: Exception) {
                // sin botones legibles
            }

            Download(title, progress, icon, toggle, paused, n.contentIntent)
        } catch (e: Exception) {
            null
        }
    }
}
