package studio.folio.tablet

import android.graphics.*
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import folio.*
import folio.Point
import folio.compute.*
import folio.research.*
import kotlin.math.ceil
import studio.folio.tablet.EvidencePanel.Step

/** What a confirmed line comes to, set beside it on screen in the size of the page. It is never part of the document, an export or a print. */
internal class SumMark(val id: String, val page: Int, val text: String, val x: Float, val baseline: Float, val doubt: Boolean, val said: String, /** Shown while a value is only being tried. */ val tried: Boolean = false)

internal const val RESULT_SIZE = 15f
private const val SET_SIZE = 18f
private val resultFace: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
private fun today() = java.time.LocalDate.now().toString()

/** Words set in type as ordinary vector ink: movable, erasable, printed, and searchable by what they say. */
internal fun setInType(words: String, x: Float, baseline: Float, size: Float, page: Int, order: Long, color: Int, group: String?, link: String? = null): Stroke {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size }
    val path = Path(); paint.getTextPath(words, 0, words.length, x, baseline, path)
    val cursor = PathMeasure(path, true)
    val outlines = mutableListOf<List<Point>>()
    val p = FloatArray(2)
    do {
        val n = ceil(cursor.length * 1.45f).toInt().coerceIn(3, 1000)
        if (cursor.length > 0) outlines += (0 until n).map { cursor.getPosTan(cursor.length * it / n, p, null); Point(p[0], p[1]) }
    } while (cursor.nextContour())
    require(outlines.isNotEmpty())
    return Stroke(page = page, tool = Tool.PEN, width = 1f, color = color, order = order, group = group, link = link, samples = listOf(Sample(x, baseline), Sample(x + paint.measureText(words), baseline, 90)), transcript = words, outlines = outlines)
}

private fun Stroke.typeset() = outlines.isNotEmpty() && samples.size == 2 && transcript.isNotBlank()

/** Clear paper for one line of type, as near under [near] as there is any. */
private fun Doc.clearLine(near: RectF, page: Int, wide: Float, print: Print?): PointF? {
    val height = room(page, print)
    val around = strokes.filter { it.page == page }.map { it.bounds() }; val open = kind == Kind.CANVAS; val left = if (open) near.left else near.left.coerceIn(8f, maxOf(8f, PAGE_WIDTH - wide - 8f))
    var y = near.bottom + 12f
    repeat(400) {
        val box = RectF(left, y, left + wide, y + SET_SIZE * 1.35f); if (!open && box.bottom > height - 8f) return null
        val hit = around.filter { RectF.intersects(it, box) }.maxOfOrNull { it.bottom } ?: if (print?.clear(box) == false) y else return PointF(left, y + SET_SIZE)
        y = maxOf(hit + 6f, y + 6f)
    }
    return null
}

/** Worked out away from the page, a moment after the pen has rested, and only in notes that hold a confirmed line. */
internal fun MainActivity.refreshSums() {
    main.removeCallbacks(sumsLater)
    if (sheet.resultsOf != doc.id) { sheet.results = emptyList(); sheet.trials = emptyList(); sheet.resultsOf = doc.id; sheet.redraw() }
    if (doc.tags.none(::isSum)) { if (sheet.results.isNotEmpty()) { sheet.results = emptyList(); sheet.redraw() }; return }
    main.postDelayed(sumsLater, 260)
}
private fun isSum(tag: String) = tag.startsWith("folio-sum:")

/** The place beside a line where what it comes to can stand without covering anything: after it, under it, or over its end. */
private fun Doc.beside(l: Line, text: String): PointF {
    val wide = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = RESULT_SIZE; typeface = resultFace }.measureText(text)
    val here = strokes.filter { it.page == l.page }; val box = here.filter { it.id in l.strokes }.extent(); val others = here.filter { it.id !in l.strokes }.map { it.bounds() }
    fun free(x: Float, base: Float) = (kind == Kind.CANVAS || x + wide < PAGE_WIDTH - 4f) && RectF(x, base - RESULT_SIZE, x + wide, base + 4f).let { b -> others.none { RectF.intersects(it, b) } }
    val places = listOf(PointF(box.right + 14f, box.centerY() + RESULT_SIZE * .36f), PointF(box.left, box.bottom + RESULT_SIZE + 6f), PointF(maxOf(4f, box.right - wide), box.top - 7f))
    return places.firstOrNull { free(it.x, it.y) } ?: places[0].apply { if (kind != Kind.CANVAS) x = minOf(x, PAGE_WIDTH - wide - 4f) }
}

