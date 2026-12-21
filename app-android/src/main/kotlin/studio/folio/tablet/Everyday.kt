package studio.folio.tablet

import android.view.Gravity
import android.view.View
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import folio.Doc
import folio.Kind
import folio.find.Detail
import folio.find.Passage
import folio.tasks.Checklist
import folio.tasks.Row
import folio.tasks.Status

private const val CHECKLIST_HEAD = "Checklist from this page"

/**
 * Make checklist: rows from the selected words, each with the words it came from, reviewed before anything is kept. Questions and instructions not to
 * do something are shown but never added. Keep adds the rows once, as one step Undo takes back; a second run over the same page keeps what was kept and
 * offers only what is new. Nothing is sent, scheduled or messaged.
 */
internal fun MainActivity.makeChecklist(text: String, source: Doc) {
    if (text.isBlank()) return notice("There are no words to make a checklist from yet. Convert the handwriting to text first (More › Transcribe), or type them.")
    val fresh = Checklist.from(text)
    // Which source sentences were kept before, by a stable identity of their words: an edited row stays kept and is never offered again.
    fun idOf(r: Row) = r.sources.first().lowercase().filter(Char::isLetterOrDigit).hashCode().toString(36)
    // Kept in this note: only while its checklist is still there (Undo takes both away). Kept as a separate note: while that note is there.
    val keptIds = if (source.kind == Kind.PDF || source.text.contains(CHECKLIST_HEAD) || store.list().any { it.title == "Checklist · ${source.title}".take(120) && !it.deleted })
        prefs.getStringSet("checklist.${source.id}", emptySet()).orEmpty() else emptySet()
    val kept = fresh.filter { idOf(it) in keptIds && it.status != Status.QUESTION && it.status != Status.PROHIBITED }
    val rows = fresh.filter { idOf(it) !in keptIds }.toMutableList()
    val box = column()
    fun draw() {
        box.removeAllViews()
        box.mount(label(if (kept.isEmpty()) "Made on this tablet from your words. Check each row, then Keep." else "${kept.size} rows were kept here before and stay as they are. ${rows.count { it.status != Status.QUESTION && it.status != Status.PROHIBITED }} new rows.",
            Scale.SMALL, colors.soft), FILL)
        rows.toList().forEachIndexed { i, r ->
            val card = column().apply { background = round(colors.inset, 16); setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.S)) }
            card.mount(label(r.status.says + (r.change?.let { " · $it" } ?: ""), 12, if (r.status == Status.QUESTION || r.status == Status.PROHIBITED) colors.soft else colors.accent), FILL)
            if (r.status == Status.QUESTION || r.status == Status.PROHIBITED) card.mount(label("${r.action} — not added as a task", 14, colors.soft), FILL)
            else {
                val action = field("What is to be done", r.action).apply { contentDescription = "Row ${i + 1}, what is to be done" }
                val owner = field("Who, if the page says", r.owner.orEmpty()).apply { contentDescription = "Row ${i + 1}, who" }
                val due = field("When, as written", r.due.orEmpty()).apply { contentDescription = "Row ${i + 1}, when" }
                action.doAfterTextChanged { e -> rows.getOrNull(i)?.let { rows[i] = it.copy(action = e.toString()) } }
                owner.doAfterTextChanged { e -> rows.getOrNull(i)?.let { rows[i] = it.copy(owner = e.toString().ifBlank { null }) } }
                due.doAfterTextChanged { e -> rows.getOrNull(i)?.let { rows[i] = it.copy(due = e.toString().ifBlank { null }) } }
                card.mount(action, FILL); card.mount(owner, FILL); card.mount(due, FILL)
                card.mount(row().apply {
                    mount(button(if (r.status == Status.COMPLETED) "Mark not done" else "Mark done") { rows[i] = rows[i].copy(status = if (r.status == Status.COMPLETED) Status.PROPOSED else Status.COMPLETED); draw() })
                    mount(button("Remove row") { rows.removeAt(i); draw() })
                }, FILL)
            }
            card.mount(label("From: “${r.sources.joinToString(" … ").take(200)}”", 12, colors.soft), FILL)
            box.mount(card, FILL); box.mount(View(this), FILL, dp(Space.S))
        }
        box.mount(primary("Keep") {
            val keep = rows.filter { it.status != Status.QUESTION && it.status != Status.PROHIBITED && it.action.isNotBlank() }
            if (keep.isEmpty()) return@primary notice("There is nothing to keep.")
            val lines = Checklist.write(keep)
            prefs.edit().putStringSet("checklist.${source.id}", keptIds + keep.map(::idOf)).apply()
            if (source.id == doc.id && source.kind != Kind.PDF) {
                // One edit, so one Undo takes it all back.
                val now = doc
                edit(now.copy(text = if (now.text.contains(CHECKLIST_HEAD)) now.text.trimEnd() + "\n" + lines + "\n" else now.text.trimEnd() + "\n\n$CHECKLIST_HEAD\n" + lines + "\n"))
                linkMade(source, source.id, lines, folio.correct.How.COPY, "Checklist row")
                notice("Kept ${keep.size} rows in this note. Undo takes them back.")
            } else work({ Doc(title = "Checklist · ${source.title}".take(120), kind = Kind.DRAFT, project = source.project, localOnly = source.localOnly,
                text = "$CHECKLIST_HEAD\nMade on this tablet from “${source.title}”.\n\n$lines\n").also { store.save(it) } }) { made -> linkMade(source, made.id, lines, folio.correct.How.COPY, "Checklist row"); notice("Kept ${keep.size} rows as a new note.") }
            sheets.lastOrNull()?.dismiss()
        }, FILL)
    }
    draw()
    dialog("Make checklist", ScrollView(this).apply { addView(box) })
}

