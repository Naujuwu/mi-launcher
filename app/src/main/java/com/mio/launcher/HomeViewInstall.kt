package com.mio.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageInstaller
import android.graphics.Bitmap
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
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.Executor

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
        val icon: Bitmap?
    )

    val byPkg = HashMap<String, Entry>()

    // Iconos provisionales (apps aún no instaladas) que están en `apps`
    var placeholders: MutableSet<AppItem> =
        Collections.newSetFromMap(IdentityHashMap())

    var callback: PackageInstaller.SessionCallback? = null
}

// Lee las sesiones activas. Devuelve true si cambió el conjunto de apps.
internal fun HomeView.syncInstalls(): Boolean {
    val before = InstallState.byPkg.keys.toSet()
    val fresh = HashMap<String, InstallState.Entry>()

    try {
        val la = act.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps

        la?.allPackageInstallerSessions?.forEach { s ->
            val pkg = s.appPackageName ?: return@forEach

            if (pkg == act.packageName) return@forEach

            // Las sesiones paradas y sin progreso suelen ser restos
            if (!s.isActive && s.progress <= 0f) return@forEach

            fresh[pkg] = InstallState.Entry(
                pkg,
                s.sessionId,
                s.progress,
                s.appLabel?.toString(),
                s.appIcon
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
                d.icon
            )
        } else {
            val key = FAKE_PKG + d.label

            fresh[key] = InstallState.Entry(key, -2, d.progress, d.label, d.icon)
        }
    }

    InstallState.byPkg.clear()
    InstallState.byPkg.putAll(fresh)

    return before != fresh.keys
}

// Clave de las apps que aún no existen en el sistema (solo tenemos su nombre)
internal const val FAKE_PKG = "play.dl:"

// Añade a `fresh` un icono provisional por cada app que se está
// descargando y todavía no está instalada. Al terminar la instalación la
// app real ocupa la misma casilla (misma clave); si se cancela, desaparece.
internal fun HomeView.addInstallPlaceholders(fresh: MutableMap<String, AppItem>) {
    syncInstalls()

    val keep: MutableSet<AppItem> = Collections.newSetFromMap(IdentityHashMap())

    for (e in InstallState.byPkg.values) {
        if (fresh.containsKey(e.pkg)) continue

        val prev = apps[e.pkg]

        val item = if (prev != null && prev in InstallState.placeholders) {
            prev
        } else {
            AppItem(e.label ?: e.pkg, e.pkg, placeholderIcon(e))
        }

        fresh[e.pkg] = item
        keep.add(item)
    }

    InstallState.placeholders = keep
}

private fun HomeView.placeholderIcon(e: InstallState.Entry): Bitmap {
    val d = if (e.icon != null) {
        BitmapDrawable(resources, e.icon)
    } else {
        ColorDrawable(0xFFB9BEC6.toInt())
    }

    return IconRenderer.roundedIcon(d, iconPx, squircle)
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

    // Con progreso 0 queda solo el anillo (en espera)
    if (p > 0.005f) {
        c.drawArc(instOval, -90f, 360f * p, true, instPie)
    }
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
