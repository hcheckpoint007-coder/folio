package studio.folio.tablet

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.ScrollView
import android.widget.SeekBar
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import folio.Doc
import folio.Kind
import folio.find.Connect
import folio.find.Note
import folio.study.Block
import folio.study.ExamPlan

/** Headings of a note: lines starting with #, or written as "Chapter …". */
private fun Doc.headings(): List<String> = studyText().lines().map { it.trim() }.filter { it.startsWith("#") || Regex("(?i)^(chapter|unit|topic)\\b").containsMatchIn(it) }
    .map { it.trimStart('#', ' ') }.filter { it.isNotBlank() }.distinct()

/**
 * Prepare me for tomorrow's exam: the person confirms the chapters and the minutes, and says how sure they feel about each if they want to. The plan fits
 * the minutes exactly, studies longest where they feel least sure, rests after each block and ends with recall. Nothing is written to a calendar.
 */
internal fun MainActivity.examPlan(source: Doc = doc) {
    val box = column(); val sure = HashMap<String, Int>()
    val chapters = field("Chapters, one per line", source.headings().joinToString("\n"), multi = true).apply { contentDescription = "Chapters" }
    val minutes = field("Minutes you have", "120").apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; contentDescription = "Minutes you have" }
    val rating = column(); val plan = column()
    fun list() = chapters.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
    fun rate() { rating.removeAllViews(); for (c in list()) rating.mount(row().apply {
        mount(label(c, 14), 0, WRAP, 1f)
        for (n in 1..5) mount(button(if (sure[c] == n) "[$n]" else "$n") { sure[c] = n; rate() }.apply { contentDescription = "$c: how sure, $n of 5" })
    }, FILL) }
    box.mount(label("Folio makes the plan from what you confirm here. How sure are you about each, from 1 (not at all) to 5? Leave it and the time is shared evenly.", Scale.SMALL, colors.soft), FILL)
    box.mount(chapters, FILL); box.mount(minutes, FILL); box.mount(rating, FILL)
    chapters.doAfterTextChanged { rate() }; rate()
    box.mount(primary("Make the plan") {
        plan.removeAllViews()
        val made = runCatching { ExamPlan.make(list(), minutes.text.toString().toIntOrNull() ?: 0, sure) }.getOrElse { e -> plan.mount(label(e.message ?: "Check the chapters and minutes.", Scale.SMALL, colors.soft), FILL); return@primary }
        var at = 0
        for (b in made) { plan.mount(label("${at}–${at + b.minutes} min · ${b.what}${if (b.kind == Block.Kind.STUDY) "" else ""}", 15, if (b.kind == Block.Kind.BREAK) colors.soft else colors.ink), FILL); at += b.minutes }
        plan.mount(label("Total ${ExamPlan.total(made)} of ${minutes.text} minutes. Nothing is marked mastered; after recall, make the plan again with what you missed.", 12, colors.soft), FILL)
        plan.mount(button("Less time now…") { lessTime(list(), minutes.text.toString().toIntOrNull() ?: 0) }.apply { contentDescription = "Less time now" }, FILL)
        plan.mount(button("Keep the plan as a note") { var t = 0
            work({ store.save(Doc(title = "Exam plan · ${source.title}".take(120), kind = Kind.DRAFT, project = source.project, localOnly = source.localOnly,
                text = "Exam plan\n\n" + made.joinToString("\n") { b -> "- [ ] ${t}–${(t + b.minutes).also { t = it }} min · ${b.what}" } + "\n")) }) { notice("Kept as a new note.") } }, FILL)
    }, FILL)
    box.mount(plan, FILL)
    dialog("Prepare for the exam", ScrollView(this).apply { addView(box) })
}

/**
 * Connect this to previous notes: the person chooses where to look; each other note comes with the words both share and an excerpt from each. Linking
 * both ways is shown first and can be taken back. Sharing words is not agreeing, and nothing here says otherwise.
 */
