package folio.research

import folio.Doc
import folio.Kind
import folio.uid

/**
 * A board over things that live elsewhere: passages, notes, and findings written on the board itself, with connections that say why they are
 * there. It is a note whose words are the list, so it syncs, is undone and can be read without the board. Moving a card moves nothing else.
 */
data class Space(val title: String, val cards: List<Card>, val lines: List<Line>) {
    /** [link] leads to what it stands for. Without one the card is a finding in the person's own [words]. */
    data class Card(val id: String, val x: Int, val y: Int, val link: String?, val words: String)
    data class Line(val from: String, val to: String, val why: String)
    /** A connection Folio found. It is shown as a suggestion and belongs to the board only once it is accepted. */
    data class Hint(val from: String, val to: String, val why: String)
    /** What a card shows now. The words of a source are read fresh, and what is gone, private or held back says so. */
    class Face(val card: Card, val title: String, val words: String, val state: State, val page: Int? = null)
    enum class State { HERE, GONE, CLOSED, OWN }
    operator fun get(id: String) = cards.firstOrNull { it.id == id }
    private val next get() = "c" + ((cards.maxOfOrNull { it.id.drop(1).toIntOrNull() ?: 0 } ?: 0) + 1)

    /** The same thing is put on a board once. Asked for again, the card that is there is found. */
    fun add(link: String?, words: String, x: Int, y: Int): Pair<Space, String> { if (link != null) cards.firstOrNull { it.link == link }?.let { return this to it.id }; require(cards.size < MOST) { "A board holds $MOST cards. Start another one." }; val id = next; val (a, b) = free(x, y); return copy(cards = cards + Card(id, a, b, link, one(words).ifBlank { "Untitled" })) to id }
    /** The nearest place where nothing is covered. */
    private fun free(x: Int, y: Int): Pair<Int, Int> { for (ring in 0..12) for (dy in -ring..ring) for (dx in -ring..ring) if (maxOf(Math.abs(dx), Math.abs(dy)) == ring) { val a = x + dx * (WIDE + 40); val b = y + dy * (HIGH + 40); if (cards.none { Math.abs(it.x - a) < WIDE + 16 && Math.abs(it.y - b) < HIGH + 16 }) return bound(a) to bound(b) }; return bound(x) to bound(y) }
    fun move(id: String, x: Int, y: Int) = copy(cards = cards.map { if (it.id == id) it.copy(x = bound(x), y = bound(y)) else it })
    fun reword(id: String, words: String) = if (words.isBlank()) this else copy(cards = cards.map { if (it.id == id && it.link == null) it.copy(words = one(words)) else it })
    /** The card and its connections go. What it stood for stays where it is. */
    fun remove(id: String) = copy(cards = cards.filter { it.id != id }, lines = lines.filter { it.from != id && it.to != id })
    fun connect(from: String, to: String, why: String): Space { require(from != to && this[from] != null && this[to] != null) { "Choose two cards." }; require(why.isNotBlank()) { "Say why they belong together." }; return copy(lines = lines.filterNot { it.joins(from, to) } + Line(from, to, one(why))) }
    fun disconnect(from: String, to: String) = copy(lines = lines.filterNot { it.joins(from, to) })
    private fun Line.joins(a: String, b: String) = from == a && to == b || from == b && to == a

    /** As a person reads it, and as it is read back. */
    fun text(): String = buildString { append("# ${title.ifBlank { "Space" }}\n\n## Cards\n\n"); for (c in cards) append("- ${c.id} at ${c.x}, ${c.y}: " + (if (c.link != null) "[${one(c.words).replace('[', '(').replace(']', ')')}](${c.link})" else c.words) + "\n"); append("\n## Connections\n\n"); for (l in lines) append("- ${l.from} → ${l.to}: ${l.why}\n") }

