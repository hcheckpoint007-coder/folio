package folio.work

/**
 * Organize, Make this look professional and Turn this into a presentation, without a model. Each works on a copy and can prove it lost nothing: every page
 * appears once in an index, every word of the original appears in the professional copy, and every slide line comes from the note.
 */
object Shapes {
    data class Entry(val page: Int, val heading: String?, val duplicateOf: Int? = null, /** Links written on the page, kept with it. */ val links: List<String> = emptyList())
    data class Section(val title: String, val pages: List<Entry>)

    private fun heading(t: String) = t.lines().map { it.trim() }.firstOrNull { it.startsWith("#") || Regex("(?i)^(chapter|unit|part|section)\\b").containsMatchIn(it) }?.trimStart('#', ' ')

    /** A linked index of the pages: grouped under the headings written on them, untitled pages kept visible, exact duplicates flagged and never removed. */
    fun organize(pages: List<String>): List<Section> {
        val seen = HashMap<String, Int>(); val out = ArrayList<Section>(); var current: MutableList<Entry>? = null; var title = "Before the first heading"
        pages.forEachIndexed { i, t ->
            val norm = t.trim().replace(Regex("\\s+"), " ")
            val dup = if (norm.isEmpty()) null else seen[norm]; if (norm.isNotEmpty() && dup == null) seen[norm] = i
            val h = heading(t)
            if (h != null) { current?.let { out += Section(title, it) }; title = h; current = ArrayList() }
            if (current == null) current = ArrayList()
            current!! += Entry(i, h, dup, Regex("folio://doc/[\\w-]+(?:#[\\w-]+)?").findAll(t).map { it.value }.distinct().toList())
        }
        current?.let { out += Section(title, it) }
        return out
    }
    fun pagesIn(index: List<Section>) = index.flatMap { s -> s.pages.map { it.page } }

    /**
     * One clean layout: one blank line between blocks, headings marked once, list items with one marker, no trailing spaces, at most one empty line.
     * Hierarchy is made visible: a short line standing alone above text becomes a heading (the first one the title). Figures and links stay as written.
     */
    fun professional(text: String): String {
        val src = text.lines()
        fun titleLike(k: Int): Boolean { val t = src[k].trim()
            if (t.isEmpty() || t.startsWith("#") || t.startsWith("!") || t.startsWith("[") || Regex("^([-*•·]|\\d+[.)])").containsMatchIn(t)) return false
            if (t.split(Regex("\\s+")).size > 6 || Regex("[.,;:!?)]$").containsMatchIn(t) || t.contains("://")) return false
            val before = (k == 0 || src[k - 1].isBlank()); val after = src.drop(k + 1).firstOrNull { it.isNotBlank() }
            return before && after != null && !titleLike0(after) }
        var titled = src.any { it.trim().startsWith("# ") }
        val out = ArrayList<String>()
        var code = false
        for ((k, raw) in src.withIndex()) {
            // Code is kept exactly: its spaces mean something.
            if (raw.trim().startsWith("```")) { code = !code; out += raw.trimEnd(); continue }
            if (code) { out += raw; continue }
            val l = raw.trimEnd().let { if (it.trim().startsWith("![")) it else it.replace(Regex("[ \\t]{2,}"), " ") }
            val t = l.trim()
            val line = when {
                t.isEmpty() -> ""
                t.startsWith("![") -> t
                heading.containsMatchIn(t) -> "#".repeat(minOf(3, t.takeWhile { it == '#' }.length)) + " " + t.replace(heading, "")
                rule.matches(t) -> t
                bullet.containsMatchIn(t) -> "- " + t.replace(bullet, "")
                numbered.containsMatchIn(t) -> t.replace(numbered, "$1. ")
                titleLike(k) -> (if (!titled) "# " else "## ").also { titled = true } + t
                else -> t
            }
            if (line.isEmpty() && (out.isEmpty() || out.last().isEmpty())) continue
            if (line.startsWith("#") && out.isNotEmpty() && out.last().isNotEmpty()) out += ""
            out += line
            if (line.startsWith("#") && src.getOrNull(k + 1)?.isNotBlank() == true) out += ""
        }
        return out.joinToString("\n").trimEnd() + "\n"
    }
    private fun titleLike0(t: String) = t.trim().split(Regex("\\s+")).size <= 6 && !Regex("[.,;:!?)]$").containsMatchIn(t.trim())
    /** Every word of the original is still there, in the same order. */
    fun keepsEveryWord(before: String, after: String): Boolean {
        fun w(s: String) = s.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        // A number is more than its digits: 3.5 is not 3. 5, and -5 is not - 5.
        fun n(s: String) = Regex("(?<![\\p{L}\\p{N}.,])[-−]?\\d+(?:[.,:/]\\d+)*").findAll(s).map { it.value }.toList()
        return w(before) == w(after) && n(before) == n(after)
    }
    /** What starts a list item, a numbered one or a heading, and not a number below zero, a decimal, bold words or a tag. “#Results” alone is a heading, “#todo” a tag. */
    private val bullet = Regex("^(?:[-*]\\s+|[•·]\\s*|-(?=\\p{L}{2}))")
    private val numbered = Regex("^(\\d{1,3})[.)](?:\\s+|(?=\\p{L}{2}))")
    private val heading = Regex("^(?:#{1,6}\\s+|#{2,6}(?=[^#\\s])|#(?=\\p{L}\\S*\\s|\\p{Lu}\\p{Ll}+$))")
    private val rule = Regex("^(?:-{3,}|\\*{3,}|_{3,})$")

