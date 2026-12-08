package com.mio.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.content.Context
import android.graphics.RectF
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.widget.Toast

internal fun HomeView.showDots() {
    ui.removeCallbacks(hideDots)
    animateDots(1f)
}

internal fun HomeView.scheduleHideDots() {
    ui.removeCallbacks(hideDots)
    ui.postDelayed(hideDots, 800)
}

internal fun HomeView.animateDots(target: Float) {
    if (dotsTarget == target) return

    dotsTarget = target
    dotsAnimator?.cancel()

    val a = ValueAnimator.ofFloat(dotsMix, target)
    Motion.quick(a)

    a.addUpdateListener {
        dotsMix = it.animatedValue as Float
        invalidate()
    }

    dotsAnimator = a
    a.start()
}

// Rectángulo del icono de una casilla del inicio o del dock
internal fun HomeView.homeIconRect(inDock: Boolean, idx: Int): RectF {
    if (inDock) {
        val cx = dockLeft + (idx + 0.5f) * dockPitch
        val top = dockRect.centerY() - dockIcon / 2f

        return RectF(cx - dockIcon / 2f, top, cx + dockIcon / 2f, top + dockIcon)
    }

    val col = idx % cols
    val row = idx / cols

    val cx = gridLeft + (col + 0.5f) * cellW

    val top = gridTop +
        row * cellH +
        (cellH - iconSize - dp(18f)) / 2f

    return RectF(cx - iconSize / 2f, top, cx + iconSize / 2f, top + iconSize)
}

// Abre la app con un zoom que nace en el icono pulsado
internal fun HomeView.launch(pkg: String, src: RectF? = null) {
    // App descargándose: el toque pausa o reanuda, como en iOS
    if (toggleDownload(pkg)) return

    // App con "Require Face ID": pide autenticación antes de abrirla
    if (isAppLocked(pkg)) {
        requireAuth("Face ID", "Desbloquea para abrir la app") {
            launchNow(pkg, src)
        }
        return
    }

    launchNow(pkg, src)
}

private fun HomeView.launchNow(pkg: String, src: RectF?) {
    act.packageManager
        .getLaunchIntentForPackage(pkg)
        ?.let {
            libPushRecent(pkg)
            libLockHidden()

            val opts = try {
                val r = src ?: RectF(
                    width / 2f - dp(30f),
                    height / 2f - dp(30f),
                    width / 2f + dp(30f),
                    height / 2f + dp(30f)
                )

                ActivityOptions.makeScaleUpAnimation(
                    this,
                    r.left.toInt(),
                    r.top.toInt(),
                    r.width().toInt().coerceAtLeast(1),
                    r.height().toInt().coerceAtLeast(1)
                ).toBundle()
            } catch (e: Exception) {
                null
            }

            // Al volver, el icono de origen "aterriza" (0.94 → 1.00)
            landingPkg = if (src != null) pkg else null

            act.startActivity(it, opts)
        }
}

// ───────────── Aterrizaje al volver de una app ─────────────

// Lo llama HomeView al recuperar el foco de la ventana
internal fun HomeView.startLanding() {
    val pkg = landingPkg ?: return

    // Cancelar el anterior limpia landingPkg; se restaura enseguida
    landingAnim?.cancel()
    landingPkg = pkg

    if (!Motion.enabled()) {
        landingPkg = null
        landingP = 1f
        return
    }

    val a = ValueAnimator.ofFloat(0f, 1f)
    Motion.standard(a, entering = true)

    a.addUpdateListener {
        landingP = it.animatedValue as Float
        invalidate()
    }

    a.addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            landingPkg = null
            landingP = 1f
            invalidate()
        }
    })

    landingP = 0f
    landingAnim = a
    a.start()
}

// Escala del icono [slot] durante el aterrizaje (1 si no aplica)
internal fun HomeView.landingScaleFor(slot: String): Float =
    if (slot == landingPkg && landingAnim?.isRunning == true) {
        Motion.landingScale(landingP)
    } else {
        1f
    }

