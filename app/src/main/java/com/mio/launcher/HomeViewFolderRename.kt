package com.mio.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.min
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.content.Context

// Edición del nombre en línea, estilo iOS (mantener pulsado el título)
internal fun HomeView.startRename(folderId: String) {
    if (renameEdit != null) return

    val folder = store.folders[folderId] ?: return
    val host = parent as? ViewGroup ?: return

    folderPanelGeometry()

    val textPx = width * FOLDER_TITLE_SIZE
    val boxH = (textPx * 1.6f).toInt()
    val boxW = (folderPanel.width() * 0.94f).toInt()

    val baseline = folderTitleBaseline()
    val centerY = baseline - textPx * 0.35f

    val box = FrameLayout(act)

    val bg = GradientDrawable().apply {
        setColor(0x8C4F5963.toInt())
        cornerRadius = boxH * 0.34f
        setStroke(dp(1f).toInt(), 0x33FFFFFF)
    }

    box.background = bg

    val edit = EditText(act).apply {
        setText(folder.name)
        setSelection(text.length)
        // Mismo tamaño que el título, que se reduce con nombres largos
        setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            folderTitleTextSize(folder.name)
        )
        setTextColor(Color.WHITE)
        // Texto a la izquierda, igual que el título de la carpeta
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        background = null
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_DONE
        includeFontPadding = false
        // A la derecha queda sitio para el botón de borrar
        setPadding(
            (boxH * 0.25f).toInt(),
            0,
            (boxH * 0.9f).toInt(),
            0
        )

        setOnEditorActionListener { _, _, _ ->
            commitRename()
            true
        }
    }

    box.addView(
        edit,
        FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
    )

    val clearSize = (boxH * 0.40f).toInt()

    val clear = object : View(act) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(c: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = min(width, height) / 2f

            p.style = Paint.Style.FILL
            p.color = 0xCCC9CDD1.toInt()
            c.drawCircle(cx, cy, r, p)

            p.style = Paint.Style.STROKE
            p.color = 0xFF3A4048.toInt()
            p.strokeWidth = r * 0.22f
            p.strokeCap = Paint.Cap.ROUND

            val d = r * 0.32f

            c.drawLine(cx - d, cy - d, cx + d, cy + d, p)
            c.drawLine(cx - d, cy + d, cx + d, cy - d, p)
        }
    }

    clear.setOnClickListener {
        if (edit.text.isNotEmpty()) {
            // Con texto (o solo espacios): se borra todo con un toque
            edit.setText("")
            edit.requestFocus()
        } else {
            // Sin nada escrito: se oculta el teclado
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE)
                as InputMethodManager
            imm.hideSoftInputFromWindow(edit.windowToken, 0)
        }
    }

    box.addView(
        clear,
        FrameLayout.LayoutParams(clearSize, clearSize).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            marginEnd = (boxH * 0.3f).toInt()
        }
    )

    host.addView(
        box,
        FrameLayout.LayoutParams(boxW, boxH).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = (x + folderPanel.left +
                folderPanel.width() * FOLDER_INSET - boxH * 0.25f).toInt()
            topMargin = (y + centerY - boxH / 2f).toInt()
        }
    )

    // Edit menu estilo iOS (HomeViewEditMenu.kt)
    attachEditMenu(edit)

    renameBox = box
    renameEdit = edit
    renamingFolderId = folderId

    edit.requestFocus()

    edit.post {
        val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE)
            as InputMethodManager
        imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
    }

    invalidate()
}

internal fun HomeView.commitRename() {
    val edit = renameEdit ?: return
    val box = renameBox
    val id = renamingFolderId

    val name = edit.text.toString().trim()

    renameEdit = null
    renameBox = null
    renamingFolderId = null

    try {
        val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE)
            as InputMethodManager
        imm.hideSoftInputFromWindow(edit.windowToken, 0)
    } catch (_: Throwable) {
    }

    (box?.parent as? ViewGroup)?.removeView(box)

    if (id != null) {
        store.folders[id]?.name = name
        store.save()
    }

    invalidate()
}

internal fun HomeView.showRenameFolderDialog(folderId: String) {
    val folder = store.folders[folderId] ?: return

    val input = EditText(act).apply {
        setText(folder.name)
        setSelection(text.length)
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSingleLine(true)
    }

    AlertDialog.Builder(act)
        .setTitle("Nombre de la carpeta")
        .setView(input)
        .setNegativeButton("Cancelar", null)
        .setPositiveButton("Guardar") { _, _ ->
            val name = input.text.toString().trim()

            if (name.isNotEmpty()) {
                store.renameFolder(folderId, name)
                invalidate()
            }
        }
        .show()
}

