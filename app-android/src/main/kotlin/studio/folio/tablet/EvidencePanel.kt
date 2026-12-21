package studio.folio.tablet

import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.core.widget.doAfterTextChanged
import folio.*
import folio.Rect
import folio.motion.Role
import folio.motion.Springs
import folio.research.*
import java.math.BigDecimal
import java.util.Locale

/** Words shown beside a mark while something is being tried. The mark itself is never redrawn. */
internal class Callout(val box: RectF, val text: String, val lost: Boolean)

/**
 * What a mark or a passage rests on, beside the page: link it, compare it, try it without a source or with
 * another number. Everything here is worked out on this device from the notes; a trial lives only in this
 * object and is gone when the panel closes.
 */
internal class EvidencePanel(private val app: MainActivity) {
    internal sealed class Step {
        class Link(val strokes: Set<String>) : Step()
        class Pick(val source: Doc, var page: Int, val back: Step) : Step()
        class Confirm(val source: Doc, val page: Int, val found: Finding?, val quote: String, val rects: List<Rect>, val passage: String?, val strokes: Set<String>, val back: Step) : Step()
        class Original(val source: Doc, val page: Int, val rects: List<Rect>, val back: Step) : Step()
        object Review : Step()
        object Test : Step()
        /** Two counts of the same people, being checked. */
        class Counts(val source: Doc, val page: Int, val found: PairedProposal?, val quote: String, val rects: List<Rect>, val passage: String?, val strokes: Set<String>, val back: Step) : Step()
        /** What else fits the counts that are in focus. */
        object Fits : Step()
        class Record(val about: Counted, val source: Doc, val page: Int, val found: RowProposal, val rects: List<Rect>) : Step()
        class Practise(val task: Paired, val own: Boolean) : Step()
        object Readings : Step()
        /** A line of writing whose words are being checked before anything is worked out from them. */
        class Say(val strokes: Set<String>) : Step()
        class Work(val id: String) : Step()
        /** Working out something whose answer Folio can show, starting from the numbers of an answer. */
        class Study(val from: List<Exercise>, val memory: List<Pair<String, String>>, val back: Step, /** Made from something that stays on this tablet. */ val private: Boolean = false) : Step()
        /** What someone expects before opening a result, or, in a note that holds one, what became of it. */
        class Expect(val words: String) : Step()
        object Sums : Step()
        class Give(val name: String, val line: String, val from: From?, val start: String = "") : Step()
        class Sources(val name: String, val line: String) : Step()
        /** The story of the sentence at [at], or of a calculated [line]. */
        /** A question on the page, and what was found about it. */
        class Question(val strokes: Set<String>) : Step()
        class Answer(val found: Found, val back: Question) : Step()
        /** Asking about what is selected. */
        class Ask(val about: Subject) : Step()
        class Past(val doc: String, val at: Int, val line: String?, val back: Step?) : Step()
        class Accounts(val passage: String) : Step()
        /** [local] says that it was learned in a private draft, so its note is private too. */
        class Teach(val recipe: Recipe, val local: Boolean) : Step()
    }

