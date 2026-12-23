package folio.research

import folio.Doc
import folio.Hit
import folio.Kind
import folio.uid
import java.time.LocalDate

/**
 * What someone expects before opening a result. It is a draft in their own words with a few named lines, so it syncs, exports and is undone
 * like any other, and an older Folio shows it as it is written. It is a note to oneself, not a registration and not proof of anything.
 */
data class Prediction(
    val id: String, /** The person's sentence, exactly. */ val words: String, val about: String, val mind: String, val written: LocalDate,
    /** The day the result came into this library, when that was earlier. It may have been read before. */ val had: LocalDate?,
    /** Passages this rests on, and what stays closed, as folio links. */ val rests: List<String>, val held: List<String>,
    val opened: LocalDate?, val changed: Boolean?, val why: String, val corrections: List<Pair<LocalDate, String>>
) {
    val rule: Rule? get() = Rule.of(words)
    /** Whether what was expected is what the passage reports. Null when there is no number to compare, and then only the person can say. */
    fun holds(f: Finding?): Boolean? = rule?.holds(f, (f?.gap as? Outcome.Value)?.size)
    /** How far it lies from what was expected, when both are told in the same way. It is a plain distance and no test of significance. */
    fun misses(gap: Outcome.Value): String = rule?.takeIf { !it.relative }?.let { r -> val by = (gap.amount - r.threshold).abs(); if (by.signum() == 0) "" else ", " + gap.copy(amount = by).short + (if (gap.amount < r.threshold) " below" else " above") + " the ${plain(r.threshold)} you named" }.orEmpty()
}

/** Every prediction carries it, so that the few can be found among thousands of notes without opening those. */
internal const val PREDICTED = "folio-prediction"
private val MARK = mapOf("about" to "About", "mind" to "Would change my mind", "rests" to "Rests on", "held" to "Held back", "opened" to "Opened on", "changed" to "It changed my mind", "corrected" to "Corrected on")
private val target = Regex("""\]\((folio://(?:doc|excerpt)/[^)\s]+)\)""")

/** A new checkpoint. [held] and [rests] are links with the words to show for them; what is held back is named and never quoted. */
fun prediction(words: String, about: String, mind: String, rests: List<Pair<String, String>>, held: List<Pair<String, String>>, had: LocalDate?, today: LocalDate, project: String, private: Boolean): Doc {
    require(words.isNotBlank()) { "Write what you expect." }; require(held.isNotEmpty()) { "Choose the result that stays closed." }
    fun one(t: String) = t.trim().replace(Regex("\\s+"), " ")
    fun links(l: List<Pair<String, String>>) = l.joinToString(", ") { (to, name) -> "[${one(name).replace("[", "(").replace("]", ")")}]($to)" }
    val text = buildString {
        append("# What I expect\n\n${words.trim().lines().joinToString("\n") { "> $it" }}\n\n")
        append("- Written on $today" + (if (had != null && had < today) ", and the result has been in this library since $had, so I may have read it before" else ", before opening the result") + "\n")
        if (about.isNotBlank()) append("- ${MARK["about"]}: ${one(about)}\n"); if (mind.isNotBlank()) append("- ${MARK["mind"]}: ${one(mind)}\n"); if (rests.isNotEmpty()) append("- ${MARK["rests"]}: ${links(rests)}\n"); append("- ${MARK["held"]}: ${links(held)}\n")
    }
    return Doc(id = uid(), title = "I expect: " + one(words).let { if (it.length <= 60) it else it.take(57).trimEnd() + "…" }, kind = Kind.DRAFT, project = project, localOnly = private, tags = listOf(PREDICTED), text = text)
}

fun Doc.prediction(): Prediction? {
    if (PREDICTED !in tags || deleted) return null; val lines = text.lines(); fun line(k: String) = lines.firstOrNull { it.startsWith("- ${MARK[k]}") }?.removePrefix("- ${MARK[k]}")?.trimStart(':', ' ')?.trim().orEmpty()
    fun day(t: String) = Regex("""\d{4}-\d{2}-\d{2}""").find(t)?.let { runCatching { LocalDate.parse(it.value) }.getOrNull() }
    fun links(k: String) = target.findAll(line(k)).map { it.groupValues[1] }.toList()
    val said = lines.dropWhile { !it.startsWith("> ") }.takeWhile { it.startsWith(">") }.joinToString("\n") { it.removePrefix(">").removePrefix(" ") }.trim(); val made = lines.firstOrNull { it.startsWith("- Written on ") }.orEmpty(); val written = day(made) ?: return null; if (said.isEmpty()) return null
    val mind = line("changed"); return Prediction(id, said, line("about"), line("mind"), written, day(made.substringAfter("since ", "")), links("rests"), links("held"), day(line("opened")), mind.lowercase().let { if (it.startsWith("yes")) true else if (it.startsWith("no")) false else null }, mind.substringAfter(", because ", "").trim(),
        lines.filter { it.startsWith("- ${MARK["corrected"]}") }.mapNotNull { l -> day(l)?.let { it to l.substringAfter(": ", "").trim() } })
}
private fun Doc.adding(line: String) = copy(text = text.trimEnd() + "\n" + line + "\n")
/** From today on the result is no longer held back. What was written before stays word for word. */
fun Doc.opening(today: LocalDate, seen: String): Doc = prediction().let { p -> requireNotNull(p); if (p.opened != null) this else adding("\n- ${MARK["opened"]} $today" + if (seen.isBlank()) "" else ": ${seen.trim().replace(Regex("\\s+"), " ")}") }
/** Only the person says this. Reading or editing never does. */
fun Doc.concluding(changed: Boolean, because: String): Doc { val p = requireNotNull(prediction()); require(p.opened != null) { "Open the result first." }; val line = "- ${MARK["changed"]}: ${if (changed) "yes" else "no"}" + if (because.isBlank()) "" else ", because " + because.trim().replace(Regex("\\s+"), " ")
    return if (p.changed == null) adding(line) else copy(text = text.lines().joinToString("\n") { if (it.startsWith("- ${MARK["changed"]}")) line else it }) }
