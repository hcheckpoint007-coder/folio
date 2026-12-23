package folio.research

import folio.Doc
import folio.Excerpt
import folio.Stroke
import java.text.Normalizer
import java.util.Locale

/*
 * Citation resolution shared by the tablet, the desktop helper and tests. Everything here is a
 * pure function over the existing model. Nothing is stored, so older clients and the sync wire
 * format are unaffected.
 */

enum class LinkKind(val scheme: String) { EXCERPT("excerpt"), DOC("doc"), STROKE("stroke") }

/** One `[caption](folio://kind/id)` link in Markdown, outside code. [start] and [end] index the source text. */
data class FolioLink(val start: Int, val end: Int, val caption: String, val kind: LinkKind, val id: String) {
    val url get() = "folio://${kind.scheme}/$id"
}

private val fenceOpen = Regex("""^(`{3,}|~{3,})""")
internal val spaces = Regex("\\s+")
private val marks = Regex("\\p{M}+")
// The caption holds no opening bracket: one that stands earlier on the line is the writer's own, and not the start of the link.
private val linkPattern = Regex("""\[([^\[\]\n]*)]\(folio://(excerpt|doc|stroke)/([A-Za-z0-9._-]+)\)""")

/**
 * Character ranges that Markdown renders literally: fenced code blocks (``` or ~~~) and inline
 * code spans. Folio never rewrites or resolves links inside them.
 */
fun codeRanges(text: String): List<IntRange> = code(text).first
/** The marks of a code block that was opened and never closed, or null. */
fun openFence(text: String): String? = code(text).second
private fun code(text: String): Pair<List<IntRange>, String?> {
    val ranges = mutableListOf<IntRange>()
    var lineStart = 0
    var fence: String? = null
    var fenceStart = 0
    var proseStart = 0
    fun prose(from: Int, to: Int) { if (to > from) ranges += inlineCode(text, from, to) }
    while (lineStart <= text.length) {
        val newline = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        val line = text.substring(lineStart, newline)
        val indent = line.length - line.trimStart(' ').length
        val body = line.trimStart(' ')
        val open = fence
        if (open == null) {
            val marker = fenceOpen.find(body)?.value
            if (indent <= 3 && marker != null && !(marker[0] == '`' && body.drop(marker.length).contains('`'))) {
                prose(proseStart, lineStart)
                fence = marker
                fenceStart = lineStart
            }
        } else if (indent <= 3 && body.startsWith(open) && body.trimEnd().all { it == open[0] }) {
            ranges += fenceStart until newline
            fence = null
            proseStart = newline + 1
        }
        if (newline >= text.length) break
        lineStart = newline + 1
    }
    if (fence != null) ranges += fenceStart until text.length
    else prose(proseStart, text.length)
    return ranges.filter { !it.isEmpty() }.sortedBy { it.first } to fence
}

private fun inlineCode(text: String, from: Int, to: Int): List<IntRange> {
    val found = mutableListOf<IntRange>()
    var i = from
    while (i < to) {
        if (text[i] != '`' || (i > from && text[i - 1] == '\\')) { i++; continue }
        var run = i
        while (run < to && text[run] == '`') run++
        val width = run - i
        var j = run
        var close = -1
        while (j < to) {
            // Code within a line ends with its paragraph. Two lone marks far apart hold no code between them.
            if (text[j] == '\n' && text.substring(j + 1, to).substringBefore('\n').isBlank()) break
            if (text[j] == '`') {
                var k = j
                while (k < to && text[k] == '`') k++
                if (k - j == width) { close = k; break }
                j = k
            } else j++
        }
        if (close < 0) { i = run; continue }
        found += i until close
        i = close
    }
    return found
}

internal fun List<IntRange>.covers(index: Int) = any { index in it }

