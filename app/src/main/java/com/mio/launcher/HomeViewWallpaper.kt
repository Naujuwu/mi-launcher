package com.mio.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.View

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
internal class WallpaperBackdropView(ctx: Context) : View(ctx) {

    // El velo de "Dim wallpaper" vive en el fondo de la ventana, que este
    // fondo tapa: se vuelve a dibujar aquí encima de la imagen
    var dim: android.graphics.drawable.ColorDrawable? = null

    private val matrix = Matrix()
    private val loc = IntArray(2)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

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
