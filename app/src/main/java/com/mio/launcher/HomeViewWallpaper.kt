package com.mio.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import kotlin.math.roundToInt

/**
 * Fondo de pantalla dibujado por el propio inicio.
 *
 * Antes el wallpaper lo pintaba el sistema y el cristal líquido refractaba una
 * copia que él calculaba a su manera; si el sistema lo coloca o lo amplía de
 * otra forma (zoom extra, recortes, parallax...), el cristal mostraba un trozo
 * más pequeño y desplazado que no encajaba con el resto del fondo.
 *
 * Ahora, cuando el cristal está listo, esta vista dibuja la MISMA imagen con
 * la MISMA escala y el MISMO desplazamiento que usa el shader
 * (LiquidGlass.bgScale / wallX / wallY), así que lo que se refracta es
 * exactamente lo que se ve. Si el cristal no está listo (sin permiso de
 * archivos, Android < 13...) no dibuja nada y se ve el fondo del sistema.
 */
// Desenfoque del wallpaper en Search y App Library (súbelo o bájalo aquí)
private const val BACKDROP_BLUR_DP = 24f

// Desenfoque del wallpaper SOLO en App Library (0 = fondo nítido)
private const val LIBRARY_BACKDROP_BLUR_DP = 0f

// Único sitio que decide el desenfoque del wallpaper: se calcula una vez por
// fotograma y gana el más fuerte, así dos pantallas no se pisan (parpadeo)
internal fun HomeView.syncWallpaperBlur() {
    val view = LiquidGlass.wallpaperView as? WallpaperBackdropView ?: return

    val libOff = (store.pages.size - currentPage) * width + pageOffset

    val library = if (width > 0) {
        (1f - kotlin.math.abs(libOff.toFloat()) / width).coerceIn(0f, 1f)
    } else {
        0f
    }

    val folder = if (openFolderId != null) {
        folderProgress.coerceIn(0f, 1f)
    } else {
        0f
    }

    view.setBlur(
        maxOf(
            LIBRARY_BACKDROP_BLUR_DP * library,
            BACKDROP_BLUR_DP * search.t,
            FOLDER_BLUR_DP * folder,
            26f * StackEditState.blur
        )
    )
}

internal class WallpaperBackdropView(ctx: Context) : View(ctx) {

    // El velo de "Dim wallpaper" vive en el fondo de la ventana, que este
    // fondo tapa: se vuelve a dibujar aquí encima de la imagen
    var dim: android.graphics.drawable.ColorDrawable? = null

    private val matrix = Matrix()
    private val loc = IntArray(2)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private var blurPx = 0

    // Desenfoca SOLO el wallpaper (esta vista); iconos y texto van en otra.
    fun setBlur(radiusDp: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return

        val px = (radiusDp * resources.displayMetrics.density).roundToInt()

        if (px == blurPx) return

        blurPx = px

        setRenderEffect(
            if (px > 0) {
                RenderEffect.createBlurEffect(
                    px.toFloat(), px.toFloat(), Shader.TileMode.CLAMP
                )
            } else {
                null
            }
        )
    }

    override fun onDraw(c: Canvas) {
        if (!LiquidGlass.ready()) return

        val bmp = LiquidGlass.wallpaper ?: return

        if (bmp.isRecycled) return

        // El shader usa coordenadas de pantalla: pantalla = bitmap * escala -
        // desplazamiento. Se pasa a coordenadas de esta vista restando su
        // posición en pantalla.
        getLocationOnScreen(loc)

        val s = LiquidGlass.bgScale

        matrix.reset()
        matrix.postScale(s, s)
        matrix.postTranslate(
            -LiquidGlass.wallX - loc[0],
            -LiquidGlass.wallY - loc[1]
        )

        c.drawBitmap(bmp, matrix, paint)

        dim?.let {
            val col = it.color

            if ((col ushr 24) > 0) c.drawColor(col)
        }
    }
}