/** Every Folio link outside code, in document order. */
fun folioLinks(text: String): List<FolioLink> {
    val code = codeRanges(text)
    return linkPattern.findAll(text).filter { !code.covers(it.range.first) }.map { m ->
        FolioLink(m.range.first, m.range.last + 1, m.groupValues[1],
            LinkKind.entries.first { it.scheme == m.groupValues[2] }, m.groupValues[3])
    }.toList()
}

/** Structural state of a link target. Says nothing about whether a passage supports a claim. */
enum class Anchor(val title: String) {
    VALID("Anchor valid"),
    PDF_CHANGED("PDF changed since capture"),
    LOCATION_LOST("Location lost"),
    IN_TRASH("Source in Trash"),
    MISSING("Source missing");
    val resolved get() = this == VALID || this == PDF_CHANGED || this == LOCATION_LOST
}

data class Resolved(val link: FolioLink, val anchor: Anchor, val source: Doc? = null,
                    val excerpt: Excerpt? = null, val stroke: Stroke? = null)

/** Indexes a library once so a long draft resolves in linear time. */
class Library(docs: List<Doc>) {
    val docs: List<Doc> = docs
    private val byId = HashMap<String, MutableList<Doc>>()
    private val excerpts = HashMap<String, MutableList<Pair<Doc, Excerpt>>>()
    private val strokes = HashMap<String, MutableList<Pair<Doc, Stroke>>>()
    init {
        for (d in docs) {
            byId.getOrPut(d.id) { mutableListOf() } += d
            for (e in d.excerpts) excerpts.getOrPut(e.id) { mutableListOf() } += d to e
            for (s in d.strokes) strokes.getOrPut(s.id) { mutableListOf() } += d to s
        }
    }
    fun doc(id: String): Doc? = byId[id]?.let { list -> list.firstOrNull { !it.deleted } ?: list.firstOrNull() }

    fun resolve(link: FolioLink): Resolved = when (link.kind) {
        LinkKind.EXCERPT -> {
            val found = excerpts[link.id].orEmpty()
            val live = found.filter { !it.first.deleted }
            val pick = live.firstOrNull { it.first.id == it.second.sourceId } ?: live.firstOrNull()
            if (pick == null) found.firstOrNull()?.let { Resolved(link, Anchor.IN_TRASH, it.first, it.second) }
                ?: Resolved(link, Anchor.MISSING)
            else Resolved(link, anchor(pick.first, pick.second), pick.first, pick.second)
        }
        LinkKind.DOC -> doc(link.id)?.let { Resolved(link, if (it.deleted) Anchor.IN_TRASH else Anchor.VALID, it) }
            ?: Resolved(link, Anchor.MISSING)
        LinkKind.STROKE -> {
            val found = strokes[link.id].orEmpty()
            val pick = found.firstOrNull { !it.first.deleted } ?: found.firstOrNull()
            if (pick == null) Resolved(link, Anchor.MISSING)
            else Resolved(link, if (pick.first.deleted) Anchor.IN_TRASH else Anchor.VALID, pick.first, stroke = pick.second)
        }
    }

    /** Every passage in the library, each with the document that holds it. */
    fun passages(): Sequence<Pair<Doc, Excerpt>> = docs.asSequence().flatMap { d -> d.excerpts.asSequence().map { d to it } }
}

/** Uses the stored id, hash, page and rectangles exactly as captured. Never guesses by title. */
fun anchor(source: Doc, e: Excerpt): Anchor = when {
    source.pdfHash != e.hash -> Anchor.PDF_CHANGED
    source.id != e.sourceId || e.page !in 0 until source.pages || e.rects.isEmpty() -> Anchor.LOCATION_LOST
    else -> Anchor.VALID
}

/** Link captions must not break the surrounding Markdown link. */
fun linkText(value: String): String =
    value.replace('\n', ' ').replace('\r', ' ').replace('[', '(').replace(']', ')').trim()

/** Author or title, then date: the readable part of a citation. */
fun citeLabel(source: Doc): String =
    listOf(source.source.author.ifBlank { source.title }, source.source.date)
        .map { it.trim() }.filter { it.isNotBlank() }.joinToString(" ")

