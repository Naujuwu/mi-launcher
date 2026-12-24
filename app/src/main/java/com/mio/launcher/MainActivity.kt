
package com.mio.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : Activity() {

    private lateinit var home: HomeView
    private lateinit var widgets: HomeWidgets

    private var dockGlassOverlay: DockGlassOverlay? = null

    // Parallax del fondo con el giroscopio (ParallaxTilt.kt)
    private var parallax: ParallaxTilt? = null

    // Fondo de pantalla que dibuja el propio inicio (lo que refracta el cristal)
    private var wallpaperBackdrop: WallpaperBackdropView? = null

    // Las apps solo se vuelven a leer si cambió algún paquete: antes se
    // releían (y redibujaban) todas al volver de cualquier app
    private var appsLoaded = false
    private var changedSeq = 0

    // true mientras el launcher está a la vista y activo
    private var onScreen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Fuente SF Pro desde assets/fonts (antes de crear las vistas)
        SfFont.init(this)

        // Mostrar el wallpaper detrás del launcher.
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER
        )

        window.setBackgroundDrawable(
            ColorDrawable(Color.TRANSPARENT)
        )

        WindowCompat.setDecorFitsSystemWindows(window, false)

        home = HomeView(this)

        // "Dim wallpaper": el velo es el fondo de la ventana, así solo
        // oscurece el wallpaper y no los widgets
        window.setBackgroundDrawable(home.dimBackground)

        // Los widgets viven en una capa detrás del inicio (HomeViewWidgets.kt)
        widgets = HomeWidgets(this, home)
        setContentView(widgets.root)
        widgets.attach()

        // Capa más profunda: el fondo de pantalla del cristal. Solo dibuja
        // cuando el cristal está listo; si no, se ve el fondo del sistema.
        wallpaperBackdrop = WallpaperBackdropView(this).also {
            it.dim = home.dimBackground

            widgets.root.addView(
                it,
                0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }

        // Crear el overlay independiente del Dock.
        dockGlassOverlay = DockGlassOverlay(
            this,
            home
        ).also {
            it.attach()
        }

        ViewCompat.setOnApplyWindowInsetsListener(home) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars()
            )

            home.setInsets(
                bars.top,
                bars.bottom
            )

            // El teclado (búsqueda de widgets) cambia el área útil de la lista
            home.invalidate()

            insets
        }

        ViewCompat.requestApplyInsets(home)

        parallax = ParallaxTilt(this) { nx, ny ->
            LiquidGlass.setParallax(nx, ny)
            home.invalidate()

            // El cristal de los widgets se dibuja en su propia capa (detrás
            // del inicio): si no se redibuja, refracta el fondo en su posición
            // anterior y parece que va con retraso
            if (::widgets.isInitialized) {
                widgets.layer.invalidate()
                widgets.root.dragOverlay.invalidate()
            }
        }

        // Interruptor "Wallpaper Motion" de Customize
        home.onWallpaperMotion = { on ->
            if (on) {
                parallax?.start()
            } else {
                parallax?.stop()

                // El fondo (y el cristal) vuelven al centro
                LiquidGlass.setParallax(0f, 0f)
                wallpaperBackdrop?.invalidate()
                widgets.layer.invalidate()
                widgets.root.dragOverlay.invalidate()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        widgets.start()
    }

    override fun onStop() {
        widgets.stop()
        super.onStop()
    }

    override fun onPause() {
        onScreen = false
        parallax?.stop()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        onScreen = true
        if (home.wallpaperMotion) parallax?.start()

        if (appsNeedReload()) home.reloadAppsAsync()

        reloadWidgetsWhenReady()

        val askedNotif = checkNotificationAccess()

        // Cristal líquido: carga el fondo (y pide el permiso una sola vez,
        // sin apilarse con el diálogo de notificaciones)
        wallpaperBackdrop?.let {
            LiquidGlassSetup.refresh(this, home, it, !askedNotif)
        }
    }

    private var widgetsWaiting = false

    // widgets.reload() lee y GUARDA la distribución del inicio. En un arranque
    // en frío (el sistema mató el proceso) la distribución aún no está cargada:
    // reload() tomaba todos los widgets por rotos y guardaba el inicio vacío,
    // y por eso las apps se reordenaban. Hay que esperar a que se cargue.
    private fun reloadWidgetsWhenReady() {
        if (home.loaded) {
            widgets.reload()
            return
        }

        if (widgetsWaiting) return

        widgetsWaiting = true

        val check = object : Runnable {
            var tries = 0

            override fun run() {
                if (isDestroyed || isFinishing) {
                    widgetsWaiting = false
                    return
                }

                if (home.loaded) {
                    widgetsWaiting = false
                    widgets.reload()
                    return
                }

                if (++tries > 200) {
                    widgetsWaiting = false
                    return
                }

                home.postDelayed(this, 50L)
            }
        }

        home.postDelayed(check, 50L)
    }

    // true la primera vez y cada vez que se instala, actualiza o quita una app
    private fun appsNeedReload(): Boolean {
        val pm = packageManager

        if (!appsLoaded) {
            appsLoaded = true

            // El número se toma antes de cargar para no perder cambios
            try {
                changedSeq = pm.getChangedPackages(0)?.sequenceNumber ?: 0
            } catch (e: Throwable) {
                changedSeq = 0
            }

            return true
        }

        return try {
            val changed = pm.getChangedPackages(changedSeq)

            if (changed != null) {
                changedSeq = changed.sequenceNumber
                true
            } else {
                false
            }
        } catch (e: Throwable) {
            // Sin información: se recarga como antes
            true
        }
    }

    @Deprecated("Resultado de añadir/configurar un widget")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        if (widgets.handleResult(requestCode, resultCode, data)) return

        // Foto elegida en Edit Wallpaper
        if (home.handleWallpaperResult(requestCode, resultCode, data)) return

        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun hasNotifAccess(): Boolean {
        val flat = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        ) ?: return false

        return flat.split(":").any {
            ComponentName.unflattenFromString(it)?.packageName == packageName
        }
    }

    // Devuelve true si mostró el diálogo de notificaciones
    private fun checkNotificationAccess(): Boolean {
        if (hasNotifAccess()) {
            if (!NotifService.connected) {
                try {
                    NotificationListenerService.requestRebind(
                        ComponentName(
                            this,
                            NotifService::class.java
                        )
                    )
                } catch (e: Exception) {
                    // Sin acceso todavía.
                }
            }

            return false
        }

        val prefs = getSharedPreferences(
            "layout",
            Context.MODE_PRIVATE
        )

        if (prefs.getBoolean("askedNotif", false)) return false

        prefs.edit()
            .putBoolean("askedNotif", true)
            .apply()

        AlertDialog.Builder(this)
            .setTitle("Globos de notificaciones")
            .setMessage(
                "Para mostrar los números sobre los iconos, activa el acceso a notificaciones para Mi Launcher."
            )
            .setPositiveButton("Activar") { _, _ ->
                startActivity(
                    Intent(
                        Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
                    )
                )
            }
            .setNegativeButton("Ahora no", null)
            .show()

        return true
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)

        // Gesto de inicio: si vienes de otra app se vuelve a la página donde
        // lo dejaste; solo si ya estabas en el inicio salta a la primera
        if (onScreen) {
            home.goToFirstPage()
        } else {
            home.invalidate()
        }
    }

    @Deprecated("Launcher: el gesto atrás da un solo paso")
    override fun onBackPressed() {
        home.goBack()
    }

    override fun onDestroy() {
        parallax?.stop()
        parallax = null

        wallpaperBackdrop?.let {
            if (::widgets.isInitialized) {
                widgets.root.removeView(it)
            }
        }
        wallpaperBackdrop = null

        LiquidGlassSetup.release()

        widgets.detach()

        dockGlassOverlay?.detach()
        dockGlassOverlay = null

        super.onDestroy()
    }
}
