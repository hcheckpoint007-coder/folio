package studio.folio.desktop

import folio.*
import folio.answer.Answer
import folio.answer.Check
import folio.research.*
import kotlinx.serialization.json.*

/** The board for the Mac. It gets the words on screen and gives back new words; the editor puts them in, so that Undo takes a move back like a typed word. */
internal class Boards(private val library: Answering.Library, private val answer: (String) -> Answer?) {
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.must(k: String) = s(k)?.takeIf { it.isNotEmpty() } ?: throw Refused("Missing $k", "request")
    private fun JsonObject.i(k: String) = must(k).toDouble().toInt()
    private fun here(p: JsonObject): Doc = library.doc(p.must("id")).let { it.copy(text = p.s("text") ?: it.text) }
    fun look(p: JsonObject): JsonObject = view(here(p))
    fun change(p: JsonObject): JsonObject { val d = here(p); val s = d.space() ?: throw Refused("This note is not a board.", "request"); val c = p.s("card").orEmpty()
        // A board that syncs would carry the title along.
        p.s("link")?.takeIf { it.isNotEmpty() && !d.localOnly }?.let { l -> val id = l.substringAfterLast('/'); if (library.all().any { x -> (x.localOnly || library.locked(x.project)) && (x.id == id || x.excerpts.any { it.id == id } || x.strokes.any { it.id == id }) }) throw Refused("That note stays on this Mac, so it can’t go on a board that syncs.", "private") }
        val next = try { when (p.must("do")) { "add" -> s.add(p.s("link")?.takeIf { it.isNotEmpty() }, p.s("words").orEmpty(), p.i("x"), p.i("y")).first; "move" -> s.move(c, p.i("x"), p.i("y")); "reword" -> s.reword(c, p.must("words")); "remove" -> s.remove(c); "connect" -> s.connect(c, p.must("to"), p.s("words").orEmpty()); "disconnect" -> s.disconnect(c, p.must("to")); else -> throw Refused("Unknown change", "request") } } catch (e: IllegalArgumentException) { throw Refused(e.message!!, "request") }
        return view(if (next == s) d else d.with(next)) }
    /** A new board, or one that is there, with a finding and where it came from. */
    fun gather(p: JsonObject): JsonObject { val from = library.doc(p.must("id")); val docs = library.all(); val names = holdable(docs, true, from.project).toMap(); val old = p.s("board")?.let { library.doc(it) }
        // From an answer, everything it was made of decides where it may go, and only the passages its chosen sections name go along.
        val a = p.s("answer")?.let { answer(it) ?: throw Refused("This answer is not here any more.", "missing") }; val ids = (p["sections"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }; val parts = a?.shown.orEmpty().filter { it.id in ids }
        val named = parts.flatMap { Check.cites(it.words) }.distinct().mapNotNull { c -> a!!.sources.firstOrNull { it.alias.equals(c, true) && !it.own && it.doc.isNotEmpty() } }.map { if (it.passage != null) "folio://excerpt/${it.passage}" else "folio://doc/${it.doc}" }
        val links = (p["passages"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content } + named; val finding = p.s("finding") ?: a?.let { x -> x.plain(ids).replace('\n', ' ').trim().let { t -> if (t.length <= 400) t else t.take(397).trimEnd() + "…" } }
        fun shut(id: String) = runCatching { library.doc(id) }.getOrNull()?.let { it.localOnly || it.deleted || library.locked(it.project) } ?: true
        val private = from.localOnly || library.locked(from.project) || p.s("private") == "true" || a?.grounds.orEmpty().any(::shut); if (old != null && private && !old.localOnly) throw Refused("This was made from a note kept on this Mac, so it can’t go on a board that syncs. Make a new board for it.", "private")
        val base = old ?: newSpace(p.s("title")?.trim().orEmpty().ifEmpty { "Board: ${from.project}" }, from.project, private); val space = base.space() ?: throw Refused("This note is not a board.", "request")
        val next = space.gather(if (links.isEmpty() && finding == null) null else "folio://doc/${from.id}" to from.title, links.map { it to (names[it] ?: "Passage") }, finding.orEmpty()); val made = base.with(next); return if (old != null && made == old) library.save(old, old) else library.save(made, old) }
    fun list(p: JsonObject): JsonObject { val d = library.doc(p.must("id")); return buildJsonObject { putJsonArray("items") { library.all().filter { !it.deleted && it.space() != null && it.id != d.id }.sortedByDescending { it.project == d.project }.take(40).forEach { b -> addJsonObject { put("link", b.id); put("name", b.title) } } } } }
    private fun view(d: Doc): JsonObject = buildJsonObject { val s = d.space(); put("none", s == null); put("text", d.text); if (s != null) { val docs = library.all(); val faces = s.faces(docs, d.localOnly); put("unread", d.unread())
        putJsonArray("cards") { for (f in faces) addJsonObject { put("id", f.card.id); put("x", f.card.x); put("y", f.card.y); put("title", f.title); put("words", f.words); put("state", f.state.name); put("link", f.card.link); put("name", f.card.words) } }
        putJsonArray("lines") { for (l in s.lines) addJsonObject { put("from", l.from); put("to", l.to); put("why", l.why) } }; putJsonArray("hints") { for (h in s.hints(docs, d.localOnly)) addJsonObject { put("from", h.from); put("to", h.to); put("why", h.why) } } } }
}
