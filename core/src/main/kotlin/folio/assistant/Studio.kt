package folio.assistant

import folio.*

/**
 * What Folio makes of an answer: cards to study, a map to draw, marks beside the line they are about, sources to open.
 * Models are asked for simple lines rather than JSON, so small and free ones manage too, and anything that does not
 * fit is left out instead of guessed. Nothing here contacts a service.
 */
object Studio {
    // ---- Cards and quizzes

    data class Card(val front: String, val back: String) {
        /** The key of a card before its signs counted: 5+3 and 5−3 were one card. What was kept under it still holds. */
        val was get() = front.lowercase().filter(Char::isLetterOrDigit).hashCode().toString(36) + front.length.toString(36)
        val key get() = front.filter { it in SIGNS || Character.getType(it) == Character.MATH_SYMBOL.toInt() }.let { if (it.isEmpty()) was else was + "." + it.hashCode().toString(36) }
    }
    private const val SIGNS = "-−*/^%.!°"

    private val label = Regex("""^[\s>*#\-\d.)]*\**(Q|A|Question|Answer)\s*\d*\**\s*[:：]\**\s*(.*)$""", RegexOption.IGNORE_CASE)

    /** "Q:" and "A:" pairs. Text after either runs on until the next. A question without an answer is dropped. */
    fun cards(text: String): List<Card> {
        val out = ArrayList<Card>(); var q: StringBuilder? = null; var a: StringBuilder? = null
        fun close() { val f = q?.toString()?.trim().orEmpty(); val b = a?.toString()?.trim().orEmpty(); if (f.isNotEmpty() && b.isNotEmpty()) out += Card(f.take(1000), b.take(2000)); q = null; a = null }
        for (line in text.lines()) {
            val m = label.find(line)
            if (m != null && m.groupValues[1].first().uppercaseChar() == 'Q') { close(); q = StringBuilder(m.groupValues[2]) }
            else if (m != null && q != null) { if (a == null) a = StringBuilder(m.groupValues[2]) else a!!.append('\n').append(m.groupValues[2]) }
            else if (a != null) a!!.append('\n').append(line) else q?.append('\n')?.append(line)
        }
        close()
        return out.distinctBy { it.key }.take(200)
    }
    fun write(cards: List<Card>) = cards.joinToString("\n\n") { "Q: ${it.front}\nA: ${it.back}" }

