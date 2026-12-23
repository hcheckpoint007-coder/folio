package folio.research

import folio.Doc
import folio.Excerpt
import folio.assistant.verify

/*
 * Source review for a draft. Three questions stay separate:
 *  1. Structure: does the link still point at the captured passage? ([Anchor])
 *  2. Wording: does the quotation in the draft match the reviewed excerpt literally? ([QuoteMatch])
 *  3. Support: does the passage support the sentence? Folio never answers this one. It shows the
 *     passage and any opposing evidence so a person can judge. A valid link is not support.
 * Nothing here needs an AI provider or the network.
 */

enum class QuoteMatch(val title: String) {
    EXACT("Quotation matches the reviewed excerpt"),
    DIFFERS("Quotation differs from the reviewed excerpt"),
    NOT_QUOTED("No quotation beside this citation"),
    UNAVAILABLE("No reviewed text to compare")
}

data class CitationCheck(
    val link: FolioLink,
    val anchor: Anchor,
    val source: Doc?,
    val excerpt: Excerpt?,
    val quote: QuoteMatch,
    /** The words the draft presents as a quotation of this passage, if any. */
    val draftQuote: String,
    val metadataGaps: List<String>,
    /** A private source cited from a draft that can leave this device. */
    val privateInShared: Boolean,
    /** Passages for the same claim with the opposite role. Shown, never weighed automatically. */
    val opposing: List<Pair<Doc, Excerpt>>
) {
    /** Always true: a citation id is never evidence that a claim is correct. */
    val supportNeedsReview get() = true
}

data class Assertion(val start: Int, val end: Int, val text: String)

data class SourceReview(val checks: List<CitationCheck>, val uncited: List<Assertion>) {
    val valid get() = checks.count { it.anchor == Anchor.VALID }
    val missing get() = checks.count { !it.anchor.resolved }
    val changed get() = checks.count { it.anchor == Anchor.PDF_CHANGED || it.anchor == Anchor.LOCATION_LOST }
    val differing get() = checks.count { it.quote == QuoteMatch.DIFFERS }
    val incomplete get() = checks.count { it.metadataGaps.isNotEmpty() }
}

fun reviewSources(draft: Doc, docs: List<Doc>, isPrivate: (Doc) -> Boolean = { it.localOnly }): SourceReview {
    val library = Library(docs)
    val text = draft.text
    val shared = !isPrivate(draft)
    // One pass over the library: passages grouped by their normalized claim.
    val byClaim = library.passages().filter { (d, e) -> !d.deleted && e.claim.isNotBlank() && !(shared && isPrivate(d)) }
        .groupBy { claimKey(it.second.claim) }
    val checks = folioLinks(text).map { link ->
        val found = library.resolve(link)
        val source = found.source
        val e = found.excerpt
        val quoted = if (link.kind == LinkKind.EXCERPT) quotedBefore(text, link.start) else ""
        val match = when {
            e == null || link.kind != LinkKind.EXCERPT -> QuoteMatch.UNAVAILABLE
            quoted.isBlank() -> QuoteMatch.NOT_QUOTED
            e.quote.isBlank() -> QuoteMatch.UNAVAILABLE
            sameWords(quoted, e.quote) -> QuoteMatch.EXACT
            else -> QuoteMatch.DIFFERS
        }
        val gaps = if (source != null && (e != null || source.pdfHash != null)) metadataGaps(source) else emptyList()
        CitationCheck(link, found.anchor, source, e, match, quoted, gaps,
            privateInShared = shared && source != null && isPrivate(source),
            opposing = if (e == null) emptyList() else opposing(e, byClaim))
    }
    return SourceReview(checks, uncitedAssertions(text))
}

/** Missing or unusable bibliographic fields. Never filled in by guessing. */
fun metadataGaps(source: Doc): List<String> = buildList {
    if (source.source.author.isBlank()) add("author")
    if (source.source.date.isBlank()) add("date")
    if (source.title.isBlank() || source.title == "Untitled") add("title")
    if (source.source.doi.isNotBlank() && doi(source.source.doi) == null) add("valid DOI")
    if (source.source.url.isNotBlank() && webUrl(source.source.url) == null) add("valid URL")
}

private fun claimKey(claim: String) = claim.trim().replace(spaces, " ").lowercase()

private fun opposing(e: Excerpt, byClaim: Map<String, List<Pair<Doc, Excerpt>>>): List<Pair<Doc, Excerpt>> {
    if (e.claim.isBlank()) return emptyList()
    val against = when (e.role) {
        "Support" -> setOf("Conflict")
        "Conflict" -> setOf("Support")
        else -> setOf("Support", "Conflict")
    }
    return byClaim[claimKey(e.claim)].orEmpty().filter { (_, other) -> other.id != e.id && other.role in against }.take(12)
}

/**
 * The quotation the draft attaches to a citation: a block quote that ends just before the line
 * holding the link, or "inline words" written directly before it.
 */
private val inlineQuote = Regex("""[“"]([^“”"\n]+)[”"]\s*[(,:—–-]?\s*$""")

