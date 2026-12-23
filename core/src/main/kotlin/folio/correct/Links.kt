package folio.correct

import folio.Doc
import folio.uid
import kotlinx.serialization.json.Json

/**
 * What Folio made from a number is written on the note that holds it, as one of the tags Folio keeps for itself. So a link syncs, is archived, is restored
 * and is deleted with its note, the note's format stays as it is, and a version that does not know these tags hides and keeps them.
 */
object Links {
    const val TAG = "folio-use:"
    private val json = Json { ignoreUnknownKeys = true }
    fun of(d: Doc): List<Use> = d.tags.filter { it.startsWith(TAG) }.mapNotNull { t -> runCatching { json.decodeFromString(Use.serializer(), t.removePrefix(TAG)) }.getOrNull()?.copy(doc = d.id) }
        .associateBy { it.id }.values.toList()   // two devices can each have written the same link; the later stands
    fun put(d: Doc, uses: List<Use>): Doc = if (of(d) == uses) d else d.copy(tags = d.tags.filterNot { it.startsWith(TAG) } + uses.map { TAG + json.encodeToString(Use.serializer(), it) })

    /** The handwriting of a note, one entry per stroke group as it was read, in writing order. */
    fun inkLines(d: Doc): List<Pair<String, String>> = d.strokes.filter { it.group != null && it.transcript.isNotBlank() }.groupBy { it.group!! }
        .entries.sortedBy { e -> e.value.minOf { it.order } }.map { e -> e.key to e.value.first().transcript.trim() }
    /** The words whose numbers can be corrected: the handwriting as read, then the typed text. */
    fun numbers(d: Doc): String = (inkLines(d).map { it.second } + d.text).joinToString("\n")
    fun inInk(d: Doc, line: Int) = line < inkLines(d).sumOf { it.second.lines().size }
    /** [d] with those words replaced: a reading goes back into its strokes' transcripts, line for line, never into the ink itself. */
    fun withNumbers(d: Doc, t: String): Doc {
        val ink = inkLines(d); val lines = t.lines(); val count = ink.map { it.second.lines().size }; if (lines.size < count.sum()) return d
        var from = 0; val read = ink.mapIndexed { i, (g, old) -> g to (old to lines.subList(from, from + count[i]).joinToString("\n")).also { from += count[i] } }.toMap()
        return d.copy(strokes = d.strokes.map { s -> read[s.group]?.let { (old, new) -> if (s.transcript.trim() == old && old != new) s.copy(transcript = new) else s } ?: s },
            text = lines.drop(count.sum()).joinToString("\n"))
    }

