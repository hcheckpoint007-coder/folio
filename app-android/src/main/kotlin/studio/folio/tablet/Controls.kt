package studio.folio.tablet

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.graphics.PathParser

internal const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
internal const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

internal class Colors(night: Boolean) {
    val desk = if (night) 0xff151617.toInt() else 0xfff2f2f0.toInt()
    val paper = if (night) 0xff202224.toInt() else 0xfffffdf8.toInt()
    val surface = if (night) 0xff2b2d30.toInt() else 0xffffffff.toInt()
    val ink = if (night) 0xfff4f4f2.toInt() else 0xff1d1e20.toInt()
    val soft = if (night) 0xffbbc1c9.toInt() else 0xff545c66.toInt()
    val accent = if (night) 0xff91beff.toInt() else 0xff1156b6.toInt()
    val selected = if (night) 0xff233956.toInt() else 0xffe6effd.toInt()
    val rule = if (night) 0xff45494e.toInt() else 0xffdedfe1.toInt()
    val warn = if (night) 0xffffb2a2.toInt() else 0xff96382c.toInt()
    val success = if (night) 0xff8bdfbf.toInt() else 0xff156453.toInt()
}

// Original 24-unit line icons. Touch targets remain independent of optical size.
internal enum class Icon(val label: String, val data: String) {
    LIBRARY("Library and search", "M15 5L8 12L15 19"),
    FOCUS("Focus mode", "M3 9V5Q3 4 4 4H9M15 4H20Q21 4 21 5V9M21 15V19Q21 20 20 20H15M9 20H4Q3 20 3 19V15"),
    EXPAND("Exit focus mode", "M3 8H8V3M16 3V8H21M3 16H8V21M16 21V16H21"),
    DOWN("New note options", "M6 9L12 15L18 9"),
    COPY("Copy ink", "M8 8H20V21H8ZM4 16V3H16"),
    TRASH("Delete ink","M4 6H20M9 6V3H15V6M6 6L7 21H17L18 6M10 10V17M14 10V17"),
    TINT("Recolor using active pen", "M12 2C10 6 5 11 5 14C5 24 19 24 19 14C19 11 14 6 12 2ZM8 14Q8 17 11 18"),
    PLUS("Quick capture in Inbox", "M12 5V19M5 12H19"),
    SEARCH("Find", "M17 10.5A6.5 6.5 0 1 1 4 10.5A6.5 6.5 0 1 1 17 10.5M15 15L21 21"),
    UNDO("Undo", "M8 5L3 10L8 15M4 10H14Q20 10 20 15Q20 19 15 19H12"),
    REDO("Redo", "M16 5L21 10L16 15M20 10H10Q4 10 4 15Q4 19 9 19H12"),
    MENU("More actions", "M5 12H5.5M12 12H12.5M19 12H19.5"),
    PEN("Fine pen", "M3 21L5 15L17 3Q18 2 20 4Q22 6 21 7L9 19ZM5 15L9 19M14 6L18 10"),
    NIB("Fountain pen", "M3 21L6 9L14 5L19 10L15 18ZM3 21L10 14M12 13A1 1 0 1 1 10 13A1 1 0 1 1 12 13M14 5L17 2L22 7L19 10"),
    PENCIL("Pencil", "M3 21L5 14L16 3L21 8L10 19ZM5 14L10 19M8 16L18.5 5.5M3 21L5 19"),
    HIGHLIGHT("Straight highlighter", "M4 17L8 13L8 10L16 2L22 8L14 16H11L7 20ZM8 10L14 16M2 22H13"),
    ERASE("Stroke eraser", "M3 14L13 4L21 12L12 21H9ZM8 9L16 17M12 21H22"),
    CUT("Partial eraser", "M3 14L13 4L21 12L12 21H9ZM8 9L16 17M18 21H19M22 21H22.5"),
    LASSO("Lasso", "M7 17C-1 14 3 4 13 4C24 4 24 16 12 17C5 18 5 13 8 13C13 13 4 24 3 19"),
    RULER("Ruler", "M2 15L15 2L22 9L9 22ZM6 11L9 14M9 8L11 10M12 5L15 8"),
    PREV("Previous page", "M15 5L8 12L15 19"),
    NEXT("Next page", "M9 5L16 12L9 19"),
    BOOKMARK("Bookmark", "M6 3H18V21L12 17L6 21Z"),
    FIT("Reset zoom", "M3 9V4H8M16 4H21V9M21 15V20H16M8 20H3V15"),
    SPLIT("Split view", "M3 4H21V20H3ZM12 4V20M6 8H9M6 11H9"),
    TEXT("Write text", "M4 8V4H20V8M12 4V20M8 20H16"),
    WRITE("Write by hand", "M3 18C6 11 15 0 12 8L6 19L14 13Q15 23 21 15"),
    PASSAGE("Select passage", "M4 8V4H8M16 4H20V8M20 16V20H16M8 20H4V16M7 10H17M7 14H14"),
    SYNC("Pair and sync", "M4 11A8 8 0 0 1 18 6L20 9M20 4V9H15M20 13A8 8 0 0 1 6 18L4 15M4 20V15H9"),
    GRIP("Move shelf", "M7 9H17M7 14H17"),
    SETTINGS("Pen settings and calibration", "M3 7H7M13 7H21M7 7A3 3 0 1 1 13 7A3 3 0 1 1 7 7M21 17H17M11 17H3M17 17A3 3 0 1 1 11 17A3 3 0 1 1 17 17"),
    ASK("Ask about selection", "M3 4H21V17H11L6 21V17H3ZM10 9C10 5 16 7 13 10L12 11M12 14H12.1"),
    CLOSE("Close", "M5 5L19 19M19 5L5 19"),
    CHECK("Saved on this tablet", "M4 12L9 17L20 6"),
    PREVIEW("Reading view", "M3 5Q8 3 12 6Q16 3 21 5V19Q16 17 12 20Q8 17 3 19ZM12 6V20")
}

