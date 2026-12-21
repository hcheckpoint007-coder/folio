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

    private fun copyVerified(from: File, to: File, hash: String) {
        if (to.isFile && to.length() == from.length()) return
        val partial = File(to.parentFile, to.name + ".partial")
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(from.inputStream(), digest).use { input ->
            FileOutputStream(partial).use { out -> input.copyTo(out, 64 * 1024); out.fd.sync() }
        }
        check(digest.digest().hexDigest() == hash) { "An attachment does not match its record" }
        check(partial.renameTo(to)) { "Could not keep an attachment" }
    }

    fun list(folder: File): List<File> = folder.listFiles().orEmpty()
        .filter { it.isFile && it.name.startsWith(PREFIX) && it.name.endsWith(SUFFIX) }.sortedWith(compareByDescending(byAge) { it.name })

    /** Orders copies by age. A second copy within one second is "…-1", which plain name order would put before the first. */
    internal val byAge: Comparator<String> = compareBy<String>({ it.removePrefix(PREFIX).removeSuffix(SUFFIX).split('-').take(2).joinToString("-") },
        { it.removePrefix(PREFIX).removeSuffix(SUFFIX).split('-').getOrNull(2)?.toIntOrNull() ?: 0 }, { it })

    /** Writes a new copy and removes all but the newest `keep`. The copy exists under its name only once complete. */
    fun write(store: Store, folder: File, keep: Int = 7, now: Long = System.currentTimeMillis()): File {
        require(keep >= 1)
        val blobs = File(folder, "blobs")
        check(blobs.isDirectory || blobs.mkdirs()) { "Cannot create the backup folder" }
        // A PDF whose file has gone missing is left out (with the document that needs it), not fatal: see Store.missingFiles.
        val attachments = store.manifest(false).blobs.filterTo(LinkedHashSet()) { store.blob(it).isFile }
        for (hash in attachments) copyVerified(store.blob(hash), File(blobs, hash), hash)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        var target = File(folder, "$PREFIX$stamp$SUFFIX")
        var n = 1
        while (target.exists()) target = File(folder, "$PREFIX$stamp-${n++}$SUFFIX")
        val partial = File(folder, target.name + ".partial")
        try {
            FileOutputStream(partial).use { out ->
                val buffered = out.buffered(64 * 1024)
                store.exportArchive(buffered, attachments, sync = false)
                buffered.flush()
                out.fd.sync()
            }
            check(partial.renameTo(target)) { "Could not finish the backup" }
            runCatching { folder.durable(); blobs.durable() }
        } finally { partial.delete() }
        // Rotation never removes the copy that was last checked and found whole.
        val verified = verified(folder)
        list(folder).drop(keep).filter { it.name != verified }.forEach { it.delete() }
        return target
    }

    private const val VERIFIED = ".verified"
    /** The name of the copy that last passed a check in this folder, if it is still there. */
    fun verified(folder: File): String? = File(folder, VERIFIED).takeIf { it.isFile }?.readText()?.trim()?.takeIf { File(folder, it).isFile }
    private fun markVerified(backup: File) {
        val marker = File(backup.parentFile, VERIFIED); val partial = File(backup.parentFile, "$VERIFIED.partial")
        partial.writeText(backup.name); check(partial.renameTo(marker)) { "Could not record the check" }
    }

    /** What a check found in one copy. `differences` compares it with the live library where nothing changed since. */
    data class Report(
        val name: String, val documents: Int, val notes: Int, val drafts: Int, val papers: Int, val trashed: Int,
        val privateDocuments: Int, val strokes: Int, val passages: Int, val citations: Int, val attachments: Int,
        val missingAttachments: Int, val unchanged: Int, val differences: List<String>, val problem: String?
    ) {
        val ok get() = problem == null && missingAttachments == 0 && differences.isEmpty()
        /** In plain words, for the person: what the copy holds and whether it can be trusted. */
        private fun n(count: Int, one: String, many: String = one + "s") = "$count ${if (count == 1) one else many}"
        val summary: String get() = problem ?: buildString {
            append("${n(documents, "document")} (${n(notes, "note")}, ${n(drafts, "draft")}, ${n(papers, "paper")}")
            if (trashed > 0) append(", $trashed in Trash")
            append("), ${n(strokes, "stroke")}, ${n(passages, "passage")}, ${n(citations, "citation")}, ${n(attachments, "PDF")}.")
            if (privateDocuments > 0) append(" Includes ${n(privateDocuments, "private document")}: anyone who can open this file can read them.")
            if (missingAttachments > 0) append(" ${n(missingAttachments, "PDF")} it needs ${if (missingAttachments == 1) "is" else "are"} missing beside it; those papers cannot be restored from it.")
            if (differences.isNotEmpty()) append(" ${n(differences.size, "document")} differ from the library although neither changed: ${differences.take(3).joinToString()}.")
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
                    val now = live.get(d.id) ?: continue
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
                    lost.size, unchanged, differences, null)
                if (report.ok) markVerified(backup)
                return report
            }
        } catch (e: Exception) {
            return Report(backup.name, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, lost.size, 0, emptyList(),
                "This copy cannot be restored: ${e.message ?: e.javaClass.simpleName}. The library was not changed.")
        } finally { scratch.deleteRecursively() }
    }

    /** True when the newest copy is older than `every` milliseconds, or there is none. */
    fun due(folder: File, every: Long = 24 * 60 * 60 * 1000L, now: Long = System.currentTimeMillis()): Boolean =
        list(folder).firstOrNull()?.let { now - it.lastModified() >= every } ?: true

    /** Opens `backup` as a new library in the empty folder `into` and returns how many changes it held. */
    fun restore(backup: File, into: File): Int {
        require(into.list().isNullOrEmpty()) { "Restore into an empty folder" }
        return Store(into).use { store ->
            val kept = File(backup.parentFile, "blobs")
            val placed = hashSetOf<String>()
            for (file in kept.listFiles().orEmpty()) {
                if (!digestPattern.matches(file.name)) continue
                placed.add(file.name)
                val target = store.blob(file.name)
                check(target.parentFile.isDirectory || target.parentFile.mkdirs())
                copyVerified(file, target, file.name)
            }
            backup.inputStream().buffered().use { store.importBackup(it, placed) }
        }
    }
}
