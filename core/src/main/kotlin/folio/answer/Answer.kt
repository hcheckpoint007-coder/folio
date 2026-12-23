package folio.answer

import folio.assistant.inert
import folio.assistant.unaddressed
import kotlinx.serialization.Serializable

/**
 * An answer as a document: sections a person can read, question, change and keep one at a time.
 *
 * A model writes plain Markdown with a few simple habits ([Reader]); nothing it writes is run, opened or loaded. What a
 * section becomes on screen is decided here and drawn by the app's own code. Every change to a section is a new version
 * beside the old ones, so nothing a person has read or written is ever replaced by a later reply.
 */
@Serializable enum class Part { HEADING, TEXT, LIST, EQUATION, TABLE, CHART, DIAGRAM, QUOTE, CODE, EXAMPLE, DETAIL, QUESTION, CALCULATION, CAUTION,
    /** A figure that can be tried out. Only what goes in is kept; Folio works the rest out. */ LIVE }

/** Who these words are from. Folio's own sections are quotations and sums it can show the ground for. */
@Serializable enum class By { MODEL, FOLIO, PERSON }

@Serializable data class Item(val text: String, val depth: Int = 0)

@Serializable data class Block(
    val part: Part, val text: String = "",
    /** A heading's rank, the first number of a numbered list (0 for a plain one), 1 for a line chart. */ val level: Int = 0,
    val items: List<Item> = emptyList(),
    /** A table with its heads first; a chart as "", the names along the axis, then one row for each series; a diagram's arrows as from, to, words. */ val rows: List<List<String>> = emptyList(),
    val inner: List<Block> = emptyList(),
    /** Rows or items that were written but are not shown, because there were too many. */ val more: Int = 0,
) {
    /** All words in it, for checking, searching and reading aloud. */
    /** Everything in it as words, for reading aloud and for comparing. A figure is what it shows, not what goes in. */
    val words: String get() = if (part == Part.LIVE) Writer.plain(this) else buildList { if (text.isNotBlank()) add(text); items.forEach { add(it.text) }; rows.forEach { add(it.joinToString(" | ")) }; inner.forEach { add(it.words) } }.joinToString("\n")
}

/** One wording of a section. [why] says how it came about, like “Simpler” or “Your change”. */
@Serializable data class Version(val blocks: List<Block>, val by: By, val why: String = "", val at: Long = 0, /** Which model wrote it, in words. */ val route: String = "")

/**
 * A section and everything it has been. [shown] is the version the person stands on; a later one that is not shown is a
 * proposal and waits beside it. [cut] means the reply ended in the middle of it.
 */
@Serializable data class Section(val id: String, val versions: List<Version>, val shown: Int = 0, val removed: Boolean = false, val cut: Boolean = false, /** Where it was kept, as document ids. */ val kept: List<String> = emptyList()) {
    val now get() = versions[shown.coerceIn(versions.indices)]
    val words get() = now.blocks.joinToString("\n") { it.words }
    val heading get() = now.blocks.firstOrNull()?.part == Part.HEADING
    /** The proposal that waits, if there is one. */
    val waiting: Int? get() = versions.lastIndex.takeIf { it > shown && versions[it].by != By.PERSON }
}

/** What an answer may rest on. Only [alias] and [text] ever leave; the rest is how to find it again here. */
@Serializable data class Source(val alias: String, val text: String, val place: String, val doc: String, val head: String = "", val passage: String? = null, val page: Int? = null,
                                /** What the person selected to ask about. It is theirs already, so it is neither linked nor counted as evidence. */ val own: Boolean = false,
                                /** A page on the internet, as the search service listed it, and the day it was found. */ val url: String = "", val found: String = "") {
    /** The same words in the same place, so that leaving them out can be remembered. */
    val key get() = LeftOut.key(doc, page, text)
}

/**
 * How far an explanation goes. Quick answer, Step by step and Deep explanation are the three anyone is offered; the other five stay under More for those who
 * want them. Stored by name, so every answer kept at an older depth reads as it was.
 */
