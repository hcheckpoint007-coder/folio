package folio

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * A folder the person chose for a second set of copies: an ordinary folder on a Mac, a document tree on
 * Android. `dir` is "" for the copies and "blobs" for their PDFs. Folio only ever uses a subfolder of its own.
 */
interface BackupPlace {
    /** The files in `dir` and their sizes; empty when the folder does not exist yet. */
    fun list(dir: String): Map<String, Long>
    fun read(dir: String, name: String): InputStream
    /** Writes the whole of `source` under `name`, replacing a file of that name. */
    fun put(dir: String, name: String, source: File)
    /** False when this kind of folder cannot rename; nothing has changed then. */
    fun rename(dir: String, from: String, to: String): Boolean
    fun delete(dir: String, name: String)
}

/** A folder reached through the file system. */
class FolderPlace(private val root: File) : BackupPlace {
    private fun at(dir: String) = if (dir.isEmpty()) root else File(root, dir)
    override fun list(dir: String) = at(dir).listFiles().orEmpty().filter { it.isFile }.associate { it.name to it.length() }
    override fun read(dir: String, name: String): InputStream = File(at(dir), name).inputStream()
    override fun put(dir: String, name: String, source: File) {
        val folder = at(dir)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The folder cannot be written to")
        FileOutputStream(File(folder, name)).use { out -> source.inputStream().use { it.copyTo(out, 64 * 1024) }; out.fd.sync() }
    }
    override fun rename(dir: String, from: String, to: String) = File(at(dir), from).renameTo(File(at(dir), to))
    override fun delete(dir: String, name: String) { File(at(dir), name).delete() }
}

/** What the next copy into a chosen folder would do, shown before it is turned on. */
data class MirrorPlan(val copy: String, val files: Int, val bytes: Long, val removes: List<String>, val keeps: Int)
data class MirrorResult(val copy: String, val files: Int, val bytes: Long, val removed: List<String>)

private val copyName = Regex("""folio-\d{8}-\d{6}(-\d+)?\.folio""")

/** The PDFs and the newest copy that `place` does not hold at their full size yet. PDFs come first: a copy is only useful with them. */
private fun missing(local: File, place: BackupPlace, newest: File): List<Pair<String, File>> {
    val there = place.list("blobs"); val copies = place.list("")
    val pdfs = File(local, "blobs").listFiles().orEmpty().filter { it.isFile && digestPattern.matches(it.name) && there[it.name] != it.length() }.sortedBy { it.name }
    return pdfs.map { "blobs" to it } + listOf(newest).filter { copies[it.name] != it.length() }.map { "" to it }
}

private fun rotation(place: BackupPlace, newest: String, keep: Int, verified: String?): List<String> =
    (place.list("").keys.filter(copyName::matches) + newest).distinct().sortedWith(Backups.byAge.reversed()).drop(keep).filter { it != newest && it != verified }

/** What [Backups.mirror] would do now, or null when there is no copy to send yet. Nothing is written. */
fun Backups.plan(local: File, place: BackupPlace, keep: Int = 7): MirrorPlan? {
    val newest = list(local).firstOrNull() ?: return null
    val files = missing(local, place, newest)
    return MirrorPlan(newest.name, files.size, files.sumOf { it.second.length() }, rotation(place, newest.name, keep, verified(local)), keep)
}

/**
 * Copies the newest backup and the PDFs it needs into a folder the person chose. Every file is written under
 * a temporary name, read back and compared with its original before it counts. Only when the whole copy is
 * there are the oldest ones removed, and only files this function could have made: a failure at any point
 * leaves every earlier copy as it was.
 */
fun Backups.mirror(local: File, place: BackupPlace, keep: Int = 7): MirrorResult {
    require(keep >= 1)
    val newest = list(local).firstOrNull() ?: throw IOException("There is no backup to copy yet")
    val files = missing(local, place, newest)
    for ((dir, file) in files) deliver(place, dir, file)
    val removed = rotation(place, newest.name, keep, verified(local))
    removed.forEach { place.delete("", it) }
    return MirrorResult(newest.name, files.size, files.sumOf { it.second.length() }, removed)
}

private fun deliver(place: BackupPlace, dir: String, file: File) {
    val partial = file.name + ".partial"
    val expected = file.inputStream().use(::digest)
    fun whole(name: String) = runCatching { place.read(dir, name).use(::digest) == expected }.getOrDefault(false)
    try {
        place.put(dir, partial, file)
        if (!whole(partial)) throw IOException("${file.name} did not arrive whole")
        if (!place.rename(dir, partial, file.name)) {
            // Some folders cannot rename. Write the real name and check that instead.
            try { place.put(dir, file.name, file); if (!whole(file.name)) throw IOException("${file.name} did not arrive whole") }
            catch (e: Exception) { runCatching { place.delete(dir, file.name) }; throw e }
        }
    } finally { runCatching { if (partial in place.list(dir)) place.delete(dir, partial) } }
}

private fun digest(input: InputStream): String {
    val md = MessageDigest.getInstance("SHA-256"); val buffer = ByteArray(64 * 1024)
    while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
    return md.digest().hexDigest()
}
