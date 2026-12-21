package studio.folio.desktop

import folio.*
import folio.research.*
import kotlinx.serialization.json.*

/**
 * Research and Explore for the Mac: the exact passages on a question, the note that is made of them, and what a document is tied to. All of it is worked
 * out here from the library, and nothing is sent anywhere.
 */
internal class Places(private val library: Answering.Library, private val find: (Doc, Int, String) -> List<Rect>) {
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.must(k: String) = s(k)?.takeIf { it.isNotBlank() } ?: throw Refused("Missing $k", "request")
    private fun ask(p: JsonObject): Pair<Inquiry, Doc> { val here = library.doc(p.must("id")); return inquire(p.must("question"), library.all().filter { !it.deleted }, here.localOnly || library.locked(here.project), p.s("project")?.takeIf { it.isNotBlank() }) to here }

    fun inquire(p: JsonObject): JsonObject { val (a, _) = ask(p)
        return buildJsonObject {
            put("looked", a.looked); put("unread", a.unread); put("generated", a.generated); putJsonArray("words") { a.words.forEach { add(it) } }
            putJsonArray("found") { a.found.forEach { f -> addJsonObject { put("key", f.key); put("quote", f.quote); put("before", f.before); put("after", f.after); put("place", f.place); put("document", f.doc.id); f.page?.let { put("page", it) }; put("printed", f.printed); put("standpoint", f.standpoint.title)
                putJsonArray("bold") { for (m in Regex("[\\p{L}\\p{M}\\d]+").findAll(f.quote)) if (a.words.any { sameRoot(m.value, it) }) addJsonArray { add(m.range.first); add(m.value.length) } }; putJsonArray("cautions") { f.cautions.forEach { add(it) } }; putJsonArray("also") { f.also.map { it.place }.distinct().take(3).forEach { add(it) } } } } }
            putJsonArray("differs") { contrasts(a.found).take(4).forEach { c -> addJsonObject { put("title", c.tension.title); put("conflict", c.tension == Tension.CONFLICT); put("a", c.a.place); put("b", c.b.place); put("why", c.why) } } }
        } }

    /**
     * Passages can have been kept from several questions. Each question is asked once more, so that only what stands where it was found is written down.
     * What has private words in it, or comes out of a private note, is private itself and never goes into something that syncs.
     */
    fun write(p: JsonObject): JsonObject {
        val here = library.doc(p.must("id")); val wanted = (p["chosen"] as? JsonArray).orEmpty().map { it.jsonObject }; if (wanted.isEmpty()) throw Refused("Keep a passage first.", "request")
        fun secret(d: Doc) = d.localOnly || library.locked(d.project)
        val all = library.all().filter { !it.deleted }; val asked = HashMap<Triple<String, String, Boolean>, Map<String, Found>>()
        val chosen = wanted.map { w -> val q = w.s("question")?.takeIf { it.isNotBlank() } ?: p.must("question"); val where = (w.s("project") ?: p.s("project")).orEmpty()
            fun look(withPrivate: Boolean) = asked.getOrPut(Triple(q, where, withPrivate)) { inquire(q, all, withPrivate, where.takeIf { it.isNotBlank() }).found.associateBy { it.key } }[w.must("key")]
            // First as it was shown. Only a passage that is not there is looked for among private notes too: whether it may be used is decided below, by where the words go.
            val f = look(secret(here)) ?: look(true) ?: throw Refused("A passage changed since it was found. Look again.", "changed")
            Chosen(f, w.s("mine").orEmpty(), if (f.printed) find(f.doc, f.page ?: 0, f.quote) else emptyList()) }
        val into = p.s("into")?.takeIf { it.isNotEmpty() }?.let { library.doc(it) }; val private = secret(here) || chosen.any { secret(it.found.doc) }; val question = p.s("question")?.takeIf { it.isNotBlank() } ?: wanted.first().s("question").orEmpty()
        if (into != null && private && !secret(into)) throw Refused("This has words of a note kept on this Mac, and \u201c${into.title}\u201d syncs. Make a note of its own instead.", "request")
        val (papers, text) = compose(question, chosen, into?.project ?: here.project, private)
        return if (into == null) library.save(papers, inquiryNote(question, text, here.project, private)) else library.save(papers + (into.copy(text = into.text.trimEnd() + "\n\n$text\n") to into), null)
    }

    fun around(p: JsonObject): JsonObject { val d = library.doc(p.must("id")); val r = relations(d, library.all()); val at = r.arranged()
        return buildJsonObject { put("center", r.center); put("more", r.more)
            putJsonArray("docs") { r.docs.forEach { x -> addJsonObject { put("id", x.id); put("title", x.title); put("kind", if (x.space() != null) "Board" else when (x.kind) { Kind.PDF -> "Paper"; Kind.DRAFT -> "Draft"; Kind.CANVAS -> "Canvas"; else -> "Note" }); put("project", x.project); put("local", x.localOnly); val (px, py) = at.getValue(x.id); put("x", px); put("y", py) } } }
            putJsonArray("ties") { r.ties.forEach { t -> addJsonObject { put("from", t.from); put("to", t.to); put("why", t.why.name); put("times", t.times); put("words", t.words) } } } } }
}
