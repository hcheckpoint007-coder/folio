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
        .filter { it.isFile && it.name.startsWith(PREFIX) && it.name.endsWith(SUFFIX) }.sortedByDescending { it.name }

    /** Writes a new copy and removes all but the newest `keep`. The copy exists under its name only once complete. */
    fun write(store: Store, folder: File, keep: Int = 7, now: Long = System.currentTimeMillis()): File {
        require(keep >= 1)
        val blobs = File(folder, "blobs")
        check(blobs.isDirectory || blobs.mkdirs()) { "Cannot create the backup folder" }
        val attachments = store.manifest(false).blobs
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
        list(folder).drop(keep).forEach { it.delete() }
        return target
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
