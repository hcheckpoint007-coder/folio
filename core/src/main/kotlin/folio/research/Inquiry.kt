package folio.research

import folio.Doc
import folio.Excerpt
import folio.Kind
import folio.Stroke
import folio.Rect
import folio.assistant.Studio

/*
 * Looking a question up in one's own papers and notes. Everything here is found, not written: each finding is words that
 * stand in a document, with the place they stand in. No model takes part, nothing leaves the device, and nothing becomes
 * part of a note until a person has chosen it.
 */

/** What kind of thing says so. The order is how far it can be leaned on. */
enum class Standpoint(val title: String) { PAPER("In a paper"), NOTE("Your own note"), DRAFT("Your own draft") }

/** One finding: the exact [quote], a little of what stands around it, and where. [also] holds other places that say the same words. */
data class Found(val doc: Doc, val page: Int?, val quote: String, val before: String, val after: String, val score: Double, val also: List<Found> = emptyList(),
                 /** Written on a paper by its reader: theirs, and not what the paper says. */ val margin: Boolean = false) {
    val printed get() = doc.kind == Kind.PDF && !margin
    val standpoint get() = when (doc.kind) { Kind.PDF -> if (margin) Standpoint.NOTE else Standpoint.PAPER; Kind.DRAFT -> Standpoint.DRAFT; else -> Standpoint.NOTE }
    val place get() = (if (doc.kind == Kind.PDF) citeLabel(doc) else doc.title) + (page?.let { ", p. ${it + 1}" } ?: "")
    val key get() = "${doc.id}|${page ?: -1}|${quote.hashCode()}"
    /** What a careful reader would want to know before using it. Said only where it is so. */
    val cautions: List<String> get() = buildList {
        if (printed && doc.source.date.isBlank()) add("No date is given")
        if (printed && doc.source.author.isBlank()) add("No author is given")
        if (hedged.containsMatchIn(quote)) add("The sentence itself is cautious")
        if (!printed) add("These are your words, not a source")
    }
}
private val hedged = Regex("""\b(?:may|might|could|suggests?|appears?|possibly|perhaps|preliminary|unclear|not tested|did not test)\b""", RegexOption.IGNORE_CASE)

/** The answer to a question: findings, best first, and what could not be looked at. [unread] counts papers with no text to search. */
data class Inquiry(val question: String, val words: List<String>, val found: List<Found>, val unread: Int, val generated: Int, val looked: Int)

private fun Doc.made() = "generated" in tags || "imagined" in tags || text.startsWith("> AI · ") || Regex("^Generated(?: · | in [^\\n]{1,60} and pasted here)").containsMatchIn(text)
/** A finding set under a question: what the person made of it, without the quotation and the source line under it. */
private fun findingWords(ink: List<Stroke>): String { val lines = ink.sortedBy { it.order }.map { it.transcript.trim() }; if (lines.size < 2) return lines.joinToString(); val own = lines.takeWhile { !it.startsWith("“") }; return (if (own.size == lines.size) own.dropLast(1) else own).joinToString(" ") }
/** An answer put into a person's own note stands there as a marked block, or as a group of ink that begins with the mark. Neither is theirs. */
private fun own(text: String) = text.replace(Regex("""(?m)^> ?AI · Generated.*(?:\n>.*)*"""), "")
private fun Doc.ownInk() = strokes.filter { it.transcript.trim().startsWith("AI · Generated") }.let { m -> val g = m.mapNotNull { it.group }.toSet(); val ids = m.map { it.id }.toSet(); strokes.filter { it.transcript.isNotBlank() && it.id !in ids && (it.group == null || it.group !in g) } }

/**
 * Searches [docs] for what bears on a [question]. Private papers take part only for a private note. What an AI wrote and what
 * was imagined is left out, and counted: it would look like evidence.
 */