    fun faces(docs: List<Doc>, forPrivate: Boolean): List<Face> { val held = Held(docs); val by = docs.associateBy { it.id }; val passages = docs.filter { !it.deleted }.flatMap { d -> d.excerpts.map { it.id to (d to it) } }.toMap()
        return cards.map { c -> val link = c.link ?: return@map Face(c, "Finding", c.words, State.OWN); val id = link.substringAfterLast('/'); val (d, e) = if ("/excerpt/" in link) passages[id] ?: (null to null) else if ("/stroke/" in link) docs.firstOrNull { x -> !x.deleted && x.strokes.any { it.id == id } } to null else by[id]?.takeIf { !it.deleted } to null
            when { d == null -> Face(c, c.words, "This is not in the library any more. The card stays until you remove it.", State.GONE); d.localOnly && !forPrivate -> Face(c, "A private note", "It stays on its own device and is not shown on a board that syncs.", State.CLOSED); held.holds(d.id) || held.passage(id) -> Face(c, c.words, "Held back until you open it from what you expected.", State.CLOSED)
                e != null -> Face(c, citeLabel(d) + ", p. ${e.label}", e.quote.ifBlank { e.observation() }.ifBlank { "A marked area" }, State.HERE, e.page); "/stroke/" in link -> { val s = d.strokes.first { it.id == id }; Face(c, d.title, d.strokes.filter { it.page == s.page && (s.group != null && it.group == s.group || it.id == id) }.map { it.transcript }.filter { it.isNotBlank() }.distinct().joinToString(" ").ifBlank { "Handwriting on page ${s.page + 1}" }, State.HERE, s.page) }
                else -> Face(c, d.title, (d.space()?.let { "${it.cards.size} cards" } ?: d.text.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: d.strokes.map { it.transcript }.filter { it.isNotBlank() }.distinct().joinToString(" ").ifBlank { d.pageText.firstOrNull().orEmpty() }).replace(Regex("""\[([^\]]*)]\([^)]*\)"""), "$1").trim().take(220), State.HERE) } } }

    /** Connections that can be told from the notes themselves: one cites the other, or both report the same comparison and differ. Similar words are no reason. */
    fun hints(docs: List<Doc>, forPrivate: Boolean): List<Hint> { val open = docs.withoutHeld().filter { !it.deleted && (forPrivate || !it.localOnly) }; val by = open.associateBy { it.id }; val passages = open.flatMap { d -> d.excerpts.map { it.id to (d to it) } }.toMap(); val out = ArrayList<Hint>()
        fun doc(c: Card) = c.link?.takeIf { "/doc/" in it }?.let { by[it.substringAfterLast('/')] }
        fun passage(c: Card) = c.link?.takeIf { "/excerpt/" in it }?.let { passages[it.substringAfterLast('/')] }
        for ((i, a) in cards.withIndex()) for (b in cards.drop(i + 1)) { if (lines.any { it.joins(a.id, b.id) }) continue; val (pa, pb) = passage(a) to passage(b)
            for ((x, y) in listOf(a to b, b to a)) { val d = doc(x) ?: continue; val p = passage(y); if (p != null && "folio://excerpt/${p.second.id}" in d.text + d.strokes.joinToString(" ") { it.link.orEmpty() }) out += Hint(x.id, y.id, "cites this passage") else if (p != null && p.first.id == d.id) out += Hint(y.id, x.id, "is a passage of this paper") }
            val fa = pa?.second?.finding(); val fb = pb?.second?.finding(); if (fa != null && fb != null && fa.key == fb.key && fa.named) { val ga = (fa.ahead().gap as? Outcome.Value); val gb = (fb.ahead().gap as? Outcome.Value); if (ga != null && gb != null) out += Hint(a.id, b.id, (if (ga == gb && fa.window == fb.window) "reports the same difference: " else "compares the same two, with ") + "${ga.title}${fa.window?.let { " (${it.words})" } ?: ""} and ${gb.title}${fb.window?.let { " (${it.words})" } ?: ""}") } }
        return out.distinctBy { setOf(it.from, it.to) }.take(12) }

    /** A question, what was found, and the passages it rests on, put beside each other with the reason they belong together. The finding stands between the two, so no line runs behind a card. Nothing is put there twice. */
    fun gather(question: Pair<String, String>?, passages: List<Pair<String, String>>, finding: String): Space { var s = this; val top = (cards.maxOfOrNull { it.y + HIGH } ?: 0) + if (cards.isEmpty()) 40 else 90; val q = question?.let { (l, w) -> s.add(l, w, 40, top).let { (n, id) -> s = n; id } }; val p = passages.distinctBy { it.first }.mapIndexed { i, (l, w) -> s.add(l, w, 40 + 2 * (WIDE + 90), top + i * (HIGH + 40)).let { (n, id) -> s = n; id } }
        if (finding.isNotBlank()) { val f = s.add(null, finding, 40 + WIDE + 90, top).let { (n, id) -> s = n; id }; if (q != null && q != f) s = s.connect(q, f, "asked here"); for (x in p) if (x != f) s = s.connect(x, f, "cited for this") }; return s }

    /** Cards that stand so close at a small size that they are shown as one heap. */
    fun heaps(cell: Int): List<List<Card>> = cards.groupBy { Math.floorDiv(it.x, cell) to Math.floorDiv(it.y, cell) }.values.toList()

