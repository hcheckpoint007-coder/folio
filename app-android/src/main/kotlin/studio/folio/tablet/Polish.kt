package studio.folio.tablet

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.core.graphics.PathParser
import folio.design.Symbols

/** Signs for menus, drawn on the same 24-unit grid and with the same line as the toolbar's. */
internal enum class Sign(val data: String) {
    MORE("M9 5L16 12L9 19"),
    ARRANGE("M4 4H10V10H4ZM14 4H20V10H14ZM4 14H10V20H4ZM14 14H20V20H14Z"), INSERT(Symbols.paths.getValue("Insert")), SHAPES(Symbols.paths.getValue("Shapes")),
    SPARK(Symbols.paths.getValue("Intelligence")),
    FIND(Symbols.paths.getValue("Search")),
    SHARE(Symbols.paths.getValue("Share")),
    FOCUS(Symbols.paths.getValue("Focus")),
    PAGES(Symbols.paths.getValue("Paper")),
    PEN(Symbols.paths.getValue("Write")),
    LINES("M4 7H20M4 12H20M4 17H13"),
    SPLIT("M5 4H19Q21 4 21 6V18Q21 20 19 20H5Q3 20 3 18V6Q3 4 5 4ZM12 4V20"),
    TEXT(Symbols.paths.getValue("Text")),
    UNDO(Symbols.paths.getValue("Undo")),
    REDO(Symbols.paths.getValue("Redo")),
    INFO("M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12M12 11V16.5M12 7.500H12.1"),
    CLOCK(Symbols.paths.getValue("Timeline")),
    EXPORT(Symbols.paths.getValue("Export")),
    LIBRARY(Symbols.paths.getValue("Library")),
    PLUS("M12 5V19M5 12H19"),
    GO("M5 12H19M13 6L19 12L13 18"), NEXT("M9.5 6.5L15 12L9.5 17.5"), BACK("M14.5 6.5L9 12L14.5 17.5"), DOTS("M6 12H6.01M12 12H12.01M18 12H18.01"),
    HOME("M3 11L12 3L21 11M5 9.500V20H19V9.500M10 20V14H14V20"),
    RESUME("M4 12A8 8 0 1 0 7 5.800M4 4V8H8M11 9L15 12L11 15Z"),
    LINK("M10 14A4 4 0 0 0 15.700 14L19 10.700A4 4 0 0 0 13.300 5L12 6.300M14 10A4 4 0 0 0 8.300 10L5 13.300A4 4 0 0 0 10.700 19L12 17.700"),
    BOX("M4 8V19Q4 21 6 21H18Q20 21 20 19V8M3 4H21V8H3ZM10 12H14"),
    GEAR(Symbols.paths.getValue("Settings")),
    TRASH(Symbols.paths.getValue("Trash")),
    PIN(Symbols.paths.getValue("Pin")),
    BOOK("M12 6Q8 3 3 5V19Q8 17 12 20Q16 17 21 19V5Q16 3 12 6ZM12 6V20"),
    FOLDER("M3 7Q3 5 5 5H9L11 8H19Q21 8 21 10V17Q21 19 19 19H5Q3 19 3 17Z"),
    INBOX("M4 13L6 5H18L20 13V18Q20 20 18 20H6Q4 20 4 18ZM4 13H9Q9 16 12 16Q15 16 15 13H20"),
    CHECK("M4 12.500L9.500 18L20 7"),
    TAG("M4 4H12L21 13L13 21L4 12ZM8 8H8.1"),
    QUOTE(Symbols.paths.getValue("Citation")),
    COMPARE(Symbols.paths.getValue("Compare")),
    CARDS("M8 4H18Q20 4 20 6V14M4 9H14Q16 9 16 11V18Q16 20 14 20H4Q2 20 2 18V11Q2 9 4 9"),
    QUIZ("M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12M9.500 9.500Q9.500 7 12 7Q14.500 7 14.500 9.500Q14.500 11 12 12.500V13.500M12 16.500H12.1"),
    TEACH("M2 9L12 4L22 9L12 14ZM6 11V16Q12 20 18 16V11M22 9V15"),
    LISTEN("M4 14V12A8 8 0 0 1 20 12V14M4 14H7V20H5Q4 20 4 19ZM20 14H17V20H19Q20 20 20 19Z"),
    GLOBE("M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12M3 12H21M12 3Q7 8 7 12Q7 16 12 21Q17 16 17 12Q17 8 12 3"),
    MAP(Symbols.paths.getValue("Explore")),
    MIC("M9 5Q9 2 12 2Q15 2 15 5V11Q15 14 12 14Q9 14 9 11ZM5 11Q5 18 12 18Q19 18 19 11M12 18V22"),
    CLASH("M13 2L5 13H11L10 22L19 10H13Z"),
    MISSED("M3 12Q12 2 21 12Q12 22 3 12M15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12"),
    PERSON("M16 8A4 4 0 1 1 8 8A4 4 0 1 1 16 8M4 21Q4 14 12 14Q20 14 20 21"),
    SYNC(Symbols.paths.getValue("Sync")),
    SCAN("M4 8V5Q4 4 5 4H8M16 4H19Q20 4 20 5V8M20 16V19Q20 20 19 20H16M8 20H5Q4 20 4 19V16M4 12H20"),
    KEYS("M4 6H20Q22 6 22 8V16Q22 18 20 18H4Q2 18 2 16V8Q2 6 4 6ZM6 10H6.1M10 10H10.1M14 10H14.1M18 10H18.1M8 14H16")
}