internal fun quotedBefore(text: String, at: Int): String {
    val lineStart = text.lastIndexOf('\n', at - 1) + 1
    val before = text.substring(lineStart, at)
    val inline = inlineQuote.find(before)
    if (inline != null) return inline.groupValues[1]
    if (before.isNotBlank()) return ""
    // Walk back over at most one blank line to a run of "> " lines, one line at a time.
    var cursor = lineStart
    fun previous(): String? {
        if (cursor <= 0) return null
        val end = cursor - 1
        val start = text.lastIndexOf('\n', end - 1) + 1
        cursor = start
        return text.substring(start, end)
    }
    var line = previous()
    if (line != null && line.isBlank()) line = previous()
    val quote = ArrayDeque<String>()
    while (line != null && line.trimStart().startsWith(">")) {
        quote.addFirst(line.trimStart().removePrefix(">").removePrefix(" "))
        line = previous()
    }
    return quote.joinToString("\n")
}

private fun normalize(value: String) = value
    .replace('“', '"').replace('”', '"').replace('‘', '\'').replace('’', '\'')
    .replace(spaces, " ").trim()

/** Whether no word runs across [at]. A script written without spaces can be quoted from anywhere. */
private fun edge(text: String, at: Int) = at <= 0 || at >= text.length || !text[at - 1].isLetterOrDigit() || !text[at].isLetterOrDigit() || folio.unspaced(text.substring(at - 1, at + 1))

/** Literal comparison after whitespace and typographic quotes. Ellipses may join parts quoted in order. */
internal fun sameWords(draft: String, reviewed: String): Boolean {
    val source = normalize(reviewed)
    val parts = normalize(draft).split("…", "...", "[…]", "[...]").map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) return false
    var from = 0
    for (part in parts) {
        // “effective” is not what “ineffective” says.
        var at = source.indexOf(part, from)
        while (at >= 0 && !(edge(source, at) && edge(source, at + part.length))) at = source.indexOf(part, at + 1)
        if (at < 0) return false
        from = at + part.length
    }
    return true
}

private val claimCue = Regex(
    """(?i)\b(show(s|ed|n)?|found|finds|demonstrat\w*|suggest(s|ed)?|indicat\w*|prove(s|d|n)?|caus(e|es|ed)|lead(s)? to|led to|""" +
        """increas\w*|decreas\w*|reduc\w*|improv\w*|most|majority|significant(ly)?|evidence|stud(y|ies)|research|""" +
        """according to|percent|always|never|every)\b|\d|%""")

/**
 * Sentences in prose paragraphs without any citation that read like factual claims. These are
 * prompts for a person, not findings: the wording heuristics are deliberately simple.
 */
fun uncitedAssertions(text: String): List<Assertion> {
    val code = codeRanges(text)
    val links = folioLinks(text)
    val found = mutableListOf<Assertion>()
    var start = 0
    for (block in text.split(Regex("\n[ \t]*\n"))) {
        val from = text.indexOf(block, start).also { start = it + block.length }
        val trimmed = block.trimStart()
        val skip = trimmed.isEmpty() || code.covers(from + (block.length - trimmed.length)) ||
            trimmed.startsWith("#") || trimmed.startsWith(">") || trimmed.startsWith("|") ||
            trimmed.startsWith("<") || trimmed.startsWith("- [") ||
            links.any { it.start >= from && it.start < from + block.length }
        if (skip) continue
        for (s in Regex("""[^.!?\n]+(?:[.!?]+|$)""").findAll(block)) {
            val sentence = s.value.trim()
            if (sentence.split(spaces).size < 5) continue
            val body = sentence.replace(Regex("""^(\d+[.)]|[-*+])\s+"""), "")
            if (!claimCue.containsMatchIn(body)) continue
            val at = from + s.range.first + (s.value.length - s.value.trimStart().length)
            found += Assertion(at, at + sentence.length, sentence)
        }
    }
    return found
}

enum class ParagraphSupport(val title: String) {
    SOURCES("Sources to review"),
    UNSUPPORTED("Unsupported · no cited passage")
}

data class GeneratedParagraph(val text: String, val ids: List<String>, val support: ParagraphSupport)

/**
 * Checks a generated answer against the passages that were sent. Throws, like [verify], for an
 * unknown id or a quotation that is not in its cited passage. A paragraph that cites a real id is
 * labelled "sources to review", never "supported": the id proves only that the passage exists.
 */
fun reviewGenerated(text: String, passages: Map<String, String>): List<GeneratedParagraph> {
    verify(text, passages)
    val reference = Regex("""\[([-a-zA-Z0-9_.]{1,128})]""")
    return text.split(Regex("\n[ \t]*\n")).map { it.trim() }.filter { it.isNotEmpty() }.map { paragraph ->
        val ids = reference.findAll(paragraph).map { it.groupValues[1] }.filter { it in passages }.distinct().toList()
        GeneratedParagraph(paragraph, ids, if (ids.isEmpty()) ParagraphSupport.UNSUPPORTED else ParagraphSupport.SOURCES)
    }
}

/** The generated text with each paragraph that cites nothing labelled for the reader. */
fun labelUnsupported(text: String, passages: Map<String, String>): String =
    if (passages.isEmpty()) text
    else reviewGenerated(text, passages).joinToString("\n\n") {
        if (it.support == ParagraphSupport.UNSUPPORTED) "${it.text}\n\n*${it.support.title}*" else it.text
    }
