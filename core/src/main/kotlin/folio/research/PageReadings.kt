package folio.research

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import folio.Doc
import folio.Kind
import folio.Rect
import folio.rows
import folio.runSql
import folio.strings
import java.io.Closeable
import java.io.File

/** Where the words found on a PDF page came from. Only the first two are part of the document. */
enum class PageTextSource { EMBEDDED, REVIEWED, MACHINE, NONE }

/**
 * Machine readings of scanned PDF pages, made on this device only when the person turned reading on.
 * Keyed by the PDF's content hash, page, rotation and recognizer version, so a different file, a turned
 * page or a newer recognizer reads again and an identical copy of a paper is never read twice. Readings
 * are never written into the PDF or the note, never synced, archived or backed up; promoting one to page
 * text is a separate, reviewed step. A damaged file is replaced by an empty one.
 */
/** A page this device read that holds the words, and where on the page as shown, when the recognizer said. */
data class MachineHit(val doc: Doc, val page: Int, val snippet: String, val rects: List<Rect>)

class PageReadings(private val file: File) : Closeable {
    private var db: SQLiteConnection = try { connect() } catch (_: Exception) { discard(); connect() }

    private fun discard() { for (s in listOf("", "-wal", "-shm", "-journal")) File(file.path + s).delete() }
    private fun connect(): SQLiteConnection {
        file.parentFile?.mkdirs()
        val c = BundledSQLiteDriver().open(file.absolutePath)
        try {
            c.runSql("PRAGMA journal_mode=WAL")
            // Readings can always be made again, so an older or newer layout is simply started over.
            if (c.rows("PRAGMA user_version") { getInt(0) }.single() != VERSION) c.runSql("DROP TABLE IF EXISTS readings")
            c.runSql("""CREATE TABLE IF NOT EXISTS readings(pdf TEXT NOT NULL, page INTEGER NOT NULL, rotation INTEGER NOT NULL,
                recognizer TEXT NOT NULL, text TEXT NOT NULL, boxes TEXT NOT NULL, PRIMARY KEY(pdf,page,rotation,recognizer))""")
            c.runSql("PRAGMA user_version=$VERSION")
            c.rows("SELECT count(*) FROM readings") { getLong(0) }
            return c
        } catch (e: Exception) { c.close(); throw e }
    }

    /**
     * Stores what the recognizer found, possibly nothing: an empty reading means "read, no text", so it is not
     * read again. `boxes` gives each line of `text` its place on the page as shown, from 0 to 1; without exactly
     * one valid box per line no place is kept, since a wrong highlight is worse than none.
     */
    @Synchronized fun put(pdf: String, page: Int, rotation: Int, recognizer: String, text: String, boxes: List<Rect> = emptyList()) {
        require(page >= 0 && recognizer.isNotBlank())
        val kept = text.take(MAX_TEXT)
        val valid = kept.length == text.length && boxes.size == text.lines().size &&
            boxes.all { r -> listOf(r.left, r.top, r.right, r.bottom).all { it in 0f..1f } && r.left < r.right && r.top < r.bottom }
        db.runSql("INSERT OR REPLACE INTO readings VALUES(?,?,?,?,?,?)", pdf, page, normal(rotation), recognizer, kept,
            if (valid) boxes.joinToString("\n") { "${it.left},${it.top},${it.right},${it.bottom}" } else "")
    }

    /** The reading of a page as the file turns it. A file's rotation is part of the file, so there is one per page. */
    private fun reading(pdf: String, page: Int, recognizer: String): Pair<String, List<Rect>>? =
        db.rows("SELECT text,boxes FROM readings WHERE pdf=? AND page=? AND recognizer=? ORDER BY rotation LIMIT 1", pdf, page, recognizer) {
            getText(0) to getText(1).lines().filter { it.isNotEmpty() }.map { l -> l.split(',').map(String::toFloat).let { Rect(it[0], it[1], it[2], it[3]) } }
        }.singleOrNull()