    internal val colors get() = app.colors
    internal fun dp(v: Int) = app.dp(v)
    internal var step: Step = Step.Review
    internal var view = Evidence(emptyList())
    internal var docs = emptyList<Doc>()
    internal var focus: String? = null
    private var scenario = Scenario()
    private var subject: Pair<String, Int>? = null
    internal var written = ""
    internal var said: Pair<String, (() -> Unit)?>? = null
    /** Offered once, right after a correction the person made on purpose. */
    internal var teach: Step.Teach? = null
    internal val fit = FitPanel(this, app)
    internal val sums = SumPanel(this, app)
    internal val asking = AskPanel(this, app)
    internal val expecting = Expecting(this, app)
    internal val studying = Studying(this, app)
    internal val lens = Lens(this, app)
    /** Stays at the foot of the panel while the rest scrolls. Empty for most steps. */
    internal val foot = app.column().apply { visibility = View.GONE }
    internal val host get() = app
    internal var tale: Pair<Step.Past, Story?>? = null
    private var turn = 0
    /** The page this was last read beside. Another one may be private, or hold other marks. */
    private var beside = ""
    /** Whether that note was private when the panel read for it. */
    private var alone = false
    /** Goes up when the panel moves to another note, so that a page still being read for the last one is dropped. */
    internal var visit = 0; private set
    internal val content = app.column().apply { setPadding(dp(20), dp(4), dp(20), dp(24)) }
    private val scroll = object : ScrollView(app) { override fun requestChildFocus(child: View?, focused: View?) { if (focused is EditText) super.requestChildFocus(child, focused) } }
        .apply { addView(content); isVerticalScrollBarEnabled = false; isFillViewport = true; clipToPadding = false; setOnScrollChangeListener { _, _, _, _, _ -> follows() }
            @Suppress("ClickableViewAccessibility") setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE && following) stopRolling(); false } }
    private val heading = app.label("Evidence", 14, app.colors.soft).apply { ViewCompat.setAccessibilityHeading(this, true) }
    init { content.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) content.post { follows() } } }
    private val root: LinearLayout = app.column().apply {
        accessibilityPaneTitle = "Evidence"
        isClickable = true
    }

    /** Lies down over the edge of the page, beside it or from below. [now] when only the screen around it was made again. */
    fun attach(now: Boolean) {
        root.removeAllViews()
        root.setBackgroundColor(colors.surface)
        heading.setTextColor(colors.soft)
        val top = app.row()
        (heading.parent as? ViewGroup)?.removeView(heading)
        top.mount(heading.apply { setPadding(dp(20), 0, 0, 0) }, 0, dp(52), 1f)
        top.mount(app.icon(Icon.CLOSE) { close() }.apply { contentDescription = "Close evidence" })
        root.mount(top, FILL)
        root.mount(scroll.also { (it.parent as? ViewGroup)?.removeView(it) }, FILL, 0, 1f)
        root.mount(foot.also { (it.parent as? ViewGroup)?.removeView(it); it.setPadding(dp(16), dp(8), dp(16), dp(12)) }, FILL)
        val leaf = app.leaf; leaf.head = top; leaf.show(app.panelStage, root, scroll, foot, now)
        // A handle shows that it can be pulled. It can be pressed as well.
        if (!leaf.beside) root.addView(View(app).apply { contentDescription = "Height of this sheet"; ViewCompat.setStateDescription(this, if (leaf.stretched) "Tall" else "Half"); clickable { leaf.stretch() }; leaf.grip = this
            background = android.graphics.drawable.InsetDrawable(app.round(colors.faint, 2), dp(8), dp(8), dp(8), dp(36)) }, 0, LinearLayout.LayoutParams(dp(80), dp(48)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = -dp(24) })
        if (beside.isNotEmpty() && (beside != app.doc.id || alone != app.doc.localOnly)) follow() else draw()
    }

    /** The ink this is about, which must stay in sight. */
    fun about(): RectF? { val ids = when (val s = step) { is Step.Link -> s.strokes; is Step.Say -> s.strokes; is Step.Question -> s.strokes; is Step.Ask -> s.about.ink.mapTo(hashSetOf()) { it.id }; else -> return null }
        return app.doc.strokes.filter { it.page == app.page && it.id in ids }.takeIf { it.isNotEmpty() }?.extent()?.let(::RectF) }

    /** Another note is open, or this one is no longer private. Nothing read for the last one may stay on screen or in hand: it may have been private. */
    fun follow() {
        if (beside.isEmpty() || beside == app.doc.id && alone == app.doc.localOnly) return
        beside = app.doc.id; alone = app.doc.localOnly; visit++; turn++; lens.forget(); docs = emptyList(); view = Evidence(docs); step = Step.Review; scenario = Scenario(); subject = null; written = ""; said = null; teach = null; tale = null; fit.forget(); sums.forget(); asking.forget()
        draw(); load()
    }

    fun close() {
        lens.forget()
        app.evidence = null
        app.sheet.callouts = emptyList(); app.sheet.trials = emptyList()
        app.shelf?.visibility = if (app.markupOn) View.VISIBLE else View.INVISIBLE
        scenario = Scenario()
        app.leaf.leave()
    }

    /** One step back, the way the panel's own Back goes, or out of the panel. */
    fun back(): Boolean {
        when (val s = step) {
            is Step.Pick -> go(s.back); is Step.Confirm -> go(s.back); is Step.Original -> go(s.back); is Step.Counts -> go(s.back)
            is Step.Give -> go(s.from?.let { Step.Sources(s.name, s.line) } ?: Step.Work(s.line)); is Step.Sources -> go(Step.Work(s.line))
            is Step.Past -> s.back?.let(::go) ?: close()
            is Step.Answer -> go(s.back)
            is Step.Study -> { step = s.back; draw() }
            is Step.Ask -> if (!lens.back()) close()
            else -> close()
        }
        return true
    }

    /** How much of the bottom of the page this lies over. */
    val covers get() = app.leaf.overBottom

    fun link(strokes: List<Stroke>) {
        step = Step.Link(strokes.mapTo(hashSetOf()) { it.id })
        written = strokes.map { it.transcript }.filter { it.isNotBlank() }.joinToString(" ")
        load()
        if (written.isBlank()) app.work({ Handwriting.suggest(strokes).takeIf { it.uncertain == 0 }?.text.orEmpty() }) { if (written.isBlank() && step is Step.Link) { written = it; draw() } }
    }

    fun inspect(passage: String) { focus = passage; step = Step.Review; load() }

    /** Reads the notes again. A trial survives only while the values it was made from are the same. */
    fun load(then: () -> Unit = {}) {
        val mine = ++turn
        val here = app.doc
        beside = here.id; alone = here.localOnly
        app.work({ app.store.list() }) { all ->
            if (mine != turn) return@work
            val before = focus?.let { view[it] }
            // What is private is not here at all beside a note that is not, so nothing drawn or kept from here can hold it.
            docs = all.map { if (it.id == here.id) app.doc else it }.filter { app.doc.localOnly || !it.localOnly }
            view = Evidence(docs, forPrivate = app.doc.localOnly)
            if (before != null && view[before.id] != before) { scenario = Scenario(); if (step is Step.Test) step = Step.Review }
            then(); draw()
        }
    }

    // ---- Drawing ----

    internal fun draw() {
        // A note that holds an expectation opens on it.
        if (step === Step.Review && app.doc.prediction() != null) step = Step.Expect("")
        content.removeAllViews()
        said?.let { (words, undo) ->
            val line = app.row().apply { background = app.round(colors.desk, 12); setPadding(dp(12), 0, dp(4), 0) }
            line.mount(app.label(words, 14, colors.ink).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; setPadding(0, dp(10), 0, dp(10)) }, 0, WRAP, 1f)
            teach?.let { t -> line.mount(app.button("Use this check again") { teach = null; go(t) }) }
            if (undo != null) line.mount(app.button("Undo") { said = null; undo() }.apply { contentDescription = "Undo this change" })
            content.mount(line, FILL); gap(12)
        }
        when (val s = step) {
            is Step.Link -> { heading.text = "Link to a source"; drawLink(s) }
            is Step.Pick -> { heading.text = s.source.title; drawPick(s) }
            is Step.Confirm -> { heading.text = "Check the values"; drawConfirm(s) }
            is Step.Original -> { heading.text = citeLabel(s.source) + ", p. ${s.page + 1}"; drawOriginal(s) }
            Step.Review -> { heading.text = "Evidence"; drawReview() }
            Step.Test -> { heading.text = "What if"; drawTest() }
            is Step.Counts -> { heading.text = "Check the counts"; fit.counts(s) }
            Step.Fits -> { heading.text = "What else fits"; fit.fits() }
            is Step.Record -> { heading.text = "Check the record"; fit.record(s) }
            is Step.Practise -> { heading.text = "Work it out"; fit.practise(s) }
            Step.Readings -> { heading.text = "What else fits"; fit.readings() }
            is Step.Accounts -> { heading.text = "Other explanations"; fit.accounts(s) }
            is Step.Teach -> { heading.text = "Use this check again"; fit.teach(s) }
            is Step.Say -> { heading.text = "Calculation"; sums.drawSay(s) }
            is Step.Work -> { heading.text = "Calculation"; sums.drawWork(s) }
            Step.Sums -> { heading.text = "Calculation"; sums.drawAll() }
            is Step.Give -> { heading.text = "Calculation"; sums.drawGive(s) }
            is Step.Sources -> { heading.text = "Calculation"; sums.drawSources(s) }
            is Step.Question -> { heading.text = "Explore"; asking.drawQuestion(s) }
            is Step.Answer -> { heading.text = "Explore"; asking.drawFinding(s) }
            is Step.Past -> { heading.text = "How this changed"; drawPast(s) }
            is Step.Study -> { heading.text = "Practise"; studying.draw(s) }
            is Step.Expect -> { heading.text = "What I expect"; expecting.draw(s) }
            is Step.Ask -> { heading.text = "Ask"; lens.draw(); lens.settled() }
        }
        if (step !is Step.Ask) { foot.removeAllViews(); foot.visibility = View.GONE }
        // Something else may be asked about now. The same again changes nothing.
        if (app.leaf.open && app.evidence === this && !app.textMode) app.sheet.under(app.leaf.overRight, app.leaf.overBottom, about())
        mark()
    }

    internal fun scrollTo(y: Int) = scroll.scrollTo(0, y)
    internal val scrolled get() = scroll.scrollY
    /** Says what was done, with the way back beside it. */
    internal fun tell(words: String, undo: (() -> Unit)? = null) { said = words to undo; draw() }
    internal fun gap(v: Int) = content.mount(View(app), 1, dp(v))
    internal fun text(value: CharSequence, size: Int = 15, shade: Int = colors.ink, serif: Boolean = false, top: Int = 0) =
        app.label("", size, shade, serif).apply { text = value; setPadding(0, dp(top), 0, dp(2)) }.also { content.mount(it, FILL) }
    internal fun section(value: String) = text(value, 13, colors.soft, top = 22).apply { ViewCompat.setAccessibilityHeading(this, true) }
    /** Every step keeps its place, so that a source one has looked at leads back to the very line one came from. */
    private val places = java.util.WeakHashMap<Step, Int>()
    internal fun go(next: Step) {
        said = null; teach = null; val at = places.remove(next); if (next !== step) places[step] = scroll.scrollY; step = next; stopRolling(); draw()
        if (at == null) scroll.scrollTo(0, 0) else scroll.doOnPreDraw { scroll.scrollTo(0, at) }
        // Deeper comes in from the far side, the way back from the near side, over a few points only.
        Motion.arrive(content, dx = dp(if (at == null) 14 else -14).toFloat())
    }
    /** Shown while an answer comes in and there is more of it below what is being read. It never takes anyone there by itself. */
    internal var newest: View? = null
    private val roll = Springs(1, Role.WORKSPACE); private var following = false
    private val roller = Motion.Mover { s -> roll.aim(end().toDouble()); roll.step(s); val more = !roll.settled(.6); if (!more) roll.finish(); scroll.scrollTo(0, roll.at[0].toInt()); more }
    private fun end() = (content.height + scroll.paddingBottom + scroll.paddingTop - scroll.height).coerceAtLeast(0)
    private fun stopRolling() { following = false; Motion.stop(roller) }
    internal fun toEnd() { following = true; roll.jump(scroll.scrollY.toDouble()); roll.aim(end().toDouble()); if (Motion.still) scroll.scrollTo(0, end()) else Motion.run(roller) }
    /** Only its visibility changes. The place for it is always there, so nothing beside it moves. */
    internal fun follows() { val v = newest ?: return; if (following && end() > scroll.scrollY + dp(2)) { toEnd(); return }; val on = !following && end() - scroll.scrollY > dp(40) && v.isAttachedToWindow; if (on != (v.visibility == View.VISIBLE)) { v.visibility = if (on) View.VISIBLE else View.INVISIBLE; if (on) Motion.arrive(v) } }
    internal fun back(to: Step) = content.mount(app.button("Back") { go(to) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(12), 0) })
    internal fun strokes(ids: Set<String>) = app.doc.strokes.filter { it.id in ids }

    /** The person's own writing, as they wrote it. */
    internal fun ink(strokes: List<Stroke>, height: Int = 52): View? {
        if (strokes.isEmpty()) return null
        val bitmap = strokes.raster()
        return ImageView(app).apply {
            setImageBitmap(bitmap); scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true; maxHeight = dp(height)
            if (app.settings.night) { background = app.round(0xffebece9.toInt(), 8); clipToOutline = true }
            else setColorFilter(colors.surface, PorterDuff.Mode.MULTIPLY)
            contentDescription = "Your handwriting" + strokes.firstOrNull { it.transcript.isNotBlank() }?.let { ": ${it.transcript}" }.orEmpty()
        }
    }

    // ---- Linking ----

    private fun drawLink(s: Step.Link) {
        val items = strokes(s.strokes)
        if (items.isEmpty()) { text("This handwriting is no longer on the page.", shade = colors.soft); return }
        ink(items)?.let { content.mount(it, WRAP, WRAP) }
        val words = app.field("What it says", written)
        gap(8); content.mount(words, FILL)
        val list = app.column()
        fun offers() {
            list.removeAllViews()
            val leads = view.candidates(app.doc.project, written)
            val known = view.all.filter { it.source.project == app.doc.project && view.replacement(it) == null }
            if (known.isNotEmpty()) {
                list.mount(app.label("Already confirmed", 13, colors.soft).apply { setPadding(0, dp(18), 0, dp(2)) }, FILL)
                for (e in known.sortedByDescending { matches(it.finding, written) }.take(4)) list.mount(offer(e.finding, e.place, written) { attachInk(s.strokes, e.id) }, FILL)
            }
            val counts = fit.offers(list, s)
            if (leads.isNotEmpty() || !counts) list.mount(app.label(if (leads.isEmpty()) "No compared values found in this project’s papers" else "Found in your papers", 13, colors.soft).apply { setPadding(0, dp(18), 0, dp(2)) }, FILL)
            for (l in leads.take(5)) list.mount(offer(l.proposal.finding, "${citeLabel(l.source)}, p. ${l.page + 1}", written) { confirm(l, s.strokes, s) }, FILL)
            val papers = docs.filter { it.kind == Kind.PDF && !it.deleted && it.project == app.doc.project && (!it.localOnly || app.doc.localOnly) }
            if (papers.isNotEmpty()) list.mount(app.button("Choose a passage yourself") {
                if (papers.size == 1) go(Step.Pick(papers[0], 0, s))
                else app.choices("Which paper?", papers.map { p -> p.title to { go(Step.Pick(p, 0, s)) } })
            }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) }, FILL)
        }
        words.doAfterTextChanged { written = it.toString(); offers() }
        content.mount(list, FILL)
        offers()
    }

    private fun matches(f: Finding, words: String): Boolean {
        val gap = (f.gap as? Outcome.Value)?.amount?.abs() ?: return false
        return Regex("""\d+(?:\.\d+)?""").findAll(words).any { BigDecimal(it.value).compareTo(gap) == 0 } || Window.of(words)?.same(f.window) == true
    }

    private fun offer(f: Finding, place: String, words: String, pick: () -> Unit): View {
        val box = app.column().apply { setPadding(dp(14), dp(10), dp(14), dp(12)) }
        val head = "${f.first.title}  ·  ${f.second.title}"
        box.mount(app.label(head, 19, colors.ink, true))
        box.mount(app.label("${f.first.label.ifBlank { "First" }}, ${f.second.label.ifBlank { "second" }}", 14, colors.ink))
        box.mount(app.label(listOfNotNull(f.window?.words, place).joinToString("  ·  "), 13, colors.soft))
        if (matches(f, words)) box.mount(app.label(if (Window.of(words)?.same(f.window) == true) "Measured at the time you ask about" else "The difference is ${f.gap.text}", 13, colors.accent).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        box.clickable(colors.desk, pick)
        box.background = app.round(colors.desk, 14)
        box.contentDescription = "$head, ${f.first.label} and ${f.second.label}, ${f.window?.words.orEmpty()}, $place. Check this passage"
        box.accessibilityDelegate = asButton
        return FrameLayout(app).apply { setPadding(0, dp(4), 0, dp(4)); addView(box, FrameLayout.LayoutParams(FILL, WRAP)) }
    }

    internal val asButton = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info); info.className = Button::class.java.name }
    }

    private fun confirm(l: Lead, ink: Set<String>, back: Step) {
        val old = l.passage
        if (old != null && old.rects.isNotEmpty()) { go(Step.Confirm(l.source, l.page, l.proposal.finding, l.proposal.quote, old.rects, old.id, ink, back)); return }
        val hash = l.source.pdfHash ?: return
        app.work({ app.store.blob(hash).openPaper().use { pdf -> pdf.openPage(l.page).use { it.regionOf(l.proposal.quote) } } }) { rects ->
            go(Step.Confirm(l.source, l.page, l.proposal.finding, l.proposal.quote, rects, old?.id, ink, back))
        }
    }

    private fun drawPick(s: Step.Pick) {
        text("Draw a box around the numbers.", shade = colors.soft)
        val bar = app.row()
        bar.mount(app.icon(Icon.PREV) { if (s.page > 0) { s.page--; draw() } }.apply { isEnabled = s.page > 0; alpha = if (isEnabled) 1f else .35f })
        bar.mount(app.label("${s.page + 1} / ${s.source.pages}", 14, colors.soft).apply { gravity = Gravity.CENTER }, 0, WRAP, 1f)
        bar.mount(app.icon(Icon.NEXT) { if (s.page < s.source.pages - 1) { s.page++; draw() } }.apply { isEnabled = s.page < s.source.pages - 1; alpha = if (isEnabled) 1f else .35f })
        content.mount(bar, FILL)
        val at = s.page
        page(s.source, at, emptyList()) { region ->
            app.work({ app.store.blob(s.source.pdfHash!!).openPaper().use { pdf -> pdf.openPage(at).use { it.boxed(s.source, region) } } }) { e ->
                if (step !== s) return@work
                if (s.back is Step.Fits) { fit.picked(s.source, at, e); return@work }
                val link = s.back as? Step.Link
                val pair = pairedCounts(e.quote).firstOrNull(); val percent = proposals(e.quote).firstOrNull()?.finding
                if (percent == null) fit.chosen(s.source, at, pair, e, link?.strokes.orEmpty(), s) else go(Step.Confirm(s.source, at, percent, e.quote, e.rects, null, link?.strokes.orEmpty(), s))
            }
        }
        back(s.back)
    }

    /** A whole page at the panel's width, with places marked on it. Drawing a box on it picks a region. */
    private fun page(source: Doc, at: Int, marks: List<Rect>, pick: ((Rect) -> Unit)? = null) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var bitmap: Bitmap? = null
        var from: PointF? = null; var to: PointF? = null
        val sheet = object : View(app) {
            override fun onMeasure(w: Int, h: Int) { val width = MeasureSpec.getSize(w); setMeasuredDimension(width, bitmap?.let { width * it.height / it.width } ?: (width * 4 / 3)) }
            override fun onDraw(c: Canvas) {
                val b = bitmap ?: return c.drawColor(Color.WHITE)
                c.drawBitmap(b, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), paint)
                // The paper is always shown light, so the mark is the light one too.
                paint.color = (folio.design.Token.ACTION.of(false) and 0xffffff) or 0x2e000000
                for (r in marks) c.drawRect(r.left * width, r.top * height, r.right * width, r.bottom * height, paint)
                val a = from; val z = to
                if (a != null && z != null) c.drawRect(minOf(a.x, z.x), minOf(a.y, z.y), maxOf(a.x, z.x), maxOf(a.y, z.y), paint)
            }
            @android.annotation.SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(e: MotionEvent): Boolean {
                if (pick == null) return super.onTouchEvent(e)
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { parent.requestDisallowInterceptTouchEvent(true); from = PointF(e.x, e.y); to = from }
                    MotionEvent.ACTION_MOVE -> to = PointF(e.x, e.y)
                    MotionEvent.ACTION_CANCEL -> { from = null; to = null }
                    MotionEvent.ACTION_UP -> {
                        val a = from
                        if (a != null && kotlin.math.abs(e.x - a.x) > dp(12) && kotlin.math.abs(e.y - a.y) > dp(6)) {
                            fun x(v: Float) = (v / width).coerceIn(0f, 1f)
                            fun y(v: Float) = (v / height).coerceIn(0f, 1f)
                            pick(Rect(x(minOf(a.x, e.x)), y(minOf(a.y, e.y)), x(maxOf(a.x, e.x)), y(maxOf(a.y, e.y))))
                        } else { from = null; to = null }
                    }
                }
                invalidate(); return true
            }
        }
        sheet.contentDescription = "Page ${at + 1} of ${source.title}" + if (pick != null) ". Draw a box around the numbers" else ""
        sheet.background = app.round(Color.WHITE, 2, colors.rule)
        content.mount(sheet, FILL)
        val hash = source.pdfHash ?: return
        app.work({ app.store.blob(hash).openPaper().use { pdf -> pdf.openPage(at).use { it.selectedImage(listOf(Rect(0f, 0f, 1f, 1f))) } } }) { bitmap = it; sheet.requestLayout(); sheet.invalidate() }
    }

    private fun drawOriginal(s: Step.Original) {
        page(s.source, s.page, s.rects)
        gap(6)
        val line = app.row()
        line.mount(app.button("Back") { go(s.back) })
        line.mount(app.button("Open the paper") {
            val passage = s.source.excerpts.firstOrNull { it.page == s.page && it.rects == s.rects }
            if (passage != null) app.openCited(s.source, passage) else app.open(s.source, s.page)
        })
        content.mount(line, FILL)
    }

    /** The exact part of the paper, large enough to read. */
    internal fun crop(source: Doc, at: Int, rects: List<Rect>, from: Step) {
        val hash = source.pdfHash ?: return
        val image = ImageView(app).apply { adjustViewBounds = true; background = app.round(Color.WHITE, 8, colors.rule); clipToOutline = true; minimumHeight = dp(64)
            setPadding(dp(1), dp(1), dp(1), dp(1)); contentDescription = "The passage in ${source.title}, page ${at + 1}. Show the whole page"; accessibilityDelegate = asButton
            setOnClickListener { go(Step.Original(source, at, rects, from)) } }
        content.mount(image, FILL)
        if (rects.isEmpty()) { image.visibility = View.GONE; text("Folio could not place these words on the page. Check them in the paper.", 13, colors.warn); return }
        val box = Rect((rects.minOf { it.left } - .02f).coerceAtLeast(0f), (rects.minOf { it.top } - .012f).coerceAtLeast(0f), (rects.maxOf { it.right } + .02f).coerceAtMost(1f), (rects.maxOf { it.bottom } + .012f).coerceAtMost(1f))
        app.work({ app.store.blob(hash).openPaper().use { pdf -> pdf.openPage(at).use { it.selectedImage(listOf(box)) } } }) { image.setImageBitmap(it) }
    }

    private fun drawConfirm(s: Step.Confirm) {
        crop(s.source, s.page, s.rects, s)
        text("${citeLabel(s.source)}, p. ${s.page + 1}", 13, colors.soft, top = 6)
        class Fields(val name: EditText, val value: EditText)
        fun reading(hint: String, r: Reading?): Fields {
            val line = app.row()
            val name = app.field(hint, r?.label.orEmpty()); val value = app.field("0", r?.let { plain(it.value) }.orEmpty())
            value.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            value.contentDescription = "$hint value, percent"; value.gravity = Gravity.END
            line.mount(name, 0, WRAP, 1f); line.mount(View(app), dp(8), 1); line.mount(value, dp(84), WRAP)
            line.mount(app.label("%", 16, colors.soft).apply { setPadding(dp(8), 0, 0, 0) })
            gap(8); content.mount(line, FILL)
            return Fields(name, value)
        }
        val a = reading("First group", s.found?.first); val b = reading("Second group", s.found?.second)
        gap(8); val time = app.field("Measured after", s.found?.window?.words.orEmpty()); content.mount(time, FILL)
        gap(8); val who = app.field("Who was studied", s.found?.sample.orEmpty()); content.mount(who, FILL)
        val sum = text("", 17, colors.ink, true, top = 14); val note = text("", 13, colors.soft)
        val go = app.primary(if (s.strokes.isEmpty()) "Add to the comparison" else "Link") {}
        fun current(): Finding? {
            val x = a.value.text.toString().toBigDecimalOrNull(); val y = b.value.text.toString().toBigDecimalOrNull()
            if (x == null || y == null || a.name.text.isBlank() || b.name.text.isBlank()) return null
            return Finding(Reading(a.name.text.toString().trim(), x, "%"), Reading(b.name.text.toString().trim(), y, "%"), Window.measured(time.text.toString()), who.text.toString().trim())
        }
        fun update() {
            val f = current()
            go.isEnabled = f != null; go.alpha = if (f == null) .45f else 1f
            sum.text = f?.let { "Difference: ${it.gap.text}" } ?: "Name both values to compare them"
            val number = Regex("""\d+(?:\.\d+)?""").find(written)?.value?.takeIf { s.strokes.isNotEmpty() && Rule.of(written) == null && Window.of(written) == null }?.toBigDecimalOrNull()
            note.text = listOfNotNull(
                f?.let { relative(it.first, it.second) as? Outcome.Value }?.let { "As a relative change, about ${plain(it.amount)}%." },
                if (time.text.isNotBlank() && Window.measured(time.text.toString()) == null) "Folio could not read this time." else null,
                number?.takeIf { n -> f != null && listOf((f.gap as? Outcome.Value)?.amount?.abs(), f.first.value, f.second.value).none { it != null && it.compareTo(n) == 0 } }?.let { "Your note says ${plain(it)}, which is none of these." }
            ).joinToString(" ")
        }
        for (f in listOf(a.name, a.value, b.name, b.value, time, who)) f.doAfterTextChanged { update() }
        update()
        go.setOnClickListener { current()?.let { save(s, it) } }
        gap(14); content.mount(go, FILL); back(s.back)
    }

    /** Values are kept on the passage in the paper; the mark keeps only a link to it. */
    private fun save(s: Step.Confirm, finding: Finding) {
        val hash = s.source.pdfHash ?: return
        fun passage(paper: Doc): Pair<Doc, String> {
            check(paper.pdfHash == hash && !paper.deleted)
            val old = paper.excerpts.firstOrNull { it.id == s.passage }
            val next = old?.with(finding.copy(repeats = old.finding()?.repeats, replaces = old.finding()?.replaces))?.let { if (it.claim.isBlank()) it.copy(claim = finding.topic) else it }
                ?: Excerpt(sourceId = paper.id, hash = hash, page = s.page, label = (s.page + 1).toString(), rects = s.rects, quote = s.quote, claim = finding.topic).with(finding, "")
            return paper.copy(excerpts = if (old == null) paper.excerpts + next else paper.excerpts.map { if (it.id == old.id) next else it }) to next.id
        }
        fun then(id: String) { if (s.strokes.isEmpty()) { focus = focus ?: id; step = Step.Review; load() } else attachInk(s.strokes, id) }
        if (s.source.id == app.doc.id) { val (next, id) = passage(app.doc); app.edit(next); then(id); return }
        app.work({ val base = requireNotNull(app.store.get(s.source.id)); val (next, id) = passage(base); app.store.save(next, base); id },
            { app.notice("This paper changed. Try again.") }) { then(it) }
    }

    internal fun attachInk(ids: Set<String>, passage: String) {
        val items = strokes(ids)
        if (items.isEmpty()) { app.notice("This handwriting is no longer on the page."); return }
        val mark = items.mapNotNull { it.group }.distinct().singleOrNull()?.takeIf { g -> items.all { it.group == g } && app.doc.strokes.none { it.group == g && it.id !in ids } } ?: uid()
        val first = items.minBy { it.order }.id
        app.edit(app.doc.copy(strokes = app.doc.strokes.map { if (it.id !in ids) it else it.copy(link = "folio://excerpt/$passage", group = mark,
            transcript = if (written.isBlank()) it.transcript else if (it.id == first) written.trim() else "") }))
        app.clearSelection()
        focus = passage; step = Step.Review
        load()
    }

    // ---- Reading what is linked ----

    private fun now() = focus?.let { view[it] }?.let(view::current)?.let { e -> view.thread(e).firstOrNull { it.id == e.id } ?: e }

    private fun drawReview() {
        val e = now()
        if (e == null && focus?.let { fit.review(it) } == true) return
        if (e == null) { text(if (docs.isEmpty()) "Reading your notes…" else "Nothing is linked here yet. Draw around some handwriting with the lasso, then choose Link.", shade = colors.soft); return }
        val thread = view.thread(e)
        title(e.finding)
        val marks = view.marks.filter { m -> m.doc.id == app.doc.id && thread.any { it.id == view.current(m.target).id } }
        marks.firstOrNull { it.kind == MarkKind.QUESTION }?.let { q -> ink(q.strokes, 40)?.let { gap(10); content.mount(it, WRAP, WRAP) } }
        corrections(thread)
        val lead = view.candidates(e.source.project, marks.firstOrNull { it.kind == MarkKind.QUESTION }?.text.orEmpty(), e.finding).firstOrNull()
        gap(12)
        table(thread.map { Column(it.finding, it.place, it.finding.gap, false) { go(Step.Original(it.source, it.excerpt.page, it.excerpt.rects, Step.Review)) } } +
            listOfNotNull(lead?.let { l -> Column(l.proposal.finding, "${citeLabel(l.source)}, p. ${l.page + 1}", l.proposal.finding.gap, true) { confirm(l, emptySet(), Step.Review) } }))
        if (lead != null) {
            text("Folio found this in ${lead.source.title}. It is not part of your comparison until you add it.", 13, colors.soft, top = 10)
            gap(6); quote(lead)
            gap(8)
            content.mount(app.primary("Check and add") { confirm(lead, emptySet(), Step.Review) }, FILL)
        }
        for (m in marks.filter(view::outdated)) {
            section("Written from the earlier edition")
            ink(m.strokes, 34)?.let { content.mount(it, WRAP, WRAP) }
            text("This rests on ${m.target.place}. The edition you accepted gives ${view.told(view.current(m.target)).gap.text}. Your ink stays as you wrote it.", 14, colors.ink)
        }
        rules(e, marks)
        drafts(thread)
        fit.checks()
        if (thread.isNotEmpty()) {
            gap(22)
            if (!app.doc.localOnly && thread.none { it.source.localOnly }) content.mount(app.button("Ask Folio about this") {
                val s = view.statements.firstOrNull { s -> s.cites.any { c -> view.current(c).finding.key == e.finding.key } && !s.doc.localOnly }
                val packet = folio.assistant.Packet.of("", thread, s)
                lateinit var job: AiJob
                job = AiJob("Challenge this idea", folio.assistant.Packet.questions[0].second, packet.text, (thread.map { it.source } + listOfNotNull(s?.doc)).distinctBy { it.id },
                    hint = "Each paragraph of the answer is checked against these excerpts.", questions = folio.assistant.Packet.questions) { box, words -> checkReply(box, packet, words, "Challenge this idea", doc) { job.close() } }
                app.runAi(job)
            }, FILL)
            content.mount((if (lead == null) app.primary("Test this idea") { test(e) } else app.button("Test this idea") { test(e) }), FILL)
        }
    }

    /** A newer edition that says something else. Only the chosen words change, and all of it is one step back. */
    private fun corrections(thread: List<Evidenced>) {
        for (c in waiting(docs, view).filter { c -> thread.any { it.id == c.old.id } }) {
            section("Newer edition")
            text("${citeLabel(c.paper)} changes a number you used", 19, colors.ink, true)
            fun side(name: String, source: Doc, page: Int, rects: List<Rect>) { text("$name  ·  ${citeLabel(source)}, p. ${page + 1}", 13, colors.soft, top = 10); gap(4); crop(source, page, rects, Step.Review) }
            side("Before", c.old.source, c.old.excerpt.page, c.old.excerpt.rects)
            val place = app.column(); content.mount(place, FILL)
            val buttons = app.column()
            fun change(a: Outcome, b: Outcome) = SpannableStringBuilder("${a.text}  ${b.text}").apply { setSpan(android.text.style.StrikethroughSpan(), 0, a.text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); setSpan(android.text.style.ForegroundColorSpan(colors.soft), 0, a.text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            app.work({ app.store.blob(requireNotNull(c.paper.pdfHash)).openPaper().use { pdf -> pdf.openPage(c.page).use { it.regionOf(c.proposal.quote) } } }) { rects ->
                // Drawn in its own place, so a late answer never moves what is below it.
                val keep = (0 until content.childCount).map { content.getChildAt(it) }
                side("Now", c.paper, c.page, rects)
                (content.childCount - 1 downTo keep.size).map { i -> content.getChildAt(i).also { content.removeViewAt(i) } }.asReversed().forEach { place.addView(it) }
                buttons.mount(app.primary("Accept the change") { take(c, c.touches, rects) }, FILL)
                buttons.mount(app.button("Keep my words") { take(c, emptyList(), rects) }, FILL)
            }
            text(change(c.told.first.gap, c.told.second.gap), 17, colors.ink, true, top = 10)
            for (s in c.touches) {
                val words = SpannableStringBuilder(s.text)
                for (edit in c.edits(s).sortedByDescending { it.start }) {
                    words.insert(edit.end - s.start, " " + edit.after)
                    words.setSpan(android.text.style.StrikethroughSpan(), edit.start - s.start, edit.end - s.start, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    words.setSpan(android.text.style.ForegroundColorSpan(colors.soft), edit.start - s.start, edit.end - s.start, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    words.setSpan(android.text.style.ForegroundColorSpan(colors.accent), edit.end - s.start, edit.end - s.start + 1 + edit.after.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                for (l in Regex("""\[([^\]\n]*)]\(folio://[^)\s]+\)""").findAll(words.toString()).toList().asReversed()) words.replace(l.range.first, l.range.last + 1, "(${l.groupValues[1]})")
                text("In “${s.doc.title}”", 13, colors.soft, top = 10); text(words, 16, colors.ink, true)
                val left = s.open.filter { f -> c.edits(s).none { it.start == f.start } }
                if (left.isNotEmpty()) text("Still yours to decide: " + left.joinToString { "“${it.phrase}”" }, 13, colors.soft)
            }
            gap(8); content.mount(buttons, FILL)
        }
    }

    private fun take(c: Correction, chosen: List<Statement>, rects: List<Rect>) = app.saved {
        app.work({
            val written = accept(c, chosen, app.store.list(), rects)
            app.store.save(written); written
        }, { app.notice(if (it is Outdated || it is IllegalStateException) it.message ?: "Look at it again." else "Could not save this."); load() }) { written ->
            said = (if (chosen.isEmpty()) "Noted. Your words stay." else "Changed in ${chosen.map { it.doc.title }.distinct().joinToString { "“$it”" }}") to {
                app.saved { app.work({ app.store.save(written.map { (after, before) -> before to after }) }, { app.notice("This was edited since. Earlier versions are in History."); load() }) { app.refresh(); load() } }
            }
            app.refresh(); load()
        }
    }

    private fun title(f: Finding) {
        text(f.topic.replaceFirstChar { it.titlecase(Locale.getDefault()) }, 21, colors.ink, true)
    }

    private fun quote(l: Lead) = text("“${l.proposal.quote.replace('\n', ' ')}”" + if (l.proposal.limits.isBlank()) "" else "\n“${l.proposal.limits}”", 15, colors.ink, true).apply { setPadding(dp(12), dp(2), 0, dp(2)); background = Bar(colors.accent, dp(2)) }

    internal class Bar(color: Int, private val w: Int) : android.graphics.drawable.ColorDrawable(color) { override fun draw(c: Canvas) { c.save(); c.clipRect(bounds.left, bounds.top, bounds.left + w, bounds.bottom); super.draw(c); c.restore() } }

    private class Column(val finding: Finding, val place: String, val gap: Outcome, val proposed: Boolean, val was: Finding? = null, val pick: ((Int) -> Unit)? = null, val open: () -> Unit)

    /** The same comparison side by side. A cell that is missing says so; it is never filled in. */
    private fun table(columns: List<Column>) {
        val f = columns.first().finding
        val grid = app.column().apply { tag = TABLE }
        val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fun cell(value: CharSequence, size: Int, shade: Int, face: Typeface? = null, start: Boolean = false) = app.label("", size, shade).apply {
            text = value; if (face != null) typeface = face; gravity = (if (start) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL; setPadding(if (start) 0 else dp(6), dp(7), 0, dp(7)) }
        // Two columns share the panel; more than that scroll sideways, so no number is ever cut off.
        val few = columns.size <= 2
        fun line(name: String, cells: (Column) -> View) = app.row().apply {
            mount(cell(name, 14, colors.soft, start = true), dp(98), WRAP)
            columns.forEach { if (few) mount(cells(it), 0, WRAP, 1f) else mount(cells(it), dp(112), WRAP) }
            grid.mount(this, if (few) FILL else WRAP)
        }
        fun rule() = grid.mount(View(app).apply { setBackgroundColor(colors.rule) }, FILL, dp(1).coerceAtLeast(1))
        line("") { c -> cell(c.finding.window?.words ?: "Time not stated", 14, if (c.proposed) colors.accent else colors.ink, medium) }
        rule()
        for (i in 0..1) line((if (i == 0) f.first else f.second).label) { c ->
            val same = plainer(c.finding.first.label) == plainer(f.first.label)
            val index = if (same) i else 1 - i
            val r = if (index == 0) c.finding.first else c.finding.second
            val was = c.was?.let { if (index == 0) it.first else it.second }
            val value: CharSequence = if (was != null && was.value.compareTo(r.value) != 0) SpannableStringBuilder("${was.title} ${r.title}").apply {
                setSpan(android.text.style.StrikethroughSpan(), 0, was.title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); setSpan(android.text.style.ForegroundColorSpan(colors.soft), 0, was.title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(android.text.style.RelativeSizeSpan(.75f), 0, was.title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) } else r.title
            cell(value, 18, if (c.gap is Outcome.Missing) colors.soft else if (c.proposed || was != null && was.value.compareTo(r.value) != 0) colors.accent else colors.ink, Typeface.SERIF).apply {
                if (c.gap is Outcome.Missing) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                minHeight = dp(44)
                contentDescription = "${r.label}, ${r.title}, ${c.finding.window?.words.orEmpty()}" + (if (was != null && was.value.compareTo(r.value) != 0) ", originally ${was.title}" else "") + if (c.gap is Outcome.Missing) ", left out" else ""
                if (c.pick != null) { accessibilityDelegate = asButton; setOnClickListener { c.pick.invoke(index) } } else { accessibilityDelegate = asButton; setOnClickListener { c.open() } }
            }
        }
        rule()
        line("Difference") { c -> cell((c.gap as? Outcome.Value)?.short ?: "Not available", 15, if (c.gap is Outcome.Missing) colors.warn else if (c.proposed) colors.accent else colors.ink, medium) }
        line("Studied") { c -> cell(c.finding.sample.ifBlank { "Not stated" }, 13, colors.soft) }
        line("Source") { c -> cell(c.place.replace(", p. ", "\np.\u00a0"), 13, colors.accent).apply { minHeight = dp(44); accessibilityDelegate = asButton; setOnClickListener { c.open() } } }
        content.mount(if (few) grid else HorizontalScrollView(app).apply { tag = TABLE; addView(grid) }, FILL)
    }

    private fun rules(e: Evidenced, marks: List<InkMark>) {
        val mine = marks.filter { it.kind == MarkKind.RULE }
        val loose = app.doc.strokes.filter { it.link == null && it.page == app.page && Rule.of(it.transcript) != null }
        if (mine.isEmpty() && loose.isEmpty()) return
        section("Your rule")
        for (m in mine) {
            ink(m.strokes, 34)?.let { content.mount(it, WRAP, WRAP) }
            text(view.told(view.current(m.target)).let { verdict(m, it, it.gap) }, 14, colors.ink)
        }
        for (s in loose) {
            val all = written(s)
            ink(all, 34)?.let { content.mount(it, WRAP, WRAP) }
            content.mount(app.button("Check this rule here") { written = s.transcript; attachInk(all.mapTo(hashSetOf()) { it.id }, e.id) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, 0) }, FILL)
        }
    }

    /** The strokes a saved transcription covers: its group, or the ink that follows it until the next one. */
    private fun written(first: Stroke): List<Stroke> {
        val group = first.group
        if (group != null) return app.doc.strokes.filter { it.group == group }
        val rest = app.doc.strokes.filter { it.page == first.page && it.order >= first.order && it.group == null && it.link == null }.sortedBy { it.order }
        val next = rest.drop(1).indexOfFirst { it.transcript.isNotBlank() }
        val band = first.bounds()
        return (if (next < 0) rest else rest.take(next + 1)).filter { kotlin.math.abs(it.bounds().centerY() - band.centerY()) < 40f }
    }

    private fun verdict(m: InkMark, f: Finding, gap: Outcome): String {
        val rule = m.rule ?: return ""
        val seen = if (rule.relative) relative(f.first, f.second).text else (gap as? Outcome.Value)?.short ?: gap.text
        return when (rule.holds(f, gap)) { null -> "Cannot be checked. $seen"; true -> "Passes: $seen, ${rule.test.title} ${plain(rule.threshold)}"; false -> "Does not pass: $seen, ${rule.test.title} ${plain(rule.threshold)}" }
    }

    private fun drafts(thread: List<Evidenced>) = drafts(view.statements.filter { s -> s.cites.any { c -> thread.any { it.id == view.current(c).id } } })

    @JvmName("related") internal fun drafts(related: List<Statement>) {
        if (related.isEmpty()) return
        section("In your draft")
        for (s in related) {
            val words = SpannableStringBuilder(s.text)
            // Show the sentence as it reads: a link becomes its caption.
            val links = folioLinks(s.doc.text).filter { it.start >= s.start && it.end <= s.end }.sortedByDescending { it.start }
            for (f in s.open) words.setSpan(Wavy(colors.warn), f.start - s.start, f.end - s.start, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            for (l in links) words.replace(l.start - s.start, l.end - s.start, "(${l.caption})")
            text(words, 16, colors.ink, true).apply { accessibilityDelegate = asButton; contentDescription = "$words. Show in ${s.doc.title}"; setOnClickListener { showStatement(s, null) } }
            if (s.flags.isEmpty()) text(s.note, 13, colors.soft)
            for (f in s.open) {
                text(SpannableStringBuilder("${f.phrase}  ${f.why}").apply { setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, f.phrase.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }, 14, colors.ink, top = 8)
                f.suggestion?.let { to -> content.mount(app.button("Change to “$to”") { change(s, f, to) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, 0) }, FILL) }
                val line = app.row()
                line.mount(app.button("Show in draft") { showStatement(s, f) }.apply { contentDescription = "Show “${f.phrase}” in the draft"; setPadding(0, 0, dp(16), 0) })
                line.mount(app.button("Keep as written") { keep(s, f) }.apply { contentDescription = "Keep “${f.phrase}” as written"; setPadding(0, 0, 0, 0) })
                content.mount(line, FILL)
            }
            content.mount(app.button("How this changed") { past(Step.Past(s.doc.id, s.start, null, step)) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(12), 0) })
            s.flags.filter { it.kept != null }.takeIf { it.isNotEmpty() }?.let { k -> text("Kept as written: " + k.joinToString { "“${it.phrase}”" }, 13, colors.soft, top = 4) }
        }
    }

    internal class Wavy(private val color: Int) : android.text.style.UnderlineSpan() { override fun updateDrawState(ds: android.text.TextPaint) { ds.underlineColor = color; ds.underlineThickness = 3f } }

    internal fun showStatement(s: Statement, f: Flag?) {
        val from = f?.start ?: s.start; val to = f?.end ?: s.end
        if (app.doc.id == s.doc.id) { app.locateText(from, to); return }
        app.open(s.doc, offset = from) { app.locateText(from, to) }
    }

    /** One exact change to a draft, as one step that can be taken back. */
    internal fun change(s: Statement, f: Flag, to: String) {
        val next = s.doc.copy(text = s.doc.text.replaceRange(f.start, f.end, to))
        // Only a correction of wording can become a check, and only if the person asks for it next.
        val lesson = if (f.check == Check.NUMBER) Recipe.from(f.phrase, to, s.doc.project, s.text.trim())?.let { Step.Teach(it, s.doc.localOnly) } else null
        if (app.doc.id == s.doc.id) {
            if (app.doc.text != s.doc.text) { app.notice("The draft changed. Look again."); load(); return }
            app.edit(app.doc.copy(text = next.text))
            said = "Changed in “${s.doc.title}”" to { teach = null; if (app.doc.text == next.text) app.edit(app.doc.copy(text = s.doc.text)) else app.notice("The draft changed since. Use Undo in the draft."); load() }; teach = lesson
            load(); return
        }
        app.work({ app.store.save(next, s.doc.also { check(app.store.get(it.id)?.text == it.text) }) }, { app.notice("The draft changed. Look again."); load() }) {
            said = "Changed in “${s.doc.title}”" to { teach = null; app.work({ app.store.save(next.copy(text = s.doc.text), next) }) { load() } }; teach = lesson
            load()
        }
    }

    /** Kept with the draft it stands in, so it is as private as the draft and asks nothing of anyone else. */
    internal fun keep(s: Statement, f: Flag) {
        val day = java.time.LocalDate.now().toString()
        if (app.doc.id == s.doc.id) { app.edit(app.doc.keep(f.evidence, f.phrase, day)); load() }
        else app.work({ val base = requireNotNull(app.store.get(s.doc.id)); app.store.save(base.keep(f.evidence, f.phrase, day), base) }) { load() }
    }

    // ---- Trying something ----

    private fun test(e: Evidenced) { subject = e.id to 0; scenario = Scenario(); go(Step.Test) }

    private fun drawTest() {
        val e = now() ?: return go(Step.Review)
        val thread = view.thread(e)
        fit.ways(numbers = true, Step.Test, Step.Readings)
        title(e.finding)
        text("Nothing here changes your notes or your papers.", 13, colors.soft)
        val impact = app.column()
        gap(12)
        fun redraw() { val at = scroll.scrollY; draw(); scroll.post { scroll.scrollTo(0, at) } }
        val result = view.test(e, scenario)
        table(result.trials.map { t -> Column(t.finding, t.evidence.place, t.after, false, t.evidence.finding, { i -> subject = t.evidence.id to i; redraw() }) { go(Step.Original(t.evidence.source, t.evidence.excerpt.page, t.evidence.excerpt.rects, Step.Test)) } })
        section("Leave out a paper")
        for (p in thread.map { it.source }.distinctBy { it.id }) content.mount(app.switch(citeLabel(p), p.id in scenario.without).apply {
            contentDescription = "Leave out ${citeLabel(p)}"
            setOnCheckedChangeListener { _, on -> scenario = scenario.copy(without = if (on) scenario.without + p.id else scenario.without - p.id); redraw() }
        }, FILL)
        val (id, index) = subject ?: (e.id to 0)
        val chosen = thread.firstOrNull { it.id == id }
        if (chosen != null && result.trials.any { it.evidence.id == id && it.after !is Outcome.Missing || it.evidence.id == id && chosen.source.id !in scenario.without }) {
            val reading = if (index == 0) chosen.finding.first else chosen.finding.second
            section("Suppose ${reading.label} were")
            val rule = view.marks.firstOrNull { view.current(it.target).id == id && it.rule != null }?.rule
            val edge = rule?.let { if (index == 0) it.boundary(chosen.finding) else chosen.finding.first.value - it.threshold }?.takeIf { rule?.relative == false && it.signum() >= 0 && it <= BigDecimal(100) }
            val key = "$id/$index"
            val line = app.row()
            val slider = Scale(app, reading, scenario.values[key] ?: reading.value, edge)
            val exact = app.field("0", plain(scenario.values[key] ?: reading.value)).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; gravity = Gravity.END; contentDescription = "Supposed value of ${reading.label}, percent" }
            line.mount(slider, 0, dp(84), 1f); line.mount(exact, dp(72), WRAP); line.mount(app.label("%", 16, colors.soft).apply { setPadding(dp(6), 0, 0, 0) })
            content.mount(line, FILL)
            var settling = false
            fun set(v: BigDecimal) {
                scenario = scenario.copy(values = if (v.compareTo(reading.value) == 0) scenario.values - key else scenario.values + (key to v))
                outcome(impact, e); mark(); liveTable(e)
            }
            slider.onValue = { v -> settling = true; exact.setText(plain(v)); settling = false; set(v) }
            exact.doAfterTextChanged { if (!settling) it.toString().toBigDecimalOrNull()?.takeIf { v -> v.signum() >= 0 && v <= BigDecimal(100) }?.let { v -> slider.value = v; set(v) } }
            if (edge != null) text("Your rule changes at ${plain(edge)}%.", 13, colors.soft)
        }
        content.mount(impact, FILL)
        outcome(impact, e)
        gap(18)
        val buttons = app.row()
        buttons.mount(app.button("Restore") { scenario = Scenario(); redraw() }.apply { isEnabled = !scenario.empty }, 0, WRAP, 1f)
        buttons.mount(app.primary("Done") { scenario = Scenario(); go(Step.Review) }, 0, WRAP, 1f)
        restore = buttons.getChildAt(0)
        content.mount(buttons, FILL)
    }

    private var restore: View? = null
    /** While a value is dragged only the numbers that depend on it are redrawn, never the control under the finger. */
    private fun liveTable(e: Evidenced) {
        restore?.isEnabled = !scenario.empty
        val grid = (0 until content.childCount).map { content.getChildAt(it) }.firstOrNull { it.tag == TABLE } ?: return
        val at = content.indexOfChild(grid)
        val held = (0 until content.childCount).map { content.getChildAt(it) }
        content.removeViewAt(at)
        val result = view.test(e, scenario)
        table(result.trials.map { t -> Column(t.finding, t.evidence.place, t.after, false, t.evidence.finding, { i -> subject = t.evidence.id to i; draw() }) { go(Step.Original(t.evidence.source, t.evidence.excerpt.page, t.evidence.excerpt.rects, Step.Test)) } })
        val fresh = content.getChildAt(content.childCount - 1)
        content.removeViewAt(content.childCount - 1)
        content.addView(fresh, at)
        check(held.size == content.childCount)
    }

    private fun outcome(box: LinearLayout, e: Evidenced) {
        box.removeAllViews()
        if (scenario.empty) return
        val r = view.test(e, scenario)
        fun add(value: CharSequence, size: Int, shade: Int, top: Int, serif: Boolean = false) = box.mount(app.label("", size, shade, serif).apply { text = value; setPadding(0, dp(top), 0, dp(2)) }, FILL)
        add("What that would change", 13, colors.soft, 20)
        for (m in r.marks.filter { it.mark.kind == MarkKind.RULE }) add("${m.note}: “${m.mark.text}”", 15, if (m.lost) colors.warn else colors.ink, 4)
        for (s in r.statements) {
            val plainWords = folioLinks(s.statement.doc.text).filter { it.start >= s.statement.start && it.end <= s.statement.end }.sortedByDescending { it.start }
                .fold(s.statement.text) { t, l -> t.removeRange(l.start - s.statement.start, l.end - s.statement.start) }.trim()
            add("“$plainWords”", 15, colors.ink, 8, true); add(s.note, 14, if (s.lost) colors.warn else colors.soft, 0)
        }
        if (r.marks.isEmpty() && r.statements.isEmpty() && r.trials.none { it.changed }) add("Nothing that is linked depends on it.", 15, colors.ink, 4)
        add(if (r.untouched == 1) "1 other linked item stays as it is." else "${r.untouched} other linked items stay as they are.", 13, colors.soft, 8)
    }

    /** Beside each affected mark on the page: what it would say. The pens step aside while something is tried, and where the panel needs their place. The pen itself still writes. */
    private fun mark() {
        if ((step !is Step.Work || !sums.trial) && app.sheet.trials.isNotEmpty()) { app.sheet.trials = emptyList(); app.sheet.redraw() }
        if (step is Step.Work) { app.shelf?.visibility = if (sums.trial || !app.markupOn || !app.leaf.beside) View.INVISIBLE else View.VISIBLE; return }
        app.shelf?.visibility = if (step is Step.Test || step is Step.Fits || step is Step.Practise || !app.markupOn || !app.leaf.beside) View.INVISIBLE else View.VISIBLE
        val e = now()
        val shown = if (step !is Step.Test || e == null || scenario.empty || app.textMode) emptyList()
            else view.test(e, scenario).marks.filter { it.mark.doc.id == app.doc.id && it.mark.strokes.first().page == app.page }
                .map { m -> Callout(m.mark.strokes.map { it.bounds() }.reduce { a, b -> RectF(a).apply { union(b) } }, m.note, m.lost) }
        if (app.sheet.callouts.isNotEmpty() || shown.isNotEmpty()) { app.sheet.callouts = shown; app.sheet.redraw() }
    }

    /** One number on its scale: where it is in the source, where the rule turns, and where it is being held now. */
    @android.annotation.SuppressLint("AppCompatCustomView")
    private class Scale(val app: MainActivity, val reading: Reading, start: BigDecimal, val edge: BigDecimal?) : SeekBar(app) {
        var onValue: (BigDecimal) -> Unit = {}
        var value: BigDecimal = start; set(v) { field = v; quiet = true; progress = v.setScale(0, java.math.RoundingMode.HALF_UP).toInt(); quiet = false; ViewCompat.setStateDescription(this, "${plain(v)}%"); invalidate() }
        private var quiet = false
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        init {
            max = 100; progressDrawable = null; thumb = null; background = null; splitTrack = false
            contentDescription = "Supposed value of ${reading.label}"; value = start
            setOnSeekBarChangeListener(object : OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, n: Int, user: Boolean) { if (!quiet && user) { value = BigDecimal(n); onValue(value) } }
                override fun onStartTrackingTouch(bar: SeekBar) { parent.requestDisallowInterceptTouchEvent(true) }
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        private val pad get() = app.dp(14).toFloat()
        private fun x(v: BigDecimal) = pad + (width - 2 * pad) * v.toFloat() / 100f
        override fun getPaddingLeft() = app.dp(14)
        override fun getPaddingRight() = app.dp(14)
        override fun onDraw(c: Canvas) {
            val colors = app.colors; val y = height * .52f; val one = app.dp(1).toFloat()
            paint.strokeCap = Paint.Cap.ROUND; paint.style = Paint.Style.STROKE
            paint.color = colors.rule; paint.strokeWidth = 3 * one; c.drawLine(pad, y, width - pad, y, paint)
            paint.color = colors.accent; c.drawLine(x(value), y, x(reading.value), y, paint)
            paint.textSize = app.dp(12).toFloat(); paint.textAlign = Paint.Align.CENTER
            // Where the source puts it: a hollow ring that stays put.
            paint.strokeWidth = 1.6f * one; paint.color = colors.soft; paint.style = Paint.Style.FILL_AND_STROKE; paint.color = colors.surface; c.drawCircle(x(reading.value), y, 5 * one, paint)
            paint.style = Paint.Style.STROKE; paint.color = colors.soft; c.drawCircle(x(reading.value), y, 5 * one, paint)
            paint.style = Paint.Style.FILL; c.drawText(reading.title, x(reading.value), y + 26 * one, paint)
            if (edge != null) {
                paint.color = colors.warn; paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.6f * one
                c.drawLine(x(edge), y - 13 * one, x(edge), y + 10 * one, paint)
                paint.style = Paint.Style.FILL
                if (kotlin.math.abs(x(edge) - x(reading.value)) > 34 * one) c.drawText(plain(edge) + "%", x(edge), y + 26 * one, paint)
            }
            paint.color = colors.accent; paint.style = Paint.Style.FILL; c.drawCircle(x(value), y, (if (isFocused || isPressed) 12 else 10) * one, paint)
            if (value.compareTo(reading.value) != 0) { paint.textSize = app.dp(14).toFloat(); paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); c.drawText(plain(value) + "%", x(value), y - 18 * one, paint); paint.typeface = null }
        }
    }
}

private const val TABLE = "evidence table"
private fun plainer(v: String) = v.trim().lowercase(Locale.ROOT)

/** Where these words stand on the page, line by line. Empty when they cannot all be found. */
internal fun PdfRenderer.Page.regionOf(quote: String): List<Rect> {
    val whole = find(quote.replace('\n', ' ')); if (whole.isNotEmpty()) return whole
    val words = quote.split(Regex("\\s+")).filter { it.isNotBlank() }
    val out = mutableListOf<Rect>(); var i = 0
    while (i < words.size) {
        var n = minOf(words.size - i, 14); var hit = emptyList<Rect>()
        while (n > 0) {
            hit = find(words.subList(i, i + n).joinToString(" ")).filter { r -> out.isEmpty() || r.top >= out.last().top - .01f }.take(1)
            if (hit.isNotEmpty()) break
            n--
        }
        if (hit.isEmpty()) return emptyList()
        out += hit; i += n
    }
    return out
}
