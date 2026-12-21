package folio.answer

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * Passages a person does not want to see again for a project, until they bring them back. The source itself is not touched.
 * Kept on this device beside the answers.
 */
class LeftOut(private val file: File) {
    @Serializable data class One(val key: String, val project: String, val place: String, val words: String, val at: Long)
    private val json = Json { ignoreUnknownKeys = true }
    @Synchronized fun all(project: String? = null): List<One> = runCatching { if (file.isFile) json.decodeFromString<List<One>>(file.readText()) else emptyList() }.getOrDefault(emptyList()).filter { project == null || it.project == project }
    fun keys(project: String) = all(project).map { it.key }.toSet()
    private fun write(l: List<One>) { file.parentFile?.mkdirs(); val half = File(file.path + ".part"); half.writeText(json.encodeToString(l.takeLast(1000))); Files.move(half.toPath(), file.toPath(), REPLACE_EXISTING) }
    @Synchronized fun add(project: String, s: Source, at: Long) { if (s.doc.isNotEmpty() && s.key !in keys(project)) write(all() + One(s.key, project, s.place, s.text.take(160), at)) }
    @Synchronized fun back(project: String, key: String) = write(all().filterNot { it.project == project && it.key == key })
    companion object { fun key(doc: String, page: Int?, words: String) = "$doc|${page ?: -1}|" + words.replace(Regex("\\s+"), " ").trim().lowercase().hashCode().toUInt().toString(36) }
}
