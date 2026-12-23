package folio.resume

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/** Where each note was left on this device. The revision to compare with is set once, and after that only when the person marks the note reviewed. */
class Places(private val file: File) {
    @Serializable private data class At(val rev: String? = null, val page: Int = 0, val offset: Int? = null, val goal: String? = null, val at: Long = 0, val pageId: String? = null, val group: String? = null)
    private val json = Json { ignoreUnknownKeys = true }; private val kind = MapSerializer(String.serializer(), At.serializer())
    private fun all() = if (!file.exists()) emptyMap() else runCatching { json.decodeFromString(kind, file.readText()) }.getOrDefault(emptyMap())
    @Synchronized fun of(id: String) = all()[id]?.let { Checkpoint(id, it.rev, it.page, it.offset, it.goal, it.at, it.pageId, it.group) }
    @Synchronized fun put(c: Checkpoint) { val next = (all() + (c.doc to At(c.revision, c.page, c.offset, c.goal, c.at, c.pageId, c.group))).entries.sortedByDescending { it.value.at }.take(2000).associate { it.toPair() }
        file.parentFile?.mkdirs(); val tmp = File(file.path + ".new"); tmp.writeText(json.encodeToString(kind, next)); if (!tmp.renameTo(file)) { file.delete(); check(tmp.renameTo(file)) } }
    @Synchronized fun forget(id: String) { val next = all() - id; if (file.exists()) file.writeText(json.encodeToString(kind, next)) }
}