fun inquire(question: String, docs: List<Doc>, forPrivate: Boolean, project: String? = null, most: Int = 24): Inquiry {
    val words = Studio.words(question).map(::root).distinct()
    // What a prediction still holds back is not found, not quoted and not counted.
    val open = docs.withoutHeld().filter { !it.deleted && (forPrivate || !it.localOnly) && (project == null || it.project == project) && Recipe.TAG !in it.tags }
    val (made, real) = open.partition { it.made() }; val unread = real.count { it.kind == Kind.PDF && it.pageText.none(String::isNotBlank) }
    if (words.isEmpty()) return Inquiry(question, words, emptyList(), unread, made.size, real.size)
    class Line(val doc: Doc, val page: Int?, val text: String, val before: String, val after: String, val margin: Boolean = false)
    val lines = real.flatMap { d ->
        val (set, hand) = d.ownInk().partition { it.outlines.isNotEmpty() && it.group != null && it.link?.startsWith("folio://") == true }
        fun cut(t: String, page: Int?, margin: Boolean = false) = paragraphs(t.lines()).flatMap { p -> val s = sentences(p); s.mapIndexed { i, x -> Line(d, page, x, s.getOrNull(i - 1).orEmpty(), s.getOrNull(i + 1).orEmpty(), margin) } }
        d.pageText.flatMapIndexed { i, t -> cut(t, i) } + cut(plain(own(d.text)), null, d.kind == Kind.PDF) + set.groupBy { it.page to it.group }.flatMap { (at, ink) -> cut(findingWords(ink), at.first, d.kind == Kind.PDF) } + hand.groupBy { it.page }.flatMap { (pg, ink) -> ink.sortedBy { it.order }.map { it.transcript.trim() }.distinct().map { Line(d, pg, it, "", "", d.kind == Kind.PDF) } }
    }.filter { it.text.length in 12..700 && it.text.any(Char::isLetter) }
    val stems = lines.map { l -> Regex("\\p{L}[\\p{L}\\p{M}]*|\\d+").findAll(l.text.lowercase()).map { root(it.value) }.toSet() }
    val rare = words.associateWith { w -> kotlin.math.ln((lines.size + 1.0) / (1 + stems.count { w in it })) + .1 }; val whole = rare.values.sum()
    val ranked = lines.indices.mapNotNull { i ->
        val hit = words.filter { it in stems[i] }; if (hit.isEmpty()) return@mapNotNull null
        val titled = words.count { w -> w in plainer(lines[i].doc.title).split(' ').map(::root) }
        // Covering more of the question counts for more than repeating one word of it.
        val share = hit.sumOf(rare::getValue) / whole; if (share < .28 && hit.size < 2) return@mapNotNull null
        val l = lines[i]; Found(l.doc, l.page, l.text, l.before, l.after, share * (1 + .12 * titled) * (if (l.doc.kind == Kind.PDF && !l.margin) 1.15 else 1.0) * (if (l.text.length < 30) .8 else 1.0), margin = l.margin)
    }.sortedWith(compareByDescending<Found> { it.score }.thenBy { it.doc.id }.thenBy { it.page ?: 0 })
    // The same words in two places are one finding found twice, not two that agree.
    val kept = mutableListOf<Found>(); val of = HashMap<String, Int>()
    for (f in ranked) {
        val at = kept.indexOfFirst { same(it.quote, f.quote) }
        if (at >= 0) { if (kept[at].doc.id != f.doc.id) kept[at] = kept[at].copy(also = kept[at].also + f); continue }
        if (kept.size >= most || of.getOrDefault(f.doc.id, 0) >= 5) continue
        of.merge(f.doc.id, 1, Int::plus); kept += f
    }
    return Inquiry(question, words, kept, unread, made.size, real.size)
}

/** One form for “recalled”, “recall” and “recalls”. Only plain endings go, and only from words long enough to keep their sense. */
internal fun root(word: String): String { val w = plainer(word); return if (w.length < 5 || w.any { it !in 'a'..'z' }) w else w.removeSuffix("ies").let { if (it != w) it + "y" else it }.let { x -> listOf("ingly", "edly", "ing", "ed", "es", "ly", "s").firstOrNull { x.endsWith(it) && x.length - it.length >= 4 }?.let { x.removeSuffix(it) } ?: x }.removeSuffix("e") }
/** Whether a word in a text is one of the question's words in another form. */
fun sameRoot(word: String, asked: String) = root(word) == asked
private fun plain(text: String) = folioLinks(text).sortedByDescending { it.start }.fold(text) { t, l -> t.replaceRange(l.start, l.end, l.caption) }.lines().joinToString("\n") { it.replace(Regex("""^\s{0,3}(?:#{1,6}\s+|>\s?|[-*+]\s+(?:\[[ xX]]\s+)?)"""), "") }
private val digits = Regex("\\d+(?:[.,]\\d+)*"); private val denies = Regex("\\b(?:not|no|never|none|without)\\b|n't\\b", RegexOption.IGNORE_CASE)
/** A copy has the same numbers and denies the same things; two studies may share every other word. */
private fun same(a: String, b: String): Boolean { if (digits.findAll(a).map { it.value }.toList() != digits.findAll(b).map { it.value }.toList() || denies.findAll(a).count() != denies.findAll(b).count()) return false; val x = plainer(a).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet(); val y = plainer(b).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet(); val both = (x intersect y).size; return both >= 4 && both.toDouble() / (x union y).size >= .85 }

// ---- Do two findings disagree? ----

enum class Tension(val title: String) { CONFLICT("These disagree"), CONTEXT("Not the same conditions"), SIZE("Same direction, different size") }
data class Contrast(val a: Found, val b: Found, val tension: Tension, val why: String)

