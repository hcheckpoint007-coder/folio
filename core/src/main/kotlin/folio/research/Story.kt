package folio.research

import folio.*
import folio.compute.*

/*
 * How one sentence, or one calculated line, came to say what it says. It is read from the versions Folio keeps anyway:
 * nothing is stored for it, and no version is changed by looking. What a person believed then and what the sources say
 * now are told apart, and an old version is never judged by a source that came later.
 */

enum class Turn(val title: String) {
    WRITTEN("Written"), REWORDED("Reworded"), SOURCED("Source added"), UNSOURCED("Source removed"), CONFIRMED("Confirmed for calculating"),
    VALUE("A value changed"), KEPT("Left as it is"), EDITION("A newer edition was accepted")
}

/** A passage as it stood in a story. */
data class Backing(val passage: String, val place: String, val quote: String)

/** One change. [was] is empty at the beginning. [version] is the version of the note in which it first stood. */
data class Moment(val turn: Turn, val at: Long, val was: String, val now: String, val sources: List<Backing> = emptyList(), val version: String? = null, /** It came in with changes from another device. */ val arrived: Boolean = false)

/** [doubts] is what the sources say today against the words as they stand today. [cut] means older versions were not read. */
data class Story(val words: String, val moments: List<Moment>, val doubts: List<String>, val cut: Boolean, val versions: Int, /** The version these words stand in now. */ val head: String)

private const val MOST_VERSIONS = 600

/** The line of versions that led to the present one, newest first and read one at a time: the way back through a joining takes the side that was written last. */
private class Lineage(history: List<Revision>, head: String?, private val until: Long = System.nanoTime() + 5_000_000_000L) {
    var cut = false; private set
    var count = 0; private set
    val versions: Sequence<Pair<Revision, Boolean>> = sequence {
        var want = setOfNotNull(head); var read = 0
        for (i in history.indices) {
            if (read++ >= MOST_VERSIONS || System.nanoTime() > until) { cut = true; break }
            val r = history[i]; if (want.isNotEmpty() && r.id !in want) continue
            count++; yield(r to (r.parents.size > 1)); want = r.parents.toSet(); if (want.isEmpty()) break
        }
    }
}
/** One version without its document, which may be large. */
private class At(val id: String, val time: Long, val joined: Boolean) { constructor(r: Pair<Revision, Boolean>) : this(r.first.id, r.first.timestamp, r.second) }

private class PastWords(val start: Int, val raw: String) {
    val words = unlinked(raw); val key = plainer(words); val set = key.split(Regex("[^\\p{L}\\p{N}%.]+")).map { it.trim('.') }.filter { it.isNotEmpty() }.toSet()
    val cites = folioLinks(raw).filter { it.kind == LinkKind.EXCERPT }.map { it.id }.distinct()
}
private val linkText = Regex("""\s?\[([^\[\]]*)]\(folio://[^)\s]*\)""")
/** The sentence without its links, as it is read. */
private fun unlinked(raw: String) = raw.replace(linkText, "").replace(Regex("""^\s*(?:[-*+]|\d+[.)]|#{1,6}|>)\s+"""), "").replace(Regex("\\s+"), " ").trim()

private val ends = Regex("""[.!?][”"’')]?\s+""")
private fun wordings(text: String): List<PastWords> {
    val out = ArrayList<PastWords>(); val links = folioLinks(text); var from = 0
    for (line in text.split('\n')) {
        val cuts = mutableListOf(0); for (m in ends.findAll(line)) { val at = m.range.last + 1; if (links.none { from + at - 1 in it.start until it.end } && at < line.length) cuts += at }
        cuts.forEachIndexed { i, a -> val b = cuts.getOrElse(i + 1) { line.length }; val s = PastWords(from + a, line.substring(a, b)); if (s.words.isNotEmpty()) out += s }
        from += line.length + 1
    }
    return out
}

