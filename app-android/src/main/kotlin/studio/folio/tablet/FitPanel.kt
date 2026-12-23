package studio.folio.tablet

import android.annotation.SuppressLint
import android.graphics.*
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import folio.*
import folio.Rect
import folio.research.*
import studio.folio.tablet.EvidencePanel.Step

/**
 * The part of the evidence panel that holds the facts still and moves what is not known. It shares the panel's notes, steps
 * and undo. What is tried here is kept in this object only and is gone when the panel moves on.
 */
internal class FitPanel(private val p: EvidencePanel, private val app: MainActivity) {
    private val colors get() = app.colors
    private fun dp(v: Int) = app.dp(v)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    /** How many are counted both times in the history on screen. */
    private var both = -1L
    private var without = emptySet<String>()
    private var stuck = false
    /** What the person says a mark means, when Folio read it differently. It lasts while the panel is open. */
    private val meant = HashMap<String, Claim>()

    fun forget() { both = -1; without = emptySet(); stuck = false; meant.clear(); skipped.clear() }

    private fun current(): Counted? = p.focus?.let { p.view.counts(it) }
    private fun left(b: TextView) = b.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, 0) }
    private fun number(v: Long) = grouped(v)
    private fun fitting(c: Counted) = Fitting(p.view, c, without, meant)

    // ---- Linking ----

    /** Says whether there was anything to offer. */
    fun offers(list: LinearLayout, s: Step.Link): Boolean {
        val project = app.doc.project
        fun head(t: String) = list.mount(app.label(t, 13, colors.soft).apply { setPadding(0, dp(18), 0, dp(2)) }, FILL)
        val known = p.view.counted.filter { it.source.project == project }
        if (known.isNotEmpty()) { head("Counts you have confirmed"); for (c in known.take(3)) list.mount(offer(c.paired, c.place) { p.attachInk(s.strokes, c.id) }, FILL) }
        val leads = p.view.countCandidates(project, p.written)
        if (leads.isNotEmpty()) { head("The same people, counted twice"); for (l in leads.take(3)) list.mount(offer(l.proposal.paired, "${citeLabel(l.source)}, p. ${l.page + 1}") { check(l, s.strokes, s) }, FILL) }
        return known.isNotEmpty() || leads.isNotEmpty()
    }

    private fun offer(c: Paired, place: String, pick: () -> Unit): View {
        val box = app.column().apply { setPadding(dp(14), dp(10), dp(14), dp(12)) }; val head = "${number(c.before)}  ·  ${number(c.after)}  of ${number(c.total)}"
        box.mount(app.label(head, 19, colors.ink, true)); box.mount(app.label("${c.those}, ${c.first} and ${c.second}", 14, colors.ink)); box.mount(app.label(place, 13, colors.soft))
        box.clickable(colors.desk, pick); box.background = app.round(colors.desk, 14); box.contentDescription = "$head ${c.those}, $place. Check these counts"; box.accessibilityDelegate = p.asButton
        return FrameLayout(app).apply { setPadding(0, dp(4), 0, dp(4)); addView(box, FrameLayout.LayoutParams(FILL, WRAP)) }
    }

    private fun check(l: CountLead, ink: Set<String>, back: Step) {
        val old = l.passage; val hash = l.source.pdfHash ?: return
        if (old != null && old.rects.isNotEmpty()) return p.go(Step.Counts(l.source, l.page, l.proposal, old.quote, old.rects, old.id, ink, back))
        val visit = p.visit
        app.work({ app.store.blob(hash).openPaper().use { pdf -> pdf.openPage(l.page).use { it.regionOf(l.proposal.quote) } } }) { if (visit == p.visit) p.go(Step.Counts(l.source, l.page, l.proposal, l.proposal.quote, it, old?.id, ink, back)) }
    }

    /** After a box was drawn round something that holds no pair of percentages. */
    fun chosen(source: Doc, page: Int, found: PairedProposal?, e: Excerpt, ink: Set<String>, back: Step) {
        fun counts() = p.go(Step.Counts(source, page, found, e.quote, e.rects, null, ink, back))
        if (found != null) return counts()
        app.choices("Nothing here that Folio can compare", listOfNotNull(
            "Enter two counts of the same people" to { counts() },
            "Enter two percentages" to { p.go(Step.Confirm(source, page, null, e.quote, e.rects, null, ink, back)) },
            if (ink.isEmpty()) null else "Link the words as they are" to { keep(source, page, e.quote, e.rects, null, null) { p.attachInk(ink, it) } }))
    }

    fun counts(s: Step.Counts) {
        p.crop(s.source, s.page, s.rects, s); p.text("${citeLabel(s.source)}, p. ${s.page + 1}", 13, colors.soft, top = 6)
        val f = s.found?.paired
        fun line(hint: String, value: String, count: Long?): Pair<EditText, EditText> {
            val row = app.row(); val name = app.field(hint, value); val n = app.field("0", count?.toString().orEmpty()).apply { inputType = InputType.TYPE_CLASS_NUMBER; gravity = Gravity.END; contentDescription = "$hint, how many" }
            row.mount(name, 0, WRAP, 1f); row.mount(View(app), dp(8), 1); row.mount(n, dp(96), WRAP); p.gap(8); p.content.mount(row, FILL); return name to n
        }
        val (people, total) = line("Who was counted", f?.people.orEmpty(), f?.total)
        p.gap(8); val what = app.field("What was counted, such as passed or were employed", f?.what.orEmpty()); p.content.mount(what, FILL)
        val (first, before) = line("First time", f?.first.orEmpty(), f?.before); val (second, after) = line("Second time", f?.second.orEmpty(), f?.after)
        p.section("True of these counts?")
        val sure = Condition.entries.associateWith { c ->
            val ask = when (c) { Condition.MATCHED -> "The same people both times"; Condition.MEANING -> "It meant the same both times"; Condition.COMPLETE -> "Everyone was counted both times" }
            val box = app.switch(ask, f?.held?.contains(c) == true); p.content.mount(box, FILL)
            s.found?.warns?.get(c)?.let { p.text("The passage says “$it”", 13, colors.warn) } ?: s.found?.says?.get(c)?.let { p.text("The passage says “$it”", 13, colors.soft) }
            box
        }
        val state = p.text("", 15, colors.ink, top = 14)
        val link = app.primary(if (s.strokes.isEmpty()) "Use these counts" else "Link") {}
        fun read() = typedCounts(people.text.toString(), total.text.toString(), what.text.toString(), first.text.toString(), before.text.toString(), second.text.toString(), after.text.toString(), sure.filterValues { it.isChecked }.keys)
        fun update() {
            val c = read(); link.isEnabled = c != null; link.alpha = if (c == null) .45f else 1f
            val (words, wrong) = c?.outlook() ?: ("Fill in the three numbers and what was counted." to false)
            state.text = words; state.setTextColor(if (wrong) colors.warn else colors.ink)
        }
        for (e in listOf(people, total, what, first, before, second, after)) e.doAfterTextChanged { update() }
        for (b in sure.values) b.setOnCheckedChangeListener { _, _ -> update() }
        update(); p.gap(12); p.content.mount(link, FILL)
        link.setOnClickListener { read()?.let { c -> keep(s.source, s.page, s.quote, s.rects, s.passage, c.line()) { id -> both = -1; if (s.strokes.isEmpty()) { p.focus = id; p.step = Step.Review; p.load() } else p.attachInk(s.strokes, id) } } }
        p.back(s.back)
    }

    /** Keeps a line with its passage in the paper, as the values of a comparison are kept. */
    private fun keep(source: Doc, page: Int, quote: String, rects: List<Rect>, passage: String?, line: String?, then: (String) -> Unit) {
        val hash = source.pdfHash ?: return
        fun next(paper: Doc): Pair<Doc, String> {
            check(paper.pdfHash == hash && !paper.deleted)
            val old = paper.excerpts.firstOrNull { it.id == passage } ?: Excerpt(sourceId = paper.id, hash = hash, page = page, label = (page + 1).toString(), rects = rects, quote = quote)
            val e = if (line == null) old else old.withLine(line)
            return paper.copy(excerpts = if (paper.excerpts.any { it.id == e.id }) paper.excerpts.map { if (it.id == e.id) e else it } else paper.excerpts + e) to e.id
        }
        val visit = p.visit; val said = "Kept with ${citeLabel(source)}"
        if (source.id == app.doc.id) { val was = app.doc; val (doc, id) = next(was); app.edit(doc); then(id)
            p.said = said to { if (app.doc.excerpts == doc.excerpts) app.edit(app.doc.copy(excerpts = was.excerpts)) else app.notice("This paper changed since."); both = -1; p.load() }; return }
        app.work({ val base = requireNotNull(app.store.get(source.id)); val (doc, id) = next(base); Triple(base, app.store.save(doc, base).doc, id) }, { app.notice("This paper changed. Try again.") }) { (base, doc, id) ->
            if (visit != p.visit) return@work
            // Handwriting that was linked in the same step goes back with it, so that no link is left pointing at nothing.
            val ink = app.doc.strokes.associateBy { it.id }; then(id); val linked = app.doc.strokes.filter { it.link != ink[it.id]?.link }.associateBy { it.id }
            p.said = said to { app.work({ app.store.save(listOf(base to doc)) }, { app.notice(CHANGED) }) {
                if (linked.isNotEmpty() && visit == p.visit) app.edit(app.doc.copy(strokes = app.doc.strokes.map { s -> val old = ink[s.id]; if (old != null && linked[s.id] == s) s.copy(link = old.link, group = old.group, transcript = old.transcript) else s }))
                both = -1; p.load() } }
            p.draw() }
    }

    /** Puts a note back as it was. Refused when it was changed again since, so that nothing newer is undone with it. */
    private fun back(was: Doc, now: Doc): () -> Unit = { app.work({ app.store.save(listOf(was to now)) }, { app.notice(CHANGED) }) { both = -1; p.load() } }

    // ---- What is linked ----

    /** Draws what a passage with counts, or with words only, has to say. False when the passage is neither. */
    fun review(id: String): Boolean {
        val c = p.view.counts(id)
        if (c == null) { val (paper, e) = p.docs.filter { !it.deleted }.firstNotNullOfOrNull { d -> d.excerpts.firstOrNull { it.id == id }?.let { d to it } } ?: return false; words(paper, e); return true }
        p.text("What the counts show", 21, colors.ink, true)
        for (m in p.view.claims.filter { it.target.id == c.id && it.doc.id == app.doc.id }) claim(m, c)
        p.gap(10); table(c)
        for (r in p.view.records(c)) record(r, c)
        p.view.rowCandidates(c).firstOrNull()?.let { l -> p.section("A record about the same ${c.paired.people}"); quote(l.proposal.quote, "${citeLabel(l.source)}, p. ${l.page + 1}"); p.content.mount(app.button("Check it") { found(l, c) }.let(::left), FILL) }
        p.drafts(p.view.statements.filter { s -> s.counts.any { it.id == c.id } })
        checks()
        p.gap(20); p.content.mount(app.primary("What else fits?") { both = -1; without = emptySet(); stuck = false; p.go(Step.Fits) }, FILL)
        p.content.mount(left(app.button("Correct these counts") { p.go(Step.Counts(c.source, c.excerpt.page, PairedProposal(c.paired, c.excerpt.quote), c.excerpt.quote, c.excerpt.rects, c.id, emptySet(), Step.Review)) }), FILL)
        return true
    }

    private fun claim(m: InkClaim, c: Counted) {
        p.ink(m.strokes, 44)?.let { p.gap(10); p.content.mount(it, WRAP, WRAP) }
        val f = fitting(c); val claim = f.said(m)
        if (claim == null) { p.text(m.said.note, 14, colors.soft); if (m.said != Said.Careful) p.content.mount(left(app.button("Say what it means") { mean(m, c) }), FILL); return }
        val (standing, why) = f.verdict(claim)
        p.text("Read as: ${f.spoken(claim)}", 13, colors.soft, top = 4)
        p.text(standing.title, 16, if (standing == Standing.REQUIRED) colors.ink else colors.warn, top = 6).typeface = medium
        p.text(why, 15, colors.ink)
        if (m.id !in meant && m.said.note.isNotEmpty()) p.text(m.said.note, 13, colors.soft)
        p.content.mount(left(app.button("That is not what I mean") { mean(m, c) }), FILL)
    }

    private fun mean(m: InkClaim, c: Counted) {
        app.choices("It is about how many…", listOf(Quantity.STARTED, Quantity.STOPPED, Quantity.BOTH, Quantity.NEITHER, Quantity.CHANGED, Quantity.NET).map { q -> c.paired.name(q) to {
            app.choices(c.paired.name(q), Extent.entries.map { e -> e.words.replaceFirstChar(Char::uppercase) + "…" to {
                val n = app.field("How many", fitting(c).said(m)?.number?.toString().orEmpty()).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED }
                app.dialog(if (q == Quantity.NET) "${e.words.replaceFirstChar(Char::uppercase)} how many more? Write a fall with a minus sign." else "${e.words.replaceFirstChar(Char::uppercase)} how many?", n, "Use this") { n.text.toString().toLongOrNull()?.let { meant[m.id] = Claim(q, e, it); p.load() } }
            } }) } })
    }

    private fun table(c: Counted) {
        val a = c.paired
        fun line(name: String, value: String, strong: Boolean = false) { val row = app.row(); row.mount(app.label(name, 14, colors.soft).apply { setPadding(0, dp(7), 0, dp(7)) }, 0, WRAP, 1f); row.mount(app.label(value, if (strong) 15 else 18, colors.ink, !strong).apply { if (strong) typeface = medium; gravity = Gravity.END }); row.contentDescription = "$name, $value"; p.content.mount(row, FILL) }
        fun rule() = p.content.mount(View(app).apply { setBackgroundColor(colors.rule) }, FILL, dp(1).coerceAtLeast(1))
        line(a.first.replaceFirstChar(Char::uppercase), "${number(a.before)} of ${number(a.total)}"); line(a.second.replaceFirstChar(Char::uppercase), "${number(a.after)} of ${number(a.total)}"); rule()
        line("Net change", if (a.net > 0) "+${number(a.net)}" else number(a.net), true)
        p.content.mount(left(app.button(c.place) { p.go(Step.Original(c.source, c.excerpt.page, c.excerpt.rects, Step.Review)) }).apply { textSize = 13f }, FILL)
    }

    private fun quote(words: String, place: String) { p.text("“${words.replace('\n', ' ')}”", 15, colors.ink, true, top = 4).apply { setPadding(dp(12), dp(2), 0, dp(2)); background = EvidencePanel.Bar(colors.accent, dp(2)) }; p.text(place, 13, colors.soft) }

    private fun record(r: Noted, c: Counted) {
        p.section("From another record"); quote(r.excerpt.quote, r.place)
        val row = app.row()
        row.mount(app.button("See it") { p.go(Step.Original(r.source, r.excerpt.page, r.excerpt.rects, Step.Review)) }.apply { setPadding(0, 0, dp(16), 0) })
        row.mount(app.button("Stop using it") {
            app.work({ val base = requireNotNull(app.store.get(r.source.id)); val next = base.copy(excerpts = base.excerpts.map { e -> if (e.id == r.id) e.withoutRecord() else e }); base to app.store.save(next, base).doc }) { (base, next) ->
                p.said = "${citeLabel(r.source)} no longer settles this" to back(base, next); both = -1; p.load() }
        }.apply { setPadding(0, 0, 0, 0) })
        p.content.mount(row, FILL)
    }

    // ---- What else fits ----

    /** Two ways to test one idea. [numbers] says which of them is open. */
    fun ways(numbers: Boolean, change: Step, fits: Step) {
        val row = app.row().apply { background = app.round(colors.desk, 12); setPadding(dp(3), dp(3), dp(3), dp(3)) }
        for ((name, step, on) in listOf(Triple("Change a number", change, numbers), Triple("What else fits?", fits, !numbers))) row.mount(app.button(name, on) { if (!on) p.go(step) }.apply { textSize = 14f; if (on) { background = app.round(colors.surface, 10); setTextColor(colors.ink) }; isSelected = on }, 0, dp(44), 1f)
        p.gap(4); p.content.mount(row, FILL); p.gap(12)
    }

    fun fits() {
        val c = current() ?: return p.go(Step.Review); val a = c.paired; val f = fitting(c); val fit = f.open
        p.text(f.title, 21, colors.ink, true)
        if (fit == null) {
            for (w in f.refused) p.text(w, 15, if (f.fit is Fit.Conflict) colors.danger else colors.ink, top = 8)
            for (r in p.view.records(c)) p.content.mount(leave(r), FILL)
            p.gap(8); p.content.mount(left(app.button("Correct these counts") { p.go(Step.Counts(c.source, c.excerpt.page, PairedProposal(a, c.excerpt.quote), c.excerpt.quote, c.excerpt.rects, c.id, emptySet(), Step.Fits)) }), FILL); p.back(Step.Review); return
        }
        if (both !in fit.low..fit.high) both = fit.high
        p.text(f.caution, 13, colors.soft)
        val picture = if (a.total <= 100) Dots(app, a.total.toInt()) else Bars(app)
        p.gap(14); p.content.mount(picture, if (a.total <= 100) dp(224) else FILL, WRAP); (picture.layoutParams as? LinearLayout.LayoutParams)?.gravity = Gravity.CENTER_HORIZONTAL; p.gap(10)
        val counts = FOUR.map { (q, sign) ->
            val row = app.row().apply { minimumHeight = dp(34) }; row.mount(Mark(app, sign, q), dp(20), dp(20)); row.mount(app.label(a.name(q), 15, colors.ink).apply { setPadding(dp(10), dp(4), 0, dp(4)) }, 0, WRAP, 1f)
            val n = app.label("", 17, colors.ink, true).apply { gravity = Gravity.END }; row.mount(n); p.content.mount(row, FILL); Triple(q, n, row) }
        val told = p.text("", 15, colors.ink, top = 8).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val truths = f.claims.map { (words, claim) -> Triple(words, claim, p.text("", 14, colors.soft)) }
        val span = fit.high - fit.low; val steps = minOf(span, 10_000L).toInt()
        val slide = object : androidx.appcompat.widget.AppCompatSeekBar(app) { init { max = maxOf(1, steps); keyProgressIncrement = 1; contentDescription = a.name(Quantity.STOPPED); progressTintList = android.content.res.ColorStateList.valueOf(colors.accent); thumbTintList = progressTintList; minimumHeight = dp(48) } }
        val exact = if (a.total > 100) app.field("0", "").apply { inputType = InputType.TYPE_CLASS_NUMBER; contentDescription = "${a.name(Quantity.STOPPED)}, exactly how many" } else null
        var quiet = false
        fun show(move: Boolean = true) {
            val h = a.history(both); if (picture is Dots) picture.show(h) else (picture as Bars).show(h)
            for ((q, n, row) in counts) { n.text = number(h[q]); row.contentDescription = "${a.name(q)}, ${number(h[q])}" }
            told.text = f.told(h)
            for ((words, claim, label) in truths) { label.text = f.standsIn(words, claim, h); label.setTextColor(if (claim.holds(h)) colors.soft else colors.warn) }
            ViewCompat.setStateDescription(slide, number(h.stopped)); quiet = true
            if (move) slide.progress = if (span == 0L) 0 else ((fit.high - both) * steps / span).toInt()
            if (exact != null && exact.text.toString() != "${h.stopped}") exact.setText("${h.stopped}"); quiet = false
        }
        if (!fit.settled) {
            p.gap(6); val line = app.row(); line.mount(app.label(a.name(Quantity.STOPPED), 13, colors.soft), 0, WRAP, 1f); exact?.let { line.mount(it, dp(132), WRAP) }; p.content.mount(line, FILL); p.content.mount(slide, FILL)
            slide.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, n: Int, user: Boolean) { if (user && !quiet) { both = fit.high - if (span <= steps) n.toLong() else java.math.BigInteger.valueOf(span).multiply(java.math.BigInteger.valueOf(n.toLong())).divide(java.math.BigInteger.valueOf(steps.toLong())).toLong(); show(false) } }
                override fun onStartTrackingTouch(bar: SeekBar) { bar.parent.requestDisallowInterceptTouchEvent(true) }
                override fun onStopTrackingTouch(bar: SeekBar) = Unit })
            exact?.doAfterTextChanged { if (!quiet) it.toString().toLongOrNull()?.let { n -> a.before - n }?.takeIf { b -> b in fit.low..fit.high }?.let { b -> both = b; show() } }
            val ends = app.row(); ends.mount(app.button("Fewest changes") { both = fit.high; show() }, 0, WRAP, 1f); ends.mount(app.button("Most changes") { both = fit.low; show() }, 0, WRAP, 1f); p.content.mount(ends, FILL)
        }
        show()
        p.text(f.legend, 13, colors.soft, top = 4)
        for (r in p.view.records(c)) p.content.mount(leave(r), FILL)
        missing(c, f)
        safe(f)
        p.gap(14); p.content.mount(left(app.button("Work it out yourself") { p.go(Step.Practise(a, true)) }), FILL)
        p.gap(6); p.content.mount(app.primary("Done") { without = emptySet(); both = -1; stuck = false; p.go(Step.Review) }, FILL)
    }

    private fun leave(r: Noted) = app.switch("Leave out ${citeLabel(r.source)}", r.source.id in without).apply { setOnCheckedChangeListener { _, on -> without = if (on) without + r.source.id else without - r.source.id; both = -1; p.draw() } }

    private fun missing(c: Counted, f: Fitting) {
        val look = f.look ?: return
        p.section("What should I look up?"); p.text(look.ask, 19, colors.ink, true); p.text(look.why, 14, colors.ink)
        val found = p.view.rowCandidates(c).firstOrNull()
        p.gap(8); p.content.mount(app.primary(if (found != null) "Check ${citeLabel(found.source)}" else "I have a record") { if (found != null) found(found, c) else choose() }, FILL)
        if (!stuck) p.content.mount(app.button("I can’t get this record") { stuck = true; p.draw() }, FILL)
        else { p.text("Easier to find out", 13, colors.soft, top = 14); p.text(look.easier, 17, colors.ink, true); p.text(look.easierWhy, 14, colors.ink) }
    }

    private fun choose() {
        val papers = p.docs.filter { it.kind == Kind.PDF && !it.deleted && it.project == app.doc.project && (!it.localOnly || app.doc.localOnly) }
        if (papers.isEmpty()) app.notice("Bring the record into this project first.") else app.choices("Where is the record?", papers.map { d -> d.title to { p.go(Step.Pick(d, 0, Step.Fits)) } })
    }
    private fun found(l: RowLead, c: Counted) {
        val hash = l.source.pdfHash ?: return
        val visit = p.visit
        app.work({ app.store.blob(hash).openPaper().use { pdf -> pdf.openPage(l.page).use { it.regionOf(l.proposal.quote) } } }) { if (visit == p.visit) p.go(Step.Record(c, l.source, l.page, l.proposal, it)) }
    }
    /** A box drawn on a page while looking for the missing count. */
    fun picked(source: Doc, page: Int, e: Excerpt) {
        val c = current() ?: return
        p.go(Step.Record(c, source, page, rowsIn(e.quote, c.paired).firstOrNull() ?: RowProposal(Row(Quantity.BOTH, -1), e.quote), e.rects))
    }

    fun record(s: Step.Record) {
        val a = s.about.paired; p.crop(s.source, s.page, s.rects, s); p.text("${citeLabel(s.source)}, p. ${s.page + 1}", 13, colors.soft, top = 6)
        var q = s.found.row.quantity
        val kind = left(app.button(a.name(q)) {}); p.gap(8); p.content.mount(kind, FILL)
        val n = app.field("How many", s.found.row.count.takeIf { it >= 0 }?.toString().orEmpty()).apply { inputType = InputType.TYPE_CLASS_NUMBER }; p.content.mount(n, FILL)
        val same = app.switch("About the same ${number(a.total)} ${a.people}, counted the same way", false); p.gap(6); p.content.mount(same, FILL)
        val state = p.text("", 15, colors.ink, top = 10); val use = app.primary("Use this record") {}
        fun row() = n.text.toString().toLongOrNull()?.let { Row(q, it, s.found.row.total, s.about.id) }
        fun update() {
            val r = row(); val fit = r?.let { a.fit(listOf(it)) }; val ok = same.isChecked && fit is Fit.Open
            state.text = when { r == null -> "Enter the number the record gives."; fit is Fit.Conflict -> fit.why.joinToString(" "); !same.isChecked -> "Folio cannot check that for you. Use it only if you know."; else -> "This leaves one history." }
            state.setTextColor(if (fit is Fit.Conflict) colors.danger else colors.ink); use.isEnabled = ok; use.alpha = if (ok) 1f else .45f; kind.text = "${a.name(q)} ▾"
        }
        kind.setOnClickListener { app.choices("The record gives", listOf(Quantity.BOTH, Quantity.STARTED, Quantity.STOPPED, Quantity.NEITHER).map { x -> a.name(x) to { q = x; update() } }) }
        n.doAfterTextChanged { update() }; same.setOnCheckedChangeListener { _, _ -> update() }; update()
        p.gap(12); p.content.mount(use, FILL); use.setOnClickListener { row()?.let { r -> keep(s.source, s.page, s.found.quote, s.rects, null, r.line()) { both = -1; without = emptySet(); p.step = Step.Fits; p.load() } } }
        p.back(Step.Fits)
    }

    private fun safe(fitting: Fitting) {
        val w = fitting.safe ?: return
        p.section("What wording survives?"); p.text("${w.sentence}.", 17, colors.ink, true); w.also?.let { p.text(it, 14, colors.soft) }
        if (without.isEmpty()) for ((s, f) in fitting.fixes) f.suggestion?.let { to -> p.content.mount(left(app.button("Use it in “${s.doc.title}”") { p.change(s, f, to) }), FILL) }
        else p.text("A record is left out for now, so nothing is changed from here.", 13, colors.soft)
    }

    // ---- One sentence, several readings ----

    private val skipped = HashSet<String>()
    fun readings() {
        val e = p.focus?.let { p.view[it] }?.let(p.view::current) ?: return p.go(Step.Review)
        ways(numbers = false, Step.Test, Step.Readings)
        p.text(Reread.ABOUT, 14, colors.ink)
        val read = Reread(p.view, e, skipped); val r = read.readings
        if (r.choices.isEmpty()) { p.text("There is only one way to read it: ${r.all.firstOrNull()?.conclusion ?: "nothing is linked"}.", 15, colors.ink, top = 12); p.back(Step.Review); return }
        for ((i, c) in r.choices.withIndex()) {
            p.section(c.ask + if (i in r.decisive) "  This decides it." else "")
            for (o in c.options) { val key = read.key(i, c.options.indexOf(o)); p.content.mount(app.switch(o, key !in skipped).apply { contentDescription = "Include $o"; setOnCheckedChangeListener { _, on -> if (on) skipped -= key else skipped += key; p.draw() } }, FILL) }
        }
        p.section(if (read.kept.isEmpty()) "Nothing left to read" else "What each reading concludes")
        for ((said, holds, ways) in read.conclusions) {
            p.text(said, 17, colors.ink, true, top = 8); if (read.rule != null) p.text(when (holds) { true -> "Your rule passes."; false -> "Your rule does not pass."; null -> "Your rule cannot be checked." }, 14, if (holds == false) colors.warn else colors.soft)
            p.text(ways.joinToString("\n"), 13, colors.soft)
        }
        read.left?.let { p.text(it, 14, colors.warn, top = 8) }
        p.text(Reread.CAUTION, 13, colors.soft, top = 12)
        p.section("What wording survives?")
        val fixes = read.fixes; if (fixes.isEmpty()) p.text(read.none, 15, colors.ink)
        for ((s, f, to) in fixes) { p.text(s.text.replaceRange(f.start - s.start, f.end - s.start, to).replace(Regex("""\s*\[[^\[\]\n]*]\(folio://[^)\s]+\)"""), ""), 16, colors.ink, true); p.content.mount(left(app.button("Use it in “${s.doc.title}”") { p.change(s, f, to) }), FILL) }
        p.gap(14); p.content.mount(app.primary("Done") { skipped.clear(); p.go(Step.Review) }, FILL)
    }

    // ---- Working it out ----

    private var tries = 0; private var shown = 0; private var seed = System.nanoTime()
    fun practise(s: Step.Practise) {
        val a = s.task; tries = 0; shown = 0
        p.text("Draw up a table that fits", 21, colors.ink, true)
        p.text(a.task() + " Write with the pen or type.", 15, colors.ink, top = 4)
        val boxes = FOUR.map { (q, _) ->
            val row = app.row(); row.mount(app.label(a.name(q), 15, colors.ink).apply { setPadding(0, 0, dp(10), 0) }, 0, WRAP, 1f)
            val n = app.field("", "").apply { inputType = InputType.TYPE_CLASS_NUMBER; gravity = Gravity.END; contentDescription = "${a.name(q)}, your number" }
            row.mount(PenBox(app, "Write ${a.name(q)} with the pen") { if (n.text.toString() != it) n.setText(it) }, 0, dp(56), 1f); row.mount(View(app), dp(8), 1); row.mount(n.apply { minWidth = dp(84); setPadding(dp(10), paddingTop, dp(10), paddingBottom) }, WRAP, WRAP); p.gap(8); p.content.mount(row, FILL); n }
        p.text("If Folio misreads your writing, correct the number beside it.", 13, colors.soft, top = 4)
        val said = p.text("", 15, colors.ink, top = 10).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }; val hint = p.text("", 14, colors.soft)
        fun answer(): History? = boxes.map { it.text.toString().toLongOrNull() }.takeIf { l -> l.all { it != null } }?.let { (w, x, y, z) -> History(w!!, x!!, y!!, z!!) }
        p.gap(8); p.content.mount(app.primary("Check my table") { val h = answer(); if (h == null) { said.text = "Fill in all four rows."; said.setTextColor(colors.ink) } else a.tried(h).let { t -> tries++; said.text = t.says; said.setTextColor(if (t.fits) colors.ink else colors.warn) } }, FILL)
        val help = app.button("Give me a hint") {}; p.content.mount(help, FILL)
        help.setOnClickListener {
            val hints = a.hints(answer())
            if (shown < hints.size) { hint.text = listOf(hint.text.toString(), hints[shown]).filter { it.isNotBlank() }.joinToString("\n"); shown++; if (shown == hints.size) help.text = "Show one answer" }
            else (a.fit() as? Fit.Open)?.worked()?.let { h -> hint.text = "One of many: " + FOUR.joinToString(", ") { (q, _) -> "${a.name(q).lowercase()} ${number(h[q])}" } + "."; help.visibility = View.GONE }
        }
        p.content.mount(app.button("Another one, with new numbers") { seed++; p.go(Step.Practise(fresh(seed), false)) }, FILL)
        p.back(if (current() != null) Step.Fits else Step.Review)
    }

    // ---- Words without numbers ----

    private fun words(paper: Doc, e: Excerpt) {
        p.text("What the passage says", 21, colors.ink, true)
        for (g in app.doc.strokes.filter { it.link == "folio://excerpt/${e.id}" }.groupBy { it.group }.values) p.ink(g, 44)?.let { p.gap(10); p.content.mount(it, WRAP, WRAP) }
        p.gap(8); quote(e.quote.ifBlank { "A marked place without text" }, citeLabel(paper) + ", p. ${e.label}")
        val related = p.view.statements.filter { e.id in it.passages }; p.drafts(related); checks()
        p.gap(18); p.content.mount(app.primary("What else could explain it?") { p.go(Step.Accounts(e.id)) }, FILL)
    }

    fun accounts(s: Step.Accounts) {
        p.text("Two ways it could have happened", 21, colors.ink, true)
        p.text("Write them yourself. They are imagined, not reported, and there may be others.", 14, colors.soft)
        fun field(hint: String, lines: Boolean = true) = app.field(hint, "", lines).also { p.gap(8); p.content.mount(it, FILL) }
        val a = field("One account"); val b = field("Another account")
        p.section("What would tell them apart?"); val ask = field("A question with a recorded answer", false)
        val one = field("What you would find if the first is right", false); val two = field("What you would find if the second is right", false)
        val says = p.text("", 15, colors.ink, top = 10)
        fun update() {
            says.text = if (a.text.isBlank() || b.text.isBlank()) "" else apart(ask.text.toString(), one.text.toString(), two.text.toString())
        }
        for (x in listOf(a, b, ask, one, two)) x.doAfterTextChanged { update() }
        p.gap(12); p.content.mount(app.primary("Keep as an open question") {
            if (listOf(a, b, ask).any { it.text.isBlank() }) { app.notice("Write two accounts and a question first."); return@primary }
            val about = p.docs.firstNotNullOfOrNull { d -> d.excerpts.firstOrNull { it.id == s.passage }?.let { citation(d, it) } }.orEmpty()
app.work({ app.store.save(openQuestion(about, app.doc.project, app.doc.localOnly, a.text.toString(), b.text.toString(), ask.text.toString(), one.text.toString(), two.text.toString())).doc }) { kept -> p.step = Step.Review; p.said = "Kept in ${kept.project}" to back(kept.copy(deleted = true), kept); p.load() }
        }, FILL)
        p.back(Step.Review)
    }

    // ---- Checks a person taught ----

    private fun recipes() = p.docs.mapNotNull { d -> Recipe.of(d)?.takeIf { it.project == d.project } }
    private fun drafts(project: String = app.doc.project) = p.docs.filter { it.project == project && !it.deleted && (it.kind == Kind.DRAFT || it.id == app.doc.id) }

    fun checks() {
        val mine = recipes().filter { it.project == app.doc.project }; if (mine.isEmpty()) return
        val hits = drafts().flatMap { d -> caught(d, mine).map { d to it } }; val clash = quarrels(mine)
        if (hits.isEmpty() && clash.isEmpty()) return
        p.section("Your own checks")
        for ((x, y) in clash) p.text("${x.name} and ${y.name} ask for opposite words. Pause one of them.", 14, colors.warn)
        for ((d, h) in hits.take(6)) {
            p.text(h.phrase, 15, colors.ink, top = 8).typeface = medium; p.text("${h.recipe.say} In “${d.title}”.", 14, colors.ink)
            val row = app.row(); val s = Statement(d, h.start, h.end, h.phrase, emptyList(), emptyList()); val f = Flag(Check.SCOPE, h.start, h.end, h.phrase, h.recipe.say, h.recipe.instead.ifBlank { null }, "")
            f.suggestion?.let { to -> row.mount(app.button("Change to “$to”") { p.change(s, f, to) }.apply { setPadding(0, 0, dp(14), 0) }) }
            row.mount(app.button("Show") { p.showStatement(s, f) }.apply { contentDescription = "Show “${h.phrase}” in the draft"; setPadding(0, 0, dp(14), 0) }); row.mount(app.button("Edit check") { p.go(Step.Teach(h.recipe, d.localOnly)) }.apply { setPadding(0, 0, 0, 0) }); p.content.mount(row, FILL)
        }
    }

    fun teach(s: Step.Teach) {
        val r = s.recipe; p.text("A check in your words", 21, colors.ink, true)
        p.text(if (r.op == Op.PERCENT) "When a draft gives the difference of two percentages as a percent." else "When these words appear in a draft.", 15, colors.ink, top = 4)
        fun field(hint: String, v: String, many: Boolean = false): EditText { p.text(hint, 13, colors.soft, top = 8); return app.field(hint, v, many).also { p.content.mount(it, FILL) } }
        val look = if (r.op == Op.WORDS) field("Words to look for, separated by |", r.look.joinToString(" | ")) else null
        val say = field("What it should tell you", r.say, true); val instead = if (r.op == Op.WORDS) field("Suggest instead", r.instead) else null; val except = field("Not when the words around say", r.except)
        fun read() = r.copy(look = look?.text?.split('|')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: r.look, say = say.text.toString().trim().replace('\n', ' '), instead = instead?.text?.toString()?.trim().orEmpty(), except = except.text.toString().trim(), on = true)
        if (r.op == Op.PERCENT) p.text("It stays quiet where the sentence says the change is relative.", 13, colors.soft, top = 6)
        if (r.example.isNotBlank()) { p.section("Learned from"); p.text("“${r.example.replace(Regex("""\s*\[[^\[\]\n]*]\(folio://[^)\s]+\)"""), "")}”", 15, colors.ink, true); p.text("Kept only in this check’s note.", 13, colors.soft) }
        p.section("What it would flag now"); val preview = app.column(); p.content.mount(preview, FILL)
        fun update() {
            preview.removeAllViews(); fun line(t: String, shade: Int = colors.ink) = preview.mount(app.label(t, 14, shade).apply { setPadding(0, dp(3), 0, dp(3)) }, FILL)
            val n = read(); val hits = drafts(r.project).flatMap { d -> caught(d, listOf(n)).map { d to it } }
            repeats(n, recipes().filter { it.id != r.id })?.let { line("You already have this check: ${it.name}.", colors.warn) }
            quarrels(recipes().filter { it.id != r.id } + n).forEach { (a, b) -> line("${a.name} and ${b.name} ask for opposite words.", colors.warn) }
            if (hits.isEmpty()) line("Nothing in ${r.project} right now.", colors.soft) else for ((d, h) in hits.take(5)) line("“${h.phrase}” in “${d.title}”")
            if (hits.size > 5) line("and ${hits.size - 5} more", colors.soft)
        }
        for (e in listOfNotNull(look, say, instead, except)) e.doAfterTextChanged { update() }; update()
        p.text("It is used only in ${r.project}, and only points things out.", 13, colors.soft, top = 8); p.gap(10)
        fun shown(words: String, undo: () -> Unit) { p.step = Step.Review; p.said = words to undo; p.load() }
        fun store(n: Recipe, words: String) = app.work({ val old = r.id.ifBlank { null }?.let { requireNotNull(app.store.get(it)) }
            if (old == null) app.store.save(n.note(s.local)).doc.let { it.copy(deleted = true) to it } else old to app.store.save(old.copy(text = n.text, title = "Check · ${n.name}"), old).doc }, { app.notice("This check was changed or removed.") }) { (was, now) -> shown(words, back(was, now)) }
        p.content.mount(app.primary(if (r.id.isBlank()) "Use this check" else "Save") { val n = read(); if (Recipe.of(n.note()) == null) app.notice("Say what to look for and what it should tell you.") else store(n, "Check saved") }, FILL)
        if (r.id.isNotBlank()) { p.content.mount(app.button("Copy it without my example") { app.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Folio check", read().portable())); app.notice("Copied without your example, project or exception") }, FILL)
            p.content.mount(app.button("Pause it") { store(read().copy(on = false), "Check paused") }, FILL)
            p.content.mount(app.button("Remove it") { app.work({ val old = requireNotNull(app.store.get(r.id)); old to app.store.save(old.copy(deleted = true), old).doc }) { (was, now) -> shown("Check moved to Trash", back(was, now)) } }.apply { setTextColor(colors.danger) }, FILL) }
        p.back(Step.Review)
    }
}

private const val CHANGED = "This was changed since. Earlier versions are in its history."

/** The four rows told apart by sign and shade, never by shade alone. */
private fun shades(app: MainActivity, q: Quantity): Pair<Int, Int> { val night = app.settings.night; return when (q) {
    Quantity.BOTH -> app.colors.selected to app.colors.ink
        Quantity.STARTED -> app.colors.accent to app.colors.onAccent
        Quantity.STOPPED -> app.colors.plum to app.colors.onAccent
        else -> app.colors.inset to app.colors.ink } }

private class Mark(val app: MainActivity, val sign: String, val q: Quantity) : View(app) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    override fun onDraw(c: Canvas) { val (a, b) = shades(app, q); val r = minOf(width, height) / 2f; paint.color = a; c.drawCircle(width / 2f, height / 2f, r, paint); paint.color = b; paint.textSize = r * 1.35f; c.drawText(sign, width / 2f, height / 2f - (paint.ascent() + paint.descent()) / 2, paint) }
}

/** Up to a hundred signs in rows of ten. They stand for counts; their places mean nothing. */
private class Dots(val app: MainActivity, val total: Int) : View(app) {
    private var h = History(0, 0, 0, 0)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    fun show(next: History) { h = next; invalidate() }
    override fun onMeasure(w: Int, hs: Int) { val width = MeasureSpec.getSize(w); setMeasuredDimension(width, (width * ((total + 9) / 10) + 9) / 10) }
    override fun onDraw(c: Canvas) {
        val cell = width / 10f; val r = cell * .4f; var i = 0; paint.textSize = r * 1.3f
        for ((q, sign) in FOUR) { val (a, b) = shades(app, q); repeat(h[q].toInt()) { val x = (i % 10 + .5f) * cell; val y = (i / 10 + .5f) * cell; paint.color = a; c.drawCircle(x, y, r, paint); paint.color = b; c.drawText(sign, x, y - (paint.ascent() + paint.descent()) / 2, paint); i++ } }
    }
}

/** Shares of a larger group, with the same signs. */
private class Bars(val app: MainActivity) : View(app) {
    private var h = History(1, 0, 0, 0)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); textSize = app.dp(15).toFloat() }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    fun show(next: History) { h = next; invalidate() }
    override fun onMeasure(w: Int, hs: Int) = setMeasuredDimension(MeasureSpec.getSize(w), app.dp(44))
    override fun onDraw(c: Canvas) { var x = 0f; for ((q, sign) in FOUR) { val w = (h[q].toDouble() / maxOf(1, h.total) * width).toFloat(); val (a, b) = shades(app, q); paint.color = a; c.drawRect(x, 0f, x + w, height.toFloat(), paint); if (w > app.dp(16)) { paint.color = b; c.drawText(sign, x + w / 2, height / 2f - (paint.ascent() + paint.descent()) / 2, paint) }; x += w } }
}

/** A small place to write one number. The ink stays as it was written; only the reading beside it can be corrected. */
@SuppressLint("ViewConstructor")
internal class PenBox(val app: MainActivity, about: String, val read: (String) -> Unit) : View(app) {
    private val strokes = mutableListOf<MutableList<Sample>>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = app.dp(2).toFloat(); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = app.colors.ink }
    private var turn = 0
    private val look = Runnable { val mine = ++turn; val ink = strokes.mapIndexed { i, s -> Stroke(id = "n$i", samples = s.toList(), order = i.toLong()) }
        // A sign it cannot tell leaves the number to the person; nothing is guessed into the table.
        app.work({ Handwriting.suggest(ink, digits = true) }) { if (mine == turn) it.text.filterNot(Char::isWhitespace).takeIf { t -> t.length in 1..4 && t.all(Char::isDigit) }?.let(read) } }
    init { background = app.round(app.colors.paper, 10, app.colors.rule); contentDescription = "$about. Hold to clear"; isLongClickable = true; setOnLongClickListener { if (strokes.size > 1 || strokes.firstOrNull()?.let { it.size > 4 } == true) false else { strokes.clear(); turn++; invalidate(); true } } }
    fun clear() { strokes.clear(); turn++; invalidate() }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent.requestDisallowInterceptTouchEvent(true); removeCallbacks(look); strokes += mutableListOf(Sample(e.x, e.y, 0)) }
            MotionEvent.ACTION_MOVE -> { for (i in 0 until e.historySize) strokes.last() += Sample(e.getHistoricalX(i), e.getHistoricalY(i), e.getHistoricalEventTime(i) - e.downTime); strokes.last() += Sample(e.x, e.y, e.eventTime - e.downTime) }
            MotionEvent.ACTION_UP -> { strokes.last() += Sample(e.x, e.y, e.eventTime - e.downTime); postDelayed(look, 650) }
            MotionEvent.ACTION_CANCEL -> strokes.removeLastOrNull()
        }
        invalidate(); return true
    }
    override fun onDraw(c: Canvas) { val path = Path(); for (s in strokes) { path.reset(); s.forEachIndexed { i, q -> if (i == 0) path.moveTo(q.x, q.y) else path.lineTo(q.x, q.y) }; c.drawPath(path, paint) } }
    override fun onDetachedFromWindow() { removeCallbacks(look); super.onDetachedFromWindow() }
}