internal fun MainActivity.connectNotes(source: Doc = doc) {
    val box = column(); val results = column(); var everywhere = false
    val scope = button("") {}
    box.mount(label("Notes that share uncommon words, tags or links with “${source.title}”. Sharing words is not agreeing.", Scale.SMALL, colors.soft), FILL)
    box.mount(scope, FILL); box.mount(results, FILL)
    fun note(d: Doc) = Note(d.id, d.title, d.studyText(), d.tags, Regex("folio://doc/([\\w-]+)").findAll(d.text).map { it.groupValues[1] }.toSet())
    fun run() {
        scope.text = if (everywhere) "Looking in all notes · tap for “${source.project}” only" else "Looking in “${source.project}” · tap for all notes"
        results.removeAllViews()
        work({ val all = store.list().filter { !it.deleted && (source.localOnly || !it.localOnly) && (everywhere || it.project == source.project) }; Connect.rank(note(store.get(source.id) ?: source), all.map(::note)) }) { links ->
            if (links.isEmpty()) { results.mount(label("No other note here shares uncommon words with this one.", Scale.SMALL, colors.soft), FILL); return@work }
            for (l in links) {
                val card = column().apply { background = round(colors.inset, 16); setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.S)) }
                card.mount(label(l.note.title + if (l.linked) " · already linked" else "", Scale.CONTROL), FILL)
                card.mount(label("Shared: " + (l.words + l.tags.map { "#$it" }).joinToString(", "), 12, colors.accent), FILL)
                card.mount(label("Here: “${l.here}”", 13, colors.soft), FILL); card.mount(label("There: “${l.there}”", 13, colors.soft), FILL)
                // A private note is never named in one that leaves this tablet: from there the link goes one way.
                val oneWay = source.localOnly && store.get(l.note.id)?.localOnly == false
                if (!l.linked) card.mount(button(if (oneWay) "Link from this note" else "Link both ways") {
                    val other = store.get(l.note.id) ?: return@button; val quiet = (if (doc.id == source.id) doc else source).localOnly && !other.localOnly; val line = "\nSee also: ${other.title} (folio://doc/${other.id})"; val back = "\nSee also: ${source.title} (folio://doc/${source.id})"
                    dialog(if (quiet) "Link from this note?" else "Link both ways?", label(if (quiet) "Adds “See also” here only:\n$line\nThis note is private and “${other.title}” is not, so nothing is written there." else "Adds “See also” to both notes:\n$line\n$back\nRemove link takes both away."), "Link") {
                        if (doc.id == source.id) edit(doc.copy(text = doc.text.trimEnd() + line + "\n"))
                        if (quiet) saved { notice("Linked from this note."); run() }
                        else work({ store.save(other.copy(text = other.text.trimEnd() + back + "\n")) }) { notice("Linked both ways."); run() }
                    } }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL)
                else card.mount(button("Remove link") {
                    val other = store.get(l.note.id) ?: return@button
                    fun strip(t: String, id: String) = t.lines().filterNot { "folio://doc/$id" in it && it.startsWith("See also:") }.joinToString("\n")
                    if (doc.id == source.id) edit(doc.copy(text = strip(doc.text, other.id)))
                    work({ store.save(other.copy(text = strip(other.text, source.id))) }) { notice("Link removed from both notes."); run() }
                }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL)
                results.mount(card, FILL); results.mount(View(this), FILL, dp(Space.S))
            }
        }
    }
    scope.setOnClickListener { everywhere = !everywhere; run() }
    run()
    dialog("Connect to previous notes", ScrollView(this).apply { addView(box) })
}

/** A constant rate, seen happening: dots arrive at the rate, the clock can be played, paused and scrubbed, and the sum is always shown beside it. */
private class Arrivals(private val app: MainActivity) : View(app) {
    var rate = 3.0; var minutes = 6.0; var now = 0.0
        set(v) { field = v.coerceIn(0.0, minutes); contentDescription = "After ${"%.1f".format(field)} minutes, ${count()} visits"; invalidate() }
    fun count() = (rate * now).toLong()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density; val total = (rate * minutes).toInt().coerceIn(0, 400); if (total == 0) return
        val cols = minOf(total, 12); val gap = (width - 2 * d * 8) / cols
        for (i in 0 until total) { p.color = if (i < count()) app.colors.accent else app.colors.rule
            c.drawCircle(d * 8 + gap * (i % cols) + gap / 2, d * 12 + (i / cols) * gap, minOf(gap * .32f, 9 * d), p) }
    }
}

