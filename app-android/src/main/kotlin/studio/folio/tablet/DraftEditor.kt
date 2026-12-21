package studio.folio.tablet

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.Layout
import android.text.Spannable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.MotionEvent
import android.widget.EditText

/*
 * A draft looks like a document while it is written. The text stays plain Markdown, character for character; only how it is
 * drawn changes. The signs that make the formatting show up again on the line the cursor is in, so they can be edited.
 */

/** Every span put here by the styler, so that only these are ever removed. Two with one `key` look the same. */
private interface Styled { val key: Int }
private class Size(f: Float) : RelativeSizeSpan(f), Styled { override val key = 100 + (f * 1000).toInt() }
private class Face(style: Int) : StyleSpan(style), Styled { override val key = 10 + style }
private class Family(name: String) : TypefaceSpan(name), Styled { override val key = 20 + name.length }
private class Tint(color: Int) : ForegroundColorSpan(color), Styled { override val key = color xor 0x5a5a5a }
private class Struck : StrikethroughSpan(), Styled { override val key = 1 }
/** Characters that are still there but take no room. */
private class Hidden : ReplacementSpan(), Styled {
    override val key = 2
    override fun getSize(p: Paint, t: CharSequence?, s: Int, e: Int, fm: Paint.FontMetricsInt?): Int { if (fm != null) p.getFontMetricsInt(fm); return 0 }
    override fun draw(c: Canvas, t: CharSequence?, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {}
}
private class Bullet(private val color: Int) : ReplacementSpan(), Styled {
    override val key = 3
    override fun getSize(p: Paint, t: CharSequence?, s: Int, e: Int, fm: Paint.FontMetricsInt?): Int { if (fm != null) p.getFontMetricsInt(fm); return (p.textSize * 1.15f).toInt() }
    override fun draw(c: Canvas, t: CharSequence?, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {
        val was = p.color; p.color = color; c.drawCircle(x + p.textSize * .42f, y - p.textSize * .33f, p.textSize * .13f, p); p.color = was }
}
private class Put(val span: Styled, val from: Int, val to: Int)
internal class CheckMark(val done: Boolean, private val color: Int, private val on: Int) : ReplacementSpan(), Styled {
    override val key = if (done) 5 else 4
    override fun getSize(p: Paint, t: CharSequence?, s: Int, e: Int, fm: Paint.FontMetricsInt?): Int { if (fm != null) p.getFontMetricsInt(fm); return (p.textSize * 1.6f).toInt() }
    override fun draw(c: Canvas, t: CharSequence?, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {
        val q = Paint(Paint.ANTI_ALIAS_FLAG); val a = p.textSize; val l = x + a * .06f; val b = y + a * .12f; val w = a * .96f; val r = a * .24f
        q.color = color; q.strokeWidth = a * .09f; q.strokeCap = Paint.Cap.ROUND; q.strokeJoin = Paint.Join.ROUND
        q.style = if (done) Paint.Style.FILL else Paint.Style.STROKE
        c.drawRoundRect(l, b - w, l + w, b, r, r, q)
        if (done) { q.style = Paint.Style.STROKE; q.color = on; q.strokeWidth = a * .12f
            c.drawLine(l + w * .25f, b - w * .48f, l + w * .43f, b - w * .3f, q); c.drawLine(l + w * .43f, b - w * .3f, l + w * .76f, b - w * .68f, q) }
    }
}
private class Bar(private val color: Int, private val width: Int, private val gap: Int) : LeadingMarginSpan, Styled {
    override val key = 6
    override fun getLeadingMargin(first: Boolean) = width + gap
    override fun drawLeadingMargin(c: Canvas, p: Paint, x: Int, dir: Int, top: Int, base: Int, bottom: Int, t: CharSequence?, s: Int, e: Int, first: Boolean, l: Layout?) {
        val was = p.color; val style = p.style; p.color = color; p.style = Paint.Style.FILL
        c.drawRoundRect(x.toFloat(), top.toFloat(), (x + dir * width).toFloat(), bottom.toFloat(), width / 2f, width / 2f, p); p.color = was; p.style = style }
}

private val heading = Regex("""^(#{1,5}) +(?=\S)""")
private val task = Regex("""^(\s*)[-*] \[([ xX])] """)
private val bulleted = Regex("""^(\s*)[-*] (?=\S)""")
private val quoted = Regex("""^> ?""")
private val strong = Regex("""\*\*(?=\S)(.+?)(?<=\S)\*\*""")
private val slanted = Regex("""(?<![*\w])\*(?=[^\s*])([^*\n]+?)(?<=[^\s*])\*(?![*\w])""")
private val typed = Regex("""`([^`\n]+)`""")
private val linked = Regex("""\[([^\]\n]+)]\(([^)\s]+)\)""")
/** A very long draft stays plain, so that typing never waits. */
internal const val STYLED_MOST = 150_000

/** Only the characters. `subSequence` of styled text copies every span with them, which in a long draft takes half a second. */
private fun CharSequence.letters(from: Int, to: Int): String = CharArray(to - from).also { android.text.TextUtils.getChars(this, from, to, it, 0) }.concatToString()

/** Styles the whole lines between `from` and `to`. `caret` is the line being edited, whose signs stay visible. */
internal fun MainActivity.styleMarkdown(s: Spannable, from: Int, to: Int, caret: IntRange?) {
    if (s.length > STYLED_MOST) return
    var a = from.coerceIn(0, s.length); while (a > 0 && s[a - 1] != '\n') a--
    var end = to.coerceIn(a, s.length); while (end < s.length && s[end] != '\n') end++
    val first = a; val last = end
    var code = false; var at = 0; val before = s.letters(0, a)
    while (true) { val f = before.indexOf("```", at); if (f < 0) break; code = !code; at = f + 3 }
    val want = ArrayList<Put>()
    fun put(span: Styled, x: Int, y: Int) { if (y > x) want += Put(span, x, y) }
    while (a <= end) {
        var b = a; while (b < end && s[b] != '\n') b++
        val line = s.letters(a, b)
        val open = caret != null && caret.first <= b && caret.last >= a
        fun hide(x: Int, y: Int) = if (open) put(Tint((colors.soft and 0xffffff) or 0x8c000000.toInt()), a + x, a + y) else put(Hidden(), a + x, a + y)
        if (line.startsWith("```")) { code = !code; put(Tint(colors.soft), a, b) }
        else if (code) { put(Family("monospace"), a, b); put(Size(.88f), a, b) }
        else if (line.isNotEmpty()) {
            val h = heading.find(line); val t = task.find(line); val u = bulleted.find(line); val q = quoted.find(line)
            when {
                h != null -> { put(Size(when (h.groupValues[1].length) { 1 -> 1.72f; 2 -> 1.36f; 3 -> 1.16f; else -> 1.04f }), a, b); put(Family("serif"), a, b); put(Face(Typeface.BOLD), a, b); hide(0, h.range.last + 1) }
                t != null -> { val done = t.groupValues[2] != " "; val x = t.groupValues[1].length
                    if (open) hide(x, t.range.last + 1) else put(CheckMark(done, if (done) colors.accent else colors.soft, colors.paper), a + x, a + t.range.last + 1)
                    if (done) { put(Tint(colors.soft), a + t.range.last + 1, b); put(Struck(), a + t.range.last + 1, b) } }
                u != null -> if (!open) put(Bullet(colors.accent), a + u.groupValues[1].length, a + u.range.last + 1)
                q != null -> { put(Bar(colors.accent, dp(3), dp(13)), a, b); put(Tint(colors.soft), a, b); put(Face(Typeface.ITALIC), a, b); hide(0, q.range.last + 1) }
            }
            for (m in strong.findAll(line)) { put(Face(Typeface.BOLD), a + m.range.first, a + m.range.last + 1); hide(m.range.first, m.range.first + 2); hide(m.range.last - 1, m.range.last + 1) }
            for (m in slanted.findAll(line)) { put(Face(Typeface.ITALIC), a + m.range.first, a + m.range.last + 1); hide(m.range.first, m.range.first + 1); hide(m.range.last, m.range.last + 1) }
            for (m in typed.findAll(line)) { put(Family("monospace"), a + m.range.first, a + m.range.last + 1); put(Size(.9f), a + m.range.first, a + m.range.last + 1); hide(m.range.first, m.range.first + 1); hide(m.range.last, m.range.last + 1) }
            for (m in linked.findAll(line)) { val words = m.groups[1]!!.range
                put(Tint(colors.accent), a + words.first, a + words.last + 1); hide(m.range.first, words.first); hide(words.last + 1, m.range.last + 1) }
        }
        a = b + 1
    }
    // Spans move along with the text, so while a word is typed nearly all of them are right already. Each one added or removed
    // makes Android sort all of the draft's spans again, so only the ones that differ are touched.
    val have = HashMap<Triple<Int, Int, Int>, ArrayDeque<Styled>>()
    for (span in s.getSpans(first, last, Styled::class.java)) if (s.getSpanStart(span) >= first && s.getSpanEnd(span) <= last)
        have.getOrPut(Triple(span.key, s.getSpanStart(span), s.getSpanEnd(span))) { ArrayDeque() }.addLast(span)
    val add = want.filter { w -> have[Triple(w.span.key, w.from, w.to)]?.removeFirstOrNull() == null }
    for (gone in have.values) for (span in gone) s.removeSpan(span)
    for (w in add) s.setSpan(w.span, w.from, w.to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
}

/**
 * The text of a draft. After each letter Android reports every span further down as changed, since it has moved by one, and
 * the layout measures a paragraph again for each: in a long draft, thousands of them and half a second a letter. A span that
 * only moved along with its text looks the same, so those reports stop here. All others go through: the cursor, the keyboard's
 * own marks, and any span that is added or removed.
 */
private class DraftText(source: CharSequence) : android.text.SpannableStringBuilder(source) {
    private var replacing = 0
    private var quiet: Array<android.text.SpanWatcher>? = null
    override fun replace(start: Int, end: Int, tb: CharSequence?, tbstart: Int, tbend: Int): android.text.SpannableStringBuilder {
        replacing++
        try { return super.replace(start, end, tb, tbstart, tbend) } finally { if (--replacing == 0) quiet = null }
    }
    @Suppress("UNCHECKED_CAST")
    override fun <T : Any?> getSpans(from: Int, to: Int, kind: Class<T>?): Array<T> {
        if (replacing == 0 || kind != android.text.SpanWatcher::class.java) return super.getSpans(from, to, kind)
        return (quiet ?: arrayOf<android.text.SpanWatcher>(object : android.text.SpanWatcher {
            // All watchers of a field cover its whole text.
            private val all = super@DraftText.getSpans(0, length, android.text.SpanWatcher::class.java)
            override fun onSpanAdded(t: Spannable?, what: Any?, s: Int, e: Int) = all.forEach { it.onSpanAdded(t, what, s, e) }
            override fun onSpanRemoved(t: Spannable?, what: Any?, s: Int, e: Int) = all.forEach { it.onSpanRemoved(t, what, s, e) }
            override fun onSpanChanged(t: Spannable?, what: Any?, os: Int, oe: Int, ns: Int, ne: Int) { if (what !is Styled || ns - os != ne - oe) all.forEach { it.onSpanChanged(t, what, os, oe, ns, ne) } }
        }).also { quiet = it }) as Array<T>
    }
}

@SuppressLint("ViewConstructor", "AppCompatCustomView")
internal class DraftEditor(private val host: MainActivity) : EditText(host) {
    private var live = false
    private var line = 0..0
    private var changed = 0..0

    init { setEditableFactory(object : Editable.Factory() { override fun newEditable(source: CharSequence): Editable = DraftText(source) }) }

    /** Call once the text is in. */
    fun begin() {
        live = true; line = lineAt(selectionStart)
        host.styleMarkdown(text, 0, text.length, line)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) { changed = start..start + count }
            override fun afterTextChanged(s: Editable) {
                // A fence changes every line after it.
                val fence = "``" in s.letters((changed.first - 3).coerceAtLeast(0), (changed.last + 3).coerceAtMost(s.length))
                line = lineAt(selectionStart); host.styleMarkdown(s, changed.first, if (fence) s.length else changed.last, line)
            }
        })
    }
    private fun lineAt(i: Int): IntRange {
        val t = text; var a = i.coerceIn(0, t.length); while (a > 0 && t[a - 1] != '\n') a--
        var b = i.coerceIn(0, t.length); while (b < t.length && t[b] != '\n') b++
        return a..b
    }
    override fun onSelectionChanged(start: Int, end: Int) {
        super.onSelectionChanged(start, end)
        if (!live || text.length > STYLED_MOST) return
        val next = lineAt(start).first..lineAt(end).last
        if (next == line) return
        val was = line; line = next
        host.styleMarkdown(text, was.first.coerceAtMost(text.length), was.last.coerceAtMost(text.length), next)
        host.styleMarkdown(text, next.first, next.last, next)
    }
    /** A tap on a checkbox ticks it instead of placing the cursor. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP && live && event.eventTime - event.downTime < 400) {
            val box = boxAt(event.x, event.y)
            if (box != null) { event.action = MotionEvent.ACTION_CANCEL; super.onTouchEvent(event); tick(box); return true }
        }
        return super.onTouchEvent(event)
    }
    private fun boxAt(x: Float, y: Float): CheckMark? {
        val l = layout ?: return null
        val row = l.getLineForVertical((y - totalPaddingTop + scrollY).toInt()); val from = l.getLineStart(row)
        return text.getSpans(from, l.getLineEnd(row), CheckMark::class.java).firstOrNull { b ->
            val left = l.getPrimaryHorizontal(text.getSpanStart(b)) + totalPaddingLeft; x in left - host.dp(10)..left + textSize * 1.7f }
    }
    internal fun tick(box: CheckMark) { val at = text.getSpanStart(box); val sign = text.indexOf("[", at) + 1; if (at >= 0 && sign > 0) text.replace(sign, sign + 1, if (box.done) " " else "x") }
}