internal fun MainActivity.sums() {
    val source = doc
    work({
        val w = Working(source); val done = w.work()
        val docs = if (w.lines.any { it.passage != null }) store.list() else emptyList(); val evidence = Evidence(docs, forPrivate = source.localOnly)
        val doubted = w.lines.filter { l -> l.state != LineState.READY || lost(l, docs, source.localOnly) || origin(l, docs, evidence, source.localOnly)?.doubt != null }.mapTo(hashSetOf()) { it.id }
        w.lines.mapNotNull { l ->
            val r = done.getValue(l.id); val shaky = l.id in doubted || r is Worked.Known && r.rests.any { it in doubted }
            // A line that only gives a value already says it.
            val text = when { r is Worked.Known && l.formula?.given != null -> if (shaky) "?" else return@mapNotNull null
                r is Worked.Known -> (if (l.text.endsWith("=")) "" else if (r.amount.exact) "= " else "") + r.amount.said() + if (shaky) "  ?" else ""
                else -> "?" }
            val at = source.beside(l, text)
            SumMark(l.id, l.page, text, at.x, at.y, shaky || r is Worked.Open, "${l.title}: ${if (r is Worked.Known) r.amount.said() else (r as Worked.Open).why}${if (shaky) ". Needs another look" else ""}")
        }
    }) { found -> if (source.id == doc.id && source.tags == doc.tags) { sheet.results = found; sheet.redraw() } }
}

internal fun MainActivity.calculate(ink: List<Stroke>) { if (ink.none { it.tool != Tool.HIGHLIGHTER }) notice("Draw around your writing first.") else { clearSelection(); showEvidence { sums.ask(ink) } } }
internal fun MainActivity.openSum(id: String) = showEvidence { if (id.isEmpty()) sums.all() else sums.open(id) }

/**
 * The part of the side panel that works with confirmed lines: what does this writing say, what does it come to, and what
 * if one of its values were another. A trial lives in this object only. The page changes when the person says so, in one
 * step that one Undo takes back.
 */
internal class SumPanel(private val p: EvidencePanel, private val app: MainActivity) {
    private val colors get() = app.colors
    private fun dp(v: Int) = app.dp(v)
    private var trying = mapOf<String, Exact>()
    private var working = Working(Doc())
    /** The words in the field, kept while the panel is redrawn. */
    private var words = ""
    private var offered = emptyList<String>()
    private var read = emptySet<String>()
    /** Something is on its way to the page. A second tap is not a second line. */
    private var writing = false