@Serializable enum class Depth(val title: String, val ask: String) {
    QUICK("Quick answer", "Give the shortest useful answer first, in two to four sentences in plain words. No headings. Then stop."),
    STEPS("Step by step", "Explain step by step in numbered steps, one idea or one line of working each, in plain words. Show the working for any calculation, and say what each step does."),
    DEEP("Deep explanation", "Explain thoroughly: what it is, how it works, why it holds, a worked example, where it stops being true, and how it connects to nearby ideas. State each assumption before it is used, and put formulas in \$\$ lines."),
    GLANCE("Glance", "Answer in two or three sentences. No headings."),
    INTUITION("Intuition", "Build the intuition first: one everyday comparison, then what it stands for here, then where the comparison stops being true."),
    EXAMPLES("Examples", "Work through one or two small concrete examples with numbers, step by step. Make up no data; say when a number is only an example."),
    DERIVATION("Technical derivation", "Give the technical derivation step by step. State each assumption before it is used, and put formulas in \$\$ lines."),
    RESEARCH("Research", "Say what is established, what is disputed and what is not known here. Name the limits of each source, and end with the one thing most worth looking up next."),
    ;
    val primary get() = this in main
    companion object {
        /** The three every explanation is offered at. */
        val main = listOf(QUICK, STEPS, DEEP)
        /** The others, offered under More. */
        val more = listOf(GLANCE, INTUITION, EXAMPLES, DERIVATION, RESEARCH)
    }
}

@Serializable enum class Finish { WHOLE, STOPPED, FAILED }

