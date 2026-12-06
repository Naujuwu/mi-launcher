package com.mio.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageInstaller
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.widget.Toast

// Apps que se están descargando o actualizando: su menú es el de iOS
// (Prioritize Download, Cancel Download, Edit Home Screen, Share App y
// Require Face ID).
//
// Android no tiene "descargas de apps" propias: las hace la tienda y el
// sistema las expone como sesiones del instalador de paquetes. Un launcher
// predeterminado puede verlas; si no lo es, el sistema niega el acceso y la
// app simplemente se trata como una app normal.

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
    !store.isFolderSlot(pkg) && installSession(pkg) != null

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
internal fun HomeView.prioritizeDownload(pkg: String) {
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

    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, label)
        putExtra(
            Intent.EXTRA_TEXT,
            "https://play.google.com/store/apps/details?id=$pkg"
        )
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
