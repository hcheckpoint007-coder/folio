package studio.folio.tablet

import android.widget.CheckBox
import android.widget.ScrollView
import folio.Doc
import folio.Kind
import folio.correct.Anchor
import folio.correct.How
import folio.correct.Quantities
import folio.correct.Ripple
import folio.correct.Totals
import folio.correct.Use
import folio.correct.UseBook
import folio.uid
import java.io.File

/** The uses of this library, beside its notes. The practice library has its own, so practice never reaches real notes. */
internal val MainActivity.useBook get() = UseBook(File(store.root, "links/uses.json"))

/** The handwriting of a note, one line per stroke group as it was read, in writing order. */
internal fun Doc.inkLines(): List<Pair<String, String>> = strokes.filter { it.group != null && it.transcript.isNotBlank() }.groupBy { it.group!! }
    .entries.sortedBy { e -> e.value.minOf { it.order } }.map { e -> e.key to e.value.first().transcript.trim() }
/** The words whose numbers can be corrected: the handwriting as read, then the typed text. */
internal fun Doc.numberText(): String = (inkLines().map { it.second } + text).joinToString("\n")
/** [this] with its number text replaced: handwriting lines go back into their strokes' transcripts, never into the ink itself. */
internal fun Doc.withNumberText(t: String): Doc {
    val ink = inkLines(); val lines = t.lines(); if (lines.size < ink.size) return this
    val read = ink.mapIndexed { i, (g, old) -> g to (old to lines[i]) }.toMap()
    return copy(strokes = strokes.map { s -> read[s.group]?.let { (old, new) -> if (s.transcript.trim() == old && old != new) s.copy(transcript = new) else s } ?: s },
        text = lines.drop(ink.size).joinToString("\n"))
}
private fun Doc.isInkLine(line: Int) = line < inkLines().size

private fun bare(l: String) = l.trim().removePrefix("- [ ] ").removePrefix("- [x] ").removePrefix("- ").removePrefix("Q: ").removePrefix("A: ").substringBefore(" · ").trim()

/**
 * Records what Folio just made from [source] into [target]: for each line of the target made from a line of the source (it is that line, or part of it),
 * each number of the source line that the made line shows. Cards name their source line in “From:”; a card's lines follow that line only.
 */
internal fun MainActivity.linkMade(source: Doc, target: String, made: String, how: How, label: String) {
    val qs = Quantities.of(source.numberText()); if (qs.isEmpty()) return
    val byLine = qs.groupBy { it.line }; val out = ArrayList<Use>()
    fun link(l: String, from: List<Quantities.Q>) { for (q in from) if (Quantities.tokens(l).any { Quantities.same(it.value, q.value) })
        out += Use(uid(), Anchor(source.id, q.key, q.value), target, l, l, how, label) }
    val blocks = if (made.contains("\nFrom: ")) made.split(Regex("\n\\s*\n")) else listOf(made)
    for (b in blocks) {
        val quote = Regex("From: .*“(.*)”").find(b)?.groupValues?.get(1)?.trim()
        for (l in b.lines()) { if (l.startsWith("From: ") || l.startsWith(">") || Quantities.tokens(l).isEmpty()) continue
            val core = bare(l).lowercase(); if (quote == null && (core.length < 4 || core.all { it.isDigit() || it in ".," })) continue
            val lines = byLine.values.map { it to it.first().text.trim().lowercase() }
            val exact = lines.filter { (_, s) -> s == (quote?.lowercase() ?: core) }
            val src = exact.ifEmpty { lines.filter { (_, s) -> if (quote != null) quote.lowercase().contains(s) else s.contains(core) || core.contains(s) } }.map { it.first }
            if (src.size == 1) link(l, src.single()) }   // made from one line only; anything else is not a link
    }
    if (out.isNotEmpty()) useBook.add(out)
}

/** Work out a written plan's total (“15 copies at ₹8 each”) into the note, linked so a corrected quantity recalculates it. */
internal fun MainActivity.workOutTotal(source: Doc = doc) {
    val text = source.numberText(); val qs = Quantities.of(text)
    val found = text.lines().withIndex().mapNotNull { (i, l) -> Totals.find(l)?.let { Triple(i, l, it) } }
    if (found.isEmpty()) return notice("No line here says how many at what price, like “15 copies at ₹8 each”.")
    val (i, _, t) = found.first(); val q = qs.firstOrNull { it.line == i && it.value == t.quantity } ?: return
    if (source.text.lines().any { it == t.line }) return notice("This total is already worked out in the note.")
    edit(source.copy(text = source.text.trimEnd() + "\n" + t.line + "\n"))
    useBook.add(listOf(Use(uid(), Anchor(source.id, q.key, q.value), source.id, t.line, t.field, How.PRODUCT, "Total", factor = t.price, currency = t.currency)))
    notice(t.line)
}

/** The last kept correction, so it can be taken back as one. Lives as long as the app; after a restart the note history still has it. */
private var lastKept: Triple<String, Anchor, List<Ripple.Change>>? = null

