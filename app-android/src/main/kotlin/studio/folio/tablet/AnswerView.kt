package studio.folio.tablet

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.*
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.view.ViewCompat
import folio.answer.*
import folio.answer.Answer

/**
 * An answer on the screen: typeset sections drawn by Folio, each with what Folio could check about it. A section can be
 * touched to act on it. While more arrives only the sections that changed are drawn again, and nothing scrolls by itself.
 */
internal class AnswerView(private val app: MainActivity, private val on: On) {
    interface On { fun source(alias: String); fun touched(id: String); fun tools(id: String): View?; fun decide(id: String, take: Boolean)
        /** A figure with the values the person chose, in place of [b]. */
        val keeps: Boolean get() = false
        fun keep(b: Block, now: folio.answer.Live) {} }
    val list: LinearLayout = app.column()
    private val colors get() = app.colors
    private fun dp(v: Int) = app.dp(v)
    private class Drawn(val view: View, val key: Any)
    private val drawn = LinkedHashMap<String, Drawn>()
    var chosen: Set<String> = emptySet(); var active: String? = null; /** What the active section is doing, so that it is drawn again when that changes. */ var doing: Any? = null

    private var ground: Check.Ground? = null
    /** The sources are made ready once, not for every section and every word that comes in. */
    private fun ground(a: Answer) = ground?.takeIf { it.sources === a.sources && it.about == a.about } ?: Check.ground(a).also { ground = it }

    /** Values being tried out, until they are kept or the panel goes. */
    private val tried = HashMap<Block, folio.answer.Live>()

    fun show(a: Answer, changed: Set<String> = emptySet(), live: Boolean = false) {
        val shown = a.shown; for (gone in drawn.keys - shown.map { it.id }.toSet()) drawn.remove(gone)
        for ((i, s) in shown.withIndex()) {
            val stale = Check.cites(s.words).any { it in changed }; val growing = live && i == shown.lastIndex
            val key = listOf(s, s.id in chosen, s.id == active, stale, growing, colors.paper, a.sources.size, doing.takeIf { s.id == active })
            if (drawn[s.id]?.key != key) { val v = section(a, s, stale, growing); drawn[s.id] = Drawn(v, key) }
        }
        // Only what moved or changed is touched, so a long answer stays where it is being read.
        shown.forEachIndexed { i, s -> val v = drawn.getValue(s.id).view; if (list.getChildAt(i) !== v) { (v.parent as? ViewGroup)?.removeView(v); if (i < list.childCount && shown.getOrNull(i)?.id == list.getChildAt(i).getTag(R.id.answer_section)) list.removeViewAt(i); list.addView(v, minOf(i, list.childCount), LinearLayout.LayoutParams(FILL, WRAP)) } }
        while (list.childCount > shown.size) list.removeViewAt(list.childCount - 1)
    }

