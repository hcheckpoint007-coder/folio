package folio

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File

internal fun SQLiteStatement.bind(args: Array<out Any?>) {
    args.forEachIndexed { index, value ->
        val i = index + 1
        when (value) {
            null -> bindNull(i)
            is String -> bindText(i, value)
            is ByteArray -> bindBlob(i, value)
            is Boolean -> bindBoolean(i, value)
            is Long -> bindLong(i, value)
            is Int -> bindInt(i, value)
            else -> error("Unsupported SQLite parameter")
        }
    }
}

internal fun SQLiteConnection.runSql(sql: String, vararg args: Any?) {
    prepare(sql).use { it.bind(args); it.step() }
}

internal fun <T> SQLiteConnection.rows(sql: String, vararg args: Any?, map: SQLiteStatement.() -> T): List<T> =
    prepare(sql).use { statement ->
        statement.bind(args)
        buildList { while (statement.step()) add(statement.map()) }
    }

internal fun SQLiteConnection.strings(sql: String, vararg args: Any?) =
    rows(sql, *args) { getText(0) }

internal fun <T> SQLiteConnection.write(block: () -> T): T {
    runSql("BEGIN IMMEDIATE")
    try {
        val value = block()
        runSql("COMMIT")
        return value
    } catch (failure: Throwable) {
        // SQLITE_FULL and IO errors can already have aborted the transaction.
        try {
            if (inTransaction()) runSql("ROLLBACK")
        } catch (rollback: Throwable) {
            failure.addSuppressed(rollback)
        }
        throw failure
    }
}

/** A copy of the database as the previous release left it, taken before the format changes. The files
 * in blobs are never rewritten, so this one file is all a return to that release needs. */
internal fun SQLiteConnection.keepBeforeUpgrade(root: File, to: Int): String? {
    val version = rows("PRAGMA user_version") { getInt(0) }.single()
    if (version == 0 || version >= to) return null
    val folder = File(root, "backups")
    val file = File(folder, "before-format-$to.sqlite")
    return try {
        check(folder.isDirectory || folder.mkdirs())
        if (file.exists()) return file.name // an earlier attempt already kept the older state
        val partial = File(folder, file.name + ".partial")
        partial.delete()
        runSql("VACUUM INTO ?", partial.absolutePath)
        // On the disk for good before the upgrade that it protects against begins.
        java.nio.channels.FileChannel.open(partial.toPath(), java.nio.file.StandardOpenOption.WRITE).use { it.force(true) }
        check(partial.renameTo(file))
        runCatching { java.nio.channels.FileChannel.open(folder.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) } }
        file.name
    } catch (_: Exception) { null }
}

internal fun database(root: File): SQLiteConnection {
    check(root.isDirectory || root.mkdirs()) { "Cannot create Folio profile" }
    val db = BundledSQLiteDriver().open(File(root, "folio.sqlite").absolutePath)
    try {
        db.runSql("PRAGMA busy_timeout=5000")
        db.runSql("PRAGMA foreign_keys=ON")
        db.runSql("PRAGMA trusted_schema=OFF")
        // AndroidX bundles SQLite 3.50.1. Acquire exclusive mode *before* WAL
        // so a second process cannot hit SQLite's multi-connection WAL-reset race.
        check(db.strings("PRAGMA locking_mode=EXCLUSIVE").single() == "exclusive")
        check(db.strings("PRAGMA journal_mode=WAL").single() == "wal")
        db.runSql("PRAGMA synchronous=FULL")
        return db
    } catch (e: Throwable) {
        db.close()
        throw e
    }
}

// The append-only journal is the outbox. Ordered edges permit multiple merge parents.
// Keep the current heads separate from the replaceable search and library projections.
internal fun SQLiteConnection.migrate(forceFallback: Boolean, reindex: (String) -> Unit) = write {
    val version = rows("PRAGMA user_version") { getInt(0) }.single()
    require(version in 0..3) { "This profile needs a newer release of Folio" }
    if (version < 1) {
        runSql("CREATE TABLE settings(name TEXT PRIMARY KEY, value TEXT NOT NULL)")
        runSql("INSERT INTO settings VALUES ('device', ?)", uid())
        runSql("""CREATE TABLE journal(
            id TEXT PRIMARY KEY, doc TEXT NOT NULL, stamp INTEGER NOT NULL, private INTEGER NOT NULL,
            pdf TEXT, depth INTEGER NOT NULL, payload BLOB NOT NULL
        )""")
        runSql("CREATE INDEX by_doc ON journal(doc,private)")
        runSql("""CREATE TABLE edges(child TEXT NOT NULL REFERENCES journal(id),
            parent TEXT NOT NULL REFERENCES journal(id), PRIMARY KEY(child,parent))""")
        runSql("CREATE TABLE heads(doc TEXT NOT NULL, id TEXT PRIMARY KEY REFERENCES journal(id))")
        runSql("CREATE INDEX heads_by_doc ON heads(doc)")
        runSql("PRAGMA user_version=1")
    }
    if (version < 2) {
        runSql("""CREATE TABLE library(
            doc TEXT PRIMARY KEY, head TEXT NOT NULL REFERENCES journal(id), stamp INTEGER NOT NULL,
            pinned INTEGER NOT NULL, deleted INTEGER NOT NULL, kind TEXT NOT NULL,
            project TEXT NOT NULL, author TEXT NOT NULL, tags TEXT NOT NULL
        )""")
        runSql("CREATE INDEX by_recency ON library(pinned DESC,stamp DESC)")
        val fts = !forceFallback && rows("SELECT sqlite_compileoption_used('ENABLE_FTS5')") { getBoolean(0) }.single()
        if (fts) {
            runSql("""CREATE VIRTUAL TABLE words USING fts5(body, tokenize="unicode61 remove_diacritics 0 categories 'L* N* M*'")""")
        } else {
            runSql("CREATE TABLE words(body TEXT NOT NULL)")
        }
        runSql("INSERT INTO settings VALUES ('index',?)", if (fts) "fts5" else "plain")
        strings("SELECT DISTINCT doc FROM heads").forEach(reindex)
        runSql("PRAGMA user_version=2")
    }
    if (version < 3) {
        // paged marks a revision that names its pages. A release from before page names cannot read one,
        // so sync keeps such a notebook back from it. delivery is the list of local changes a paired
        // device has not confirmed yet: a row is written in the transaction that writes the revision.
        runSql("ALTER TABLE journal ADD COLUMN paged INTEGER NOT NULL DEFAULT 0")
        runSql("CREATE TABLE peers(peer TEXT PRIMARY KEY, confirmed INTEGER NOT NULL, received INTEGER NOT NULL) WITHOUT ROWID")
        runSql("CREATE TABLE delivery(peer TEXT NOT NULL, revision TEXT NOT NULL, PRIMARY KEY(peer,revision)) WITHOUT ROWID")
        runSql("PRAGMA user_version=3")
    }
}
