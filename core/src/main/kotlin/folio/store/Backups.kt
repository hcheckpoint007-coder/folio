package folio

import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dated copies of a library in a folder of their own, apart from sync: a mistake that syncs to the other
 * device is still undone from here. Each copy holds every note with its full history, private ones too.
 * PDFs are kept once beside the copies, since their content never changes.
 */
object Backups {
    private const val PREFIX = "folio-"
    private const val SUFFIX = ".folio"

    private fun File.durable() = FileChannel.open(toPath(), StandardOpenOption.READ).use { it.force(true) }

    private fun copyVerified(from: File, to: File, hash: String, again: Boolean = false): Boolean {
        if (!again && to.isFile && to.length() == from.length()) return false
        val partial = File(to.parentFile, to.name + ".partial")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(from.inputStream(), digest).use { input ->
                FileOutputStream(partial).use { out -> input.copyTo(out, 64 * 1024); out.fd.sync() }
            }
            check(digest.digest().hexDigest() == hash) { "An attachment does not match its record" }
            check(partial.renameTo(to)) { "Could not keep an attachment" }
        } finally { partial.delete() }
        return true
    }

    private fun File.holds(hash: String) = isFile && runCatching { contentsHash() }.getOrNull() == hash

    /**
     * The kept PDFs to read through in this backup: the seventh that was read longest ago, by the time on each file.
     * Reading all of them every day would read the whole library's PDFs daily; this way a daily backup reads each
     * about once a week, and damage is found while the library most likely still has a good copy to mend it from.
     */
    private fun byLastReading(blobs: File, hashes: Collection<String>, now: Long): List<String> {
        val read = hashes.map { File(blobs, it) }.filter { it.isFile }
            .associate { file -> file.name to (file.lastModified().takeIf { it <= now } ?: 0L) }
        return read.keys.sortedWith(compareBy<String>({ read.getValue(it) }, { it }))
    }

    /** The copies in `folder`, newest first. */
    fun list(folder: File, now: Long = System.currentTimeMillis()): List<File> = folder.listFiles().orEmpty()
        .filter { it.isFile && it.name.startsWith(PREFIX) && it.name.endsWith(SUFFIX) }.sortedWith(compareByDescending(byAge(now)) { it.name })

    /** Orders copies by age. A second copy within one second is "…-1", which plain name order would put before the first. */
    private val byName: Comparator<String> = compareBy<String>({ it.removePrefix(PREFIX).removeSuffix(SUFFIX).split('-').take(2).joinToString("-") },
        { it.removePrefix(PREFIX).removeSuffix(SUFFIX).split('-').getOrNull(2)?.toIntOrNull() ?: 0 }, { it })

    /**
     * [byName], except that a copy dated well after `now` counts as older than all others. It was made while the clock was
     * wrong, and would otherwise pass for the newest until its date comes, pushing out every copy made since. Names hold
     * local time, which differs by up to 26 hours between two places, so only a date further ahead than that is wrong.
     */
    internal fun byAge(now: Long): Comparator<String> {
        val latest = stamp(now + 26 * 60 * 60 * 1000L)
        return compareBy<String> { it.removePrefix(PREFIX).removeSuffix(SUFFIX).split('-').take(2).joinToString("-") <= latest }.then(byName)
    }
    internal val byAge: Comparator<String> get() = byAge(System.currentTimeMillis())

    private fun stamp(now: Long) = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))

    /** Writes a new copy and removes all but the newest `keep`. The copy exists under its name only once complete. */
    fun write(store: Store, folder: File, keep: Int = 7, now: Long = System.currentTimeMillis()): File {
        require(keep >= 1)
        val blobs = File(folder, "blobs")
        check(blobs.isDirectory || blobs.mkdirs()) { "Cannot create the backup folder" }
        // A PDF gone from the library is still in the backup when an earlier one kept it whole, and its document stays with it.
        // With no such copy it is left out (with the document that needs it), not fatal: see Store.missingFiles.
        val attachments = store.manifest(false).blobs.filterTo(LinkedHashSet()) { store.blob(it).isFile || File(blobs, it).holds(it) }
        val waiting = byLastReading(blobs, attachments, now); var due = (waiting.size + 6) / 7
        for (hash in waiting) {
            if (due == 0) break
            val kept = File(blobs, hash)
            // Both can be damaged and still as long as they were. Then the paper is left out and named, and nobody is told that it is here.
            // It stays first in line until it is whole again, whatever time it bears, and takes no other PDF's turn.
            val bad = if (kept.holds(hash)) null else runCatching { copyVerified(store.blob(hash), kept, hash, again = true) }.exceptionOrNull()
            if (bad != null) { if (store.sound(hash)) throw bad; attachments.remove(hash); kept.setLastModified(0L); continue }
            kept.setLastModified(now); due--
        }
        for (hash in attachments.toList()) {
            val live = store.blob(hash); val kept = File(blobs, hash)
            // Nor may a library file that is gone or cut short stop the backup while the kept one is whole.
            // With neither whole, its document is left out, as for one that is missing.
            val copied = live.isFile && try { copyVerified(live, kept, hash) } catch (e: Exception) {
                if (kept.holds(hash)) false else if (!store.holds(hash)) { attachments.remove(hash); false } else throw e
            }
            if (copied) kept.setLastModified(now)
        }
        val stamp = stamp(now)
        var target = File(folder, "$PREFIX$stamp$SUFFIX")
        var n = 1
        while (target.exists()) target = File(folder, "$PREFIX$stamp-${n++}$SUFFIX")
        val partial = File(folder, target.name + ".partial")
        val left: LeftOut
        try {
            FileOutputStream(partial).use { out ->
                val buffered = out.buffered(64 * 1024)
                left = store.exportArchive(buffered, attachments, sync = false)
                buffered.flush()
                out.fd.sync()
            }
            // What this copy does not hold is written beside it first, so that it never looks whole.
            if (!left.none) replace(beside(target), (left.papers.map { "pdf" to it } + left.damaged.map { "damaged" to it })
                .joinToString("\n") { (why, id) -> "$why\t$id\t" + store.called(id).replace(Regex("\\s+"), " ") })
            check(partial.renameTo(target)) { "Could not finish the backup" }
            runCatching { folder.durable(); blobs.durable() }
        } finally { partial.delete() }
        // Rotation never removes the copy that was last checked and found whole, nor the one just written: after
        // travelling west it can have an earlier name than copies made hours before it.
        val verified = verified(folder)
        // Nor the last one that holds everything: it can be the only place that still has a note whole which is damaged by now.
        val whole = File(folder, WHOLE)
        if (left.none) replace(whole, target.name)
        else if (!whole.isFile) list(folder, now).firstOrNull { it.name != target.name }?.let { replace(whole, it.name) }
        val last = whole(folder)
        list(folder, now).drop(keep).filter { it.name != verified && it.name != last && it.name != target.name }.forEach { it.delete(); beside(it).delete() }
        return target
    }

    private const val WHOLE = ".whole"
    internal const val LEFT = ".left"
    private fun beside(copy: File) = File(copy.parentFile, copy.name + LEFT)
    /** The last copy written while nothing in the library was damaged. Rotation keeps it, here and in a second place. */
    fun whole(folder: File): String? = File(folder, WHOLE).takeIf { it.isFile }?.readText()?.trim()
    /** What a copy does not hold, as it was called then: documents left out for their PDF, and those of which a damaged change was left out, each by id. */
    class Without(val papers: Map<String, String>, val damaged: Map<String, String>) { val left get() = LeftOut(papers.keys, damaged.keys) }
    fun without(copy: File): Without = without(beside(copy).takeIf { it.isFile }?.readLines().orEmpty())
    internal fun without(written: List<String>): Without {
        val lines = written.map { it.split('\t', limit = 3) }.filter { it.size == 3 }
        fun of(why: String) = lines.filter { it[0] == why }.associate { it[1] to it[2] }
        return Without(of("pdf"), of("damaged"))
    }
    /** The same for the newest copy in this folder. */
    fun left(folder: File): Without = list(folder).firstOrNull()?.let(::without) ?: Without(emptyMap(), emptyMap())
    private fun replace(file: File, text: String) { val partial = File(file.parentFile, file.name + ".partial"); partial.writeText(text); check(partial.renameTo(file)) { "Could not finish the backup" } }
    private const val VERIFIED = ".verified"
    /** The name of the copy that last passed a check in this folder, if it is still there. */
    fun verified(folder: File): String? = File(folder, VERIFIED).takeIf { it.isFile }?.readText()?.trim()?.takeIf { File(folder, it).isFile }
    private fun markVerified(backup: File) {
        replace(File(backup.parentFile, VERIFIED), backup.name)
    }

    /** What a check found in one copy. `differences` compares it with the live library where nothing changed since. */
    data class Report(
        val name: String, val documents: Int, val notes: Int, val drafts: Int, val papers: Int, val trashed: Int,
        val privateDocuments: Int, val strokes: Int, val passages: Int, val citations: Int, val attachments: Int,
        val missingAttachments: Int, val unchanged: Int, val differences: List<String>, val problem: String?, val left: List<String> = emptyList()
    ) {
        val ok get() = problem == null && missingAttachments == 0 && differences.isEmpty() && left.isEmpty()
        /** In plain words, for the person: what the copy holds and whether it can be trusted. */
        private fun n(count: Int, one: String, many: String = one + "s") = "$count ${if (count == 1) one else many}"
        val summary: String get() = problem ?: buildString {
            append("${n(documents, "document")} (${n(notes, "note")}, ${n(drafts, "draft")}, ${n(papers, "paper")}")
            if (trashed > 0) append(", $trashed in Trash")
            append("), ${n(strokes, "stroke")}, ${n(passages, "passage")}, ${n(citations, "citation")}, ${n(attachments, "PDF")}.")
            if (privateDocuments > 0) append(" Includes ${n(privateDocuments, "private document")}: anyone who can open this file can read them.")
            if (missingAttachments > 0) append(" ${n(missingAttachments, "PDF")} it needs ${if (missingAttachments == 1) "is" else "are"} missing beside it; those papers cannot be restored from it.")
            if (differences.isNotEmpty()) append(" ${n(differences.size, "document")} differ from the library although neither changed: ${differences.take(3).joinToString()}.")
            if (left.isNotEmpty()) append(" Something in ${n(left.size, "document")} was missing or damaged when this copy was made, and is not in it: ${left.take(3).joinToString()}. An earlier copy may have it.")
            if (ok) append(" Restored into an empty folder and checked.")
        }
    }

    /**
     * Restores `backup` into the empty folder `scratch`, reads it back and reports what it holds, then deletes
     * the scratch folder. The live library is only read, to compare documents whose latest version is the same
     * in both: their text, stroke ids, passages and PDF bytes must match exactly. A copy that passes becomes
     * the one rotation never removes.
     */
    fun check(backup: File, scratch: File, live: Store? = null): Report {
        require(!scratch.exists() || scratch.list().isNullOrEmpty()) { "Check in an empty folder" }
        val lost = HashSet<String>()
        try {
            Store(scratch).use { copy ->
                val kept = File(backup.parentFile, "blobs"); val placed = hashSetOf<String>()
                for (file in kept.listFiles().orEmpty()) {
                    if (!digestPattern.matches(file.name)) continue
                    val target = copy.blob(file.name)
                    check(target.parentFile.isDirectory || target.parentFile.mkdirs())
                    runCatching { copyVerified(file, target, file.name); placed.add(file.name) }
                }
                backup.inputStream().buffered().use { copy.importBackup(it, placed, lost) }
                check(copy.intact()) { "the restored library is damaged" }
                val all = copy.list(true)
                val differences = ArrayList<String>(); var unchanged = 0
                if (live != null) for (d in all) {
                    if (copy.headId(d.id) == null || copy.headId(d.id) != live.headId(d.id)) continue
                    unchanged++
                    val now = live.getWhole(d.id) ?: continue
                    val same = now.text == d.text && now.strokes.map { it.id } == d.strokes.map { it.id } &&
                        now.excerpts.map { Triple(it.id, it.page, it.quote) } == d.excerpts.map { Triple(it.id, it.page, it.quote) } &&
                        now.pdfHash == d.pdfHash && (d.pdfHash == null || copy.blob(d.pdfHash).contentsHash() == d.pdfHash)
                    if (!same) differences += d.title.ifBlank { d.id }
                }
                val active = all.filter { !it.deleted }
                val report = Report(backup.name, active.size, active.count { it.kind == Kind.NOTE || it.kind == Kind.CANVAS },
                    active.count { it.kind == Kind.DRAFT }, active.count { it.kind == Kind.PDF }, all.count { it.deleted },
                    all.count { it.localOnly || copy.isProtected(it.project) }, all.sumOf { it.strokes.size }, all.sumOf { it.excerpts.size },
                    all.sumOf { Regex("""folio://excerpt/""").findAll(it.text).count() }, all.mapNotNullTo(HashSet()) { it.pdfHash }.size,
                    lost.size, unchanged, differences, null, without(backup).let { it.papers + it.damaged }.values.toList())
                if (report.ok) markVerified(backup)
                return report
            }
        } catch (e: Exception) {
            return Report(backup.name, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, lost.size, 0, emptyList(),
                "This copy cannot be restored: ${e.message ?: e.javaClass.simpleName}. The library was not changed.")
        } finally { scratch.deleteRecursively() }
    }

    /** True when no copy was made in the last `every` milliseconds. One dated later than `now` says nothing about that. */
    fun due(folder: File, every: Long = 24 * 60 * 60 * 1000L, now: Long = System.currentTimeMillis()): Boolean =
        list(folder, now).none { now - it.lastModified() in 0 until every }

    /** What a restore brought back: how many changes, and the title of each document, by id, whose PDF the backup no longer has whole. */
    data class Restored(val records: Int, val left: Map<String, String>, /** Documents of which something was damaged when the copy was made. What there is of them was restored. */ val damaged: Map<String, String> = emptyMap()) { val complete get() = left.isEmpty() && damaged.isEmpty() }

    /** Everything else was restored and is kept in the new folder; [restored] names all that was not. */
    class PartialRestore(val restored: Restored) : IllegalStateException(restored.left.values.let { titles ->
        fun names(titles: Collection<String>) = titles.take(2).joinToString("; ") { it.ifBlank { "Untitled" }.take(30) } + if (titles.size > 2) " and ${titles.size - 2} more." else "."
        listOfNotNull(if (titles.isEmpty()) null else "Restored, but without ${titles.size} ${if (titles.size == 1) "paper whose PDF is" else "papers whose PDFs are"} damaged or missing in this backup: " + names(titles),
            if (restored.damaged.isEmpty()) null else "Restored, but something was already damaged when this backup was made, in: " + names(restored.damaged.values)).joinToString(" ") })

    /** As [restoreWhatIsWhole], for a caller that only counts: a restore that had to leave something out never returns as if it were complete. */
    fun restore(backup: File, into: File): Int = restoreWhatIsWhole(backup, into).also { if (!it.complete) throw PartialRestore(it) }.records

    /** Opens `backup` as a new library in the empty folder `into`. A document whose PDF is damaged or gone is left out and named; the rest is restored. */
    fun restoreWhatIsWhole(backup: File, into: File): Restored {
        require(into.list().isNullOrEmpty()) { "Restore into an empty folder" }
        return Store(into).use { store ->
            val kept = File(backup.parentFile, "blobs")
            val placed = hashSetOf<String>()
            val left = linkedMapOf<String, String>()
            for (file in kept.listFiles().orEmpty()) {
                if (!digestPattern.matches(file.name)) continue
                val target = store.blob(file.name)
                check(target.parentFile.isDirectory || target.parentFile.mkdirs())
                // Only a bad kept file may be passed over. A full disk, for one, must still stop the restore.
                try { copyVerified(file, target, file.name); placed.add(file.name) } catch (e: Exception) { if (file.holds(file.name)) throw e }
            }
            val records = backup.inputStream().buffered().use { store.importBackup(it, placed, HashSet(), left) }
            val without = without(backup)
            for ((id, title) in without.papers) if (store.headId(id) == null) left.putIfAbsent(id, title)
            Restored(records, left, without.damaged)
        }
    }
}