/**
 * Correct a number: choose it, say whether the reading was wrong, the plan changed, or it is only a what-if, then review every linked use before
 * anything changes. Only links Folio recorded are followed; the same number written elsewhere stays as it is.
 */
internal fun MainActivity.correctNumber(source: Doc = doc) {
    val text = source.numberText(); val qs = Quantities.of(text); val uses = useBook.all()
    if (qs.isEmpty()) return notice("There is no number on this page to correct.")
    val box = column()
    box.mount(label("Choose the number to correct. Only what Folio made from it is offered for change.", Scale.SMALL, colors.soft), FILL)
    for (q in qs) { val n = uses.count { it.from.doc == source.id && it.from.key == q.key }
        box.mount(button("${q.value}  ·  “${q.text.trim().take(60)}”" + if (n > 0) "  ·  $n linked" else "") { sheets.lastOrNull()?.dismiss(); correctOne(source, q) }
            .apply { gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL; contentDescription = "Correct ${q.value} in ${q.text.trim()}" }, FILL) }
    dialog("Correct a number", ScrollView(this).apply { addView(box) })
}

private fun MainActivity.correctOne(source: Doc, q: Quantities.Q) {
    val ink = source.isInkLine(q.line); val box = column()
    box.mount(label("“${q.text.trim()}”" + if (ink) "\nAs read from your handwriting. The ink stays as you wrote it." else "", Scale.TITLE), FILL)
    val value = field("Correct value", q.value).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; contentDescription = "Correct value" }
    box.mount(value, FILL)
    fun go(kind: String) { val v = value.text.toString().trim()
        if (Quantities.tokens(v).singleOrNull()?.value != v) return notice("Write one number, like 12.")
        if (Quantities.same(v, q.value)) return notice("That is the number already written.")
        sheets.lastOrNull()?.dismiss(); reviewCorrection(source, Anchor(source.id, q.key, q.value), v, kind) }
    box.mount(row().apply {
        if (ink) mount(primary("Fix the reading") { go("reading") }) else mount(primary("Change the plan") { go("plan") })
        mount(button("Try a different value") { go("what-if") })
    }, FILL)
    box.mount(label(if (ink) "Fix the reading corrects how Folio read it. Try a different value only shows what would change." else "Change the plan rewrites this line; history keeps the old one. Try a different value only shows what would change.", 12, colors.soft), FILL)
    dialog("Correct ${q.value}", box)
}

internal fun MainActivity.reviewCorrection(source: Doc, anchor: Anchor, value: String, kind: String, only: Set<String>? = null) {
    val all = useBook.all(); val alive = all.filter { u -> store.get(u.doc)?.let { !it.deleted } == true }
    val plan = Ripple.plan(anchor, value, alive.filter { only == null || it.id in only || it.from.key.startsWith("use:") })
    val gone = all.count { it.from.doc == anchor.doc && it.from.key == anchor.key } - alive.count { it.from.doc == anchor.doc && it.from.key == anchor.key }
    val chosen = plan.changes.filter { !it.needsReview }.map { it.use.id }.toMutableSet()
    val usedLines = plan.changes.filter { it.use.doc == source.id }.map { it.oldLine }.toSet()
    val others = Quantities.of(source.numberText()).count { Quantities.same(it.value, anchor.value) && it.key != anchor.key && it.text !in usedLines }
    val box = column(); val whatIf = kind == "what-if"
    val head = if (plan.changes.isEmpty()) "Nothing Folio made uses this number." else "${plan.changes.size} linked use${if (plan.changes.size == 1) "" else "s"} · Review changes"
    box.mount(label(if (whatIf) "If it were $value: $head" else head, Scale.TITLE), FILL)
    box.mount(label("${anchor.value} → $value" + (if (others > 0) " · the other ${anchor.value}${if (others > 1) "s" else ""} on this page ${if (others > 1) "are" else "is"} not linked and stay${if (others > 1) "" else "s"} as written" else ""), Scale.SMALL, colors.soft), FILL)
    if (gone > 0 || plan.unreachable.isNotEmpty()) box.mount(label("${gone + plan.unreachable.size} earlier use${if (gone + plan.unreachable.size == 1) " is" else "s are"} no longer there or no longer match, so not shown.", 12, colors.accent), FILL)
    if (plan.cycle) box.mount(label("Some links lead back to themselves; each use is shown once.", 12, colors.accent), FILL)
    // Worked-out changes first (a recalculated total, a row that copies the number), wording to review after.
    for (c in plan.changes.sortedBy { it.needsReview }) {
        val card = column().apply { background = round(colors.inset, 14); setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.S)) }
        val target = store.get(c.use.doc)
        card.mount(row().apply {
            if (!whatIf) mount(CheckBox(this@reviewCorrection).apply { isChecked = c.use.id in chosen; contentDescription = "Keep the change to ${c.use.label}"
                setOnCheckedChangeListener { _, on -> if (on) chosen += c.use.id else chosen -= c.use.id } })
            mount(label(c.use.label + (target?.let { if (it.id == source.id) " · this note" else " · ${it.title}" } ?: ""), Scale.CONTROL), 0, WRAP, 1f)
        }, FILL)
        fun shown(t: String) = t.trim().removePrefix("- [ ] ").removePrefix("- [x] ").removePrefix("- ")
        card.mount(label("Was: ${shown(c.oldField)}", 14, colors.soft), FILL); card.mount(label("Now: ${shown(c.newField)}", 15), FILL)
        card.mount(label(c.reason + if (c.needsReview) " Left unticked: it stays flagged until you look." else "", 12, if (c.needsReview) colors.accent else colors.soft), FILL)
        if (target != null) card.mount(button("Open where it is") { sheets.toList().forEach { it.dismiss() }; open(target) }.apply { gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL }, FILL)
        box.mount(card, FILL); box.mount(android.view.View(this), FILL, dp(Space.S))
    }
    if (whatIf) { box.mount(label("Nothing has changed. This was only a what-if.", 12, colors.soft), FILL); dialog("Try a different value", ScrollView(this).apply { addView(box) }); return }
    box.mount(label("Undo takes back the corrected number and every change you keep here, as one step.", 12, colors.soft), FILL)
    box.mount(primary("Keep selected") { keepCorrection(source, anchor, value, kind, plan, chosen.toSet(), only) }, FILL)
    dialog("Correct ${anchor.value} to $value", ScrollView(this).apply { addView(box) })
}

