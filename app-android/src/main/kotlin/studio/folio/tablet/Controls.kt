package studio.folio.tablet

import android.app.AlertDialog
import folio.design.Symbols
import folio.design.Tint
import folio.design.Token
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

/** The agreed colours (core, folio.design.Token) under the names the screens use. No colour of Folio's own is written down anywhere else. */
internal class Colors(val night: Boolean) {
    private fun t(t: Token) = t.of(night)
    /** Around the page, and between panes. */
    val desk = t(Token.WORKSPACE)
    val paper = t(Token.PAPER)
    val surface = t(Token.RAISED)
    /** Wells and groups inside a surface. */
    val inset = t(Token.INSET)
    val ink = t(Token.TEXT)
    val soft = t(Token.SECONDARY)
    /** Edges one has to see, never words. */
    val faint = t(Token.BOUNDARY)
    val accent = t(Token.ACTION)
    val onAccent = t(Token.ON_ACTION)
    val selected = t(Token.SELECTION)
    val rule = t(Token.RULE)
    val focus = t(Token.FOCUS)
    /** Not settled, out of date, or with a cost to look at. */
    val warn = t(Token.WARNING)
    /** It destroys, it failed, or two things stand against each other. */
    val danger = t(Token.DANGER)
    val success = t(Token.SUCCESS)
    val plum = t(Token.PLUM)
    fun hover(on: Int) = Tint.hover(on, night)
    fun press(on: Int) = Tint.press(on, night)
}

// Original 24-unit line icons. Touch targets remain independent of optical size.
internal enum class Icon(val label: String, val data: String) {
    LIBRARY("Library and search", "M15 5L8 12L15 19"),
    FOCUS("Focus mode", Symbols.paths.getValue("Focus")),
    EXPAND("Exit focus mode", "M3 8H8V3M16 3V8H21M3 16H8V21M16 21V16H21"),
    DOWN("New note options", "M6 9L12 15L18 9"),
    COPY("Copy ink", "M8 8H20V21H8ZM4 16V3H16"),
    TRASH("Delete ink",Symbols.paths.getValue("Trash")),
    TINT("Recolor using active pen", "M12 2C10 6 5 11 5 14C5 24 19 24 19 14C19 11 14 6 12 2ZM8 14Q8 17 11 18"),
    PLUS("Quick capture in Inbox", Symbols.paths.getValue("New note")),
    SEARCH("Find", Symbols.paths.getValue("Search")),
    UNDO("Undo", Symbols.paths.getValue("Undo")),
    REDO("Redo", Symbols.paths.getValue("Redo")),
    SPARK("Ask Folio", Symbols.paths.getValue("Intelligence")),
    MENU("More actions", "M5 12H5.5M12 12H12.5M19 12H19.5"),
    PEN("Fine pen", Symbols.paths.getValue("Write")),
    NIB("Fountain pen", "M3 21L6 9L14 5L19 10L15 18ZM3 21L10 14M12 13A1 1 0 1 1 10 13A1 1 0 1 1 12 13M14 5L17 2L22 7L19 10"),
    PENCIL("Pencil", "M3 21L5 14L16 3L21 8L10 19ZM5 14L10 19M8 16L18.5 5.5M3 21L5 19"),
    HIGHLIGHT("Straight highlighter", "M4 17L8 13L8 10L16 2L22 8L14 16H11L7 20ZM8 10L14 16M2 22H13"),
    ERASE("Stroke eraser", Symbols.paths.getValue("Eraser")),
    CUT("Partial eraser", "M3 14L13 4L21 12L12 21H9ZM8 9L16 17M18 21H19M22 21H22.5"),
    LASSO("Lasso", Symbols.paths.getValue("Lasso")),
    RULER("Ruler", Symbols.paths.getValue("Ruler")),
    PREV("Previous page", "M15 5L8 12L15 19"),
    NEXT("Next page", "M9 5L16 12L9 19"),
    BOOKMARK("Bookmark", Symbols.paths.getValue("Bookmark")),
    FIT("Reset zoom", "M3 9V4H8M16 4H21V9M21 15V20H16M8 20H3V15"),
    SPLIT("Split view", "M3 4H21V20H3ZM12 4V20M6 8H9M6 11H9"),
    TEXT("Write text", Symbols.paths.getValue("Text")),
    WRITE("Write by hand", Symbols.paths.getValue("Write")),
    PASSAGE("Select passage", "M4 8V4H8M16 4H20V8M20 16V20H16M8 20H4V16M7 10H17M7 14H14"),
    SYNC("Pair and sync", Symbols.paths.getValue("Sync")),
    GRIP("Move shelf", "M7 9H17M7 14H17"),
    SETTINGS("Pen settings and calibration", Symbols.paths.getValue("Settings")),
    ASK("Ask about selection", Symbols.paths.getValue("Intelligence")),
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
    val own = (context as? MainActivity)?.colors ?: Colors(false); val color = own.focus; val under = if (bg == 0) own.surface else bg
    // Instant feedback. A ripple can continue submitting frames over the next pen stroke.
    background = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed),
            context.round(own.press(under), Corner.CONTROL))
        addState(intArrayOf(android.R.attr.state_focused),
            context.round(bg, Corner.CONTROL).apply { setStroke(context.dp(2), color) })
        addState(intArrayOf(android.R.attr.state_selected), (this@clickable as? TextView)?.let { Holds(it, own.accent) } ?: context.round(own.selected, Corner.CONTROL))
        addState(intArrayOf(android.R.attr.state_hovered), context.round(own.hover(under), Corner.CONTROL))
        addState(intArrayOf(), context.round(bg, Corner.CONTROL))
    }
    isFocusable = true
    buttonRole()
    setOnClickListener { Origin.note(it); onClick() }
}

