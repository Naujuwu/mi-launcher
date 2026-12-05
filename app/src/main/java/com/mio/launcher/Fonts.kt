package com.mio.launcher

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/**
 * Fuerza SF Pro en todo el launcher.
 *
 * Archivos en: app/src/main/assets/fonts/
 *   SF-Pro.ttf
 *   SF-Pro-Text-Semibold.otf
 *
 * Uso:
 *   1) En Application.onCreate (o al inicio de MainActivity): Fonts.init(this)
 *   2) Tras crear la vista raiz:  Fonts.install(rootView)
 *   3) Para texto dibujado con Canvas/Paint: paint.typeface = Fonts.regular / Fonts.semibold
 */
object Fonts {

    lateinit var regular: Typeface
        private set
    lateinit var medium: Typeface
        private set
    lateinit var semibold: Typeface
        private set
    lateinit var bold: Typeface
        private set

    private var ready = false

    fun init(context: Context) {
        if (ready) return
        val am = context.applicationContext.assets

        // SF-Pro.ttf es variable: se pide cada peso con el eje 'wght'
        fun variable(weight: Int): Typeface? = try {
            if (Build.VERSION.SDK_INT >= 26) {
                Typeface.Builder(am, "fonts/SF-Pro.ttf")
                    .setFontVariationSettings("'wght' $weight")
                    .build()
            } else {
                Typeface.createFromAsset(am, "fonts/SF-Pro.ttf")
            }
        } catch (e: Throwable) {
            null
        }

        val fileSemibold: Typeface? = try {
            Typeface.createFromAsset(am, "fonts/SF-Pro-Text-Semibold.otf")
        } catch (e: Throwable) {
            null
        }

        regular = variable(400) ?: Typeface.DEFAULT
        medium = variable(500) ?: regular
        semibold = fileSemibold ?: variable(600) ?: Typeface.DEFAULT_BOLD
        bold = variable(700) ?: semibold
        ready = true
    }

    private fun isOurs(tf: Typeface?): Boolean =
        tf === regular || tf === medium || tf === semibold || tf === bold

    /** Aplica la fuente a un TextView (respeta el negrita/semibold que ya tenga). */
    fun apply(tv: TextView) {
        if (!ready) return
        val current = tv.typeface
        if (isOurs(current)) return
        val wantsBold = current?.isBold == true
        tv.typeface = if (wantsBold) semibold else regular
    }

    /** Recorre la vista y todos sus hijos aplicando la fuente. */
    fun applyTree(view: View) {
        if (view is TextView) apply(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) applyTree(view.getChildAt(i))
        }
    }

    /**
     * Aplica la fuente ahora Y a cualquier vista que se agregue despues
     * (iconos, carpetas, widgets, menus creados en codigo).
     * Nota: reemplaza cualquier OnHierarchyChangeListener que ya tengan puesto.
     */
    fun install(root: View) {
        applyTree(root)
        if (root is ViewGroup) hook(root)
    }

    private fun hook(group: ViewGroup) {
        group.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                if (child == null) return
                applyTree(child)
                if (child is ViewGroup) hook(child)
            }

            override fun onChildViewRemoved(parent: View?, child: View?) {}
        })
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i)
            if (c is ViewGroup) hook(c)
        }
    }
}