    /** A slide: its own id, its words, where they came from, and any words moved to the notes so the slide stays readable. */
    data class Slide(val title: String, val points: List<String>, val notes: String = "", val source: String = "", val id: String = folio.uid())
    const val LONGEST = 120
    /** One slide per heading, its lines as points (up to [density]); a long section continues on the next slide and a long line keeps its rest in the notes. Nothing is written that the note does not say. */
    fun deck(text: String, density: Int = 5, source: String = ""): List<Slide> {
        val out = ArrayList<Slide>(); var title: String? = null; val points = ArrayList<String>(); val notes = ArrayList<String>()
        fun close() { val t = title ?: return
            if (points.isEmpty()) out += Slide(t, emptyList(), notes.joinToString("\n"), source)
            else points.chunked(density).forEachIndexed { i, c -> out += Slide(if (i == 0) t else "$t (continued)", c, if (i == 0) notes.joinToString("\n") else "", source) }
            points.clear(); notes.clear() }
        for (raw in text.lines()) { val l = raw.trim(); if (l.isEmpty() || rule.matches(l)) continue
            if (heading.containsMatchIn(l)) { close(); title = l.replace(heading, "") } else { if (title == null) title = "Overview"
                val p = l.replace(bullet, "").replace(Regex("^\\[[ xX]\\]\\s*"), "")
                if (p.length <= LONGEST) points += p else { val cut = p.lastIndexOf(' ', LONGEST - 1).takeIf { it > 40 } ?: LONGEST; points += p.substring(0, cut).trimEnd() + " …"; notes += "…" + p.substring(cut).trimStart() } } }
        close()
        return out
    }
    fun writeDeck(slides: List<Slide>) = slides.joinToString("\n\n---\n\n") { s -> "# ${s.title}\n" + s.points.joinToString("\n") { "- $it" } +
        (if (s.notes.isNotBlank()) "\n\nNotes: ${s.notes.replace("\n", " / ")}" else "") + (if (s.source.isNotBlank()) "\nSource: ${s.source}" else "") } + "\n"
    /** The one line of a page with nothing to show. Decks kept by early versions have it without the mark of a title. */
    const val EMPTY = "(nothing on this page to show)"
    /** A saved deck read back into slides, in its order, with its notes and sources. */
    fun readDeck(text: String): List<Slide> = text.split(Regex("\\n\\s*---\\s*\\n")).mapNotNull { b ->
        val lines = b.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val title = lines.firstOrNull { it == "#" || it.startsWith("# ") || it == EMPTY }?.removePrefix("#")?.trim() ?: return@mapNotNull null
        Slide(title, lines.filter { it.startsWith("- ") }.map { it.removePrefix("- ") }, lines.firstOrNull { it.startsWith("Notes: ") }?.removePrefix("Notes: ")?.replace(" / ", "\n") ?: "",
            lines.firstOrNull { it.startsWith("Source: ") }?.removePrefix("Source: ") ?: "") }
    /** A deck Folio wrote, and nothing else in the note: only then may the slides be written over it. Any other words would be lost. */
    fun isDeck(text: String): Boolean { fun plain(s: String) = s.lines().joinToString("") { if (it.trim() == EMPTY) "# $EMPTY" else it }.filterNot { it.isWhitespace() }
        return text.contains("\n---\n") && readDeck(text).let { it.isNotEmpty() && plain(writeDeck(it)) == plain(text) } }
    /** Moves slide [i] one place up or down; false at either end. */
    fun moved(slides: List<Slide>, i: Int, up: Boolean): List<Slide>? { val j = if (up) i - 1 else i + 1; if (i !in slides.indices || j !in slides.indices) return null
        return slides.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t } }
}
