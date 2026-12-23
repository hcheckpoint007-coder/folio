package folio.research

import folio.Doc
import java.net.URI
import java.text.Normalizer
import java.util.Locale

/*
 * Portable Markdown: a copy of a draft that reads correctly without Folio. Internal links become
 * numbered citations with their printed page labels, and a reference list is built only from the
 * sources the draft actually cites. The draft itself is never changed.
 */

/** The raw Markdown export, unchanged since 8.x: the draft text as UTF-8. */
fun rawMarkdown(draft: Doc): ByteArray = draft.text.toByteArray(Charsets.UTF_8)

/** A DOI in its bare `10.x/y` form, or null when it is not a well-formed DOI. */
fun doi(value: String): String? {
    val bare = value.trim().replace(Regex("""^(?i)(doi:\s*|https?://(dx\.)?doi\.org/)"""), "")
    return bare.takeIf { Regex("""^10\.\d{4,9}/[^\s<>"{}|\\^`\[\]]+$""").matches(it) }
}

/** An http or https URL safe to print, or null for local, credentialed or malformed addresses. */
fun webUrl(value: String): String? {
    val text = value.trim()
    if (text.isEmpty() || text.any { it.isWhitespace() || it.isISOControl() || it in "<>\"{}\\|^`" }) return null
    val uri = runCatching { URI(text) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    val host = uri.host?.lowercase(Locale.ROOT)?.trim('[', ']') ?: return null
    if (scheme != "http" && scheme != "https") return null
    if (uri.rawUserInfo != null) return null
    if (host.isEmpty() || host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") ||
        host.endsWith(".internal") || host.endsWith(".lan") || host.endsWith(".home") ||
        host == "0.0.0.0" || host == "::1" || host.startsWith("127.") || !host.contains('.') && !host.contains(':')) return null
    // Addresses inside a private network, and links that carry a token, are no use to a reader elsewhere.
    val v4 = host.split('.').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 4 }
    if (v4 != null && (v4[0] == 10 || v4[0] == 192 && v4[1] == 168 || v4[0] == 172 && v4[1] in 16..31 ||
            v4[0] == 169 && v4[1] == 254 || v4[0] == 100 && v4[1] in 64..127)) return null
    if (host.contains(':') && (host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80"))) return null
    val query = uri.rawQuery?.lowercase(Locale.ROOT)
    if (query != null && Regex("""(^|&)(token|access_token|key|api_key|sig|signature|x-amz-signature|auth|session)=""").containsMatchIn(query)) return null
    return text
}

private const val inlineSpecials = "\\`*_[]<>|~\$&"

/** Escapes text from metadata so it prints literally inside a Markdown paragraph or list item. */
fun escapeMarkdown(value: String): String {
    val flat = value.replace(spaces, " ").trim()
    val out = StringBuilder()
    for (c in flat) {
        if (c in inlineSpecials) out.append('\\')
        out.append(c)
    }
    // Characters that only matter at the start of a block.
    val text = out.toString()
    return when {
        text.isEmpty() -> text
        text[0] in "#>+-=" -> "\\" + text
        Regex("""^\d+[.)]""").containsMatchIn(text) -> text.replaceFirst(Regex("""^(\d+)([.)])"""), "$1\\\\$2")
        else -> text
    }
}

enum class Problem(val title: String) {
    MISSING("Source missing"),
    IN_TRASH("Source in Trash"),
    PRIVATE("Private source left out"),
    PDF_CHANGED("PDF changed since capture"),
    LOCATION_LOST("Passage location lost"),
    INVALID_DOI("DOI ignored · not a valid DOI"),
    INVALID_URL("URL ignored · not a public web address"),
    INCOMPLETE("Incomplete metadata"),
    LOCAL_LINK("Link to a local file removed"),
    CODE_LINK("Folio link inside code left as written");
    /** Problems that leave a citation without a reference. */
    val unresolved get() = this == MISSING || this == IN_TRASH || this == PRIVATE
}

data class ExportIssue(val problem: Problem, val caption: String, val detail: String = "")

data class Reference(val number: Int, val source: Doc, val entry: String)

data class PortableExport(val markdown: String, val references: List<Reference>, val issues: List<ExportIssue>) {
    val unresolved get() = issues.count { it.problem.unresolved }
    val complete get() = unresolved == 0
}

const val MISSING_MARK = "[missing source]"
const val PRIVATE_MARK = "[private source omitted]"

/** One reference list entry from known fields only. Unknown fields are left out, never guessed. */
fun referenceEntry(source: Doc): String {
    fun end(value: String) = if (value.endsWith('.') || value.endsWith('?') || value.endsWith('!')) value else "$value."
    val author = source.source.author.trim().takeIf { it.isNotEmpty() }?.let(::escapeMarkdown)
    val date = source.source.date.trim().takeIf { it.isNotEmpty() }?.let(::escapeMarkdown)
    val title = source.title.trim().takeIf { it.isNotEmpty() && it != "Untitled" }?.let(::escapeMarkdown)
    val link = doi(source.source.doi)?.let { "<https://doi.org/$it>" } ?: webUrl(source.source.url)?.let { "<$it>" }
    val head = when {
        author != null && date != null -> end("$author ($date)")
        author != null -> end(author)
        else -> null
    }
    val name = title?.let { if (head == null && date != null) end("$it ($date)") else end(it) }
    val parts = listOfNotNull(head, name, link)
    return if (head == null && name == null) (listOfNotNull("Source details missing.", date?.let { end("($it)") }, link)).joinToString(" ")
    else parts.joinToString(" ")
}

// Where a target names this machine: file and content URIs, absolute, home and relative paths, drive
// letters with either slash and network shares.
private const val LOCAL = """(?:file:|content:|~[/\\]|\.{1,2}[/\\]|/|[A-Za-z]:[\\/]|\\\\)"""
private val localLink = Regex("""(?<!\\)!?\[([^\]\n]*)]\(\s*(?:<($LOCAL[^>\n]*)>|($LOCAL[^)\s]*))(?:\s+"[^"]*")?\s*\)""")
private val localDefinition = Regex("""(?m)^ {0,3}\[([^\]\n]+)]:[ \t]*<?$LOCAL[^\n]*$\n?""")
private val localAutolink = Regex("""<(?:file|content):[^>\n]*>""")
private val localAttribute = Regex("""(?i)\b(href|src)\s*=\s*(["'])$LOCAL[^"'\n]*\2""")
private val bareFolio = Regex("""folio://[A-Za-z]+/[A-Za-z0-9._-]+""")

fun portableMarkdown(draft: Doc, docs: List<Doc>, isPrivate: (Doc) -> Boolean = { it.localOnly }): PortableExport {
    val library = Library(docs)
    val text = draft.text
    val code = codeRanges(text)
    val numbers = LinkedHashMap<String, Pair<Int, Doc>>()
    val issues = mutableListOf<ExportIssue>()
    fun number(source: Doc): Int = numbers.getOrPut(source.pdfHash ?: source.id) { numbers.size + 1 to source }.first

    for (range in code) if (bareFolio.containsMatchIn(text.substring(range.first, range.last + 1)))
        issues += ExportIssue(Problem.CODE_LINK, text.substring(range.first, range.last + 1).lineSequence().first().take(60))

    val out = StringBuilder()
    var at = 0
    for (link in folioLinks(text)) {
        out.append(text, at, link.start)
        at = link.end
        val rendered = render(link, library.resolve(link), isPrivate, issues, ::number)
        // "[1, p. 4](" or "[1, p. 4][" would turn the marker into a link: escape its bracket there.
        val next = text.getOrNull(link.end)
        out.append(if (next == '(' || next == '[') rendered.escapeOpeningBracket() else rendered)
    }
    out.append(text, at, text.length)

    // Remove what a reader elsewhere cannot open: local files and stray Folio addresses outside code.
    var body = out.toString()
    val bodyCode = codeRanges(body)
    body = localLink.replace(body) { m ->
        if (bodyCode.covers(m.range.first)) m.value
        else { issues += ExportIssue(Problem.LOCAL_LINK, m.groupValues[1]); m.groupValues[1] }
    }
    for (pattern in listOf(localDefinition, localAutolink, localAttribute)) {
        val code = codeRanges(body)
        body = pattern.replace(body) { m ->
            if (code.covers(m.range.first)) m.value
            else {
                issues += ExportIssue(Problem.LOCAL_LINK, m.groupValues.getOrNull(1)?.takeIf { pattern === localDefinition } ?: "Local file link")
                if (pattern === localAttribute) "${m.groupValues[1]}=${m.groupValues[2]}${m.groupValues[2]}" else ""
            }
        }
    }
    val strayCode = codeRanges(body)
    body = bareFolio.replace(body) { m -> if (strayCode.covers(m.range.first)) m.value else "" }

    val references = numbers.values.map { (n, source) ->
        val gaps = metadataGaps(source)
        if (source.source.doi.isNotBlank() && doi(source.source.doi) == null)
            issues += ExportIssue(Problem.INVALID_DOI, source.title, source.source.doi)
        if (source.source.url.isNotBlank() && webUrl(source.source.url) == null)
            issues += ExportIssue(Problem.INVALID_URL, source.title, source.source.url)
        val missing = gaps.filter { it == "author" || it == "date" || it == "title" }
        if (missing.isNotEmpty()) issues += ExportIssue(Problem.INCOMPLETE, source.title, "No " + missing.joinToString(" or "))
        Reference(n, source, referenceEntry(source))
    }
    val unresolved = issues.count { it.problem.unresolved }
    val markdown = buildString {
        append(body.trimEnd('\n', ' ', '\t'))
        // Code that was never closed would swallow the references.
        if (references.isNotEmpty() || unresolved > 0) openFence(body)?.let { append('\n').append(it) }
        if (references.isNotEmpty() || unresolved > 0) {
            append("\n\n## References\n\n")
            for (r in references) append(r.number).append(". ").append(r.entry).append('\n')
            if (unresolved > 0) {
                if (references.isNotEmpty()) append('\n')
                append("*Incomplete: ").append(unresolved)
                append(if (unresolved == 1) " citation has" else " citations have")
                append(" no reference and ").append(if (unresolved == 1) "is" else "are").append(" marked in the text.*\n")
            }
        } else append('\n')
    }
    return PortableExport(markdown, references, issues)
}

private fun String.escapeOpeningBracket(): String {
    val open = lastIndexOf('[')
    return if (open < 0 || !endsWith("]")) this else substring(0, open) + "\\" + substring(open)
}

private fun render(link: FolioLink, found: Resolved, isPrivate: (Doc) -> Boolean,
                   issues: MutableList<ExportIssue>, number: (Doc) -> Int): String {
    val source = found.source
    val caption = link.caption.trim()
    // A private source is left out whatever its state, so not even its caption names it.
    // Every kind: a handwriting link's caption is its transcript and a note link's caption its title.
    if (source != null && isPrivate(source)) {
        issues += ExportIssue(Problem.PRIVATE, "Private source")
        return PRIVATE_MARK
    }
    if (!found.anchor.resolved || source == null) {
        if (link.kind == LinkKind.STROKE) {
            issues += ExportIssue(if (found.anchor == Anchor.IN_TRASH) Problem.IN_TRASH else Problem.MISSING, caption, "Handwriting link")
            return caption
        }
        issues += ExportIssue(if (found.anchor == Anchor.IN_TRASH) Problem.IN_TRASH else Problem.MISSING, caption)
        return listOf(caption, MISSING_MARK).filter { it.isNotEmpty() }.joinToString(" ")
    }
    return when (link.kind) {
        LinkKind.EXCERPT -> {
            val e = requireNotNull(found.excerpt)
            if (found.anchor == Anchor.PDF_CHANGED) issues += ExportIssue(Problem.PDF_CHANGED, caption)
            if (found.anchor == Anchor.LOCATION_LOST) issues += ExportIssue(Problem.LOCATION_LOST, caption)
            val page = e.label.trim()
            // Folio's own captions end with the page; the locator carries it instead.
            val name = caption.removeSuffix(", p. $page").removeSuffix(" p. $page").trim().removeSuffix(",").trim()
                .ifEmpty { escapeMarkdown(citeLabel(source)) }
            val locator = if (page.isEmpty()) "" else ", p. ${escapeMarkdown(page)}"
            "$name [${number(source)}$locator]"
        }
        LinkKind.DOC -> if (source.pdfHash != null)
            "${caption.ifEmpty { escapeMarkdown(citeLabel(source)) }} [${number(source)}]" else caption
        LinkKind.STROKE -> caption
    }
}

class BibTeX(val text: String, val keys: Map<String, String>, val skipped: List<Doc>)

/** Sources with a title and at least one more identifying field. */
fun adequate(source: Doc): Boolean {
    val title = source.title.isNotBlank() && source.title != "Untitled"
    val more = source.source.author.isNotBlank() || source.source.date.isNotBlank() ||
        doi(source.source.doi) != null || webUrl(source.source.url) != null
    return title && more
}

private fun bibValue(value: String): String {
    val out = StringBuilder()
    for (c in value.replace(spaces, " ").trim()) when (c) {
        '\\' -> out.append("\\textbackslash{}")
        '{', '}', '&', '%', '$', '#', '_' -> out.append('\\').append(c)
        '~' -> out.append("\\textasciitilde{}")
        '^' -> out.append("\\textasciicircum{}")
        else -> out.append(c)
    }
    return out.toString()
}

private fun ascii(value: String): String {
    val special = mapOf('ß' to "ss", 'ø' to "o", 'Ø' to "O", 'æ' to "ae", 'Æ' to "AE", 'œ' to "oe", 'Œ' to "OE",
        'ł' to "l", 'Ł' to "L", 'đ' to "d", 'Đ' to "D", 'þ' to "th", 'ı' to "i")
    val mapped = value.map { special[it] ?: it.toString() }.joinToString("")
    return Normalizer.normalize(mapped, Normalizer.Form.NFKD).replace(Regex("\\p{M}+"), "").filter { it.isLetterOrDigit() && it.code < 128 }
}

/** A readable key from known fields: surname, year, first title word. */
fun baseKey(source: Doc): String {
    val given = source.source.citeKey.trim().filter { it.isLetterOrDigit() && it.code < 128 || it in "_:.-" }
    if (given.isNotEmpty()) return given
    val author = source.source.author.trim().split(Regex("\\s+and\\s+|;")).first().trim()
    val surname = if (',' in author) author.substringBefore(',') else author.split(Regex("\\s+")).last()
    val year = Regex("""\d{4}""").find(source.source.date)?.value.orEmpty()
    val word = source.title.split(Regex("\\s+")).map(::ascii).firstOrNull { it.length > 3 }.orEmpty()
    return (ascii(surname).lowercase(Locale.ROOT) + year + word.lowercase(Locale.ROOT)).ifEmpty { "source" }
}

/** a to z, then aa, ab and on. */
private fun letters(n: Int): String = (if (n >= 26) letters(n / 26 - 1) else "") + ('a' + n % 26)

/**
 * BibTeX for the given sources in order. Keys are stable for the same input and unique within
 * the file. With no known publication type every record is `@misc`.
 */
fun bibtex(sources: List<Doc>): BibTeX {
    val used = HashSet<String>()
    val keys = LinkedHashMap<String, String>()
    val skipped = mutableListOf<Doc>()
    val text = StringBuilder()
    for (source in sources.distinctBy { it.id }) {
        if (!adequate(source)) { skipped += source; continue }
        val base = baseKey(source)
        var key = base
        var nth = 0
        while (!used.add(key.lowercase(Locale.ROOT))) key = base + letters(nth++)
        keys[source.id] = key
        val fields = mutableListOf("title" to bibValue(source.title))
        if (source.source.author.isNotBlank()) fields += "author" to bibValue(source.source.author.split(';').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" and "))
        val date = source.source.date.trim()
        val year = Regex("""^(\d{4})""").find(date)?.value
        if (year != null) fields += "year" to year
        if (Regex("""^\d{4}-\d{2}(-\d{2})?$""").matches(date)) fields += "date" to date
        else if (year == null && date.isNotEmpty()) fields += "note" to bibValue(date)
        doi(source.source.doi)?.let { fields += "doi" to it }
        webUrl(source.source.url)?.let { fields += "url" to it }
        if (text.isNotEmpty()) text.append('\n')
        text.append("@misc{").append(key).append(",\n")
        text.append(fields.joinToString(",\n") { (name, value) -> "  $name = {$value}" })
        text.append("\n}\n")
    }
    return BibTeX(text.toString(), keys, skipped)
}