    private fun bare(l: String) = l.trim().removePrefix("- [ ] ").removePrefix("- [x] ").removePrefix("- ").removePrefix("Q: ").removePrefix("A: ").substringBefore(" · ").trim()
    /**
     * [target] with the links of what Folio just made from [source] into it: for each made line that is a line of the source, or part of one, each number
     * of that source line it shows. Cards name their source line in “From:” and follow that line only. A line that could come from two is not linked.
     */
    fun made(source: Doc, target: Doc, made: String, how: How, label: String): Doc {
        val qs = Quantities.of(numbers(source)); if (qs.isEmpty()) return target
        val byLine = qs.groupBy { it.line }; val out = ArrayList<Use>()
        fun link(l: String, from: List<Quantities.Q>) { val shown = Quantities.tokens(l)
            for (q in from) { val here = shown.indices.filter { Quantities.same(shown[it].value, q.value) && !Quantities.cut(l, shown[it].range.last + 1) }; val there = from.filter { Quantities.same(it.value, q.value) }
                // Two equal numbers on one line are paired in order, and only when the made line shows as many; otherwise which is which is not known.
                val at = when { here.isEmpty() -> continue; here.size == there.size -> here[there.indexOf(q)]; there.size == 1 -> here.first(); else -> continue }
                out += Use(uid(), Anchor(source.id, q.key, q.value), target.id, l, l, how, label, at = at) } }
        for (b in if (made.contains("\nFrom: ")) made.split(Regex("\n\\s*\n")) else listOf(made)) {
            val quote = Regex("From: .*“(.*)”").find(b)?.groupValues?.get(1)?.trim()
            for (l in b.lines()) { if (l.startsWith("From: ") || l.startsWith("Source: ") || l.startsWith(">") || Quantities.tokens(l).isEmpty()) continue
                val core = bare(l).lowercase(); if (quote == null && (core.length < 4 || core.all { it.isDigit() || it in ".," })) continue
                val lines = byLine.values.map { it to it.first().text.trim().lowercase() }
                val exact = lines.filter { (_, s) -> s == (quote?.lowercase() ?: core) }
                val src = exact.ifEmpty { lines.filter { (_, s) -> if (quote != null) quote.lowercase().contains(s) else s.contains(core) || core.contains(s) } }.map { it.first }
                if (src.size == 1) link(l, src.single()) }
        }
        return put(target, of(target) + out)
    }
    /** [d] with its first written plan (“15 copies at ₹8 each”) worked out on a line of its own, linked to both its numbers; or why not. */
    fun total(d: Doc): Doc {
        val text = numbers(d); val qs = Quantities.of(text)
        val (i, t) = text.lines().withIndex().firstNotNullOfOrNull { (i, l) -> Totals.find(l)?.let { i to it } } ?: throw Said(
            text.lines().firstNotNullOfOrNull(Totals::unclear)?.let { "“$it” can be read two ways, so no total is worked out. Write it like 12.50 or 1,250." } ?: "No line here says how many at what price, like “15 copies at ₹8 each”.")
        if (d.text.lines().any { it == t.line }) throw Said("This total is already worked out in the note.")
        val (atQuantity, atPrice) = Totals.places(text.lines()[i])!!
        val q = qs.firstOrNull { it.line == i && it.start == atQuantity && it.value == t.quantity } ?: throw Said("That line could not be read. Nothing was added."); val p = qs.firstOrNull { it.line == i && it.start == atPrice && it.value == t.price }
        return put(d.copy(text = d.text.trimEnd() + "\n" + t.line + "\n"), of(d) + listOfNotNull(
            Use(uid(), Anchor(d.id, q.key, q.value), d.id, t.line, t.field, How.PRODUCT, "Total", factor = t.price, currency = t.currency),
            p?.let { Use(uid(), Anchor(d.id, it.key, it.value), d.id, t.line, t.field, How.PRODUCT, "Total", factor = t.quantity, currency = t.currency, price = true) }))
    }
}
/** A reason in words for the person; nothing was changed. */
class Said(message: String) : Exception(message)

/**
 * Correcting a number in one library, the same on every device: which links there are now, what a correction would change, keeping it and taking it back.
 * Nothing is written here: keeping and taking back return the notes to save, all of them or none.
 */
class Correcting(private val note: (String) -> Doc?, private val linked: () -> List<Doc>, private val book: UseBook) {
    private fun live(id: String) = note(id)?.takeIf { !it.deleted }
    fun links(): List<Use> { val uses = linked().mapNotNull { live(it.id) }.flatMap(Links::of); return if (uses.isEmpty()) uses
        else Ripple.settle(uses, book.kept(), { id -> live(id)?.let(Links::numbers) }, { id -> live(id)?.text }) }
    /** Uses left for review that touch [d]: a card still saying the old number, or anything made from a number changed by hand. */
    fun flagged(d: Doc) = links().filter { it.review && (it.from.doc == d.id || it.doc == d.id) }

    /** [plan], and how many earlier links are gone or no longer read as Folio left them. [only] limits it to links being reviewed again. */
    data class Review(val plan: Ripple.Plan, val gone: Int, /** Equal numbers on the page that are not linked and stay. */ val others: Int)
    fun review(source: Doc, anchor: Anchor, value: String, only: Set<String>? = null): Review {
        val all = links(); val here = all.filter { u -> live(u.doc)?.text?.lines()?.contains(u.line) == true }
        val plan = Ripple.plan(anchor, value, here.filter { only == null || it.id in only || it.from.key.startsWith("use:") })
        fun count(l: List<Use>) = l.count { it.from.doc == anchor.doc && it.from.key == anchor.key }
        val shown = plan.changes.filter { it.use.doc == source.id }.map { it.oldLine }.toSet()
        return Review(plan, count(all) - count(here) + plan.unreachable.size,
            Quantities.of(Links.numbers(source)).count { Quantities.same(it.value, anchor.value) && it.key != anchor.key && it.text !in shown })
    }