/** The same sentence in an earlier version: the very words, or the ones most like them. Two that are equally like it are nobody's earlier words. */
private fun earlier(of: PastWords, all: List<PastWords>): PastWords? {
    all.filter { it.raw.trim() == of.raw.trim() }.minByOrNull { kotlin.math.abs(it.start - of.start) }?.let { return it }
    val near = all.map { s -> val both = (s.set intersect of.set).size.toDouble(); s to (if (s.set.isEmpty()) 0.0 else both / (s.set union of.set).size) + if (s.cites.any(of.cites::contains)) .25 else 0.0 }.sortedByDescending { it.second }
    val best = near.firstOrNull()?.takeIf { it.second >= .5 } ?: return null
    return best.first.takeIf { near.size == 1 || near[1].second < best.second - .05 || near[1].first.key == best.first.key }
}

/** A passage that is gone, or that this note may not show, is still a source it had. */
private fun backing(id: String, docs: List<Doc>): Backing = docs.firstOrNull { d -> !d.deleted && d.excerpts.any { it.id == id } }?.let { d -> d.excerpts.first { it.id == id }.let { e -> Backing(id, citeLabel(d) + if (e.label.isBlank()) "" else ", p. ${e.label}", e.quote.trim()) } } ?: Backing(id, "A passage that is not available here", "")

/** When a newer edition was accepted in place of a passage this text rested on, and what it says. [papers] gives a paper's versions, newest first. */
private fun editions(cited: Set<String>, evidence: Evidence, papers: (String) -> List<Revision>): List<Moment> = cited.mapNotNull { evidence[it] }.flatMap { first ->
    val until = System.nanoTime() + 3_000_000_000L; val out = ArrayList<Moment>(); var at = first; val seen = hashSetOf(first.id)
    while (true) { val next = evidence.replacement(at)?.takeIf { seen.add(it.id) } ?: break
        var since = 0L; val all = papers(next.source.id); for (i in all.indices) { if (i > MOST_VERSIONS || System.nanoTime() > until) { since = 0L; break }; val r = all[i]; if (r.doc.excerpts.any { it.id == next.id }) since = r.timestamp else break }
        out += Moment(Turn.EDITION, since, at.excerpt.quote.trim(), next.excerpt.quote.trim(), listOf(Backing(next.id, next.place, next.excerpt.quote.trim()))); at = next }
    out
}

/**
 * The story of the sentence that stands at [start] in the newest version of a draft. [docs] are the notes this one may
 * see. Earlier words are found by their wording and their links, so a sentence written anew begins a new story.
 */
