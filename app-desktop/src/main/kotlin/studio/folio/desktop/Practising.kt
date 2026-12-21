package studio.folio.desktop

import folio.answer.Answer
import folio.research.*
import java.time.LocalDate
import kotlinx.serialization.json.*

/** Practice for the Mac. Questions, answers, hints and slips all follow from the numbers; a record is written only where one was asked for. */
internal class Practising(private val library: Answering.Library, private val answer: (String) -> Answer?) {
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.must(k: String) = s(k)?.takeIf { it.isNotEmpty() } ?: throw Refused("Missing $k", "request")
    private fun exercise(p: JsonObject) = Exercise(Exercise.Skill.entries.firstOrNull { it.name == p.s("skill") } ?: throw Refused("This question is not known here.", "request"), (p["n"] as? JsonArray).orEmpty().map { it.jsonPrimitive.long }, p.s("from").orEmpty()).also { if (it.n.size !in 2..4) throw Refused("This question is not known here.", "request") }
    private fun view(e: Exercise) = buildJsonObject { put("skill", e.skill.name); put("title", e.skill.title); putJsonArray("n") { e.n.forEach { add(it) } }; put("from", e.from); put("ask", e.ask); putJsonArray("hints") { e.hints.forEach { add(it) } }; put("worked", e.worked) }
    fun start(p: JsonObject): JsonObject { val a = answer(p.must("answer")) ?: throw Refused("This answer is not here any more.", "missing"); return buildJsonObject { putJsonArray("tasks") { Exercise.from(a.shown.flatMap { it.now.blocks }, a.title).forEach { add(view(it)) } }; putJsonArray("memory") { a.sources.filter { !it.own && it.passage != null }.take(6).forEach { x -> addJsonObject { put("place", x.place); put("quote", x.text) } } } } }
    fun judge(p: JsonObject): JsonObject { p.s("quote")?.let { q -> return buildJsonObject { putJsonArray("says") { recalled(p.s("typed").orEmpty(), q).forEach { add(it) } } } }; p.s("steps")?.let { t -> return buildJsonObject { putJsonArray("says") { add(firstSlip(t)?.let { "Line ${it.first}: ${it.second}." } ?: if (t.isBlank()) "Write a step first, like 72 − 58 = 14." else "Every step Folio can work out comes out.") } } }
        val j = exercise(p).judge(p.s("typed").orEmpty()); return buildJsonObject { putJsonArray("says") { add(j.says) }; j.right?.let { put("right", it) }; put("slip", j.slip) } }
    fun fresh(p: JsonObject): JsonObject = view(exercise(p).fresh(p.must("seed").toLong()))
    fun record(p: JsonObject): JsonObject { val here = library.doc(p.must("id")); fun shut(id: String) = runCatching { library.doc(id) }.getOrNull()?.let { it.localOnly || it.deleted || library.locked(it.project) } ?: true
        val private = here.localOnly || library.locked(here.project) || p.s("answer")?.let(answer)?.grounds.orEmpty().any(::shut); val old = library.all().record(here.project, private)
        val now = when (p.s("do")) { null -> old; "keep" -> old ?: newRecord(here.project, private).also { library.save(it, null) }
            "add" -> old?.let { d -> d.recording(Attempt(LocalDate.now(), p.must("what"), Help.entries.firstOrNull { it.name == p.s("help") } ?: Help.NONE, p.s("right") == "true", p.s("note").orEmpty())).also { library.save(it, d) } }; "forget" -> { old?.let { library.save(it.copy(deleted = true), it) }; null }; else -> throw Refused("Unknown change", "request") }
        return buildJsonObject { put("project", here.project); now?.let { put("note", it.id) }; putJsonArray("standing") { now?.attempts().orEmpty().standing(LocalDate.now()).forEach { x -> addJsonObject { put("what", x.what); put("says", x.says + (x.due?.let { " Again ${if (it <= LocalDate.now()) "today" else "on $it"}." } ?: "")) } } } } }
}
