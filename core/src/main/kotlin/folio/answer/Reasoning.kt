package folio.answer

import folio.compute.Exact
import folio.compute.Formula
import folio.compute.Refused
import folio.compute.Term
import java.io.OutputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Chosen sections as something another person can read and work out again without Folio: an explanation in Markdown and a list of what goes
 * into every number. Sources are named and not copied. No note, handwriting, link, path or address of this library goes along, and what stays
 * behind is counted. That it comes out right says nothing about whether a source is genuine or a statement true.
 */
class Reasoning private constructor(private val a: Answer, private val parts: List<Section>, private val places: (Source) -> String, private val quotes: Set<String>, private val changed: Set<String>, private val day: LocalDate) {
    private val cited = parts.flatMap { Check.cites(it.words) }.toSet().let { named -> a.sources.filter { it.alias.uppercase() in named } }
    private val alias = cited.withIndex().associate { (i, s) -> s.alias.uppercase() to "S${i + 1}" }
    private val ground = Check.ground(a)
    private class Sum(val written: String, val term: Term, val result: Exact, val shown: BigDecimal, val factor: Exact)
    private val sums = ArrayList<Pair<String, Sum>>(); private val figures = ArrayList<Pair<String, Live>>()
    private val claims = parts.map { s -> Claim(s) }
    private inner class Claim(val s: Section) {
        val sums = s.now.blocks.filter { it.part == Part.CALCULATION }.flatMap { it.text.lines() }.mapNotNull(::sum).map { x -> "K${this@Reasoning.sums.size + 1}".also { this@Reasoning.sums += it to x } }
        val figures = s.now.blocks.mapNotNull { Live.of(it) }.map { x -> "F${this@Reasoning.figures.size + 1}".also { this@Reasoning.figures += it to x } }
        val from = Check.cites(s.words).map { c -> alias[c] ?: "unresolved" }
        val notes = Check.of(a, s, ground).map { (when (it.kind) { Remark.Kind.FOUND -> "checked"; Remark.Kind.OPEN -> "open"; Remark.Kind.TROUBLE -> "mismatch" }) to it.text } + (if (Check.cites(s.words).any { it in changed }) listOf("stale" to "The source has changed since this was written") else emptyList()) + (if (s.cut) listOf("open" to "The answer stopped here") else emptyList())
    }
    /** One written sum, when it is one that comes out. Others stay words, with the remark that says so. */
    private fun sum(line: String): Sum? = try { val t = Reader.bare(line).replace(Answer.CITE, "").trim().trimEnd('.'); val sides = t.split('=', '≈').map { it.trim() }; val left = sides[0].substringAfterLast(':').trim(); val f = Formula.read("value = " + left.replace('*', '×'))
        val result = Check.worth(left); val last = sides.last(); val shown = Regex("""[-−]?\d+(?:,\d{3})*(?:\.\d+)?""").find(last)?.value?.replace(",", "")?.replace('−', '-')?.toBigDecimal(); if (result == null || shown == null || sides.size < 2 || f.term.names().isNotEmpty()) null else {
            val factor = if (result.percent && Regex("points?|pp$", RegexOption.IGNORE_CASE).containsMatchIn(last)) Exact.of(1L) / Exact.of(100L) else Check.worth(last)?.let { w -> if (w.number == Exact.of(0L)) Exact.of(1L) else w.value / w.number }; factor?.let { Sum(t, f.term, result.value, shown, it) } } } catch (_: Refused) { null }

