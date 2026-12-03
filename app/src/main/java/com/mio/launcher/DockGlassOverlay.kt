
package com.mio.launcher

import android.app.Activity
import android.app.Dialog
import android.app.WallpaperManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.Toast
import java.util.WeakHashMap

internal object DockGlassOverlayRegistry {
    private val active = WeakHashMap<HomeView, Boolean>()

    fun setActive(home: HomeView, value: Boolean) {
        if (value) {
            active[home] = true
        } else {
            active.remove(home)
        }
    }

    fun isActive(home: HomeView): Boolean {
        return active[home] == true
    }
}

// Posición horizontal del fondo respecto a la pantalla (0 = izquierda,
// 0.5 = centrado, 1 = derecha). Si el cristal se ve desplazado respecto
// al fondo real, cambia este número.
private const val WALL_X_OFFSET = 0.5f

private const val GLASS_AGSL = """
uniform shader bg;
uniform float2 size;
uniform float2 origin;
uniform float2 wall;
uniform float scale;
uniform float radius;
uniform float bevel;
uniform float strength;
uniform float fringe;
uniform float blurStep;
uniform float hairW;

float4 sampleBg(float2 p) {
    return float4(bg.eval((p + origin + wall) / scale));
}

float4 blur9(float2 p) {
    float4 sum = float4(0.0);
    for (int x = -1; x <= 1; x++) {
        for (int y = -1; y <= 1; y++) {
            sum += sampleBg(p + float2(float(x), float(y)) * blurStep);
        }
    }
    return sum / 9.0;
}

half4 main(float2 p) {
    float2 c = size * 0.5;
    float2 q = abs(p - c) - (c - float2(radius));
    float2 s = sign(p - c);
    float outside = length(max(q, float2(0.0)));
    float sd = outside + min(max(q.x, q.y), 0.0) - radius;
    float depth = -sd;

    float2 n;
    if (outside > 0.0) {
        n = s * (max(q, float2(0.0)) / outside);
    } else if (q.x > q.y) {
        n = float2(s.x, 0.0);
    } else {
        n = float2(0.0, s.y);
    }

    // t = 1 en el borde, 0 hacia el interior del cristal.
    float t = clamp(1.0 - depth / bevel, 0.0, 1.0);
    float k = t * t * (3.0 - 2.0 * t);

    // Lente: el borde dobla la imagen hacia fuera.
    float2 shifted = p + n * k * strength;
    float4 col = blur9(shifted);

    // Dispersión de color en el borde.
    float2 d = n * k * fringe;
    float r = sampleBg(shifted + d).r;
    float b = sampleBg(shifted - d).b;
    col.r = mix(col.r, r, t);
    col.b = mix(col.b, b, t);

    // Más color y algo de luz, como el cristal de iOS.
    float lum = dot(col.rgb, float3(0.299, 0.587, 0.114));
    col.rgb = mix(float3(lum), col.rgb, 1.2);
    col.rgb = mix(col.rgb, float3(1.0), 0.07);

    // Con fondos muy claros el cristal se oscurece un poco (como iOS).
    col.rgb *= 1.0 - 0.14 * smoothstep(0.55, 1.0, lum);

    // Luz especular: fuerte arriba-izquierda y abajo-derecha.
    float2 L = normalize(float2(-0.6, -0.8));
    float lit = max(dot(n, L), 0.0) + 0.55 * max(dot(n, -L), 0.0);
    float band = pow(t, 4.0);
    col.rgb += float3(0.30 * band * lit);

    // Línea fina de luz justo en el borde.
    float hair = 1.0 - smoothstep(0.0, hairW, depth);
    col.rgb += float3(hair * (0.08 + 0.45 * lit));

    return half4(half3(clamp(col.rgb, 0.0, 1.0)), 1.0);
}
"""

