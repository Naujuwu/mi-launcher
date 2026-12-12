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

    private var appDragOverlay: AppDragOverlayView? = null

    // Fondo de pantalla que dibuja el propio inicio (lo que refracta el cristal)
    private var wallpaperBackdrop: WallpaperBackdropView? = null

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

        // Los widgets viven en una capa detrás del inicio (HomeViewWidgets.kt)
        widgets = HomeWidgets(this, home)
        setContentView(widgets.root)
        widgets.attach()

        // Capa más profunda: el fondo de pantalla del cristal. Solo dibuja
        // cuando el cristal está listo; si no, se ve el fondo del sistema.
        wallpaperBackdrop = WallpaperBackdropView(this).also {
            widgets.root.addView(
                it,
                0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }

        // Última capa visual: la app/carpeta sostenida siempre queda encima
        // de HomeView, los widgets y las decoraciones de dragOverlay.
        appDragOverlay = AppDragOverlayView(this, home).also {
            widgets.root.addView(
                it,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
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
    }

    override fun onStart() {
        super.onStart()
        widgets.start()
    }

    override fun onStop() {
        widgets.stop()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()

        home.reloadApps()
        widgets.reload()

        val askedNotif = checkNotificationAccess()

        // Cristal líquido: carga el fondo (y pide el permiso una sola vez,
        // sin apilarse con el diálogo de notificaciones)
        wallpaperBackdrop?.let {
            LiquidGlassSetup.refresh(this, home, it, !askedNotif)
        }
    }

    @Deprecated("Resultado de añadir/configurar un widget")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        if (widgets.handleResult(requestCode, resultCode, data)) return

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
        home.goToFirstPage()
    }

    @Deprecated("Launcher: el gesto atrás da un solo paso")
    override fun onBackPressed() {
        home.goBack()
    }

    override fun onDestroy() {
        appDragOverlay?.let {
            if (::widgets.isInitialized) {
                widgets.root.removeView(it)
            }
        }
        appDragOverlay = null

        wallpaperBackdrop?.let {
            if (::widgets.isInitialized) {
                widgets.root.removeView(it)
            }
        }
        wallpaperBackdrop = null

        LiquidGlassSetup.release()

        widgets.detach()

        super.onDestroy()
    }
}