    companion object { const val WIDE = 260; const val HIGH = 150; const val MOST = 400; private fun bound(v: Int) = v.coerceIn(-50_000, 50_000)
    private fun one(t: String) = t.trim().replace(Regex("\\s+"), " ").take(600) }
}

private const val SPACE = "folio-space"
private val card = Regex("""^- (c\d+) at (-?\d{1,6}), ?(-?\d{1,6}): (.+)$""")
private val named = Regex("""^\[(.*)]\((folio://(?:doc|excerpt|stroke)/[^)\s]+)\)$""")
private val line = Regex("""^- (c\d+) (?:→|->) (c\d+): (.+)$""")

fun newSpace(title: String, project: String, private: Boolean): Doc = Doc(id = uid(), title = title, kind = Kind.DRAFT, project = project, localOnly = private, tags = listOf(SPACE), text = Space(title, emptyList(), emptyList()).text())
/**
 * A line that cannot be read is skipped, never guessed. [Doc.unread] tells how many. A card written under a number that is
 * taken, as when a line was copied to make another, is a card of its own under the next free number. Two reasons given for
 * the same connection stand together.
 */
fun Doc.space(): Space? { if (SPACE !in tags) return null; val cards = LinkedHashMap<String, Space.Card>(); val lines = ArrayList<Space.Line>(); val all = text.lines().map { it.trimEnd() }
    var last = all.flatMap { l -> card.matchEntire(l)?.let { listOf(it.groupValues[1]) } ?: line.matchEntire(l)?.let { listOf(it.groupValues[1], it.groupValues[2]) } ?: emptyList() }.maxOfOrNull { it.drop(1).toIntOrNull() ?: 0 } ?: 0
    for (l in all) { card.matchEntire(l)?.let { m -> val (id, x, y, w) = m.destructured; val n = named.matchEntire(w); val own = if (id in cards) "c${++last}" else id; cards[own] = Space.Card(own, x.toInt(), y.toInt(), n?.groupValues?.get(2), n?.groupValues?.get(1) ?: w) } ?: line.matchEntire(l)?.let { m -> lines += Space.Line(m.groupValues[1], m.groupValues[2], m.groupValues[3]) } }
    val joined = lines.filter { it.from in cards && it.to in cards && it.from != it.to }.groupBy { setOf(it.from, it.to) }.values.map { l -> l[0].copy(why = l.map { it.why }.distinct().joinToString("; ")) }
    return Space(all.firstOrNull { it.startsWith("# ") }?.drop(2)?.trim() ?: title, cards.values.toList(), joined) }
fun Doc.unread(): Int = if (SPACE !in tags) 0 else text.lines().count { l -> l.startsWith("- ") && !card.matches(l.trimEnd()) && !line.matches(l.trimEnd()) }
/**
 * The board's cards and connections with the person's other lines left as they are. A connection to a card that is not there
 * is kept in words that say so: read again as it stood, it would tie itself to whatever card gets that number next.
 */
fun Doc.with(s: Space): Doc { val all = text.lines(); val title = all.indexOfFirst { it.startsWith("# ") }
    val there = all.mapNotNull { card.matchEntire(it.trimEnd())?.groupValues?.get(1) }.toSet()
    fun loose(l: String) = line.matchEntire(l.trimEnd())?.destructured?.let { (from, to, why) -> if (from in there && to in there && from != to) null else "- $from → $to (not two cards of this board): $why" } ?: l
    val other = all.filterIndexed { i, _ -> i != title }.map(::loose).filter { l -> l.trim() !in own && !card.matches(l.trimEnd()) && !line.matches(l.trimEnd()) }.joinToString("\n") { it.ifBlank { "" } }.replace(Regex("\n{3,}"), "\n\n").trim('\n')
    return copy(text = s.text() + if (other.isEmpty()) "" else "\n## Also here\n\n$other\n") }
private val own = setOf("## Cards", "## Connections", "## Also here")

/** What a list of notes says about one whose words are kept in a form of their own. Null for every other note. */
fun Doc.gist(): String? = space()?.let { s -> if (s.cards.isEmpty()) "An empty board" else "${s.cards.size} ${if (s.cards.size == 1) "card" else "cards"}: " + s.cards.sortedBy { if (it.link == null) 0 else 1 }.take(3).joinToString(", ") { it.words.take(60) } }
    ?: prediction()?.let { (if (it.opened == null) "Closed until you open it: " else "Opened on ${it.opened}: ") + it.words } ?: if (isRecord) attempts().size.let { if (it == 0) "Nothing written down yet" else "$it ${if (it == 1) "try" else "tries"} written down" } else null
