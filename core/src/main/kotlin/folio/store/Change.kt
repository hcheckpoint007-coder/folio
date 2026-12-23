package folio

import java.security.MessageDigest
import java.util.Collections
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val MAX_RECORD = 32 * 1024 * 1024
internal const val MAX_DEPTH = 63
internal val wire = Json { encodeDefaults = true }
internal val digestPattern = Regex("[0-9a-f]{64}")
private val idPattern = Regex("[A-Za-z0-9._-]{1,160}")

internal fun ByteArray.hexDigest(): String = buildString(size * 2) {
    val digits = "0123456789abcdef"
    for (b in this@hexDigest) {
        append(digits[(b.toInt() and 255) ushr 4])
        append(digits[b.toInt() and 15])
    }
}

internal fun ByteArray.checksum(): String = MessageDigest.getInstance("SHA-256").digest(this).hexDigest()

// JSON decodes lists into mutable collections. Do not expose a mutable parent
// through get(), save() or history(): the next delta is relative to that object.
private fun <T> List<T>.readOnly(): List<T> = Collections.unmodifiableList(this)

private fun Doc.readOnly(): Doc = copy(
    tags = tags.readOnly(), pageText = pageText.readOnly(), bookmarks = bookmarks.readOnly(),
    frames = frames.readOnly(), pageIds = pageIds.readOnly(),
    excerpts = excerpts.map { it.copy(rects = it.rects.readOnly()) }.readOnly(),
    strokes = strokes.map { stroke ->
        stroke.copy(samples = stroke.samples.readOnly(), outlines = stroke.outlines.map { it.readOnly() }.readOnly())
    }.readOnly()
)

@Serializable
internal enum class Edit { CREATE, WRITE, SNAPSHOT, TRASH, RESTORE, MERGE, RESOLVE }

