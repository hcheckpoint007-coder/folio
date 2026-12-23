package folio.answer

import folio.compute.Refused

/**
 * Reads a model's plain Markdown into blocks. It is read again as more arrives, so it has to be quick and must never fail:
 * whatever does not fit a richer form stays readable text. Sizes are bounded, HTML is text, and no address is followed.
 */
object Reader {
    const val MOST_TEXT = 64_000; const val MOST_BLOCKS = 160; const val MOST_ROWS = 60; const val MOST_COLUMNS = 8
    const val MOST_SERIES = 6; const val MOST_POINTS = 60; const val MOST_NODES = 24; const val MOST_ARROWS = 40
    class Reading(val blocks: List<Block>, /** More was written than is shown. */ val full: Boolean)

    private val head = Regex("""^(#{1,6})\s+(.+?)(?:\s+#+)?\s*$""")
    private val fence = Regex("""^\s*(```+(?=[^`]*$)|~~~+)\s*([A-Za-z]*).*$""")
    /** The code of a fence that opens and closes on one line, or null. */
    private fun oneLine(t: String): String? {
        val mark = t.takeWhile { it == '`' }; if (mark.length < 3 || t.length <= 2 * mark.length || !t.endsWith(mark)) return null
        return t.substring(mark.length, t.length - mark.length).takeIf { mark !in it && !it.endsWith('`') }?.trim()?.ifEmpty { null }
    }
    private val bullet = Regex("""^(\s*)([-*•+]|\d{1,3}[.)])\s+(.+)$""")
    private val ruler = Regex("""^\s*\|?\s*:?-+:?\s*(?:\|\s*:?-+:?\s*)*\|?\s*$""")
    private val named = Regex("""^\**(Caution|Uncertain|Not settled|Limitation|Limits|Example|Worked example|Question|Check yourself|Calc|Calculation|Detail|More detail)\**\s*[:：]\**\s*(.*)$""", RegexOption.IGNORE_CASE)
    private const val TAGS = "a|abbr|audio|b|blockquote|body|br|button|caption|center|code|col|colgroup|dd|del|details|div|dl|dt|em|embed|fieldset|figcaption|figure|font|footer|form|frame|h[1-6]|head|header|hr|html|i|iframe|img|input|ins|kbd|label|legend|li|link|main|mark|meta|nav|object|ol|option|p|param|pre|q|s|samp|script|section|select|small|source|span|strike|strong|style|sub|summary|sup|svg|table|tbody|td|template|textarea|tfoot|th|thead|title|tr|track|tt|u|ul|var|video|wbr"
    // Code and formulas are left as they are; pictures become their words, links lose their address, and only real HTML tags go, so n<m and k>2 stays.
    private val unwanted = Regex("""(`+)(?:.+?)\1|\$\$.+?\$\$|(?<![\\$\w])\$(?![\s$])[^$\n]{1,300}?(?<![\s\\])\$(?![\w$])|\\\(.+?\\\)|!\[([^\]]*)]\([^)]*\)|(?<!!)\[([^\]]+)]\([^)\s]+(?:\s+"[^"]*")?\)|</?(?:$TAGS)(?:\s+[\w:-]+\s*=\s*(?:"[^"]*"|'[^']*'|[^\s"'>]+))*\s*/?>""", RegexOption.IGNORE_CASE)