fun story(history: List<Revision>, head: String?, start: Int, docs: List<Doc>, evidence: Evidence, papers: (String) -> List<Revision>): Story? {
    val line = Lineage(history, head); val steps = line.versions.iterator(); if (!steps.hasNext()) return null
    val newest = steps.next(); val now = newest.first
    var at = wordings(now.doc.text).lastOrNull { it.start <= start } ?: return null; val today = at; val cited = at.cites.toMutableSet()
    val out = ArrayList<Moment>(); var text = now.doc.text; var since = At(newest); var ended = false
    fun turn(old: PastWords?, new: PastWords) {
        val v = since; fun add(t: Turn, was: String, says: String, from: List<String> = emptyList()) { out += Moment(t, v.time, was, says, from.map { backing(it, docs) }, v.id, v.joined) }
        if (old == null) { add(Turn.WRITTEN, "", new.words, new.cites); return }
        // Newest first, like everything here: what changed last in one saving is told last.
        (new.cites - old.cites.toSet()).takeIf { it.isNotEmpty() }?.let { add(Turn.SOURCED, old.words, new.words, it) }
        (old.cites - new.cites.toSet()).takeIf { it.isNotEmpty() }?.let { add(Turn.UNSOURCED, old.words, new.words, it) }
        if (old.words != new.words) add(Turn.REWORDED, old.words, new.words)
    }
    for (next in steps) {
        val t = next.first.doc.text; if (t === text || t == text) { since = At(next); continue }
        val old = earlier(at, wordings(t)); if (old == null) { turn(null, at); ended = true; break }
        if (old.raw.trim() != at.raw.trim()) turn(old, at); cited += old.cites; at = old; text = t; since = At(next)
    }
    if (!ended && !line.cut) turn(null, at)
    for ((what, day) in now.doc.kept()) if (what.first in cited && what.second in today.key.replace(",", " ").replace(Regex("\\s+"), " "))
        out += Moment(Turn.KEPT, runCatching { java.time.LocalDate.parse(day).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrDefault(0), "", what.second)
    val statement = evidence.statements.firstOrNull { it.doc.id == now.doc.id && it.start <= today.start + today.raw.length && it.end > today.start }
    val doubts = statement?.open.orEmpty().map { "${it.check.title}: ${it.why}" } + today.cites.filter { id -> docs.none { d -> !d.deleted && d.excerpts.any { it.id == id } } }.map { "A passage this rests on is no longer here." }
    return Story(today.words, (out + editions(cited, evidence, papers)).sortedBy { if (it.turn == Turn.KEPT) it.at + 86_399_999 else it.at }, doubts.distinct(), line.cut, line.count, now.id)
}

/** The story of a calculated line: when it was confirmed, what it rested on and what it came to, each time that changed. */
fun story(history: List<Revision>, head: String?, line: String, docs: List<Doc>, evidence: Evidence, papers: (String) -> List<Revision>): Story? {
    val lineage = Lineage(history, head); val steps = lineage.versions.iterator(); if (!steps.hasNext()) return null
    val newest = steps.next(); val now = newest.first.doc
    class State(val text: String, val comes: String, val given: Map<String, String>, val cites: Map<String, String>)
    fun state(d: Doc): State? { val w = Working(d); val l = w[line] ?: return null; val done = w.work(); val k = done.getValue(line)
        val on = ((k as? Worked.Known)?.rests.orEmpty() + line).mapNotNull(w::get).filter { it.formula?.given != null }
        return State(l.text, if (k is Worked.Known) k.amount.said() else "no result", on.associate { it.name to it.formula!!.given!!.write() }, on.mapNotNull { x -> x.passage?.let { x.name to it } }.toMap()) }
    val first = state(now) ?: return null; val out = ArrayList<Moment>(); var at = first; var since = At(newest); var ended = false; val cited = at.cites.values.toMutableSet()
    fun says(s: State) = if (s.given.keys.singleOrNull()?.let { s.text.startsWith(it) } == true) s.text else "${s.text.removeSuffix("=").trim()} → ${s.comes}"
    fun begin() { out += Moment(Turn.CONFIRMED, since.time, "", says(at), at.cites.values.distinct().map { backing(it, docs) }, since.id, since.joined) }
    for (next in steps) {
        val old = state(next.first.doc); if (old == null) { begin(); ended = true; break }
        val v = since
        if (old.text != at.text) out += Moment(Turn.REWORDED, v.time, says(old), says(at), emptyList(), v.id, v.joined)
        else if (old.given != at.given || old.comes != at.comes) {
            val moved = (old.given.keys + at.given.keys).filter { old.given[it] != at.given[it] }
            fun list(s: State) = moved.joinToString(", ") { "$it = ${s.given[it] ?: "open"}" }.ifEmpty { s.text } + " → ${s.comes}"
            out += Moment(Turn.VALUE, v.time, list(old), list(at), moved.mapNotNull { at.cites[it] }.map { backing(it, docs) }, v.id, v.joined)
        }
        cited += old.cites.values; at = old; since = At(next)
    }
    if (!ended && !lineage.cut) begin()
    val w = Working(now); val k = w.work().getValue(line); val on = ((k as? Worked.Known)?.rests.orEmpty() + line).mapNotNull(w::get)
    val doubts = (if (k is Worked.Open) listOf(k.why) else emptyList()) + on.mapNotNull { l -> (if (lost(l, docs, now.localOnly)) "The passage it was taken from is no longer here." else origin(l, docs, evidence, now.localOnly)?.doubt)?.let { "${l.title}: $it" } }
    return Story(says(first), (out + editions(cited, evidence, papers)).sortedBy { if (it.turn == Turn.KEPT) it.at + 86_399_999 else it.at }, doubts, lineage.cut, lineage.count, newest.first.id)
}
