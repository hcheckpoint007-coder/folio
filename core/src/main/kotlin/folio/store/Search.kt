package folio

import androidx.sqlite.SQLiteConnection
import java.time.LocalDate
import java.time.ZoneId

private fun Doc.searchable(): String = buildString {
    appendLine(title)
    appendLine(project)
    appendLine(notebook)
    appendLine(source.author)
    appendLine(source.citeKey)
    appendLine(source.doi)
    tags.forEach { appendLine(it) }
    appendLine(text)
    pageText.forEach { appendLine(it) }
    excerpts.forEach { appendLine(it.quote); appendLine(it.comment); appendLine(it.claim) }
    strokes.forEach { if (it.transcript.isNotBlank()) appendLine(it.transcript) }
}

private fun Doc.transcripts() = strokes.asSequence().map { it.transcript }.filterNot { it.isBlank() }.toList()

/** The title in what the search keeps of a note, or without one the first words of its text: never the project it lies in. See [searchable]. */
internal fun String.words(project: String, tags: List<String>): String {
    val lines = lines(); if (lines.size > 6) return lines[0].ifBlank { lines.drop(6).firstOrNull { it.isNotBlank() && it !in tags }.orEmpty() }
    val inside = token.findAll(project).joinToString(" ", " ", " ") { it.value }
    return if (inside.isBlank()) this else substringBefore(inside).ifBlank { substringAfter(inside) }
}
internal fun SQLiteConnection.index(revision: Revision, base: Revision? = null) {
    val doc = revision.doc
    // Pure ink edits don't change search terms. Compare everything except
    // geometry and preserve the old rowid only if this exact base is indexed.
    // A stale editor or a different conflict head must rebuild the projection.
    if (base != null && doc.copy(strokes = base.doc.strokes) == base.doc &&
        (doc.strokes === base.doc.strokes || doc.transcripts() == base.doc.transcripts())) {
        val updated = rows("UPDATE library SET head=?,stamp=? WHERE doc=? AND head=? RETURNING rowid",
            revision.id, revision.timestamp, doc.id, base.id) { getLong(0) }
        if (updated.isNotEmpty()) return
    }
    val previous = rows("SELECT rowid FROM library WHERE doc=?", doc.id) { getLong(0) }.singleOrNull()
    if (previous != null) runSql("DELETE FROM words WHERE rowid=?", previous)
    runSql("""INSERT OR REPLACE INTO library VALUES(?,?,?,?,?,?,?,?,?)""",
        doc.id, revision.id, revision.timestamp, doc.pinned, doc.deleted, doc.kind.name.lowercase(),
        doc.project.lowercase(), doc.source.author.lowercase(),
        doc.tags.joinToString("\n", prefix = "\n", postfix = "\n").lowercase())
    if (!doc.deleted) {
        val text = doc.searchable().lowercase()
        val indexed = if (strings("SELECT value FROM settings WHERE name='index'").single() == "plain") {
            token.findAll(text).joinToString(" ", prefix = " ") { it.value }
        } else text
        runSql("INSERT INTO words(rowid,body) SELECT rowid,? FROM library WHERE doc=?",
            indexed, doc.id)
    }
}

private val filter = Regex("""(?i)(?:^|\s)(project|type|author|tag|after|before):("[^"]+"|\S+)""")
private val token = Regex("""[\p{L}\p{N}\p{M}]+""")

/** The words a query searches for, without its filters, exactly as the library reads them. */
fun searchTerms(query: String): List<String> {
    val body = filter.replace(query.take(2048)) { " " }
    return token.findAll(body.lowercase()).map { it.value }.take(32).toList()
}

enum class GalleryScope { ACTIVE, PINNED, READING, ARCHIVE, TRASH }

data class GalleryFilter(
    val query: String = "",
    val scope: GalleryScope = GalleryScope.ACTIVE,
    val project: String? = null,
    val kind: Kind? = null,
    val alphabetical: Boolean = false,
    /** Documents this device read automatically for the same terms. Held in a local index, never synced. */
    val recognized: Set<String> = emptySet()
)

/** Immutable pointers only. A hit's snippet and page are computed for visible rows. */
class GalleryEntry internal constructor(
    val id: String,
    val head: String,
    val stamp: Long,
    val pinned: Boolean,
    internal val terms: List<String>
)

