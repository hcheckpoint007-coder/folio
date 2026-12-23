package studio.folio.tablet

import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import folio.*
import folio.research.*
import studio.folio.tablet.EvidencePanel.Step

internal fun MainActivity.explore(ink: List<Stroke>) { if (ink.none { it.tool != Tool.HIGHLIGHTER }) notice("Draw around your writing first.") else { clearSelection(); showEvidence { asking.begin(ink) } } }

/** What handwriting may say, best first. Only readers that are on this tablet are used, and nothing is fetched. */
internal fun MainActivity.readInk(source: Doc, ink: List<Stroke>): List<String> {
    val written = ink.sortedBy { it.order }.map { it.transcript }.filter { it.isNotBlank() }.joinToString(" ")
    val learned = runCatching { folio.ink.PersonalInk.suggest(source, ink) }.getOrDefault(emptyList()); val plain = runCatching { Handwriting.suggest(ink).text }.getOrDefault("")
    val cursive = prefs.getString("cursive.language", null)?.let { tag -> runCatching { Cursive.run(this, tag, ink, Cursive.Action.READ) }.getOrNull() }.orEmpty()
    return (listOf(written) + learned + cursive + plain).filter { it.isNotBlank() }.distinct()
}

/** The words of a passage with those of the question in bold. */
internal fun wordsFound(quote: String, words: List<String>) = SpannableString("“${quote.replace('\n', ' ')}”").apply {
    for (m in Regex("[\\p{L}\\p{M}\\d]+").findAll(this)) if (words.any { w -> sameRoot(m.value, w) }) setSpan(StyleSpan(Typeface.BOLD), m.range.first, m.range.last + 1, 0)
}

/** A highlight that was made only because something on a page rests on it. It comes and goes with that through Undo and Redo. */
internal class OwnMark(val paper: String, val excerpt: Excerpt)

/** A link in words or ink, or a passage whose confirmed values name this one. */
private fun Doc.restsOn(id: String) = id in text || strokes.any { it.link?.endsWith("/$id") == true } || excerpts.any { it.id != id && id in it.comment }

/** Removes a highlight only while it is exactly what was made, and while nothing else rests on it, in the Trash either. */
private fun Store.unmark(mark: OwnMark, besides: String? = null) {
    val id = mark.excerpt.id; val now = get(mark.paper) ?: return
    if (now.deleted || now.excerpts.none { it == mark.excerpt } || list(includeDeleted = true).any { d -> d.id != besides && d.restsOn(id) }) return
    save(now.copy(excerpts = now.excerpts.filterNot { it.id == id }), now)
}

internal fun MainActivity.settleMarks(before: Doc, after: Doc) {
    for ((id, mark) in ownMarks.toMap()) {
        val had = before.restsOn(id); val has = after.restsOn(id); if (had == has) continue
        work({
            if (!has) store.unmark(mark, after.id)
            else store.get(mark.paper)?.let { now -> if (!now.deleted && now.pdfHash == mark.excerpt.hash && now.excerpts.none { it.id == id }) store.save(now.copy(excerpts = now.excerpts + mark.excerpt), now) }
        }, { }) { }
    }
}

/** The highlight of something that was not written after all. */
internal fun MainActivity.dropMark(id: String) { val mark = ownMarks.remove(id) ?: return
    work({ store.unmark(mark) }, { }) { } }