@Serializable data class Answer(
    val id: String, val question: String, val depth: Depth = Depth.GLANCE,
    /** The document it was asked from, and how that document stood. */ val doc: String, val head: String = "",
    val sources: List<Source> = emptyList(), val sections: List<Section> = emptyList(),
    /** In words, as the person saw it when asking: “ChatGPT plan · GPT 6”, or “On this tablet”. */ val route: String = "", val made: Long = 0,
    val finish: Finish = Finish.WHOLE, /** What was asked about, when that was not a passage with an alias. */ val about: String = "",
    val key: String = "",
    /** Every document it was made from, also those that are no source: a note beside this one, or what was said before. It is as private as the most private of them. */ val from: List<String> = emptyList(), val v: Int = 1,
) {
    val shown get() = sections.filter { !it.removed }
    operator fun get(section: String) = sections.firstOrNull { it.id == section }
    private fun with(id: String, change: (Section) -> Section) = copy(sections = sections.map { if (it.id == id) change(it) else it })

    /** The reply so far. Sections keep their ids while it grows; only the last can still change. */
    fun reading(text: String, whole: Boolean, at: Long = made): Answer {
        return copy(sections = written(text, whole, 1, at))
    }
    private fun written(text: String, whole: Boolean, first: Int, at: Long): List<Section> { val r = Reader.read(text)
        return r.blocks.mapIndexed { i, b -> Section("s${first + i}", listOf(Version(listOf(b), By.MODEL, at = at, route = route)), cut = !whole && i == r.blocks.lastIndex) } +
            if (r.full && whole) listOf(Section("s${first + r.blocks.size}", listOf(Version(listOf(Block(Part.CAUTION, "The answer was longer than Folio keeps. The rest of it is not here.")), By.FOLIO, at = at)))) else emptyList() }
    private fun number(s: Section) = s.id.drop(1).toIntOrNull() ?: 0
    /** The number the next new section gets. Taken once when a request begins, so that what is there can still be changed meanwhile. */
    val next get() = (sections.maxOfOrNull(::number) ?: 0) + 1
    /** Every document this rests on. */
    val grounds: Set<String> get() = (from + doc + sources.map { it.doc }).filter { it.isNotEmpty() }.toSet()
    /**
     * Goes on after a reply that broke off. New sections are numbered from [first]; everything before stays as it is, with every
     * change made to it meanwhile. The broken end stays to be read until the rest has come in whole, and can be brought back then.
     */
    fun resumed(text: String, whole: Boolean, at: Long, first: Int = next, by: String = route): Answer {
        val before = sections.filter { number(it) < first }.map { if (whole && it.cut) it.copy(cut = false, removed = it.versions.size == 1 && it.kept.isEmpty()) else it }
        return copy(sections = before + copy(route = by).written(text, whole, first, at))
    }
    /** Another wording from a model or from Folio. It waits beside what is there and replaces nothing. */
    fun propose(id: String, blocks: List<Block>, why: String, at: Long, by: By = By.MODEL, route: String = this.route): Answer =
        if (blocks.isEmpty()) this else with(id) { s -> s.copy(versions = (s.waiting?.let { s.versions.dropLast(1) } ?: s.versions) + Version(blocks, by, why, at, route)) }
    /** Stands on version [n]. A proposal that is not taken goes when [tidy] is asked for; anything once shown stays to go back to. */
    fun choose(id: String, n: Int): Answer = with(id) { if (n in it.versions.indices) it.copy(shown = n) else it }
    fun dismiss(id: String): Answer = with(id) { s -> if (s.waiting == null) s else s.copy(versions = s.versions.dropLast(1)) }
    /** The person's own wording. It is theirs from now on, and an unchanged text makes no version. */
    fun edit(id: String, text: String, at: Long, why: String = "Your wording"): Answer = with(id) { s ->
        val blocks = Reader.read(text, own = true).blocks
        // Saved without a change it stays what it was, and whose it was.
        if (blocks.isEmpty() || blocks == s.now.blocks || text.trim() == source(id).trim()) s else { val v = s.waiting?.let { s.versions.dropLast(1) } ?: s.versions; s.copy(versions = v + Version(blocks, By.PERSON, why, at), shown = v.size, cut = false) }
    }
    /** A figure with the values a person chose for it. The one before stays to go back to. */
    fun tried(b: Block, now: Live, at: Long): Answer { val s = shown.firstOrNull { b in it.now.blocks } ?: return this; return edit(s.id, s.now.blocks.joinToString("\n\n") { Writer.source(if (it == b) now.block() else it) }, at, "Your values") }
    /** One more section, made by Folio and not by a model. */
    fun adding(b: Block, at: Long): Answer = copy(sections = sections + Section("s$next", listOf(Version(listOf(b), By.FOLIO, at = at))))
    /** What the editor starts from. Read back unchanged it is the same section again. */
    fun source(id: String): String = this[id]?.now?.blocks?.joinToString("\n\n") { Writer.source(it) }.orEmpty()
    fun remove(id: String) = with(id) { it.copy(removed = true) }
    fun restore(id: String) = with(id) { it.copy(removed = false) }
    fun notKept(ids: Collection<String>, doc: String) = copy(sections = sections.map { if (it.id in ids) it.copy(kept = it.kept - doc) else it })
    fun keptIn(ids: Collection<String>, doc: String) = copy(sections = sections.map { if (it.id in ids && doc !in it.kept) it.copy(kept = it.kept + doc) else it })

    /** A heading stands for what is under it, up to the next heading of its rank or above. */
    fun under(id: String): List<Section> {
        val at = shown.indexOfFirst { it.id == id }; if (at < 0) return emptyList(); val s = shown[at]; if (!s.heading) return listOf(s)
        val rank = s.now.blocks[0].level
        return listOf(s) + shown.drop(at + 1).takeWhile { !(it.heading && it.now.blocks[0].level <= rank) }
    }
    /** What to call it: the question, or for a ready question like “Explain” the words it was about. */
    val title: String get() { val q = question.trim().trimEnd('?', '.', ' '); val w = about.replace(Regex("\\s+"), " ").trim()
        return if (q.length > 14 || w.isEmpty()) q else if (w.length <= 60) "$q: $w" else "$q: ${w.take(57).substringBeforeLast(' ')}…" }
    /** Whether anything but the person's own words was there to rest on. */
    val grounded get() = sources.any { !it.own }
    /** Documents that are no longer as they were when this was made. [now] gives a document's head, or null when it is gone. */
    fun changed(now: (String) -> String?): Set<String> = sources.filter { it.head.isNotEmpty() && now(it.doc) != it.head }.map { it.alias }.toSet()

    /**
     * The chosen sections as Markdown for a draft. A source becomes a link only where Folio knows the passage or document; no
     * address a model wrote survives, and what a model wrote is marked with [by] so nobody takes it for the writer's own.
     */
    fun markdown(ids: Collection<String>, marked: Boolean = true): String {
        val picked = shown.filter { it.id in ids }; val model = picked.any { it.now.by == By.MODEL }
        val body = picked.joinToString("\n\n") { s -> s.now.blocks.joinToString("\n\n") { Writer.markdown(it) }.let { if (s.now.by == By.PERSON) it else unaddressed(it) } }
        return linked(body).let { if (marked && model) "$it\n\n*AI · ${inert(makers(ids))}*" else it }
    }
    /** Which models wrote the chosen sections. */
    fun makers(ids: Collection<String>) = shown.filter { it.id in ids && it.now.by == By.MODEL }.map { it.now.route.ifEmpty { route } }.distinct().joinToString(" and ")
    private fun linked(text: String): String = text.cites { m ->
        m.groupValues[1].split(Regex("[,;]\\s*")).joinToString(" ") { a ->
            val s = sources.firstOrNull { it.alias.equals(a.trim(), true) }
            if (s == null) "(source not known)" else if (s.own) "" else { val name = s.place.replace('[', '(').replace(']', ')'); if (s.url.isNotEmpty()) Web.safe(s.url)?.let { "[$name]($it)" + if (s.found.isEmpty()) "" else ", found ${s.found}" } ?: "($name)" else if (s.passage != null) "[$name](folio://excerpt/${s.passage})" else if (s.doc.isNotEmpty()) "[$name](folio://doc/${s.doc})" else "($name)" }
        }
    }
    /** The answer as it goes along with a follow-up: without the names of its sources, which never leave this device. */
    fun unsourced(): String = shown.joinToString("\n\n") { s -> s.now.blocks.joinToString("\n\n") { Writer.plain(it) } }.cites { "" }
    /** As words alone, for a page of handwriting, the clipboard and reading aloud. */
    fun plain(ids: Collection<String>): String = shown.filter { it.id in ids }.joinToString("\n\n") { s -> s.now.blocks.joinToString("\n\n") { Writer.plain(it) } }.let { it.cites { m -> m.groupValues[1].split(Regex("[,;]\\s*")).mapNotNull { a -> val x = sources.firstOrNull { s -> s.alias.equals(a.trim(), true) }; if (x == null) "source not known" else if (x.own) null else x.place }.joinToString(", ").let { p -> if (p.isEmpty()) "" else "($p)" } } }

    /** Written into the document in the same step as the words, so that pressing twice, or a crash in between, cannot put them in twice. */
    fun tag(ids: Collection<String>) = TAG + id + ":" + shown.filter { it.id in ids }.joinToString(",") { it.id + "." + it.shown }

    companion object {
        const val TAG = "folio-answer:"
        /** Every mark by what [with] says for it. One that goes takes the blank before it along; every other blank is somebody's own. */
        private fun String.cites(with: (MatchResult) -> String): String {
            val out = StringBuilder(); var from = 0
            for (m in CITE.findAll(this)) {
                out.append(this, from, m.range.first); from = m.range.last + 1; val says = with(m).trim()
                if (says.isEmpty() && (from == length || this[from].isWhitespace() || this[from] in ".,;:!?)")) while (out.isNotEmpty() && (out.last() == ' ' || out.last() == '\t') && out.length > 1 && !out[out.length - 2].let { it == '\n' }) out.setLength(out.length - 1)
                out.append(says)
            }
            return out.append(this, from, length).toString()
        }
        val CITE = Regex("""\[(E\d{1,2}(?:[,;]\s*E\d{1,2})*)]""", RegexOption.IGNORE_CASE)
    }
}