    private fun section(a: Answer, s: Section, stale: Boolean, growing: Boolean): View {
        val box = app.column(); box.setTag(R.id.answer_section, s.id); val picked = s.id in chosen; val act = s.id == active
        val first = s.now.blocks.first().part
        box.setPadding(dp(Space.M), dp(if (first == Part.HEADING) Space.L else Space.S), dp(Space.M), dp(if (first == Part.HEADING) 2 else Space.S))
        for ((i, b) in s.now.blocks.withIndex()) { if (i > 0) box.mount(View(app), 1, dp(Space.S)); box.mount(block(b, a), FILL) }
        if (!growing) {
            val by = when { s.now.by == By.PERSON || s.shown > 0 -> s.now.why; else -> "" }
            if (by.isNotEmpty()) box.mount(note(by, colors.soft), FILL)
            val remarks = Check.of(a, s, ground(a)); for (r in remarks) box.mount(note(when (r.kind) { Remark.Kind.FOUND -> "✓ "; Remark.Kind.OPEN -> "? "; Remark.Kind.TROUBLE -> "! " } + r.text, if (r.kind == Remark.Kind.TROUBLE) colors.warn else colors.soft).apply { contentDescription = spoken(r); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, FILL)
            if (stale) box.mount(note("! The source has changed since this was written", colors.warn), FILL)
            if (s.cut) box.mount(note("! The answer stopped here", colors.warn), FILL)
            if (s.kept.isNotEmpty()) box.mount(note("✓ Kept", colors.soft), FILL)
            s.waiting?.let { n -> box.mount(proposal(a, s, n), FILL) }
        }
        val outer = app.row().apply { gravity = Gravity.NO_GRAVITY }
        outer.mount(View(app).apply { setBackgroundColor(if (picked) colors.accent else 0) }, dp(3), FILL); outer.mount(box, 0, WRAP, 1f)
        if (growing) return outer.apply { setTag(R.id.answer_section, s.id) }
        val words = s.now.blocks.joinToString(". ") { Writer.plain(it) }
        val all = app.column().apply { setTag(R.id.answer_section, s.id); mount(outer, FILL) }
        outer.clickable(if (act) colors.desk else 0) { on.touched(s.id) }
        outer.contentDescription = (if (first == Part.HEADING) "Heading: " else "") + words.take(600) + (if (picked) ". Chosen to keep" else "") + Check.of(a, s, ground(a)).joinToString("") { ". " + spoken(it) } + (if (stale) ". The source has changed since this was written" else "") + (if (s.cut) ". The answer stopped here" else "") + if (s.waiting != null) ". A new wording waits below" else ""
        outer.isSelected = false; if (first == Part.HEADING) ViewCompat.setAccessibilityHeading(outer, true)
        if (act) on.tools(s.id)?.let { all.mount(it, FILL) }
        return all
    }
    private fun spoken(r: Remark) = when (r.kind) { Remark.Kind.FOUND -> "Checked: "; Remark.Kind.OPEN -> "Not checked: "; Remark.Kind.TROUBLE -> "Does not match: " } + r.text
    private fun note(t: String, shade: Int) = app.label(t, Scale.CAPTION, shade).apply { setPadding(0, dp(Space.XS), 0, 0) }

    /** The new wording beside the one that stands. Neither goes until the person says so. */
    private fun proposal(a: Answer, s: Section, n: Int): View = app.column().apply {
        val v = s.versions[n]; background = app.round(colors.surface, Corner.CONTROL, colors.rule); setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.XS))
        mount(app.label(v.why, Scale.CAPTION, colors.soft), FILL)
        for (b in v.blocks) { mount(View(app), 1, dp(Space.XS)); mount(block(b, a), FILL) }
        val probe = a.choose(s.id, n)[s.id]!!; for (r in Check.of(a, probe, ground(a))) if (r.kind != Remark.Kind.OPEN) mount(note((if (r.kind == Remark.Kind.FOUND) "✓ " else "! ") + r.text, if (r.kind == Remark.Kind.TROUBLE) colors.warn else colors.soft), FILL)
        mount(app.row().apply { mount(app.button("Use this") { on.decide(s.id, true) }.apply { contentDescription = "Use the new wording" }); mount(app.button("Keep mine") { on.decide(s.id, false) }.apply { contentDescription = "Keep the wording that stands" }) })
        (layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(Space.S)
    }

