package folio.research

import folio.Doc

/** Why two documents belong together. Each of these is written down somewhere; none of them is a guess. */
enum class Why(val title: String) { LINK("Links to"), INK("Handwriting links to"), CITES("Cites a passage of"), CARD("Has a card for") }

/** [times] says how often, [words] one of the places where it is written, as it is written. */
data class Tie(val from: String, val to: String, val why: Why, val times: Int, val words: String)

/** The documents around one document and everything that ties them together, also among themselves. */
data class Relations(val center: String, val docs: List<Doc>, val ties: List<Tie>, /** Tied to the centre as well, but not shown. */ val more: Int) {
    operator fun get(id: String) = docs.firstOrNull { it.id == id }
    fun of(id: String) = ties.filter { it.from == id || it.to == id }
    /** The ids that lie one step away from [id]. */
    fun near(id: String) = of(id).map { if (it.from == id) it.to else it.from }.distinct()
}

private val address = Regex("folio://(doc|excerpt|stroke)/([\\w.:-]+)")

/** What is written in [all] about [center], at most [room] documents around it. Trash has no part in it. */
fun relations(center: Doc, all: List<Doc>, room: Int = 18): Relations {
    val docs = all.filter { !it.deleted && it.id != center.id } + center; val byId = docs.associateBy { it.id }
    val passage = HashMap<String, String>(); val mark = HashMap<String, String>()
    for (d in docs) { for (e in d.excerpts) passage[e.id] = d.id; for (s in d.strokes) mark[s.id] = d.id }
    fun goal(kind: String, id: String) = when (kind) { "doc" -> id.takeIf { it in byId }; "excerpt" -> passage[id]; else -> mark[id] }
    val found = LinkedHashMap<Triple<String, String, Why>, Pair<Int, String>>()
    fun tie(from: String, to: String?, why: Why, words: String) { if (to == null || to == from) return; val k = Triple(from, to, why); val was = found[k]; found[k] = if (was == null) 1 to words else was.first + 1 to was.second }
    for (d in docs) {
        val board = d.space() != null
        for (line in d.text.lineSequence()) if ("folio://" in line) for (m in address.findAll(line)) tie(d.id, goal(m.groupValues[1], m.groupValues[2]), if (board) Why.CARD else if (m.groupValues[1] == "excerpt") Why.CITES else Why.LINK, readable(line))
        for (s in d.strokes) s.link?.let { l -> address.find(l)?.let { m -> tie(d.id, goal(m.groupValues[1], m.groupValues[2]), Why.INK, "") } }
    }
    // The closest first: what is tied more often. What was worked on last comes first in [all] and stays so.
    val weight = HashMap<String, Int>(); for ((k, v) in found) { if (k.first == center.id) weight.merge(k.second, v.first, Int::plus); if (k.second == center.id) weight.merge(k.first, v.first, Int::plus) }
    val place = docs.withIndex().associate { (i, d) -> d.id to i }; val near = weight.keys.sortedWith(compareByDescending<String> { weight[it] }.thenBy { place[it] }); val shown = near.take(room).toSet() + center.id
    return Relations(center.id, listOf(center) + near.take(room).mapNotNull { byId[it] }, found.filterKeys { it.first in shown && it.second in shown }.map { (k, v) -> Tie(k.first, k.second, k.third, v.first, v.second) }, near.size - (shown.size - 1))
}
private val link = Regex("""\[([^\[\]]*)]\(folio://[^)]*\)"""); private val signs = Regex("""^\s*(?:[-*>#]+|\d+[.)])\s*|\*\*|`""")
private fun readable(line: String) = line.replace(link, "$1").replace(signs, "").replace(Regex("folio://\\S+"), "").replace(Regex("\\s+"), " ").trim().let { if (it.length <= 160) it else it.take(157).trimEnd() + "…" }

/** Where the documents stand when nobody has moved them: the centre in the middle, the rest around it with the closest ties first and neighbours beside each other. In units of the page. */
fun Relations.arranged(wide: Double = 250.0, high: Double = 190.0): Map<String, Pair<Double, Double>> {
    val rest = docs.drop(1).map { it.id }; val out = LinkedHashMap<String, Pair<Double, Double>>(); out[center] = 0.0 to 0.0; var at = 0; var ring = 1
    while (at < rest.size) {
        val count = minOf(rest.size - at, 6 * ring); val part = rest.subList(at, at + count).toMutableList(); val order = ArrayList<String>()
        while (part.isNotEmpty()) { val last = order.lastOrNull(); val next = (if (last == null) null else part.firstOrNull { it in near(last) }) ?: part.first(); order += next; part -= next }
        order.forEachIndexed { i, id -> val a = -Math.PI / 2 + 2 * Math.PI * (i + if (ring % 2 == 0) .5 else 0.0) / count; out[id] = Math.cos(a) * wide * ring * 1.15 to Math.sin(a) * high * ring }
        at += count; ring++
    }
    return out
}