/**
 * Find the detail I remember, then take me to it. Exact passages first, in the scope the person chose (this note, or all notes when they widen it), with
 * amounts read as numbers, any "4k" interpretation shown, disagreement said first, the order only as the notes date it, and each passage one tap away.
 * Search and answer are separate: no model is asked here.
 */
internal fun MainActivity.findDetail(start: String = "", from: Doc = doc) {
    val box = column(); val results = column(); var all = false
    val query = field("What do you remember? For example “hotel price before it changed”", start).apply { contentDescription = "What to find" }
    val scope = button("") {}
    box.mount(query, FILL); box.mount(scope, FILL); box.mount(results, FILL)
    fun passages(docs: List<Doc>) = docs.filter { !it.deleted }.flatMap { d ->
        listOfNotNull(d.text.takeIf { it.isNotBlank() }?.let { Passage(d.id, d.title, it) }) +
            d.pageText.mapIndexedNotNull { i, t -> t.takeIf { it.isNotBlank() }?.let { Passage(d.id, d.title, it, i) } } +
            d.strokes.map { it.transcript }.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { listOf(Passage(d.id, d.title, it.joinToString("\n"))) }.orEmpty()
    }
    fun run() {
        val q = query.text.toString().trim(); scope.text = if (all) "Searching all notes · tap to search only “${from.title}”" else "Searching “${from.title}” · tap to search all notes"
        results.removeAllViews(); if (q.isBlank()) return
        work({ Detail.search(q, passages(if (all) store.list() else listOf(store.get(from.id) ?: from))) }) { f ->
            results.removeAllViews()
            if (f.interpretations.isNotEmpty()) results.mount(label("Read as: " + f.interpretations.joinToString("; "), 13, colors.soft), FILL)
            if (f.hits.isEmpty()) { results.mount(label(if (all) "No matching text in your notes. Pages that are pictures or not read yet are not searched." else "Nothing matches in this note. Search all notes to look further.", Scale.SMALL, colors.soft), FILL); return@work }
            val verdict = folio.find.Quotes.compare(f.hits)
            if (f.disagree && (verdict == null || verdict is folio.find.Quotes.Change)) results.mount(label("These passages give different amounts" + (if (f.ordered != null) ", in the order the notes date them:" else ". The notes do not say which came first.") , Scale.BODY).apply { ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE) }, FILL)
            // Whether the quotes are the same thing, and only then what changed; never a difference across places, currencies, bases or unknown order.
            when (val v = verdict) {
                is folio.find.Quotes.Change -> results.mount(label("Same place, ${v.from.basis.says}: ${v.from.amount} → ${v.to.amount}" + (if (v.from.basis != v.to.basis) " (${v.to.basis.says})" else "") +
                    ". Per night ${if (v.perNight.value.signum() < 0) "down" else "up"} ${folio.find.Amount(v.perNight.value.abs(), v.perNight.currency)}" +
                    (v.total?.let { t -> " · for ${v.nights} nights ${folio.find.Amount(t.value.abs(), t.currency)}" } ?: "") + ". Taxes only where written.", 14, colors.accent), FILL)
                is folio.find.Quotes.Choose -> results.mount(label(v.why + " No difference is worked out until you do.", 14, colors.accent), FILL)
                is folio.find.Quotes.Apart -> results.mount(label(v.why, 14, colors.accent), FILL)
                null -> {}
            }
            // Every passage with an amount is shown, even past the usual twelve: a conflict is never hidden below the cut.
            val priced = f.hits.filter { it.amounts.isNotEmpty() }
            for (h in (f.ordered ?: emptyList()) + priced.filter { f.ordered?.contains(it) != true } + f.hits.filter { it.amounts.isEmpty() }.take(12)) {
                val card = column().apply { background = round(colors.inset, 16); setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.S)) }
                card.mount(label("${h.passage.title}${h.passage.page?.let { ", page ${it + 1}" } ?: ""}${h.written?.let { " · dated $it in the note" } ?: ""}", 12, colors.soft), FILL)
                card.mount(label("“${h.sentence}”", 15), FILL)
                if (h.amounts.isNotEmpty()) card.mount(label("Amount: " + h.amounts.joinToString(", "), 13, colors.accent), FILL)
                card.mount(label("Matched: " + h.matched.joinToString(", "), 12, colors.soft), FILL)
                card.mount(button("Open where it is written") { val d = store.get(h.passage.doc) ?: return@button
                    open(d, target = h.passage.page) { if (d.text.contains(h.sentence)) { val at = d.text.indexOf(h.sentence); locateText(at, at + h.sentence.length) } } }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL)
                results.mount(card, FILL); results.mount(View(this), FILL, dp(Space.S))
            }
        }
    }
    scope.setOnClickListener { all = !all; run() }
    query.doAfterTextChanged { run() }
    run()
    dialog("Find in my notes", ScrollView(this).apply { addView(box) })
}