    fun forget() { trying = emptyMap(); words = ""; offered = emptyList(); read = emptySet(); writing = false }
    private fun left(b: TextView) = b.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(12), 0) }
    private fun line() = p.content.mount(View(app).apply { setBackgroundColor(colors.rule) }, FILL, 1)
    private fun changed(next: Doc, said: String, then: Step) { val was = app.doc; app.edit(next); trying = emptyMap(); p.go(then); p.said = said to { if (app.doc == next) app.undo() else { app.notice("The note changed since. Use Undo in the note.") }; trying = emptyMap(); p.go(if (Working(was).lines.isEmpty()) Step.Review else Step.Sums) }; p.load() }

    // ---- What does it say

    fun ask(ink: List<Stroke>) {
        val known = Working(app.doc).lines.firstOrNull { l -> ink.any { it.id in l.strokes } && l.state == LineState.READY }
        if (known != null && ink.all { it.id in known.strokes }) return open(known.id)
        begin(ink)
    }

    private fun begin(ink: List<Stroke>) {
        val ids = ink.filter { it.tool != Tool.HIGHLIGHTER }.mapTo(linkedSetOf()) { it.id }
        if (ids.isEmpty() || ink.map { it.page }.distinct().size > 1) { app.notice("Choose one line of writing."); return }
        forget(); read = ids; val source = app.doc; val names = Working(source).names
        val written = ink.map { it.transcript }.filter { it.isNotBlank() }.joinToString(" "); words = written
        p.step = Step.Say(ids); p.load()
        app.work({
            val all = app.readInk(source, ink).filter { '\n' !in it.trim() }
            Formula.readings(all, names) to all
        }, { }) { (good, all) ->
            if (read != ids) return@work
            offered = good; if (words.isBlank() || words == written && good.isNotEmpty()) words = good.firstOrNull() ?: all.firstOrNull()?.trim().orEmpty()
            if (p.step is Step.Say) p.draw()
        }
    }

    fun drawSay(s: Step.Say) {
        val ink = p.strokes(s.strokes); if (ink.isEmpty()) { p.text("This handwriting is no longer on the page."); return }
        p.text("What does this say?", 22, serif = true); p.gap(10)
        p.ink(ink, 72)?.let { p.content.mount(it, FILL) }; p.gap(14)
        val field = app.field("Price = 12.50 USD", words).apply { named("What the writing says"); imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE }
        p.content.mount(field, FILL)
        val about = app.label("", 14, colors.soft).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; setPadding(0, dp(10), 0, 0) }
        val choices = app.column(); val names = Working(app.doc).let { w -> w.lines.filter { it.strokes.none(s.strokes::contains) }.mapNotNull { it.formula?.key }.filter { it.isNotEmpty() }.toSet() }
        // What was confirmed as a unit in this line stays one while it is read again.
        val units = Working(app.doc).lines.firstOrNull { it.strokes == s.strokes }?.formula?.unitWords.orEmpty()
        var ready: Formula? = null
        val confirm = app.primary("Use this") { ready?.let { confirm(ink, it) } }
        fun check() {
            words = field.text.toString()
            val r = runCatching { Formula.read(words, names, units) }; ready = r.getOrNull(); val f = ready
            about.setTextColor(if (f == null && words.isNotBlank()) colors.warn else colors.soft)
            about.text = when {
                words.isBlank() -> "Folio could not read this. Write what it says."
                f == null -> (r.exceptionOrNull() as? Refused)?.why ?: "Folio cannot read this line."
                else -> buildList {
                    add(if (f.given != null) "${f.name} is ${f.given!!.write()}." else "Folio works out  ${f.plainly()}.")
                    if (f.own.isNotEmpty()) add("${f.own.joinToString(" and ") { "“$it”" }} ${if (f.own.size == 1) "is a unit of your own. It measures" else "are units of your own. They measure"} only ${if (f.own.size == 1) "itself" else "themselves"}.")
                    f.unitWords.firstNotNullOfOrNull { u -> Units.twin(u)?.let { u to it } }?.let { (u, other) -> add("This says $u. $other is another unit.") }
                    (f.term.names() - names - f.key).takeIf { it.isNotEmpty() }?.let { n -> add("It needs a value for ${n.joinToString(" and ") { k -> spelled(f, k) }}.") }
                    if (f.key in names && f.name.isNotEmpty()) add("${f.name} already stands on these pages.")
                    if (besideInk(ink, app.doc.strokes).isNotEmpty()) add("There is more writing on this line that you did not select. It is not counted.")
                }.joinToString("\n")
            }
            confirm.isEnabled = f != null; confirm.alpha = if (f != null) 1f else .4f
        }
        offered.filter { it != words }.take(3).takeIf { it.isNotEmpty() }?.let { more ->
            choices.mount(app.label("Or", 13, colors.soft).apply { setPadding(0, dp(14), 0, 0) })
            for (o in more) choices.mount(left(app.button(o) { field.setText(o); field.setSelection(o.length) }).apply { contentDescription = "It says $o" }, FILL)
        }
        field.doAfterTextChanged { check() }
        p.content.mount(about, FILL); p.gap(12); p.content.mount(confirm, FILL); p.content.mount(choices, FILL)
        p.text("Your writing stays exactly as it is.", 13, colors.soft, top = 12); check()
    }
    private fun spelled(f: Formula, key: String): String {
        fun find(t: Term): String? = when (t) { is Term.Name -> t.name.takeIf { t.key == key }; is Term.Two -> find(t.a) ?: find(t.b); is Term.Minus -> find(t.of); is Term.Power -> find(t.of); is Term.Value -> null }
        return find(f.term) ?: key
    }

    private fun confirm(ink: List<Stroke>, f: Formula) {
        val ids = ink.mapTo(linkedSetOf()) { it.id }; if (p.strokes(ids) != ink) { app.notice("The writing changed. Select it again."); return }
        val next = app.doc.confirmLine(ids, f.text, today()); val first = ink.filter { it.tool != Tool.HIGHLIGHTER }.minBy { it.order }.id
        app.rememberTranscript(next.id, first, f.text, ids); p.focus = null
        changed(next, if (f.given != null) "${f.name} can be used now" else "Folio works this out now", Step.Work(first))
    }

    // ---- What does it come to

    fun open(id: String) { forget(); p.focus = null; p.step = Step.Work(id); p.load() }

    fun all() { forget(); p.focus = null; p.step = Step.Sums; p.load() }

    private fun doubt(l: Line): String? = when {
        l.state == LineState.CHANGED -> "The writing changed after you confirmed it."
        l.state == LineState.UNREAD -> l.why
        lost(l, p.docs, app.doc.localOnly) -> "The passage this was taken from is no longer here."
        else -> origin(l, p.docs, p.view, app.doc.localOnly)?.doubt
    }

    fun drawAll() {
        working = Working(app.doc); val done = working.work(); p.text("Calculations", 22, serif = true); p.gap(6)
        if (working.lines.isEmpty()) { p.text("Nothing here is being worked out. Draw around a line like “Revenue = Price × Quantity” with the lasso and choose Calculate.", 15, colors.soft); return }
        for (l in working.lines) { line(); row(l, done.getValue(l.id)) { p.go(Step.Work(l.id)) } }
    }
    private fun row(l: Line, w: Worked, open: () -> Unit) {
        val said = if (w is Worked.Known) w.amount.said() else "?"; val bad = doubt(l) != null || w is Worked.Open
        p.content.mount(app.row().apply {
            mount(app.label(l.title, 16, colors.ink).apply { trimLine() }, 0, WRAP, 1f); mount(app.label(said, 16, if (bad) colors.warn else colors.ink).apply { setPadding(dp(12), 0, 0, 0) }); minimumHeight = dp(52)
            contentDescription = "${l.title}, $said${if (bad) ", needs another look" else ""}"; clickable(Color.TRANSPARENT, open); accessibilityDelegate = p.asButton
        }, FILL)
    }

    fun drawWork(s: Step.Work) {
        working = Working(app.doc); val l = working[s.id] ?: return p.go(Step.Sums)
        trying = trying.filterKeys { working.named(it)?.formula?.given != null }
        val before = working.work(); val w = before.getValue(l.id)
        if (working.lines.size > 1) p.content.mount(left(app.button("All calculations") { trying = emptyMap(); p.go(Step.Sums) }))
        if (l.name.isNotEmpty()) p.text(l.name, 16, colors.soft, top = 2)
        val answer = app.column(); p.content.mount(answer, FILL); p.gap(6)
        l.formula?.takeIf { it.given == null }?.let { p.text(it.term.plainly(), 18, serif = true) }
        val with = app.label("", 14, colors.soft); p.content.mount(with, FILL)
        if (w is Worked.Open) p.text(w.why, 15, colors.warn, top = 6)
        doubt(l)?.takeIf { it != (w as? Worked.Open)?.why }?.let { p.text(it, 14, colors.warn, top = 6) }
        if (l.state != LineState.READY) p.content.mount(left(app.button("Read it again") { begin(p.strokes(l.strokes)) }))
        source(l)
        // Every given value this line rests on, or the line itself when it only gives one.
        val given = (if (l.formula?.given != null) listOf(l) else (w as? Worked.Known)?.rests.orEmpty().mapNotNull(working::get).ifEmpty { reach(l) }).filter { it.formula?.given != null }
        val others = app.column(); val acts = app.column()
        fun show() {
            val now = working.work(trying); val a = (w as? Worked.Known)?.amount; val b = (now.getValue(l.id) as? Worked.Known)?.amount; val trial = trying.isNotEmpty()
            answer.removeAllViews()
            val big = app.label(if (trial) b?.said() ?: "No result" else a?.said() ?: "?", 28, if (w is Worked.Open || trial && b == null) colors.warn else if (trial) colors.accent else colors.ink, true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; contentDescription = if (trial) "If so, ${l.title} would be ${b?.said() ?: "without a result"}. Now ${a?.said() ?: "open"}" else "${l.title}: ${a?.said() ?: "no result"}" }
            answer.mount(big, FILL)
            if (trial) { answer.mount(app.label("Only tried. ${if (a != null) "Your page says ${a.said()}." else "Your page is as it was."}", 14, colors.soft))
                val stopped = now.getValue(l.id) as? Worked.Open; if (stopped != null) answer.mount(app.label(stopped.why, 14, colors.warn))
                answer.background = android.graphics.drawable.GradientDrawable().apply { setStroke(dp(1), this@SumPanel.colors.accent, dp(5).toFloat(), dp(4).toFloat()); cornerRadius = dp(Corner.CONTROL).toFloat() }; answer.setPadding(dp(12), dp(8), dp(12), dp(10)) }
            else { answer.background = null; answer.setPadding(0, 0, 0, 0) }
            with.text = working.filled(l, now).orEmpty(); with.visibility = if (with.text.isEmpty()) View.GONE else View.VISIBLE
            others.removeAllViews(); acts.removeAllViews()
            val moved = working.lines.filter { it.id != l.id && it.formula?.given == null && now[it.id].let { n -> n is Worked.Known && if (trial) (before[it.id] as? Worked.Known)?.amount?.value != n.amount.value else l.id in n.rests } }
            if (moved.isNotEmpty()) {
                others.mount(app.label(if (trial) "Also changes" else "Rests on this", 13, colors.soft).apply { setPadding(0, dp(22), 0, dp(2)); ViewCompat.setAccessibilityHeading(this, true) })
                for (m in moved) others.mount(app.label("${m.title}   ${(now[m.id] as Worked.Known).amount.said()}", 15, if (trial) colors.accent else colors.ink).apply { setPadding(0, dp(6), 0, dp(6)) })
            }
            if (trial) {
                acts.mount(View(app), 1, dp(16)); acts.mount(app.primary("Put everything back") { trying = emptyMap(); p.draw() }, FILL)
                acts.mount(app.button(if (trying.size == 1) "Write the new value on the page" else "Write the new values on the page") { adopt(l) }, FILL)
            }
            marks(now, before)
        }
        if (given.isNotEmpty() && (l.formula?.given == null || working.resting(l.id).isNotEmpty())) {
            p.section(if (given.size == 1) "Try another value" else "Try other values"); for (g in given) value(g, g !== l) { show() }
        }
        (w as? Worked.Open)?.needs?.forEach { k -> needs(k, l) }
        p.content.mount(others, FILL); p.content.mount(acts, FILL); show()
        p.gap(18); line()
        p.content.mount(left(app.button("How this changed") { trying = emptyMap(); app.saved { p.past(Step.Past(app.doc.id, 0, l.id, Step.Work(l.id))) } }))
        p.content.mount(left(app.button("More for this line…") { app.choices(l.title, listOf("Change how it is read" to { begin(p.strokes(l.strokes)) }, "Stop calculating with this line" to { changed(app.doc.releaseLine(l.id), "Folio no longer uses this line", Step.Sums) })) }))
    }
    /** The given lines under one that has no result yet. */
    private fun reach(l: Line): List<Line> { val out = linkedSetOf<Line>(); fun go(x: Line) { x.formula?.term?.names()?.mapNotNull(working::named)?.forEach { if (out.add(it)) go(it) } }; go(l); return out.toList() }

    private fun source(l: Line) {
        val o = origin(l, p.docs, p.view, app.doc.localOnly) ?: return
        p.text("“${o.excerpt.quote.trim().ifEmpty { "A marked part of the page" }}”", 16, serif = true, top = 12)
        p.content.mount(left(app.button("${citeLabel(o.source)}, p. ${o.excerpt.page + 1}") { p.go(Step.Original(o.source, o.excerpt.page, o.excerpt.rects, Step.Work(l.id))) }).apply { contentDescription = "Open the source, ${text}" })
    }

    private fun value(g: Line, headed: Boolean, show: () -> Unit) {
        val a = g.formula!!.given!!; val key = g.formula!!.key
        line(); val r = app.row().apply { minimumHeight = dp(56) }
        r.mount(app.label(g.name, 16, colors.ink), 0, WRAP, 1f)
        val exact = app.field("", a.with(trying[key] ?: a.number).digits.replace(",", "").replace('−', '-')).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED; gravity = Gravity.END; named("Try another number for ${g.name}${a.unit.let { if (it.isEmpty()) "" else ", in $it" }}") }
        r.mount(exact, dp(112), WRAP); r.mount(app.label(a.unit, 15, colors.soft).apply { setPadding(dp(8), 0, 0, 0); minWidth = dp(44) })
        p.content.mount(r, FILL)
        val bad = doubt(g); if (headed) { origin(g, p.docs, p.view, app.doc.localOnly)?.let { o -> p.content.mount(left(app.button("From ${citeLabel(o.source)}, p. ${o.excerpt.page + 1}") { p.go(Step.Work(g.id)) }).apply { textSize = Scale.CAPTION.toFloat() }) }; if (bad != null) p.text(bad, 13, colors.warn) }
        exact.doAfterTextChanged { t ->
            val n = t.toString().trim().replace('−', '-').toBigDecimalOrNull()?.takeIf { it.precision() < 40 && it.scale() in -30..30 }?.let { Exact.of(it) }
            val next = if (n == null || n == a.number) trying - key else trying + (key to n); if (next != trying) { trying = next; show() }
        }
    }

    /** What a trial does to the lines on this page, said beside them. The ink is never redrawn. */
    private fun marks(now: Map<String, Worked>, before: Map<String, Worked>) {
        val moved = if (trying.isEmpty() || app.textMode) emptyList() else working.lines.filter { it.page == app.page }.mapNotNull { l ->
            val a = now[l.id] as? Worked.Known; val b = before[l.id] as? Worked.Known; if (a?.amount?.value == b?.amount?.value && (a == null) == (b == null)) return@mapNotNull null
            val said = a?.amount?.said() ?: "no result"; val text = if (l.formula?.given != null) "→ $said" else if (a?.amount?.exact == true) "= $said" else said; val at = app.doc.beside(l, text)
            SumMark(l.id, l.page, text, at.x, at.y, a == null, "${l.title} would be $said", true) }
        if (app.sheet.trials.isNotEmpty() || moved.isNotEmpty()) { app.sheet.trials = moved; app.sheet.redraw() }
    }
    val trial get() = trying.isNotEmpty()

    // ---- Giving a name its value

    private fun needs(key: String, l: Line) {
        val name = working.spelled(key); p.section("$name needs a value")
        p.content.mount(app.button("Write a value") { p.go(Step.Give(name, l.id, null)) }.apply { contentDescription = "Write a value for $name" }, FILL); p.content.mount(app.button("Take it from a paper") { p.go(Step.Sources(name, l.id)) }.apply { contentDescription = "Take $name from a paper" }, FILL)
    }

    fun drawGive(s: Step.Give) {
        p.back(s.from?.let { Step.Sources(s.name, s.line) } ?: Step.Work(s.line))
        p.text(s.name, 22, serif = true); p.gap(8)
        s.from?.let { f ->
            // The number stands marked in its passage, so that what is taken can be seen where it stands.
            val words = android.text.SpannableStringBuilder("“${f.quote}”"); amountsIn(f.quote).firstOrNull { it.text == s.start }?.at?.let { at -> words.setSpan(android.text.style.StyleSpan(Typeface.BOLD), at.first + 1, at.last + 2, 0); words.setSpan(android.text.style.BackgroundColorSpan(colors.selected), at.first + 1, at.last + 2, 0) }
            p.text(words, 16, serif = true); p.text(f.place, 13, colors.soft); p.gap(10) }
        val field = app.field("12.50 USD", s.start).apply { named("Value of ${s.name}") }; p.content.mount(field, FILL)
        val about = app.label("", 14, colors.soft).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; setPadding(0, dp(10), 0, dp(12)) }; p.content.mount(about, FILL)
        var ready: Formula? = null; val names = Working(app.doc).names
        val go = app.primary("Write it on the page") { ready?.let { f -> place(s, f) } }
        fun check() { val t = field.text.toString(); val r = runCatching { Formula.read("${s.name} = $t", names).also { if (it.given == null) throw Refused("Write one value here, like 12.50 USD.") } }; ready = r.getOrNull()
            val outside = s.from?.let { f -> ready?.given?.let { against(it, f.quote) } }
            about.setTextColor(if (ready == null && t.isNotBlank() || outside != null) colors.warn else colors.soft); about.text = if (t.isBlank()) "A number and its unit." else outside ?: ready?.let { "${s.name} is ${it.given!!.write()}." } ?: (r.exceptionOrNull() as? Refused)?.why ?: "Folio cannot read this."
            go.isEnabled = ready != null; go.alpha = if (ready != null) 1f else .4f }
        field.doAfterTextChanged { check() }; p.content.mount(go, FILL); p.text("It is set in type under your line, with its source.".takeIf { s.from != null } ?: "It is set in type under your line.", 13, colors.soft, top = 10); check(); if (s.from == null) field.requestFocus()
    }

    private fun place(s: Step.Give, f: Formula) {
        if (writing) return; writing = true
        val from = s.from; if (from == null) { set(s.line, f.text, null); return }
        if (from.excerpt != null) { set(s.line, f.text, "folio://excerpt/${from.excerpt}"); return }
        val visit = p.visit; val paper = from.doc
        app.work({
            val now = requireNotNull(app.store.get(paper.id)); check(!now.deleted && (!now.localOnly || app.doc.localOnly) && now.pdfHash == paper.pdfHash)
            val rects = app.store.blob(now.pdfHash!!).openPaper().use { d -> d.openPage(from.page).use { it.regionOf(from.quote) } }
            val e = Excerpt(sourceId = now.id, hash = now.pdfHash!!, page = from.page, label = (from.page + 1).toString(), rects = rects, quote = from.quote)
            app.store.save(now.copy(excerpts = now.excerpts + e), now); e
        }, { writing = false; app.notice("The paper changed. Look again.") }) { e ->
            app.ownMarks[e.id] = OwnMark(paper.id, e)
            if (visit != p.visit) { writing = false; app.dropMark(e.id) } else set(s.line, f.text, "folio://excerpt/${e.id}", "Written on the page, and marked in ${citeLabel(paper)}") { app.dropMark(e.id) }
        }
    }

    /** One line of type under the line that needs it, confirmed, in one step. */
    private fun set(near: String, text: String, link: String?, said: String = "Written on the page", failed: () -> Unit = {}) {
        fun stop() { writing = false; failed() }
        val page = Working(app.doc)[near]?.page ?: return stop(); val visit = p.visit
        app.withPrint(page, ::stop) { print ->
            val l = Working(app.doc)[near]; if (l == null || visit != p.visit || app.evidence !== p) return@withPrint stop()
            val next = app.doc.write(text, p.strokes(l.strokes).extent(), l.page, link, print)
            if (next == null) { stop(); app.notice("There is no clear space under this line. Make room first.") } else { writing = false; changed(next, said, Step.Work(near)) }
        }
    }
    private fun Doc.write(text: String, near: RectF, page: Int, link: String?, print: Print?): Doc? {
        val wide = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = SET_SIZE }.measureText(text); if (kind != Kind.CANVAS && wide > PAGE_WIDTH - 16f) return null
        val at = clearLine(near, page, wide, print) ?: return null
        val s = setInType(text, at.x, at.y, SET_SIZE, page, (strokes.maxOfOrNull { it.order } ?: 0) + 1, if (print?.dark == true) 0xffebece9.toInt() else 0xff202622.toInt(), null, link)
        return copy(strokes = strokes + s).confirmLine(setOf(s.id), text, today())
    }

    /** The values that were tried, written down. Handwriting stays where it is and is no longer used; type that Folio set is set again. */
    private fun adopt(l: Line) { val pages = trying.keys.mapNotNull { working.named(it)?.page }.distinct(); val visit = p.visit
        // Every value of a paper stands on the page it was written on, and each page is looked at once.
        if (writing || trying.isEmpty()) return; writing = true; val tried = trying; val before = app.doc
        fun look(left: List<Int>, seen: Map<Int, Print?>) {
            if (left.isNotEmpty()) return app.withPrint(left[0], { writing = false }) { look(left.drop(1), seen + (left[0] to it)) }
            writing = false; if (visit == p.visit && app.evidence === p && trying == tried && app.doc == before) adopt(l, seen)
        }
        look(pages, emptyMap())
    }
    private fun adopt(l: Line, prints: Map<Int, Print?>) {
        var next = app.doc; var kept = 0
        for ((key, n) in trying) {
            val w = Working(next); val old = w.named(key) ?: return app.notice("${working.spelled(key)} is written more than once on these pages. Keep one of them first.")
            val amount = old.formula?.given?.with(n) ?: return app.notice("${old.title} can no longer be read."); val ink = next.strokes.filter { it.id in old.strokes }; val one = ink.singleOrNull()?.takeIf { it.typeset() }
            // What is written has to read back as exactly what was tried.
            val text = amount.text()?.let { "${old.name} = $it" }; val others = w.names - key
            if (text == null || runCatching { Formula.read(text, others, old.formula?.unitWords.orEmpty()).given?.same(amount) }.getOrNull() != true) return app.notice("Folio cannot write this value in full. Write it by hand.")
            next = next.releaseLine(old.id)
            // Type that Folio set is set again in its place, if the longer words have room there, and otherwise under it.
            val print = prints[old.page]; val again = one?.let { setInType(text, it.samples[0].x, it.samples[0].y, SET_SIZE, it.page, it.order, it.color, null).copy(dx = it.dx, dy = it.dy, scale = it.scale) }
            val box = again?.bounds(); val room = box != null && (next.kind == Kind.CANVAS || box.right < PAGE_WIDTH) && print?.clear(box) != false && next.strokes.none { it.page == old.page && it.id != one.id && RectF.intersects(it.bounds(), box) }
            if (again != null && room) next = next.copy(strokes = next.strokes.map { if (it.id == one.id) again else it }).confirmLine(setOf(again.id), text, today())
            else { if (one == null) kept++ else next = next.copy(strokes = next.strokes.filterNot { it.id == one.id }); next = next.write(text, ink.extent(), old.page, null, print) ?: return app.notice("There is no clear space under ${old.name}. Make room first.") }
        }
        val at = if (Working(next)[l.id] != null) Step.Work(l.id) else Step.Sums
        changed(next, if (kept > 0) "Written on the page. What you wrote by hand stays, and is no longer used" else "Written on the page", at)
    }

    // ---- A value from a paper

    fun drawSources(s: Step.Sources) {
        p.back(Step.Work(s.line)); p.text("Where does ${s.name} come from?", 22, serif = true); p.gap(6)
        val here = app.doc; val list = app.column(); p.content.mount(list, FILL); val search = s.name
        val marked = p.docs.filter { !it.deleted && it.kind == Kind.PDF && it.project == here.project && (here.localOnly || !it.localOnly) }.flatMap { d -> d.excerpts.filter { it.quote.isNotBlank() && amountsIn(it.quote).isNotEmpty() }.map { e -> From(d, e.page, e.quote.trim(), e.id) } }
        fun fill(found: List<From>, done: Boolean) {
            list.removeAllViews(); val all = (marked + found.filter { f -> marked.none { it.doc.id == f.doc.id && same(it.quote, f.quote) } }); val near = wordsOf(search)
            for (f in all.sortedByDescending { f -> near.count { it in f.quote.lowercase() } }.take(12)) {
                list.mount(View(app).apply { setBackgroundColor(colors.rule) }, FILL, 1); list.mount(app.label("“${f.quote}”", 16, colors.ink, true).apply { setPadding(0, dp(12), 0, dp(2)); maxLines = 5; ellipsize = android.text.TextUtils.TruncateAt.END }, FILL); list.mount(app.label(f.place, 13, colors.soft))
                val chips = app.row(); for (n in amountsIn(f.quote).take(6)) chips.mount(app.button(n.text) { p.go(Step.Give(s.name, s.line, f, n.text)) }.apply { contentDescription = "Use ${n.text} from ${f.place}" })
                list.mount(HorizontalScrollView(app).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, FILL)
            }
            if (all.isEmpty()) list.mount(app.label(if (done) "Nothing in the papers of ${here.project} gives a number for ${s.name}. Highlight the passage in the paper, then look here again." else "Looking through your papers…", 15, colors.soft), FILL)
        }
        fill(emptyList(), false); val visit = p.visit
        app.work({ inquire(search, p.docs, here.localOnly, here.project).found.filter { it.printed && it.page != null && amountsIn(it.quote).isNotEmpty() }.map { From(it.doc, it.page!!, it.quote.trim(), null) } }, { fill(emptyList(), true) }) { if (visit == p.visit && p.step === s) fill(it, true) }
    }
    private fun same(a: String, b: String) = a.filter { !it.isWhitespace() }.equals(b.filter { !it.isWhitespace() }, true)
    private fun wordsOf(name: String) = name.lowercase().split(' ').filter { it.length > 2 }
}

/** A passage a value can be taken from. [excerpt] is null until the person uses it. */
internal class From(val doc: Doc, val page: Int, val quote: String, val excerpt: String?) { val place get() = "${citeLabel(doc)}, p. ${page + 1}" }
