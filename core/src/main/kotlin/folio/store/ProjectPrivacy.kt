package folio

import androidx.sqlite.SQLiteConnection
import java.text.Normalizer

internal const val MAX_POLICY_BYTES = 4096
internal const val MAX_POLICIES_BYTES = 8 * 1024 * 1024
internal fun projectKey(value: String): String =
    Normalizer.normalize(value.trim().lowercase(), Normalizer.Form.NFC)

/**
 * The local policy is a projection over immutable changes. The SHA-256 of an
 * existing revision must never change when its project becomes private.
 * All calls are serialized by the owning Store and writes share its transaction.
 */
internal class ProjectPrivacy(private val db: SQLiteConnection) {
    private val names = mutableSetOf<String>()
    private val ids = mutableSetOf<String>()

    fun reload() {
        // Keep the stricter in-memory policy if a second storage error prevents
        // reloading after rollback.
        val restoredNames = db.strings("SELECT value FROM settings WHERE name GLOB 'private-project:*'")
        val restoredIds = db.strings("SELECT value FROM settings WHERE name GLOB 'private-doc:*'")
        names.clear()
        ids.clear()
        names += restoredNames
        ids += restoredIds
    }

    fun snapshot() = names.toSortedSet()
    fun includes(project: String) = names.isNotEmpty() && projectKey(project) in names
    fun enforce(doc: Doc): Doc = if (!doc.localOnly && (doc.id in ids || includes(doc.project))) {
        doc.copy(localOnly = true)
    } else doc

    fun includeDocument(id: String): Boolean {
        if (!ids.add(id)) return false
        db.runSql("INSERT INTO settings VALUES (?,?)", "private-doc:$id", id)
        db.runSql("UPDATE journal SET private=1 WHERE doc=? AND private=0", id)
        return true
    }

    fun protect(projects: Set<String>): Boolean {
        val added = projects.map(::projectKey).toSet() - names
        if (added.isEmpty()) return false
        var total = names.sumOf { it.encodeToByteArray().size }
        for (project in added) {
            val bytes = project.encodeToByteArray(throwOnInvalidSequence = true)
            require(bytes.size in 1..MAX_POLICY_BYTES && '\u0000' !in project) { "Invalid project name" }
            total += bytes.size
            require(total <= MAX_POLICIES_BYTES) { "Project policies exceed 8 MiB" }
            db.runSql("INSERT INTO settings VALUES (?,?)", "private-project:${bytes.checksum()}", project)
        }
        names.addAll(added)
        // Include trash, moved documents and non-visible conflict branches. Scan
        // each historical change at most once, independent of the number of policies.
        val matched = mutableSetOf<String>()
        db.prepare("SELECT doc,id,payload FROM journal").use { row ->
            while (row.step()) {
                val doc = row.getText(0)
                if (doc in ids || doc in matched) continue
                val bytes = row.getBlob(2)
                val change = try { Change.decode(bytes, row.getText(1)) } catch (_: IllegalArgumentException) { null }
                // A damaged change says nothing reliable about its project. When in doubt the document is protected: its present
                // project, or the name anywhere in what is left of the change, is enough. One damaged note must not keep a project from being private.
                if (change != null) { if (includes(change.data.project)) matched.add(doc) }
                else if (db.strings("SELECT project FROM library WHERE doc=?", doc).any(::includes) ||
                    Normalizer.normalize(bytes.decodeToString().lowercase(), Normalizer.Form.NFC).let { left -> added.any { "\"$it\"" in left } }) matched.add(doc)
            }
        }
        matched.forEach(::includeDocument)
        return true
    }
}