/**
 * Explain with an interactive animation: from the catalog only, never from generated code. A constant rate (the feeder: 3 visits a minute for 6 minutes is
 * 18) with play, pause, a scrubber, editable numbers, the equation beside it and a plain table for screen readers. A curve with dials is Graph.
 */
internal fun MainActivity.animateRate(rate: Double = 3.0, minutes: Double = 6.0) {
    val box = column(); val view = Arrivals(this).apply { this.rate = rate; this.minutes = minutes; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES }
    val sum = label("", Scale.TITLE).apply { ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE) }
    val scrub = SeekBar(this).apply { max = 600; contentDescription = "Minutes passed" }
    val r = field("Visits per minute", rate.toString()).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL }
    val m = field("Minutes", minutes.toString()).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL }
    val table = label("", 13, colors.soft)
    fun show() { sum.text = "visits = ${view.rate.clean()} × ${"%.1f".format(view.now).removeSuffix(".0")} = ${(view.rate * view.now).clean()}  (all ${view.minutes.clean()} minutes: ${(view.rate * view.minutes).clean()})"
        table.text = (0..view.minutes.toInt()).joinToString("\n") { t -> "minute $t: ${(view.rate * t).clean()} visits" } }
    fun set(f: Double) { view.now = f * view.minutes; scrub.progress = (f * 600).toInt(); show() }
    var anim: ValueAnimator? = null
    val play = button("Play") {}
    play.setOnClickListener { if (anim?.isRunning == true) { anim?.pause(); play.text = "Play" } else {
        anim?.cancel(); val start = scrub.progress / 600f
        anim = ValueAnimator.ofFloat(if (start >= 1f) 0f else start, 1f).apply { duration = (6000 * (1 - start.coerceAtMost(.99f))).toLong(); addUpdateListener { set((it.animatedValue as Float).toDouble()) }; start() }; play.text = "Pause" } }
    scrub.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) { anim?.cancel(); play.text = "Play"; view.now = p / 600.0 * view.minutes; show() } }
        override fun onStartTrackingTouch(s: SeekBar) {}
        override fun onStopTrackingTouch(s: SeekBar) {}
    })
    r.doAfterTextChanged { it.toString().toDoubleOrNull()?.takeIf { v -> v >= 0 && v <= 60 }?.let { v -> view.rate = v; view.invalidate(); show() } }
    m.doAfterTextChanged { it.toString().toDoubleOrNull()?.takeIf { v -> v > 0 && v <= 60 }?.let { v -> view.minutes = v; view.now = view.now; show() } }
    box.mount(row().apply { mount(r, 0, WRAP, 1f); mount(m, 0, WRAP, 1f) }, FILL)
    box.mount(view, FILL, dp(220)); box.mount(scrub, FILL); box.mount(row().apply { mount(play) }, FILL); box.mount(sum, FILL)
    box.mount(label("Table", Scale.CAPTION, colors.soft), FILL); box.mount(table, FILL)
    set(1.0)
    dialog("Visits at a constant rate", ScrollView(this).apply { addView(box) }).setOnDismissListener { anim?.cancel() }
}
private fun Double.clean() = if (this % 1.0 == 0.0) toLong().toString() else "%.2f".format(this).trimEnd('0').trimEnd('.')

/** The words of each page of a note: typed text for a draft, page text for a paper, and the words read from the handwriting on each page. */
internal fun Doc.pageWords(): List<String> = (0 until maxOf(1, pages)).map { p ->
    listOfNotNull(if (p == 0 && kind == Kind.DRAFT) text else null, pageText.getOrNull(p), strokes.filter { it.page == p }.map { it.transcript }.filter { it.isNotBlank() }.joinToString("\n").ifBlank { null })
        .joinToString("\n") }