    class Stale(val changes: List<Ripple.Change>) : Exception("${changes.joinToString { it.use.label }} changed since you looked. Nothing was applied; review again.")
    /** Everything to save for keeping [chosen], read and checked now; and the record that takes it back. */
    data class Done(val notes: List<Doc>, val kept: Kept)
    fun keep(plan: Ripple.Plan, chosen: Set<String>): Done {
        val anchor = plan.anchor; val value = plan.value; val src = live(anchor.doc) ?: throw Said("This note is no longer here. Nothing was changed.")
        val now = Quantities.find(Links.numbers(src), anchor.key) ?: throw Said("That number is no longer on the page. Nothing was changed.")
        val corrected = when { Quantities.same(now.value, value) -> src
            Quantities.same(now.value, anchor.value) -> Links.withNumbers(src, Quantities.retext(Links.numbers(src), anchor.key, value) ?: throw Said("That number is part of a longer one. Nothing was changed."))
            else -> throw Said("That number now reads ${now.value}. Nothing was changed; correct it again.") }
        val uses = links(); val kept = plan.changes.filter { it.use.id in chosen }
        val docs = (kept.map { it.use.doc } + uses.map { it.doc }).toSet().mapNotNull(::live).associateBy { it.id } + (src.id to corrected)
        val r = Ripple.apply(docs.mapValues { it.value.text }, plan, chosen, uses); if (r is Ripple.Conflict) throw Stale(r.stale)
        r as Ripple.Applied; val byDoc = r.uses.groupBy { it.doc }
        val out = docs.values.map { d -> Links.put(d.copy(text = r.texts.getValue(d.id)), byDoc[d.id].orEmpty()) }.filter { it != live(it.id) }
        return Done(out, Kept(anchor, value, kept, uses.filter { u -> r.uses.firstOrNull { it.id == u.id } != u }))
    }
    /** What takes the last kept correction back, leaving writing made since; and the changed lines that were written over. */
    fun undo(): Pair<List<Doc>, List<Ripple.Change>> {
        val k = book.kept() ?: throw Said("There is no correction to take back."); val src = k.anchor.doc
        val docs = (k.changes.map { it.use.doc } + k.before.map { it.doc } + src).toSet().mapNotNull(::live).associateBy { it.id }
        val (texts, missed) = Ripple.undo(docs.mapValues { it.value.text }, k.changes); val lost = missed.map { it.use.id }.toSet(); val before = k.before.filter { it.id !in lost }.associateBy { it.id }
        return docs.values.mapNotNull { d -> var x = d.copy(text = texts.getValue(d.id))
            // The number goes back only if it still reads as corrected: a newer change of the person's own stays.
            if (d.id == src) Quantities.find(Links.numbers(x), k.anchor.key)?.takeIf { Quantities.same(it.value, k.value) }?.let { Quantities.retext(Links.numbers(x), k.anchor.key, k.anchor.value) }?.let { x = Links.withNumbers(x, it) }
            Links.put(x, Links.of(d).map { before[it.id] ?: it }).takeIf { it != d } } to missed
    }
    /** Links of 3.3 to 3.5, which stood in a file beside the notes, written onto their notes once. The file is set aside, not deleted. */
    fun moveOld(): List<Doc> { val old = book.all(); if (old.isEmpty()) return emptyList()
        return old.groupBy { it.doc }.mapNotNull { (id, u) -> live(id)?.let { d -> val have = Links.of(d).map { it.id }.toSet(); Links.put(d, Links.of(d) + u.filter { it.id !in have }).takeIf { it != d } } } }
}