internal class DockGlassOverlay(
    private val activity: Activity,
    private val home: HomeView
) {
    private val dialog = Dialog(
        activity,
        R.style.Theme_Launcher_GlassOverlay
    )

    private val screenLocation = IntArray(2)

    private var attached = false
    private var reported = false
    private var offsetsSet = false
    private var lastCheck = 0L
    private var lastWallpaperId = -2
    private var active = false

    private val content = object : View(activity) {

        private val glassPath = Path()
        private val glassRect = RectF()

        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        private var runtime: RuntimeShader? = null

        val hasRefraction: Boolean
            get() = runtime != null

        fun setWallpaper(
            bmp: Bitmap,
            scale: Float,
            wallX: Float,
            wallY: Float
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

            val rs = RuntimeShader(GLASS_AGSL)

            rs.setInputShader(
                "bg",
                BitmapShader(
                    bmp,
                    Shader.TileMode.CLAMP,
                    Shader.TileMode.CLAMP
                )
            )
            rs.setFloatUniform("wall", wallX, wallY)
            rs.setFloatUniform("scale", scale)
            rs.setFloatUniform("radius", home.dp(38f))
            rs.setFloatUniform("bevel", home.dp(26f))
            rs.setFloatUniform("strength", home.dp(14f))
            rs.setFloatUniform("fringe", home.dp(1f))
            rs.setFloatUniform("blurStep", home.dp(3f))
            rs.setFloatUniform("hairW", home.dp(1.4f))

            if (width > 0) {
                rs.setFloatUniform(
                    "size",
                    width.toFloat(),
                    height.toFloat()
                )
            }

            runtime = rs
            invalidate()
        }

        fun setOrigin(x: Float, y: Float) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

            runtime?.setFloatUniform("origin", x, y)
        }

        override fun onSizeChanged(
            w: Int,
            h: Int,
            oldw: Int,
            oldh: Int
        ) {
            super.onSizeChanged(w, h, oldw, oldh)

            val wf = w.toFloat()
            val hf = h.toFloat()
            val radius = home.dp(38f)
            val rimW = home.dp(0.8f)

            glassPath.reset()
            glassPath.addRoundRect(
                0f, 0f, wf, hf, radius, radius, Path.Direction.CW
            )

            sheenPaint.shader = LinearGradient(
                0f, 0f, 0f, hf * 0.5f,
                0x30FFFFFF, 0x00FFFFFF,
                Shader.TileMode.CLAMP
            )

            rimPaint.strokeWidth = rimW
            rimPaint.shader = LinearGradient(
                0f, 0f, wf, hf,
                intArrayOf(
                    0x99FFFFFF.toInt(),
                    0x1AFFFFFF,
                    0x77FFFFFF
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )

            glassRect.set(
                rimW / 2f,
                rimW / 2f,
                wf - rimW / 2f,
                hf - rimW / 2f
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runtime?.setFloatUniform("size", wf, hf)
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)

            drawGlass(canvas)

            canvas.save()
            canvas.translate(
                -home.dockRect.left,
                -home.dockRect.top
            )

            home.drawDockIcons(canvas)

            canvas.restore()
        }

        private fun drawGlass(canvas: Canvas) {
            if (glassRect.isEmpty) return

            val radius = home.dp(38f)

            val rs = runtime
            if (rs != null) {
                shaderPaint.shader = rs
                canvas.drawRoundRect(
                    0f,
                    0f,
                    width.toFloat(),
                    height.toFloat(),
                    radius,
                    radius,
                    shaderPaint
                )
            }

            canvas.save()
            canvas.clipPath(glassPath)
            canvas.drawPath(glassPath, sheenPaint)
            canvas.restore()

            canvas.drawRoundRect(glassRect, radius, radius, rimPaint)
        }
    }

    // Fija la posición del fondo para que coincida con lo que dibuja
    // el cristal (WALL_X_OFFSET) y recarga el fondo si lo cambias.
    private fun syncWallpaper() {
        if (!offsetsSet) {
            val token = home.windowToken
            if (token != null) {
                try {
                    WallpaperManager.getInstance(activity)
                        .setWallpaperOffsets(token, WALL_X_OFFSET, 0.5f)
                    offsetsSet = true
                } catch (_: Throwable) {
                }
            }
        }

        val now = System.currentTimeMillis()
        if (now - lastCheck < 2000L) return
        lastCheck = now

        try {
            val id = WallpaperManager.getInstance(activity)
                .getWallpaperId(WallpaperManager.FLAG_SYSTEM)

            if (id != lastWallpaperId && lastWallpaperId != -2) {
                loadWallpaper()
            }
        } catch (_: Throwable) {
        }
    }

    // Carga el fondo de pantalla para poder refractarlo.
    // Necesita el permiso "acceso a todos los archivos".
    private fun loadWallpaper() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

        try {
            lastWallpaperId = WallpaperManager.getInstance(activity)
                .getWallpaperId(WallpaperManager.FLAG_SYSTEM)

            val d = WallpaperManager.getInstance(activity).drawable
            if (d == null) {
                Toast.makeText(
                    activity,
                    "Cristal: fondo no disponible",
                    Toast.LENGTH_LONG
                ).show()
                return
            }

            val bmp: Bitmap = if (
                d is BitmapDrawable && d.bitmap != null
            ) {
                d.bitmap
            } else {
                val w = d.intrinsicWidth.coerceAtLeast(1)
                val h = d.intrinsicHeight.coerceAtLeast(1)
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                    val cv = Canvas(it)
                    d.setBounds(0, 0, w, h)
                    d.draw(cv)
                }
            }

            val screen = activity.windowManager.maximumWindowMetrics.bounds
            val sw = screen.width().toFloat()
            val sh = screen.height().toFloat()

            val scale = maxOf(
                sw / bmp.width.toFloat(),
                sh / bmp.height.toFloat()
            )

            val wallX = (bmp.width * scale - sw) * WALL_X_OFFSET
            val wallY = (bmp.height * scale - sh) * 0.5f

            content.setWallpaper(bmp, scale, wallX, wallY)
        } catch (e: Throwable) {
            if (
                e is SecurityException &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                !Environment.isExternalStorageManager()
            ) {
                try {
                    activity.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + activity.packageName)
                        )
                    )
                } catch (_: Throwable) {
                }
            } else {
                Toast.makeText(
                    activity,
                    "Cristal error: " + e.javaClass.simpleName +
                        " " + (e.message ?: "").take(160),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private val preDrawListener =
        ViewTreeObserver.OnPreDrawListener {
            update()
            true
        }

    fun attach() {
        if (attached) return

        attached = true

        home.viewTreeObserver.addOnPreDrawListener(
            preDrawListener
        )

        loadWallpaper()
    }

    private fun update() {
        syncWallpaper()

        if (!attached || activity.isFinishing) {
            hide()
            return
        }

        // Con refracción propia no hace falta el blur del sistema.
        if (!content.hasRefraction) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                hide()
                return
            }

            if (!activity.windowManager.isCrossWindowBlurEnabled) {
                hide()
                return
            }
        }

        if (
            home.width <= 0 ||
            home.height <= 0 ||
            home.dockRect.isEmpty
        ) {
            hide()
            return
        }

        // No mostrar el overlay sobre carpetas o menús.
        if (
            home.openFolderId != null ||
            home.menu.open ||
            home.widgetMenuActive() ||
            home.editMode
        ) {
            hide()
            return
        }

        // Mantener el movimiento del Dock durante el cambio de página.
        val libraryIndex = home.store.pages.size

        val shift = minOf(
            0f,
            ((libraryIndex - 1) - home.currentPage) *
                home.width + home.pageOffset
        ) + home.todayDockShift()

        if (shift <= -home.width || shift >= home.width) {
            hide()
            return
        }

        showOrUpdate(shift)
    }

    private fun showOrUpdate(shift: Float) {
        if (!dialog.isShowing) {
            dialog.setContentView(content)
            dialog.setCancelable(false)
            dialog.setCanceledOnTouchOutside(false)
            dialog.show()

            if (!reported) {
                reported = true
                Toast.makeText(
                    activity,
                    "Cristal activo. Refraccion: " +
                        (if (content.hasRefraction) "SI" else "NO"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        val window = dialog.window ?: return

        val refraction = content.hasRefraction

        window.setBackgroundDrawable(
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(if (refraction) 0 else 0x38FFFFFF)
                cornerRadius = home.dp(38f)
            }
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.setBackgroundBlurRadius(
                if (refraction) 0 else home.dp(28f).toInt()
            )
        }

        window.clearFlags(
            WindowManager.LayoutParams.FLAG_DIM_BEHIND
        )

        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        )

        window.setDimAmount(0f)

        home.getLocationOnScreen(screenLocation)

        val params = window.attributes

        params.gravity = Gravity.TOP or Gravity.LEFT

        params.x = (
            screenLocation[0] +
                home.dockRect.left +
                shift
            ).toInt()

        params.y = (
            screenLocation[1] +
                home.dockRect.top
            ).toInt()

        content.setOrigin(
            params.x.toFloat(),
            params.y.toFloat()
        )

        params.width = home.dockRect.width().toInt()
        params.height = home.dockRect.height().toInt()

        window.attributes = params

        window.setLayout(
            params.width,
            params.height
        )

        if (!active) {
            active = true
            DockGlassOverlayRegistry.setActive(home, true)
            home.invalidate()
        }

        content.invalidate()
    }

    private fun hide() {
        if (dialog.isShowing) {
            dialog.dismiss()
        }

        if (active) {
            active = false
            DockGlassOverlayRegistry.setActive(home, false)
            home.invalidate()
        }
    }

    fun detach() {
        if (!attached) return

        attached = false

        if (home.viewTreeObserver.isAlive) {
            home.viewTreeObserver.removeOnPreDrawListener(
                preDrawListener
            )
        }

        hide()
    }
}
