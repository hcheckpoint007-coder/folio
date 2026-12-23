package folio.research

import folio.Doc
import folio.Excerpt
import folio.Kind
import folio.uid

/**
 * F3: versions of one paper. An identical file is recognised by its content hash; another version of the
 * same work only by a shared identifier (DOI or arXiv id) or a link the person made, never by a title.
 * Nothing is merged: both papers stay, with their own highlights. A citation moves to another version
 * only when the person asks and its quotation is found there; highlight rectangles never move between
 * different files.
 */
enum class VersionKind(val title: String) {
    IDENTICAL("The same file"),
    SAME_WORK("Another version of the same work"),
    LINKED("Linked by you as a version")
}

data class FieldDifference(val field: String, val here: String, val there: String)

data class VersionMatch(val other: Doc, val kind: VersionKind, val reason: String, val differences: List<FieldDifference>)

/** A passage of a paper and the notes and drafts that cite it. */
data class CitedPassage(val excerpt: Excerpt, val citedIn: List<Doc>)

sealed class Reattachment {
    /** The quotation was found in the other version: the new passage and the drafts with their links rewritten. */
    data class Moved(val passage: Excerpt, val target: Doc, val drafts: List<Doc>) : Reattachment()
    /** The quotation is not in the other version; nothing was changed. */
    data class Unresolved(val reason: String) : Reattachment()
}

private const val LINK = "folio-version:"
private val arxivPath = Regex("""arxiv\.org/(?:abs|pdf)/([a-z\-]+/\d{7}|\d{4}\.\d{4,5})(?:v\d+)?""", RegexOption.IGNORE_CASE)
private val arxivDoi = Regex("""^10\.48550/arxiv\.(.+?)(?:v\d+)?$""", RegexOption.IGNORE_CASE)

/** The identifiers that name the work itself, whichever version this file is. */
fun workKeys(d: Doc): Set<String> = buildSet {
    doi(d.source.doi)?.lowercase()?.let { bare ->
        val arxiv = arxivDoi.find(bare)?.groupValues?.get(1)
        add(if (arxiv != null) "arxiv:$arxiv" else "doi:$bare")
    }
    arxivPath.find(d.source.url)?.groupValues?.get(1)?.lowercase()?.let { add("arxiv:$it") }
    d.tags.filter { it.startsWith(LINK) }.forEach { add("link:" + it.removePrefix(LINK)) }
}

/**
 * Other papers that are this paper again or a version of it. A private paper is never shown from a paper
 * that is not private, so a shared project cannot learn that a private copy exists.
 */
fun versions(paper: Doc, docs: List<Doc>, isPrivate: (Doc) -> Boolean = { it.localOnly }): List<VersionMatch> {
    if (paper.kind != Kind.PDF) return emptyList()
    val mine = workKeys(paper)
    return docs.mapNotNull { other ->
        if (other.id == paper.id || other.kind != Kind.PDF || other.deleted) return@mapNotNull null
        if (isPrivate(other) && !isPrivate(paper)) return@mapNotNull null
        val shared = mine intersect workKeys(other)
        val (kind, reason) = when {
            paper.pdfHash != null && paper.pdfHash == other.pdfHash -> VersionKind.IDENTICAL to "Identical file contents"
            shared.any { it.startsWith("link:") } -> VersionKind.LINKED to "You linked these papers"
            shared.any { it.startsWith("doi:") } -> VersionKind.SAME_WORK to "Same DOI " + shared.first { it.startsWith("doi:") }.removePrefix("doi:")
            shared.any { it.startsWith("arxiv:") } -> VersionKind.SAME_WORK to "Same arXiv id " + shared.first { it.startsWith("arxiv:") }.removePrefix("arxiv:")
            else -> return@mapNotNull null
        }
        VersionMatch(other, kind, reason, differences(paper, other))
    }.sortedWith(compareBy({ it.kind.ordinal }, { it.other.title }))
}

/** The bibliographic fields that differ, to review side by side. Nothing is copied automatically. */
fun differences(a: Doc, b: Doc): List<FieldDifference> = listOf(
    Triple("Title", a.title, b.title), Triple("Authors", a.source.author, b.source.author),
    Triple("Year", a.source.date, b.source.date), Triple("DOI", a.source.doi, b.source.doi),
    Triple("Address", a.source.url, b.source.url), Triple("Pages", a.pages.toString(), b.pages.toString()),
).filter { (_, x, y) -> x.trim() != y.trim() }.map { (f, x, y) -> FieldDifference(f, x, y) }

/** Links two papers as versions of one work, keeping any existing link group. Returns both, changed. */
fun linkVersions(a: Doc, b: Doc): Pair<Doc, Doc> {
    val group = (a.tags + b.tags).firstOrNull { it.startsWith(LINK) } ?: (LINK + uid())
    return a.copy(tags = (a.tags + group).distinct()) to b.copy(tags = (b.tags + group).distinct())
}

/** Removes this paper from every version link it is in. Other papers keep theirs. */
fun unlinkVersions(a: Doc): Doc = a.copy(tags = a.tags.filterNot { it.startsWith(LINK) })

/** Each highlighted passage of a paper with the notes and drafts that cite it. */
fun citedPassages(paper: Doc, docs: List<Doc>): List<CitedPassage> = paper.excerpts.map { e ->
    CitedPassage(e, docs.filter { !it.deleted && it.id != paper.id && "folio://excerpt/${e.id}" in it.text })
}

/**
 * Moves one cited passage to another version of the paper: its quotation must be found in that version's
 * text, on whichever page it now is. The new passage keeps the role, claim and comment but no rectangles,
 * since the file differs; the person can highlight it again there. Every citation of the old passage in the
 * given drafts is rewritten to the new one with the new page label. The old passage stays on the old paper.
 */
fun reattach(excerpt: Excerpt, from: Doc, to: Doc, drafts: List<Doc>, label: (Int) -> String = { (it + 1).toString() }): Reattachment {
    if (to.kind != Kind.PDF || to.pdfHash == null) return Reattachment.Unresolved("The other version has no PDF.")
    val quote = squeeze(excerpt.quote)
    if (quote.length < 8) return Reattachment.Unresolved("This passage has no quotation long enough to find in the other version.")
    val pages = to.pageText.indices.filter { squeeze(to.pageText[it]).contains(quote) }
    if (pages.isEmpty()) return Reattachment.Unresolved("The quotation is not in “${to.title}”. Its wording may have changed; check it before citing.")
    if (pages.size > 1) return Reattachment.Unresolved("The quotation appears on ${pages.size} pages of “${to.title}”; highlight the right one there.")
    val moved = excerpt.copy(id = uid(), sourceId = to.id, hash = to.pdfHash, page = pages.single(), label = label(pages.single()),
        rects = emptyList(), context = "")
    val old = Regex("""\[[^\[\]\n]*]\(folio://excerpt/${Regex.escape(excerpt.id)}\)""")
    val rewritten = drafts.filter { old.containsMatchIn(it.text) }.map { d -> d.copy(text = old.replace(d.text) { citation(to, moved) }) }
    return Reattachment.Moved(moved, to.copy(excerpts = to.excerpts + moved), rewritten)
}

private fun squeeze(s: String) = s.replace(Regex("""\s+"""), " ").trim().lowercase()