private val signs = listOf(
    "Ask Folio" to Sign.SPARK, "Project assistant" to Sign.SPARK, "AI account" to Sign.PERSON, "AI connections" to Sign.SPARK, "Find in document" to Sign.FIND, "Handwriting search" to Sign.PEN, "Scanned page search" to Sign.SCAN, "Share" to Sign.SHARE,
    "Focus mode" to Sign.FOCUS, "Focus writing" to Sign.LINES, "Close focus writing" to Sign.LINES, "Page actions" to Sign.PAGES, "Page " to Sign.PAGES, "Frames" to Sign.FOCUS, "Writing tools" to Sign.PEN, "Split view" to Sign.SPLIT,
    "Write text" to Sign.TEXT, "Undo" to Sign.UNDO, "Redo" to Sign.REDO, "Continuous view" to Sign.BOOK, "Document details" to Sign.INFO, "History and recovery" to Sign.CLOCK, "Export" to Sign.EXPORT, "Library and search" to Sign.LIBRARY,
    "New document" to Sign.PLUS, "Resume a project" to Sign.RESUME, "Research and links" to Sign.LINK, "Library tools" to Sign.BOX, "Settings" to Sign.GEAR, "Writing and appearance" to Sign.TEXT, "Pair and sync" to Sign.SYNC, "Move to Trash" to Sign.TRASH,
    "Home" to Sign.HOME, "Keyboard shortcuts" to Sign.KEYS, "Keep project local only" to Sign.PERSON, "Import" to Sign.INSERT, "Open sample workspace" to Sign.BOOK, "Add to reading queue" to Sign.BOOK, "Remove from reading queue" to Sign.BOOK, "Notes linked to ink" to Sign.LINK,
    "Sources and evidence" to Sign.QUOTE, "Review sources" to Sign.CHECK, "Backlinks" to Sign.LINK, "Versions of this paper" to Sign.CLOCK, "Review queue" to Sign.CARDS)
internal fun signFor(name: String): Sign? = signs.firstOrNull { name.startsWith(it.first) }?.second

