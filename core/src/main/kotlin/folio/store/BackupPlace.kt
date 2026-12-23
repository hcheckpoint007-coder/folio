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
    val pdfs = File(local, "blobs").listFiles().orEmpty().filter { it.isFile && digestPattern.matches(it.name) && there[it.name] != it.length() }
        // One that was cut short here must not take the place of a whole one there.
        .filter { f -> f.contentsHash() == f.name }.sortedBy { it.name }
    // What a copy does not hold is written beside it. A place that gets such a copy also gets the last one that holds everything.
    fun with(copy: File) = listOf(File(local, copy.name + Backups.LEFT), copy).filter { it.isFile }
    val whole = if (File(local, newest.name + Backups.LEFT).isFile) Backups.whole(local)?.let { File(local, it) }?.takeIf { it.isFile && it != newest } else null
    return pdfs.map { "blobs" to it } + (listOfNotNull(whole).flatMap(::with) + with(newest)).filter { copies[it.name] != it.length() }.map { "" to it }
}

private fun rotation(place: BackupPlace, newest: String, keep: Int, stays: Set<String?>): List<String> =
    (place.list("").keys.filter(copyName::matches) + newest).distinct().sortedWith(Backups.byAge.reversed()).drop(keep).filter { it != newest && it !in stays }

/** What [Backups.mirror] would do now, or null when there is no copy to send yet. Nothing is written. */
fun Backups.plan(local: File, place: BackupPlace, keep: Int = 7): MirrorPlan? {
    val newest = list(local).firstOrNull() ?: return null
    val files = missing(local, place, newest)
    return MirrorPlan(newest.name, files.size, files.sumOf { it.second.length() }, rotation(place, newest.name, keep, setOf(verified(local), whole(local))), keep)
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
    val removed = rotation(place, newest.name, keep, setOf(verified(local), whole(local)))
    removed.forEach { place.delete("", it); if (it + Backups.LEFT in place.list("")) place.delete("", it + Backups.LEFT) }
    return MirrorResult(newest.name, files.size, files.sumOf { it.second.length() }, removed)
}

/** The copies in this place, newest first. */
fun Backups.copies(place: BackupPlace): List<String> = place.list("").keys.filter(copyName::matches).sortedDescending()

/**
 * What [bringBack] did. `documents` were added, joined with what is here, or mended; `pdfs` were brought because they were gone or damaged here.
 * `left` are papers whose PDF the copy has not whole either; `damaged` are notes here that this copy could not mend. Both by id, with their names.
 */
class BroughtBack(val records: Int, val documents: Int, val pdfs: Int, val left: Map<String, String>, val damaged: Map<String, String>) {
    val complete get() = left.isEmpty() && damaged.isEmpty()
    val summary: String get() = buildList {
        fun names(all: Collection<String>) = all.take(3).joinToString("; ") { it.ifBlank { "Untitled" }.take(40) } + if (all.size > 3) " and ${all.size - 3} more." else "."
        add(when {
            documents == 0 && pdfs == 0 -> if (complete) "Everything in this backup is already here." else "Nothing else in this backup was missing here."
            documents == 0 -> "$pdfs ${if (pdfs == 1) "PDF was" else "PDFs were"} brought back."
            else -> "$documents ${if (documents == 1) "document was" else "documents were"} brought back or completed." + if (pdfs > 0) " $pdfs ${if (pdfs == 1) "PDF" else "PDFs"} came with ${if (documents == 1) "it" else "them"}." else ""
        } + " Nothing you wrote since was replaced.")
        if (left.isNotEmpty()) add("Not brought back, because the PDF could not be read whole from this backup either: " + names(left.values))
        if (damaged.isNotEmpty()) add("Still damaged here: " + names(damaged.values) + " An earlier backup may have it.")
    }.joinToString("\n\n")
}

/** Reading from a backup's place failed, as opposed to writing here. */
private class NotRead(cause: IOException) : IOException(cause) {
    companion object {
        private inline fun <T> tell(read: () -> T): T = try { read() } catch (e: IOException) { throw NotRead(e) }
        fun on(open: () -> InputStream): InputStream = object : java.io.FilterInputStream(tell(open)) {
            override fun read(): Int = tell { super.read() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = tell { super.read(b, off, len) }
        }
    }
}

/**
 * Brings the copy `name` in `place` into the library that is open. It adds what is missing, mends what is damaged and joins the rest,
 * as an import does. Nothing newer is replaced. Each PDF is read through before it counts. When the copy itself cannot be read, no note has changed.
 */
fun Backups.bringBack(store: Store, place: BackupPlace, name: String): BroughtBack {
    require(copyName.matches(name)) { "That is not a backup of Folio" }
    val beside = without(if (name + LEFT in place.list("")) place.read("", name + LEFT).bufferedReader().use { it.readLines() } else emptyList())
    val there = place.list("blobs").keys; val before = store.newest(); val broken = store.unreadable().toSet()
    var pdfs = 0; val left = linkedMapOf<String, String>()
    val records = place.read("", name).buffered().use { input ->
        store.importBackup(input, emptySet(), HashSet(), left) { hash ->
            // One PDF that cannot be read from this place holds back only its own papers. What goes wrong here, such as a full disk, still stops all of it.
            (hash in there && try { NotRead.on { place.read("blobs", hash) }.use { store.bringBlob(it, hash) } } catch (_: NotRead) { false }).also { if (it) pdfs++ }
        }
    }
    for ((id, title) in beside.papers) if (store.headId(id) == null) left.putIfAbsent(id, title)
    val now = store.newest(); val still = store.unreadable()
    return BroughtBack(records, now.count { (id, head) -> before[id] != head || id in broken && id !in still }, pdfs, left, still.associateWith(store::called))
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
