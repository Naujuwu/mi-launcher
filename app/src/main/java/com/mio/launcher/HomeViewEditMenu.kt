package com.mio.launcher

import android.animation.ValueAnimator
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.text.Selection
import android.view.ActionMode
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.PopupWindow
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Edit menu estilo iOS para los campos de texto del launcher.
 *
 * Sigue las pautas de Apple (Human Interface Guidelines > Edit menus):
 *  - Aparece al mantener pulsado o al seleccionar con doble toque, como
 *    siempre; solo cambia el aspecto (se oculta el menú de Android).
 *  - Lista compacta y horizontal, con un indicador que apunta al texto.
 *  - Aparece encima de la selección o del cursor; si no cabe, debajo.
 *  - Solo muestra los comandos que tienen sentido: sin selección no hay
 *    Cut ni Copy, y sin nada en el portapapeles no hay Paste.
 *  - Si no caben todos, un chevron al final despliega el resto en una
 *    lista vertical, como un menú contextual.
 *
 * Se conecta con attachEditMenu(edit) justo después de crear el EditText.
 * Estilo: el mismo cristal claro de los menús contextuales del launcher.
 */
internal fun HomeView.attachEditMenu(edit: EditText) {
    IosEditMenu(this, edit).attach()
}

private class MenuItemData(val label: String, val action: () -> Unit)