/** What was expected is never rewritten. A correction stands below it with its day and reason. */
fun Doc.correcting(today: LocalDate, reason: String): Doc { requireNotNull(prediction()); require(reason.isNotBlank()) { "Say what is corrected and why." }; return adding("- ${MARK["corrected"]} $today: ${reason.trim().replace(Regex("\\s+"), " ")}") }

/** What nobody may be shown yet: whole papers and single passages that a prediction still holds back. */
class Held(docs: Collection<Doc>) {
    private val links = docs.mapNotNull { it.prediction() }.filter { it.opened == null }.flatMap { it.held }.toSet(); private val whole = links.filter { it.startsWith("folio://doc/") }.map { it.substringAfterLast('/') }.toSet(); private val passages = links.filter { it.startsWith("folio://excerpt/") }.map { it.substringAfterLast('/') }.toSet()
    val none get() = links.isEmpty()
    fun holds(doc: String) = doc in whole
    /** Whether a picture of this page would show what is held back. */
    fun covers(d: Doc, page: Int) = d.id in whole || d.excerpts.any { it.id in passages && it.page == page }
    fun passage(id: String) = id in passages
    /** The document without what is held back: no passage, no note on it, and none of its words on the page. Null when all of it is. */
    fun cover(d: Doc): Doc? { if (d.id in whole) return null; if (passages.isEmpty()) return d; val shut = d.excerpts.filter { it.id in passages }; if (shut.isEmpty()) return d
        val pages = d.pageText.mapIndexed { i, t -> shut.filter { it.page == i }.fold(t) { page, e -> val words = e.quote.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }; val said = if (words.isEmpty()) null else Regex(words.joinToString("\\s+") { Regex.escape(it) }); if (said == null || !said.containsMatchIn(page)) "" else said.replace(page, " ") } }
        return d.copy(pageText = pages, excerpts = d.excerpts - shut.toSet(), strokes = d.strokes.filterNot { s -> shut.any { it.page == s.page } && s.link?.substringAfterLast('/') in passages }) }
    /** For a search over the whole library: the paper is there, and what it says stays closed. */
    fun mask(h: Hit): Hit = if (shows(h)) h else h.copy(snippet = "Held back until you open it from what you expected", page = null, offset = null, ink = null)
    fun shows(h: Hit): Boolean = h.doc.id !in whole && h.doc.excerpts.none { it.id in passages && (h.page == null || it.page == h.page) }
}
fun List<Doc>.withoutHeld(): List<Doc> { val h = Held(this); return if (h.none) this else mapNotNull(h::cover) }

/** What can stay closed: every paper, and every passage marked in one. A passage is told by its place and never by its words. */
fun holdable(docs: List<Doc>, forPrivate: Boolean, project: String): List<Pair<String, String>> = docs.filter { !it.deleted && it.kind == Kind.PDF && (forPrivate || !it.localOnly) }.sortedByDescending { it.project == project }.flatMap { d -> val name = citeLabel(d)
    listOf("folio://doc/${d.id}" to "$name, all of it") + d.excerpts.groupBy { it.page }.toSortedMap().values.flatMap { l -> l.mapIndexed { i, e -> "folio://excerpt/${e.id}" to "$name, p. ${e.label}" + if (l.size > 1) ", passage ${i + 1} of ${l.size} there" else "" } } }

/** What was expected beside what the result says, when it is open. */
class Compared(val prediction: Prediction, val places: List<Pair<String, String>>, /** The words of the result, only once it is open. */ val result: String, val verdict: String)
fun Doc.compared(docs: List<Doc>): Compared? { val p = prediction() ?: return null; val found = p.held.map { l -> val id = l.substringAfterLast('/'); val d = if ("/doc/" in l) docs.firstOrNull { it.id == id } else docs.firstOrNull { x -> x.excerpts.any { it.id == id } }; Triple(l, d, d?.excerpts?.firstOrNull { it.id == id }) }
    val places = found.map { (l, d, e) -> l to if (d == null) "Not in this library any more" else citeLabel(d) + (e?.let { ", p. ${it.label}" } ?: "") }; if (p.opened == null) return Compared(p, places, "", "")
    val sure = found.mapNotNull { it.third }.mapNotNull { e -> e.finding() }.singleOrNull(); val read = if (sure != null) null else found.flatMap { (_, d, e) -> if (e != null) proposals(e.quote) else d?.pageText.orEmpty().flatMap(::proposals) }.singleOrNull(); val f = sure ?: read?.finding; val how = if (sure != null || f == null) "" else " Folio read that from the passage; you have not confirmed the values."
    val gap = (f?.gap as? Outcome.Value)?.size
    return Compared(p, places, found.mapNotNull { it.third?.quote?.takeIf(String::isNotBlank) }.joinToString("\n").ifBlank { read?.quote.orEmpty() }, when (p.holds(f)) { true -> "As expected: it is ${gap!!.title}.$how"; false -> "Not as expected: it is ${gap!!.title}${p.misses(gap)}.$how"; null -> "Folio cannot compare this by itself. Read both and say so." }) }