internal fun Context.dp(p: Int) = (resources.displayMetrics.density * p + .5f).toInt()
internal fun Context.row() = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}
internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun LinearLayout.mount(v: View, w: Int = WRAP, h: Int = WRAP, weight: Float = 0f) {
    addView(v, LinearLayout.LayoutParams(w, h, weight))
}
internal fun Context.round(color: Int, radius: Int, border: Int? = null) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
    if (border != null) setStroke(1, border)
}

internal fun View.clickable(bg: Int = 0, onClick: () -> Unit) {
    val color = (context as? MainActivity)?.colors?.accent ?: 0xff1156b6.toInt()
    // Instant feedback. A ripple can continue submitting frames over the next pen stroke.
    background = android.graphics.drawable.StateListDrawable().apply {
        val pressed = (context as? MainActivity)?.colors?.selected ?: 0xffe6effd.toInt()
        addState(intArrayOf(android.R.attr.state_pressed),
            context.round(pressed, 10))
        addState(intArrayOf(android.R.attr.state_focused),
            context.round(bg, 8).apply { setStroke(context.dp(3), color) })
        addState(intArrayOf(android.R.attr.state_selected),
            context.round(pressed, 8).apply { setStroke(context.dp(1), color) })
        addState(intArrayOf(android.R.attr.state_hovered), context.round(pressed, 10))
        addState(intArrayOf(), context.round(bg, 10))
    }
    isFocusable = true
    buttonRole()
    setOnClickListener { onClick() }
}

internal fun MainActivity.icon(symbol: Icon, selected: Boolean = false, action: () -> Unit): View {
    val path = PathParser.createPathFromPathData(symbol.data)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = if (selected) colors.accent else colors.ink
        strokeWidth = if (symbol == Icon.MENU) 2.8f else if (selected) 2.15f else 1.7f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    return object : View(this) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            setMeasuredDimension(resolveSize(minimumWidth, widthSpec), resolveSize(minimumHeight, heightSpec))
        }
        override fun onDraw(canvas: Canvas) {
            val size = dp(22).toFloat()
            canvas.translate((width - size) / 2, (height - size) / 2)
            canvas.scale(size / 24, size / 24)
            canvas.drawPath(path, paint)
        }
        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
    }.apply {
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        contentDescription = symbol.label
        tooltipText = symbol.label
        isSelected = selected
        clickable(if (selected) colors.selected else 0, action)
    }
}

internal fun MainActivity.label(value: String, size: Int = 15, shade: Int = colors.ink, serif: Boolean = false) =
    TextView(this).apply {
        text = value
        textSize = size.toFloat()
        if (!serif && size >= 17) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (size >= 17) letterSpacing = -.012f
        setLineSpacing(dp(2).toFloat(),1f)
        gravity = Gravity.CENTER_VERTICAL
        setTextColor(shade)
        if (serif) typeface = Typeface.SERIF
    }

