package folio.answer

import folio.Doc
import folio.Kind
import folio.Revision
import folio.assistant.Studio
import folio.research.*
import folio.uid
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * What stood in a project before a paper came into the library. What someone wrote down as theirs is told apart from what a draft merely
 * said, and nothing is made a belief because it was quoted. Everything comes from the notes and their history on this device.
 */
fun before(paper: Doc, docs: List<Doc>, came: Long, history: (String) -> List<Revision>, id: String = uid(), at: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Answer {
    val day = Instant.ofEpochMilli(came).atZone(zone).toLocalDate(); val mine = docs.filter { !it.deleted && it.project == paper.project && it.kind != Kind.PDF && (paper.localOnly || !it.localOnly) }; val sources = ArrayList<Source>(); val blocks = ArrayList<Block>()
    fun from(d: Doc, words: String, place: String): String { val a = "E${sources.size + 1}"; sources += Source(a, words, place, d.id, own = true); return a }
    fun of(t: Long) = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
    blocks += Block(Part.TEXT, "“${citeLabel(paper)}” came into this library on $day.")
    val told = mine.mapNotNull { d -> d.prediction()?.takeIf { it.written <= day }?.let { d to it } }; if (told.isNotEmpty()) { blocks += Block(Part.HEADING, "What you wrote down as your own", 2); for ((d, p) in told.sortedBy { it.second.written }) blocks += Block(Part.QUOTE, "${p.words.replace('\n', ' ')} [${from(d, p.words, "${d.title}, ${p.written}")}]") }
    val kept = mine.flatMap { d -> d.kept().mapNotNull { (k, on) -> runCatching { LocalDate.parse(on) }.getOrNull()?.takeIf { it <= day }?.let { Triple(d, k.second, it) } } }; if (kept.isNotEmpty()) { if (told.isEmpty()) blocks += Block(Part.HEADING, "What you wrote down as your own", 2); blocks += Block(Part.LIST, items = kept.take(6).map { (d, words, on) -> Item("On $on you kept “$words” in ${d.title}, though it was questioned. [${from(d, words, "${d.title}, $on")}]") }) }
    // The last version of each draft from before the paper, against the words that stand there now.
    val then = mine.filter { it.kind == Kind.DRAFT && it.prediction() == null && !it.isRecord && it.space() == null }.mapNotNull { d -> history(d.id).filter { it.timestamp < came && !it.doc.deleted }.maxByOrNull { it.timestamp }?.let { d to it } }
    fun said(t: String) = paragraphs(t.lines().filter { !it.startsWith("#") && !it.startsWith(">") }).flatMap(::sentences).map { it.replace(Regex("""\[([^\]]*)]\([^)]*\)"""), "$1").trim() }.filter { s -> s.length > 20 && s.any(Char::isLetter) }
    val changed = then.flatMap { (d, r) -> val now = said(d.text).toSet(); said(r.doc.text).filter { it !in now }.map { Triple(d, r, it) } }; val same = then.flatMap { (d, r) -> val now = said(d.text).toSet(); said(r.doc.text).filter { it in now }.map { Triple(d, r, it) } }
    if (changed.isNotEmpty()) { blocks += Block(Part.HEADING, "What your drafts said then and do not say now", 2); for ((d, r, s) in changed.take(5)) blocks += Block(Part.QUOTE, "$s [${from(d, s, "${d.title}, as it was on ${of(r.timestamp)}")}]") }
    if (same.isNotEmpty()) { blocks += Block(Part.HEADING, "What your drafts said then and still say", 2); for ((d, r, s) in same.take(3)) blocks += Block(Part.QUOTE, "$s [${from(d, s, "${d.title}, since ${of(r.timestamp)} or before")}]") }
    if (told.isEmpty() && kept.isEmpty() && changed.isEmpty() && same.isEmpty()) blocks += Block(Part.TEXT, "Nothing of your own stood in ${paper.project} before that day.")
    blocks += Block(Part.CAUTION, "A draft shows what stood there, which is not always what you believed. What you only quoted is left out. A paper may have been read before it was added here.")
    return Answer(id, "What did I think before this paper?", Depth.GLANCE, paper.id, "", sources, blocks.mapIndexed { i, b -> Section("s${i + 1}", listOf(Version(listOf(b), By.FOLIO, at = at))) }, "On this device", at, from = (told.map { it.first.id } + kept.map { it.first.id } + then.map { it.first.id }).distinct())
}

/**
 * One more column in a table of passages, named by the person. Each cell holds the words of that paper which speak of it, with the place they
 * stand in, or “Not stated”. Nothing is put together or guessed, and the table as it was stays an earlier version. The rest of
 * a table AI wrote is still what AI wrote, so it keeps that mark.
 */
fun Answer.column(section: String, name: String, docs: List<Doc>, at: Long): Answer {
    val s = this[section] ?: return this; val n = s.now.blocks.indexOfFirst { it.part == Part.TABLE }; if (n < 0 || name.isBlank()) return this; val table = s.now.blocks[n]; val words = Studio.words(name).map(::root).distinct().ifEmpty { listOf(root(name.trim().lowercase())) }; val by = docs.withoutHeld().associateBy { it.id }; val more = sources.toMutableList()
    fun speaks(t: String): Boolean { val have = Studio.words(t).map(::root).toSet(); return words.all { it in have } }
    fun cut(t: String) = t.replace(Regex("\\s+"), " ").trim().let { if (it.length <= 160) it else it.take(157).trimEnd() + "…" }
    val cells = table.rows.drop(1).map { r -> val x = Check.cites(r[0]).firstNotNullOfOrNull { c -> sources.firstOrNull { it.alias.equals(c, true) } }; val d = x?.let { by[it.doc] }; val near = x?.let { sentences(it.text.replace('\n', ' ')).firstOrNull(::speaks) }
        if (x == null) "Not stated" else if (near != null) "${cut(near)} [${x.alias}]" else { val far = d?.pageText?.withIndex()?.firstNotNullOfOrNull { (p, t) -> paragraphs(t.lines()).flatMap(::sentences).firstOrNull(::speaks)?.let { p to it } }
            if (far == null) "Not stated" else { val alias = more.firstOrNull { it.doc == d.id && it.page == far.first && it.text == far.second }?.alias ?: "E${(more.mapNotNull { it.alias.drop(1).toIntOrNull() }.maxOrNull() ?: 0) + 1}".also { more += Source(it, far.second, "${citeLabel(d)}, p. ${far.first + 1}", d.id, x.head, page = far.first) }; "${cut(far.second)} [$alias]" } } }
    val next = table.copy(rows = listOf(table.rows[0] + Reader.clean(name).take(40)) + table.rows.drop(1).mapIndexed { i, r -> r + cells[i] }); val blocks = s.now.blocks.toMutableList().also { it[n] = next }
    return copy(sources = more, sections = sections.map { if (it.id == section) it.copy(versions = it.versions + Version(blocks, if (it.now.by == By.MODEL) By.MODEL else By.FOLIO, "With ${Reader.clean(name).take(40)}", at, if (it.now.by == By.MODEL) it.now.route else ""), shown = it.versions.size) else it })
}