/**
 * Where two findings give numbers for the same comparison. It is called a disagreement only if time and people are stated and
 * the same and the direction is opposite; otherwise what differs is named. Anything else is left unsaid, not called agreement.
 */
fun contrasts(found: List<Found>): List<Contrast> {
    val numbers = found.filter { it.printed }.mapNotNull { f -> proposals(f.quote).singleOrNull()?.finding?.takeIf { it.named }?.let { f to it } }
    return numbers.flatMapIndexed { i, (a, x) -> numbers.drop(i + 1).mapNotNull { (b, y0) ->
        if (x.key != y0.key || a.doc.id == b.doc.id) return@mapNotNull null
        val y = if (plainer(x.first.label) == plainer(y0.first.label)) y0 else y0.turned()
        val p = (x.gap as? Outcome.Value)?.amount ?: return@mapNotNull null; val q = (y.gap as? Outcome.Value)?.amount ?: return@mapNotNull null
        val s = x.window?.words; val t = y.window?.words
        val differ = listOfNotNull(if (s != t) "time: ${s ?: "not stated"} and ${t ?: "not stated"}" else null, if (x.sample != y.sample) "people: ${x.sample.ifBlank { "not stated" }} and ${y.sample.ifBlank { "not stated" }}" else null)
        if (p.signum() * q.signum() < 0) if (differ.isEmpty() && s != null && x.sample.isNotBlank()) Contrast(a, b, Tension.CONFLICT, "Both compare ${x.topic} under the same stated conditions, and they point in opposite directions.") else Contrast(a, b, Tension.CONTEXT, "They point in opposite directions, but differ in ${differ.ifEmpty { listOf("conditions neither states") }.joinToString(", and in ")}.")
        else if (p.compareTo(q) != 0) if (differ.isEmpty()) Contrast(a, b, Tension.SIZE, "${x.gap.let { (it as Outcome.Value).size.title }} and ${(y.gap as Outcome.Value).size.title}.") else Contrast(a, b, Tension.CONTEXT, "The difference is ${(x.gap as Outcome.Value).size.title} in one and ${(y.gap as Outcome.Value).size.title} in the other. They differ in ${differ.joinToString(", and in ")}.") else null } }
}

// ---- What a person chose, as a note ----

/** A finding someone kept, with what they make of it. [mine] is theirs and is shown apart from the quotation. */
data class Chosen(val found: Found, val mine: String = "", val rects: List<Rect> = emptyList())

/**
 * The passage a finding stands on in [now], the paper as it is: one that is marked already, or a new mark where the words
 * were located. Null when they cannot be pointed at on a page, so that no link pretends they can.
 */
fun Found.mark(now: Doc, rects: List<Rect>): Excerpt? {
    if (!printed) return null
    now.excerpts.firstOrNull { it.page == page && it.hash == now.pdfHash && it.rects.isNotEmpty() && plainer(it.quote) == plainer(quote) }?.let { return it }
    return if (rects.isEmpty()) null else Excerpt(sourceId = now.id, hash = requireNotNull(now.pdfHash), page = page ?: 0, label = ((page ?: 0) + 1).toString(), rects = rects, quote = quote)
}

/**
 * The note made of what was chosen, and the papers with each quotation marked where it stands. The quotation is never reworded;
 * [Chosen.mine] comes first because it is the note, and the source is what it rests on.
 */
fun compose(question: String, chosen: List<Chosen>, project: String, local: Boolean): Pair<List<Pair<Doc, Doc>>, String> {
    val papers = LinkedHashMap<String, Doc>(); val bases = HashMap<String, Doc>()
    val body = chosen.joinToString("\n\n") { c ->
        val f = c.found
        // Where the words cannot be pointed at on the page, the link leads to the document and does not pretend to a mark.
        val e = f.mark(papers[f.doc.id] ?: f.doc, c.rects)
        val link = if (e == null) "[${linkText(f.place)}](folio://doc/${f.doc.id})" else {
            bases.putIfAbsent(f.doc.id, f.doc); val paper = papers.getOrPut(f.doc.id) { f.doc }
            if (paper.excerpts.none { it.id == e.id }) papers[paper.id] = paper.copy(excerpts = paper.excerpts + e)
            citation(paper, e) }
        (if (c.mine.isBlank()) "" else c.mine.trim() + "\n\n") + "> “${f.quote.replace('\n', ' ')}” $link"
    }
    return papers.filter { (id, d) -> d != bases[id] }.map { (id, d) -> d to bases.getValue(id) } to body
}
fun inquiryNote(question: String, body: String, project: String, local: Boolean) = Doc(title = question.trim().trimEnd('?', ' ').take(90).ifBlank { "Research" }, kind = Kind.DRAFT, project = project, localOnly = local, text = "# ${question.trim()}\n\n$body\n")