// A checkpoint is a complete Doc. Between checkpoints keep only changed strokes and
// omit unchanged text. Reconstruct using the first parent, never the local visible head.
// reuseIds is omitted unless set, so a revision of a notebook without page names keeps the exact
// bytes an older release would have written.
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class Change(
    val version: Int,
    val parents: List<String>,
    val creator: String,
    val stamp: Long,
    val edit: Edit,
    val data: Doc,
    val removed: List<String>?,
    val ordering: List<String>?,
    val reuseText: Boolean,
    val reusePages: Boolean,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val reuseIds: Boolean = false
) {
    fun encode(): ByteArray = wire.encodeToString(serializer(), this).encodeToByteArray(throwOnInvalidSequence = true)
        .also { require(it.size <= MAX_RECORD) { "Revision exceeds 32 MiB" } }

    fun expand(id: String, parent: Doc?): Revision {
        val doc = if (removed == null) {
            require(ordering == null && !reuseText && !reusePages && !reuseIds)
            data
        } else {
            require(parent != null && parent.id == data.id)
            require(!reuseText || data.text.isEmpty())
            require(!reusePages || data.pageText.isEmpty())
            require(!reuseIds || data.pageIds.isEmpty())
            data.copy(
                strokes = expandStrokes(parent.strokes, removed),
                text = if (reuseText) parent.text else data.text,
                pageText = if (reusePages) parent.pageText else data.pageText,
                pageIds = if (reuseIds) parent.pageIds else data.pageIds
            )
        }
        return Revision(id, doc, parents.readOnly(), creator, stamp)
    }

    private fun expandStrokes(previous: List<Stroke>, deletions: List<String>): List<Stroke> {
        if (ordering == null && deletions.isEmpty()) {
            if (data.strokes.isEmpty()) return previous
            // A pen-up usually appends a single stroke. An existing ID denotes
            // an edit in place, which must still use the general merge below.
            val addition = data.strokes.singleOrNull()
            if (addition != null && previous.none { it.id == addition.id }) {
                return (previous + addition).readOnly()
            }
        }
        val strokes = previous.associateByTo(linkedMapOf(), Stroke::id)
        deletions.forEach { require(strokes.remove(it) != null) }
        data.strokes.forEach { strokes[it.id] = it }
        if (ordering == null) return strokes.values.toList().readOnly()
        require(ordering.size == strokes.size)
        return ordering.map { strokes.remove(it) ?: error("Invalid stroke order") }.readOnly()
    }

    companion object {
        fun decode(payload: ByteArray, id: String, incoming: Boolean = false): Change {
            require(payload.checksum() == id) { "Revision checksum mismatch" }
            val json = payload.decodeToString(throwOnInvalidSequence = true)
            val c = wire.decodeFromString(serializer(), json)
            if (incoming) {
                // Doc, Stroke and Excerpt have generated ID defaults. Reject any payload
                // that would decode differently after a restart on another device.
                require(c == wire.decodeFromString(serializer(), json)) { "Missing stable ID" }
                require(c.version == 1 && idPattern.matches(c.creator) && c.stamp >= 0)
                require(c.parents.size <= 1024 && c.parents.all(digestPattern::matches))
                require(c.parents.distinct().size == c.parents.size)
                require(c.data.strokes.distinctBy(Stroke::id).size == c.data.strokes.size)
            }
            return c.copy(data = c.data.readOnly())
        }

        fun create(rev: Revision, edit: Edit, base: Doc?): Change {
            val doc = rev.doc
            val full = Change(1, rev.parents, rev.device, rev.timestamp, edit, doc, null, null, false, false)
            if (base == null) return full
            val reuseText = doc.text == base.text
            val reusePages = doc.pageText == base.pageText
            val reuseIds = doc.pageIds.isNotEmpty() && doc.pageIds == base.pageIds
            fun delta(changed: List<Stroke>, removed: List<String>, ordering: List<String>?) = full.copy(
                data = doc.copy(
                    text = if (reuseText) "" else doc.text,
                    pageText = if (reusePages) emptyList() else doc.pageText,
                    pageIds = if (reuseIds) emptyList() else doc.pageIds,
                    strokes = changed
                ),
                removed = removed,
                ordering = ordering,
                reuseText = reuseText,
                reusePages = reusePages,
                reuseIds = reuseIds
            )
            // Input already passed Doc.validate(), including ID uniqueness.
            // Preserve the exact wire form without allocating maps for every pen-up.
            if (doc.strokes.size >= base.strokes.size &&
                doc.strokes.subList(0, base.strokes.size) == base.strokes) {
                return delta(doc.strokes.drop(base.strokes.size), emptyList(), null)
            }
            val old = base.strokes.associateBy(Stroke::id)
            val current = doc.strokes.map(Stroke::id)
            val removed = (old.keys - current.toSet()).toList()
            val changed = doc.strokes.filter { it != old[it.id] }
            val expected = (old.keys - removed.toSet()) + changed.map(Stroke::id)
            return delta(changed, removed, current.takeUnless { expected.toList() == it })
        }
    }
}

/** The rules every saved note meets, for one that comes from a file. */
fun Doc.wellFormed() = validate()
internal fun Doc.validate() {
    require(idPattern.matches(id) && id != "." && id != "..") { "Invalid document ID" }
    require(pages in 1..100_000)
    require(pageIds.isEmpty() || pageIds.size == pages && pageIds.toSet().size == pages && pageIds.all(idPattern::matches)) {
        "Page identities do not match the pages"
    }
    require(pdfHash == null || digestPattern.matches(pdfHash))
    require(strokes.size <= 200_000)
    if (strokes.isNotEmpty()) {
        val seen = HashSet<String>(strokes.size * 4 / 3 + 1)
        val matcher = idPattern.toPattern().matcher("")
        for (s in strokes) {
            require(seen.add(s.id) && matcher.reset(s.id).matches() && s.page in 0 until pages)
            require(s.width > 0f && s.scale > 0f && s.width.isFinite() && s.scale.isFinite())
        }
    }
    require(excerpts.mapTo(hashSetOf(), Excerpt::id).size == excerpts.size)
    for (e in excerpts) {
        require(idPattern.matches(e.id) && idPattern.matches(e.sourceId) && e.page >= 0)
        require(e.hash.isEmpty() || digestPattern.matches(e.hash))
        require(e.rects.all {
            it.left in 0f..it.right && it.right <= 1f && it.top in 0f..it.bottom && it.bottom <= 1f
        }) { "Excerpt is outside the displayed crop" }
    }
}