    @Synchronized fun get(pdf: String, page: Int, rotation: Int, recognizer: String): String? =
        db.strings("SELECT text FROM readings WHERE pdf=? AND page=? AND rotation=? AND recognizer=?", pdf, page, normal(rotation), recognizer).singleOrNull()

    /**
     * Pages of these documents that have no text of their own and no reading yet by this recognizer, in
     * library order, at most `limit`. Trashed documents and pages with embedded or reviewed text are skipped.
     */
    @Synchronized fun wanted(docs: List<Doc>, recognizer: String, limit: Int = 20): List<Pair<Doc, Int>> {
        val out = ArrayList<Pair<Doc, Int>>()
        for (d in docs) {
            if (d.kind != Kind.PDF || d.deleted || d.pdfHash == null) continue
            for (page in 0 until d.pages) {
                if (source(d, page) != PageTextSource.NONE) continue
                if (reading(requireNotNull(d.pdfHash), page, recognizer) != null) continue
                out += d to page
                if (out.size >= limit) return out
            }
        }
        return out
    }

    /** Where the searchable text of a page comes from. */
    fun source(d: Doc, page: Int, recognizer: String? = null): PageTextSource = when {
        d.pageText.getOrNull(page).orEmpty().isNotBlank() -> if ("ocr-page-${page + 1}" in d.tags) PageTextSource.REVIEWED else PageTextSource.EMBEDDED
        recognizer != null && d.pdfHash != null && !reading(requireNotNull(d.pdfHash), page, recognizer)?.first.isNullOrBlank() -> PageTextSource.MACHINE
        else -> PageTextSource.NONE
    }

    /** Machine-read pages of these documents containing every term, with a snippet and the lines that hold a term. */
    @Synchronized fun search(docs: List<Doc>, terms: List<String>, recognizer: String, limit: Int = 50): List<MachineHit> {
        val words = terms.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val out = ArrayList<MachineHit>()
        for (d in docs) {
            if (d.kind != Kind.PDF || d.deleted || d.pdfHash == null) continue
            for (page in 0 until d.pages) {
                if (source(d, page) != PageTextSource.NONE) continue  // its own text is searched by the library
                val (text, boxes) = reading(requireNotNull(d.pdfHash), page, recognizer) ?: continue
                val lower = text.lowercase()
                if (!words.all { lower.contains(it) }) continue
                val at = maxOf(0, text.indexOf(words.first(), ignoreCase = true))  // lower case can be longer than what it stands for
                val places = if (boxes.isEmpty()) emptyList() else text.lines().zip(boxes).filter { (line, _) -> words.any { it in line.lowercase() } }.map { it.second }.take(40)
                out += MachineHit(d, page, text.substring(maxOf(0, at - 60), minOf(text.length, at + 100)).replace('\n', ' ').trim(), places)
                if (out.size >= limit) return out
            }
        }
        return out
    }

    /** The files with a page read by this recognizer that holds every term. Cheap enough to ask before any document is opened. */
    @Synchronized fun files(terms: List<String>, recognizer: String): Set<String> {
        val words = terms.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptySet()
        return db.rows("SELECT pdf,text FROM readings WHERE recognizer=? AND text<>''", recognizer) { getText(0) to getText(1) }
            .filter { (_, text) -> text.lowercase().let { t -> words.all { it in t } } }.mapTo(HashSet()) { it.first }
    }

    /** Forgets every reading. Turning reading off, or Rebuild, starts from nothing. */
    @Synchronized fun clear() = db.runSql("DELETE FROM readings")
    @Synchronized fun count(): Int = db.rows("SELECT count(*) FROM readings") { getInt(0) }.single()
    @Synchronized override fun close() = db.close()

    private fun normal(rotation: Int) = ((rotation % 360) + 360) % 360

    companion object { const val MAX_TEXT = 200_000; private const val VERSION = 2 }
}