    private val least get() = sp(10)
    private fun sp(v: Int) = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, v.toFloat(), app.resources.displayMetrics)
    private val look get() = Look(colors.ink, colors.soft, colors.rule, colors.accent, colors.surface, ::dp, sp(1))

    /** Words with their emphasis, formulas and source marks. A source mark opens the passage. */
    fun words(t: String, size: Int, shade: Int = colors.ink): SpannableStringBuilder { val out = SpannableStringBuilder()
        for (r in Reader.runs(t)) { val from = out.length; out.append(if (r.math) "\uFFFC" else r.text); fun put(x: Any) = out.setSpan(x, from, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (r.math) put(MathSpan(r.text, sp(size), shade, least)); if (r.code) { put(TypefaceSpan("monospace")); put(BackgroundColorSpan(colors.desk)) }
            if (r.bold || r.italic) put(StyleSpan(if (r.bold && r.italic) Typeface.BOLD_ITALIC else if (r.bold) Typeface.BOLD else Typeface.ITALIC))
            if (r.cites.isNotEmpty()) { out.delete(from, out.length); r.cites.forEachIndexed { i, c -> if (i > 0) out.append(" "); val at = out.length; out.append(c); out.setSpan(object : ClickableSpan() { override fun onClick(v: View) = on.source(c)
            override fun updateDrawState(p: TextPaint) { p.color = colors.accent; p.isUnderlineText = false; p.isFakeBoldText = true; p.textSize *= .86f } }, at, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) } } }
        return out }
    private fun text(t: String, size: Int = Scale.BODY, shade: Int = colors.ink, serif: Boolean = false) = app.label("", size, shade, serif).apply { text = words(t, Scale.near(size), shade); gravity = Gravity.START; if (Answer.CITE.containsMatchIn(t)) { movementMethod = LinkMovementMethod.getInstance(); isFocusable = false; isClickable = false; isLongClickable = false } }
    /** Wide things move sideways on their own, so the panel never has to. */
    private fun wide(v: View) = HorizontalScrollView(app).apply { isHorizontalScrollBarEnabled = true; isFillViewport = true; isFocusable = false; addView(v, FrameLayout.LayoutParams(WRAP, WRAP)) }

    /** Whatever a model wrote, the worst that can happen is that it stands here as plain words. */
    fun block(b: Block, a: Answer): View = try { drawn(b).let { v -> if (b.more == 0) v else app.column().apply { mount(v, FILL); mount(note("${b.more} more ${if (b.part == Part.TABLE) "rows" else "lines"} are not shown", colors.warn), FILL) } } } catch (e: RuntimeException) { android.util.Log.w("Folio", "A block could not be drawn: ${e.javaClass.simpleName} at ${e.stackTrace.firstOrNull { "folio" in it.className }}"); app.label(Writer.plain(b), Scale.BODY).apply { gravity = Gravity.START } }
    private fun drawn(b: Block): View = when (b.part) {
        Part.HEADING -> text(b.text, if (b.level <= 2) Scale.ROW else Scale.BODY, serif = true).apply { setTypeface(Typeface.SERIF, Typeface.BOLD) }
        Part.TEXT -> text(b.text)
        Part.LIST -> app.column().apply { var n = b.level; for (i in b.items) { val mark = if (b.level > 0 && i.depth == 0) "${n++}." else if (i.depth == 0) "•" else "–"; mount(app.row().apply { gravity = Gravity.TOP; setPadding(dp(i.depth * 18), dp(2), 0, dp(2)); mount(app.label(mark, Scale.BODY, colors.soft).apply { gravity = Gravity.TOP }, dp(if (b.level > 0 && i.depth == 0) 26 else 16)); mount(text(i.text), 0, WRAP, 1f) }, FILL) } }
        Part.EQUATION -> wide(MathView(app, b.text, sp(18), colors.ink, least))
        Part.TABLE -> table(b)
        Part.CHART -> figure(b, ChartView(app, b, look), "Show the numbers") { table(Block(Part.TABLE, rows = b.rows)) }
        Part.DIAGRAM -> figure(b, wide(DiagramView(app, b, look)), "Show as a list") { text(Writer.plain(b), Scale.SMALL) }
        Part.LIVE -> folio.answer.Live.of(b)?.let { l -> LiveFigure(app, l, look, tried[b], { rows -> table(Block(Part.TABLE, rows = rows)) }, { wide(MathView(app, it, sp(18), colors.ink, least)) }, { tried[b] = it }, if (on.keeps) { now -> on.keep(b, now) } else null) } ?: text(b.text)
        Part.QUOTE -> app.row().apply { gravity = Gravity.NO_GRAVITY; mount(View(app).apply { setBackgroundColor(colors.accent) }, dp(2), FILL); mount(text(b.text, Scale.BODY, serif = true).apply { setPadding(dp(Space.M), 0, 0, 0) }, 0, WRAP, 1f) }
        Part.CODE -> wide(app.label(b.text, Scale.CAPTION).apply { typeface = Typeface.MONOSPACE; setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.S)); setHorizontallyScrolling(true) }).apply { background = app.round(colors.desk, Corner.CHIP) }
        Part.CALCULATION -> text(b.text, Scale.BODY).apply { background = app.round(colors.desk, Corner.CHIP); setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.S)) }
        Part.EXAMPLE, Part.DETAIL, Part.QUESTION, Part.CAUTION -> app.column().apply { mount(app.label(when (b.part) { Part.EXAMPLE -> "Example"; Part.DETAIL -> "More detail"; Part.QUESTION -> "A question for you"; else -> folio.answer.Writer.doubt(b) }, Scale.CAPTION, if (b.part == Part.CAUTION) colors.warn else colors.soft), FILL); mount(text(b.text), FILL) }
    }
    private fun figure(b: Block, v: View, other: String, plain: () -> View) = app.column().apply { if (b.part == Part.CHART && b.text.isNotBlank()) mount(app.label(b.text, Scale.SMALL, colors.ink).apply { setPadding(0, 0, 0, dp(Space.XS)) }, FILL); mount(v, FILL)
        val room = app.column(); mount(room, FILL); lateinit var flip: TextView; flip = app.button(other) { if (room.childCount == 0) { room.mount(plain(), FILL); flip.text = "Hide" } else { room.removeAllViews(); flip.text = other } }.apply { textSize = Scale.SMALL.toFloat(); gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(Space.M), 0) }; mount(flip) }
    private fun table(b: Block): View { val grid = TableLayout(app); val cols = b.rows[0].size; val right = (0 until cols).map { k -> k > 0 && b.rows.drop(1).count { Reader.figure(Reader.bare(it.getOrElse(k) { "" }).substringBefore(' ')) != null } * 2 > b.rows.size - 1 }
        b.rows.forEachIndexed { i, r -> if (i > 0) grid.addView(View(app).apply { setBackgroundColor(if (i == 1) colors.soft else colors.rule) }, TableLayout.LayoutParams(FILL, 1))
            grid.addView(TableRow(app).apply { r.forEachIndexed { k, v -> addView(text(v, Scale.SMALL, if (i == 0) colors.soft else colors.ink).apply { gravity = (if (right[k]) Gravity.END else Gravity.START) or Gravity.TOP; setPadding(if (k == 0) 0 else dp(Space.M), dp(6), 0, dp(6)); maxWidth = dp(if (cols <= 2) 260 else 170); fontFeatureSettings = "tnum" }) } }) }
        return wide(grid) }
}
