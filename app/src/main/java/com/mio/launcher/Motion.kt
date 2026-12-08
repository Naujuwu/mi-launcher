package com.mio.launcher

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.view.animation.PathInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

// ───────────── Motion Engine ─────────────
// Un solo sitio para todos los tiempos, curvas y springs del launcher.
// ValueAnimator ya respeta la escala de animación del sistema y
// "Quitar animaciones"; lo que va por reloj (wiggle) mira enabled().

object Motion {

    // Duraciones base
    const val QUICK = 180L      // respuestas pequeñas: puntos, menús, badges
    const val STANDARD = 280L   // transiciones principales
    const val EXIT = 220L       // cierres: un poco más rápidos que la entrada

    // Escala discreta: 0.94 – 1.00
    const val SCALE_MIN = 0.94f

    // Springs (respuesta en segundos, damping 1: sin rebote)
    const val PAGE_RESPONSE = 0.32f
    const val FLING_RESPONSE = 0.55f

    // Velocidad mínima (dp/s) para que un deslizamiento rápido cambie de página
    const val FLICK_DP = 450f

    // Edición: oscilación sutil
    private const val WIGGLE_DEG = 1.4f
    private const val WIGGLE_PERIOD_MS = 260f

    /** Fast out, smooth in: arranca rápido y se posa suave, sin overshoot. */
    val curve: TimeInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

    /** false si el sistema tiene las animaciones desactivadas. */
    fun enabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

    /** Momento en que se entró a modo edición (lo fija HomeView). */
    var editSince = 0L

    /**
     * Spring críticamente amortiguado convertido en interpolador, para usarlo
     * con un ValueAnimator normal (cancel, listeners y escala del sistema
     * siguen funcionando igual). Arranca con la velocidad del dedo y nunca
     * pasa del destino.
     */
    private class SpringCurve(
        private val omega: Float,
        private val v0n: Float,
        private val seconds: Float
    ) : TimeInterpolator {
        override fun getInterpolation(input: Float): Float {
            if (input >= 1f) return 1f

            val t = input * seconds
            val d = (1f + (omega - v0n) * t) * exp(-omega * t)

            return (1f - d).coerceAtMost(1f)
        }
    }

    /**
     * Configura [a] (un ValueAnimator.ofFloat(from, to)) como spring.
     * [velocity] va en unidades por segundo, en la dirección de from → to.
     */
    fun spring(
        a: ValueAnimator,
        from: Float,
        to: Float,
        velocity: Float = 0f,
        response: Float = PAGE_RESPONSE
    ) {
        val dist = to - from

        if (abs(dist) < 0.5f) {
            a.duration = 0L
            return
        }

        val omega = (2f * PI.toFloat()) / response

        // Velocidad en "progreso por segundo"; limitada a omega para que no
        // haya overshoot aunque el dedo vaya muy rápido
        val v0n = (velocity / dist).coerceIn(-3f * omega, omega)

        // Tiempo hasta quedar a menos de medio píxel del destino
        val eps = 0.5f / abs(dist)
        var t = 0f

        while (t < 1.2f) {
            t += 0.004f
            val d = (1f + (omega - v0n) * t) * exp(-omega * t)
            if (abs(d) < eps) break
        }

        a.duration = (t * 1000f).toLong()
        a.interpolator = SpringCurve(omega, v0n, t)
    }

    /** Configura [a] como transición estándar con la curva común. */
    fun standard(a: ValueAnimator, entering: Boolean) {
        a.duration = if (entering) STANDARD else EXIT
        a.interpolator = curve
    }

    /** Configura [a] como respuesta rápida. */
    fun quick(a: ValueAnimator) {
        a.duration = QUICK
        a.interpolator = curve
    }

    /**
     * Ángulo (grados) de la oscilación de edición para un icono.
     * Cada icono tiene su propia fase y un periodo ligeramente distinto,
     * así no se mueven todos en bloque. Entra de forma gradual.
     */
    fun wiggle(key: String, now: Long): Float {
        if (!enabled()) return 0f

        val h = key.hashCode()
        val phase = ((h and 0xFFFF) / 65535f) * 2f * PI.toFloat()
        val period = WIGGLE_PERIOD_MS + ((h ushr 16) and 0x1F)
        val ramp = ((now - editSince) / QUICK.toFloat()).coerceIn(0f, 1f)

        // Fracción del ciclo en doble precisión (uptime es un número grande)
        val cycle = ((now.toDouble() / period) % 1.0).toFloat()

        return WIGGLE_DEG * ramp *
            sin(2f * PI.toFloat() * cycle + phase)
    }

    /** Escala del "aterrizaje" al volver de una app (p = 0 → 1). */
    fun landingScale(p: Float): Float =
        SCALE_MIN + (1f - SCALE_MIN) * p
}