/** Organize my notebook: an index of every page once, under the headings written on them; untitled pages stay visible; duplicates are flagged, never removed. */
internal fun MainActivity.organizeNotebook(source: Doc = doc) {
    val index = folio.work.Shapes.organize(source.pageWords()); val box = column()
    fun at(e: folio.work.Shapes.Entry) = "folio://doc/${source.id}" + (source.pageIds.getOrNull(e.page)?.let { "#$it" } ?: "")
    box.mount(label("Every page of “${source.title}” appears once, in its own order within each heading, with the links written on it. Nothing is moved or deleted until you keep the index.", Scale.SMALL, colors.soft), FILL)
    for (s in index) { box.mount(label(s.title, Scale.CONTROL), FILL)
        for (e in s.pages) { box.mount(button("Page ${e.page + 1}" + (e.heading?.let { " · $it" } ?: "") + (e.duplicateOf?.let { " · same words as page ${it + 1}" } ?: "")) { sheets.lastOrNull()?.dismiss(); open(source, target = e.page) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL)
            if (e.links.isNotEmpty()) box.mount(label("Links on this page: " + e.links.joinToString { l -> store.get(l.removePrefix("folio://doc/").substringBefore('#'))?.title ?: l }, 12, colors.soft), FILL) } }
    box.mount(primary("Keep the index as a note") { work({ store.save(Doc(title = "Index · ${source.title}".take(120), kind = Kind.DRAFT, project = source.project, localOnly = source.localOnly,
        text = "Index of ${source.title}\n\n" + index.joinToString("\n\n") { s -> "## ${s.title}\n" + s.pages.joinToString("\n") { e -> "- Page ${e.page + 1}${e.heading?.let { " · $it" } ?: ""}${e.duplicateOf?.let { " (same words as page ${it + 1})" } ?: ""} · ${at(e)}" +
            e.links.joinToString("") { "\n  - links to $it" } } } + "\n")) }) { notice("Index kept as a new note.") } }, FILL)
    dialog("Organize this notebook", ScrollView(this).apply { addView(box) })
}
/** Make this look professional: a clean copy with visible headings, proved to keep every word in order; the copy carries the original's ink and figures. */
internal fun MainActivity.makeProfessional(source: Doc = doc) {
    if (source.kind != Kind.DRAFT || source.text.isBlank()) return organizeNotebook(source).also { notice("Handwriting and fixed pages are not reflowed. Here is an outline of the pages instead.") }
    val clean = folio.work.Shapes.professional(source.text); val ok = folio.work.Shapes.keepsEveryWord(source.text, clean)
    val heads = clean.lines().count { it.startsWith("#") } - source.text.lines().count { it.trim().startsWith("#") }
    val box = column()
    box.mount(label(if (ok) "Every word is kept, in the same order. " + (if (heads > 0) "$heads heading${if (heads == 1) "" else "s"} made visible; " else "") + "spacing and list markers tidied. Ink and figures come with the copy." else "The copy would change words, so it is not offered.", Scale.SMALL, if (ok) colors.soft else colors.accent), FILL)
    box.mount(label(clean.take(4000), 15), FILL)
    if (ok) box.mount(primary("Keep as a copy") { work({ store.save(source.copy(id = folio.uid(), title = "${source.title} · clean copy".take(120), text = clean, pinned = false)) }) { notice("Kept as a new note. The original is unchanged.") } }, FILL)
    dialog("Make this look professional", ScrollView(this).apply { addView(box) })
}

/** A saved deck: one Folio made, read back so it can be changed and presented again. */
private fun Doc.isDeck() = kind == Kind.DRAFT && folio.work.Shapes.isDeck(text)

/** Turn this into a presentation: editable slides with their source, reordered, kept, reopened and changed; nothing written that the note does not say. */
internal fun MainActivity.makePresentation(source: Doc = doc) {
    if (source.pageWords().size > 1) return presentationRun(source)
    val reopened = source.isDeck()
    val slides = (if (reopened) folio.work.Shapes.readDeck(source.text) else folio.work.Shapes.deck(source.studyText(), source = "${source.title} · folio://doc/${source.id}")).toMutableList()
    if (slides.isEmpty()) return notice("There are no words to make slides from yet.")
    var deck = source
    val box = column()
    fun draw() { box.removeAllViews()
        box.mount(label(if (reopened) "${slides.size} slides from this saved deck. Change, move or present them." else "${slides.size} slides from the headings of “${source.title}”. Change any line.", Scale.SMALL, colors.soft), FILL)
        slides.toList().forEachIndexed { i, s -> val t = field("Slide title", s.title).apply { contentDescription = "Slide ${i + 1} title" }; val p = field("Points, one per line", s.points.joinToString("\n"), multi = true)
            t.doAfterTextChanged { e -> slides[i] = slides[i].copy(title = e.toString()) }; p.doAfterTextChanged { e -> slides[i] = slides[i].copy(points = e.toString().lines().filter { it.isNotBlank() }) }
            box.mount(row().apply { mount(label("Slide ${i + 1}", 12, colors.soft), 0, WRAP, 1f)
                mount(button("↑") { folio.work.Shapes.moved(slides, i, up = true)?.let { slides.clear(); slides += it; draw() } }.apply { contentDescription = "Move slide ${i + 1} up" })
                mount(button("↓") { folio.work.Shapes.moved(slides, i, up = false)?.let { slides.clear(); slides += it; draw() } }.apply { contentDescription = "Move slide ${i + 1} down" }) }, FILL)
            box.mount(t, FILL); box.mount(p, FILL)
            if (s.notes.isNotBlank()) box.mount(label("Notes (kept off the slide so it stays readable): ${s.notes.take(200)}", 12, colors.soft), FILL)
            if (s.source.isNotBlank()) box.mount(label("Source: ${s.source.substringBefore(" · folio://")}", 12, colors.soft), FILL) }
        box.mount(row().apply {
            mount(primary("Present") { present(slides.toList()) })
            if (reopened) mount(button("Save changes") {
                if (doc.id != deck.id || doc.text != deck.text) return@button notice("This deck was changed elsewhere since you opened it here. Nothing was saved over it; close this and open it again.")
                deck = doc.copy(text = folio.work.Shapes.writeDeck(slides)); edit(deck); notice("Deck saved.") })
            else mount(button("Keep the deck") { work({ Doc(title = "Slides · ${source.title}".take(120), kind = Kind.DRAFT, project = source.project, localOnly = source.localOnly, text = folio.work.Shapes.writeDeck(slides)).let { folio.correct.Links.made(source, it, it.text, folio.correct.How.REVIEW, "Slide") }.also { store.save(it) } }) { notice("Deck kept as a new note.") } })
        }, FILL) }
    draw(); dialog("Turn into a presentation", ScrollView(this).apply { addView(box) })
}
private fun MainActivity.present(slides: List<folio.work.Shapes.Slide>) {
    var i = 0; val box = column(); val title = label("", Scale.PAGE, colors.ink, true); val body = label("", Scale.TITLE); val count = label("", 12, colors.soft)
    fun show() { val s = slides[i]; title.text = s.title; body.text = s.points.joinToString("\n") { "•  $it" }; count.text = "${i + 1} of ${slides.size}" }
    box.mount(title, FILL); box.mount(body, FILL); box.mount(count, FILL)
    box.mount(row().apply { mount(button("Back") { if (i > 0) { i--; show() } }); mount(primary("Next") { if (i < slides.lastIndex) { i++; show() } }) }, FILL)
    show(); dialog("Presenting", box)
}

/**
 * Teach me this page: read a passage, hide it, recall the missing word, then see it again with the answer. A wrong try gets a hint, and a different one
 * the next time; then a new question that uses the fact (where the fact allows exact working). Missed ones come back at the end. Built from the page's
 * own sentences; where it has none, it asks for a fact rather than inventing one.
 */
internal fun MainActivity.teachMe(text: String = doc.studyText(), source: Doc = doc) {
    val qs = folio.study.TestMe.make(text, source.id, source.title, folio.study.Level.HARD).filter { it.kind == folio.study.Question.Kind.SHORT }
    if (qs.isEmpty()) return notice("This page has no sentence to learn from yet. Write or select a fact, and Teach me can use it.")
    val queue = ArrayDeque(qs); val box = column(); var missed = 0
    fun step() { box.removeAllViews(); val q = queue.removeFirstOrNull() ?: run { box.mount(label("Done. ${qs.size} ideas, $missed to look at again later.", Scale.TITLE), FILL); return }
        val passage = q.from?.quote ?: q.prompt; var tries = 0
        fun after(right: Boolean) { box.removeAllViews()
            box.mount(label(if (right) "Yes: ${q.answer}." else "It was “${q.answer}”. It will come back at the end.", Scale.TITLE), FILL); box.mount(label(passage, 15, colors.soft), FILL)
            val transfer = folio.study.Transfer.of(passage)
            if (transfer != null) { box.mount(label("Use it", Scale.CAPTION, colors.accent), FILL); box.mount(label(transfer.first, Scale.TITLE), FILL)
                val g = field("Your answer", "").apply { contentDescription = "Transfer answer" }; box.mount(g, FILL)
                box.mount(button("Check") { val ok = folio.study.Words.same(transfer.second, g.text.toString())
                    box.mount(label(if (ok) "Right: ${transfer.second}." else "Not quite: ${transfer.second}. Same rate, more time.", 14, if (ok) colors.ink else colors.accent), FILL) }, FILL) }
            box.mount(primary("Next") { step() }, FILL) }
        box.mount(label("Read", Scale.CAPTION, colors.accent), FILL); box.mount(label(passage, Scale.TITLE), FILL)
        box.mount(primary("Hide it and recall") { box.removeAllViews()
            box.mount(label("Recall", Scale.CAPTION, colors.accent), FILL); box.mount(label(q.prompt, Scale.TITLE), FILL)
            val f = field("The missing word", ""); box.mount(f, FILL); val hint = label("", 14, colors.accent); box.mount(hint, FILL)
            box.mount(primary("Check") { if (folio.study.Words.same(q.answer, f.text.toString())) after(true)
                else if (++tries < 3) hint.text = folio.study.Transfer.hint(q.answer, tries) else { missed++; queue.addLast(q); after(false) } }, FILL)
            box.mount(button("Show the answer") { missed++; queue.addLast(q); after(false) }, FILL) }, FILL) }
    step(); dialog("Teach me this page", ScrollView(this).apply { addView(box) })
}


/** Time got shorter: mark what is done and what was missed; the new plan puts missed chapters first and names what no longer fits. */
private fun MainActivity.lessTime(chapters: List<String>, had: Int) {
    val box = column(); val state = chapters.associateWith { "To do" }.toMutableMap(); val out = column()
    val left = field("Minutes left now", (had / 2).coerceAtLeast(15).toString()).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; contentDescription = "Minutes left now" }
    box.mount(left, FILL)
    for (c in chapters) box.mount(button("$c: To do") {}.also { b -> b.contentDescription = "$c: To do"; b.setOnClickListener {
        state[c] = when (state[c]) { "To do" -> "Done"; "Done" -> "Missed"; else -> "To do" }; b.text = "$c: ${state[c]}"; b.contentDescription = b.text } }, FILL)
    box.mount(primary("Make the new plan") { out.removeAllViews()
        val (plan, dropped) = ExamPlan.reschedule(chapters, state.filterValues { it == "Done" }.keys, state.filterValues { it == "Missed" }.keys, left.text.toString().toIntOrNull() ?: 0)
        var at = 0
        for (b in plan) { out.mount(label("${at}–${at + b.minutes} min · ${b.what}", 15, if (b.kind == Block.Kind.BREAK) colors.soft else colors.ink), FILL); at += b.minutes }
        if (plan.isEmpty()) out.mount(label("Fifteen minutes is the least a plan can use.", 14, colors.accent), FILL)
        if (dropped.isNotEmpty()) out.mount(label("Did not fit: " + dropped.joinToString() + ". Study them after, or add time.", 14, colors.accent), FILL) }, FILL)
    box.mount(out, FILL)
    dialog("Less time now", ScrollView(this).apply { addView(box) })
}

/** A tank emptying at a constant rate, seen happening: the level falls, the clock can be played and scrubbed, and the sum is always beside it. */
private class Tank(private val app: MainActivity) : View(app) {
    var start = 60.0; var rate = 4.0; var now = 0.0
        set(v) { field = v.coerceIn(0.0, empty()); contentDescription = "After ${"%.1f".format(field)} minutes, ${level().clean()} litres left"; invalidate() }
    fun empty() = if (rate <= 0) 60.0 else start / rate
    fun level() = (start - rate * now).coerceAtLeast(0.0)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density; val w = width * .4f; val left = (width - w) / 2; val top = 12 * d; val bottom = height - 12 * d
        p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; p.color = app.colors.rule; c.drawRect(left, top, left + w, bottom, p)
        p.style = Paint.Style.FILL; p.color = app.colors.accent
        val f = if (start > 0) (level() / start).toFloat() else 0f; c.drawRect(left + 2 * d, bottom - (bottom - top) * f, left + w - 2 * d, bottom - 2 * d, p)
    }
}
internal fun MainActivity.animateTank(start: Double = 60.0, rate: Double = 4.0) {
    val box = column(); val view = Tank(this).apply { this.start = start; this.rate = rate; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES }
    val sum = label("", Scale.TITLE).apply { ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE) }
    val scrub = SeekBar(this).apply { max = 600; contentDescription = "Minutes passed" }; val table = label("", 13, colors.soft)
    val s0 = field("Litres at the start", start.clean()).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; contentDescription = "Litres at the start" }
    val r0 = field("Litres per minute", rate.clean()).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; contentDescription = "Litres per minute" }
    fun show() { sum.text = "level = ${view.start.clean()} − ${view.rate.clean()} × ${"%.1f".format(view.now).removeSuffix(".0")} = ${view.level().clean()} litres  (empty after ${view.empty().clean()} minutes)"
    }
    // At most sixty lines, however slowly it empties, and only when a number changes: not at every step of the animation.
    fun tabulate() { val end = view.empty(); table.text = (if (end <= 60) (0L..end.toLong()).toList() else (0..60).map { Math.round(end * it / 60) }.distinct())
        .joinToString("\n") { t -> "minute $t: ${(view.start - view.rate * t).coerceAtLeast(0.0).clean()} litres" } }
    fun set(f: Double) { view.now = f * view.empty(); scrub.progress = (f * 600).toInt(); show() }
    var anim: ValueAnimator? = null; val play = button("Play") {}
    play.setOnClickListener { if (anim?.isRunning == true) { anim?.pause(); play.text = "Play" } else { anim?.cancel(); val from = scrub.progress / 600f
        anim = ValueAnimator.ofFloat(if (from >= 1f) 0f else from, 1f).apply { duration = (6000 * (1 - from.coerceAtMost(.99f))).toLong(); addUpdateListener { set((it.animatedValue as Float).toDouble()) }; start() }; play.text = "Pause" } }
    scrub.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(sb: SeekBar, p: Int, user: Boolean) { if (user) { anim?.cancel(); play.text = "Play"; view.now = p / 600.0 * view.empty(); show() } }
        override fun onStartTrackingTouch(sb: SeekBar) {}
        override fun onStopTrackingTouch(sb: SeekBar) {} })
    s0.doAfterTextChanged { it.toString().toDoubleOrNull()?.takeIf { v -> v > 0 && v <= 10000 }?.let { v -> view.start = v; view.now = view.now; show(); tabulate() } }
    r0.doAfterTextChanged { it.toString().toDoubleOrNull()?.takeIf { v -> v >= 0.001 && v <= 1000 }?.let { v -> view.rate = v; view.now = view.now; show(); tabulate() } }
    box.mount(row().apply { mount(s0, 0, WRAP, 1f); mount(r0, 0, WRAP, 1f) }, FILL)
    box.mount(view, FILL, dp(220)); box.mount(scrub, FILL); box.mount(row().apply { mount(play) }, FILL); box.mount(sum, FILL)
    box.mount(label("Table", Scale.CAPTION, colors.soft), FILL); box.mount(table, FILL)
    set(0.0); tabulate()
    dialog("A tank emptying at a constant rate", ScrollView(this).apply { addView(box) }).setOnDismissListener { anim?.cancel() }
}
