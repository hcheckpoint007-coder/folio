package studio.folio.desktop

import folio.Doc
import folio.Kind
import folio.compute.Algebra
import folio.compute.Written
import folio.correct.*
import folio.correct.Said
import folio.find.*
import folio.resume.*
import folio.study.*
import folio.tasks.Checklist
import folio.tasks.Status
import folio.work.MindMap
import folio.work.Shapes
import java.io.File
import kotlinx.serialization.json.*

/**
 * The offline workflows for the Mac, on the same shared code as the tablet. Each call describes a whole sheet (words, fields, ticks, buttons) from the notes
 * as they are now and what was typed; the Mac only draws it and sends back what was pressed. So nothing here remembers, and nothing is written except by
 * a button that says so.
 */
internal class Flows(private val root: File, private val get: (String) -> Doc?, private val list: () -> List<Doc>, private val linked: () -> List<Doc>,
    private val headId: (String) -> String?, private val history: (String) -> List<folio.Revision>,
    /** Saves changed notes as one step, and new notes; returns what the app needs to refresh and offer Undo. */ private val save: (List<Doc>, Doc?) -> JsonObject) {
    private val book = UseBook(File(root, "links/uses.json")); private val places = Places(File(root, "links/places.json"))
    private val correcting = Correcting(get, linked, book)

    private class Sheet(val title: String) { val rows = ArrayList<JsonObject>(); var result: JsonObject? = null
        fun put(kind: String, build: JsonObjectBuilder.() -> Unit) { rows += buildJsonObject { put("kind", kind); build() } }
        fun title(t: String) = put("text") { put("text", t); put("style", "title") }
        fun text(t: String) = put("text") { put("text", t); put("style", "body") }
        fun soft(t: String) = put("text") { put("text", t); put("style", "soft") }
        fun accent(t: String) = put("text") { put("text", t); put("style", "accent") }
        fun field(key: String, label: String, value: String, multi: Boolean = false) = put("field") { put("key", key); put("label", label); put("value", value); put("multi", multi) }
        fun check(key: String, label: String, on: Boolean) = put("check") { put("key", key); put("label", label); put("on", on) }
        fun button(label: String, flow: String, primary: Boolean = false, vararg set: Pair<String, String>) = put("button") { put("label", label); put("flow", flow); put("primary", primary); putJsonObject("set") { set.forEach { put(it.first, it.second) } } }
        fun open(label: String, id: String, page: Int = 0, offset: Int? = null) = put("open") { put("label", label); put("id", id); put("page", page); offset?.let { put("offset", it) } }
        fun json() = buildJsonObject { put("title", title); putJsonArray("rows") { rows.forEach { add(it) } }; result?.let { r -> r.forEach { (k, v) -> put(k, v) } } }
    }

    companion object { val NAMES = listOf("catch" to "Catch Me Up", "correct" to "Correct a Number…", "total" to "Work Out the Total", "checklist" to "Make Checklist…", "find" to "Find in My Notes…",
        "organize" to "Organize This Notebook…", "teach" to "Teach Me This Page…", "clean" to "Make This Look Professional…", "slides" to "Turn into a Presentation…", "check" to "Check My Work…",
        "exam" to "Prepare for the Exam…", "connect" to "Connect to Previous Notes…", "rate" to "Explain with an Animation…", "map" to "Mind Map…", "cards" to "Change These Cards…")
        fun pageWords(d: Doc): List<String> = (0 until maxOf(1, d.pages)).map { p -> listOfNotNull(if (p == 0 && d.kind != Kind.PDF) d.text else null, d.pageText.getOrNull(p),
            d.strokes.filter { it.page == p }.map { it.transcript }.filter { it.isNotBlank() }.joinToString("\n")).filter { it.isNotBlank() }.joinToString("\n") }
        fun words(d: Doc) = pageWords(d).filter { it.isNotBlank() }.joinToString("\n") }

    /** Where a note was left; the first time also what to compare with later. */
    fun left(id: String, page: Int, offset: Int?) { val d = get(id) ?: return; val was = places.of(id)
        places.put(Checkpoint(id, was?.revision ?: headId(id), page, offset, was?.goal, System.currentTimeMillis(), d.pageIds.getOrNull(page), d.strokes.filter { it.page == page && it.group != null }.maxByOrNull { it.order }?.group)) }

    fun run(name: String, id: String, p: Map<String, String>): JsonObject {
        val d = get(id)?.takeIf { !it.deleted } ?: throw Refused("This note is no longer in the library.", "missing"); val s = Sheet(NAMES.toMap()[name]?.trimEnd('…') ?: name)
        if (book.all().isNotEmpty()) { val moved = correcting.moveOld(); if (moved.isNotEmpty()) save(moved, null); book.retire() }
        try { when (name) {
            "catch" -> catchUp(s, d, p); "correct" -> correct(s, d, p); "undoCorrection" -> undo(s); "total" -> { val made = Links.total(d); s.result = save(listOf(made), null); s.title(made.text.trimEnd().lines().last()) }
            "checklist" -> checklist(s, d, p); "find" -> find(s, d, p); "organize" -> organize(s, d, p); "teach" -> teach(s, d, p); "clean" -> clean(s, d, p); "slides" -> slides(s, d, p); "check" -> check(s, d)
            "exam" -> exam(s, d, p); "connect" -> connect(s, d, p); "rate" -> rate(s, d, p); "map" -> map(s, d, p); "cards" -> cards(s, d, p)
            else -> throw Refused("Unknown workflow $name", "request") } }
        catch (e: Said) { s.rows.clear(); s.title(e.message!!) } catch (e: Correcting.Stale) { s.accent(e.message!!); s.button("Look again", "correct", true, "step" to "review") }
        return s.json()
    }
    private fun new(from: Doc, title: String, text: String) = Doc(title = title.take(120), kind = Kind.DRAFT, project = from.project, localOnly = from.localOnly, text = text)

    private fun bare(t: String) = t.trim().removePrefix("- [ ] ").removePrefix("- [x] ").removePrefix("- ")
    private fun correct(s: Sheet, d: Doc, p: Map<String, String>) {
        val key = p["key"]; val links = correcting.links(); val qs = Quantities.of(Links.numbers(d))
        if (key == null) { if (qs.isEmpty()) throw Said("There is no number on this page to correct.")
            s.soft("Choose the number to correct. Only what Folio made from it is offered for change.")
            for (q in qs) { val n = links.count { it.from.doc == d.id && it.from.key == q.key }; s.button("${q.value}  ·  “${q.text.trim().take(60)}”" + if (n > 0) "  ·  $n linked" else "", "correct", false, "key" to q.key, "was" to q.value) }
            if (book.kept() != null) s.button("Take Back the Last Correction", "undoCorrection"); return }
        val q = qs.firstOrNull { it.key == key } ?: throw Said("That number is no longer on the page. Nothing was changed."); val was = p["was"] ?: q.value; val ink = Links.inInk(d, q.line)
        val step = p["step"]; val to = p["to"]?.trim().orEmpty()
        val bad = when { step == null -> null; Quantities.tokens(to).singleOrNull()?.value != to -> "Write one number, like 12."; Quantities.twoWays(q, to) -> "“$to” can be read two ways. Write it like 12.50."; Quantities.same(to, was) -> "That is the number already written."; else -> null }
        if (step == null || bad != null) { s.title("“${q.text.trim()}”"); if (ink) s.soft("As read from your handwriting. The ink stays as you wrote it."); s.field("to", "Correct value", to.ifBlank { q.value }); bad?.let(s::accent)
            s.button(if (ink) "Fix the Reading" else "Change the Plan", "correct", true, "step" to "review"); s.button("Try a Different Value", "correct", false, "step" to "whatif"); return }
        val anchor = Anchor(d.id, key, was); val r = correcting.review(d, anchor, to, p["only"]?.split(',')?.toSet()); val changes = r.plan.changes.sortedBy { it.needsReview }
        if (step == "keep") { val done = correcting.keep(r.plan, changes.filter { (p["on.${it.use.id}"] ?: (!it.needsReview).toString()) == "true" }.map { it.use.id }.toSet())
            s.result = save(done.notes, null); book.keep(done.kept); val left = changes.size - done.kept.changes.size
            s.title("$was is now $to. Kept ${done.kept.changes.size} change${if (done.kept.changes.size == 1) "" else "s"}" + if (left > 0) "; $left left flagged for review. Catch Me Up brings them back." else "."); s.button("Take It Back", "undoCorrection"); return }
        val head = if (changes.isEmpty()) "Nothing Folio made uses this number." else "${changes.size} linked use${if (changes.size == 1) "" else "s"} · Review changes"
        s.title(if (step == "whatif") "If it were $to: $head" else head)
        s.soft("$was → $to" + if (r.others > 0) " · ${r.others} other $was on this page ${if (r.others == 1) "is" else "are"} not linked and stay${if (r.others == 1) "s" else ""} as written" else "")
        if (r.gone > 0) s.accent("${r.gone} earlier use${if (r.gone == 1) " is" else "s are"} no longer there or no longer match, so not shown.")
        for (c in changes) { val where = get(c.use.doc)?.takeIf { it.id != d.id }?.title ?: "this note"
            if (step == "whatif") s.text("${c.use.label} · $where") else s.check("on.${c.use.id}", "${c.use.label} · $where", !c.needsReview)
            s.soft("Was: ${bare(c.oldField)}"); s.text("Now: ${bare(c.newField)}"); s.soft(c.reason + if (c.needsReview) " Left unticked, it stays flagged until you look." else ""); if (c.use.doc != d.id) s.open("Open $where", c.use.doc) }
        if (step == "whatif") s.soft("Nothing has changed. This was only a what-if.") else { s.soft("Taking it back returns the number and every change you keep here, as one step."); s.button("Keep Selected", "correct", true, "step" to "keep") }
    }
    private fun undo(s: Sheet) { val (notes, missed) = correcting.undo(); if (notes.isNotEmpty()) s.result = save(notes, null); book.keep(null)
        s.title(if (missed.isEmpty()) "Taken back." else "Taken back, except ${missed.size} line${if (missed.size == 1) "" else "s"} written over since.") }

    private fun checklist(s: Sheet, d: Doc, p: Map<String, String>) {
        val head = "Checklist from this page"; val rows = Checklist.from(words(d).substringBefore("\n$head")); if (rows.isEmpty()) throw Said("There is nothing on this page to make a checklist from.")
        val have = d.text.substringAfter(head, "").lines().map { it.trim().removePrefix("- [ ] ").removePrefix("- [x] ").substringBefore(" · ") }.toSet()
        val now = rows.map { r -> r.copy(action = p["a.${r.id}"] ?: r.action, owner = (p["o.${r.id}"] ?: r.owner)?.ifBlank { null }, due = (p["d.${r.id}"] ?: r.due)?.ifBlank { null }) }
        val task = { r: folio.tasks.Row -> r.status != Status.QUESTION && r.status != Status.PROHIBITED }
        if (p["step"] == "keep") { val keep = now.filter { task(it) && it.action !in have && it.action.isNotBlank() && (p["on.${it.id}"] ?: "true") == "true" }; if (keep.isEmpty()) throw Said("There is nothing new to keep.")
            val lines = Checklist.write(keep); val made = if (d.kind == Kind.PDF) new(d, "Checklist · ${d.title}", "$head\nMade from “${d.title}”.\n\n$lines\n") else d.copy(text = if (d.text.contains(head)) d.text.trimEnd() + "\n$lines\n" else d.text.trimEnd() + "\n\n$head\n$lines\n")
            val next = Links.made(d, made, lines, How.COPY, "Checklist row"); s.result = if (next.id == d.id) save(listOf(next), null) else save(emptyList(), next); s.title("Kept ${keep.size} row${if (keep.size == 1) "" else "s"}."); return }
        s.soft("Made on this Mac from your words. Change anything before keeping it.")
        for (r in now) { if (!task(r)) { s.soft("${r.status.says}: ${r.action}"); continue }; if (r.action in have) { s.soft("Already kept: ${r.action}"); continue }
            s.check("on.${r.id}", r.status.says + (r.change?.let { " · $it" } ?: ""), true); s.field("a.${r.id}", "Task", r.action); s.field("o.${r.id}", "Who", r.owner.orEmpty()); s.field("d.${r.id}", "When", r.due.orEmpty()); s.soft("From: ${r.sources.joinToString(" / ")}") }
        s.button("Keep", "checklist", true, "step" to "keep")
    }

    private fun find(s: Sheet, d: Doc, p: Map<String, String>) {
        val q = p["q"].orEmpty(); val everywhere = p["all"] != "false"; s.field("q", "What are you looking for?", q); s.check("all", "Look in all my notes", everywhere); s.button("Find", "find", true); if (q.isBlank()) return
        val f = Detail.search(q, (if (everywhere) list().filter { !it.deleted } else listOf(d)).flatMap { n -> pageWords(n).mapIndexedNotNull { i, t -> t.takeIf { it.isNotBlank() }?.let { Passage(n.id, n.title, it, i) } } })
        f.interpretations.forEach { s.soft("Read as: $it") }; if (f.hits.isEmpty()) { s.title("Nothing in these notes matches."); return }
        when (val v = Quotes.compare(f.hits)) { is Quotes.Change -> s.accent("Same place, ${v.from.basis.says}: ${v.from.amount} → ${v.to.amount}. Per night ${if (v.perNight.value.signum() < 0) "down" else "up"} ${Amount(v.perNight.value.abs(), v.perNight.currency)}" + (v.total?.let { " · for ${v.nights} nights ${Amount(it.value.abs(), it.currency)}" } ?: "") + ". Taxes only where written.")
            is Quotes.Choose -> s.accent(v.why + " No difference is worked out until you do."); is Quotes.Apart -> s.accent(v.why); null -> {} }
        val priced = f.hits.filter { it.amounts.isNotEmpty() }
        for (h in ((f.ordered ?: emptyList()) + priced + f.hits.filter { it.amounts.isEmpty() }.take(12)).distinct()) { s.text("“${h.sentence}”"); h.written?.let { s.soft("Dated $it in the note") }; s.open("Open ${h.passage.title}", h.passage.doc, h.passage.page ?: 0) }
    }

    private fun catchUp(s: Sheet, d: Doc, p: Map<String, String>) {
        val cp = places.of(d.id) ?: throw Said("Nothing to catch up on yet: Folio keeps your place when you leave a note.")
        when (p["step"]) { "reviewed" -> { places.put(cp.copy(revision = headId(d.id) ?: cp.revision)); s.title("Marked reviewed. Changes from now on will be shown next time."); return }
            "goal" -> { places.put(cp.copy(goal = p["goal"]?.trim()?.ifBlank { null })) }
            "forget" -> { places.forget(d.id); s.title("Forgotten. A new place is kept when you leave this note."); return } }
        val c0 = places.of(d.id)!!; val before = c0.revision?.let { r -> history(d.id).firstOrNull { it.id == r }?.doc }
        val sources = Regex("folio://doc/([\\w-]+)").findAll(d.text).map { it.groupValues[1] }.distinct().take(12).mapNotNull { sid -> val src = get(sid)?.takeIf { !it.deleted } ?: return@mapNotNull null; history(sid).filter { it.timestamp <= c0.at }.maxByOrNull { it.timestamp }?.doc to src }.toList()
        val c = CatchUps.of(c0, before, d, sources)
        for (x in listOfNotNull(c.stopped, c.changed, c.next)) when (val l = x.lead) { is Lead.Place -> s.open(x.text, d.id, l.page, l.offset); is Lead.Zoom -> s.open(x.text, d.id, l.page); is Lead.Actions -> s.button(x.text, "checklist")
            is Lead.Compare -> { s.text(x.text); s.soft("Before: ${l.before.ifBlank { "(nothing)" }}"); s.soft("Now: ${l.after.ifBlank { "(removed)" }}") }; is Lead.Sum -> { s.text(x.text); s.soft(l.inputs.joinToString(" · ") + " = " + l.result + ". No tax or fees are assumed.") } }
        s.soft(when { !c.earlier -> "Earlier revision unavailable: showing your place only."; c.nothingChanged -> "No changes found since you last reviewed."; else -> "Suggested from: ${c.signal}." })
        val left = correcting.flagged(d); if (left.isNotEmpty()) { val f = left.first().from; val src = get(f.doc); val now = src?.let { Quantities.find(Links.numbers(it), f.key) }
            s.accent("${left.size} linked item${if (left.size == 1) "" else "s"} still need${if (left.size == 1) "s" else ""} review: " + left.joinToString { "${it.label} (${it.field.take(40)})" })
            if (now != null && !Quantities.same(now.value, f.value)) if (f.doc == d.id) s.button("Review Them", "correct", true, "key" to f.key, "was" to f.value, "to" to now.value, "step" to "review", "only" to left.joinToString(",") { it.id }) else s.open("Open ${src.title} to review", f.doc) }
        s.field("goal", "Your next step, in your words", c0.goal.orEmpty()); s.button("Keep Next Step", "catch", false, "step" to "goal"); s.button("Mark Reviewed", "catch", false, "step" to "reviewed"); s.button("Forget This Place", "catch", false, "step" to "forget")
    }

    private fun organize(s: Sheet, d: Doc, p: Map<String, String>) { val index = Shapes.organize(pageWords(d))
        if (p["step"] == "keep") { s.result = save(emptyList(), new(d, "Index · ${d.title}", "Index of ${d.title}\n\n" + index.joinToString("\n\n") { x -> "## ${x.title}\n" + x.pages.joinToString("\n") { e -> "- Page ${e.page + 1}${e.heading?.let { " · $it" } ?: ""}${e.duplicateOf?.let { " (same words as page ${it + 1})" } ?: ""} · folio://doc/${d.id}${d.pageIds.getOrNull(e.page)?.let { "#$it" } ?: ""}" + e.links.joinToString("") { "\n  - links to $it" } } } + "\n")); s.title("Index kept as a new note."); return }
        s.soft("Every page appears once, in its own order within each heading. Nothing is moved or deleted.")
        for (x in index) { s.title(x.title); for (e in x.pages) s.open("Page ${e.page + 1}" + (e.heading?.let { " · $it" } ?: "") + (e.duplicateOf?.let { " · same words as page ${it + 1}" } ?: ""), d.id, e.page) }
        s.button("Keep the Index as a Note", "organize", true, "step" to "keep") }

    private fun teach(s: Sheet, d: Doc, p: Map<String, String>) { val qs = TestMe.make(words(d), d.id, d.title, Level.HARD).filter { it.kind == Question.Kind.SHORT }; if (qs.isEmpty()) throw Said("This page has no sentence to learn from yet. Write a fact, and Teach Me can use it.")
        val order = p["order"]?.split(',')?.mapNotNull { it.toIntOrNull()?.takeIf { i -> i in qs.indices } } ?: qs.indices.toList(); val missed = p["missed"]?.toIntOrNull() ?: 0; val i = order.firstOrNull() ?: run { s.title("Done. ${qs.size} ideas, $missed to look at again later."); return }
        val q = qs[i]; val passage = q.from?.quote ?: q.prompt; val rest = order.drop(1); fun next(l: List<Int>, m: Int) = arrayOf("step" to "", "tries" to "0", "say" to "", "span" to "", "order" to l.joinToString(",").ifBlank { "-" }, "missed" to "$m")
        val tries = p["tries"]?.toIntOrNull() ?: 0; val say = p["say"].orEmpty(); val right = Words.same(q.answer, say)
        fun after(ok: Boolean) { s.title(if (ok) "Yes: ${q.answer}." else "It was “${q.answer}”. It will come back at the end."); s.soft(passage)
            Transfer.of(passage)?.let { (ask, answer) -> s.text(ask); s.field("span", "Your answer", p["span"].orEmpty()); p["span"]?.ifBlank { null }?.let { s.accent(if (Words.same(answer, it)) "Right: $answer." else "Not quite: $answer. Same rate, more time.") }; s.button("Check", "teach", false, "step" to if (ok) "yes" else "no") }
            s.button("Next", "teach", true, *next(if (ok) rest else rest + i, if (ok) missed else missed + 1)) }
        when (p["step"]) { "recall", "try" -> { val t = if (p["step"] == "try") tries + 1 else tries; if (p["step"] == "try" && right) return after(true); if (t >= 3) return after(false)
                s.title(q.prompt); s.field("say", "The missing word", say); if (t > 0) s.accent(Transfer.hint(q.answer, t)); s.button("Check", "teach", true, "step" to "try", "tries" to "$t"); s.button("Show the Answer", "teach", false, "step" to "no") }
            "yes" -> after(true); "no" -> after(false)
            else -> { s.soft("Read"); s.title(passage); s.button("Hide It and Recall", "teach", true, "step" to "recall", "tries" to "0", "say" to "") } } }

    private fun clean(s: Sheet, d: Doc, p: Map<String, String>) { if (d.kind != Kind.DRAFT || d.text.isBlank()) throw Said("Handwriting and fixed pages are not reflowed. Organize This Notebook gives an outline of the pages instead.")
        val made = Shapes.professional(d.text); if (!Shapes.keepsEveryWord(d.text, made)) throw Said("The copy would change words, so it is not offered.")
        if (p["step"] == "keep") { s.result = save(emptyList(), d.copy(id = folio.uid(), title = "${d.title} · clean copy".take(120), text = made, pinned = false, tags = d.tags.filterNot { it.startsWith(Links.TAG) })); s.title("Kept as a new note. The original is unchanged."); return }
        s.soft("Every word is kept, in the same order."); s.text(made.take(6000)); s.button("Keep as a Copy", "clean", true, "step" to "keep") }

    private fun slides(s: Sheet, d: Doc, p: Map<String, String>) { val saved = d.kind == Kind.DRAFT && Shapes.isDeck(d.text)
        val made = (if (saved) Shapes.readDeck(d.text) else Shapes.deck(words(d), source = "${d.title} · folio://doc/${d.id}")); if (made.isEmpty()) throw Said("There are no words to make slides from yet.")
        val order = p["order"]?.split(',')?.mapNotNull { it.toIntOrNull()?.takeIf { i -> i in made.indices } }?.takeIf { it.toSet().size == made.size } ?: made.indices.toList()
        val now = order.map { i -> made[i].copy(title = p["t.$i"] ?: made[i].title, points = p["p.$i"]?.lines()?.filter { it.isNotBlank() } ?: made[i].points) }
        if (p["step"] == "keep") { val text = Shapes.writeDeck(now); if (saved) s.result = save(listOf(d.copy(text = text)), null) else new(d, "Slides · ${d.title}", text).let { s.result = save(emptyList(), Links.made(d, it, it.text, How.REVIEW, "Slide")) }; s.title(if (saved) "Deck saved." else "Deck kept as a new note."); return }
        if (p["step"] == "present") { val i = (p["at"]?.toIntOrNull() ?: 0).coerceIn(now.indices); s.put("slide") { put("title", now[i].title); putJsonArray("points") { now[i].points.forEach { add(it) } }; put("count", "${i + 1} of ${now.size}") }
            if (i > 0) s.button("Back", "slides", false, "at" to "${i - 1}"); if (i < now.lastIndex) s.button("Next", "slides", true, "at" to "${i + 1}"); s.button("Edit", "slides", false, "step" to ""); return }
        s.soft("${now.size} slides. Change any line; nothing is written that the note does not say.")
        for ((k, i) in order.withIndex()) { s.field("t.$i", "Slide ${k + 1}", now[k].title); s.field("p.$i", "Points, one per line", now[k].points.joinToString("\n"), true); if (now[k].notes.isNotBlank()) s.soft("Notes: ${now[k].notes.take(200)}")
            if (k > 0) s.button("Move Up", "slides", false, "order" to order.toMutableList().also { it[k] = it[k - 1]; it[k - 1] = i }.joinToString(",")) }
        s.button("Present", "slides", false, "step" to "present", "at" to "0"); s.button(if (saved) "Save Changes" else "Keep the Deck", "slides", true, "step" to "keep") }

    private fun check(s: Sheet, d: Doc) { val rows = words(d).lines().mapIndexedNotNull { i, l -> runCatching { Algebra.read(l.trim()) }.getOrNull()?.takeIf { it is Written.Equation || it is Written.Inequality }?.let { Triple(i, l.trim(), it) } }
        if (rows.size < 2) throw Said("Check My Work needs at least two lines of an equation, one under the other."); var wrong = 0; var unsure = 0
        for (k in rows.indices) { val follows = k > 0 && rows[k].first == rows[k - 1].first + 1; val step = if (follows) Algebra.step(rows[k - 1].third, rows[k].third, tell = false) else null
            s.text(when (step) { null -> ""; Algebra.Step.Follows -> "✓  "; is Algebra.Step.Wrong -> "?  "; is Algebra.Step.Unsure -> "–  " } + rows[k].second)
            if (step is Algebra.Step.Wrong) { wrong++; s.accent(step.why) } else if (step is Algebra.Step.Unsure) { unsure++; s.soft("Folio cannot tell whether this line follows. ${step.why}") } }
        s.soft(if (wrong > 0) "Start with the first line marked “?”." else if (unsure > 0) "No mistake was found, but the lines marked “–” could not be checked." else "Each line follows from the one above it, checked exactly on this Mac.") }

    private fun exam(s: Sheet, d: Doc, p: Map<String, String>) { val ch = (p["chapters"] ?: words(d).lines().map { it.trim() }.filter { it.startsWith("#") }.joinToString("\n") { it.trimStart('#', ' ') }); val names = ch.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct(); val min = p["minutes"] ?: "120"
        s.field("chapters", "Chapters, one per line", ch, true); s.field("minutes", "Minutes you have", min); for (c in names) { s.check("done.$c", "$c: done", p["done.$c"] == "true"); s.check("missed.$c", "$c: needs more", p["missed.$c"] == "true") }
        s.button("Make the Plan", "exam", true, "step" to "make"); if (p["step"].isNullOrBlank()) return
        val missed = names.filter { p["missed.$it"] == "true" }.toSet(); val done = names.filter { p["done.$it"] == "true" }.toSet(); val m = min.toIntOrNull() ?: 0; if (names.isEmpty() || m < 15) { s.accent("Name at least one chapter and fifteen minutes."); return }
        val (plan, dropped) = if (missed.isEmpty() && done.isEmpty()) ExamPlan.make(names, m) to emptyList() else ExamPlan.reschedule(names, done, missed, m); if (plan.isEmpty()) { s.title("Nothing is left to study."); return }
        if (p["step"] == "keep") { var t = 0; s.result = save(emptyList(), new(d, "Exam plan · ${d.title}", "Exam plan\n\n" + plan.joinToString("\n") { b -> "- [ ] ${t}–${(t + b.minutes).also { t = it }} min · ${b.what}" } + "\n")); s.title("Plan kept as a new note."); return }
        var t = 0; for (b in plan) { s.text("${t}–${t + b.minutes} min · ${b.what}"); t += b.minutes }; s.soft("Total ${ExamPlan.total(plan)} of $m minutes."); if (dropped.isNotEmpty()) s.accent("Did not fit: ${dropped.joinToString()}."); s.button("Keep the Plan as a Note", "exam", false, "step" to "keep") }

    private fun connect(s: Sheet, d: Doc, p: Map<String, String>) { fun note(x: Doc) = Note(x.id, x.title, words(x), x.tags.filterNot { folio.research.ownTag(it) }, Regex("folio://doc/([\\w-]+)").findAll(x.text).map { it.groupValues[1] }.toSet())
        val all = p["all"] == "true"; p["link"]?.ifBlank { null }?.let { id -> val o = get(id)?.takeIf { !it.deleted && it.kind != Kind.PDF } ?: throw Said("That note is no longer here."); if (d.kind == Kind.PDF) throw Said("A paper cannot hold the link. Start from the note instead.")
            val off = p["step"] == "unlink"
            // A private note is never named in one that leaves this Mac: from there the link goes one way.
            if (!off && o.localOnly && !d.localOnly) throw Said("“${o.title}” is private and this note is not. Start the link from the private one."); val quiet = !off && d.localOnly && !o.localOnly
            fun strip(t: String, i: String) = t.lines().filterNot { it.startsWith("See also:") && "folio://doc/$i" in it }.joinToString("\n")
            fun add(t: String, o: Doc) = if ("folio://doc/${o.id}" in t) t else t.trimEnd() + "\n\nSee also: ${o.title} (folio://doc/${o.id})\n"
            s.result = save(listOf(d.copy(text = if (off) strip(d.text, id) else add(d.text, o))) + if (quiet) emptyList() else listOf(o.copy(text = if (off) strip(o.text, d.id) else add(o.text, d))), null)
            s.title(if (off) "Link removed from both notes." else if (quiet) "Linked from this note." else "Linked both ways."); if (quiet) s.soft("This note is private and “${o.title}” is not, so nothing was written there."); return }
        s.check("all", "Look in all projects", all); s.button("Look Again", "connect"); s.soft("Sharing words is not agreeing.")
        val found = Connect.rank(note(d), list().filter { !it.deleted && (d.localOnly || !it.localOnly) && (all || it.project == d.project) }.map(::note)); if (found.isEmpty()) { s.title("No other note here shares enough with this one."); return }
        for (l in found) { s.title(l.note.title); s.accent("Shared: " + (l.words + l.tags.map { "#$it" }).joinToString()); s.soft("Here: “${l.here}”"); s.soft("There: “${l.there}”"); s.open("Open ${l.note.title}", l.note.id); if (l.linked) s.button("Remove Link", "connect", false, "link" to l.note.id, "step" to "unlink") else s.button(if (d.localOnly && get(l.note.id)?.localOnly == false) "Link From This Note" else "Link Both Ways", "connect", false, "link" to l.note.id, "step" to "link") } }

    private fun rate(s: Sheet, d: Doc, p: Map<String, String>) { val found = Regex("(\\d+(?:\\.\\d+)?)\\s+\\w+\\s+(?:per|a|each)\\s+minute", RegexOption.IGNORE_CASE).find(words(d))?.groupValues?.get(1)
        val tank = p["tank"] == "true"; val rate = (p["rate"] ?: found ?: if (tank) "4" else "3"); val span = p["span"] ?: if (tank) "60" else "6"; s.check("tank", "A tank emptying instead of visits arriving", tank); s.field("rate", if (tank) "Litres per minute" else "Per minute", rate); s.field("span", if (tank) "Litres at the start" else "Minutes", span); s.button("Show", "rate", true)
        val r = rate.toDoubleOrNull(); val m = span.toDoubleOrNull(); if (r == null || m == null || r <= 0 || m <= 0 || r > 1000 || m > 10000) { s.accent("Write two numbers above 0."); return }; s.put("rate") { put("rate", r); put("span", m); put("tank", tank) } }

    private fun map(s: Sheet, d: Doc, p: Map<String, String>) { val file = File(root, "maps/${d.id}.json"); val json = Json { ignoreUnknownKeys = true }; val built = MindMap.build(d.title, pageWords(d), d.pageIds, d.bookmarks)
        val (m, missing) = runCatching { json.decodeFromString(MindMap.Edits.serializer(), file.readText()) }.getOrNull()?.let { MindMap.restore(built, it) } ?: (built to emptyList()); if (m.children.isEmpty()) throw Said("This note has no headings to map yet.")
        fun write() { file.parentFile.mkdirs(); val t = File(file.path + ".new"); t.writeText(json.encodeToString(MindMap.Edits.serializer(), MindMap.edits(m))); if (!t.renameTo(file)) { file.delete(); check(t.renameTo(file)) } }
        val at = p["node"]?.ifBlank { null }; val to = p["onto"]?.ifBlank { null }; if (at != null && to != null) { if (MindMap.move(m, at, to)) write() else s.accent("A branch cannot go inside itself.") }
        p["way"]?.ifBlank { null }?.let { w -> if (at != null && MindMap.step(m, at, MindMap.Way.valueOf(w))) write() }
        if (missing.isNotEmpty()) s.accent("${missing.size} branch${if (missing.size == 1) "" else "es"} you placed ${if (missing.size == 1) "is" else "are"} no longer in the note.")
        val parent = MindMap.all(m).flatMap { n -> n.children.map { it.id to n.id } }.toMap()
        s.put("map") { put("id", d.id); putJsonArray("nodes") { MindMap.layout(m).forEach { a -> add(buildJsonObject { put("node", a.node.id); put("label", a.node.label); put("x", a.side * a.depth); put("y", a.row); put("page", a.node.page ?: 0); parent[a.node.id]?.let { put("parent", it) } }) } } }
        s.soft("Drag a branch onto another to move it. Double-click opens its page.") }

    private fun cards(s: Sheet, d: Doc, p: Map<String, String>) { if (FollowUp.blocks(d.text).second.isEmpty()) throw Said("This note has no cards. Open a deck saved from Flashcards.")
        val ask = p["ask"].orEmpty(); s.field("ask", "What should change?", ask); s.soft("For example “make these cards shorter, keep the formula, change just the second answer”."); s.button("Show the Changes", "cards", true, "step" to "show", "only" to ""); if (ask.isBlank()) return
        when (val r = FollowUp.plan(d.text, ask, if (p["only"] == "true") true else null)) { is FollowUp.Unclear -> s.accent(r.question); is FollowUp.Ask -> { s.title(r.question); s.button(r.choices.first(), "cards", true, "only" to "true", "step" to "show") }
            is FollowUp.Edits -> { if (p["step"] == "keep") { val chosen = r.edits.filterIndexed { i, _ -> (p["on.$i"] ?: "true") == "true" }; val shown = p["seen"]; if (shown != d.text.hashCode().toString()) throw Said("These cards changed after the changes were shown. Nothing was changed.")
                    s.rows.clear(); s.result = save(listOf(d.copy(text = FollowUp.apply(d.text, chosen) ?: throw Said("These cards changed after the changes were shown. Nothing was changed."))), null); s.title("Changed ${chosen.size} field${if (chosen.size == 1) "" else "s"}."); return }
                r.edits.forEachIndexed { i, e -> s.check("on.$i", e.field.label, true); s.soft("Was: ${e.old}"); s.text("Now: ${e.new}") }; if (r.kept.isNotEmpty()) s.soft("Left as they are: ${r.kept.joinToString()}")
                if (r.edits.isEmpty()) s.title("Nothing would change.") else s.button("Keep Selected", "cards", true, "step" to "keep", "seen" to d.text.hashCode().toString()) } } }
}