/** The citation link Folio has always written: `[Author Date, p. label](folio://excerpt/id)`. */
fun citation(source: Doc, e: Excerpt): String {
    val page = e.label.trim()
    val caption = linkText(listOf(citeLabel(source), if (page.isBlank()) "" else "p. $page")
        .filter { it.isNotBlank() }.joinToString(", ")).ifBlank { "Source" }
    return "[$caption](folio://excerpt/${e.id})"
}

enum class InsertForm(val title: String) {
    QUOTE("Quote with citation"), CITATION("Citation only"), OBSERVATION("Observation with source")
}

/** The Markdown inserted at the caret, or null when the passage has nothing for that form. */
fun insertion(form: InsertForm, source: Doc, e: Excerpt): String? = when (form) {
    InsertForm.QUOTE -> if (e.quote.isBlank()) null else "\n> ${e.quote.replace("\n", "\n> ")}\n\n${citation(source, e)}\n"
    InsertForm.CITATION -> citation(source, e)
    InsertForm.OBSERVATION -> if (e.comment.isBlank()) null else "${e.comment.trim()} ${citation(source, e)}"
}

private val blockStart = Regex("""^[ \t]{0,3}(#{1,6}[ \t]|>|[-*+][ \t]|\d{1,9}[.)][ \t]|\||\$\$|\[[^\]\n]*]\(folio://stroke/)""")

/**
 * `value` as it should be inserted between `before` and `after` so that it neither breaks the
 * Markdown around it nor runs into a word. A block (it starts with a line break, like a quotation)
 * always becomes its own paragraph. Inline text gets a space where it touches a word, and becomes its
 * own paragraph when the caret is at the start of a heading, quotation, list item, table or figure
 * line, which would otherwise stop being one.
 */
fun fitInsertion(before: String, after: String, value: String): String {
    val lineBefore = before.substringAfterLast('\n')
    val lineAfter = after.substringBefore('\n')
    val block = value.startsWith("\n")
    if (block) {
        val body = value.trim('\n')
        val lead = when {
            before.isEmpty() || before.endsWith("\n\n") -> ""
            before.endsWith("\n") -> "\n"
            else -> "\n\n"
        }
        val tail = when {
            after.isEmpty() -> "\n"
            after.startsWith("\n\n") -> ""
            after.startsWith("\n") -> "\n"
            else -> "\n\n"
        }
        return lead + body + tail
    }
    if (lineBefore.isBlank() && blockStart.containsMatchIn(lineAfter)) return value + "\n\n"
    val lead = if (before.isNotEmpty() && !before.last().isWhitespace() && !value.first().isWhitespace()) " " else ""
    val tail = if (after.isNotEmpty() && after.first().isLetterOrDigit() && !value.last().isWhitespace()) " " else ""
    return lead + value + tail
}

fun inkLink(stroke: Stroke): String = "[${linkText(stroke.transcript.take(60)).ifBlank { "Handwriting" }}](folio://stroke/${stroke.id})"
fun docLink(doc: Doc): String = "[${linkText(doc.title).ifBlank { "Document" }}](folio://doc/${doc.id})"

enum class CandidateKind { PASSAGE, INK, DOCUMENT }

data class Candidate(val kind: CandidateKind, val source: Doc, val excerpt: Excerpt? = null, val stroke: Stroke? = null) {
    val id: String get() = excerpt?.id ?: stroke?.id ?: source.id
    val anchor: Anchor get() = excerpt?.let { anchor(source, it) } ?: Anchor.VALID
}

enum class Shelf { RECENT, PINNED, CHOSEN, PROJECT, LIBRARY }

data class CiteScope(
    val query: String = "", val allProjects: Boolean = false,
    /** Most recent first. Device-local, never synced. */
    val recent: List<String> = emptyList(),
    /** Sources added to this draft's picker by hand, from any project. Device-local. */
    val chosen: Set<String> = emptySet()
)