class GalleryResult internal constructor(
    val entries: List<GalleryEntry>,
    val projects: List<String>,
    val hasConflicts: Boolean
)

/** Only what will be shown is read: every hit loads its whole document, strokes included. */
internal fun SQLiteConnection.find(query: String, most: Int = 100, load: (String) -> Doc?): List<Hit> =
    lookup(query, null).take(most).mapNotNull { load(it.head)?.hit(it.terms) }

internal fun SQLiteConnection.gallery(options: GalleryFilter): GalleryResult {
    // The projection normalizes project names. Read the original spelling from
    // one current revision per project, never reconstructing any stroke chains.
    // Of one that is damaged only the lower case of the index is left.
    val projects = strings("""SELECT CASE WHEN json_valid(CAST(payload AS TEXT)) THEN coalesce(json_extract(CAST(payload AS TEXT),'$.data.project'),'Inbox') ELSE library.project END
        FROM library JOIN journal ON journal.id=library.head WHERE head IN (SELECT min(head) FROM library WHERE deleted=0 GROUP BY project)""")
    val conflicts = strings("SELECT doc FROM heads GROUP BY doc HAVING count(*)>1 LIMIT 1")
    return GalleryResult(lookup(options.query, options), projects.sorted(), conflicts.isNotEmpty())
}