    /** What leaves this library, to be read before it does. */
    val inventory: List<String> get() = buildList {
        add("${parts.size} ${if (parts.size == 1) "section" else "sections"} as ${if (parts.any { it.now.by == By.MODEL }) "they stand here, marked as written by AI" else "they stand here"}"); if (cited.isNotEmpty()) add("${cited.size} ${if (cited.size == 1) "source" else "sources"}, named by citation" + if (quotes.isEmpty()) " and not quoted" else ", ${cited.count { it.alias in quotes }} quoted")
        if (sums.isNotEmpty()) add("${sums.size} ${if (sums.size == 1) "calculation" else "calculations"} with everything that goes in"); if (figures.isNotEmpty()) add("${figures.size} ${if (figures.size == 1) "figure" else "figures"} with the values shown")
        val open = claims.flatMap { it.notes }.count { it.first != "checked" }; if (open > 0) add("$open ${if (open == 1) "remark" else "remarks"} on what is not settled"); add("Left out: " + listOfNotNull("${a.shown.size - parts.size} other ${if (a.shown.size - parts.size == 1) "section" else "sections"}".takeIf { a.shown.size > parts.size }, "the notes themselves, handwriting, full papers, earlier wordings and anything about this device").joinToString(", "))
    }
    private fun text(b: Block) = Answer.CITE.replace(Writer.markdown(b)) { m -> "[" + m.groupValues[1].uppercase().split(Regex("[,;]\\s*")).joinToString(", ") { alias[it.trim()] ?: "unresolved" } + "]" }.replace(Regex("""\[([^\]]*)]\((?:folio|file):[^)]*\)"""), "$1").replace(Regex("""(?:folio|file)://\S+"""), "(link left out)")
    val markdown: String get() = buildString {
        append("# ${a.title}\n\nWritten down on $day. The numbers can be worked out again from manifest.json without Folio.\n")
        claims.forEachIndexed { i, c -> append("\n## C${i + 1}\n\n" + c.s.now.blocks.joinToString("\n\n", transform = ::text) + "\n\n*" + when (c.s.now.by) { By.MODEL -> "Written by AI (${c.s.now.route.ifBlank { a.route }})"; By.FOLIO -> "Put together by Folio without AI"; By.PERSON -> "Written by the person who kept this" } + "*\n"); c.notes.forEach { (k, t) -> append("- ${when (k) { "checked" -> "Checked"; "stale" -> "Out of date"; "mismatch" -> "Does not match"; else -> "Open" }}: $t\n") } }
        if (cited.isNotEmpty()) { append("\n## Sources\n\n"); for (s in cited) append("- ${alias[s.alias.uppercase()]}: ${places(s)}" + (if (s.alias in quotes) " — “${s.text.replace(Regex("\\s+"), " ")}”" else " (words not included)") + "\n") }
        append("\n## What this shows\n\nThe calculations can be repeated from what is listed. That does not show that a source is genuine, that a statement is true, or that its author agrees.\n")
    }
    private fun exact(v: Exact) = "${v.over}/${v.under}"
    private fun tree(t: Term): JsonElement = when (t) { is Term.Value -> JsonPrimitive(exact(t.amount.value)); is Term.Name -> throw Refused("A name has no value here."); is Term.Minus -> buildJsonObject { put("op", "neg"); put("a", tree(t.of)) }; is Term.Power -> buildJsonObject { put("op", "pow"); put("a", tree(t.of)); put("n", t.n) }
        is Term.Two -> buildJsonObject { put("op", when (t.sign) { '+' -> "add"; '−', '-' -> "sub"; '×', '*' -> "mul"; else -> "div" }); put("a", tree(t.a)); put("b", tree(t.b)) } }
    val manifest: String get() = Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), buildJsonObject {
        put("folio_reasoning", 1); put("title", a.title); put("made", day.toString())
        putJsonArray("sources") { for (s in cited) addJsonObject { put("alias", alias[s.alias.uppercase()]); put("citation", places(s)); put("quote", if (s.alias in quotes) JsonPrimitive(s.text) else kotlinx.serialization.json.JsonNull) } }
        putJsonArray("claims") { claims.forEachIndexed { i, c -> addJsonObject { put("alias", "C${i + 1}"); put("text", c.s.now.blocks.joinToString("\n\n", transform = ::text)); put("by", when (c.s.now.by) { By.MODEL -> "ai"; By.FOLIO -> "folio"; By.PERSON -> "person" }); putJsonArray("sources") { c.from.forEach { add(it) } }; putJsonArray("calculations") { c.sums.forEach { add(it) } }; putJsonArray("figures") { c.figures.forEach { add(it) } }; putJsonArray("remarks") { c.notes.forEach { (k, t) -> addJsonObject { put("kind", k); put("text", t) } } } } } }
        putJsonArray("calculations") { for ((k, x) in sums) addJsonObject { put("alias", k); put("written", x.written); put("expression", tree(x.term)); put("result", exact(x.result)); put("shown", x.shown.toPlainString()); put("factor", exact(x.factor)); put("rounding", "half to even or half up, to the places shown") } }
        putJsonArray("figures") { for ((k, l) in figures) addJsonObject { put("alias", k); put("kind", l.kind); put("given", l.given()); figure(l) } }
        putJsonObject("left_out") { put("sections", a.shown.size - parts.size); put("quotes", cited.count { it.alias !in quotes }) }
    })
    private fun JsonObjectBuilder.figure(l: Live) { fun JsonArrayBuilder.all(v: List<Exact>) = v.forEach { add(exact(it)) }
    when (l) {
        is Graph -> { putJsonArray("parts") { all(l.parts) }; putJsonArray("points") { for (i in 0..10) { val x = l.from + (l.to - l.from) / Exact.of(10L) * Exact.of(i.toLong()); add(kotlinx.serialization.json.buildJsonArray { all(listOf(x, l.at(x))) }) } } }
        is Rates -> { putJsonArray("rows") { for ((i, r) in l.counts.withIndex()) addJsonObject { put("name", r.first); putJsonArray("counts") { r.second.forEach { (n, t) -> add(kotlinx.serialization.json.buildJsonArray { add(n); add(t) }) } }; put("together", l.pooled(i)?.let(::exact)); put("equal_mix", l.even(i)?.let(::exact)) } } }
        is Attention -> { put("size", l.dimension); putJsonArray("scores") { l.raw.forEach { add(it) } }; putJsonArray("divided") { l.divided.forEach { add(it) } }; putJsonArray("undivided") { l.undivided.forEach { add(it) } } } } }

    fun write(out: OutputStream) { ZipOutputStream(out).use { z -> for ((n, t) in listOf("explanation.md" to markdown, "manifest.json" to manifest)) { z.putNextEntry(ZipEntry(n).apply { time = 0 }); z.write(t.toByteArray()); z.closeEntry() } } }

    companion object {
        /** [places] gives the citation of a source. [private] is every document that may not leave; one of them in what an answer was made from stops the export. */
        fun of(a: Answer, ids: List<String>, places: (Source) -> String, private: (String) -> Boolean, quotes: Set<String> = emptySet(), changed: Set<String> = emptySet(), day: LocalDate = LocalDate.now()): Reasoning {
            if (a.grounds.any(private)) throw Refused("This was made from a note that stays on this device, so it cannot be exported."); val parts = a.shown.filter { it.id in ids }; if (parts.isEmpty()) throw Refused("Choose a section to export."); return Reasoning(a, parts, places, quotes, changed, day) }
    }
}