internal class SignDrawable(sign: Sign, color: Int, private val px: Int, weight: Float = 1.65f) : Drawable() {
    private val path = PathParser.createPathFromPathData(sign.data)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = weight; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    override fun draw(c: Canvas) { val s = c.save(); c.translate(bounds.left.toFloat(), bounds.top.toFloat()); c.scale(bounds.width() / 24f, bounds.height() / 24f); c.drawPath(path, paint); c.restoreToCount(s) }
    override fun getIntrinsicWidth() = px
    override fun getIntrinsicHeight() = px
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { paint.colorFilter = f }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
/** A sign on a soft tile of its own colour. */
internal fun MainActivity.tile(sign: Sign, tint: Int, size: Int = 40): Drawable {
    val px = dp(size); val pad = dp(size) * 26 / 100
    return LayerDrawable(arrayOf(round((tint and 0xffffff) or (if (settings.night) 0x3d000000 else 0x1f000000), size * 30 / 100), SignDrawable(sign, tint, px))).apply { setLayerSize(0, px, px); setLayerInset(1, pad, pad, pad, pad); setBounds(0, 0, px, px) }
}
/** One colour for all signs. Rows are told apart by their words and shapes, not by a rainbow. */
internal val MainActivity.tints: IntArray get() = intArrayOf(colors.accent)

/** Puts a sign before a menu row's words. */
internal fun MainActivity.signed(row: TextView, sign: Sign, color: Int) = row.apply {
    setCompoundDrawablesRelative(SignDrawable(sign, color, dp(20)).apply { setBounds(0, 0, dp(20), dp(20)) }, null, null, null); compoundDrawablePadding = dp(14) }

/**
 * The few most used actions on top, then the first group. Every other group is one row that opens where this menu stands and leads back to it, so that
 * nothing has to be looked for in a long list.
 */
internal fun MainActivity.groupedMenu(title: String, quick: List<Pair<String, () -> Unit>>, groups: List<Pair<String, List<Pair<String, () -> Unit>>>>, near: View? = null): AlertDialog {
    lateinit var popup: AlertDialog
    val box = column()
    if (quick.isNotEmpty()) {
        val top = row().apply { isBaselineAligned = false; gravity = Gravity.TOP }
        for ((name, fn) in quick) top.mount(button(name) { popup.dismiss(); fn() }.apply {
            setTextColor(colors.ink); textSize = Scale.NOTE.toFloat(); typeface = Typeface.DEFAULT; gravity = Gravity.CENTER_HORIZONTAL; maxLines = 2
            setPadding(dp(Space.XS), dp(10), dp(Space.XS), dp(Space.S)); compoundDrawablePadding = dp(6)
            setCompoundDrawablesRelative(null, SignDrawable(signFor(name) ?: Sign.INFO, colors.ink, dp(22)).apply { setBounds(0, 0, dp(22), dp(22)) }, null, null)
        }, 0, WRAP, 1f)
        box.mount(top, FILL)
    }
    fun rule() = box.addView(View(this).apply { setBackgroundColor(colors.rule) }, LinearLayout.LayoutParams(FILL, 1).apply { setMargins(dp(Space.XS), dp(Space.XS), dp(Space.XS), dp(Space.XS)) })
    fun item(caption: String, bad: Boolean, fn: () -> Unit) = button(caption) { popup.dismiss(); fn() }.apply { gravity = Gravity.CENTER_VERTICAL; setTextColor(if (bad) colors.danger else colors.ink); typeface = Typeface.DEFAULT; textSize = Scale.CONTROL.toFloat(); setPadding(dp(Space.XS), dp(6), dp(Space.XS), dp(6)) }
    var behind = false
    groups.filter { it.second.isNotEmpty() }.forEachIndexed { i, (name, items) ->
        if (i > 0 && name.isNotEmpty() && items.size > 1) {
            if (!behind) rule(); behind = true
            box.mount(item(name, false) { Origin.put((popup as? Sheet)?.from); choices(name, items, near, back = { groupedMenu(title, quick, groups, near) }) }.apply {
                // The little arrow says that there is more behind it.
                setCompoundDrawablesRelative(null, null, SignDrawable(Sign.MORE, colors.soft, dp(16)).apply { setBounds(0, 0, dp(16), dp(16)) }, null) }, FILL)
        } else { if (i > 0 || quick.isNotEmpty()) rule(); for ((caption, fn) in items) box.mount(item(caption, caption.startsWith("Move to Trash"), fn), FILL) }
    }
    popup = dialog(title, box, menu = true, near = near)
    return popup
}

/** A thing Folio can do: its sign, its name, and what comes of it. A line in a list, not a card. */
internal fun MainActivity.featureCard(title: String, about: String, sign: Sign, action: () -> Unit): TextView = button("$title\n$about", false, action).apply {
    gravity = Gravity.CENTER_VERTICAL or Gravity.START
    setTextColor(colors.ink); textSize = Scale.CAPTION.toFloat(); typeface = Typeface.DEFAULT
    text = SpannableString("$title\n$about").apply {
        setSpan(android.text.style.RelativeSizeSpan(Scale.BODY / Scale.CAPTION.toFloat()), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(ForegroundColorSpan(colors.soft), title.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    contentDescription = "$title. $about"
    signed(this, sign, colors.soft); setPadding(dp(Space.XS), dp(10), dp(Space.XS), dp(10)); clickable(0, action)
}
/** One under the other, with a hairline between. */
internal fun MainActivity.ruled(rows: List<View>): LinearLayout = column().apply { rows.forEachIndexed { i, v -> if (i > 0) mount(View(context).apply { setBackgroundColor(colors.rule) }, FILL, 1); mount(v, FILL) } }

/** On or off, with the whole row to tap. */
@SuppressLint("UseSwitchCompatOrMaterialCode")
internal fun MainActivity.switch(caption: String, on: Boolean): CompoundButton = Switch(this).apply {
    text = caption; textSize = 16f; minHeight = dp(52); setTextColor(colors.ink); isChecked = on; setPadding(0, dp(4), 0, dp(4)); switchPadding = dp(16)
    val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
    thumbTintList = ColorStateList(states, intArrayOf(colors.accent, if (settings.night) colors.soft else colors.surface))
    trackTintList = ColorStateList(states, intArrayOf((colors.accent and 0xffffff) or 0x80000000.toInt(), (colors.soft and 0xffffff) or 0x80000000.toInt()))
}

private val linked = Regex("""!?\[([^\]\n]*)]\([^)\s]*\)"""); private val marks = Regex("""(?m)^\s{0,3}(?:#{1,6}\s+|>\s?|[-*+]\s+(?:\[[ xX]]\s+)?|\d+\.\s+)|[*_`~]{1,3}(?=\S)|(?<=\S)[*_`~]{1,3}""")
/** Text as it reads, without the signs that format it or the addresses behind its links. For lists and previews only. */
internal fun readable(t: String) = t.replace(linked, "$1").replace(Regex("""\(folio://[^)\s]*\)?|folio://\S*"""), "").replace(marks, "").replace(Regex("\\s+"), " ").trim()
