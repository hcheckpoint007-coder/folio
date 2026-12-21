package folio.answer

import folio.*
import folio.research.*

/**
 * An answer made on this device out of exact passages: no model, no request. It says what stands where, sets reported numbers
 * side by side when the person has confirmed them, and says plainly what it could not look at. It never claims more.
 */
object Local {
    fun answer(i: Inquiry, from: Doc, head: String, heads: (String) -> String?, /** Passages a person left out, by key. They stay out until they are brought back. */ out: Set<String> = emptySet(), id: String = uid(), at: Long = System.currentTimeMillis(), most: Int = 6): Answer {
        // A bare title uses the words too, but says nothing about the question.
        val kept = i.found.filter { LeftOut.key(it.doc.id, it.page, it.quote) !in out }; val left = i.found.size - kept.size
        val found = kept.filter { it.doc.id != from.id || it.printed }.let { all -> all.filter { it.quote.length >= 24 }.ifEmpty { all } }.take(most).sortedBy { !it.printed }; val sections = ArrayList<Section>(); var n = 0
        fun add(b: Block) { sections += Section("s${++n}", listOf(Version(listOf(b), By.FOLIO, at = at))) }
        val sources = found.mapIndexed { k, f -> Source("E${k + 1}", f.quote, f.place, f.doc.id, heads(f.doc.id).orEmpty(), f.doc.excerpts.firstOrNull { e -> e.page == f.page && plain(e.quote) == plain(f.quote) }?.id, f.page) }
        val (papers, own) = found.zip(sources).partition { it.first.printed }
        if (papers.isNotEmpty()) { add(Block(Part.HEADING, if (papers.size == 1) "One passage in your papers" else "${papers.size} passages in your papers", 2)); for ((f, s) in papers) add(quote(f, s)) }
        if (own.isNotEmpty()) { add(Block(Part.HEADING, "In your own notes", 2)); for ((f, s) in own) add(quote(f, s)) }
        // What does not agree is said beside the passages, not smoothed over.
        for (c in contrasts(found).take(3)) { val a = sources[found.indexOf(c.a)]; val b = sources[found.indexOf(c.b)]; add(Block(Part.TEXT, "**${c.tension.title}:** [${a.alias}] and [${b.alias}]. ${c.why}")) }
        compared(found.filter { it.printed }.map { it.doc }.distinctBy { it.id }, sources)?.let { add(Block(Part.HEADING, "Numbers you confirmed", 2)); add(it) }
        val limits = buildList {
            if (found.isEmpty()) add(if (i.words.isEmpty()) "The question has no word to look for. Add one that a paper would use." else "Nothing in your papers and notes uses these words: ${i.words.joinToString(", ")}.")
            else add("These are passages with the words of your question. Whether they answer it is for you to judge.")
            if (left > 0) add(if (left == 1) "One passage you left out is not shown." else "$left passages you left out are not shown.")
            if (i.unread > 0) add(if (i.unread == 1) "One paper has no text that can be searched." else "${i.unread} papers have no text that can be searched.")
            for (f in found) for (c in f.cautions.filter { f.printed }) add("$c: ${f.place}.")
        }.distinct().take(5)
        add(Block(Part.CAUTION, limits.joinToString("\n")))
        return Answer(id, i.question, Depth.GLANCE, from.id, head, sources, sections, "On this device", at)
    }
    private fun plain(t: String) = t.replace(Regex("\\s+"), " ").trim().lowercase()
    private fun quote(f: Found, s: Source) = Block(Part.QUOTE, "${f.quote.replace('\n', ' ')} [${s.alias}]")

    /** Values the person confirmed for these papers, in one table. Only what has the same unit stands in one column. */
    private fun compared(papers: List<Doc>, sources: List<Source>): Block? {
        val rows = papers.flatMap { d -> d.excerpts.mapNotNull { e -> e.finding()?.let { f -> Triple(d, e, f) } } }.take(8); if (rows.size < 2) return null
        val units = rows.map { it.third.first.unit }.toSet(); if (units.size != 1) return null
        return Block(Part.TABLE, rows = listOf(listOf("Passage", "When", "Reported", "Difference")) + rows.map { (d, _, f) -> listOf(citeLabel(d) + sources.firstOrNull { it.doc == d.id }?.let { " [${it.alias}]" }.orEmpty(), f.window?.words ?: "Not stated",
            "${f.first.label} ${f.first.title}, ${f.second.label} ${f.second.title}", when (val g = f.gap) { is Outcome.Value -> g.title; is Outcome.Missing -> "Cannot be compared" }) })
    }
}