internal fun MainActivity.button(value: String, active: Boolean = false, action: () -> Unit) =
    label(value, 15, colors.accent).apply {
        isSelected = active
        // A control that cannot be used now must look it, not only ignore the tap.
        setTextColor(android.content.res.ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf((colors.soft and 0xffffff) or 0x80000000.toInt(), colors.accent)))
        minHeight = dp(48)
        minWidth = dp(48)
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        clickable(if (active) colors.selected else 0, action)
    }

// The single next step in a panel. Use at most one at a time.
internal fun MainActivity.primary(value: String, action: () -> Unit) = button(value, false, action).apply {
    val fill = round(colors.accent, 14)
    background = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x33000000), fill, fill)
    setTextColor(if (settings.night) 0xff0b1c33.toInt() else Color.WHITE)
}

internal fun MainActivity.field(hintText: String, value: String = "", multi: Boolean = false) =
    EditText(this).apply {
        hint = hintText
        textSize = 16f
        setTextColor(colors.ink)
        setHintTextColor(colors.soft)
        minHeight = dp(48)
        if (!multi) setSingleLine() else { minLines = 2; maxLines = 9 }
        setText(value)
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), round(colors.surface,12).apply {
                setStroke(dp(2), this@field.colors.accent)
            })
            addState(intArrayOf(), round(colors.desk,12))
        }
        setPadding(dp(14),dp(10),dp(14),dp(10))
    }

internal fun TextView.trimLine() {
    setSingleLine()
    ellipsize = TextUtils.TruncateAt.END
}

internal fun MainActivity.dialog(title: String, content: View, accept: String? = null, action: () -> Unit = {}): AlertDialog {
    val box = column().apply {
        accessibilityPaneTitle = title
        setPadding(dp(24), dp(8), dp(24), dp(8))
        setBackgroundColor(colors.surface)
        mount(content, FILL)
    }
    val theme = if (settings.night) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert
    val header = label(title, 20).apply {
        setPadding(dp(24),dp(22),dp(24),dp(10))
        androidx.core.view.ViewCompat.setAccessibilityHeading(this,true)
    }
    val builder = AlertDialog.Builder(this, theme).setCustomTitle(header)
        .setView(if (content is ScrollView) box else ScrollView(this).apply { addView(box) })
        .setNegativeButton(if (accept == null) "Close" else "Cancel", null)
    if (accept != null) builder.setPositiveButton(accept) { _, _ -> action() }
    return builder.show().also { d ->
        d.window?.apply {
            setBackgroundDrawable(round(colors.surface,22))
            decorView.clipToOutline = true
            setDimAmount(if (settings.night) .48f else .24f)
            setLayout(minOf(resources.displayMetrics.widthPixels - dp(24), dp(496)), WRAP)
            decorView.reveal()
        }
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(colors.accent)
        d.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(colors.soft)
        for (id in intArrayOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE)) {
            d.getButton(id)?.apply {
                isAllCaps = false
                minHeight = dp(48)
                textSize = 15f
            }
        }
    }
}

internal fun MainActivity.choices(title: String, options: List<Pair<String, () -> Unit>>): AlertDialog {
    lateinit var popup: AlertDialog
    val list = column().apply {
        for ((name, fn) in options) {
            val destructive = name.startsWith("Delete ") || name.startsWith("Move to Trash") ||
                name.startsWith("Forget ") || name.startsWith("Remove ")
            val item = button(name) { popup.dismiss(); fn() }.apply {
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(if (destructive) colors.warn else colors.ink)
                typeface = Typeface.DEFAULT
                setPadding(dp(4),dp(6),dp(4),dp(6))
                textSize = 16f
            }
            mount(item, FILL)
        }
    }
    popup = dialog(title, list)
    if (title == doc.title && resources.configuration.screenWidthDp > 640) {
        popup.window?.apply {
            setGravity(Gravity.END or Gravity.TOP)
            attributes = attributes.apply { x = dp(14); y = dp(54) }
            setLayout(dp(360), WRAP)
        }
    }
    return popup
}

internal fun MainActivity.notice(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

internal fun View.reveal() {
    if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return
    animate().cancel()
    alpha = .75f
    translationY = context.dp(6).toFloat()
    animate().alpha(1f).translationY(0f).setDuration(175L)
        .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
}