    private val number = Regex("""[-−+]?\d+(?:[.,]\d{3})*(?:\.\d+)?(?:[eE][-+]?\d{1,2})?""")
    fun figure(t: String): Double? = t.trim().removeSuffix("%").trim().replace('−', '-').replace(Regex(",(?=\\d{3})"), "").toDoubleOrNull()?.takeIf { it.isFinite() }
    /** [own] is a person's text: every word and link of it stays. */
    fun read(source: String, own: Boolean = false): Reading {
        val text = (if (own) source else source.take(MOST_TEXT)).replace("\r\n", "\n").replace('\u0000', ' ')
        val blocks = Lines(own).blocks(text.lines()); if (own) return Reading(blocks, false); return Reading(blocks.take(MOST_BLOCKS), source.length > MOST_TEXT || blocks.size > MOST_BLOCKS)
    }
    /** Tags that end a line where they are shown. The words on their two sides stay two words. */
    private val apart = Regex("""</?(?:br|p|div|li|ul|ol|tr|td|th|h[1-6]|hr|dt|dd|section|blockquote)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private const val APART = "\u0002"
    private val between = Regex("(?<![ \\t\\n])[ \\t\\n]*\u0002[ \\t\\n\u0002]*")
    /** Words only: tags and pictures go, and a link keeps its words and loses its address. */
    fun clean(t: String): String = unwanted.replace(t) { m -> if (apart.matches(m.value)) APART else if (m.value[0] == '`' || m.value[0] == '$' || m.value.startsWith("\\(")) m.value else if (m.groupValues[2].isNotEmpty() || m.value[0] == '!') m.groupValues[2] else m.groupValues[3] }.let { w ->
        if (APART !in w) w else between.replace(w) { m -> val next = w.getOrNull(m.range.last + 1); val ends = next != null && next in ".,;:!?)" && w.getOrNull(m.range.last + 2)?.isDigit() != true
            if ('\n' in m.value) "\n" else if (ends) "" else " " }
    }.trim()

    private class Lines(private val own: Boolean) {
    private fun clean(t: String) = if (own) t.trim() else Reader.clean(t)
    private fun most(n: Int) = if (own) Int.MAX_VALUE else n
    fun blocks(lines: List<String>): List<Block> {
        val out = ArrayList<Block>(); var i = 0; val para = ArrayList<String>()
        fun close() { if (para.isNotEmpty()) { val t = clean(para.joinToString("\n") { it.trim() }); if (t.isNotEmpty()) out += Block(Part.TEXT, t); para.clear() } }
        while (i < lines.size && out.size <= most(MOST_BLOCKS)) {
            val l = lines[i]; val t = l.trim(); val f = fence.find(l)
            when {
                t.isEmpty() -> { close(); i++ }
                f != null -> { close(); val end = (i + 1 until lines.size).firstOrNull { lines[it].trim().startsWith(f.groupValues[1]) } ?: lines.size
                    out += fenced(f.groupValues[2].lowercase(), lines.subList(i + 1, end)); i = end + 1 }
                oneLine(t) != null -> { close(); out += Block(Part.CODE, oneLine(t)!!); i++ }
                t.startsWith("$$") || t.startsWith("\\[") -> { close(); val shut = if (t[0] == '$') "$$" else "\\]"; val one = t.drop(2)
                    if (shut in one) { out += Block(Part.EQUATION, one.substringBefore(shut).trim()); one.substringAfter(shut).trim().trimStart('.', ',').takeIf { it.isNotEmpty() }?.let { para += it }; i++ }
                    else { val end = (i + 1 until lines.size).firstOrNull { shut in lines[it] } ?: lines.size
                        out += Block(Part.EQUATION, (listOf(one) + lines.subList(i + 1, end) + listOfNotNull(lines.getOrNull(end)?.substringBefore(shut))).joinToString(" ") { it.trim() }.trim()); i = end + 1
                        lines.getOrNull(end)?.substringAfter(shut)?.trim()?.trimStart('.', ',')?.trim()?.takeIf { it.isNotEmpty() }?.let { para += it } } }
                head.matches(t) -> { close(); val m = head.find(t)!!; val w = clean(m.groupValues[2]).trim('*', ' '); if (w.isNotEmpty()) out += Block(Part.HEADING, w, minOf(3, m.groupValues[1].length)); i++ }
                Regex("""^([-*_])(?:\s*\1){2,}$""").matches(t) -> { close(); i++ }
                t.startsWith(">") -> { close(); val from = i; while (i < lines.size && lines[i].trim().startsWith(">")) i++
                    val q = lines.subList(from, i).map { it.trim().removePrefix(">").trim() }; val mark = Regex("""^\[!(\w+)]\s*""").find(q[0])
                    val w = clean((if (mark == null) q else listOf(q[0].removeRange(mark.range)) + q.drop(1)).joinToString("\n").trim())
                    val kind = mark?.groupValues?.get(1)?.lowercase()
                    // A tip or a note is neither somebody's words nor a doubt.
                    if (w.isNotEmpty()) out += when (kind) { null -> Block(Part.QUOTE, w); "caution" -> Block(Part.CAUTION, w); "warning", "danger", "error", "failure", "bug", "important", "attention" -> Block(Part.CAUTION, w, items = listOf(Item(kind.replaceFirstChar { it.uppercase() }))); else -> Block(Part.TEXT, "**${kind.replaceFirstChar { it.uppercase() }}.** $w") } }
                '|' in t && i + 1 < lines.size && '|' in lines[i + 1] && ruler.matches(lines[i + 1]) -> { close(); val from = i; i += 2; while (i < lines.size && '|' in lines[i] && lines[i].isNotBlank()) i++
                    out += table(listOf(lines[from]) + lines.subList(from + 2, i)) }
                bullet.matches(l) -> { close(); val from = i; i++
                    while (i < lines.size && (bullet.matches(lines[i]) || lines[i].isNotBlank() && lines[i].startsWith("  ") && fence.find(lines[i]) == null || lines[i].isBlank() && i + 1 < lines.size && bullet.matches(lines[i + 1]))) i++
                    out += list(lines.subList(from, i)) }
                named.matches(t) && para.isEmpty() -> { val m = named.find(t)!!; val word = m.groupValues[1].lowercase(); val rest = m.groupValues[2].trim()
                    val end = (i + 1 until lines.size).firstOrNull { lines[it].isBlank() || head.matches(lines[it].trim()) || fence.find(lines[it]) != null } ?: lines.size
                    val body = clean((listOf(rest) + lines.subList(i + 1, end).map { it.trim() }).joinToString("\n").trim())
                    if (body.isNotEmpty()) out += when {
                        word.startsWith("calc") -> Block(Part.CALCULATION, body.trim('*', '`', ' '))
                        word == "question" || word == "check yourself" -> Block(Part.QUESTION, body)
                        "example" in word -> Block(Part.EXAMPLE, body); "detail" in word -> Block(Part.DETAIL, body)
                        word.startsWith("limit") -> Block(Part.CAUTION, body, items = listOf(Item("Limits")))
                        else -> Block(Part.CAUTION, body)
                    }
                    i = end }
                else -> { para += l; i++ }
            }
        }
        close(); return out
    }

    private fun list(lines: List<String>): Block {
        val out = ArrayList<Item>(); val open = ArrayList<Int>(); var number = 0
        for (l in lines) {
            val m = bullet.find(l)
            if (m == null) { if (l.isNotBlank() && out.isNotEmpty()) out[out.lastIndex] = out.last().let { it.copy(text = (it.text + " " + clean(l)).trim()) }; continue }
            val indent = m.groupValues[1].replace("\t", "    ").length
            while (open.isNotEmpty() && open.last() > indent) open.removeAt(open.lastIndex)
            if (open.isEmpty() || open.last() < indent) open += indent
            if (out.isEmpty() && m.groupValues[2][0].isDigit()) number = m.groupValues[2].dropLast(1).toInt().coerceAtLeast(1)
            val w = clean(m.groupValues[3]); if (w.isNotEmpty()) out += Item(w, minOf(2, open.size - 1)); if (w.isEmpty()) continue
        }
        return Block(Part.LIST, level = number, items = out.take(most(MOST_ROWS)), more = maxOf(0, out.size - most(MOST_ROWS)))
    }
    private fun cells(l: String): List<String> {
        val t = l.trim().removePrefix("|").removeSuffix("|"); val out = ArrayList<String>(); val b = StringBuilder(); var code = false; var i = 0
        while (i < t.length) { val c = t[i]; when { c == '\\' && i + 1 < t.length && t[i + 1] == '|' -> { b.append('|'); i++ }; c == '`' -> { code = !code; b.append(c) }; c == '|' && !code -> { out += clean(b.toString()); b.clear() }; else -> b.append(c) }; i++ }
        out += clean(b.toString()); return out
    }
    private fun table(lines: List<String>): Block {
        val rows = lines.take(if (own) lines.size else MOST_ROWS + 1).map(::cells); val more = lines.size - rows.size
        // A row can have more cells than there are heads. They are kept under an empty one.
        val wide = maxOf(rows[0].size, rows.maxOf { r -> r.indexOfLast { it.isNotEmpty() } + 1 })
        // A table wider than a page can show is read as lines, each with its heads, and nothing is dropped.
        if (wide > MOST_COLUMNS) return Block(Part.LIST, items = rows.drop(1).map { r -> Item(r.mapIndexed { k, v -> rows[0].getOrElse(k) { "" }.let { h -> if (h.isEmpty()) v else "$h: $v" } }.joinToString("; ")) }, more = more)
        return Block(Part.TABLE, rows = rows.map { r -> List(wide) { r.getOrElse(it) { "" } } }, more = more)
    }

    private fun fenced(kind: String, lines: List<String>): Block = when (kind) {
        "math", "latex", "tex" -> Block(Part.EQUATION, lines.joinToString(" ") { it.trim() }.trim().removeSurrounding("$$"))
        "chart" -> chart(lines) ?: Block(Part.CODE, lines.joinToString("\n"))
        "diagram", "mermaid" -> diagram(lines) ?: Block(Part.CODE, lines.joinToString("\n"))
        in Live.KINDS -> runCatching { Live.read(kind, lines).block() }.getOrElse { Block(Part.CODE, lines.joinToString("\n").trimEnd(), items = listOf(Item(kind))) }
        else -> Block(Part.CODE, lines.joinToString("\n").trimEnd(), items = if (kind.isEmpty()) emptyList() else listOf(Item(kind)))
    }

    /** "bar" or "line", a title, names along the axis and one line for each series. Data only: no expressions, no scripts. */
    private fun chart(lines: List<String>): Block? {
        var kind = 0; var title = ""; var x = ""; var y = ""; var along: List<String> = emptyList(); val series = ArrayList<List<String>>()
        for (l in lines.filter { it.isNotBlank() }) {
            val k = l.substringBefore(':', "").trim(); val v = l.substringAfter(':', "").trim(); if (k.isEmpty()) return null
            when (k.lowercase()) {
                "type" -> kind = if (v.lowercase().startsWith("line")) 1 else if (v.lowercase().startsWith("bar")) 0 else return null
                "title" -> title = clean(v); "x", "x axis" -> x = clean(v); "y", "y axis", "unit" -> y = clean(v)
                "labels", "names", "categories" -> along = v.split(',').map(::clean)
                else -> { val n = v.split(Regex(",\\s+|;\\s*|,(?!\\d{3}\\b)")).map { it.trim() }; if (n.isEmpty() || n.any { figure(it) == null }) return null; series += listOf(clean(k)) + n }
            }
        }
        if (series.isEmpty() || series.size > MOST_SERIES) return null
        val n = series[0].size - 1; if (n !in 1..MOST_POINTS || series.any { it.size - 1 != n } || along.isNotEmpty() && along.size != n) return null
        // Two of the same name would be drawn as one.
        fun apart(l: List<String>): List<String> { val seen = HashMap<String, Int>(); return l.map { v -> val k = (seen[v] ?: 0) + 1; seen[v] = k; if (k == 1) v else "$v ($k)" } }
        val heads = apart(series.map { it[0] })
        return Block(Part.CHART, title, kind, listOf(Item(x), Item(y)), listOf(listOf("") + apart(along.ifEmpty { List(n) { (it + 1).toString() } })) + series.mapIndexed { i, s -> listOf(heads[i]) + s.drop(1) })
    }
    private val arrow = Regex("""^\s*(.+?)\s*(?:-->|->|→|=>)\s*(?:\|([^|]*)\|\s*)?(.+?)\s*;?\s*$"""); private val node = Regex("""^([\w]+)\s*[\[({]+"?(.+?)"?[])}]+$""")
    /** The first arrow outside a box and outside quotation marks: from, its label, to. The one in `B[x -> y]` belongs to the name of the box. */
    private fun arrow(l: String): List<String>? {
        val c = l.toCharArray(); var i = 0
        while (i < c.size) {
            val shut = when (c[i]) { '"' -> '"'; '[' -> ']'; '(' -> ')'; '{' -> '}'; else -> null }; val end = if (shut == null) -1 else l.indexOf(shut, i + 1)
            if (end < 0) { i++; continue }
            for (k in i + 1 until end) c[k] = '_'
            i = end + 1
        }
        val m = arrow.find(String(c)) ?: return null
        return (1..3).map { g -> m.groups[g]?.range?.let { l.substring(it.first, it.last + 1) }.orEmpty() }
    }
    /** Arrows, one on a line: "A -> B: words". A simple Mermaid flow chart is read too; anything else is shown as it was written. */
    private fun diagram(lines: List<String>): Block? {
        val names = LinkedHashMap<String, String>(); val arrows = ArrayList<List<String>>()
        fun name(t: String): String { val m = node.find(t.trim()); return if (m != null) { val w = clean(m.groupValues[2]); if (m.groupValues[1] !in names || names[m.groupValues[1]] == m.groupValues[1]) names[m.groupValues[1]] = if (names.any { it.key != m.groupValues[1] && it.value == w }) "$w (${m.groupValues[1]})" else w; m.groupValues[1] } else clean(t).also { names.putIfAbsent(it, it) } }
        for (l in lines) {
            if (l.isBlank() || Regex("""^\s*(?:graph|flowchart)\b.*|^\s*%%.*""", RegexOption.IGNORE_CASE).matches(l)) continue
            if (l.length > 2_000) return null
            var m = arrow(l)
            if (m == null) { if (node.find(l.trim()) != null) { name(l); continue }; return null }
            // A --> B --> C is two arrows.
            while (m != null) {
            var to = m[2]; val on = arrow(to)?.takeIf { next -> next[0].let { ':' !in it || node.find(it.trim()) != null } }; val from = m[0]; if (on != null) to = on[0]; var says = m[1]; if (says.isEmpty() && node.find(to.trim()) == null && ':' in to) { says = to.substringAfter(':'); to = to.substringBefore(':') }
            arrows += listOf(name(from), name(to), clean(says)); if (names.size > MOST_NODES || arrows.size > MOST_ARROWS) return null
            m = on
            }
        }
        if (arrows.isEmpty()) return null
        return Block(Part.DIAGRAM, items = names.values.map { Item(it) }, rows = arrows.map { (a, b, w) -> listOf(names.getValue(a), names.getValue(b), w) })
    }

    }

    // ---- Words inside a line

    data class Run(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false, val math: Boolean = false, /** Aliases, like E1. */ val cites: List<String> = emptyList())
    private val inline = Regex("""(`+)(.+?)\1|\\\((.+?)\\\)|(?<![\\$\w])\$(?![\s$])([^$\n]{1,300}?)(?<![\s\\])\$(?![\w$])|\[(E\d{1,2}(?:[,;]\s*E\d{1,2})*)]|\*\*(?=\S)(.+?)(?<=\S)\*\*|__(?=\S)(.+?)(?<=\S)__|(?<![\w*])\*(?=[^\s*])([^*\n]+?)(?<=[^\s*])\*(?![\w*])|(?<!\w)_(?=[^\s_])([^_\n]+?)(?<=[^\s_])_(?!\w)""")
    fun runs(text: String, bold: Boolean = false, italic: Boolean = false, depth: Int = 0): List<Run> {
        val out = ArrayList<Run>(); var at = 0
        for (m in inline.findAll(text)) {
            if (m.range.first > at) out += Run(text.substring(at, m.range.first), bold, italic); val g = m.groupValues
            fun sub(t: String, b: Boolean, i: Boolean) { if (depth < 3) out += runs(t, b, i, depth + 1) else out += Run(t, b, i) }
            when {
                g[1].isNotEmpty() -> out += Run(g[2], bold, italic, code = true)
                g[3].isNotEmpty() -> out += Run(g[3], bold, italic, math = true); g[4].isNotEmpty() -> out += Run(g[4], bold, italic, math = true)
                g[5].isNotEmpty() -> out += Run(g[5].uppercase(), bold, italic, cites = g[5].uppercase().split(Regex("[,;]\\s*")))
                g[6].isNotEmpty() -> sub(g[6], true, italic); g[7].isNotEmpty() -> sub(g[7], true, italic); g[8].isNotEmpty() -> sub(g[8], bold, true); else -> sub(g[9], bold, true)
            }
            at = m.range.last + 1
        }
        if (at < text.length) out += Run(text.substring(at), bold, italic)
        return out
    }
    fun bare(text: String): String = runs(text).joinToString("") { r -> if (r.cites.isNotEmpty()) "[${r.text}]" else if (r.math) Tex.plain(r.text) else r.text }
}

/** Blocks back into words: Markdown for a draft, plain lines for a page of ink. */
object Writer {
    /** What stands over a caution: a limit of what was said is not a thing left open. */
    fun doubt(b: Block) = b.items.firstOrNull()?.text?.ifBlank { null } ?: "Not settled"
    /** The way the reader reads it, so that editing starts from text that gives the very same section back. */
    fun source(b: Block): String = when (b.part) {
        Part.HEADING -> "#".repeat(b.level.coerceIn(1, 3)) + " " + b.text
        Part.LIST -> { var n = b.level; b.items.joinToString("\n") { i -> "   ".repeat(i.depth) + (if (b.level > 0 && i.depth == 0) "${n++}. " else "- ") + i.text } }
        Part.CHART -> listOfNotNull("```chart", "type: " + if (b.level == 1) "line" else "bar", b.text.takeIf { it.isNotBlank() }?.let { "title: $it" }, b.items.getOrNull(0)?.text?.takeIf { it.isNotBlank() }?.let { "x: $it" }, b.items.getOrNull(1)?.text?.takeIf { it.isNotBlank() }?.let { "y: $it" }, "labels: " + b.rows[0].drop(1).joinToString(", ")).joinToString("\n") + b.rows.drop(1).joinToString("") { "\n${it[0]}: " + it.drop(1).joinToString("; ") } + "\n```"
        Part.LIVE -> "```${b.items.firstOrNull()?.text.orEmpty()}\n${b.text}\n```"
        Part.DIAGRAM -> "```diagram\n" + b.rows.joinToString("\n") { (a, c, w) -> "$a -> $c" + if (w.isBlank()) "" else ": $w" } + "\n```"
        Part.EXAMPLE -> "Example: " + b.text; Part.DETAIL -> "Detail: " + b.text; Part.QUESTION -> "Question: " + b.text; Part.CALCULATION -> "Calc: " + b.text; Part.CAUTION -> doubt(b).let { of -> if (b.items.isEmpty()) "Caution: ${b.text}" else if (of == "Limits") "$of: ${b.text}" else (listOf("[!${of.uppercase()}]") + b.text.lines()).joinToString("\n") { "> $it" } }
        else -> markdown(b)
    }
    fun markdown(b: Block): String = when (b.part) {
        Part.HEADING -> "#".repeat(b.level.coerceIn(1, 3) + 1) + " " + b.text
        Part.TEXT -> b.text
        Part.LIST -> { var n = b.level; b.items.joinToString("\n") { i -> "  ".repeat(i.depth) + (if (b.level > 0 && i.depth == 0) "${n++}. " else "- ") + i.text } }
        Part.EQUATION -> "$$\n${b.text}\n$$"
        Part.TABLE -> b.rows.mapIndexed { i, r -> r.joinToString(" | ", "| ", " |") { it.replace("|", "\\|") } + if (i == 0) "\n" + r.joinToString(" | ", "| ", " |") { "---" } else "" }.joinToString("\n")
        Part.CHART -> (if (b.text.isBlank()) "" else "**${b.text}**\n\n") + markdown(Block(Part.TABLE, rows = b.rows))
        Part.LIVE -> Live.of(b)?.let { l -> listOfNotNull(l.title.takeIf { it.isNotBlank() }?.let { "**$it**" }, l.given(), markdown(Block(Part.TABLE, rows = l.drawn.table)), (l.drawn.says + l.drawn.warns).joinToString(" ")).joinToString("\n\n") } ?: source(b)
        Part.DIAGRAM -> b.rows.joinToString("\n") { (a, c, w) -> "- $a → $c" + if (w.isBlank()) "" else ": $w" }
        Part.QUOTE -> b.text.lines().joinToString("\n") { "> $it" }
        // The fence is longer than any inside it, or the code would end early.
        Part.CODE -> "`".repeat(maxOf(3, (Regex("`{3,}").findAll(b.text).maxOfOrNull { it.value.length } ?: 0) + 1)).let { f -> "$f${b.items.firstOrNull()?.text.orEmpty()}\n${b.text}\n$f" }
        Part.EXAMPLE -> "**Example.** ${b.text}"; Part.DETAIL -> b.text; Part.QUESTION -> "**Question.** ${b.text}"
        Part.CALCULATION -> b.text; Part.CAUTION -> "**${doubt(b)}.** ${b.text}"
    }
    fun plain(b: Block): String = when (b.part) {
        Part.LIST -> { var n = b.level; b.items.joinToString("\n") { i -> "  ".repeat(i.depth) + (if (b.level > 0 && i.depth == 0) "${n++}. " else "• ") + Reader.bare(i.text) } }
        Part.EQUATION -> Tex.plain(b.text)
        Part.TABLE -> b.rows.drop(1).joinToString("\n") { r -> r.mapIndexed { i, v -> val h = Reader.bare(b.rows[0].getOrElse(i) { "" }); val w = Reader.bare(v); if (i == 0 || h.isEmpty()) w else "$h $w" }.joinToString(", ") }
        Part.CHART -> listOf(b.text, plain(Block(Part.TABLE, rows = b.rows))).filter { it.isNotBlank() }.joinToString("\n")
        Part.LIVE -> Live.of(b)?.let { l -> listOfNotNull(l.title.takeIf { it.isNotBlank() }, l.given(), l.drawn.spoken).joinToString("\n") } ?: b.text
        Part.DIAGRAM -> b.rows.joinToString("\n") { (a, c, w) -> "$a → $c" + if (w.isBlank()) "" else " ($w)" }
        Part.CODE -> b.text; Part.EXAMPLE -> "Example. " + Reader.bare(b.text); Part.QUESTION -> Reader.bare(b.text); Part.CAUTION -> "${doubt(b)}: " + Reader.bare(b.text)
        Part.QUOTE -> "“${Reader.bare(b.text).trim('“', '”', '"')}”"
        else -> Reader.bare(b.text)
    }
}
