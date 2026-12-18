package folio.ink

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import folio.rows
import folio.runSql
import folio.strings
import folio.write
import java.io.Closeable
import java.io.File

/**
 * Derived handwriting facts kept on this device only: which strokes a reviewed transcript covered when
 * it was saved here, and automatic readings of unreviewed lines. Nothing here is a person's writing,
 * so the file lives apart from the library, is never synced, archived or backed up, and can be deleted
 * at any time. A damaged file is replaced by an empty one.
 */
class HandwritingIndex(private val file: File) : Closeable {
    private var db: SQLiteConnection = open()

    private fun open(): SQLiteConnection = try { connect() } catch (_: Exception) {
        discard()
        connect()
    }

    private fun discard() {
        for (suffix in listOf("", "-wal", "-shm", "-journal")) File(file.path + suffix).delete()
    }

    private fun connect(): SQLiteConnection {
        file.parentFile?.mkdirs()
        val c = BundledSQLiteDriver().open(file.absolutePath)
        try {
            c.runSql("PRAGMA journal_mode=WAL")
            c.runSql("PRAGMA synchronous=NORMAL")
            val version = c.rows("PRAGMA user_version") { getInt(0) }.single()
            if (version > VERSION) error("Index from a newer release")
            c.runSql("CREATE TABLE IF NOT EXISTS membership(doc TEXT NOT NULL, anchor TEXT NOT NULL, transcript TEXT NOT NULL, members TEXT NOT NULL, PRIMARY KEY(doc,anchor))")
            c.runSql("CREATE TABLE IF NOT EXISTS lines(doc TEXT NOT NULL, key TEXT NOT NULL, revision TEXT NOT NULL, page INTEGER NOT NULL, strokes TEXT NOT NULL, fingerprints TEXT NOT NULL, recognizer TEXT NOT NULL, text TEXT NOT NULL, PRIMARY KEY(doc,key))")
            c.runSql("CREATE TABLE IF NOT EXISTS indexed(doc TEXT NOT NULL, recognizer TEXT NOT NULL, revision TEXT NOT NULL, PRIMARY KEY(doc,recognizer))")
            c.runSql("PRAGMA user_version=$VERSION")
            c.rows("SELECT count(*) FROM lines") { getLong(0) }
            return c
        } catch (e: Exception) {
            c.close()
            throw e
        }
    }

    @Synchronized fun remember(doc: String, anchor: String, transcript: String, members: Collection<String>) {
        if (transcript.isBlank()) { forget(doc, anchor); return }
        db.runSql("INSERT OR REPLACE INTO membership VALUES(?,?,?,?)", doc, anchor, transcript,
            (listOf(anchor) + members).distinct().joinToString("\n"))
    }

    @Synchronized fun forget(doc: String, anchor: String) =
        db.runSql("DELETE FROM membership WHERE doc=? AND anchor=?", doc, anchor)

    @Synchronized fun memberships(doc: String): Map<String, Membership> =
        db.rows("SELECT anchor,transcript,members FROM membership WHERE doc=?", doc) {
            Membership(getText(0), getText(1), getText(2).split('\n').filter { it.isNotEmpty() })
        }.associateBy { it.anchor }

    @Synchronized fun lines(doc: String): List<RecognizedLine> =
        db.rows("SELECT revision,page,strokes,fingerprints,recognizer,text FROM lines WHERE doc=? ORDER BY page,rowid", doc) {
            RecognizedLine(doc, getText(0), getInt(1), getText(2).split('\n'), getText(3).split('\n'), getText(4), getText(5))
        }

    /** The revision a recognizer last finished reading in, or null if it never did. */
    @Synchronized fun indexedAt(doc: String, recognizer: String): String? =
        db.strings("SELECT revision FROM indexed WHERE doc=? AND recognizer=?", doc, recognizer).singleOrNull()

    /**
     * Records one finished pass over `revision`. Readings of ink that is no longer there, or that changed,
     * are removed in the same transaction, so a search never sees half a pass.
     */
    @Synchronized fun update(doc: String, revision: String, recognizer: String, kept: Set<String>, added: List<RecognizedLine>) {
        require(added.all { it.doc == doc && it.recognizer == recognizer })
        db.write {
            val keys = kept + added.map { it.key }
            val old = db.strings("SELECT key FROM lines WHERE doc=? AND recognizer=?", doc, recognizer)
            for (k in old) if (k !in keys) db.runSql("DELETE FROM lines WHERE doc=? AND key=?", doc, k)
            for (l in added) db.runSql("INSERT OR REPLACE INTO lines VALUES(?,?,?,?,?,?,?,?)", doc, l.key, l.revision,
                l.page, l.strokes.joinToString("\n"), l.fingerprints.joinToString("\n"), recognizer, l.text.lowercase())
            db.runSql("INSERT OR REPLACE INTO indexed VALUES(?,?,?)", doc, recognizer, revision)
        }
    }

    /** Documents whose automatic readings contain every term. Callers still check each line is current. */
    @Synchronized fun docs(terms: List<String>): Set<String> {
        if (terms.isEmpty()) return emptySet()
        var result: Set<String>? = null
        for (t in terms.take(32)) {
            val found = db.strings("SELECT DISTINCT doc FROM lines WHERE instr(text,?)>0", t.lowercase()).toSet()
            result = result?.intersect(found) ?: found
            if (result.isEmpty()) break
        }
        return result.orEmpty()
    }

    /** Every document this index holds anything for, so readings of notes deleted for good can be purged. */
    @Synchronized fun known(): Set<String> =
        (db.strings("SELECT DISTINCT doc FROM lines") + db.strings("SELECT DISTINCT doc FROM membership") +
            db.strings("SELECT DISTINCT doc FROM indexed")).toSet()

    /** A deleted note leaves nothing behind. */
    @Synchronized fun purge(doc: String) = db.write {
        db.runSql("DELETE FROM lines WHERE doc=?", doc)
        db.runSql("DELETE FROM indexed WHERE doc=?", doc)
        db.runSql("DELETE FROM membership WHERE doc=?", doc)
    }

    /** Removes every automatic reading. Reviewed transcripts live in the notes and are untouched. */
    @Synchronized fun clearRecognized() = db.write {
        db.runSql("DELETE FROM lines")
        db.runSql("DELETE FROM indexed")
    }

    @Synchronized fun readings(): Int = db.rows("SELECT count(*) FROM lines") { getInt(0) }.single()

    @Synchronized fun documents(): Int = db.rows("SELECT count(DISTINCT doc) FROM lines") { getInt(0) }.single()

    @Synchronized override fun close() = db.close()

    companion object {
        private const val VERSION = 1
    }
}