/** What is printed on a page of a paper, so that nothing is set over it: as a small picture, which also works for scans. */
internal class Print(val height: Float, private val wide: Int, private val tall: Int, private val marked: BooleanArray, /** White type is needed on it. */ val dark: Boolean) {
    /** Beyond the end of the picture nothing is known, so nothing is clear. */
    fun clear(box: RectF): Boolean { val k = wide / PAGE_WIDTH; if (box.bottom * k > tall + 1 && box.bottom <= height) return false
        for (y in (box.top * k).toInt().coerceAtLeast(0)..(box.bottom * k).toInt().coerceAtMost(tall - 1)) for (x in (box.left * k).toInt().coerceAtLeast(0)..(box.right * k).toInt().coerceAtMost(wide - 1)) if (marked[y * wide + x]) return false
        return true }
}
private fun MainActivity.printOf(d: Doc, page: Int): Print = store.blob(requireNotNull(d.pdfHash)).openPaper().use { pdf -> pdf.openPage(page).use { p ->
    val wide = 640; val tall = (wide.toFloat() * p.height / p.width.coerceAtLeast(1)).toInt().coerceIn(1, 8000); val picture = androidx.core.graphics.createBitmap(wide, tall).apply { eraseColor(-1) }
    val px = try {
        p.render(picture, null, android.graphics.Matrix().apply { setScale(wide.toFloat() / p.width, wide.toFloat() / p.width) }, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        IntArray(wide * tall).also { picture.getPixels(it, 0, wide, 0, 0, wide, tall) }
    } finally { picture.recycle() }
    // The paper is whatever colour most of the page has.
    val paper = px.asSequence().filterIndexed { i, _ -> i % 7 == 0 }.groupingBy { it and 0xf0f0f0 }.eachCount().maxBy { it.value }.key
    fun far(c: Int, shift: Int) = kotlin.math.abs((c shr shift and 255) - (paper shr shift and 255) - 8) > 36
    Print(p.heightWorld(), wide, tall, BooleanArray(px.size) { i -> val c = px[i]; far(c, 16) || far(c, 8) || far(c, 0) }, (paper shr 16 and 255) * 3 + (paper shr 8 and 255) * 6 + (paper and 255) < 1200) } }

/** Looks at the print of a page first, where there is any. Without it nothing is set on a paper. */
internal fun MainActivity.withPrint(page: Int, failed: () -> Unit = {}, then: (Print?) -> Unit) { val d = doc
    if (d.kind != Kind.PDF || d.pdfHash == null) then(null) else work({ printOf(d, page) }, { failed(); notice("This page cannot be read, so nothing was set on it.") }) { if (doc.id == d.id) then(it) else failed() } }

/** Where a page ends, whichever page is on the screen. */
internal fun Doc.room(page: Int, print: Print?): Float = print?.height ?: if (kind == Kind.CANVAS || kind == Kind.NOTE && pages == 1) Float.MAX_VALUE else maxOf(PAGE_HEIGHT, (strokes.filter { it.page == page }.maxOfOrNull { it.bounds().bottom } ?: 0f) + 48f)

/** A character that has no outline would be left out without a word, so it is named instead. */
private fun unset(text: String): String? { val paint = Paint(); text.codePoints().toArray().distinct().forEach { c ->
    if (Character.isWhitespace(c) || Character.getType(c).toByte() in setOf(Character.FORMAT, Character.CONTROL, Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK, Character.SPACE_SEPARATOR)) return@forEach
    val s = String(Character.toChars(c)); val path = android.graphics.Path(); paint.getTextPath(s, 0, s.length, 0f, 0f, path); if (path.isEmpty) return s }
    return null }

private const val WORDS = 15f
private const val PLACE = 12f

/**
 * Sets [words] and where they come from under [near], as ordinary ink in one group, or returns null when there is no clear
 * space for all of it. Nothing that is on the page is moved or covered.
 */
internal fun Doc.setUnder(near: RectF, page: Int, words: List<String>, place: String, link: String, print: Print? = null): Pair<Doc, RectF>? {
    // On a paper the space beside the print may be narrow.
    for (most in if (print == null) listOf(560f) else listOf(560f, 380f, 240f)) setUnder(near, page, words, place, link, print, most)?.let { return it }
    return null
}
private fun Doc.setUnder(near: RectF, page: Int, words: List<String>, place: String, link: String, print: Print?, most: Float): Pair<Doc, RectF>? {
    val height = room(page, print)
    val open = kind == Kind.CANVAS; val left = if (open) near.left else near.left.coerceIn(16f, PAGE_WIDTH - minOf(most, 356f) - 24f); val wide = if (open) most else minOf(most, PAGE_WIDTH - left - 24f)
    fun lines(text: String, size: Float): List<String> { val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size }; val out = ArrayList<String>()
        for (part in text.trim().lines()) { var rest = part.trim()
            while (rest.isNotEmpty()) { val fits = paint.breakText(rest, true, wide, null).coerceAtLeast(1); val cut = if (fits < rest.length) rest.lastIndexOf(' ', fits).takeIf { it > 0 } ?: fits else fits; out += rest.take(cut).trim(); rest = rest.drop(cut).trim() } }
        return out }
    val set = words.flatMap { w -> lines(w, WORDS) }.map { it to WORDS } + (TextUtils.ellipsize(place, android.text.TextPaint().apply { textSize = PLACE }, wide, TextUtils.TruncateAt.MIDDLE).toString() to PLACE); if (set.size > 120) return null
    val tall = set.sumOf { (it.second * 1.45f).toDouble() }.toFloat(); val around = strokes.filter { it.page == page }.map { it.bounds() }
    var top = near.bottom + 14f; var at: PointF? = null
    for (n in 0 until 600) { val box = RectF(left - 4f, top, left + wide, top + tall + 4f); if (!open && box.bottom > height - 8f) return null
        val hit = around.filter { RectF.intersects(it, box) }.maxOfOrNull { it.bottom } ?: if (print?.clear(box) == false) top else null; if (hit == null) { at = PointF(left, top); break }; top = maxOf(hit + 8f, top + 8f) }
    val start = at ?: return null; val group = uid(); var order = strokes.maxOfOrNull { it.order } ?: 0L; var y = start.y
    // On a paper it is never in the colour of the print, so that nobody takes it for the author's.
    val added = set.map { (t, size) -> y += size * 1.45f; setInType(t, start.x, y - size * .35f, size, page, ++order, if (print != null) folio.design.Token.ACTION.of(print.dark) else if (size == WORDS) 0xff202622.toInt() else 0xff5a605c.toInt(), group, link) }
    return copy(strokes = strokes + added) to added.extent()
}