private fun MainActivity.keepCorrection(source: Doc, anchor: Anchor, value: String, kind: String, plan: Ripple.Plan, chosen: Set<String>, only: Set<String>?) {
    val fresh = (store.get(source.id) ?: return).let { if (it.id == doc.id) doc else it }
    // The number itself, unless it was already corrected and only its uses are being reviewed.
    val now = Quantities.find(fresh.numberText(), anchor.key)
    val newSource = when { now == null -> return notice("That number is no longer on the page. Nothing was changed.")
        Quantities.same(now.value, anchor.value) -> fresh.withNumberText(Quantities.retext(fresh.numberText(), anchor.key, value)!!)
        Quantities.same(now.value, value) -> fresh
        else -> return notice("That number now reads ${now.value}. Nothing was changed; correct it again.") }
    val ids = plan.changes.map { it.use.doc }.toSet() - source.id
    val docs = (ids.mapNotNull { store.get(it) } + newSource).associateBy { it.id }
    val texts = docs.mapValues { (_, d) -> d.text }
    when (val r = Ripple.apply(texts, plan, chosen, useBook.all())) {
        is Ripple.Conflict -> { sheets.lastOrNull()?.dismiss()
            notice("${r.stale.joinToString { it.use.label }} changed since you looked. Nothing was applied; review again.")
            reviewCorrection(newSource.takeIf { it === fresh } ?: fresh, anchor, value, kind, only) }
        is Ripple.Applied -> {
            val kept = plan.changes.filter { it.use.id in chosen }
            for ((id, t) in r.texts) { val d = docs.getValue(id).copy(text = t); if (id == doc.id) edit(d) else work({ store.save(d) }) {} }
            useBook.put(r.uses); lastKept = Triple(source.id, anchor, kept)
            sheets.lastOrNull()?.dismiss()
            val left = plan.changes.size - kept.size
            val box = column()
            box.mount(label("${anchor.value} is now $value. Kept ${kept.size} change${if (kept.size == 1) "" else "s"}" + if (left > 0) "; $left left flagged for review. Catch me up brings them back." else ".", Scale.TITLE), FILL)
            box.mount(primary("Undo") { undoCorrection() }, FILL)
            dialog("Corrected", box)
        }
    }
}

/** Takes back the last kept correction: the number and the kept changes, leaving any writing made since. */
internal fun MainActivity.undoCorrection() {
    val (src, anchor, kept) = lastKept ?: return notice("There is no correction to take back.")
    val ids = kept.map { it.use.doc }.toSet() + src; val docs = ids.mapNotNull { id -> if (id == doc.id) doc else store.get(id) }.associateBy { it.id }
    val (back, missed) = Ripple.undo(docs.mapValues { it.value.text }, kept)
    for ((id, t) in back) { val d = docs.getValue(id); if (d.text == t && id != src) continue
        val restored = if (id == src) d.copy(text = t).let { s -> Quantities.retext(s.numberText(), anchor.key, anchor.value)?.let(s::withNumberText) ?: s } else d.copy(text = t)
        if (id == doc.id) edit(restored) else work({ store.save(restored) }) {} }
    useBook.put(useBook.all().map { u -> kept.firstOrNull { it.use.id == u.id }?.use ?: u })
    lastKept = null; sheets.lastOrNull()?.dismiss()
    notice(if (missed.isEmpty()) "Taken back." else "Taken back, except ${missed.size} line${if (missed.size == 1) "" else "s"} written over since.")
}

/** Uses left for review after a correction of [d]'s numbers, for Catch me up. */
internal fun MainActivity.flaggedFor(d: Doc) = useBook.all().filter { it.review && (it.from.doc == d.id || it.doc == d.id) }