private class IosEditMenu(
    private val home: HomeView,
    private val edit: EditText
) {
    private val ctx: Context = home.act
    private val d = home.resources.displayMetrics.density

    private var popup: PopupWindow? = null
    private var content: MenuView? = null
    private var modeActive = false
    private var lastKey = ""

    fun attach() {
        val cb = object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: android.view.Menu): Boolean {
                // Menú vacío: Android no dibuja su barra y deja las asas
                menu.clear()

                modeActive = true
                lastKey = ""

                edit.post { show() }

                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: android.view.Menu): Boolean {
                menu.clear()

                edit.post { show() }

                return true
            }

            override fun onActionItemClicked(mode: ActionMode, item: android.view.MenuItem): Boolean =
                false

            override fun onDestroyActionMode(mode: ActionMode) {
                modeActive = false

                // Al pasar de cursor a selección Android destruye y crea el
                // modo seguido; se espera un instante para no parpadear
                edit.postDelayed({
                    if (!modeActive) dismiss()
                }, 80L)
            }

            override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
                val r = selectionRect()

                if (r != null) {
                    outRect.set(
                        r.left.toInt(),
                        r.top.toInt(),
                        r.right.toInt(),
                        r.bottom.toInt()
                    )
                }

                edit.post { reposition() }
            }
        }

        edit.customSelectionActionModeCallback = cb
        edit.customInsertionActionModeCallback = cb

        edit.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}

            override fun onViewDetachedFromWindow(v: View) {
                modeActive = false
                dismiss()
            }
        })
    }

    // ───────────── Contenido ─────────────

    private fun clipboardHasText(): Boolean {
        return try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

            cm.hasPrimaryClip() &&
                cm.primaryClipDescription?.hasMimeType("text/*") == true
        } catch (e: Throwable) {
            false
        }
    }

    // Solo los comandos que valen en este momento
    private fun buildItems(): List<MenuItemData> {
        val t = edit.text ?: return emptyList()

        val s = min(edit.selectionStart, edit.selectionEnd)
        val e = max(edit.selectionStart, edit.selectionEnd)

        val has = s >= 0 && s != e
        val all = has && s == 0 && e == t.length
        val canPaste = clipboardHasText()

        val out = ArrayList<MenuItemData>()

        if (has) {
            out.add(MenuItemData("Cut") { run(android.R.id.cut) })
            out.add(MenuItemData("Copy") { run(android.R.id.copy) })

            if (canPaste) {
                out.add(MenuItemData("Paste") { run(android.R.id.pasteAsPlainText) })
            }

            if (!all) {
                out.add(MenuItemData("Select All") { selectAll() })
            }
        } else {
            if (t.isNotEmpty()) {
                out.add(MenuItemData("Select") { selectWord() })
                out.add(MenuItemData("Select All") { selectAll() })
            }

            if (canPaste) {
                out.add(MenuItemData("Paste") { run(android.R.id.pasteAsPlainText) })
            }
        }

        return out
    }

    // Cortar, copiar y pegar: tras la acción el menú se va
    private fun run(id: Int) {
        edit.onTextContextMenuItem(id)

        dismiss()
    }

    // Seleccionar: tras la acción el menú vuelve con los comandos de selección
    private fun selectAll() {
        edit.onTextContextMenuItem(android.R.id.selectAll)

        lastKey = ""

        edit.post { show() }
    }

    private fun selectWord() {
        val t = edit.text ?: return
        val pos = edit.selectionStart.coerceIn(0, t.length)

        var a = pos
        var b = pos

        while (a > 0 && !t[a - 1].isWhitespace()) a--
        while (b < t.length && !t[b].isWhitespace()) b++

        if (a == b) return

        Selection.setSelection(t, a, b)

        lastKey = ""

        edit.post { show() }
    }

    // ───────────── Posición ─────────────

    // Rectángulo de la selección (o del cursor) en coordenadas del campo
    private fun selectionRect(): RectF? {
        val layout = edit.layout ?: return null

        val len = edit.text?.length ?: 0

        val s = min(edit.selectionStart, edit.selectionEnd).coerceIn(0, len)
        val e = max(edit.selectionStart, edit.selectionEnd).coerceIn(0, len)

        val ls = layout.getLineForOffset(s)
        val le = layout.getLineForOffset(e)

        val x1 = layout.getPrimaryHorizontal(s)
        val x2 = layout.getPrimaryHorizontal(e)

        val offX = (edit.totalPaddingLeft - edit.scrollX).toFloat()
        val offY = (edit.totalPaddingTop - edit.scrollY).toFloat()

        var left: Float
        var right: Float

        if (s == e) {
            left = x1 - 1f
            right = x1 + 1f
        } else if (ls == le) {
            left = min(x1, x2)
            right = max(x1, x2)
        } else {
            left = 0f
            right = layout.width.toFloat()
        }

        val top = layout.getLineTop(ls) + offY
        val bottom = layout.getLineBottom(le) + offY

        left += offX
        right += offX

        // La parte visible del campo
        left = left.coerceIn(0f, edit.width.toFloat())
        right = right.coerceIn(left, edit.width.toFloat())

        return RectF(
            left,
            top.coerceIn(0f, edit.height.toFloat()),
            right,
            bottom.coerceIn(0f, edit.height.toFloat())
        )
    }

    private fun show() {
        if (!modeActive || !edit.isAttachedToWindow) return

        val items = buildItems()

        if (items.isEmpty()) {
            dismiss()
            return
        }

        val key = items.joinToString("|") { it.label }

        val existing = content

        if (existing != null && popup?.isShowing == true) {
            // Mismos comandos: solo se recoloca
            if (key == lastKey) {
                reposition()
                return
            }

            existing.setItems(items, availableWidth())
            lastKey = key

            reposition()
            return
        }

        val mv = MenuView(ctx)

        mv.setItems(items, availableWidth())

        val pw = PopupWindow(mv, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false)

        pw.isOutsideTouchable = false
        pw.isTouchable = true
        pw.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        pw.setBackgroundDrawable(null)
        pw.animationStyle = 0

        content = mv
        popup = pw
        lastKey = key

        mv.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )

        val pos = place(mv.measuredWidth, mv.measuredHeight)

        try {
            pw.showAtLocation(edit, Gravity.NO_GRAVITY, pos[0], pos[1])
        } catch (e: Throwable) {
            popup = null
            content = null
            return
        }

        mv.animateIn()
    }

    private fun availableWidth(): Int =
        home.width - (24f * d).roundToInt()

    private fun reposition() {
        val pw = popup ?: return
        val mv = content ?: return

        if (!pw.isShowing) return

        mv.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )

        val pos = place(mv.measuredWidth, mv.measuredHeight)

        try {
            pw.update(pos[0], pos[1], -1, -1)
        } catch (e: Throwable) {
            // La ventana ya no está
        }
    }

    // Esquina de arriba a la izquierda del menú, en coordenadas de ventana.
    // Va encima de la selección y, si no cabe, debajo.
    private fun place(w: Int, h: Int): IntArray {
        val r = selectionRect() ?: RectF(0f, 0f, edit.width.toFloat(), edit.height.toFloat())

        val loc = IntArray(2)

        edit.getLocationInWindow(loc)

        val anchorX = loc[0] + (r.left + r.right) / 2f
        val rectTop = loc[1] + r.top
        val rectBottom = loc[1] + r.bottom

        val margin = (8f * d)
        val gap = (2f * d)

        var x = anchorX - w / 2f

        x = x.coerceIn(margin, max(margin, home.width - w - margin))

        // El menú lleva un margen para la sombra: se descuenta para que la
        // punta de la flecha quede junto al texto
        val shadowPad = 14f * d

        var y = rectTop - h + shadowPad - gap
        var above = true

        if (y < 24f * d) {
            y = rectBottom - shadowPad + gap
            above = false
        }

        content?.setAnchor(anchorX - x, above)

        return intArrayOf(x.roundToInt(), y.roundToInt())
    }

    fun dismiss() {
        try {
            popup?.dismiss()
        } catch (e: Throwable) {
            // Ya estaba cerrado
        }

        popup = null
        content = null
        lastKey = ""
    }

    // ───────────── El menú ─────────────

    private inner class MenuView(c: Context) : View(c) {

        private val pad = 14f * d          // margen para la sombra
        private val barH = 44f * d
        private val arrowH = 7f * d
        private val arrowW = 16f * d
        private val itemPad = 16f * d
        private val chevronW = 38f * d
        private val rowH = 46f * d

        private var items: List<MenuItemData> = emptyList()

        // Cuántas caben en la barra; el resto va al menú vertical
        private var visibleCount = 0
        private var expanded = false

        private var anchorX = 0f
        private var arrowUp = false      // la flecha sale por arriba (menú debajo)

        private var pressed = -1

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = home.menu.panelFill.color
            setShadowLayer(10f * d, 0f, 3f * d, 0x33000000)
        }

        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = home.menu.panelBorder.color
            style = Paint.Style.STROKE
            strokeWidth = home.menu.panelBorder.strokeWidth
        }

        private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF111111.toInt()
            textSize = 16f * d
            typeface = SfFont.regular()
        }

        private val line = Paint().apply {
            color = 0x26000000
            strokeWidth = d
        }

        private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF111111.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2f * d
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val press = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x14000000
        }

        private val path = Path()
        private val bar = RectF()
        private val tmp = RectF()

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        fun setItems(list: List<MenuItemData>, maxWidth: Int) {
            items = list
            expanded = false

            // Cuántas caben junto con el chevron
            val widths = list.map { textP.measureText(it.label) + itemPad * 2f }
            val total = widths.sum()

            if (total <= maxWidth - pad * 2f) {
                visibleCount = list.size
            } else {
                var used = chevronW
                var n = 0

                for (w in widths) {
                    if (used + w > maxWidth - pad * 2f) break

                    used += w
                    n++
                }

                visibleCount = max(1, n)
            }

            requestLayout()
            invalidate()
        }

        fun setAnchor(x: Float, up: Boolean) {
            anchorX = x
            arrowUp = up.not()

            invalidate()
        }

        fun animateIn() {
            alpha = 0f
            scaleX = 0.9f
            scaleY = 0.9f

            pivotX = anchorX
            pivotY = if (arrowUp) 0f else measuredHeight.toFloat()

            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 140L
                interpolator = DecelerateInterpolator()

                addUpdateListener {
                    val p = it.animatedValue as Float

                    alpha = p
                    scaleX = 0.9f + 0.1f * p
                    scaleY = 0.9f + 0.1f * p
                }

                start()
            }
        }

        private fun barWidth(): Float {
            var w = 0f

            for (i in 0 until visibleCount) {
                w += textP.measureText(items[i].label) + itemPad * 2f
            }

            if (visibleCount < items.size) w += chevronW

            return w
        }

        private fun overflowWidth(): Float {
            var w = 0f

            for (i in visibleCount until items.size) {
                w = max(w, textP.measureText(items[i].label) + itemPad * 2f)
            }

            return max(w, 150f * d)
        }

        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val w: Float
            val h: Float

            if (expanded) {
                w = overflowWidth()
                h = rowH * (items.size - visibleCount)
            } else {
                w = barWidth()
                h = barH
            }

            setMeasuredDimension(
                (w + pad * 2f).roundToInt(),
                (h + arrowH + pad * 2f).roundToInt()
            )
        }

        // Rectángulo de la barra o del menú vertical (sin flecha ni sombra)
        private fun body(): RectF {
            val w = if (expanded) overflowWidth() else barWidth()
            val h = if (expanded) rowH * (items.size - visibleCount) else barH

            val top = pad + if (arrowUp) arrowH else 0f

            bar.set(pad, top, pad + w, top + h)

            return bar
        }

        override fun onDraw(c: Canvas) {
            val b = body()

            val rad = if (expanded) 16f * d else b.height() / 2f

            // Cuerpo + flecha en una sola forma, para que la sombra los una
            path.reset()
            path.addRoundRect(b, rad, rad, Path.Direction.CW)

            val ax = (pad + anchorX - pad).coerceIn(
                b.left + rad,
                b.right - rad
            )

            if (arrowUp) {
                path.moveTo(ax - arrowW / 2f, b.top)
                path.lineTo(ax, b.top - arrowH)
                path.lineTo(ax + arrowW / 2f, b.top)
                path.close()
            } else {
                path.moveTo(ax - arrowW / 2f, b.bottom)
                path.lineTo(ax, b.bottom + arrowH)
                path.lineTo(ax + arrowW / 2f, b.bottom)
                path.close()
            }

            c.drawPath(path, fill)
            c.drawPath(path, rim)

            if (expanded) {
                drawVertical(c, b)
            } else {
                drawBar(c, b)
            }
        }

        private fun drawBar(c: Canvas, b: RectF) {
            var x = b.left

            for (i in 0 until visibleCount) {
                val w = textP.measureText(items[i].label) + itemPad * 2f

                if (i == pressed) {
                    tmp.set(x + 3f * d, b.top + 3f * d, x + w - 3f * d, b.bottom - 3f * d)
                    c.drawRoundRect(tmp, tmp.height() / 2f, tmp.height() / 2f, press)
                }

                c.drawText(
                    items[i].label,
                    x + itemPad,
                    b.centerY() - (textP.ascent() + textP.descent()) / 2f,
                    textP
                )

                x += w

                // Separador fino entre comandos
                val more = i < visibleCount - 1 || visibleCount < items.size

                if (more) {
                    c.drawLine(x, b.top + 11f * d, x, b.bottom - 11f * d, line)
                }
            }

            if (visibleCount < items.size) {
                // Chevron ">" para desplegar el resto
                val cx = x + chevronW / 2f
                val cy = b.centerY()
                val s = 5f * d

                if (pressed == CHEVRON) {
                    tmp.set(x + 3f * d, b.top + 3f * d, x + chevronW - 3f * d, b.bottom - 3f * d)
                    c.drawRoundRect(tmp, tmp.height() / 2f, tmp.height() / 2f, press)
                }

                c.drawLine(cx - s * 0.5f, cy - s, cx + s * 0.5f, cy, glyph)
                c.drawLine(cx + s * 0.5f, cy, cx - s * 0.5f, cy + s, glyph)
            }
        }

        private fun drawVertical(c: Canvas, b: RectF) {
            var y = b.top

            for (i in visibleCount until items.size) {
                if (i == pressed) {
                    tmp.set(b.left + 4f * d, y + 3f * d, b.right - 4f * d, y + rowH - 3f * d)
                    c.drawRoundRect(tmp, 12f * d, 12f * d, press)
                }

                c.drawText(
                    items[i].label,
                    b.left + 18f * d,
                    y + rowH / 2f - (textP.ascent() + textP.descent()) / 2f,
                    textP
                )

                y += rowH

                if (i < items.size - 1) {
                    c.drawLine(b.left + 16f * d, y, b.right - 16f * d, y, line)
                }
            }
        }

        // Qué hay bajo el dedo: índice de comando, CHEVRON o -1
        private fun hit(x: Float, y: Float): Int {
            val b = body()

            if (y < b.top || y > b.bottom || x < b.left || x > b.right) return -1

            if (expanded) {
                val row = ((y - b.top) / rowH).toInt()
                val i = visibleCount + row

                return if (i in visibleCount until items.size) i else -1
            }

            var cx = b.left

            for (i in 0 until visibleCount) {
                val w = textP.measureText(items[i].label) + itemPad * 2f

                if (x < cx + w) return i

                cx += w
            }

            return if (visibleCount < items.size) CHEVRON else -1
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    val h = hit(e.x, e.y)

                    if (h != pressed) {
                        pressed = h
                        invalidate()
                    }

                    return true
                }

                MotionEvent.ACTION_UP -> {
                    val h = hit(e.x, e.y)

                    pressed = -1
                    invalidate()

                    if (h == CHEVRON) {
                        expanded = true

                        requestLayout()
                        edit.post { reposition() }
                    } else if (h >= 0) {
                        items[h].action()
                    }

                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    pressed = -1
                    invalidate()

                    return true
                }
            }

            return true
        }
    }

    private companion object {
        const val CHEVRON = -2
    }
}