    data class Question(val text: String, val options: List<String>, val right: Int, val why: String)
    private val option = Regex("""^[\s>*\-]*\(?([A-Da-d])[).:]\s*(.+)$""")
    private val right = Regex("""^[\s>*\-]*\**(?:Correct\s+)?Answer\**\s*[:：]\**\s*\(?([A-Da-d])\b.*$""", RegexOption.IGNORE_CASE)
    private val why = Regex("""^[\s>*\-]*\**(?:Why|Because|Explanation)\**\s*[:：]\**\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val asks = Regex("""^[\s>*#\-]*\**(?:Q(?:uestion)?\s*\d*\s*[:：.)]|\d+\s*[.)])\**\s*(.+)$""", RegexOption.IGNORE_CASE)

    /** Questions with two to four options and one right answer. Anything without both is dropped. */
    fun quiz(text: String): List<Question> {
        val out = ArrayList<Question>(); var q = ""; var options = ArrayList<String>(); var correct = -1; var reason = ""
        fun close() { if (q.isNotBlank() && options.size >= 2 && correct in options.indices) out += Question(q.trim(), options, correct, reason.trim()); q = ""; options = ArrayList(); correct = -1; reason = "" }
        for (line in text.lines()) {
            val r = right.find(line); val o = option.find(line); val w = why.find(line); val a = asks.find(line)
            when {
                r != null -> correct = r.groupValues[1].uppercase().first() - 'A'
                w != null -> reason = w.groupValues[1]
                o != null && q.isNotBlank() && o.groupValues[1].uppercase().first() - 'A' == options.size -> options += o.groupValues[2].trim().trim('*')
                a != null -> { close(); q = a.groupValues[1].trim('*') }
                line.isNotBlank() && q.isNotBlank() && options.isEmpty() -> q += " " + line.trim()
            }
        }
        close()
        return out.take(50)
    }

    // ---- Remembering

    /** When a card is next worth asking. `step` counts successes in a row; times are days since 1970. */
    data class Memory(val step: Int = 0, val due: Long = 0)
    enum class Grade { AGAIN, HARD, GOOD, EASY }
    private val gaps = longArrayOf(1, 3, 7, 16, 35, 75, 150, 300)
    fun after(m: Memory, grade: Grade, today: Long): Memory = when (grade) {
        Grade.AGAIN -> Memory(0, today)
        Grade.HARD -> Memory(m.step, today + maxOf(1, gaps[m.step.coerceIn(gaps.indices)] / 2))
        Grade.GOOD -> Memory(minOf(m.step + 1, gaps.size), today + gaps[m.step.coerceIn(gaps.indices)])
        Grade.EASY -> Memory(minOf(m.step + 2, gaps.size), today + gaps[(m.step + 1).coerceIn(gaps.indices)])
    }

    // ---- Maps

    class Node(val text: String, val children: MutableList<Node> = ArrayList())
    class Placed(val text: String, val x: Float, val y: Float, val width: Float, val depth: Int, val parent: Placed?)
    private val bullet = Regex("""^(\s*)(?:[-*•+]|\d+[.)])\s+(.+)$""")

    /** A nested list as a tree. Its first line, or `title`, is the middle of the map. */
    fun outline(text: String, title: String): Node {
        val lines = text.replace("\t", "    ").lines()
        val root = Node(lines.firstOrNull { it.isNotBlank() && bullet.find(it) == null }?.trim()?.trim('#', '*', ' ', ':')?.take(60)?.ifBlank { null } ?: title.take(60))
        val open = ArrayList<Pair<Int, Node>>(); var count = 0
        for (line in lines) {
            val m = bullet.find(line) ?: continue
            if (++count > 90) break
            val node = Node(m.groupValues[2].replace("**", "").trim().take(80)); val indent = m.groupValues[1].length
            while (open.isNotEmpty() && open.last().first >= indent) open.removeAt(open.size - 1)
            (open.lastOrNull()?.second ?: root).children += node
            if (open.size < 4) open += indent to node
        }
        return root
    }
    /** Places a tree left to right, each parent level with the middle of its children, so no two boxes overlap. */
    fun place(root: Node, left: Float, top: Float, wide: (String) -> Float, row: Float = 34f, gap: Float = 54f): List<Placed> {
        val depths = ArrayList<Float>()
        fun measure(n: Node, d: Int) { while (depths.size <= d) depths += 0f; depths[d] = maxOf(depths[d], wide(n.text)); n.children.forEach { measure(it, d + 1) } }
        measure(root, 0)
        val xs = depths.runningFold(left) { x, w -> x + w + gap }
        val height = HashMap<Node, Float>()
        fun tall(n: Node): Float = height.getOrPut(n) { maxOf(row, n.children.sumOf { tall(it).toDouble() }.toFloat()) }
        val out = ArrayList<Placed>()
        fun put(n: Node, d: Int, y: Float, parent: Placed?) {
            val here = Placed(n.text, xs[d], y + tall(n) / 2, wide(n.text), d, parent); out += here
            var at = y + (tall(n) - n.children.sumOf { tall(it).toDouble() }.toFloat()) / 2
            for (c in n.children) { put(c, d + 1, at, here); at += tall(c) }
        }
        put(root, 0, top, null)
        return out
    }

    // ---- Marks on numbered things

    enum class Verdict { GOOD, FIX, UNSURE }
    data class Mark(val number: Int, val verdict: Verdict, val note: String)
    private val mark = Regex("""^[\s>*\-]*\[?\**(?:[LCP]|Line|Claim|Page|Citation)\s*\.?\s*(\d{1,3})\**]?\s*[:.\-–—)]*\s*\**\s*(NOT SUPPORTED|PARTLY SUPPORTED|PARTLY|SUPPORTED|CANNOT TELL|UNSURE|WRONG|CORRECT|MISSING|FIX|GOOD|OK)\b\**\s*[:.\-–—)]*\s*(.*)$""", RegexOption.IGNORE_CASE)

    /** Lines such as "L3 FIX: the sign changes here". Numbers outside 1..count are dropped: nothing is marked that was not asked about. */
    fun marks(text: String, count: Int): List<Mark> = text.lines().mapNotNull { line ->
        val m = mark.find(line) ?: return@mapNotNull null
        val n = m.groupValues[1].toInt().takeIf { it in 1..count } ?: return@mapNotNull null
        val v = when (m.groupValues[2].uppercase()) { "SUPPORTED", "CORRECT", "GOOD", "OK" -> Verdict.GOOD; "CANNOT TELL", "UNSURE", "PARTLY", "PARTLY SUPPORTED" -> Verdict.UNSURE; else -> Verdict.FIX }
        Mark(n, v, m.groupValues[3].trim())
    }.distinctBy { it.number to it.note }

    // ---- Names

    data class Names(val title: String, val tags: List<String>)
    fun names(text: String): Names? {
        fun after(key: String) = text.lines().firstOrNull { it.trimStart(' ', '*', '-', '#').startsWith(key, true) }?.substringAfter(':', "")?.trim(' ', '*', '"', '“', '”', '.')
        val title = after("Title")?.take(90).orEmpty()
        val tags = after("Tags").orEmpty().split(',', ';').map { it.trim(' ', '#', '*', '"', '.').lowercase().replace(Regex("""\s+"""), "-") }
            .filter { Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N}-]{1,29}""").matches(it) }.distinct().take(6)
        return if (title.isEmpty() && tags.isEmpty()) null else Names(title, tags)
    }

    // ---- Finding what to read

    /** A piece of one note or paper, small enough to send several. `page` is set when it lies on a page. */
    data class Passage(val doc: String, val title: String, val page: Int?, val offset: Int?, val text: String)
    private val common = ("a an and are as at be but by can could did do does for from had has have how i if in into is it its me my not of on or our should so than that the their then there these they " +
        "this to was we were what when where which who why will with would you your about tell explain show find give all any notes note paper papers say says said").split(' ').toSet()

    fun words(question: String): List<String> = searchTerms(question).filter { it.length > 1 && it !in common }.distinct().take(12)

    /** What a document says, cut at paragraphs into pieces of at most `size` characters. Handwriting counts once a person has transcribed it. */
    fun pieces(d: Doc, size: Int = 900): List<Passage> {
        val out = ArrayList<Passage>()
        fun cut(text: String, page: Int?, offsets: Boolean) {
            var at = 0
            while (at < text.length) {
                var end = minOf(text.length, at + size)
                if (end < text.length) end = (text.lastIndexOf("\n\n", end).takeIf { it > at + size / 3 } ?: text.lastIndexOf(". ", end).takeIf { it > at + size / 3 }?.plus(1) ?: text.lastIndexOf(' ', end).takeIf { it > at } ?: end)
                text.substring(at, end).trim().takeIf { it.length > 20 || (at == 0 && it.isNotEmpty()) }?.let { out += Passage(d.id, d.title, page, if (offsets) at else null, it) }
                at = end + if (end < text.length && text[end].isWhitespace()) 1 else 0
                if (at <= 0) break
            }
        }
        cut(d.text, null, true)
        d.pageText.forEachIndexed { i, t -> cut(t, i, false) }
        d.strokes.filter { it.transcript.isNotBlank() }.groupBy { it.page }.toSortedMap().forEach { (page, ink) -> cut(ink.sortedBy { it.order }.map { it.transcript }.distinct().joinToString("\n"), page, false) }
        return out
    }

    /** The pieces most worth reading for these words, best first, within `room` characters and at most `each` from one document. */
    fun best(pieces: List<Passage>, words: List<String>, room: Int = 22_000, each: Int = 5): List<Passage> {
        if (words.isEmpty()) return emptyList()
        val lower = pieces.map { (it.title + "\n" + it.text).lowercase() }
        val rare = words.associateWith { w -> 1.0 / (1 + lower.count { w in it }) }
        val ranked = pieces.indices.map { i -> i to words.sumOf { w -> if (w in lower[i]) (1 + minOf(3, lower[i].split(w).size - 1) * .25) * (0.2 + rare.getValue(w)) else 0.0 } }
            .filter { it.second > 0 }.sortedByDescending { it.second }
        val used = HashMap<String, Int>(); var left = room; val out = ArrayList<Passage>()
        for ((i, _) in ranked) {
            val p = pieces[i]; val n = used.getOrDefault(p.doc, 0)
            if (n >= each || p.text.length > left || out.size >= 24) continue
            used[p.doc] = n + 1; left -= p.text.length; out += p
        }
        return out
    }
    /** Numbered, so an answer can point back with [n]. */
    fun numbered(passages: List<Passage>) = passages.mapIndexed { i, p -> "[${i + 1}] ${p.title}${p.page?.let { ", p. ${it + 1}" } ?: ""}\n${p.text}" }.joinToString("\n\n")

    private val pointer = Regex("""\[(\d{1,2}(?:\s*[,;–-]\s*\d{1,2})*)]""")
    /** Where an answer points to a passage that was sent: the characters of "[2]" and the passage. Other numbers are not links. */
    fun pointers(answer: String, count: Int): List<Pair<IntRange, Int>> = pointer.findAll(answer).flatMap { m ->
        Regex("""\d+""").findAll(m.value).mapNotNull { n -> n.value.toInt().takeIf { it in 1..count }?.let { (m.range.first + n.range.first..m.range.first + n.range.last) to it - 1 } }
    }.toList()

    // ---- Citations in a draft

    data class Claim(val text: String, val label: String, val excerpt: String, val offset: Int)
    private val cite = Regex("""\[([^\[\]\n]*)]\(folio://excerpt/([^)\s]+)\)""")
    /** Each citation with the sentence it is there to support. */
    fun claims(text: String): List<Claim> = cite.findAll(text).map { m ->
        val before = text.substring(0, m.range.first)
        val start = maxOf(before.lastIndexOf('\n') + 1, Regex("""[.!?]["”’)]?\s+(?=\S)""").findAll(before.trimEnd(' ', '(', '[')).lastOrNull()?.range?.last?.plus(1) ?: 0)
        var said = cite.replace(before.substring(start), "").trim(' ', '(', ';', ',')
        if (said.length < 12) said = cite.replace(text.substring(m.range.last + 1).substringBefore('\n').take(300), "").trim(' ', ')', '.', ';', ',').ifBlank { said }
        Claim(said.take(600), m.groupValues[1], m.groupValues[2], m.range.first)
    }.toList().take(40)

    // ---- A talk between two voices

    /** "A:" and "B:" lines as turns. */
    fun talk(text: String): List<Pair<Boolean, String>> {
        val out = ArrayList<Pair<Boolean, String>>()
        for (line in text.lines()) {
            val m = Regex("""^[\s>*]*\**([AB])\**\s*[:：]\**\s*(.+)$""").find(line)
            if (m != null) out += (m.groupValues[1] == "A") to m.groupValues[2].replace("*", "").trim()
            else if (line.isNotBlank() && out.isNotEmpty()) out[out.size - 1] = out.last().first to out.last().second + " " + line.trim()
        }
        return out.take(120)
    }
}