// ───────────── Páginas ─────────────

// true mientras el dedo interrumpe la animación de página: así el
// desplazamiento que quedaba se conserva y no hay salto
private var pageInterrupting = false

// Toque sobre una página en movimiento: la frena donde está
internal fun HomeView.interruptPage() {
    pageInterrupting = true
    pageAnimator?.cancel()
    pageInterrupting = false
}

// [velocity] = velocidad del dedo en px/s (positiva hacia la derecha)
internal fun HomeView.animateToPage(target: Int, velocity: Float = 0f) {
    if (target < 0 || target > store.pages.size) return

    pageAnimator?.cancel()
    showDots()

    val from = pageOffset

    val to = when {
        target > currentPage -> -width.toFloat()
        target < currentPage -> width.toFloat()
        else -> 0f
    }

    // Spring sin rebote que arranca con la velocidad del dedo
    val a = ValueAnimator.ofFloat(from, to)
    Motion.spring(a, from, to, velocity, Motion.PAGE_RESPONSE)

    a.addUpdateListener {
        pageOffset = it.animatedValue as Float
        // Mantiene los AppWidgetHostView sincronizados con el mismo fotograma
        // que HomeView; evita que el shape se deslice con retraso entre páginas.
        HomeWidgetsRegistry.get(this)?.syncAnimationFrame()
        invalidate()
    }

    a.addListener(object : AnimatorListenerAdapter() {
        private var cancelled = false

        override fun onAnimationCancel(animation: Animator) {
            cancelled = true
        }

        override fun onAnimationEnd(animation: Animator) {
            // Interrumpida por el dedo: lo que faltaba se conserva,
            // ya relativo a la página de destino
            val keep = if (cancelled && pageInterrupting) {
                pageOffset - to
            } else {
                0f
            }

            currentPage = target
            pageOffset = keep
            HomeWidgetsRegistry.get(this@animateToPage)?.syncAnimationFrame()

            if (currentPage != store.pages.size) libReset()
            scheduleHideDots()
            invalidate()
        }
    })

    pageAnimator = a
    a.start()
}

// ───────────── Require Face ID ─────────────

private fun HomeView.lockPrefs() =
    act.getSharedPreferences("applock", Context.MODE_PRIVATE)

internal fun HomeView.isAppLocked(pkg: String): Boolean =
    (lockPrefs().getStringSet("locked", emptySet()) ?: emptySet())
        .contains(pkg)

internal fun HomeView.lockLabel(pkg: String): String =
    if (isAppLocked(pkg)) "Don\u2019t Require Face ID" else "Require Face ID"

internal fun HomeView.setAppLocked(pkg: String, locked: Boolean) {
    val set = HashSet(
        lockPrefs().getStringSet("locked", emptySet()) ?: emptySet()
    )

    if (locked) set.add(pkg) else set.remove(pkg)

    lockPrefs().edit().putStringSet("locked", set).apply()
}

// Activar es directo; quitar el bloqueo pide autenticarse primero
internal fun HomeView.toggleAppLock(pkg: String) {
    if (isAppLocked(pkg)) {
        requireAuth("Face ID", "Autent\u00edcate para quitar el bloqueo") {
            setAppLocked(pkg, false)
            invalidate()
        }
    } else {
        setAppLocked(pkg, true)
        invalidate()
    }
}

internal fun HomeView.requireAuth(
    title: String,
    subtitle: String,
    onSuccess: () -> Unit
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        Toast.makeText(
            act,
            "Face ID requiere Android 9 o superior",
            Toast.LENGTH_SHORT
        ).show()
        return
    }

    val executor = act.mainExecutor

    val builder = BiometricPrompt.Builder(act)
        .setTitle(title)
        .setSubtitle(subtitle)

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
                    errString ?: "No se pudo autenticar",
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
            "Configura un bloqueo de pantalla para usar Face ID",
            Toast.LENGTH_LONG
        ).show()
    }
}