/**
 * A question written by hand, and what one's own papers and notes say about it, beside the page it stands on. Everything is
 * found on this device. The page changes only when the person writes a finding on it, in one step.
 */
internal class AskPanel(private val p: EvidencePanel, private val app: MainActivity) {
    private val colors get() = app.colors
    private fun dp(v: Int) = app.dp(v)
    private var words = ""
    /** The ink of the question as it was when it was circled. It may be moved since, but not changed. */
    private var drawn = emptyMap<String, List<Sample>>()
    private var everywhere = false
    private var answer: Inquiry? = null
    private var differs = emptyList<Contrast>()
    private var looking = false
    private var turn = 0
    private var writing = false
    /** What was typed for a finding, so that going back to the list loses nothing. */
    private val mine = HashMap<String, String>()
    private val exactly = HashSet<String>()
    /** Where the person is typing, so that a redraw does not take the keyboard away. */
    private var cursor = -1

    fun forget() { turn++; words = ""; answer = null; differs = emptyList(); looking = false; writing = false; mine.clear(); exactly.clear(); cursor = -1 }
    private fun left(b: TextView) = b.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(16), 0) }

    fun begin(ink: List<Stroke>) {
        val ids = ink.filter { it.tool != Tool.HIGHLIGHTER }.mapTo(linkedSetOf()) { it.id }
        if (ids.isEmpty() || ink.map { it.page }.distinct().size > 1) { app.notice("Draw around one question."); return }
        forget(); drawn = ink.filter { it.id in ids }.associate { it.id to it.samples }; p.focus = null; everywhere = app.doc.project == "Inbox"; val source = app.doc; val s = Step.Question(ids); p.step = s; p.load(); val mineNow = turn
        app.work({ app.readInk(source, ink).firstOrNull()?.replace('\n', ' ')?.replace(Regex("\\s+"), " ")?.trim().orEmpty() }, { }) { read -> if (turn == mineNow && p.step === s && words.isBlank()) { words = read; p.draw() } }
    }

    fun drawQuestion(s: Step.Question) {
        val ink = p.strokes(s.strokes); if (ink.isEmpty()) { p.text("This question is no longer on the page."); return }
        p.ink(ink, 56)?.let { p.content.mount(it, FILL) }; p.gap(12)
        val field = app.field("What do you want to find out?", words, true).apply { named("Your question"); minLines = 1 }; p.content.mount(field, FILL)
        val scope = app.row(); if (app.doc.project != "Inbox") { for ((name, all) in listOf(app.doc.project to false, "Everything here" to true)) scope.mount(app.button(name, everywhere == all) { if (everywhere != all) { everywhere = all; if (answer != null || looking) look(s) else p.draw() } }); p.gap(4); p.content.mount(HorizontalScrollView(app).apply { isHorizontalScrollBarEnabled = false; addView(scope) }, FILL) }
        p.gap(8); val go = app.primary("Look in my papers and notes") { look(s) }; p.content.mount(go, FILL)
        val list = app.column().apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }; p.content.mount(list, FILL)
        fun ready() { go.visibility = if (answer == null) View.VISIBLE else View.GONE; go.isEnabled = words.isNotBlank() && !looking; go.alpha = if (go.isEnabled) 1f else .4f }
        field.doAfterTextChanged { t -> val now = t.toString(); if (now != words) { words = now; cursor = field.selectionStart; if (answer != null || looking) { turn++; looking = false; answer = null; differs = emptyList(); list.removeAllViews() } }; ready() }
        ready(); results(list, s); if (cursor >= 0) { field.requestFocus(); field.setSelection(cursor.coerceAtMost(field.length())) }
    }

    private fun look(s: Step.Question) {
        val q = words.trim(); if (q.isEmpty()) return
        val here = app.doc; val only = if (everywhere) null else here.project; val now = ++turn; looking = true; cursor = -1; answer = null; differs = emptyList()
        (app.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(p.content.windowToken, 0)
        p.draw()
        // This page is in view already. What is asked for is what the others say.
        app.work({ inquire(q, app.store.list().filter { it.id != here.id }, here.localOnly, only, 12).let { it to contrasts(it.found) } }, { if (now == turn) { looking = false; app.notice("Could not read your notes. Try again."); if (p.step === s) p.draw() } }) { (a, c) ->
            if (now != turn || here.id != app.doc.id) return@work
            looking = false; answer = a; differs = c; if (p.step === s) p.draw()
        }
    }

    private fun results(list: LinearLayout, s: Step.Question) {
        fun say(t: CharSequence, size: Int = 14, shade: Int = colors.soft, serif: Boolean = false, top: Int = 0) = list.mount(app.label("", size, shade, serif).apply { text = t; setPadding(0, dp(top), 0, dp(2)) }, FILL)
        if (looking) { say("Looking…", top = 16); return }
        val a = answer ?: return; val shown = a.found.take(5)
        if (shown.isEmpty()) say("Nothing here speaks about this. Try words a paper would use.", 15, colors.ink, top = 16)
        else say("${shown.size} of ${a.found.size} ${if (a.found.size == 1) "passage" else "passages"}, from ${a.looked} papers and notes", 13, top = 16)
        if (a.unread > 0) say("${a.unread} ${if (a.unread == 1) "paper has" else "papers have"} no text Folio can read, and could not be searched.", 13, top = 2)
        if (differs.isNotEmpty()) { say("Your sources differ on this.", 14, colors.warn, top = 8); list.mount(left(app.button("Compare them in Research") { app.research(words.trim()) })) }
        for (f in shown) {
            list.mount(View(app).apply { setBackgroundColor(colors.rule) }, LinearLayout.LayoutParams.MATCH_PARENT, 1); say(wordsFound(f.quote, a.words), 16, colors.ink, true, 12)
            say(f.place + "  ·  " + f.standpoint.title, 13, top = 2); if (f.cautions.isNotEmpty()) say(f.cautions.joinToString(". ") + ".", 13, if (f.printed) colors.warn else colors.soft)
            val acts = app.row(); acts.mount(left(app.button("Use this") { take(f, s) }).apply { contentDescription = "Use this passage from ${f.place}" })
            if (f.printed) acts.mount(left(app.button("See it there") { there(f, s) }).apply { contentDescription = "See this passage in ${f.place}" }); list.mount(acts, FILL)
        }
        if (a.found.size > shown.size) list.mount(left(app.button("See all in Research") { app.research(words.trim()) }))
    }

    private fun there(f: Found, s: Step.Question) { val visit = p.visit; val now = turn
        app.work({ still(f, app.doc); app.store.blob(f.doc.pdfHash!!).openPaper().use { d -> d.openPage(f.page ?: 0).use { it.regionOf(f.quote) } } }, { gone(f) }) { if (visit == p.visit && now == turn && p.step === s && app.evidence === p) p.go(Step.Original(f.doc, f.page ?: 0, it, s)) } }

    /** The source as it is now. Fails if it changed, went, or may no longer be seen beside this note. */
    private fun still(f: Found, here: Doc): Doc { val now = requireNotNull(app.store.get(f.doc.id))
        // What a reader wrote on a paper can change while the paper's file stays the same.
        check(!now.deleted && (!now.localOnly || here.localOnly) && (if (f.printed) now.pdfHash == f.doc.pdfHash else now.copy(excerpts = f.doc.excerpts) == f.doc)); return now }
    /** What was found no longer stands, so none of it stays on the screen. */
    private fun gone(f: Found) { turn++; looking = false; answer = null; differs = emptyList(); when (val s = p.step) { is Step.Answer -> p.go(s.back); is Step.Question -> p.draw(); else -> Unit }; app.notice("${f.place} changed or may no longer be used here. Look again.") }
    private fun take(f: Found, s: Step.Question) { val visit = p.visit; val now = turn; app.work({ still(f, app.doc) }, { gone(f) }) { if (visit == p.visit && now == turn && p.step === s) p.go(Step.Answer(f, s)) } }

    fun drawFinding(s: Step.Answer) {
        val f = s.found; p.back(s.back); p.text("“${f.quote.replace('\n', ' ')}”", 18, serif = true); p.text(f.place, 13, colors.soft); if (f.cautions.isNotEmpty()) p.text(f.cautions.joinToString(". ") + ".", 13, if (f.printed) colors.warn else colors.soft); p.gap(14)
        val own = app.field("What it tells you, in your own words", mine[f.key].orEmpty(), true).apply { named("What it tells you, in your own words"); minLines = 3 }; p.content.mount(own, FILL)
        val exact = app.switch("The exact words too", f.key in exactly).apply { setOnCheckedChangeListener { _, on -> if (on) exactly += f.key else exactly -= f.key } }; p.content.mount(exact, FILL); val about = p.text("", 13, colors.soft, top = 4)
        fun say() { about.text = if (own.text.isBlank()) "With nothing of your own, the exact words are written." else "Your words go under your question, with where they come from."; exact.isEnabled = own.text.isNotBlank() }
        own.doAfterTextChanged { mine[f.key] = it.toString(); say() }; say(); p.gap(8)
        p.content.mount(app.primary("Write on the page") { write(s, own.text.toString().trim(), exact.isChecked) }, FILL)
    }

    private fun write(s: Step.Answer, own: String, exact: Boolean) {
        if (writing) return; if (own.length > 4000) return app.notice("This is too long for the page. Write it as a note in Research.")
        val f = s.found; unset(own)?.let { return app.notice("“$it” cannot be set on a page. Leave it out, or write it by hand.") }
        unset((if (exact || own.isEmpty()) f.quote else "") + f.place)?.let { return app.notice("“$it” in this passage cannot be set on a page." + if (exact || own.isEmpty()) " Say it in your own words." else "") }
        writing = true; val here = app.doc; val visit = p.visit
        app.work({
            val now = still(f, here)
            val rects = if (f.printed) runCatching { app.store.blob(now.pdfHash!!).openPaper().use { d -> d.openPage(f.page ?: 0).use { it.regionOf(f.quote) } } }.getOrDefault(emptyList()) else emptyList()
            val e = f.mark(now, rects); val fresh = e != null && now.excerpts.none { it.id == e.id }
            if (fresh) app.store.save(now.copy(excerpts = now.excerpts + e!!), now)
            Triple(if (e != null) "folio://excerpt/${e.id}" else "folio://doc/${now.id}", e.takeIf { fresh }, now.id)
        }, { writing = false; gone(f) }) { (link, fresh, paper) ->
            if (fresh != null) app.ownMarks[fresh.id] = OwnMark(paper, fresh)
            fun drop() { writing = false; if (fresh != null) app.dropMark(fresh.id) }
            fun still() = visit == p.visit && app.doc.id == here.id && app.evidence === p && app.doc.localOnly == here.localOnly
            if (!still()) return@work drop()
            app.withPrint(app.doc.strokes.firstOrNull { it.id in s.back.strokes }?.page ?: app.page, ::drop) { print ->
            if (!still()) return@withPrint drop()
            // The question has to stand as it did when it was asked, or this would answer something else.
            val ink = p.strokes(s.back.strokes); if (ink.isEmpty() || ink.associate { it.id to it.samples } != drawn) { drop(); app.notice("Your question changed. Draw around it again."); return@withPrint }
            val parts = listOfNotNull(own.takeIf { it.isNotEmpty() }, "“${f.quote.replace('\n', ' ')}”".takeIf { exact || own.isEmpty() })
            val set = runCatching { app.doc.setUnder(ink.extent(), ink[0].page, parts, f.place, link, print) }
            val (next, box) = set.getOrNull() ?: run { drop(); app.notice(if (set.isFailure) "Some of these characters cannot be set on a page." else "There is no clear space under your question. Make room first."); return@withPrint }
            writing = false; val at = ink[0].page
            mine.remove(f.key); app.edit(next)
            // The page with the question comes back if another was turned to, and what was written stands clear of the panel.
            fun show() { app.sheet.post { if (app.doc.id == next.id && app.page == at) app.sheet.bring(RectF(box).apply { union(ink.extent()) }, box, p.covers) } }
            if (app.page != at) app.gotoPage(at) { show() } else show()
            if (p.step === s) p.go(s.back); p.said = "Written under your question" to { if (app.doc == next) app.undo() else app.notice("The note changed since. Use Undo in the note."); p.said = null; p.draw() }; p.draw()
            }
        }
    }
}

/** The name of a field for a screen reader, which still reads what is typed in it. */
internal fun EditText.named(name: String) { tag = name; ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) { super.onInitializeAccessibilityNodeInfo(host, info); info.hintText = name } }) }