// Diálogo para cambiar el nombre mostrado de una app o un widget: icono y
// nombre arriba, campo de texto en medio, Cancel a la izquierda y Accept a
// la derecha. onSave(null) = volver al nombre original
internal fun HomeView.showRenameLabelDialog(
    title: String,
    subtitle: String,
    icon: Bitmap?,
    current: String,
    original: String,
    hasCustom: Boolean,
    onSave: (String?) -> Unit
) {
    val dlg = Dialog(act)

    dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

    val pad = dp(20f).toInt()

    val root = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, pad, pad, pad)

        background = GradientDrawable().apply {
            setColor(ios.secondarySystemGroupedBackground(elevated = true))
            cornerRadius = dp(32f)
        }
    }

    // Cabecera: icono + nombre original + tipo
    val header = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    if (icon != null) {
        val iconSizePx = dp(48f).toInt()

        val img = ImageView(act).apply {
            setImageBitmap(icon)

            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(
                        0,
                        0,
                        view.width,
                        view.height,
                        view.width * 0.225f
                    )
                }
            }

            clipToOutline = true
        }

        header.addView(img, LinearLayout.LayoutParams(iconSizePx, iconSizePx))
    }

    val texts = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL

        setPadding(
            if (icon != null) dp(12f).toInt() else 0,
            0,
            0,
            0
        )
    }

    texts.addView(TextView(act).apply {
        text = title
        setTextColor(ios.label)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(20f))
        typeface = SfFont.bold()
        setSingleLine(true)
        ellipsize = android.text.TextUtils.TruncateAt.END
    })

    texts.addView(TextView(act).apply {
        text = subtitle
        setTextColor(ios.secondaryLabel)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(16f))
        typeface = SfFont.regular()
        setSingleLine(true)
    })

    header.addView(
        texts,
        LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f
        )
    )

    root.addView(header)

    // Campo de texto
    val input = EditText(act).apply {
        setText(current)
        setSelection(text.length)
        hint = original
        setHintTextColor(ios.placeholderText)
        setTextColor(ios.label)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(18f))
        typeface = SfFont.regular()
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_DONE
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        includeFontPadding = false

        setPadding(
            dp(16f).toInt(),
            dp(14f).toInt(),
            dp(16f).toInt(),
            dp(14f).toInt()
        )

        background = GradientDrawable().apply {
            setColor(ios.gray6)
            cornerRadius = dp(16f)
        }
    }

    root.addView(
        input,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(18f).toInt() }
    )

    // Volver al nombre original (solo si hay uno personalizado)
    if (hasCustom) {
        val restore = TextView(act).apply {
            text = "Restaurar nombre original"
            setTextColor(ios.blue)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(15f))
            typeface = SfFont.regular()
            setPadding(dp(4f).toInt(), dp(10f).toInt(), dp(4f).toInt(), 0)

            setOnClickListener {
                dlg.dismiss()
                onSave(null)
            }
        }

        root.addView(
            restore,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    fun pillButton(label: String, fill: Int, textColor: Int): TextView =
        TextView(act).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, pillBtnText())
            typeface = SfFont.bold()

            background = GradientDrawable().apply {
                setColor(fill)
                cornerRadius = pillBtnH()
            }
        }

    // En oscuro el panel ya es gray5: el botón sube a gray4 para distinguirse
    val cancelFill = if (ios.dark) ios.gray4 else ios.gray5

    val cancel = pillButton("Cancel", cancelFill, ios.label)
    val accept = pillButton("Accept", ios.blue, ios.onTint)

    val buttons = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    val pw = pillBtnW().toInt()
    val ph = pillBtnH().toInt()

    buttons.addView(cancel, LinearLayout.LayoutParams(pw, ph))

    // Hueco entre los dos botones
    buttons.addView(
        View(act),
        LinearLayout.LayoutParams(0, 1, 1f)
    )

    buttons.addView(accept, LinearLayout.LayoutParams(pw, ph))

    root.addView(
        buttons,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(20f).toInt() }
    )

    fun save() {
        val name = input.text.toString().trim()

        dlg.dismiss()

        // Vacío o igual al original: se quita el nombre personalizado
        onSave(if (name.isEmpty() || name == original) null else name)
    }

    cancel.setOnClickListener { dlg.dismiss() }
    accept.setOnClickListener { save() }

    input.setOnEditorActionListener { _, _, _ ->
        save()
        true
    }

    dlg.setContentView(root)

    dlg.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setDimAmount(if (ios.dark) 0.6f else 0.45f)

        setLayout(
            minOf(this@showRenameLabelDialog.width * 0.88f, dp(380f)).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
    }

    dlg.show()

    input.requestFocus()
    input.selectAll()
}

internal fun HomeView.showRenameAppDialog(pkg: String) {
    val original = apps[pkg]?.label ?: pkg

    showRenameLabelDialog(
        original,
        "App",
        apps[pkg]?.icon,
        appName(pkg),
        original,
        store.customNames.containsKey(pkg)
    ) { name ->
        store.setAppName(pkg, name)

        // Se vuelve a calcular el texto ajustado al ancho
        apps[pkg]?.shown = null

        // La lista A-Z se reordena con el nombre nuevo
        libBuild()
    }
}

// Animación de páginas de carpeta
