package com.mio.launcher

import android.app.Activity
import android.app.AlertDialog
import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import kotlin.math.max

/**
 * Pone en marcha el cristal líquido: lee el fondo de pantalla del sistema,
 * lo coloca "center crop" sobre la pantalla (igual que lo dibuja
 * WallpaperBackdropView) y se lo pasa al motor (LiquidGlass.install).
 *
 * Necesita Android 13+ y el permiso "acceso a todos los archivos" (el
 * manifiesto ya lo declara; aquí se pide una sola vez). Sin eso, o con un
 * fondo animado, no se instala nada y el inicio usa el vidrio plano.
 */
internal object LiquidGlassSetup {

    private val main = Handler(Looper.getMainLooper())

    private var loading = false
    private var loadedId = Int.MIN_VALUE
    private var bitmap: Bitmap? = null

    private var hookedView: View? = null
    private var lastW = 0
    private var lastH = 0

    fun refresh(
        act: Activity,
        home: HomeView,
        backdrop: WallpaperBackdropView,
        allowPrompt: Boolean
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

        LiquidGlass.wallpaperView = backdrop
        hook(home, backdrop)

        if (!Environment.isExternalStorageManager()) {
            if (allowPrompt) askAccess(act)
            return
        }

        val wm = WallpaperManager.getInstance(act)

        val id = try {
            wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
        } catch (e: Throwable) {
            return
        }

        // Mismo fondo y ya instalado: nada que hacer
        if (id == loadedId && LiquidGlass.ready()) return

        if (loading) return

        loading = true

        val dm = act.resources.displayMetrics
        val targetW = max(backdrop.width, dm.widthPixels)
        val targetH = max(backdrop.height, dm.heightPixels)

        Thread {
            val bmp = decode(wm, targetW, targetH)

            main.post {
                loading = false

                if (bmp != null) {
                    bitmap = bmp
                    loadedId = id
                    apply(home, backdrop)
                }
            }
        }.start()
    }

    // Libera el fondo y el motor (al cerrar la actividad)
    fun release() {
        loading = false
        loadedId = Int.MIN_VALUE
        bitmap = null
        hookedView = null
        lastW = 0
        lastH = 0

        LiquidGlass.clear()
        LiquidGlass.wallpaperView = null
    }

    // Si la vista del fondo cambia de tamaño, se recalcula la colocación
    private fun hook(home: HomeView, backdrop: View) {
        if (hookedView === backdrop) return

        hookedView = backdrop

        backdrop.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
            val w = r - l
            val h = b - t

            if (bitmap != null && w > 0 && h > 0 && (w != lastW || h != lastH)) {
                apply(home, v)
            }
        }
    }

    private fun apply(home: HomeView, backdrop: View) {
        val bmp = bitmap ?: return

        val dm = home.resources.displayMetrics
        val w = if (backdrop.width > 0) backdrop.width else dm.widthPixels
        val h = if (backdrop.height > 0) backdrop.height else dm.heightPixels

        lastW = w
        lastH = h

        // Center crop: pantalla = bitmap * escala - desplazamiento
        // Se agranda un poco (ParallaxTilt.OVERSCAN) para tener margen con el
        // que mover el fondo sin que se vean los bordes
        val scale = max(
            w / bmp.width.toFloat(),
            h / bmp.height.toFloat()
        ) * (1f + 2f * ParallaxTilt.OVERSCAN)

        val wallX = (bmp.width * scale - w) / 2f
        val wallY = (bmp.height * scale - h) / 2f

        LiquidGlass.install(home, bmp, scale, wallX, wallY)

        home.invalidate()
    }

    // Lee el fondo del sistema reduciéndolo (potencias de 2) hasta que sea
    // lo más pequeño que aún cubra la pantalla
    private fun decode(
        wm: WallpaperManager,
        targetW: Int,
        targetH: Int
    ): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }

            val first = wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)
                ?: return null

            first.use {
                BitmapFactory.decodeFileDescriptor(
                    it.fileDescriptor, null, bounds
                )
            }

            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1

            while (
                bounds.outWidth / (sample * 2) >= targetW &&
                bounds.outHeight / (sample * 2) >= targetH
            ) {
                sample *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }

            val second = wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)
                ?: return null

            second.use {
                BitmapFactory.decodeFileDescriptor(
                    it.fileDescriptor, null, opts
                )
            }
        } catch (e: Throwable) {
            null
        }
    }

    private fun askAccess(act: Activity) {
        if (act.isFinishing) return

        val prefs = act.getSharedPreferences(
            "layout",
            Context.MODE_PRIVATE
        )

        if (prefs.getBoolean("askedStorage", false)) return

        prefs.edit()
            .putBoolean("askedStorage", true)
            .apply()

        AlertDialog.Builder(act)
            .setTitle("Cristal líquido")
            .setMessage(
                "Para que el cristal refracte tu fondo de pantalla, permite el acceso a todos los archivos para Mi Launcher."
            )
            .setPositiveButton("Activar") { _, _ ->
                try {
                    act.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + act.packageName)
                        )
                    )
                } catch (e: Exception) {
                    act.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION
                        )
                    )
                }
            }
            .setNegativeButton("Ahora no", null)
            .show()
    }
}