internal fun MainActivity.icon(symbol: Icon, selected: Boolean = false, action: () -> Unit): View {
    val path = PathParser.createPathFromPathData(symbol.data)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = if (selected) colors.accent else colors.ink
        strokeWidth = if (symbol == Icon.MENU) 2.8f else Symbols.WEIGHT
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
        clickable(if (selected) colors.selected else 0, action); gives(.9f)
    }
}

internal fun MainActivity.label(value: String, size: Int = 15, shade: Int = colors.ink, serif: Boolean = false) =
    TextView(this).apply {
        text = value
        val step = Scale.near(size)
        textSize = step.toFloat()
        if (!serif && step >= Scale.ROW) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = Scale.tracking(step)
        setLineSpacing(dp(if (step in Scale.SMALL..Scale.BODY) 3 else 2).toFloat(), 1f)
        gravity = Gravity.CENTER_VERTICAL
        setTextColor(shade)
        if (serif) typeface = Typeface.SERIF
    }

internal fun MainActivity.button(value: String, active: Boolean = false, action: () -> Unit) =
    label(value, 15, colors.accent).apply {
        isSelected = active
        // A control that cannot be used now must look it, not only ignore the tap.
        setTextColor(android.content.res.ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf((colors.soft and 0xffffff) or 0x80000000.toInt(), colors.ink, colors.accent)))
        minHeight = dp(48)
        minWidth = dp(48)
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        clickable(0, action)
    }

/** Under the words of what holds now, exactly as long as they are. */
private class Holds(private val words: TextView, color: Int) : android.graphics.drawable.ColorDrawable(color) {
    override fun draw(canvas: Canvas) { val l = words.layout ?: return; val n = l.lineCount - 1; if (n < 0) return; val x = words.totalPaddingLeft - words.scrollX; val h = words.context.dp(2); val y = words.totalPaddingTop + l.getLineBottom(n) + words.context.dp(1); val save = canvas.save()
        canvas.clipRect(x + l.getLineLeft(n).toInt(), y, x + l.getLineRight(n).toInt(), y + h); super.draw(canvas); canvas.restoreToCount(save) }
}

// The single next step in a panel. Use at most one at a time.
internal fun MainActivity.primary(value: String, action: () -> Unit) = button(value, false, action).apply {
    val fill = round(colors.accent, 24); minHeight = dp(48)
    background = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x33000000), fill, fill)
    setTextColor(colors.onAccent); gives(.97f)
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
        background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), Underline(colors.accent, dp(2))); addState(intArrayOf(), Underline(colors.rule, dp(1).coerceAtLeast(1))) }
        setPadding(0, dp(10), 0, dp(10))
    }

internal fun TextView.trimLine() {
    setSingleLine()
    ellipsize = TextUtils.TruncateAt.END
}

/** The present value of a setting. A title may hold a colon too, and stays whole. */
private val VALUES = setOf("on", "off", "never contacted", "allowed", "may be contacted")

/**
 * A short question stands in the middle and waits for its answer. Anything to read or work through lies at the side, full height, where the page stays
 * in view; on a narrow window it comes up from below. A [menu] opens next to what was pressed.
 */