private fun SQLiteConnection.lookup(query: String, options: GalleryFilter?): List<GalleryEntry> {
    val trash = options?.scope == GalleryScope.TRASH
    val q = if (trash) "" else query.take(2048)
    val args = mutableListOf<Any>()
    val clauses = mutableListOf(if (trash) "library.deleted=1" else "library.deleted=0")
    val body = filter.replace(q) { match ->
        val key = match.groupValues[1].lowercase()
        val value = match.groupValues[2].trim('"').lowercase()
        when (key) {
            "project" -> { clauses += "instr(project,?)>0"; args += value }
            "type" -> { clauses += "kind=?"; args += value }
            "author" -> { clauses += "instr(author,?)>0"; args += value }
            "tag" -> { clauses += "instr(tags,?)>0"; args += "\n$value\n" }
            else -> {
                val date = runCatching { LocalDate.parse(value).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
                if (date == null) clauses += "0" else {
                    clauses += if (key == "after") "stamp>=?" else "stamp<?"
                    args += date
                }
            }
        }
        " "
    }
    val terms = token.findAll(body.lowercase()).map { it.value }.take(32).toList()
    if (terms.isEmpty() && clauses.size == 1 && q.isNotBlank()) return emptyList()
    if (options != null) {
        options.project?.let { clauses += "library.project=?"; args += it.lowercase() }
        options.kind?.let { clauses += "library.kind=?"; args += it.name.lowercase() }
        when (options.scope) {
            GalleryScope.ACTIVE -> { clauses += "instr(tags,?)=0"; args += "\nfolio-archived\n" }
            GalleryScope.PINNED -> clauses += "pinned=1"
            GalleryScope.READING -> { clauses += "instr(tags,?)>0"; args += "\nreading-queue\n" }
            GalleryScope.ARCHIVE -> { clauses += "instr(tags,?)>0"; args += "\nfolio-archived\n" }
            GalleryScope.TRASH -> Unit
        }
    }
    val filtered = clauses.toList()
    val filterArgs = args.toList()
    val indexed = terms.isNotEmpty() && strings("SELECT value FROM settings WHERE name='index'").single() == "fts5"
    // The index holds whole runs of letters. A script written without spaces makes one run of a sentence, so its words are looked for inside.
    val (inside, starting) = terms.partition(::unspaced)
    val useFts = indexed && starting.isNotEmpty()
    if (useFts) {
        clauses += "words MATCH ?"
        args += starting.joinToString(" AND ") { "\"$it\"*" }
    } else starting.forEach { clauses += "instr(words.body,?)>0"; args += " $it" }
    inside.forEach { clauses += "instr(words.body,?)>0"; args += it }
    val order = if (useFts) "rank, " else ""
    val from = if (terms.isEmpty()) "library" else "words JOIN library ON library.rowid=words.rowid"
    val limit = if (options == null || q.isNotBlank()) "LIMIT 100" else ""
    var entries = rows("""SELECT doc,head,stamp,pinned FROM $from
        WHERE ${clauses.joinToString(" AND ")}
        ORDER BY ${order}pinned DESC, stamp DESC, doc $limit""", *args.toTypedArray()) {
        GalleryEntry(getText(0), getText(1), getLong(2), getBoolean(3), terms)
    }
    // Handwriting read automatically on this device matches after everything the notes themselves say.
    // The same filters apply; the local index only names documents.
    val extra = if (options == null || trash || terms.isEmpty()) emptyList()
        else (options.recognized - entries.mapTo(HashSet()) { it.id }).sorted().take(500)
    if (extra.isNotEmpty()) {
        entries = entries + rows("""SELECT doc,head,stamp,pinned FROM library
            WHERE ${filtered.joinToString(" AND ")} AND doc IN (${extra.joinToString(",") { "?" }})
            ORDER BY pinned DESC, stamp DESC, doc""", *(filterArgs + extra).toTypedArray()) {
            GalleryEntry(getText(0), getText(1), getLong(2), getBoolean(3), terms)
        }
        if (limit.isNotEmpty()) entries = entries.take(100)
    }
    // The title is absent from the index, and Trash has no token index.
    // Both checkpoints and deltas always carry the current title in data.
    val byTitle = options?.alphabetical == true
    val titleSearch = trash && query.isNotBlank()
    if (!byTitle && !titleSearch) return entries
    val labels = entries.mapNotNull { entry ->
        val title = strings("""SELECT CASE WHEN json_valid(CAST(payload AS TEXT)) THEN coalesce(json_extract(CAST(payload AS TEXT),'$.data.title'),'Untitled') ELSE 'Untitled' END
            FROM journal WHERE id=?""", entry.head).single()
        if (titleSearch && !title.contains(query, true)) null else entry to title.lowercase()
    }
    return (if (byTitle) labels.sortedBy { it.second } else labels).map { it.first }
}

/** Chinese, Japanese, Thai, Lao, Khmer and Burmese are written without spaces between words. */
internal fun unspaced(term: String) = term.codePoints().anyMatch {
    when (Character.UnicodeScript.of(it)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.THAI,
        Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER, Character.UnicodeScript.MYANMAR -> true
        else -> false
    }
}

/** Where a term stands as the search finds it: at the start of a word. */
private fun String.wordAt(term: String): Int? {
    var at = indexOf(term, ignoreCase = true)
    if (unspaced(term)) return at.takeIf { it >= 0 }
    while (at >= 0) {
        if (at == 0 || !(this[at - 1].isLetterOrDigit() || Character.getType(this[at - 1]) in MARKS)) return at
        at = indexOf(term, at + 1, ignoreCase = true)
    }
    return null
}
private val MARKS = setOf(Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt())

internal fun Doc.hit(terms: List<String>): Hit {
    if (terms.isEmpty()) return Hit(this, text.ifBlank { title }.take(150))
    // The place that has every word, else the first one that has the most of them.
    var best: Hit? = null; var most = 0
    fun candidate(content: String, page: Int? = null, typed: Boolean = false, ink: folio.ink.InkTarget? = null): Hit? {
        if (content.isBlank()) return null
        val places = terms.mapNotNull { content.wordAt(it) }
        if (places.size <= most) return null
        val offset = places.first()
        val start = maxOf(0, offset - 48)
        val end = minOf(content.length, start + 150)
        val snippet = (if (start > 0) "\u2026" else "") +
            content.substring(start, end).replace('\n', ' ') + (if (end < content.length) "\u2026" else "")
        most = places.size
        best = Hit(this, snippet, page, offset.takeIf { typed }, ink)
        return best.takeIf { most == terms.size }
    }
    candidate(text, typed = true)?.let { return it }
    for (e in excerpts) candidate(e.comment + "\n" + e.quote + "\n" + e.claim, e.page)?.let { return it }
    // A reviewed transcript is saved on the first stroke of what was selected. Name that stroke; the
    // editor resolves it, and any selection recorded on this device, in the revision it opens.
    for (s in strokes) candidate(s.transcript, s.page,
        ink = folio.ink.InkTarget(s.id, listOf(s.id), s.page, folio.ink.InkSource.REVIEWED_ANCHOR))?.let { return it }
    for ((page, content) in pageText.withIndex()) candidate(content, page)?.let { return it }
    return best ?: Hit(this, text.ifBlank { title }.take(150))
}