data class CiteResults(val items: List<Pair<Shelf, Candidate>>, val hiddenPrivate: Int) {
    fun page(index: Int, size: Int = 20) = items.drop(index * size).take(size)
    fun pages(size: Int = 20) = (items.size + size - 1) / size
}

private val word = Regex("[\\p{L}\\p{M}\\p{Nd}]+")
internal fun fold(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKD)
    .replace(marks, "").lowercase(Locale.ROOT)
private fun terms(value: String) = word.findAll(fold(value)).map { it.value }.toSet()

/**
 * Every eligible passage, transcribed handwriting and document the target draft may cite, with no
 * cap per document. Private sources never appear in a shared draft; they are counted instead.
 * Build once per picker and search as the writer types: words are indexed on first use.
 * Not thread-safe; use it from one worker thread.
 */
class CiteIndex(private val target: Doc, docs: List<Doc>, isPrivate: (Doc) -> Boolean = { it.localOnly }) {
    private class Entry(val candidate: Candidate, val private: Boolean) { var words: Set<String>? = null }
    private val entries: List<Entry>
    init {
        val shared = !isPrivate(target)
        entries = buildList {
            for (source in docs.withoutHeld()) {
                if (source.deleted) continue
                val hidden = shared && isPrivate(source)
                for (e in source.excerpts) add(Entry(Candidate(CandidateKind.PASSAGE, source, e), hidden))
                val seen = HashSet<String>()
                for (s in source.strokes) {
                    if (s.transcript.isBlank() || !seen.add(s.group ?: s.id)) continue
                    add(Entry(Candidate(CandidateKind.INK, source, stroke = s), hidden))
                }
                if (source.id != target.id) add(Entry(Candidate(CandidateKind.DOCUMENT, source), hidden))
            }
        }
    }

    fun search(scope: CiteScope): CiteResults {
        val query = terms(scope.query)
        val recency = scope.recent.withIndex().associate { it.value to it.index }
        var hidden = 0
        val found = mutableListOf<Pair<Shelf, Candidate>>()
        for (entry in entries) {
            val c = entry.candidate
            val source = c.source
            if (!scope.allProjects && source.project != target.project && source.id !in scope.chosen) continue
            if (query.isNotEmpty()) {
                val words = entry.words ?: haystack(c).also { entry.words = it }
                if (!query.all { q -> words.any { it.startsWith(q) } }) continue
            }
            if (entry.private) { hidden++; continue }
            val shelf = when {
                c.id in recency -> Shelf.RECENT
                source.pinned -> Shelf.PINNED
                source.id in scope.chosen && source.project != target.project -> Shelf.CHOSEN
                source.project == target.project -> Shelf.PROJECT
                else -> Shelf.LIBRARY
            }
            found += shelf to c
        }
        val order = compareBy<Pair<Shelf, Candidate>>({ it.first.ordinal }, { recency[it.second.id] ?: 0 },
            { it.second.source.title.lowercase(Locale.ROOT) }, { it.second.source.id }, { it.second.kind.ordinal },
            { it.second.excerpt?.page ?: it.second.stroke?.page ?: 0 },
            { it.second.excerpt?.rects?.firstOrNull()?.top ?: it.second.stroke?.order?.toFloat() ?: 0f })
        return CiteResults(found.sortedWith(order), hidden)
    }
}

fun citeCandidates(target: Doc, docs: List<Doc>, scope: CiteScope,
                   isPrivate: (Doc) -> Boolean = { it.localOnly }): CiteResults = CiteIndex(target, docs, isPrivate).search(scope)

private fun haystack(c: Candidate): Set<String> = terms(buildString {
    append(c.source.title).append(' ').append(c.source.source.author).append(' ').append(c.source.source.date)
    c.excerpt?.let { append(' ').append(it.quote).append(' ').append(it.comment).append(' ').append(it.claim).append(' ').append(it.label).append(' ').append(it.role) }
    c.stroke?.let { append(' ').append(it.transcript) }
})
