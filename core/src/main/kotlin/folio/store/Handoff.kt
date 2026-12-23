package folio.store

import folio.Doc
import folio.Store
import folio.correct.Said
import folio.uid
import folio.wellFormed
import java.io.File
import kotlinx.serialization.json.*

/**
 * One note as a file, to an iPad or iPhone and back. The file names the revision it was made from, so what comes back is merged from that revision like
 * any other device's change: different lines join, the same line changed on both sides keeps both versions. A note is never written over.
 */
class Handoff(private val store: Store) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val gotFile = File(store.root, "links/handoffs.json")
    /** For every note, each change that came in a file, by the mark the other device gave it, and the revision that holds exactly what it wrote. */
    private fun got(): Map<String, Map<String, String>> = runCatching { json.parseToJsonElement(gotFile.readText()).jsonObject.mapValues { (_, of) ->
        // At first only the marks were kept: which revision holds them is then not known, but they did arrive.
        if (of is JsonArray) of.associate { it.jsonPrimitive.content to "" } else of.jsonObject.mapValues { it.value.jsonPrimitive.content } } }.getOrDefault(emptyMap())
    private fun note(key: String, mark: String, at: String) { val all = got(); val of = (all[key].orEmpty() - mark + (mark to at)).entries.toList().takeLast(20).associate { it.toPair() }
        gotFile.parentFile?.mkdirs(); val half = File(gotFile.path + ".part"); half.writeText(json.encodeToString(all + (key to of))); if (!half.renameTo(gotFile)) { gotFile.delete(); check(half.renameTo(gotFile)) } }
    fun write(id: String): ByteArray { val d = store.get(id) ?: throw Said("This note is no longer here."); if (d.pdfHash != null) throw Said("A paper stays with its PDF. Export the annotated PDF instead.")
        val o = json.encodeToJsonElement(Doc.serializer(), d).jsonObject
        return JsonObject(o + mapOf("folioBase" to JsonPrimitive(store.headId(id)), "folioGot" to JsonArray(got()[id].orEmpty().keys.map(::JsonPrimitive)), "folioPast" to JsonArray(past(id).map(::JsonPrimitive)))).toString().encodeToByteArray() }
    /** The versions this one came from, nearest first: a device that has this one knows an older file by them, and does not go back to it. */
    private fun past(id: String): List<String> { val seen = LinkedHashSet<String>(); var next = listOfNotNull(store.headId(id))
        while (next.isNotEmpty() && seen.size < 300) { next = next.flatMap(store::parentsOf).filter(seen::add) }; return seen.take(300) }
    /** Never more than a note's worth of a file is read into memory. Counted here: Android has no InputStream.readNBytes before version 13. */
    fun read(input: java.io.InputStream): Doc { val out = java.io.ByteArrayOutputStream(); val part = ByteArray(65_536)
        while (out.size() <= MOST) { val n = input.read(part); if (n < 0) break; out.write(part, 0, n) }
        return read(out.toByteArray()) }
    /** The note as it now stands here, merged, new, or a copy where the file does not say what it was made from. */
    fun read(bytes: ByteArray): Doc {
        if (bytes.size > MOST) throw Said("That file is too large for a note.")
        val o = runCatching { json.parseToJsonElement(bytes.decodeToString()).jsonObject }.getOrElse { throw Said("That file is not a Folio note. Nothing was added.") }
        if ("id" !in o || "kind" !in o) throw Said("That file is not a Folio note. Nothing was added.")
        val sent = runCatching { json.decodeFromJsonElement(Doc.serializer(), o).also { it.wellFormed() } }.getOrElse { throw Said("That file is not a Folio note. Nothing was added.") }
        if (sent.pdfHash != null) throw Said("A paper stays with its PDF. Import the PDF instead.")
        val here = store.get(sent.id); if (here?.pdfHash != null) throw Said("A paper stays with its PDF. Import the PDF instead.")
        val mark = (o["folioEdit"] as? JsonPrimitive)?.contentOrNull?.takeIf(MARK::matches); val before = got()[sent.id].orEmpty()
        // The same file again: it is in the note already, or it became a copy, which is the one to open.
        if (here != null && mark != null && mark in before) return here
        val copies = "copy of ${sent.id}"; if (mark != null) got()[copies]?.get(mark)?.let(store::get)?.takeIf { !it.deleted }?.let { return it }
        // Made from the last change of its own that arrived here, else from the revision it was given. What it wrote since then is what is new.
        val from = (o["folioSent"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.lastOrNull { !before[it].isNullOrEmpty() }?.let(before::get) ?: (o["folioBase"] as? JsonPrimitive)?.contentOrNull
        val base = if (here == null || from == null) null else store.history(sent.id).firstOrNull { it.id == from }
        // A file brings words and ink. It never makes a private note shareable, moves one out of its project, or puts one in or out of Trash.
        val own = base?.doc ?: here; val d = if (own == null) sent.copy(deleted = false) else sent.copy(deleted = own.deleted, localOnly = here!!.localOnly, project = own.project, notebook = own.notebook)
        if (here == null) return store.save(d).also { r -> if (mark != null) note(d.id, mark, r.id) }.doc
        if (base != null) {
            if (mark == null && store.history(d.id).any { it.doc == d }) return here
            // Made private or shareable here since is not a change of the file's: it holds for what the file brings too.
            val nothing = d.copy(localOnly = base.doc.localOnly) == base.doc; if (!nothing) store.save(d, base.doc)
            // The revision with exactly what the file says, before anything written here was joined to it.
            if (mark != null) note(d.id, mark, if (nothing) base.id else store.history(d.id).firstOrNull { it.parents.size == 1 && it.doc.text == d.text && it.doc.strokes == d.strokes && it.doc.title == d.title }?.id ?: base.id)
            return store.get(d.id)!!
        }
        if (here == d || store.history(d.id).any { it.doc == d }) return here
        return store.save(d.copy(id = uid(), deleted = false, title = "${d.title} (copy)")).doc.also { if (mark != null) note(copies, mark, it.id) }
    }
    companion object { private val MARK = Regex("[A-Za-z0-9-]{1,64}"); private const val MOST = 32 * 1024 * 1024
        /** A note, not an archive: the first thing in it is an object. */ fun looksLikeNote(first: ByteArray) = first.decodeToString().trimStart('\uFEFF', ' ', '\n', '\r', '\t').startsWith("{") }
}