internal fun MainActivity.dialog(title: String, content: View, accept: String? = null, aside: Boolean = content !is TextView, menu: Boolean = false, near: View? = null, back: (() -> Unit)? = null, action: () -> Unit = {}): AlertDialog {
    val from = Origin.recent() ?: Origin.of(near); val wide = resources.configuration.screenWidthDp >= 600
    val form = if (menu && from != null) Stand.MENU else if (!aside || menu) Stand.ASK else if (wide) Stand.SIDE else Stand.BELOW
    val small = form == Stand.MENU; val edge = dp(if (small) Space.S else Space.XL)
    val box = column().apply {
        accessibilityPaneTitle = title
        setPadding(edge, dp(if (small) 0 else Space.XS), edge, dp(if (small) Space.S else Space.M))
        mount(content, FILL)
    }
    val theme = if (settings.night) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert
    val sheet = Sheet(this, theme, form, from)
    // A menu needs no headline: it stands at what was pressed. A sheet to look things up in is closed at its head, a question is answered at its foot.
    val closes = aside && accept == null && !small
    val header = row().apply {
        gravity = Gravity.TOP
        if (small) setPadding(dp(Space.S + Space.M), dp(Space.M), dp(Space.S + Space.M), dp(Space.XS)) else setPadding(dp(Space.XL), dp(if (aside) Space.L else 22), dp(if (aside) Space.S else Space.XL), dp(if (aside) Space.S else Space.M))
        mount((if (small) label(title, Scale.CAPTION, colors.soft).apply { maxLines = if (resources.configuration.fontScale > 1.3f) 6 else 2; ellipsize = android.text.TextUtils.TruncateAt.END } else label(title, Scale.TITLE, colors.ink, true).apply { setPadding(0, dp(if (aside) 9 else 0), 0, 0) }).apply { androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            // The name of a menu that came out of another one leads back there, to the same place.
            if (back != null) { text = "‹  $title"; contentDescription = "Back from $title"; minHeight = dp(48); buttonRole(); setTextColor(colors.accent); setOnClickListener { sheet.dismiss(); Origin.put(from); back() } } }, 0, WRAP, 1f)
        if (closes) mount(icon(Icon.CLOSE) { sheet.dismiss() }.apply { contentDescription = "Close"; tooltipText = "Close" })
    }
    sheet.setCustomTitle(header); sheet.head = header
    sheet.setView(if (content is ScrollView) box else ScrollView(this).apply { isVerticalScrollBarEnabled = !small; addView(box) })
    // A menu is left by choosing, or by touching anything else. A foot without buttons would only be empty space.
    if (!small && !closes && !(menu && accept == null)) sheet.buttons(accept, if (accept == null) "Close" else "Cancel", action)
    sheet.show(); sheet.window?.decorView?.setTag(R.id.ai_popup, sheet)
    sheet.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(colors.accent)
    sheet.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(colors.soft)
    for (id in intArrayOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE)) sheet.getButton(id)?.apply { isAllCaps = false; minHeight = dp(48); textSize = Scale.CONTROL.toFloat() }
    return sheet
}

private fun grave(name: String) = name.startsWith("Delete ") || name.startsWith("Move to Trash") || name.startsWith("Forget ") || name.startsWith("Remove ")

internal fun MainActivity.choices(title: String, options: List<Pair<String, () -> Unit>>, near: View? = null, back: (() -> Unit)? = null): AlertDialog {
    lateinit var popup: AlertDialog
    // Signs help only where they tell rows apart. One or two among many words are noise.
    val signs = options.map { signFor(it.first) }.let { l -> if (l.count { it != null } * 2 > l.size) l else l.map { null } }
    val list = column().apply {
        options.forEachIndexed { i, (name, fn) ->
            // What cannot easily be taken back stands a little apart.
            if (i > 0 && grave(name) && !grave(options[i - 1].first)) addView(View(this@choices).apply { setBackgroundColor(colors.rule) }, LinearLayout.LayoutParams(FILL, 1).apply { setMargins(dp(Space.XS), dp(Space.XS), dp(Space.XS), dp(Space.XS)) })
            val destructive = grave(name)
            // “Home on opening: on” is a name and its present value; they read better apart.
            val value = name.substringAfter(": ", "").takeIf { it in VALUES }
            val shade = if (destructive) colors.danger else colors.ink
            val item = button(if (value == null) name else name.substringBefore(": ")) { popup.dismiss(); fn() }.apply {
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(shade)
                typeface = Typeface.DEFAULT
                setPadding(dp(Space.XS), dp(6), dp(Space.XS), dp(6))
                textSize = Scale.CONTROL.toFloat()
                signs[i]?.let { signed(this, it, if (destructive) colors.danger else colors.soft) }
                // Names start on one line whether or not each has a sign of its own.
                if (signs[i] == null && signs.any { it != null }) setPadding(dp(Space.XS) + dp(34), dp(6), dp(Space.XS), dp(6))
                if (value != null) contentDescription = name
            }
            if (value == null) mount(item, FILL) else mount(row().apply {
                item.isClickable = false; item.isFocusable = false; item.background = null; item.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                mount(item, 0, WRAP, 1f); mount(label(value, Scale.SMALL, colors.soft).apply { setPadding(dp(Space.S), 0, dp(Space.S), 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
                contentDescription = name; clickable { popup.dismiss(); fn() }
            }, FILL)
        }
    }
    popup = dialog(title, list, menu = true, near = near, back = back)
    return popup
}

/** Said inside Folio. While another window is in front of the page the system says it, where it can be seen. */
internal fun MainActivity.notice(message: String) { if (staged && panel.hasWindowFocus()) say(message) else Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }

internal fun View.reveal() = Motion.arrive(this, dy = context.dp(10).toFloat())
