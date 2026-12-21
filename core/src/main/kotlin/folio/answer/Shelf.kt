package folio.answer

import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

/**
 * Answers kept on this device, so that opening one again asks nobody and costs nothing. They are not part of the library:
 * they are never synced, exported or backed up, and the person can clear them. The oldest go first when there are many.
 */
class Shelf(private val dir: File, private val most: Int = 300, private val bytes: Long = 24L shl 20) {
    private val json = Json { ignoreUnknownKeys = true }
    private fun file(id: String): File { require(Regex("[A-Za-z0-9-]{8,64}").matches(id)); return File(dir, "$id.answer") }
    private fun files() = dir.listFiles { f -> f.name.endsWith(".answer") }.orEmpty()

    @Synchronized fun save(a: Answer) {
        dir.mkdirs(); val to = file(a.id); val half = File(dir, to.name + ".part")
        half.writeText(json.encodeToString(Answer.serializer(), a))
        try { Files.move(half.toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING) } catch (_: AtomicMoveNotSupportedException) { Files.move(half.toPath(), to.toPath(), REPLACE_EXISTING) }
        var room = bytes; var n = 0
        for (f in files().sortedByDescending { it.lastModified() }) { room -= f.length(); if (++n > most || room < 0 && f != to) f.delete() }
    }
    /** An answer that cannot be read is left out and not repaired by guessing. */
    @Synchronized fun get(id: String): Answer? = file(id).takeIf { it.isFile }?.let(::read)
    private fun read(f: File): Answer? = runCatching { json.decodeFromString(Answer.serializer(), f.readText()) }.getOrNull()?.takeIf { it.v == 1 }
    @Synchronized fun all(): List<Answer> = files().sortedByDescending { it.lastModified() }.mapNotNull(::read)
    /** What was asked from [doc], the newest first. */
    fun of(doc: String) = all().filter { it.doc == doc }
    /** The whole answer to the very same request, if there is one. */
    fun same(key: String): Answer? = if (key.isEmpty()) null else all().firstOrNull { it.key == key && it.finish == Finish.WHOLE }
    @Synchronized fun forget(id: String) { file(id).delete() }
    @Synchronized fun clear() { files().forEach { it.delete() }; dir.listFiles { f -> f.name.endsWith(".part") }.orEmpty().forEach { it.delete() } }
    /** A document that is gone takes its answers with it, also those that quoted it. */
    fun without(doc: String) = all().filter { it.doc == doc || it.sources.any { s -> s.doc == doc } }.forEach { forget(it.id) }
    /** Answers whose documents are gone for good go with them. [there] says whether a document still exists. */
    fun prune(there: (String) -> Boolean) = all().filter { a -> a.grounds.any { !there(it) } }.forEach { forget(it.id) }
    val count get() = files().size

    companion object {
        /** Bump when what is asked of a model changes, so an old answer is not taken for a new one. */
        const val PROMPT = 1
        /** The same question, words, sources, model and settings give the same key. Anything else gives another. */
        fun key(vararg parts: String): String = MessageDigest.getInstance("SHA-256").run { for (p in parts.toList() + PROMPT.toString()) { val b = p.toByteArray(); update("${b.size}:".toByteArray()); update(b) }; digest() }.joinToString("") { "%02x".format(it) }
        fun question(q: String) = q.trim().trimEnd('?', '.', ' ').replace(Regex("\\s+"), " ").lowercase()
    }
}
